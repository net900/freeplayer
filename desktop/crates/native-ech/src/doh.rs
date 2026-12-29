use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, Instant};

use boring2::ssl::{SslConnector, SslMethod, SslVerifyMode};
use boring2::x509::store::X509StoreBuilder;
use boring2::x509::X509;
use parking_lot::Mutex;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::task::JoinSet;
use tokio::time::timeout;
use tokio_boring2::SslStream;

use crate::net_bind;

pub const QTYPE_A: u16 = 1;
pub const QTYPE_HTTPS: u16 = 65;

const SVC_PARAM_IPV4HINT: u16 = 4;
const SVC_PARAM_ECH: u16 = 5;

/// Curated Cloudflare Anycast IPv4 addresses verified to serve `linux.do` / Cloudflare ECH
/// (excludes `104.16.132.229`/`104.16.133.229`, which return Enterprise error 1034 for `linux.do`).
/// Ordered across distinct `/16` prefixes so fast TCP races and rotations never bounce between
/// adjacent IPs in the same domestic-ISP-filtered subnet (e.g. `104.18.10.x` -> `104.18.11.x`).
pub const CURATED_CF_IPS: &[Ipv4Addr] = &[
    Ipv4Addr::new(172, 66, 166, 61),
    Ipv4Addr::new(104, 20, 16, 234),
    Ipv4Addr::new(104, 18, 10, 118),
    Ipv4Addr::new(172, 67, 150, 25),
    Ipv4Addr::new(104, 18, 32, 47),
    Ipv4Addr::new(104, 18, 11, 118),
];

pub const DEGRADED_STICKY_IP_TTL: Duration = Duration::from_secs(120);
/// Hard cap on how long an expired ECH bootstrap (config + sticky IP) may still be served while a
/// background refresh retries. A stale ECHConfig is self-correcting: Cloudflare keeps older keys
/// for a while and otherwise answers with authenticated `retry_configs` (`ECH_REJECTED`).
pub const ECH_CACHE_MAX_STALE: Duration = Duration::from_secs(24 * 60 * 60);
/// Minimum spacing between background ECH bootstrap refresh attempts, so a DoH outage while
/// serving stale data does not turn every forum request into a fresh DoH fan-out.
const ECH_BACKGROUND_REFRESH_MIN_INTERVAL: Duration = Duration::from_secs(15);
/// Minimum fresh cache TTL for TLS-verified Cloudflare-zone tunnel hosts (e.g.
/// `challenges.cloudflare.com`, whose authoritative DNS TTL is often ~60s). Failed tunnels
/// still rotate/evict immediately via `rotate_host_cache_ip`, and `network_gen` bumps flush it.
const HOST_CACHE_CF_MIN_TTL_SECS: u32 = 300;
/// Stale-while-revalidate window for TLS-verified Cloudflare-zone tunnel hosts on the same
/// `network_gen` so opening verification after an idle gap serves in 0ms while refreshing async.
const HOST_CACHE_MAX_STALE: Duration = Duration::from_secs(30 * 60);
const HOST_BACKGROUND_REFRESH_MIN_INTERVAL: Duration = Duration::from_secs(15);
/// Cache lifetime for a Cloudflare-zone tunnel answer whose plain-SNI TLS probes all failed.
/// Re-probing every 15 s fired six non-browser ClientHellos at the very endpoint the WebView's
/// Turnstile was trying to reach; failed tunnels still rotate/evict via `rotate_host_cache_ip`.
const UNVERIFIED_CF_HOST_CACHE_TTL: Duration = Duration::from_secs(5 * 60);
/// Short negative-cache TTL for authoritative `NXDOMAIN` answers (e.g. Cloudflare transient
/// challenge shards like `brunhild.challenges.cloudflare.com`) so repeated subresource attempts
/// fail fast in <1ms instead of re-burning multi-second DoH timeouts.
const NXDOMAIN_HOST_CACHE_TTL: Duration = Duration::from_secs(60);
pub const CHALLENGE_DEGRADED_STICKY_IP_TTL: Duration = Duration::from_secs(30 * 60);

#[derive(Clone, Copy)]
struct DohUpstream {
    ip: Ipv4Addr,
    sni: &'static str,
    path: &'static str,
}

const DOH_UPSTREAMS: &[DohUpstream] = &[
    DohUpstream {
        ip: Ipv4Addr::new(223, 5, 5, 5),
        sni: "dns.alidns.com",
        path: "/dns-query",
    },
    DohUpstream {
        ip: Ipv4Addr::new(223, 6, 6, 6),
        sni: "dns.alidns.com",
        path: "/dns-query",
    },
    DohUpstream {
        ip: Ipv4Addr::new(1, 12, 12, 12),
        sni: "doh.pub",
        path: "/dns-query",
    },
    DohUpstream {
        ip: Ipv4Addr::new(120, 53, 53, 53),
        sni: "doh.pub",
        path: "/dns-query",
    },
    DohUpstream {
        ip: Ipv4Addr::new(1, 1, 1, 1),
        sni: "cloudflare-dns.com",
        path: "/dns-query",
    },
    DohUpstream {
        ip: Ipv4Addr::new(1, 0, 0, 1),
        sni: "cloudflare-dns.com",
        path: "/dns-query",
    },
];

#[derive(Debug, Clone, Default)]
pub struct ParsedDnsResponse {
    pub rcode: u8,
    pub ipv4: Vec<Ipv4Addr>,
    pub ech_configs: Vec<Vec<u8>>,
    pub ipv4_hints: Vec<Ipv4Addr>,
    pub min_ttl_secs: u32,
}

#[derive(Clone, Copy)]
enum DnsGoal {
    Ipv4,
    AddressHints,
    Ech,
}

#[derive(Clone)]
pub struct EchBootstrap {
    pub ech_config_list: Vec<u8>,
    pub sticky_ip: Ipv4Addr,
    pub candidates: Vec<Ipv4Addr>,
    pub network_gen: u64,
    pub fetched_at: Instant,
    pub ttl: Duration,
}

#[derive(Clone)]
struct HostCacheEntry {
    ips: Vec<Ipv4Addr>,
    network_gen: u64,
    expires_at: Instant,
    stale_until: Instant,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum HostCacheUse {
    Fresh,
    Stale,
    Unusable,
}

fn classify_host_cache(entry: &HostCacheEntry, cur_gen: u64, now: Instant) -> HostCacheUse {
    if entry.network_gen != cur_gen {
        return HostCacheUse::Unusable;
    }
    if now < entry.expires_at {
        HostCacheUse::Fresh
    } else if !entry.ips.is_empty() && now < entry.stale_until {
        HostCacheUse::Stale
    } else {
        HostCacheUse::Unusable
    }
}

struct BootstrapFailure {
    network_gen: u64,
    finished_at: Instant,
    error: String,
}

impl BootstrapFailure {
    fn covers(&self, network_gen: u64, requested_at: Instant) -> bool {
        self.network_gen == network_gen && requested_at < self.finished_at
    }
}

pub struct DohResolver {
    tls_connector: Arc<SslConnector>,
    bootstrap_flight: tokio::sync::Mutex<Option<BootstrapFailure>>,
    host_flights: Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>,
    ech_cache: Mutex<Option<EchBootstrap>>,
    host_cache: Mutex<HashMap<String, HostCacheEntry>>,
    last_sticky_ip: Mutex<Option<(u64, Ipv4Addr)>>,
    avoid_sticky_ip: Mutex<Option<Ipv4Addr>>,
    degraded_ips: Mutex<HashMap<Ipv4Addr, Instant>>,
    /// Single-flight guard + throttle for stale-while-revalidate refreshes of `ech_cache`.
    background_refresh: Mutex<BackgroundRefreshState>,
    /// Per-host single-flight guard + throttle for SWR refreshes of `host_cache`.
    host_bg_refresh: Mutex<HashMap<String, BackgroundRefreshState>>,
}

#[derive(Default)]
struct BackgroundRefreshState {
    in_flight: bool,
    last_started: Option<Instant>,
}

/// How a cached `EchBootstrap` may be used right now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum EchCacheUse {
    Fresh,
    /// Past its DNS TTL but within `ECH_CACHE_MAX_STALE`: serve it and refresh in background.
    Stale,
    Unusable,
}

fn classify_ech_cache(cached: &EchBootstrap, cur_gen: u64) -> EchCacheUse {
    if cached.network_gen != cur_gen || cached.ech_config_list.is_empty() {
        return EchCacheUse::Unusable;
    }
    let age = cached.fetched_at.elapsed();
    if age < cached.ttl {
        EchCacheUse::Fresh
    } else if age < ECH_CACHE_MAX_STALE {
        EchCacheUse::Stale
    } else {
        EchCacheUse::Unusable
    }
}

pub(crate) fn build_doh_tls_connector() -> Result<Arc<SslConnector>, String> {
    let mut builder = SslConnector::builder(SslMethod::tls_client())
        .map_err(|e| format!("doh ssl builder: {e}"))?;
    builder.set_verify(SslVerifyMode::PEER);
    let mut store = X509StoreBuilder::new().map_err(|e| format!("doh store: {e}"))?;
    for der in webpki_root_certs::TLS_SERVER_ROOT_CERTS {
        if let Ok(cert) = X509::from_der(der) {
            let _ = store.add_cert(cert);
        }
    }
    builder
        .set_verify_cert_store(store.build())
        .map_err(|e| format!("doh set verify store: {e}"))?;
    let _ = builder.set_alpn_protos(b"\x08http/1.1");
    Ok(Arc::new(builder.build()))
}

impl DohResolver {
    pub fn new() -> Result<Arc<Self>, String> {
        let tls_connector = build_doh_tls_connector()?;
        Ok(Arc::new(Self {
            tls_connector,
            bootstrap_flight: tokio::sync::Mutex::new(None),
            host_flights: Mutex::new(HashMap::new()),
            ech_cache: Mutex::new(None),
            host_cache: Mutex::new(HashMap::new()),
            last_sticky_ip: Mutex::new(None),
            avoid_sticky_ip: Mutex::new(None),
            degraded_ips: Mutex::new(HashMap::new()),
            background_refresh: Mutex::new(BackgroundRefreshState::default()),
            host_bg_refresh: Mutex::new(HashMap::new()),
        }))
    }

