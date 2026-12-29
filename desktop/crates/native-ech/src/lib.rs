#![allow(
    clippy::chunks_exact_to_as_chunks,
    clippy::collapsible_match,
    clippy::manual_pattern_char_comparison,
    clippy::missing_safety_doc,
    clippy::needless_return,
    clippy::not_unsafe_ptr_arg_deref,
    clippy::type_complexity,
    clippy::unnecessary_cast,
    clippy::unnecessary_lazy_evaluations,
    clippy::useless_conversion
)]
pub mod ca;
pub mod doh;
pub mod net_bind;
pub mod net_probe;
pub mod proxy;
#[cfg(any(target_os = "android", test))]
mod session_evidence;
pub mod tls_upstream;

use std::sync::{Arc, OnceLock};

use parking_lot::Mutex;
use serde::Serialize;
use tokio::runtime::Runtime;

use crate::ca::CaAuthority;
use crate::doh::DohResolver;
use crate::proxy::GatewayServer;
use crate::tls_upstream::UpstreamPool;

struct GatewayState {
    server: GatewayServer,
    ca: Arc<CaAuthority>,
    doh: Arc<DohResolver>,
    upstream: Arc<UpstreamPool>,
    bypass_vpn: bool,
    net_handle: u64,
}

static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static GATEWAY: OnceLock<Mutex<Option<GatewayState>>> = OnceLock::new();
static LAST_ERROR: OnceLock<Mutex<String>> = OnceLock::new();

fn runtime() -> Result<&'static Runtime, String> {
    if let Some(rt) = RUNTIME.get() {
        return Ok(rt);
    }
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .thread_name("lindo-ech")
        .enable_all()
        .build()
        .map_err(|e| format!("tokio runtime init: {e}"))?;
    let _ = RUNTIME.set(rt);
    RUNTIME
        .get()
        .ok_or_else(|| "tokio runtime unavailable".to_string())
}

fn gateway_lock() -> &'static Mutex<Option<GatewayState>> {
    GATEWAY.get_or_init(|| Mutex::new(None))
}

fn set_last_error(msg: impl Into<String>) {
    let lock = LAST_ERROR.get_or_init(|| Mutex::new(String::new()));
    *lock.lock() = msg.into();
}

fn last_error_string() -> String {
    LAST_ERROR
        .get_or_init(|| Mutex::new(String::new()))
        .lock()
        .clone()
}

#[derive(Serialize)]
struct GeneratedCaPayload {
    #[serde(rename = "certPem")]
    cert_pem: String,
    #[serde(rename = "keyPem")]
    key_pem: String,
    #[serde(rename = "spkiSha256")]
    spki_sha256: String,
}

#[derive(Serialize)]
struct GatewayStatusPayload {
    active: bool,
    #[serde(rename = "listenPort")]
    listen_port: u16,
    #[serde(rename = "routeMode")]
    route_mode: String,
    #[serde(rename = "stickyIp")]
    sticky_ip: String,
    #[serde(rename = "bypassVpnRequested")]
    bypass_vpn_requested: bool,
    #[serde(rename = "bypassVpnBound")]
    bypass_vpn_bound: bool,
    #[serde(rename = "netHandle")]
    net_handle: u64,
    #[serde(rename = "networkGen")]
    network_gen: u64,
    #[serde(rename = "echHandshakeCount")]
    ech_handshake_count: u64,
    #[serde(rename = "lastEchAccepted")]
    last_ech_accepted: bool,
    #[serde(rename = "lastBindErrno")]
    last_bind_errno: i32,
    #[cfg(any(windows, test))]
    #[serde(rename = "forumProxyStage", skip_serializing_if = "Option::is_none")]
    forum_proxy_stage: Option<&'static str>,
    #[serde(rename = "lastError")]
    last_error: String,
}

pub fn generate_ca_json() -> Result<String, String> {
    let (cert_pem, key_pem) = ca::generate_root_ca_pem()?;
    let ca = CaAuthority::from_pem(&cert_pem, &key_pem)?;
    let spki_sha256 = ca.spki_sha256_base64()?;
    serde_json::to_string(&GeneratedCaPayload {
        cert_pem,
        key_pem,
        spki_sha256,
    })
    .map_err(|e| format!("serialize ca json: {e}"))
}

pub fn start_gateway(
    cert_pem: &str,
    key_pem: &str,
    net_handle: u64,
    bypass_vpn: bool,
) -> Result<u16, String> {
    start_gateway_with_mode(
        cert_pem,
        key_pem,
        net_handle,
        bypass_vpn,
        proxy::GatewayRouteMode::EchDirect,
    )
}

pub fn start_gateway_with_mode(
    cert_pem: &str,
    key_pem: &str,
    net_handle: u64,
    bypass_vpn: bool,
    initial_mode: proxy::GatewayRouteMode,
) -> Result<u16, String> {
    let rt = runtime()?;
    let ca = CaAuthority::from_pem(cert_pem, key_pem)?;
    let doh = DohResolver::new()?;
    let upstream = UpstreamPool::new(Arc::clone(&doh))?;

    let mut guard = gateway_lock().lock();
    upstream.set_chromium_major(tls_upstream::chromium_major_version());
    let server = GatewayServer::start_on_runtime(
        rt.handle(),
        Arc::clone(&ca),
        Arc::clone(&doh),
        Arc::clone(&upstream),
    )?;
    server.set_route_mode(initial_mode.clone());
    net_bind::update_network(net_handle, bypass_vpn);
    if let Some(mut old) = guard.take() {
        old.server.stop();
    }
    tls_upstream::reset_ech_handshake_stats();
    let port = server.listen_port;

    // Warm up DoH ECH + sticky Cloudflare IP + Turnstile host asynchronously ONLY in `EchDirect`.
    if initial_mode == proxy::GatewayRouteMode::EchDirect {
        let doh_warm = Arc::clone(&doh);
        rt.spawn(async move {
            let _ = tokio::join!(
                doh_warm.get_ech_and_sticky_ip(),
                doh_warm.resolve_clean_a("challenges.cloudflare.com")
            );
        });
    }

    *guard = Some(GatewayState {
        server,
        ca,
        doh,
        upstream,
        bypass_vpn,
        net_handle,
    });
    set_last_error("");
    Ok(port)
}

pub fn stop_gateway() {
    if let Some(mut old) = gateway_lock().lock().take() {
        old.server.stop();
    }
    tls_upstream::reset_ech_handshake_stats();
}

pub fn update_network(net_handle: u64, bypass_vpn: bool) {
    let changed = net_bind::update_network(net_handle, bypass_vpn);
    let doh_to_warm = {
        let mut guard = gateway_lock().lock();
        if let Some(ref mut state) = *guard {
            state.net_handle = net_handle;
            state.bypass_vpn = bypass_vpn;
            state.upstream.clear_h2_pool();
            if changed {
                state.doh.clear_degraded_ips();
            }
            if changed && state.server.route_mode() == proxy::GatewayRouteMode::EchDirect {
                Some(Arc::clone(&state.doh))
            } else {
                None
            }
        } else {
            None
        }
    };
    if let Some(doh) = doh_to_warm {
        if let Ok(rt) = runtime() {
            rt.spawn(async move {
                let _ = tokio::join!(
                    doh.get_ech_and_sticky_ip(),
                    doh.resolve_clean_a("challenges.cloudflare.com")
                );
            });
        }
    }
}

/// Non-blocking pre-warm of `challenges.cloudflare.com` into `DohResolver::host_cache` when the
/// gateway is active in `EchDirect` mode, so Turnstile's first `CONNECT` hits a warm TLS-verified
/// IP in 0ms instead of blocking on cold DoH + TLS probing.
pub fn prewarm_challenge_host() {
    let doh_to_warm = {
        let guard = gateway_lock().lock();
        guard
            .as_ref()
            .filter(|state| state.server.route_mode() == proxy::GatewayRouteMode::EchDirect)
            .map(|state| Arc::clone(&state.doh))
    };
    if let Some(doh) = doh_to_warm {
        if let Ok(rt) = runtime() {
            rt.spawn(async move {
                let _ = doh.resolve_clean_a("challenges.cloudflare.com").await;
            });
        }
    }
}