    fn host_flight_lock(&self, clean_host: &str) -> Arc<tokio::sync::Mutex<()>> {
        let mut guard = self.host_flights.lock();
        if guard.len() > 32 {
            guard.retain(|_, lock| Arc::strong_count(lock) > 1);
        }
        Arc::clone(
            guard
                .entry(clean_host.to_string())
                .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(()))),
        )
    }

    /// Returns cached `(ech_config_list, sticky_ip)` or resolves `cloudflare-ech.com`
    /// over direct-IP DoH (`223.5.5.5` / `1.12.12.12`) bound to the physical network and pins a
    /// fast reachable Cloudflare Anycast IP for the current `network_gen`.
    ///
    /// Stale-while-revalidate: once the DNS TTL has passed, the last good bootstrap for this
    /// `network_gen` keeps being served immediately (up to `ECH_CACHE_MAX_STALE`) while a single
    /// background task refreshes it, so a momentary DoH outage at expiry never blocks new forum
    /// connections (or the per-host connect lock held by callers). Only a missing / foreign-network
    /// / over-age entry makes the caller wait for DoH.
    pub async fn get_ech_and_sticky_ip(self: &Arc<Self>) -> Result<(Vec<u8>, Ipv4Addr), String> {
        let cur_gen = net_bind::network_gen();
        let stale_hit = {
            let guard = self.ech_cache.lock();
            match guard.as_ref() {
                Some(cached) => match classify_ech_cache(cached, cur_gen) {
                    EchCacheUse::Fresh => {
                        return Ok((cached.ech_config_list.clone(), cached.sticky_ip));
                    }
                    EchCacheUse::Stale => {
                        Some((cached.ech_config_list.clone(), cached.sticky_ip))
                    }
                    EchCacheUse::Unusable => None,
                },
                None => None,
            }
        };
        if let Some(hit) = stale_hit {
            self.spawn_background_refresh(cur_gen);
            return Ok(hit);
        }

        let requested_at = Instant::now();
        let mut flight = self.bootstrap_flight.lock().await;
        if net_bind::network_gen() != cur_gen {
            return Err("network changed while waiting for DoH bootstrap".into());
        }
        if let Some(ref cached) = *self.ech_cache.lock() {
            if classify_ech_cache(cached, cur_gen) != EchCacheUse::Unusable {
                return Ok((cached.ech_config_list.clone(), cached.sticky_ip));
            }
        }

        // The successful result is already shared via ech_cache. Also share an
        // outage with callers that queued behind this lookup, but never suppress
        // a subsequent independent retry or carry a failure across networks.
        if let Some(failure) = flight.as_ref() {
            if failure.covers(cur_gen, requested_at) {
                return Err(failure.error.clone());
            }
        }
        let result = self.resolve_bootstrap(cur_gen).await;
        *flight = result.as_ref().err().map(|error| BootstrapFailure {
            network_gen: cur_gen,
            finished_at: Instant::now(),
            error: error.clone(),
        });
        result
    }

    /// Starts at most one background bootstrap refresh at a time (and not more often than
    /// `ECH_BACKGROUND_REFRESH_MIN_INTERVAL`). A failed refresh leaves the stale entry in place.
    fn spawn_background_refresh(self: &Arc<Self>, cur_gen: u64) {
        {
            let mut state = self.background_refresh.lock();
            if state.in_flight
                || state
                    .last_started
                    .is_some_and(|at| at.elapsed() < ECH_BACKGROUND_REFRESH_MIN_INTERVAL)
            {
                return;
            }
            state.in_flight = true;
            state.last_started = Some(Instant::now());
        }
        let Ok(rt) = tokio::runtime::Handle::try_current() else {
            self.background_refresh.lock().in_flight = false;
            return;
        };
        let this = Arc::clone(self);
        rt.spawn(async move {
            // Clears `in_flight` even if the task is cancelled (runtime shutdown).
            struct InFlightReset(Arc<DohResolver>);
            impl Drop for InFlightReset {
                fn drop(&mut self) {
                    self.0.background_refresh.lock().in_flight = false;
                }
            }
            let _reset = InFlightReset(Arc::clone(&this));
            // Shares `bootstrap_flight` with blocking callers so the two never run concurrently.
            let _flight = this.bootstrap_flight.lock().await;
            if net_bind::network_gen() != cur_gen {
                return;
            }
            let still_stale = this
                .ech_cache
                .lock()
                .as_ref()
                .is_some_and(|cached| classify_ech_cache(cached, cur_gen) == EchCacheUse::Stale);
            if still_stale {
                let _ = this.resolve_bootstrap(cur_gen).await;
            }
        });
    }

    async fn resolve_bootstrap(&self, cur_gen: u64) -> Result<(Vec<u8>, Ipv4Addr), String> {
        let (https_res, a_res) = tokio::join!(
            self.query_first("cloudflare-ech.com", DnsGoal::Ech),
            self.query_first("linux.do", DnsGoal::Ipv4)
        );
        if net_bind::network_gen() != cur_gen {
            return Err("network changed during DoH bootstrap".into());
        }
        let https_res = match https_res {
            Ok(response) => Ok(response),
            Err(_) => self.query_first("linux.do", DnsGoal::Ech).await,
        };
        if net_bind::network_gen() != cur_gen {
            return Err("network changed during fallback DoH lookup".into());
        }

        let mut candidates: Vec<Ipv4Addr> = Vec::new();
        let mut min_ttl_secs: u32 = 180;
        let ech_from_doh = match https_res {
            Ok(https) => {
                min_ttl_secs = https.min_ttl_secs;
                for ip in https.ipv4_hints {
                    if is_cloudflare_for_linux_do(ip) && !candidates.contains(&ip) {
                        candidates.push(ip);
                    }
                }
                https.ech_configs.into_iter().next()
            }
            Err(_) => None,
        };
        if let Ok(ref a) = a_res {
            for &ip in &a.ipv4 {
                if is_cloudflare_for_linux_do(ip) && !candidates.contains(&ip) {
                    candidates.push(ip);
                }
            }
        }
        for &ip in CURATED_CF_IPS {
            if !candidates.contains(&ip) {
                candidates.push(ip);
            }
        }
        let degraded_snapshot = self.snapshot_active_degraded_ips();
        let candidates = order_candidates_by_diversity(&candidates, &degraded_snapshot);
        let healthy_candidates: Vec<Ipv4Addr> = candidates
            .iter()
            .copied()
            .filter(|ip| !degraded_snapshot.contains_key(ip))
            .collect();
        let race_pool = if healthy_candidates.is_empty() {
            &candidates[..]
        } else {
            &healthy_candidates[..]
        };

        let previous_sticky = self
            .ech_cache
            .lock()
            .as_ref()
            .filter(|cached| cached.network_gen == cur_gen)
            .map(|cached| cached.sticky_ip);

        let (ech_list, sticky_ip) = if let Some(list) = ech_from_doh {
            // A refresh must not re-pick the edge by whichever handshake happened to win this time:
            // keep the current sticky IP while it is healthy and still a candidate, race by full
            // verified TLS handshake RTT otherwise so nearby Asia/US-West PoPs beat distant EU edges.
            let sticky = match keep_previous_sticky_ip(previous_sticky, &candidates, &degraded_snapshot) {
                Some(prev) => prev,
                None => race_fastest_cf_ip(&self.tls_connector, race_pool)
                    .await
                    .unwrap_or(race_pool[0]),
            };
            (list, sticky)
        } else {
            // RFC 9849 §6.1.6 Zero-DoH recovery: when all DoH resolvers are blocked (e.g. strict
            // campus/hotel Wi-Fi or carrier DoH blackhole), perform an authenticated ECH handshake
            // with outer SNI `cloudflare-ech.com` against curated Cloudflare edges to harvest
            // signed `retry_configs` directly without leaking plaintext `linux.do` SNI.
            self.bootstrap_via_rfc9849_retry_configs(race_pool).await?
        };
        let ttl_secs = min_ttl_secs.clamp(60, 600);
        let mut guard = self.ech_cache.lock();
        if net_bind::network_gen() != cur_gen {
            return Err("network changed during DoH bootstrap".into());
        }
        *self.last_sticky_ip.lock() = Some((cur_gen, sticky_ip));
        *guard = Some(EchBootstrap {
            ech_config_list: ech_list.clone(),
            sticky_ip,
            candidates,
            network_gen: cur_gen,
            fetched_at: Instant::now(),
            ttl: Duration::from_secs(ttl_secs as u64),
        });
        Ok((ech_list, sticky_ip))
    }

    pub fn cached_sticky_ip_sync(&self) -> Option<Ipv4Addr> {
        let cur_gen = net_bind::network_gen();
        self.last_sticky_ip
            .lock()
            .filter(|(g, _)| *g == cur_gen)
            .map(|(_, ip)| ip)
    }

    pub async fn cached_sticky_ip(&self) -> Option<Ipv4Addr> {
        self.cached_sticky_ip_sync()
    }

    fn snapshot_active_degraded_ips(&self) -> HashMap<Ipv4Addr, Instant> {
        let now = Instant::now();
        let mut guard = self.degraded_ips.lock();
        guard.retain(|_, expires_at| *expires_at > now);
        let mut avoid_guard = self.avoid_sticky_ip.lock();
        if let Some(avoid) = *avoid_guard {
            if !guard.contains_key(&avoid) {
                *avoid_guard = None;
            }
        }
        guard.clone()
    }

    pub fn mark_sticky_ip_degraded(&self, ip: Ipv4Addr) {
        self.mark_sticky_ip_degraded_with_ttl(ip, DEGRADED_STICKY_IP_TTL);
    }

    pub fn mark_sticky_ip_degraded_with_ttl(&self, ip: Ipv4Addr, ttl: Duration) {
        *self.avoid_sticky_ip.lock() = Some(ip);
        let now = Instant::now();
        let expires_at = now + ttl;
        let mut guard = self.degraded_ips.lock();
        guard.retain(|_, existing_exp| *existing_exp > now);
        guard
            .entry(ip)
            .and_modify(|existing_exp| {
                if expires_at > *existing_exp {
                    *existing_exp = expires_at;
                }
            })
            .or_insert(expires_at);
    }

    pub fn clear_degraded_ips(&self) {
        *self.avoid_sticky_ip.lock() = None;
        self.degraded_ips.lock().clear();
    }

    /// Marks the currently active sticky IP (if any) as degraded so subsequent rotations or DoH
    /// races deprioritize it behind fresh candidates.
    pub fn note_degraded_current_sticky_ip(&self) -> Option<Ipv4Addr> {
        self.note_degraded_current_sticky_ip_with_ttl(DEGRADED_STICKY_IP_TTL)
    }

    pub fn note_degraded_current_sticky_ip_with_ttl(&self, ttl: Duration) -> Option<Ipv4Addr> {
        let prev = self.last_sticky_ip.lock().map(|(_, ip)| ip);
        if let Some(ip) = prev {
            self.mark_sticky_ip_degraded_with_ttl(ip, ttl);
        }
        prev
    }

    /// Synchronously advances cached sticky IP onto `new_gen` if a valid bootstrap cache exists,
    /// allowing immediate status inspection right after `nativeRotateStickyIp` / mode switches.
    pub fn try_advance_sticky_ip_for_gen_sync(&self, new_gen: u64) -> Option<Ipv4Addr> {
        self.try_advance_sticky_ip_for_gen_with_ttl_sync(new_gen, DEGRADED_STICKY_IP_TTL)
    }

    pub fn try_advance_sticky_ip_for_gen_with_ttl_sync(
        &self,
        new_gen: u64,
        ttl: Duration,
    ) -> Option<Ipv4Addr> {
        let mut guard = self.ech_cache.lock();
        let cached = guard.as_mut()?;
        if cached.ech_config_list.is_empty() || cached.fetched_at.elapsed() >= ECH_CACHE_MAX_STALE {
            return None;
        }
        let prev = cached.sticky_ip;
        self.mark_sticky_ip_degraded_with_ttl(prev, ttl);
        let degraded = self.snapshot_active_degraded_ips();
        let next = rotate_cached_sticky_ip(cached, &degraded)?;
        cached.network_gen = new_gen;
        *self.last_sticky_ip.lock() = Some((new_gen, next));
        Some(next)
    }

    /// Re-races candidate Cloudflare Anycast IPs ONLY when the current sticky IP is degraded
    /// or belongs to a stale `network_gen`, or re-bootstraps DoH ECH config if the cache is
    /// missing/expired. When `rotate_current_sticky_ip_with_ttl_sync` already landed on a healthy
    /// non-degraded candidate for the current `network_gen`, keep it pinned so we do not trigger a
    /// second immediate PoP hop via 4-way TCP racing.
    pub async fn refresh_sticky_ip_after_rotation(self: &Arc<Self>) {
        let target_gen = net_bind::network_gen();
        let degraded = self.snapshot_active_degraded_ips();
        let mut already_pinned_healthy = false;
        let race_candidates = {
            let mut guard = self.ech_cache.lock();
            if let Some(ref mut cached) = *guard {
                if !cached.ech_config_list.is_empty()
                    && cached.fetched_at.elapsed() < ECH_CACHE_MAX_STALE
                {
                    let gen_changed = cached.network_gen != target_gen;
                    if gen_changed {
                        let _ = rotate_cached_sticky_ip(cached, &degraded);
                        cached.network_gen = target_gen;
                        *self.last_sticky_ip.lock() = Some((target_gen, cached.sticky_ip));
                    }
                    if !gen_changed && !degraded.contains_key(&cached.sticky_ip) {
                        already_pinned_healthy = true;
                        None
                    } else {
                        let ordered = order_candidates_by_diversity(&cached.candidates, &degraded);
                        let healthy: Vec<Ipv4Addr> = ordered
                            .iter()
                            .copied()
                            .filter(|ip| !degraded.contains_key(ip))
                            .collect();
                        Some(if healthy.is_empty() { ordered } else { healthy })
                    }
                } else {
                    None
                }
            } else {
                None
            }
        };

        if already_pinned_healthy {
            return;
        }
        if let Some(ordered) = race_candidates {
            if let Some(fastest) = race_fastest_cf_ip(&self.tls_connector, &ordered).await {
                let mut guard = self.ech_cache.lock();
                if let Some(ref mut cached) = *guard {
                    if cached.network_gen == target_gen && net_bind::network_gen() == target_gen {
                        cached.sticky_ip = fastest;
                        *self.last_sticky_ip.lock() = Some((target_gen, fastest));
                    }
                }
            }
        } else {
            let _ = self.get_ech_and_sticky_ip().await;
        }
    }

    /// Updates cached `ech_config_list` after an authenticated ECH retry-config response.
    /// Rejects empty or malformed byte sequences (including BoringSSL's 5-byte syntax-error placeholder)
    /// so `ech_cache` can never be poisoned.
    pub async fn update_ech_retry_configs(&self, retry_configs: Vec<u8>) {
        if !crate::tls_upstream::is_valid_ech_config_list(&retry_configs) {
            return;
        }
        let mut guard = self.ech_cache.lock();
        if let Some(ref mut cached) = *guard {
            cached.ech_config_list = retry_configs;
            cached.fetched_at = Instant::now();
        }
    }

    /// Returns a distinct backup Cloudflare Anycast IPv4 candidate (preferring non-degraded IPs
    /// in a different `/16` prefix) for hedged concurrent TLS handshakes when the primary IP stalls.
    pub async fn peek_alternate_sticky_ip(&self, primary_ip: Ipv4Addr) -> Option<Ipv4Addr> {
        let degraded = self.snapshot_active_degraded_ips();
        let guard = self.ech_cache.lock();
        let cached = guard.as_ref()?;
        cached
            .candidates
            .iter()
            .copied()
            .find(|&ip| {
                ip != primary_ip
                    && !degraded.contains_key(&ip)
                    && !same_cf_prefix16(ip, primary_ip)
            })
            .or_else(|| {
                cached
                    .candidates
                    .iter()
                    .copied()
                    .find(|&ip| ip != primary_ip && !degraded.contains_key(&ip))
            })
            .or_else(|| {
                cached
                    .candidates
                    .iter()
                    .copied()
                    .find(|&ip| ip != primary_ip)
            })
    }

    /// Promotes a backup Cloudflare Anycast IP to `sticky_ip` after the hedged primary
    /// `failed_primary` actually failed (error/timeout). A primary that was merely slower than the
    /// backup is not a failure and must not be degraded. No-op when `sticky_ip` already moved off
    /// `failed_primary` (another rotation won), so late verifications never clobber newer choices.
    pub async fn promote_sticky_ip(&self, failed_primary: Ipv4Addr, winner_ip: Ipv4Addr) {
        let mut guard = self.ech_cache.lock();
        if let Some(ref mut cached) = *guard {
            let prev = cached.sticky_ip;
            if prev == failed_primary && prev != winner_ip {
                self.mark_sticky_ip_degraded(prev);
                cached.sticky_ip = winner_ip;
                *self.last_sticky_ip.lock() = Some((cached.network_gen, winner_ip));
            }
        }
    }

    /// Whether `ip` is currently in the degraded set (pooled sessions to it should not be reused).
    pub fn is_ip_degraded(&self, ip: Ipv4Addr) -> bool {
        self.degraded_ips
            .lock()
            .get(&ip)
            .is_some_and(|expires_at| *expires_at > Instant::now())
    }

    /// Rotates the current-network sticky IP away from the active edge (degrading it for `ttl`)
    /// WITHOUT touching `NETWORK_GEN`: an edge rotation is not a network change and must not abort
    /// unrelated in-flight handshakes, DoH lookups or Turnstile tunnel resolution.
    /// Returns `(rotated_away_ip, new_sticky_ip)`.
    pub fn rotate_current_sticky_ip_with_ttl_sync(
        &self,
        ttl: Duration,
    ) -> Option<(Ipv4Addr, Ipv4Addr)> {
        let cur_gen = net_bind::network_gen();
        let mut guard = self.ech_cache.lock();
        let cached = guard.as_mut()?;
        if cached.network_gen != cur_gen
            || cached.ech_config_list.is_empty()
            || cached.fetched_at.elapsed() >= ECH_CACHE_MAX_STALE
        {
            return None;
        }
        let prev = cached.sticky_ip;
        self.mark_sticky_ip_degraded_with_ttl(prev, ttl);
        let degraded = self.snapshot_active_degraded_ips();
        let next = rotate_cached_sticky_ip(cached, &degraded)?;
        *self.last_sticky_ip.lock() = Some((cur_gen, next));
        Some((prev, next))
    }

    pub async fn rotate_sticky_ip(&self, failed_ip: Ipv4Addr) -> Option<Ipv4Addr> {
        self.mark_sticky_ip_degraded(failed_ip);
        let degraded = self.snapshot_active_degraded_ips();
        let mut guard = self.ech_cache.lock();
        let cached = guard.as_mut()?;
        if cached.sticky_ip != failed_ip && !degraded.contains_key(&cached.sticky_ip) {
            return Some(cached.sticky_ip);
        }
        let next = rotate_cached_sticky_ip(cached, &degraded)?;
        *self.last_sticky_ip.lock() = Some((cached.network_gen, next));
        Some(next)
    }

    pub async fn rotate_current_sticky_ip(&self) -> Option<Ipv4Addr> {
        let mut guard = self.ech_cache.lock();
        let cached = guard.as_mut()?;
        self.mark_sticky_ip_degraded(cached.sticky_ip);
        let degraded = self.snapshot_active_degraded_ips();
        let next = rotate_cached_sticky_ip(cached, &degraded)?;
        *self.last_sticky_ip.lock() = Some((cached.network_gen, next));
        Some(next)
    }

    pub fn try_rotate_current_sticky_ip_sync(&self) -> Option<Ipv4Addr> {
        let mut guard = self.ech_cache.lock();
        let cached = guard.as_mut()?;
        self.mark_sticky_ip_degraded(cached.sticky_ip);
        let degraded = self.snapshot_active_degraded_ips();
        let next = rotate_cached_sticky_ip(cached, &degraded)?;
        *self.last_sticky_ip.lock() = Some((cached.network_gen, next));
        Some(next)
    }

    /// Rotates a failed IPv4 address to the back of `host_cache` so subsequent transparent tunnel
    /// connections (e.g., `challenges.cloudflare.com`) immediately try a healthy candidate first.
    /// If only that single failed IP was cached, evict the entry so the next retry re-resolves cleanly
    /// instead of pinning a degraded edge for up to 600s.
    pub fn rotate_host_cache_ip(&self, host: &str, failed_ip: Ipv4Addr) {
        let clean = crate::ca::normalize_host(host);
        let mut guard = self.host_cache.lock();
        let evict_single = if let Some(entry) = guard.get_mut(&clean) {
            if entry.ips.len() > 1 && entry.ips.first() == Some(&failed_ip) {
                let first = entry.ips.remove(0);
                entry.ips.push(first);
                false
            } else {
                entry.ips.len() == 1 && entry.ips.first() == Some(&failed_ip)
            }
        } else {
            false
        };
        if evict_single {
            guard.remove(&clean);
        }
    }

    /// Clean DoH `A` + `HTTPS ipv4hint` resolution with per-host single-flight coalescing,
    /// stale-while-revalidate for verified Cloudflare-zone hosts, and concurrent fast-TLS/TCP
    /// candidate ordering for transparent pass-through hosts (such as `challenges.cloudflare.com`).
    pub async fn resolve_clean_a(self: &Arc<Self>, host: &str) -> Result<Vec<Ipv4Addr>, String> {
        let clean = crate::ca::normalize_host(host);
        if clean.is_empty() {
            return Err("empty host".to_string());
        }
        if let Ok(ip) = clean.parse::<Ipv4Addr>() {
            if net_bind::bypass_vpn() && !ip.is_loopback() && !is_valid_public_ipv4(ip) {
                return Err(format!(
                    "refusing non-public IPv4 literal {ip} under bypass_vpn"
                ));
            }
            return Ok(vec![ip]);
        }
        let cur_gen = net_bind::network_gen();
        let stale_hit = {
            let now = Instant::now();
            let guard = self.host_cache.lock();
            match guard.get(&clean) {
                Some(entry) => match classify_host_cache(entry, cur_gen, now) {
                    HostCacheUse::Fresh => {
                        if !entry.ips.is_empty() {
                            return Ok(entry.ips.clone());
                        }
                        return Err(format!("dns_nxdomain (cached): {clean}"));
                    }
                    HostCacheUse::Stale => Some(entry.ips.clone()),
                    HostCacheUse::Unusable => None,
                },
                None => None,
            }
        };
        if let Some(ips) = stale_hit {
            self.spawn_host_background_refresh(clean, cur_gen);
            return Ok(ips);
        }

        // Single-flight coalescing prevents Turnstile opening 2–6 simultaneous CONNECT tunnels
        // from stampeding duplicate DoH lookups and duplicate TLS probes for the same host.
        let flight_lock = self.host_flight_lock(&clean);
        let _flight_guard = flight_lock.lock().await;
        if net_bind::network_gen() != cur_gen {
            return Err("network changed while waiting for address resolution".into());
        }
        {
            let now = Instant::now();
            let guard = self.host_cache.lock();
            if let Some(entry) = guard.get(&clean) {
                if classify_host_cache(entry, cur_gen, now) != HostCacheUse::Unusable {
                    if !entry.ips.is_empty() {
                        return Ok(entry.ips.clone());
                    }
                    return Err(format!("dns_nxdomain (cached): {clean}"));
                }
            }
        }
        self.resolve_clean_a_uncached(&clean, cur_gen).await
    }

    fn spawn_host_background_refresh(self: &Arc<Self>, clean_host: String, cur_gen: u64) {
        {
            let mut map = self.host_bg_refresh.lock();
            if map.len() > 32 {
                map.retain(|_, s| {
                    s.in_flight
                        || s.last_started
                            .is_some_and(|at| at.elapsed() < HOST_BACKGROUND_REFRESH_MIN_INTERVAL)
                });
            }
            let state = map.entry(clean_host.clone()).or_default();
            if state.in_flight
                || state
                    .last_started
                    .is_some_and(|at| at.elapsed() < HOST_BACKGROUND_REFRESH_MIN_INTERVAL)
            {
                return;
            }
            state.in_flight = true;
            state.last_started = Some(Instant::now());
        }
        let Ok(rt) = tokio::runtime::Handle::try_current() else {
            if let Some(s) = self.host_bg_refresh.lock().get_mut(&clean_host) {
                s.in_flight = false;
            }
            return;
        };
        let this = Arc::clone(self);
        rt.spawn(async move {
            struct HostRefreshReset(Arc<DohResolver>, String);
            impl Drop for HostRefreshReset {
                fn drop(&mut self) {
                    if let Some(s) = self.0.host_bg_refresh.lock().get_mut(&self.1) {
                        s.in_flight = false;
                    }
                }
            }
            let _reset = HostRefreshReset(Arc::clone(&this), clean_host.clone());
            let flight_lock = this.host_flight_lock(&clean_host);
            let _flight_guard = flight_lock.lock().await;
            if net_bind::network_gen() != cur_gen {
                return;
            }
            let still_stale = this.host_cache.lock().get(&clean_host).is_some_and(|entry| {
                classify_host_cache(entry, cur_gen, Instant::now()) == HostCacheUse::Stale
            });
            if still_stale {
                let _ = this.resolve_clean_a_uncached(&clean_host, cur_gen).await;
            }
        });
    }

    async fn resolve_clean_a_uncached(
        &self,
        clean: &str,
        cur_gen: u64,
    ) -> Result<Vec<Ipv4Addr>, String> {
        let cf_zone = is_cloudflare_zone_host(clean);
        let accept_ip = |ip: Ipv4Addr| -> bool {
            if cf_zone {
                is_cloudflare_anycast_ipv4(ip)
            } else {
                is_valid_public_ipv4(ip)
            }
        };

        // Race `QTYPE_A` and `QTYPE_HTTPS` (`ipv4hint`) concurrently, but NEVER block a fast valid
        // `QTYPE_A` answer for 6.5s–19.5s behind slow/empty `QTYPE_HTTPS` upstreams (e.g.,
        // `challenges.cloudflare.com` has `A` records but no `HTTPS ipv4hint`). Once either query
        // yields at least one valid IP, bound remaining wait on the companion query to 180ms.
        let a_fut = self.query_first(clean, DnsGoal::Ipv4);
        let https_fut = self.query_first(clean, DnsGoal::AddressHints);
        tokio::pin!(a_fut);
        tokio::pin!(https_fut);

        let (a_res, https_res) = tokio::select! {
            res_a = &mut a_fut => {
                let has_usable_a = res_a
                    .as_ref()
                    .is_ok_and(|parsed| parsed.ipv4.iter().copied().any(&accept_ip));
                let res_h = if has_usable_a {
                    match timeout(Duration::from_millis(180), &mut https_fut).await {
                        Ok(r) => r,
                        Err(_) => Err("https_hint_grace_elapsed".to_string()),
                    }
                } else {
                    https_fut.await
                };
                (res_a, res_h)
            }
            res_h = &mut https_fut => {
                let has_usable_h = res_h.as_ref().is_ok_and(|parsed| {
                    parsed.ipv4_hints.iter().copied().any(&accept_ip)
                        || parsed.ipv4.iter().copied().any(&accept_ip)
                });
                let res_a = if has_usable_h {
                    match timeout(Duration::from_millis(180), &mut a_fut).await {
                        Ok(r) => r,
                        Err(_) => Err("a_grace_elapsed".to_string()),
                    }
                } else {
                    a_fut.await
                };
                (res_a, res_h)
            }
        };

        if a_res.is_err() && https_res.is_err() {
            let err_a = a_res.err().unwrap_or_default();
            let err_h = https_res.err().unwrap_or_default();
            let is_nxdomain = err_a.starts_with("dns_nxdomain:")
                && (err_h.starts_with("dns_nxdomain:") || err_h.contains("no usable answers"));
            if is_nxdomain {
                let mut cache = self.host_cache.lock();
                if net_bind::network_gen() == cur_gen {
                    let exp = Instant::now() + NXDOMAIN_HOST_CACHE_TTL;
                    cache.insert(
                        clean.to_string(),
                        HostCacheEntry {
                            ips: Vec::new(),
                            network_gen: cur_gen,
                            expires_at: exp,
                            stale_until: exp,
                        },
                    );
                }
                return Err(format!("dns_nxdomain: {clean}"));
            }
            // Zero-DoH Turnstile fallback: if all DoH resolvers are unreachable (not NXDOMAIN) while
            // resolving canonical `challenges.cloudflare.com`, probe curated Cloudflare Anycast IPs
            // with strict X.509 SAN certificate verification (`SslVerifyMode::PEER`).
            if clean == "challenges.cloudflare.com" {
                let (verified_ips, verified_any) = order_candidates_by_verified_tls(
                    &self.tls_connector,
                    clean,
                    CURATED_CF_IPS,
                    443,
                )
                .await;
                if verified_any && !verified_ips.is_empty() {
                    let mut cache = self.host_cache.lock();
                    if net_bind::network_gen() == cur_gen {
                        let now = Instant::now();
                        let exp = now + Duration::from_secs(120);
                        cache.insert(
                            clean.to_string(),
                            HostCacheEntry {
                                ips: verified_ips.clone(),
                                network_gen: cur_gen,
                                expires_at: exp,
                                stale_until: now + HOST_CACHE_MAX_STALE,
                            },
                        );
                    }
                    return Ok(verified_ips);
                }
            }
            let combined = if !err_a.is_empty() {
                err_a
            } else if !err_h.is_empty() {
                err_h
            } else {
                format!("DoH failed for {clean}")
            };
            return Err(combined);
        }

        let mut candidates: Vec<Ipv4Addr> = Vec::new();
        let mut min_ttl_secs: u32 = 180;
        if let Ok(ref parsed_a) = a_res {
            min_ttl_secs = min_ttl_secs.min(parsed_a.min_ttl_secs);
            for &ip in &parsed_a.ipv4 {
                if accept_ip(ip) && !candidates.contains(&ip) {
                    candidates.push(ip);
                }
            }
        }
        if let Ok(ref parsed_h) = https_res {
            min_ttl_secs = min_ttl_secs.min(parsed_h.min_ttl_secs);
            for &ip in &parsed_h.ipv4_hints {
                if accept_ip(ip) && !candidates.contains(&ip) {
                    candidates.push(ip);
                }
            }
            for &ip in &parsed_h.ipv4 {
                if accept_ip(ip) && !candidates.contains(&ip) {
                    candidates.push(ip);
                }
            }
        }

        // Supplement concurrently (capped at 2s total) ONLY when fewer than 2 candidates exist.
        // Authoritative Cloudflare zones like `challenges.cloudflare.com` legitimately return
        // 2 IPs in `104.16.x.x`; triggering supplemental queries on `all_share_same_prefix16`
        // previously stalled Turnstile for 5–11s waiting on blocked foreign DoH upstreams.
        if cf_zone && candidates.len() < 2 {
            let query = build_dns_query(clean, QTYPE_A);
            let mut extra_set = JoinSet::new();
            for &upstream in DOH_UPSTREAMS.iter().skip(2) {
                let connector = Arc::clone(&self.tls_connector);
                let q = query.clone();
                extra_set.spawn(async move {
                    query_single_upstream_with_connector(&connector, upstream, &q).await
                });
            }
            let deadline = Instant::now() + Duration::from_secs(2);
            loop {
                let remaining = deadline.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    break;
                }
                match timeout(remaining, extra_set.join_next()).await {
                    Ok(Some(Ok(Ok(extra)))) => {
                        for ip in extra.ipv4 {
                            if accept_ip(ip) && !candidates.contains(&ip) {
                                candidates.push(ip);
                            }
                        }
                        if candidates.len() >= 2 {
                            break;
                        }
                    }
                    Ok(Some(_)) => {}
                    Ok(None) | Err(_) => break,
                }
            }
            extra_set.abort_all();
        }

        if candidates.is_empty() {
            return Err(format!("DoH A/HTTPS for {clean} yielded no clean public IPv4"));
        }

        let (ordered, ttl, allow_swr) = if cf_zone {
            let (verified_ips, verified_any) =
                order_candidates_by_verified_tls(&self.tls_connector, clean, &candidates, 443)
                    .await;
            let cache_ttl = if verified_any {
                Duration::from_secs(min_ttl_secs.clamp(HOST_CACHE_CF_MIN_TTL_SECS, 600) as u64)
            } else {
                // Negative probe result: keep the TCP-ordered answer (per-host single-flight via
                // `host_flight_lock`) instead of re-probing every 15 s; see the constant's docs.
                UNVERIFIED_CF_HOST_CACHE_TTL
            };
            (verified_ips, cache_ttl, verified_any)
        } else {
            (
                order_candidates_by_fast_tcp(&candidates, 443).await,
                Duration::from_secs(min_ttl_secs.clamp(60, 600) as u64),
                false,
            )
        };
        let mut cache = self.host_cache.lock();
        if net_bind::network_gen() != cur_gen {
            return Err("network changed during address resolution".into());
        }
        let now = Instant::now();
        let expires_at = now + ttl;
        let stale_until = if allow_swr {
            now + HOST_CACHE_MAX_STALE
        } else {
            expires_at
        };
        cache.insert(
            clean.to_string(),
            HostCacheEntry {
                ips: ordered.clone(),
                network_gen: cur_gen,
                expires_at,
                stale_until,
            },
        );
        Ok(ordered)
    }

    #[cfg(test)]
    pub fn seed_host_cache_for_test(&self, host: &str, ips: Vec<Ipv4Addr>) {
        let clean = crate::ca::normalize_host(host);
        let cur_gen = net_bind::network_gen();
        let now = Instant::now();
        let exp = now + Duration::from_secs(300);
        self.host_cache.lock().insert(
            clean,
            HostCacheEntry {
                ips,
                network_gen: cur_gen,
                expires_at: exp,
                stale_until: now + HOST_CACHE_MAX_STALE,
            },
        );
    }

    #[cfg(test)]
    pub fn cached_host_ips_for_test(&self, host: &str) -> Option<Vec<Ipv4Addr>> {
        let clean = crate::ca::normalize_host(host);
        self.host_cache.lock().get(&clean).map(|e| e.ips.clone())
    }

    #[cfg(test)]
    pub async fn seed_ech_cache_for_test(
        &self,
        ech_config_list: Vec<u8>,
        candidates: Vec<Ipv4Addr>,
    ) {
        let mut guard = self.ech_cache.lock();
        let cur_gen = net_bind::network_gen();
        let sticky_ip = candidates[0];
        *self.avoid_sticky_ip.lock() = None;
        self.degraded_ips.lock().clear();
        *self.last_sticky_ip.lock() = Some((cur_gen, sticky_ip));
        *guard = Some(EchBootstrap {
            ech_config_list,
            sticky_ip,
            candidates,
            network_gen: cur_gen,
            fetched_at: Instant::now(),
            ttl: Duration::from_secs(300),
        });
    }

    /// Moves the cached bootstrap's `fetched_at` `age` into the past. Returns `false` when the
    /// monotonic clock cannot represent that instant (very short uptime).
    #[cfg(test)]
    pub fn backdate_ech_cache_for_test(&self, age: Duration) -> bool {
        let mut guard = self.ech_cache.lock();
        let Some(cached) = guard.as_mut() else {
            return false;
        };
        match Instant::now().checked_sub(age) {
            Some(at) => {
                cached.fetched_at = at;
                true
            }
            None => false,
        }
    }

    // HTTPS records can contain just hints or just ECH. Only cancel the other
    // providers once the response is useful for this particular lookup.
    fn usable_response(&self, goal: DnsGoal, answer: &mut ParsedDnsResponse) -> bool {
        match goal {
            DnsGoal::Ipv4 => !answer.ipv4.is_empty(),
            DnsGoal::AddressHints => !answer.ipv4_hints.is_empty() || !answer.ipv4.is_empty(),
            DnsGoal::Ech => {
                answer.ech_configs.retain(|list| {
                    crate::tls_upstream::is_valid_ech_config_list(list)
                        && self
                            .tls_connector
                            .configure()
                            .and_then(|mut cfg| cfg.set_ech_config_list(list))
                            .is_ok()
                });
                !answer.ech_configs.is_empty()
            }
        }
    }

    async fn query_first(&self, domain: &str, goal: DnsGoal) -> Result<ParsedDnsResponse, String> {
        let qtype = match goal {
            DnsGoal::Ipv4 => QTYPE_A,
            DnsGoal::AddressHints | DnsGoal::Ech => QTYPE_HTTPS,
        };
        let query: Arc<[u8]> = Arc::from(build_dns_query(domain, qtype).into_boxed_slice());
        let waves: [&[DohUpstream]; 2] = [
            // Wave 1: race diverse primary resolvers (AliDNS + DNSPod + Cloudflare) concurrently
            &[DOH_UPSTREAMS[0], DOH_UPSTREAMS[2], DOH_UPSTREAMS[4]],
            // Wave 2: fallback secondary resolvers only if all primaries fail
            &[DOH_UPSTREAMS[1], DOH_UPSTREAMS[3], DOH_UPSTREAMS[5]],
        ];
        let mut last_err = String::from("no DoH upstream succeeded");
        for wave in waves {
            let mut set = JoinSet::new();
            for &upstream in wave {
                let tls_connector = Arc::clone(&self.tls_connector);
                let q = Arc::clone(&query);
                set.spawn(async move {
                    let res = query_single_upstream_with_connector(&tls_connector, upstream, &q).await;
                    (upstream, res)
                });
            }
            let mut nxdomain_votes = 0usize;
            let mut nodata_votes = 0usize;
            let allow_nodata_abort = !matches!(goal, DnsGoal::Ech);
            while let Some(joined) = set.join_next().await {
                let Ok((upstream, res)) = joined else {
                    continue;
                };
                match res {
                    Ok(mut parsed) => {
                        if parsed.rcode == 3 {
                            nxdomain_votes += 1;
                            last_err = format!("{}: rcode3_nxdomain for {domain}", upstream.ip);
                            // Once two independent resolvers confirm NXDOMAIN (or NXDOMAIN+NODATA
                            // on address goals), abort waiting on blocked overseas upstreams.
                            if should_abort_wave_on_negative_consensus(
                                allow_nodata_abort,
                                nxdomain_votes,
                                nodata_votes,
                            ) {
                                if nxdomain_votes < 2 && !matches!(goal, DnsGoal::AddressHints) {
                                    if let Ok(Some(Ok((_, Ok(mut late))))) =
                                        timeout(Duration::from_millis(180), set.join_next()).await
                                    {
                                        if late.rcode == 0 && self.usable_response(goal, &mut late)
                                        {
                                            set.abort_all();
                                            return Ok(late);
                                        }
                                        if late.rcode == 3 {
                                            nxdomain_votes += 1;
                                        }
                                    }
                                }
                                set.abort_all();
                                return Err(if nxdomain_votes >= 2 {
                                    format!("dns_nxdomain: {domain}")
                                } else {
                                    last_err
                                });
                            }
                            continue;
                        }
                        if parsed.rcode != 0 {
                            last_err = format!(
                                "{}: dns_rcode_{} for {domain}",
                                upstream.ip, parsed.rcode
                            );
                            continue;
                        }
                        if self.usable_response(goal, &mut parsed) {
                            set.abort_all();
                            return Ok(parsed);
                        }
                        nodata_votes += 1;
                        last_err = format!("{} returned no usable answers for {domain}", upstream.ip);
                        // Authoritative rcode=0 NODATA (e.g. `challenges.cloudflare.com` QTYPE_HTTPS
                        // having no `ipv4hint` on AliDNS + DNSPod in ~40ms): abort immediately for
                        // `AddressHints`; for `Ipv4`, allow 180ms for the remaining wave-1 resolver;
                        // for `DnsGoal::Ech`, NEVER early-abort on domestic `SVC_PARAM_ECH` stripping
                        // so a reachable `1.1.1.1` (~250ms) can deliver real ECHConfigList.
                        if should_abort_wave_on_negative_consensus(
                            allow_nodata_abort,
                            nxdomain_votes,
                            nodata_votes,
                        ) {
                            if !matches!(goal, DnsGoal::AddressHints) {
                                if let Ok(Some(Ok((_, Ok(mut late))))) =
                                    timeout(Duration::from_millis(180), set.join_next()).await
                                {
                                    if late.rcode == 0 && self.usable_response(goal, &mut late) {
                                        set.abort_all();
                                        return Ok(late);
                                    }
                                }
                            }
                            set.abort_all();
                            return Err(last_err);
                        }
                    }
                    Err(err) => {
                        last_err = format!("{}: {err}", upstream.ip);
                    }
                }
            }
        }
        Err(last_err)
    }

    async fn bootstrap_via_rfc9849_retry_configs(
        &self,
        candidates: &[Ipv4Addr],
    ) -> Result<(Vec<u8>, Ipv4Addr), String> {
        bootstrap_ech_via_retry_configs_with_addrs(
            &self.tls_connector,
            &candidates
                .iter()
                .take(6)
                .map(|&ip| (ip, SocketAddr::new(IpAddr::V4(ip), 443)))
                .collect::<Vec<_>>(),
            "cloudflare-ech.com",
            "linux.do",
            Duration::from_millis(2000),
            Duration::from_millis(2500),
        )
        .await
    }
}