/// Notifies the active ECH gateway that the host's underlying network route/interface/proxy changed
/// even when `(net_handle, bypass_vpn)` or `GatewayRouteMode` stayed identical (e.g., Desktop Wi-Fi switch).
/// Bumps `NETWORK_GEN`, evicts dead pooled HTTP/2 sessions, and warms DoH ECH + sticky IP in background when in `EchDirect`.
pub fn notify_network_changed() {
    let meta = {
        let guard = gateway_lock().lock();
        guard.as_ref().map(|g| {
            g.server.abort_active_tunnels();
            (
                g.net_handle,
                g.bypass_vpn,
                g.server.route_mode() == proxy::GatewayRouteMode::EchDirect,
                Arc::clone(&g.doh),
                Arc::clone(&g.upstream),
            )
        })
    };
    if let Some((handle, bypass, is_ech_direct, doh, upstream)) = meta {
        // A real network/route switch moves to a fresh path; clear prior-network degraded IPs
        // (matching `update_network`) instead of blacklisting a previously healthy edge IP.
        doh.clear_degraded_ips();
        net_bind::update_network(handle, bypass);
        upstream.clear_h2_pool();
        if is_ech_direct {
            if let Ok(rt) = runtime() {
                rt.spawn(async move {
                    let _ = doh.get_ech_and_sticky_ip().await;
                });
            }
        }
    } else {
        net_bind::update_network(net_bind::physical_handle(), net_bind::bypass_vpn());
    }
}

pub fn set_browser_major_version(major: u32) {
    tls_upstream::set_chromium_major_version(major);
    let upstream = gateway_lock()
        .lock()
        .as_ref()
        .map(|state| Arc::clone(&state.upstream));
    if let Some(upstream) = upstream {
        upstream.set_chromium_major(major);
    }
}

/// Registers an extra host (and its subdomains) for local TLS MITM + ECH upstream.
pub fn add_mitm_host(host: &str) {
    proxy::add_mitm_host(host);
}

pub(crate) fn verify_leaf_der_checked(leaf_der: &[u8], expected_host: &str) -> bool {
    if leaf_der.is_empty() || leaf_der.len() > 65_536 || expected_host.is_empty() {
        return false;
    }
    proxy::should_mitm_host(expected_host) && verify_leaf_der(leaf_der, expected_host)
}

pub fn verify_leaf_der(leaf_der: &[u8], expected_host: &str) -> bool {
    let ca_opt = gateway_lock().lock().as_ref().and_then(|g| {
        if g.server.route_mode().uses_local_tls_mitm() {
            Some(Arc::clone(&g.ca))
        } else {
            None
        }
    });
    let Some(ca) = ca_opt else {
        return false;
    };
    ca.verify_leaf_der(leaf_der, expected_host)
}

pub fn set_gateway_route_mode(mode: proxy::GatewayRouteMode) -> bool {
    let (has_gateway, updated) = {
        let guard = gateway_lock().lock();
        if let Some(ref state) = *guard {
            let upd = if state.server.route_mode() != mode {
                let warm_doh = if mode == proxy::GatewayRouteMode::EchDirect {
                    Some(Arc::clone(&state.doh))
                } else {
                    None
                };
                state.server.set_route_mode(mode);
                state.upstream.clear_h2_pool();
                Some((state.net_handle, state.bypass_vpn, warm_doh))
            } else {
                None
            };
            (true, upd)
        } else {
            (false, None)
        }
    };
    if let Some((handle, bypass, warm_doh)) = updated {
        net_bind::update_network(handle, bypass);
        if let Some(doh) = warm_doh {
            if let Ok(rt) = runtime() {
                rt.spawn(async move {
                    let _ = doh.get_ech_and_sticky_ip().await;
                });
            }
        }
    }
    has_gateway
}

pub fn current_ca_spki_sha256() -> String {
    let ca_opt = gateway_lock().lock().as_ref().map(|g| Arc::clone(&g.ca));
    ca_opt
        .and_then(|ca| ca.spki_sha256_base64().ok())
        .unwrap_or_default()
}

/// Returns the PEM-encoded leaf certificate cached/minted by the active ECH gateway's `CaAuthority`
/// for `host` (if `should_mitm_host(host)` holds), allowing WebKitGTK (`allow_tls_certificate_for_host`)
/// to pin the exact leaf certificate per host without trusting a global Root CA.
pub fn mint_active_gateway_leaf_pem(host: &str) -> Option<String> {
    if !proxy::should_mitm_host(host) {
        return None;
    }
    let ca = gateway_lock().lock().as_ref().map(|g| Arc::clone(&g.ca))?;
    let leaf = ca.leaf_for_host(host).ok()?;
    let pem_bytes = leaf.cert.to_pem().ok()?;
    String::from_utf8(pem_bytes).ok()
}