/// Pure negative-DNS consensus predicate:
/// - When `allow_nodata_abort` is `true` (`AddressHints` / `Ipv4`), 2 votes across `NXDOMAIN` +
///   `NODATA` abort blocked overseas resolvers so empty-`HTTPS` hosts never stall 6.5s–19.5s.
/// - When `allow_nodata_abort` is `false` (`DnsGoal::Ech` / `QTYPE_HTTPS` ECH probe), domestic
///   resolvers stripping `SVC_PARAM_ECH` MUST NOT abort an in-flight `1.1.1.1` ECH response;
///   only `>= 2` authoritative `NXDOMAIN` votes trigger early wave abort.
pub(crate) fn should_abort_wave_on_negative_consensus(
    allow_nodata_abort: bool,
    nxdomain_votes: usize,
    nodata_votes: usize,
) -> bool {
    if allow_nodata_abort {
        nxdomain_votes.saturating_add(nodata_votes) >= 2
    } else {
        nxdomain_votes >= 2
    }
}

/// Builds a syntactically valid RFC 9849 (`0xfe0d`) X25519 `ECHConfigList` for `public_name`
/// (e.g. `"cloudflare-ech.com"`) used strictly to trigger an authenticated TLS 1.3 `ECH_REJECTED`
/// response carrying the server's live signed `retry_configs` when all DoH servers are blocked.
pub(crate) fn build_rfc9849_bootstrap_ech_config_list(public_name: &str) -> Vec<u8> {
    // Non-low-order valid X25519 public key (RFC 7748 test vector basepoint output).
    const PLACEHOLDER_X25519_PUBKEY: [u8; 32] = [
        0xbb, 0x2f, 0x29, 0xe3, 0xe3, 0x05, 0x7e, 0x04, 0x19, 0xd5, 0x2f, 0xc5, 0xf4, 0x41, 0x18,
        0x77, 0x6f, 0x8d, 0xb6, 0x1c, 0xea, 0x4f, 0xdf, 0x76, 0x07, 0x9b, 0x93, 0x60, 0x6c, 0x5a,
        0x62, 0x48,
    ];
    let name_bytes = public_name.trim().trim_end_matches('.').as_bytes();
    let mut body = Vec::with_capacity(48 + name_bytes.len());
    body.push(0xfe); // config_id = 254 (unlikely to collide with active server key id)
    body.extend_from_slice(&0x0020u16.to_be_bytes()); // KEM: DHKEM(X25519, HKDF-SHA256)
    body.extend_from_slice(&0x0020u16.to_be_bytes()); // public_key len = 32
    body.extend_from_slice(&PLACEHOLDER_X25519_PUBKEY);
    body.extend_from_slice(&0x0008u16.to_be_bytes()); // cipher_suites byte len = 8
    body.extend_from_slice(&0x0001u16.to_be_bytes()); // KDF: HKDF-SHA256
    body.extend_from_slice(&0x0001u16.to_be_bytes()); // AEAD: AES-128-GCM
    body.extend_from_slice(&0x0001u16.to_be_bytes()); // KDF: HKDF-SHA256
    body.extend_from_slice(&0x0003u16.to_be_bytes()); // AEAD: ChaCha20-Poly1305
    body.push(0x00); // maximum_name_length
    body.push(name_bytes.len() as u8);
    body.extend_from_slice(name_bytes);
    body.extend_from_slice(&0x0000u16.to_be_bytes()); // extensions len = 0

    let body_len = body.len() as u16;
    let list_len = 4u16 + body_len;
    let mut out = Vec::with_capacity(2 + list_len as usize);
    out.extend_from_slice(&list_len.to_be_bytes());
    out.extend_from_slice(&0xfe0du16.to_be_bytes());
    out.extend_from_slice(&body_len.to_be_bytes());
    out.extend_from_slice(&body);
    out
}

pub(crate) async fn bootstrap_ech_via_retry_configs_with_addrs(
    tls_connector: &Arc<SslConnector>,
    targets: &[(Ipv4Addr, SocketAddr)],
    public_name: &str,
    inner_host: &str,
    tcp_timeout: Duration,
    tls_timeout: Duration,
) -> Result<(Vec<u8>, Ipv4Addr), String> {
    if targets.is_empty() {
        return Err("no candidate edges for RFC 9849 retry_configs bootstrap".to_string());
    }
    let placeholder = Arc::new(build_rfc9849_bootstrap_ech_config_list(public_name));
    let mut set = JoinSet::new();
    for &(edge_ip, dial_addr) in targets.iter().take(6) {
        let connector = Arc::clone(tls_connector);
        let ph = Arc::clone(&placeholder);
        let host = inner_host.to_string();
        set.spawn(async move {
            let (tcp, _) = net_bind::connect_tcp(dial_addr, tcp_timeout)
                .await
                .map_err(|e| format!("{edge_ip} tcp: {e}"))?;
            let mut cfg = connector
                .configure()
                .map_err(|e| format!("{edge_ip} ssl cfg: {e}"))?;
            cfg.set_ech_config_list(&ph)
                .map_err(|e| format!("{edge_ip} set_ech_config_list: {e}"))?;
            let ssl = cfg
                .into_ssl(&host)
                .map_err(|e| format!("{edge_ip} into_ssl: {e}"))?;
            let mut tls =
                SslStream::new(ssl, tcp).map_err(|e| format!("{edge_ip} wrap: {e}"))?;
            match timeout(tls_timeout, Pin::new(&mut tls).connect()).await {
                Ok(Err(err))
                    if crate::tls_upstream::is_ech_rejected_error(&err)
                        && tls.ssl().get_ech_name_override().is_some() =>
                {
                    if let Some(retry) = tls.ssl().get_ech_retry_configs() {
                        if crate::tls_upstream::is_valid_ech_config_list(retry)
                            && connector
                                .configure()
                                .and_then(|mut c| c.set_ech_config_list(retry))
                                .is_ok()
                        {
                            return Ok((retry.to_vec(), edge_ip));
                        }
                    }
                    Err(format!("{edge_ip} ECH_REJECTED carried no valid retry_configs"))
                }
                Ok(Ok(())) => Err(format!(
                    "{edge_ip} unexpected acceptance of bootstrap placeholder ECHConfig"
                )),
                Ok(Err(err)) => Err(format!("{edge_ip} tls: {err}")),
                Err(_) => Err(format!("{edge_ip} tls timeout")),
            }
        });
    }
    let mut last_err = String::from("RFC 9849 retry_configs bootstrap failed");
    while let Some(joined) = set.join_next().await {
        match joined {
            Ok(Ok(found)) => {
                set.abort_all();
                return Ok(found);
            }
            Ok(Err(e)) => last_err = e,
            Err(_) => {}
        }
    }
    Err(format!("DoH unavailable and RFC 9849 retry_configs failed ({last_err})"))
}