pub fn current_gateway_port() -> u16 {
    gateway_lock()
        .lock()
        .as_ref()
        .map(|g| g.server.listen_port)
        .unwrap_or(0)
}

pub fn current_gateway_route_mode() -> Option<proxy::GatewayRouteMode> {
    gateway_lock()
        .lock()
        .as_ref()
        .map(|g| g.server.route_mode())
}

/// Rotates `sticky_ip` away from the degraded Cloudflare edge IP, evicts the pooled HTTP/2 sessions
/// pinned to that edge, and re-races healthy candidates in background when in `EchDirect` mode
/// (behind the existing `nativeRotateStickyIp` JNI entry point).
///
/// An edge rotation is NOT a network change: it deliberately leaves `NETWORK_GEN` alone so in-flight
/// forum handshakes to other edges, DoH lookups and Turnstile tunnel resolution keep running. Real
/// NIC/route changes go through `update_network` / `notify_network_changed` / route-mode switches,
/// which still bump the generation globally.
pub fn rotate_sticky_ip() {
    rotate_sticky_ip_with_ttl(doh::DEGRADED_STICKY_IP_TTL);
}

/// Rotates `sticky_ip` away from a Cloudflare Anycast edge that repeatedly triggered short-interval
/// `HTTP 429 [cf-mitigated: challenge]`, penalizing that edge IP for 30 minutes (`CHALLENGE_DEGRADED_STICKY_IP_TTL`)
/// so subsequent DoH re-races do not immediately snap back to the lowest-ping high-friction edge.
pub fn rotate_sticky_ip_for_challenge() {
    rotate_sticky_ip_with_ttl(doh::CHALLENGE_DEGRADED_STICKY_IP_TTL);
}

fn rotate_sticky_ip_with_ttl(degraded_ttl: std::time::Duration) {
    let meta = {
        let guard = gateway_lock().lock();
        guard.as_ref().map(|g| {
            (
                g.server.route_mode() == proxy::GatewayRouteMode::EchDirect,
                Arc::clone(&g.doh),
                Arc::clone(&g.upstream),
            )
        })
    };
    if let Some((is_ech_direct, doh, upstream)) = meta {
        if !is_ech_direct {
            // No sticky edge exists on system routes; just start from fresh sessions.
            upstream.clear_h2_pool();
            return;
        }
        let rotated = match doh.rotate_current_sticky_ip_with_ttl_sync(degraded_ttl) {
            Some((rotated_away, _next)) => {
                upstream.evict_h2_senders_for_edge_ip(rotated_away);
                true
            }
            None => {
                // No usable bootstrap for this network yet: still remember the edge as degraded
                // so the pending bootstrap avoids it, and drop its pooled sessions.
                if let Some(prev) = doh.note_degraded_current_sticky_ip_with_ttl(degraded_ttl) {
                    upstream.evict_h2_senders_for_edge_ip(prev);
                }
                false
            }
        };
        if let Ok(rt) = runtime() {
            rt.spawn(async move {
                if rotated {
                    doh.refresh_sticky_ip_after_rotation().await;
                } else {
                    let _ = doh.get_ech_and_sticky_ip().await;
                }
            });
        }
    } else {
        net_bind::update_network(net_bind::physical_handle(), net_bind::bypass_vpn());
    }
}

fn route_mode_status_name(mode: &proxy::GatewayRouteMode) -> &'static str {
    match mode {
        proxy::GatewayRouteMode::EchDirect => "ech_direct",
        proxy::GatewayRouteMode::SystemTlsBridge { .. } => "system_tls_bridge",
        proxy::GatewayRouteMode::SystemPassThrough { .. }
        | proxy::GatewayRouteMode::SystemPassThroughSpec { .. } => "system_passthrough",
    }
}