/// Stateless one-shot DoH lookup used by `net_probe` with an explicit optional physical NIC handle.
/// Never touches `DohResolver` caches or global `net_bind` state.
pub(crate) async fn probe_doh_query_isolated(
    domain: &str,
    qtype: u16,
    bind_handle: Option<u64>,
    per_upstream_timeout: Duration,
) -> Result<ParsedDnsResponse, String> {
    let tls_connector = build_doh_tls_connector()?;
    let query: Arc<[u8]> = Arc::from(build_dns_query(domain, qtype).into_boxed_slice());
    let wave: &[DohUpstream] = &[DOH_UPSTREAMS[0], DOH_UPSTREAMS[2], DOH_UPSTREAMS[4]];
    let mut set = JoinSet::new();
    for &upstream in wave {
        let connector = Arc::clone(&tls_connector);
        let q = Arc::clone(&query);
        set.spawn(async move {
            let res = query_single_upstream_explicit(
                &connector,
                upstream,
                &q,
                bind_handle,
                per_upstream_timeout,
            )
            .await;
            (upstream, res)
        });
    }
    let mut last_err = String::from("no DoH probe upstream succeeded");
    let mut nxdomain_votes = 0usize;
    let mut nodata_votes = 0usize;
    let allow_nodata_abort = qtype != QTYPE_HTTPS;
    while let Some(joined) = set.join_next().await {
        let Ok((upstream, res)) = joined else {
            continue;
        };
        match res {
            Ok(mut parsed) => {
                if parsed.rcode == 3 {
                    nxdomain_votes += 1;
                    last_err = format!("{}: rcode3_nxdomain for {domain}", upstream.ip);
                    if should_abort_wave_on_negative_consensus(
                        allow_nodata_abort,
                        nxdomain_votes,
                        nodata_votes,
                    ) {
                        set.abort_all();
                        return Err(if nxdomain_votes >= 2 {
                            format!("dns_nxdomain: {domain}")
                        } else {
                            last_err
                        });
                    }
                    continue;
                }
                if parsed.rcode != 0 {
                    last_err = format!("{}: dns_rcode_{} for {domain}", upstream.ip, parsed.rcode);
                    continue;
                }
                if qtype == QTYPE_HTTPS {
                    parsed
                        .ech_configs
                        .retain(|list| crate::tls_upstream::is_valid_ech_config_list(list));
                    if !parsed.ech_configs.is_empty() {
                        set.abort_all();
                        return Ok(parsed);
                    }
                } else if !parsed.ipv4.is_empty() {
                    set.abort_all();
                    return Ok(parsed);
                }
                nodata_votes += 1;
                last_err = format!("{} returned no usable probe answers for {domain}", upstream.ip);
                if should_abort_wave_on_negative_consensus(
                    allow_nodata_abort,
                    nxdomain_votes,
                    nodata_votes,
                ) {
                    set.abort_all();
                    return Err(last_err);
                }
            }
            Err(err) => {
                last_err = format!("{}: {err}", upstream.ip);
            }
        }
    }
    Err(last_err)
}

async fn query_single_upstream_explicit(
    tls_connector: &SslConnector,
    upstream: DohUpstream,
    dns_wire: &[u8],
    bind_handle: Option<u64>,
    per_step_timeout: Duration,
) -> Result<ParsedDnsResponse, String> {
    let addr = SocketAddr::new(IpAddr::V4(upstream.ip), 443);
    let (tcp, _) = net_bind::connect_tcp_explicit(addr, per_step_timeout, bind_handle)
        .await
        .map_err(|e| format!("tcp connect: {e}"))?;

    let ssl = tls_connector
        .configure()
        .map_err(|e| format!("ssl configure: {e}"))?
        .into_ssl(upstream.sni)
        .map_err(|e| format!("ssl sni: {e}"))?;
    let mut tls = SslStream::new(ssl, tcp).map_err(|e| format!("ssl wrap: {e}"))?;
    timeout(per_step_timeout, Pin::new(&mut tls).connect())
        .await
        .map_err(|_| "doh tls timeout".to_string())?
        .map_err(|e| format!("doh tls handshake: {e}"))?;

    let req = format!(
        "POST {} HTTP/1.1\r\nHost: {}\r\nAccept: application/dns-message\r\nContent-Type: application/dns-message\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        upstream.path,
        upstream.sni,
        dns_wire.len()
    );
    tls.write_all(req.as_bytes())
        .await
        .map_err(|e| format!("doh write hdr: {e}"))?;
    tls.write_all(dns_wire)
        .await
        .map_err(|e| format!("doh write body: {e}"))?;
    tls.flush()
        .await
        .map_err(|e| format!("doh flush: {e}"))?;

    let mut buf = Vec::with_capacity(2048);
    let read_res = timeout(per_step_timeout, async {
        let mut tmp = [0u8; 2048];
        loop {
            match tls.read(&mut tmp).await {
                Ok(0) => break Ok(()),
                Ok(n) => {
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.len() > 65_536 {
                        break Ok(());
                    }
                }
                Err(e) => break Err(e),
            }
        }
    })
    .await
    .map_err(|_| "doh read timeout".to_string())?;
    if let Err(e) = read_res {
        if buf.is_empty() {
            return Err(format!("doh read error: {e}"));
        }
    }

    let decoded = extract_http1_body(&buf)?;
    parse_dns_response(&decoded)
}

async fn query_single_upstream_with_connector(
    tls_connector: &SslConnector,
    upstream: DohUpstream,
    dns_wire: &[u8],
) -> Result<ParsedDnsResponse, String> {
    let addr = SocketAddr::new(IpAddr::V4(upstream.ip), 443);
    let (tcp, _) = net_bind::connect_tcp(addr, Duration::from_millis(2500))
        .await
        .map_err(|e| format!("tcp connect: {e}"))?;

    let ssl = tls_connector
        .configure()
        .map_err(|e| format!("ssl configure: {e}"))?
        .into_ssl(upstream.sni)
        .map_err(|e| format!("ssl sni: {e}"))?;
    let mut tls = SslStream::new(ssl, tcp).map_err(|e| format!("ssl wrap: {e}"))?;
    timeout(Duration::from_millis(3000), Pin::new(&mut tls).connect())
        .await
        .map_err(|_| "doh tls timeout".to_string())?
        .map_err(|e| format!("doh tls handshake: {e}"))?;

    let req = format!(
        "POST {} HTTP/1.1\r\nHost: {}\r\nAccept: application/dns-message\r\nContent-Type: application/dns-message\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        upstream.path,
        upstream.sni,
        dns_wire.len()
    );
    tls.write_all(req.as_bytes())
        .await
        .map_err(|e| format!("doh write hdr: {e}"))?;
    tls.write_all(dns_wire)
        .await
        .map_err(|e| format!("doh write body: {e}"))?;
    tls.flush()
        .await
        .map_err(|e| format!("doh flush: {e}"))?;

    let mut buf = Vec::with_capacity(2048);
    let read_res = timeout(Duration::from_millis(3000), async {
        let mut tmp = [0u8; 2048];
        loop {
            match tls.read(&mut tmp).await {
                Ok(0) => break Ok(()),
                Ok(n) => {
                    buf.extend_from_slice(&tmp[..n]);
                    if buf.len() > 65_536 {
                        break Ok(());
                    }
                }
                Err(e) => break Err(e),
            }
        }
    })
    .await
    .map_err(|_| "doh read timeout".to_string())?;
    if let Err(e) = read_res {
        if buf.is_empty() {
            return Err(format!("doh read error: {e}"));
        }
    }

    let decoded = extract_http1_body(&buf)?;
    parse_dns_response(&decoded)
}

/// Races up to 6 diverse Cloudflare Anycast candidates by **full verified TLS 1.3 handshake**
/// (`TCP SYN-ACK + ServerHello/Finished` to `"cloudflare-ech.com"`) so genuine edge PoP RTT
/// determines `sticky_ip` (preventing distant European `-FRA`/`-AMS` edges from beating closer
/// Asia/US-West PoPs on shallow middlebox TCP SYN-ACK timing). Falls back to the fastest TCP-reachable
/// candidate if plain-SNI TLS probes all fail.
async fn race_fastest_cf_ip(
    tls_connector: &Arc<SslConnector>,
    candidates: &[Ipv4Addr],
) -> Option<Ipv4Addr> {
    let targets: Vec<(Ipv4Addr, SocketAddr)> = candidates
        .iter()
        .take(6)
        .map(|&ip| (ip, SocketAddr::new(IpAddr::V4(ip), 443)))
        .collect();
    race_fastest_cf_ip_with_addrs(
        tls_connector,
        &targets,
        "cloudflare-ech.com",
        Duration::from_millis(1800),
        Duration::from_millis(2200),
    )
    .await
}

pub(crate) async fn race_fastest_cf_ip_with_addrs(
    tls_connector: &Arc<SslConnector>,
    targets: &[(Ipv4Addr, SocketAddr)],
    sni_host: &str,
    tcp_timeout: Duration,
    tls_timeout: Duration,
) -> Option<Ipv4Addr> {
    if targets.is_empty() {
        return None;
    }
    let mut set = JoinSet::new();
    for &(ip, addr) in targets.iter().take(6) {
        let connector = Arc::clone(tls_connector);
        let sni = sni_host.to_string();
        set.spawn(async move {
            let Ok((tcp, _)) = net_bind::connect_tcp(addr, tcp_timeout).await else {
                return (ip, false, false);
            };
            let tls_ok = async {
                let cfg = connector.configure().ok()?;
                let ssl = cfg.into_ssl(&sni).ok()?;
                let mut tls = SslStream::new(ssl, tcp).ok()?;
                match timeout(tls_timeout, Pin::new(&mut tls).connect()).await {
                    Ok(Ok(())) => Some(()),
                    _ => None,
                }
            }
            .await
            .is_some();
            (ip, true, tls_ok)
        });
    }
    let mut first_tcp_fallback: Option<Ipv4Addr> = None;
    while let Some(res) = set.join_next().await {
        if let Ok((ip, tcp_ok, tls_ok)) = res {
            if tls_ok {
                set.abort_all();
                return Some(ip);
            }
            if tcp_ok && first_tcp_fallback.is_none() {
                first_tcp_fallback = Some(ip);
            }
        }
    }
    first_tcp_fallback
}

/// Concurrent TCP-connect preference ordering for transparent tunnel candidate addresses.
/// Probes up to 6 candidates in parallel over the active `net_bind` interface and moves the
/// fastest reachable candidate to position `0`, pushing early-failed candidates to the back.
pub async fn order_socket_addrs_by_fast_tcp(
    addrs: &[SocketAddr],
    probe_timeout: Duration,
) -> Vec<SocketAddr> {
    if addrs.len() <= 1 {
        return addrs.to_vec();
    }
    let probe_limit = addrs.len().min(6);
    let mut failed_early = vec![false; addrs.len()];
    let mut set = JoinSet::new();
    for (idx, &addr) in addrs.iter().enumerate().take(probe_limit) {
        set.spawn(async move {
            let ok = net_bind::connect_tcp(addr, probe_timeout).await.is_ok();
            (idx, addr, ok)
        });
    }

    let mut winner: Option<(usize, SocketAddr)> = None;
    while let Some(res) = set.join_next().await {
        if let Ok((idx, addr, ok)) = res {
            if ok {
                winner = Some((idx, addr));
                set.abort_all();
                break;
            } else {
                failed_early[idx] = true;
            }
        }
    }

    let Some((win_idx, win_addr)) = winner else {
        return addrs.to_vec();
    };

    let mut ordered = Vec::with_capacity(addrs.len());
    ordered.push(win_addr);
    for (idx, &addr) in addrs.iter().enumerate() {
        if idx != win_idx && !failed_early[idx] {
            ordered.push(addr);
        }
    }
    for (idx, &addr) in addrs.iter().enumerate() {
        if idx != win_idx && failed_early[idx] {
            ordered.push(addr);
        }
    }
    ordered
}

pub async fn order_candidates_by_fast_tcp(candidates: &[Ipv4Addr], port: u16) -> Vec<Ipv4Addr> {
    if candidates.len() <= 1 {
        return candidates.to_vec();
    }
    let sock_addrs: Vec<SocketAddr> = candidates
        .iter()
        .map(|&ip| SocketAddr::new(IpAddr::V4(ip), port))
        .collect();
    order_socket_addrs_by_fast_tcp(&sock_addrs, Duration::from_millis(1800))
        .await
        .into_iter()
        .filter_map(|sa| match sa.ip() {
            IpAddr::V4(v4) => Some(v4),
            IpAddr::V6(_) => None,
        })
        .collect()
}

/// Probes candidate transparent-tunnel endpoints with a real plain-SNI verified TLS handshake
/// matching what Chromium WebView / WebView2 sends over HTTP `CONNECT`.
///
/// Any candidate that accepts TCP `SYN-ACK` but drops or resets TLS `ClientHello` is excluded
/// whenever at least one TLS-verified candidate succeeds. Once the first verified candidate wins,
/// a brief grace window collects additional fast verified backups before aborting slow/dead probes.
pub async fn order_socket_addrs_by_verified_tls(
    tls_connector: &Arc<SslConnector>,
    sni_host: &str,
    addrs: &[SocketAddr],
    tcp_timeout: Duration,
    tls_timeout: Duration,
) -> (Vec<SocketAddr>, bool) {
    if addrs.is_empty() {
        return (Vec::new(), false);
    }
    let probe_limit = addrs.len().min(6);
    let mut set = JoinSet::new();
    for &addr in addrs.iter().take(probe_limit) {
        let connector = Arc::clone(tls_connector);
        let sni = sni_host.to_string();
        set.spawn(async move {
            let Ok((tcp, _)) = net_bind::connect_tcp(addr, tcp_timeout).await else {
                return (addr, false);
            };
            let Ok(cfg) = connector.configure() else {
                return (addr, false);
            };
            let Ok(ssl) = cfg.into_ssl(&sni) else {
                return (addr, false);
            };
            let Ok(mut tls) = SslStream::new(ssl, tcp) else {
                return (addr, false);
            };
            let ok = matches!(
                timeout(tls_timeout, Pin::new(&mut tls).connect()).await,
                Ok(Ok(()))
            );
            (addr, ok)
        });
    }

    let mut winners: Vec<SocketAddr> = Vec::new();
    let mut grace_deadline: Option<Instant> = None;

    loop {
        let joined = if let Some(deadline) = grace_deadline {
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                break;
            }
            match timeout(remaining, set.join_next()).await {
                Ok(Some(res)) => res,
                Ok(None) | Err(_) => break,
            }
        } else {
            match set.join_next().await {
                Some(res) => res,
                None => break,
            }
        };

        if let Ok((addr, true)) = joined {
            if !winners.contains(&addr) {
                winners.push(addr);
            }
            if grace_deadline.is_none() {
                // Allow a brief 120ms grace window so a same-RTT second verified Cloudflare Anycast
                // IP can finish without stalling Turnstile on a slow asymmetric sibling IP.
                grace_deadline = Some(Instant::now() + Duration::from_millis(120));
            }
            if winners.len() >= 2 && (winners.len() >= 3 || winners.len() >= probe_limit) {
                break;
            }
        }
    }
    set.abort_all();

    if !winners.is_empty() {
        return (winners, true);
    }
    (
        order_socket_addrs_by_fast_tcp(addrs, Duration::from_millis(1800)).await,
        false,
    )
}

pub async fn order_candidates_by_verified_tls(
    tls_connector: &Arc<SslConnector>,
    sni_host: &str,
    candidates: &[Ipv4Addr],
    port: u16,
) -> (Vec<Ipv4Addr>, bool) {
    if candidates.is_empty() {
        return (Vec::new(), false);
    }
    let sock_addrs: Vec<SocketAddr> = candidates
        .iter()
        .map(|&ip| SocketAddr::new(IpAddr::V4(ip), port))
        .collect();
    let (ordered_addrs, verified) = order_socket_addrs_by_verified_tls(
        tls_connector,
        sni_host,
        &sock_addrs,
        Duration::from_millis(1600),
        Duration::from_millis(2000),
    )
    .await;
    let ips = ordered_addrs
        .into_iter()
        .filter_map(|sa| match sa.ip() {
            IpAddr::V4(v4) => Some(v4),
            IpAddr::V6(_) => None,
        })
        .collect();
    (ips, verified)
}

pub(crate) fn is_cloudflare_zone_host(clean_host: &str) -> bool {
    clean_host == "challenges.cloudflare.com"
        || clean_host == "cloudflare.com"
        || clean_host.ends_with(".cloudflare.com")
        || clean_host == "cloudflareinsights.com"
        || clean_host.ends_with(".cloudflareinsights.com")
}

/// Validates that an IPv4 address belongs to any official Cloudflare public Anycast range
/// (including `104.16.0.0/15`, which legitimately serves `challenges.cloudflare.com`).
pub fn is_cloudflare_anycast_ipv4(ip: Ipv4Addr) -> bool {
    if !is_valid_public_ipv4(ip) {
        return false;
    }
    let v = u32::from(ip);
    in_cidr(v, 104, 16, 0, 0, 15)
        || in_cidr(v, 173, 245, 48, 0, 20)
        || in_cidr(v, 103, 21, 244, 0, 22)
        || in_cidr(v, 103, 22, 200, 0, 22)
        || in_cidr(v, 103, 31, 4, 0, 22)
        || in_cidr(v, 141, 101, 64, 0, 18)
        || in_cidr(v, 108, 162, 192, 0, 18)
        || in_cidr(v, 190, 93, 240, 0, 20)
        || in_cidr(v, 188, 114, 96, 0, 20)
        || in_cidr(v, 197, 234, 240, 0, 22)
        || in_cidr(v, 198, 41, 128, 0, 17)
        || in_cidr(v, 162, 158, 0, 0, 15)
        || in_cidr(v, 104, 18, 0, 0, 15)
        || in_cidr(v, 104, 20, 0, 0, 14)
        || in_cidr(v, 104, 24, 0, 0, 14)
        || in_cidr(v, 172, 64, 0, 0, 13)
        || in_cidr(v, 131, 0, 72, 0, 22)
}

pub fn is_valid_public_ipv4(ip: Ipv4Addr) -> bool {
    let o = ip.octets();
    if ip.is_unspecified()
        || ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || ip.is_multicast()
        || ip.is_broadcast()
    {
        return false;
    }
    // 100.64.0.0/10 CGNAT
    if o[0] == 100 && (o[1] & 0xC0) == 64 {
        return false;
    }
    // 198.18.0.0/15 Clash / Sing-box FakeIP + benchmarking range
    if o[0] == 198 && (o[1] == 18 || o[1] == 19) {
        return false;
    }
    // RFC 5737 documentation / Surge / Loon / Shadowrocket FakeIP ranges:
    // 192.0.2.0/24 (TEST-NET-1), 198.51.100.0/24 (TEST-NET-2), 203.0.113.0/24 (TEST-NET-3)
    if (o[0] == 192 && o[1] == 0 && o[2] == 2)
        || (o[0] == 198 && o[1] == 51 && o[2] == 100)
        || (o[0] == 203 && o[1] == 0 && o[2] == 113)
    {
        return false;
    }
    // Reserved 240.0.0.0/4
    if o[0] >= 240 {
        return false;
    }
    true
}