pub(crate) fn parse_jni_route_mode(
    mode_code: i32,
    proxy_host: &str,
    proxy_port: i32,
) -> Result<proxy::GatewayRouteMode, String> {
    match mode_code {
        0 => Ok(proxy::GatewayRouteMode::EchDirect),
        1 => {
            let trimmed_host = proxy_host.trim();
            let http_proxy = if !trimmed_host.is_empty() {
                if !(1..=65535).contains(&proxy_port) {
                    return Err(format!("invalid bridge proxy port: {proxy_port}"));
                }
                let port_u16 = proxy_port as u16;
                let ip: std::net::IpAddr = if trimmed_host.eq_ignore_ascii_case("localhost") {
                    std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST)
                } else {
                    trimmed_host
                        .trim_start_matches('[')
                        .trim_end_matches(']')
                        .parse::<std::net::IpAddr>()
                        .map_err(|e| format!("invalid bridge proxy ip '{trimmed_host}': {e}"))?
                };
                Some(std::net::SocketAddr::new(ip, port_u16))
            } else {
                None
            };
            Ok(proxy::GatewayRouteMode::SystemTlsBridge { http_proxy })
        }
        other => Err(format!("unsupported JNI route mode code: {other}")),
    }
}

pub fn get_status_json() -> String {
    let snap_meta = gateway_lock().lock().as_ref().map(|g| {
        let mode = g.server.route_mode();
        (
            g.server.listen_port,
            mode == proxy::GatewayRouteMode::EchDirect,
            route_mode_status_name(&mode),
            Arc::clone(&g.doh),
            g.bypass_vpn,
            g.net_handle,
        )
    });

    let payload = if let Some((listen_port, is_ech_direct, route_mode_name, doh, bypass_req, net_handle)) =
        snap_meta
    {
        let sticky_ip = if is_ech_direct {
            doh.cached_sticky_ip_sync()
                .map(|ip| ip.to_string())
                .unwrap_or_default()
        } else {
            String::new()
        };
        GatewayStatusPayload {
            active: true,
            #[cfg(any(windows, test))]
            forum_proxy_stage: proxy::recent_forum_proxy_stage(),
            listen_port,
            route_mode: route_mode_name.to_string(),
            sticky_ip,
            bypass_vpn_requested: bypass_req,
            bypass_vpn_bound: bypass_req && net_handle != 0 && net_bind::last_bound_physical(),
            net_handle,
            network_gen: net_bind::network_gen(),
            ech_handshake_count: tls_upstream::ech_handshake_count(),
            last_ech_accepted: tls_upstream::last_ech_accepted(),
            last_bind_errno: net_bind::last_bind_errno(),
            last_error: last_error_string(),
        }
    } else {
        GatewayStatusPayload {
            active: false,
            #[cfg(any(windows, test))]
            forum_proxy_stage: None,
            listen_port: 0,
            route_mode: "stopped".to_string(),
            sticky_ip: String::new(),
            bypass_vpn_requested: false,
            bypass_vpn_bound: false,
            net_handle: net_bind::physical_handle(),
            network_gen: net_bind::network_gen(),
            ech_handshake_count: tls_upstream::ech_handshake_count(),
            last_ech_accepted: tls_upstream::last_ech_accepted(),
            last_bind_errno: net_bind::last_bind_errno(),
            last_error: last_error_string(),
        }
    };

    serde_json::to_string(&payload).unwrap_or_else(|_| "{\"active\":false}".to_string())
}

pub fn set_third_party_proxy_spec(spec: proxy::SystemProxySpec) {
    proxy::set_third_party_proxy_spec(spec);
}

pub fn arm_silent_challenge_strip(old_clearances: Vec<String>) {
    proxy::arm_silent_challenge_strip(old_clearances);
}

pub fn disarm_silent_challenge_strip() {
    proxy::disarm_silent_challenge_strip();
}

pub fn probe_network_environment_blocking(
    opts: net_probe::NetProbeOptions,
) -> Result<net_probe::NetProbeReport, String> {
    let rt = runtime()?;
    rt.block_on(net_probe::probe_network_environment(opts))
}

pub fn current_network_handle() -> u64 {
    net_bind::physical_handle()
}


mod c_abi_exports;
#[cfg(not(any(target_os = "ios", all(target_os = "linux", target_env = "ohos"))))]
mod jni_exports;
pub use self::c_abi_exports::*;
#[cfg(not(any(target_os = "ios", all(target_os = "linux", target_env = "ohos"))))]
pub use self::jni_exports::*;

#[cfg(test)]
mod tests;