/// Validates that an IPv6 address is a globally routable unicast address, rejecting
/// unspecified (`::`), loopback (`::1`), link-local (`fe80::/10`), multicast (`ff00::/8`),
/// ULA / sing-box IPv6 FakeIP (`fc00::/7`, e.g. `fdfe:dcba:9876::2`), and RFC 3849 (`2001:db8::/32`).
pub fn is_valid_public_ipv6(ip: std::net::Ipv6Addr) -> bool {
    let o = ip.octets();
    let is_global_unicast = (o[0] & 0xe0) == 0x20;
    let is_doc_prefix = o[0] == 0x20 && o[1] == 0x01 && o[2] == 0x0d && o[3] == 0xb8;
    is_global_unicast && !is_doc_prefix
}

fn in_cidr(val: u32, a: u8, b: u8, c: u8, d: u8, prefix: u32) -> bool {
    let base = u32::from(Ipv4Addr::new(a, b, c, d));
    let mask = if prefix == 0 { 0 } else { !0u32 << (32 - prefix) };
    (val & mask) == (base & mask)
}

/// Validates that an IPv4 address belongs to Cloudflare's public Anycast ranges that serve
/// `linux.do` (filtering both GFW-poisoned Twitter/Facebook IPs returned by domestic DoH and
/// `104.16.0.0/15` Enterprise-only nodes that return HTTP 403 error code 1034).
pub fn is_cloudflare_for_linux_do(ip: Ipv4Addr) -> bool {
    if !is_valid_public_ipv4(ip) {
        return false;
    }
    let o = ip.octets();
    if o[0] == 104 && (o[1] == 16 || o[1] == 17) {
        return false;
    }
    let v = u32::from(ip);
    in_cidr(v, 173, 245, 48, 0, 20)
        || in_cidr(v, 103, 21, 244, 0, 22)
        || in_cidr(v, 103, 22, 200, 0, 22)
        || in_cidr(v, 103, 31, 4, 0, 22)
        || in_cidr(v, 141, 101, 64, 0, 18)
        || in_cidr(v, 108, 162, 192, 0, 18)
        || in_cidr(v, 190, 93, 240, 0, 20)
        || in_cidr(v, 188, 114, 96, 0, 20)
        || in_cidr(v, 197, 234, 240, 0, 22)
        || in_cidr(v, 198, 41, 128, 0, 17)
        || in_cidr(v, 162, 158, 0, 0, 15)
        || in_cidr(v, 104, 18, 0, 0, 15)
        || in_cidr(v, 104, 20, 0, 0, 14)
        || in_cidr(v, 104, 24, 0, 0, 14)
        || in_cidr(v, 172, 64, 0, 0, 13)
        || in_cidr(v, 131, 0, 72, 0, 22)
}

fn same_cf_prefix16(a: Ipv4Addr, b: Ipv4Addr) -> bool {
    let ao = a.octets();
    let bo = b.octets();
    ao[0] == bo[0] && ao[1] == bo[1]
}

#[cfg(test)]
fn all_share_same_prefix16(candidates: &[Ipv4Addr]) -> bool {
    let Some(&first) = candidates.first() else {
        return false;
    };
    candidates.len() >= 2 && candidates.iter().all(|&ip| same_cf_prefix16(first, ip))
}

/// Orders candidate IPs so healthy IPs from distinct `/16` Cloudflare prefixes lead the slice,
/// followed by additional healthy IPs, with recently degraded IPs pushed to the tail.
pub(crate) fn order_candidates_by_diversity(
    candidates: &[Ipv4Addr],
    degraded: &HashMap<Ipv4Addr, Instant>,
) -> Vec<Ipv4Addr> {
    let mut healthy_first_per_prefix: Vec<Ipv4Addr> = Vec::new();
    let mut healthy_same_prefix: Vec<Ipv4Addr> = Vec::new();
    let mut seen_prefixes: Vec<(u8, u8)> = Vec::new();
    let mut bad_tail: Vec<Ipv4Addr> = Vec::new();

    for &ip in candidates {
        if degraded.contains_key(&ip) {
            if !bad_tail.contains(&ip) {
                bad_tail.push(ip);
            }
            continue;
        }
        let o = ip.octets();
        let prefix = (o[0], o[1]);
        if !seen_prefixes.contains(&prefix) {
            seen_prefixes.push(prefix);
            healthy_first_per_prefix.push(ip);
        } else {
            healthy_same_prefix.push(ip);
        }
    }

    let mut ordered = Vec::with_capacity(candidates.len());
    ordered.extend(healthy_first_per_prefix);
    ordered.extend(healthy_same_prefix);
    ordered.extend(bad_tail);
    ordered
}

/// Returns the previous sticky IP when a bootstrap refresh may keep it: it is still among the
/// fresh candidates and is not currently degraded.
fn keep_previous_sticky_ip(
    previous: Option<Ipv4Addr>,
    candidates: &[Ipv4Addr],
    degraded: &HashMap<Ipv4Addr, Instant>,
) -> Option<Ipv4Addr> {
    previous.filter(|ip| candidates.contains(ip) && !degraded.contains_key(ip))
}

fn rotate_cached_sticky_ip(
    cached: &mut EchBootstrap,
    degraded: &HashMap<Ipv4Addr, Instant>,
) -> Option<Ipv4Addr> {
    if cached.candidates.len() <= 1 {
        return None;
    }
    let current = cached.sticky_ip;
    let len = cached.candidates.len();
    let pos = cached
        .candidates
        .iter()
        .position(|&ip| ip == current)
        .unwrap_or(0);

    // 1. Prefer a non-degraded candidate in a distinct `/16` prefix from the failed IP.
    for step in 1..len {
        let cand = cached.candidates[(pos + step) % len];
        if !degraded.contains_key(&cand) && !same_cf_prefix16(cand, current) {
            cached.sticky_ip = cand;
            return Some(cand);
        }
    }
    // 2. Fall back to any non-degraded candidate different from current.
    for step in 1..len {
        let cand = cached.candidates[(pos + step) % len];
        if !degraded.contains_key(&cand) {
            cached.sticky_ip = cand;
            return Some(cand);
        }
    }
    // 3. All candidates are degraded: still prefer a different `/16` prefix before circular next.
    for step in 1..len {
        let cand = cached.candidates[(pos + step) % len];
        if !same_cf_prefix16(cand, current) {
            cached.sticky_ip = cand;
            return Some(cand);
        }
    }
    let next = cached.candidates[(pos + 1) % len];
    cached.sticky_ip = next;
    Some(next)
}

pub(crate) fn extract_http1_body(raw: &[u8]) -> Result<Vec<u8>, String> {
    let Some(hdr_end) = raw.windows(4).position(|w| w == b"\r\n\r\n") else {
        return Err("incomplete HTTP/1.1 DoH response".to_string());
    };
    let head = std::str::from_utf8(&raw[..hdr_end]).unwrap_or("");
    let status_line = head.lines().next().unwrap_or("");
    if !status_line.contains(" 200 ") {
        return Err(format!("non-200 DoH status: {status_line}"));
    }
    let body = &raw[hdr_end + 4..];
    if head
        .to_ascii_lowercase()
        .contains("transfer-encoding: chunked")
    {
        return decode_chunked_body(body);
    }
    Ok(body.to_vec())
}

fn decode_chunked_body(raw: &[u8]) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    while pos < raw.len() {
        let Some(rel_crlf) = raw[pos..].windows(2).position(|w| w == b"\r\n") else {
            return Err("malformed chunked header".to_string());
        };
        let line = std::str::from_utf8(&raw[pos..pos + rel_crlf])
            .map_err(|_| "invalid chunked size line".to_string())?;
        let hex_len = line.split(';').next().unwrap_or("").trim();
        let chunk_len = usize::from_str_radix(hex_len, 16)
            .map_err(|_| format!("invalid chunk len '{hex_len}'"))?;
        pos += rel_crlf + 2;
        if chunk_len == 0 {
            return Ok(out);
        }
        let end = pos.checked_add(chunk_len).ok_or("chunk overflow")?;
        if end + 2 > raw.len() {
            return Err("truncated chunked body".to_string());
        }
        out.extend_from_slice(&raw[pos..end]);
        pos = end + 2;
    }
    Ok(out)
}

/// Encodes a standard RFC 1035 / RFC 8484 DNS query wire packet.
pub fn build_dns_query(domain: &str, qtype: u16) -> Vec<u8> {
    let mut buf = Vec::with_capacity(64);
    // Header: ID = 0 (recommended by RFC 8484), RD = 1, QDCOUNT = 1
    buf.extend_from_slice(&[
        0x00, 0x00, // ID
        0x01, 0x00, // Flags: standard query with RD
        0x00, 0x01, // QDCOUNT
        0x00, 0x00, // ANCOUNT
        0x00, 0x00, // NSCOUNT
        0x00, 0x00, // ARCOUNT
    ]);
    for label in domain.trim_end_matches('.').split('.') {
        let bytes = label.as_bytes();
        let len = bytes.len().min(63);
        buf.push(len as u8);
        buf.extend_from_slice(&bytes[..len]);
    }
    buf.push(0x00);
    buf.extend_from_slice(&qtype.to_be_bytes());
    buf.extend_from_slice(&1u16.to_be_bytes()); // QCLASS = IN
    buf
}

/// Parses an RFC 1035 / RFC 9460 DNS response wire packet for `A` (Type 1) and
/// `HTTPS` (Type 65) `EchConfigList` (SvcParam key=5) / `ipv4hint` (key=4) records.
pub fn parse_dns_response(pkt: &[u8]) -> Result<ParsedDnsResponse, String> {
    if pkt.len() < 12 {
        return Err("dns packet shorter than header".to_string());
    }
    let rcode = pkt[3] & 0x0F;
    let qdcount = u16::from_be_bytes([pkt[4], pkt[5]]) as usize;
    let ancount = u16::from_be_bytes([pkt[6], pkt[7]]) as usize;

    let mut off = 12usize;
    for _ in 0..qdcount {
        off = skip_dns_name(pkt, off)?;
        off = off.checked_add(4).ok_or("dns question truncated")?;
        if off > pkt.len() {
            return Err("dns question past packet end".to_string());
        }
    }

    let mut out = ParsedDnsResponse {
        rcode,
        ..ParsedDnsResponse::default()
    };
    if rcode != 0 {
        out.min_ttl_secs = 60;
        return Ok(out);
    }
    let mut min_ttl = u32::MAX;

    for _ in 0..ancount {
        if off >= pkt.len() {
            break;
        }
        off = skip_dns_name(pkt, off)?;
        if off + 10 > pkt.len() {
            return Err("dns rr header truncated".to_string());
        }
        let rtype = u16::from_be_bytes([pkt[off], pkt[off + 1]]);
        let rclass = u16::from_be_bytes([pkt[off + 2], pkt[off + 3]]);
        let ttl = u32::from_be_bytes([pkt[off + 4], pkt[off + 5], pkt[off + 6], pkt[off + 7]]);
        let rdlength = u16::from_be_bytes([pkt[off + 8], pkt[off + 9]]) as usize;
        off += 10;
        let rdend = off.checked_add(rdlength).ok_or("dns rdata overflow")?;
        if rdend > pkt.len() {
            return Err("dns rdata truncated".to_string());
        }
        let rdata = &pkt[off..rdend];
        off = rdend;

        if rclass != 1 {
            continue;
        }
        min_ttl = min_ttl.min(ttl);

        match rtype {
            QTYPE_A if rdata.len() == 4 => {
                out.ipv4
                    .push(Ipv4Addr::new(rdata[0], rdata[1], rdata[2], rdata[3]));
            }
            QTYPE_HTTPS => {
                parse_https_svcb_rdata(rdata, &mut out);
            }
            _ => {}
        }
    }

    out.min_ttl_secs = if min_ttl == u32::MAX { 180 } else { min_ttl };
    Ok(out)
}

fn parse_https_svcb_rdata(rdata: &[u8], out: &mut ParsedDnsResponse) {
    if rdata.len() < 3 {
        return;
    }
    // 2 bytes SvcPriority + TargetName (uncompressed in SVCB per RFC 9460 §2.2, allow pointer gracefully)
    let priority = u16::from_be_bytes([rdata[0], rdata[1]]);
    if priority == 0 {
        return; // AliasMode carries no SvcParams
    }
    let Ok(mut pos) = skip_dns_name(rdata, 2) else {
        return;
    };
    while pos + 4 <= rdata.len() {
        let key = u16::from_be_bytes([rdata[pos], rdata[pos + 1]]);
        let val_len = u16::from_be_bytes([rdata[pos + 2], rdata[pos + 3]]) as usize;
        pos += 4;
        if pos + val_len > rdata.len() {
            break;
        }
        let val = &rdata[pos..pos + val_len];
        pos += val_len;
        if key == SVC_PARAM_ECH && !val.is_empty() {
            out.ech_configs.push(val.to_vec());
        } else if key == SVC_PARAM_IPV4HINT {
            for chunk in val.chunks_exact(4) {
                out.ipv4_hints
                    .push(Ipv4Addr::new(chunk[0], chunk[1], chunk[2], chunk[3]));
            }
        }
    }
}

fn skip_dns_name(pkt: &[u8], mut off: usize) -> Result<usize, String> {
    let mut jumped = 0usize;
    loop {
        if off >= pkt.len() {
            return Err("dns name out of bounds".to_string());
        }
        let len = pkt[off];
        if len == 0 {
            return Ok(off + 1);
        }
        if (len & 0xC0) == 0xC0 {
            if off + 1 >= pkt.len() {
                return Err("dns compression pointer truncated".to_string());
            }
            return Ok(off + 2);
        }
        if (len & 0xC0) != 0 {
            return Err("invalid dns label bits".to_string());
        }
        let step = 1usize + len as usize;
        off = off.checked_add(step).ok_or("dns name offset overflow")?;
        jumped += 1;
        if jumped > 128 {
            return Err("dns name too deep".to_string());
        }
    }
}

#[cfg(test)]
mod resolver_tests {
    use super::*;
    use base64::Engine;

    #[test]
    fn bootstrap_failure_is_limited_to_overlapping_lookups_on_the_same_network() {
        let request = Instant::now();
        let failure = BootstrapFailure {
            network_gen: 2,
            finished_at: request + Duration::from_millis(50),
            error: "fixture offline".into(),
        };
        assert!(failure.covers(2, request));
        assert!(!failure.covers(3, request));
        assert!(!failure.covers(2, failure.finished_at));
        assert!(!failure.covers(2, failure.finished_at + Duration::from_millis(1)));
    }

    #[test]
    fn hints_alone_cannot_win_an_ech_race() {
        let resolver = DohResolver::new().unwrap();
        let mut response = ParsedDnsResponse {
            ipv4_hints: vec![CURATED_CF_IPS[0]],
            ..Default::default()
        };
        assert!(resolver.usable_response(DnsGoal::AddressHints, &mut response));
        assert!(!resolver.usable_response(DnsGoal::Ech, &mut response));
        assert!(!resolver.usable_response(DnsGoal::Ipv4, &mut response));
    }

    #[test]
    fn malformed_configs_are_removed_before_selecting_or_caching_an_answer() {
        let resolver = DohResolver::new().unwrap();
        let mut response = ParsedDnsResponse {
            ech_configs: vec![vec![0xfe, 13, 255, 255, 255], vec![0, 5, 0xfe, 13, 0, 1, 0]],
            ..Default::default()
        };
        assert!(!resolver.usable_response(DnsGoal::Ech, &mut response));
        let valid = base64::engine::general_purpose::STANDARD
            .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
            .unwrap();
        response.ech_configs = vec![vec![0], valid.clone()];
        assert!(resolver.usable_response(DnsGoal::Ech, &mut response));
        assert_eq!(response.ech_configs, vec![valid]);
    }

    #[test]
    fn all_share_same_prefix16_detects_single_subnet_clusters() {
        assert!(!all_share_same_prefix16(&[]));
        assert!(!all_share_same_prefix16(&[Ipv4Addr::new(104, 16, 123, 96)]));
        assert!(all_share_same_prefix16(&[
            Ipv4Addr::new(104, 16, 123, 96),
            Ipv4Addr::new(104, 16, 124, 96),
        ]));
        assert!(!all_share_same_prefix16(&[
            Ipv4Addr::new(104, 16, 123, 96),
            Ipv4Addr::new(172, 66, 166, 61),
        ]));
    }

    #[tokio::test]
    async fn order_socket_addrs_by_verified_tls_excludes_tcp_open_tls_blackhole() {
        use boring2::ssl::SslAcceptor;
        use tokio::net::TcpListener;

        let (ca_cert_pem, ca_key_pem) = crate::ca::generate_root_ca_pem().unwrap();
        let ca = crate::ca::CaAuthority::from_pem(&ca_cert_pem, &ca_key_pem).unwrap();
        let leaf = ca.leaf_for_host("challenges.cloudflare.com").unwrap();
        let mut acceptor_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
        acceptor_builder.set_certificate(&leaf.cert).unwrap();
        let _ = acceptor_builder.add_extra_chain_cert(ca.root_cert().clone());
        acceptor_builder.set_private_key(&leaf.key).unwrap();
        acceptor_builder.check_private_key().unwrap();
        let leaf_acceptor: SslAcceptor = acceptor_builder.build();

        let mut builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
        builder.set_verify(SslVerifyMode::PEER);
        let mut store = X509StoreBuilder::new().unwrap();
        store
            .add_cert(X509::from_pem(ca_cert_pem.as_bytes()).unwrap())
            .unwrap();
        builder.set_cert_store(store.build());
        let connector = Arc::new(builder.build());

        // Blackhole 1: accepts TCP immediately and drops the socket before TLS ServerHello.
        let blackhole_drop = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let drop_addr = blackhole_drop.local_addr().unwrap();
        let drop_task = tokio::spawn(async move {
            if let Ok((stream, _)) = blackhole_drop.accept().await {
                drop(stream);
            }
        });

        // Blackhole 2: accepts TCP immediately and silently stalls without replying.
        let blackhole_stall = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let stall_addr = blackhole_stall.local_addr().unwrap();
        let stall_task = tokio::spawn(async move {
            if let Ok((_stream, _)) = blackhole_stall.accept().await {
                tokio::time::sleep(Duration::from_secs(5)).await;
            }
        });

        // Healthy TLS server: slightly delayed, completes verified TLS for challenges.cloudflare.com.
        let healthy = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let healthy_addr = healthy.local_addr().unwrap();
        let healthy_task = tokio::spawn(async move {
            if let Ok((stream, _)) = healthy.accept().await {
                tokio::time::sleep(Duration::from_millis(40)).await;
                let ssl = boring2::ssl::Ssl::new(leaf_acceptor.context()).unwrap();
                let mut tls = SslStream::new(ssl, stream).unwrap();
                let _ = Pin::new(&mut tls).accept().await;
            }
        });

        let (ordered, verified) = order_socket_addrs_by_verified_tls(
            &connector,
            "challenges.cloudflare.com",
            &[drop_addr, stall_addr, healthy_addr],
            Duration::from_millis(400),
            Duration::from_millis(500),
        )
        .await;

        assert!(verified, "healthy TLS candidate must verify cleanly");
        assert_eq!(
            ordered,
            vec![healthy_addr],
            "TCP-open/TLS-blackholed candidates must be excluded from verified winners"
        );

        drop_task.abort();
        stall_task.abort();
        healthy_task.abort();

        // When ZERO candidates speak valid TLS, fallback returns TCP-ordered candidates with verified = false.
        let tcp_only = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tcp_only_addr = tcp_only.local_addr().unwrap();
        let tcp_only_task = tokio::spawn(async move {
            for _ in 0..2 {
                if let Ok((stream, _)) = tcp_only.accept().await {
                    drop(stream);
                }
            }
        });

        let (fallback, fallback_verified) = order_socket_addrs_by_verified_tls(
            &connector,
            "challenges.cloudflare.com",
            &[tcp_only_addr],
            Duration::from_millis(300),
            Duration::from_millis(300),
        )
        .await;
        assert!(!fallback_verified);
        assert_eq!(fallback, vec![tcp_only_addr]);
        tcp_only_task.abort();
    }

    #[test]
    fn ech_cache_classification_serves_stale_within_cap_only_on_same_network() {
        let mk = |age: Duration, network_gen: u64, list: Vec<u8>| EchBootstrap {
            ech_config_list: list,
            sticky_ip: Ipv4Addr::new(104, 18, 10, 118),
            candidates: vec![Ipv4Addr::new(104, 18, 10, 118)],
            network_gen,
            fetched_at: Instant::now().checked_sub(age).unwrap_or_else(Instant::now),
            ttl: Duration::from_secs(300),
        };
        assert_eq!(classify_ech_cache(&mk(Duration::ZERO, 7, vec![1]), 7), EchCacheUse::Fresh);
        if Instant::now().checked_sub(Duration::from_secs(301)).is_some() {
            assert_eq!(
                classify_ech_cache(&mk(Duration::from_secs(301), 7, vec![1]), 7),
                EchCacheUse::Stale
            );
        }
        if Instant::now().checked_sub(ECH_CACHE_MAX_STALE).is_some() {
            assert_eq!(
                classify_ech_cache(&mk(ECH_CACHE_MAX_STALE, 7, vec![1]), 7),
                EchCacheUse::Unusable
            );
        }
        // Another network generation or an empty config is never served, stale or not.
        assert_eq!(classify_ech_cache(&mk(Duration::ZERO, 6, vec![1]), 7), EchCacheUse::Unusable);
        assert_eq!(classify_ech_cache(&mk(Duration::ZERO, 7, Vec::new()), 7), EchCacheUse::Unusable);
    }

    #[test]
    fn bootstrap_refresh_keeps_healthy_sticky_ip_still_in_answer_set() {
        let a = Ipv4Addr::new(104, 18, 10, 118);
        let b = Ipv4Addr::new(172, 66, 166, 61);
        let gone = Ipv4Addr::new(104, 20, 16, 234);
        let none = HashMap::new();
        assert_eq!(keep_previous_sticky_ip(Some(a), &[b, a], &none), Some(a));
        assert_eq!(keep_previous_sticky_ip(Some(gone), &[a, b], &none), None);
        assert_eq!(keep_previous_sticky_ip(None, &[a, b], &none), None);
        let mut degraded = HashMap::new();
        degraded.insert(a, Instant::now() + Duration::from_secs(60));
        assert_eq!(keep_previous_sticky_ip(Some(a), &[a, b], &degraded), None);
    }

    #[test]
    fn unverified_cloudflare_probe_cache_outlives_old_15s_window() {
        assert!(UNVERIFIED_CF_HOST_CACHE_TTL >= Duration::from_secs(5 * 60));
        assert!(HOST_CACHE_CF_MIN_TTL_SECS >= 300);
    }

    #[test]
    fn host_cache_swr_serves_stale_on_same_network_and_excludes_nxdomain_or_network_change() {
        let now = Instant::now();
        let fresh = HostCacheEntry {
            ips: vec![Ipv4Addr::new(104, 18, 94, 41)],
            network_gen: 9,
            expires_at: now + Duration::from_secs(60),
            stale_until: now + HOST_CACHE_MAX_STALE,
        };
        assert_eq!(classify_host_cache(&fresh, 9, now), HostCacheUse::Fresh);
        assert_eq!(
            classify_host_cache(&fresh, 9, now + Duration::from_secs(61)),
            HostCacheUse::Stale
        );
        assert_eq!(
            classify_host_cache(&fresh, 9, now + HOST_CACHE_MAX_STALE + Duration::from_secs(1)),
            HostCacheUse::Unusable
        );
        // Network generation change must immediately invalidate stale & fresh entries.
        assert_eq!(classify_host_cache(&fresh, 10, now), HostCacheUse::Unusable);
        // Negative NXDOMAIN cache (empty ips) must never serve stale past expires_at.
        let nx = HostCacheEntry {
            ips: Vec::new(),
            network_gen: 9,
            expires_at: now + Duration::from_secs(60),
            stale_until: now + HOST_CACHE_MAX_STALE,
        };
        assert_eq!(classify_host_cache(&nx, 9, now), HostCacheUse::Fresh);
        assert_eq!(
            classify_host_cache(&nx, 9, now + Duration::from_secs(61)),
            HostCacheUse::Unusable
        );
    }

    #[test]
    fn challenge_penalty_ttl_outlives_transport_ttl_and_is_never_shortened() {
        let resolver = DohResolver::new().unwrap();
        let bad_ip = Ipv4Addr::new(104, 18, 10, 118);
        resolver.mark_sticky_ip_degraded_with_ttl(bad_ip, CHALLENGE_DEGRADED_STICKY_IP_TTL);
        let long_exp = *resolver.snapshot_active_degraded_ips().get(&bad_ip).unwrap();
        // A subsequent shorter 120s transport mark must NEVER shorten the 30-minute challenge penalty
        resolver.mark_sticky_ip_degraded(bad_ip);
        let after_short_exp = *resolver.snapshot_active_degraded_ips().get(&bad_ip).unwrap();
        assert!(after_short_exp >= long_exp);
        assert!(
            after_short_exp.saturating_duration_since(Instant::now())
                > Duration::from_secs(25 * 60)
        );
    }
}
