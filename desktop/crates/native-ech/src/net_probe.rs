//! Privacy-safe two-path network environment probe (`direct_ech` vs `system_route`).
//!
//! Uses only Cloudflare `/cdn-cgi/trace` (zero cookies, zero Discourse application traffic,
//! zero Turnstile trigger) and a TLS-only handshake to `github.com:443`.
//!
//! Invariants:
//! - Never mutates global `net_bind` (`BYPASS_VPN` / `PHYSICAL_NET_HANDLE`), `DohResolver` caches,
//!   `stickyIp`, or pooled HTTP/2 sessions.
//! - Compares `forum.ip` and `challenge.ip` strictly in memory to compute `egress_ip_match` and
//!   `dual_stack_mismatch`; raw IP addresses are NEVER stored in the returned report or logs.
//! - Hard total budget capped at `<= 4.5s`.

use std::net::{IpAddr, SocketAddr};
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, Instant};

use boring2::ssl::{SslConnector, SslMethod, SslVerifyMode, SslVersion};
use boring2::x509::store::X509StoreBuilder;
use boring2::x509::X509;
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tokio_boring2::SslStream;

use crate::doh::{self, CURATED_CF_IPS, QTYPE_A, QTYPE_HTTPS};
use crate::net_bind;
use crate::proxy::{self, SystemProxySpec};

const PROBE_TOTAL_BUDGET: Duration = Duration::from_millis(4500);
const PROBE_STEP_TIMEOUT: Duration = Duration::from_millis(2200);
const PROBE_IO_TIMEOUT: Duration = Duration::from_millis(2000);

#[derive(Debug, Clone)]
pub struct NetProbeOptions {
    pub phys_handle: u64,
    pub tun_active: bool,
    pub can_bind_phys: bool,
    pub system_proxy_spec: SystemProxySpec,
    pub third_party_proxy_spec: SystemProxySpec,
    pub listen_port: u16,
}

impl Default for NetProbeOptions {
    fn default() -> Self {
        Self {
            phys_handle: 0,
            tun_active: false,
            can_bind_phys: false,
            system_proxy_spec: SystemProxySpec::Direct,
            third_party_proxy_spec: SystemProxySpec::Direct,
            listen_port: 0,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PathProbeSummary {
    pub forum_ok: bool,
    pub forum_rtt_ms: Option<u64>,
    pub forum_colo: Option<String>,
    pub forum_loc: Option<String>,
    pub forum_err: Option<String>,
    pub forum_tls_reset: bool,
    pub ech_accepted: bool,
    pub challenge_ok: bool,
    pub challenge_rtt_ms: Option<u64>,
    pub challenge_colo: Option<String>,
    pub challenge_err: Option<String>,
    pub challenge_tls_reset: bool,
    pub github_ok: bool,
    pub github_rtt_ms: Option<u64>,
    pub egress_ip_match: Option<bool>,
    pub dual_stack_mismatch: bool,
    pub colo_match: Option<bool>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct NetProbeReport {
    pub elapsed_ms: u64,
    pub direct_ech: PathProbeSummary,
    pub system_route: PathProbeSummary,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub(crate) struct ParsedTrace {
    pub ip: Option<String>,
    pub colo: Option<String>,
    pub loc: Option<String>,
    pub tls: Option<String>,
}

pub(crate) fn parse_cdn_cgi_trace(body: &str) -> ParsedTrace {
    let mut out = ParsedTrace::default();
    for line in body.lines() {
        let Some((k, v)) = line.split_once('=') else {
            continue;
        };
        let key = k.trim();
        let val = v.trim();
        if val.is_empty() {
            continue;
        }
        match key {
            "ip" => out.ip = Some(val.to_string()),
            "colo" => out.colo = Some(val.to_ascii_uppercase()),
            "loc" => out.loc = Some(val.to_ascii_uppercase()),
            "tls" => out.tls = Some(val.to_string()),
            _ => {}
        }
    }
    out
}

pub(crate) fn is_tls_reset_error(msg: &str) -> bool {
    let low = msg.to_ascii_lowercase();
    low.contains("os error 104")
        || low.contains("connection reset")
        || low.contains("econnreset")
        || low.contains("unexpected eof")
        || low.contains("broken pipe")
}

pub(crate) fn classify_probe_error(msg: &str) -> &'static str {
    let low = msg.to_ascii_lowercase();
    if is_tls_reset_error(&low) {
        "tls_reset"
    } else if low.contains("dns_nxdomain") {
        "dns_nxdomain"
    } else if low.contains("timeout") || low.contains("timed out") {
        "timeout"
    } else if low.contains("upstream proxy rejected") {
        "proxy_rejected"
    } else if low.contains("bind") || low.contains("eperm") || low.contains("permission denied") {
        "bind_denied"
    } else {
        "connect_failed"
    }
}

/// Computes privacy-safe egress comparison flags in memory without retaining IP addresses.
pub(crate) fn compare_egress_ips(
    forum_ip: Option<&str>,
    challenge_ip: Option<&str>,
) -> (Option<bool>, bool) {
    let (Some(a), Some(b)) = (forum_ip, challenge_ip) else {
        return (None, false);
    };
    let parsed_a = a.trim().parse::<IpAddr>().ok();
    let parsed_b = b.trim().parse::<IpAddr>().ok();
    match (parsed_a, parsed_b) {
        (Some(ia), Some(ib)) => {
            let dual_stack_mismatch = ia.is_ipv4() != ib.is_ipv4();
            (Some(ia == ib), dual_stack_mismatch)
        }
        _ => (Some(a.trim().eq_ignore_ascii_case(b.trim())), false),
    }
}

fn build_probe_tls_connector() -> Result<Arc<SslConnector>, String> {
    let mut builder = SslConnector::builder(SslMethod::tls_client())
        .map_err(|e| format!("probe ssl builder: {e}"))?;
    builder.set_verify(SslVerifyMode::PEER);
    let mut store = X509StoreBuilder::new().map_err(|e| format!("probe store: {e}"))?;
    for der in webpki_root_certs::TLS_SERVER_ROOT_CERTS {
        if let Ok(cert) = X509::from_der(der) {
            let _ = store.add_cert(cert);
        }
    }
    builder
        .set_verify_cert_store(store.build())
        .map_err(|e| format!("probe set verify store: {e}"))?;
    let _ = builder.set_min_proto_version(Some(SslVersion::TLS1_2));
    let _ = builder.set_max_proto_version(Some(SslVersion::TLS1_3));
    let _ = builder.set_alpn_protos(b"\x08http/1.1");
    Ok(Arc::new(builder.build()))
}

struct TraceAttemptResult {
    ok: bool,
    rtt_ms: Option<u64>,
    trace: ParsedTrace,
    ech_accepted: bool,
    err_kind: Option<String>,
    tls_reset: bool,
}

async fn fetch_trace_over_stream(
    connector: &SslConnector,
    tcp: TcpStream,
    host: &str,
    ech_config_list: Option<&[u8]>,
    allow_head_fallback: bool,
    started: Instant,
) -> TraceAttemptResult {
    let mut cfg = match connector.configure() {
        Ok(c) => c,
        Err(e) => {
            let msg = e.to_string();
            return TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some(classify_probe_error(&msg).to_string()),
                tls_reset: is_tls_reset_error(&msg),
            };
        }
    };
    if let Some(ech) = ech_config_list.filter(|b| !b.is_empty()) {
        if let Err(e) = cfg.set_ech_config_list(ech) {
            let msg = e.to_string();
            return TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some(classify_probe_error(&msg).to_string()),
                tls_reset: false,
            };
        }
    }
    let ssl = match cfg.into_ssl(host) {
        Ok(s) => s,
        Err(e) => {
            let msg = e.to_string();
            return TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some(classify_probe_error(&msg).to_string()),
                tls_reset: false,
            };
        }
    };
    let mut tls = match SslStream::new(ssl, tcp) {
        Ok(s) => s,
        Err(e) => {
            let msg = e.to_string();
            return TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some(classify_probe_error(&msg).to_string()),
                tls_reset: false,
            };
        }
    };
    match timeout(PROBE_STEP_TIMEOUT, Pin::new(&mut tls).connect()).await {
        Ok(Ok(())) => {}
        Ok(Err(e)) => {
            let msg = e.to_string();
            return TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some(classify_probe_error(&msg).to_string()),
                tls_reset: is_tls_reset_error(&msg),
            };
        }
        Err(_) => {
            return TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some("timeout".to_string()),
                tls_reset: false,
            };
        }
    }
    let ech_accepted = tls.ssl().ech_accepted();
    let req = format!(
        "GET /cdn-cgi/trace HTTP/1.1\r\nHost: {host}\r\nUser-Agent: LindoNetProbe/1.0\r\nAccept: text/plain\r\nConnection: close\r\n\r\n"
    );
    if let Err(e) = timeout(PROBE_IO_TIMEOUT, async {
        tls.write_all(req.as_bytes()).await?;
        tls.flush().await
    })
    .await
    .unwrap_or_else(|_| Err(std::io::Error::new(std::io::ErrorKind::TimedOut, "write timeout")))
    {
        let msg = e.to_string();
        return TraceAttemptResult {
            ok: false,
            rtt_ms: None,
            trace: ParsedTrace::default(),
            ech_accepted,
            err_kind: Some(classify_probe_error(&msg).to_string()),
            tls_reset: is_tls_reset_error(&msg),
        };
    }

    let mut raw = Vec::with_capacity(2048);
    let read_res = timeout(PROBE_IO_TIMEOUT, async {
        let mut tmp = [0u8; 2048];
        loop {
            match tls.read(&mut tmp).await {
                Ok(0) => break Ok(()),
                Ok(n) => {
                    raw.extend_from_slice(&tmp[..n]);
                    if raw.len() > 16_384 {
                        break Ok(());
                    }
                }
                Err(e) => break Err(e),
            }
        }
    })
    .await;
    if raw.is_empty() {
        let msg = match read_res {
            Ok(Err(e)) => e.to_string(),
            Err(_) => "read timeout".to_string(),
            Ok(Ok(())) => "unexpected eof".to_string(),
        };
        return TraceAttemptResult {
            ok: false,
            rtt_ms: None,
            trace: ParsedTrace::default(),
            ech_accepted,
            err_kind: Some(classify_probe_error(&msg).to_string()),
            tls_reset: is_tls_reset_error(&msg),
        };
    }
    let rtt_ms = Some(started.elapsed().as_millis() as u64);
    if let Ok(body_bytes) = doh::extract_http1_body(&raw) {
        let body = String::from_utf8_lossy(&body_bytes);
        let trace = parse_cdn_cgi_trace(&body);
        if trace.ip.is_some() || trace.colo.is_some() {
            return TraceAttemptResult {
                ok: true,
                rtt_ms,
                trace,
                ech_accepted,
                err_kind: None,
                tls_reset: false,
            };
        }
    }
    // Fallback for Cloudflare edge hosts where `/cdn-cgi/trace` may return non-200:
    // extract `cf-ray` colo suffix (`<hex>-<COLO>`) from HTTP headers if present.
    if allow_head_fallback {
        if let Some(hdr_end) = raw.windows(4).position(|w| w == b"\r\n\r\n") {
            let head = String::from_utf8_lossy(&raw[..hdr_end]);
            let status_line = head.lines().next().unwrap_or("");
            if status_line.starts_with("HTTP/1.") {
                let mut trace = ParsedTrace::default();
                for line in head.lines().skip(1) {
                    if let Some((k, v)) = line.split_once(':') {
                        if k.trim().eq_ignore_ascii_case("cf-ray") {
                            if let Some((_, colo)) = v.trim().rsplit_once('-') {
                                if !colo.is_empty() {
                                    trace.colo = Some(colo.trim().to_ascii_uppercase());
                                }
                            }
                        }
                    }
                }
                return TraceAttemptResult {
                    ok: true,
                    rtt_ms,
                    trace,
                    ech_accepted,
                    err_kind: None,
                    tls_reset: false,
                };
            }
        }
    }
    TraceAttemptResult {
        ok: false,
        rtt_ms,
        trace: ParsedTrace::default(),
        ech_accepted,
        err_kind: Some("http_invalid".to_string()),
        tls_reset: false,
    }
}

async fn probe_tls_handshake_only(
    connector: &SslConnector,
    tcp: TcpStream,
    host: &str,
    started: Instant,
) -> (bool, Option<u64>) {
    let Ok(cfg) = connector.configure() else {
        return (false, None);
    };
    let Ok(ssl) = cfg.into_ssl(host) else {
        return (false, None);
    };
    let Ok(mut tls) = SslStream::new(ssl, tcp) else {
        return (false, None);
    };
    match timeout(PROBE_STEP_TIMEOUT, Pin::new(&mut tls).connect()).await {
        Ok(Ok(())) => (true, Some(started.elapsed().as_millis() as u64)),
        _ => (false, None),
    }
}

async fn probe_direct_ech_path(
    connector: Arc<SslConnector>,
    opts: &NetProbeOptions,
) -> PathProbeSummary {
    let bind_handle = if opts.tun_active && opts.phys_handle > 0 && opts.can_bind_phys {
        Some(opts.phys_handle)
    } else {
        None
    };

    if opts.tun_active && bind_handle.is_none() {
        return PathProbeSummary {
            forum_err: Some("bind_denied".to_string()),
            challenge_err: Some("bind_denied".to_string()),
            ..PathProbeSummary::default()
        };
    }

    let forum_fut = {
        let connector = Arc::clone(&connector);
        async move {
            let started = Instant::now();
            let (ech_list, mut ips) = match doh::probe_doh_query_isolated(
                "linux.do",
                QTYPE_HTTPS,
                bind_handle,
                Duration::from_millis(1800),
            )
            .await
            {
                Ok(parsed) => {
                    let ech = parsed.ech_configs.into_iter().next().unwrap_or_default();
                    let mut cands = parsed.ipv4_hints;
                    for &ip in CURATED_CF_IPS {
                        if !cands.contains(&ip) {
                            cands.push(ip);
                        }
                    }
                    (ech, cands)
                }
                Err(e) => {
                    return TraceAttemptResult {
                        ok: false,
                        rtt_ms: None,
                        trace: ParsedTrace::default(),
                        ech_accepted: false,
                        err_kind: Some(classify_probe_error(&e).to_string()),
                        tls_reset: is_tls_reset_error(&e),
                    };
                }
            };
            if ips.is_empty() {
                ips.extend_from_slice(CURATED_CF_IPS);
            }
            let mut last_res = TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some("connect_failed".to_string()),
                tls_reset: false,
            };
            for &ip in ips.iter().take(2) {
                let addr = SocketAddr::new(IpAddr::V4(ip), 443);
                match net_bind::connect_tcp_explicit(addr, PROBE_STEP_TIMEOUT, bind_handle).await {
                    Ok((tcp, _)) => {
                        let res = fetch_trace_over_stream(
                            &connector,
                            tcp,
                            "linux.do",
                            if ech_list.is_empty() {
                                None
                            } else {
                                Some(ech_list.as_slice())
                            },
                            false,
                            started,
                        )
                        .await;
                        if res.ok {
                            return res;
                        }
                        last_res = res;
                    }
                    Err(e) => {
                        let msg = e.to_string();
                        last_res = TraceAttemptResult {
                            ok: false,
                            rtt_ms: None,
                            trace: ParsedTrace::default(),
                            ech_accepted: false,
                            err_kind: Some(classify_probe_error(&msg).to_string()),
                            tls_reset: is_tls_reset_error(&msg),
                        };
                    }
                }
            }
            last_res
        }
    };

    let challenge_fut = {
        let connector = Arc::clone(&connector);
        async move {
            let started = Instant::now();
            let ips = match doh::probe_doh_query_isolated(
                "challenges.cloudflare.com",
                QTYPE_A,
                bind_handle,
                Duration::from_millis(1800),
            )
            .await
            {
                Ok(parsed) => parsed.ipv4,
                Err(e) => {
                    return TraceAttemptResult {
                        ok: false,
                        rtt_ms: None,
                        trace: ParsedTrace::default(),
                        ech_accepted: false,
                        err_kind: Some(classify_probe_error(&e).to_string()),
                        tls_reset: is_tls_reset_error(&e),
                    };
                }
            };
            let mut last_res = TraceAttemptResult {
                ok: false,
                rtt_ms: None,
                trace: ParsedTrace::default(),
                ech_accepted: false,
                err_kind: Some("connect_failed".to_string()),
                tls_reset: false,
            };
            for &ip in ips.iter().take(2) {
                let addr = SocketAddr::new(IpAddr::V4(ip), 443);
                match net_bind::connect_tcp_explicit(addr, PROBE_STEP_TIMEOUT, bind_handle).await {
                    Ok((tcp, _)) => {
                        let res = fetch_trace_over_stream(
                            &connector,
                            tcp,
                            "challenges.cloudflare.com",
                            None,
                            true,
                            started,
                        )
                        .await;
                        if res.ok {
                            return res;
                        }
                        last_res = res;
                    }
                    Err(e) => {
                        let msg = e.to_string();
                        last_res = TraceAttemptResult {
                            ok: false,
                            rtt_ms: None,
                            trace: ParsedTrace::default(),
                            ech_accepted: false,
                            err_kind: Some(classify_probe_error(&msg).to_string()),
                            tls_reset: is_tls_reset_error(&msg),
                        };
                    }
                }
            }
            last_res
        }
    };

    let github_fut = {
        let connector = Arc::clone(&connector);
        let third_party_spec = opts.third_party_proxy_spec.clone();
        let listen_port = opts.listen_port;
        async move {
            let started = Instant::now();
            let tcp_res = if bind_handle.is_none()
                && !matches!(third_party_spec, SystemProxySpec::Direct)
            {
                proxy::connect_passthrough_with_spec("github.com", 443, &third_party_spec, listen_port)
                    .await
            } else {
                proxy::connect_direct_tcp("github.com", 443).await
            };
            match tcp_res {
                Ok(tcp) => probe_tls_handshake_only(&connector, tcp, "github.com", started).await,
                Err(_) => (false, None),
            }
        }
    };

    let (forum, challenge, (github_ok, github_rtt_ms)) =
        tokio::join!(forum_fut, challenge_fut, github_fut);
    summarize_path(forum, challenge, github_ok, github_rtt_ms)
}

async fn probe_system_route_path(
    connector: Arc<SslConnector>,
    opts: &NetProbeOptions,
) -> PathProbeSummary {
    let spec = opts.system_proxy_spec.clone();
    let listen_port = opts.listen_port;

    let forum_fut = {
        let connector = Arc::clone(&connector);
        let spec = spec.clone();
        async move {
            let started = Instant::now();
            match proxy::connect_passthrough_with_spec("linux.do", 443, &spec, listen_port).await {
                Ok(tcp) => {
                    fetch_trace_over_stream(&connector, tcp, "linux.do", None, false, started).await
                }
                Err(e) => TraceAttemptResult {
                    ok: false,
                    rtt_ms: None,
                    trace: ParsedTrace::default(),
                    ech_accepted: false,
                    err_kind: Some(classify_probe_error(&e).to_string()),
                    tls_reset: is_tls_reset_error(&e),
                },
            }
        }
    };

    let challenge_fut = {
        let connector = Arc::clone(&connector);
        let spec = spec.clone();
        async move {
            let started = Instant::now();
            match proxy::connect_passthrough_with_spec(
                "challenges.cloudflare.com",
                443,
                &spec,
                listen_port,
            )
            .await
            {
                Ok(tcp) => {
                    fetch_trace_over_stream(
                        &connector,
                        tcp,
                        "challenges.cloudflare.com",
                        None,
                        true,
                        started,
                    )
                    .await
                }
                Err(e) => TraceAttemptResult {
                    ok: false,
                    rtt_ms: None,
                    trace: ParsedTrace::default(),
                    ech_accepted: false,
                    err_kind: Some(classify_probe_error(&e).to_string()),
                    tls_reset: is_tls_reset_error(&e),
                },
            }
        }
    };

    let github_fut = {
        let connector = Arc::clone(&connector);
        let spec = spec.clone();
        async move {
            let started = Instant::now();
            match proxy::connect_passthrough_with_spec("github.com", 443, &spec, listen_port).await
            {
                Ok(tcp) => probe_tls_handshake_only(&connector, tcp, "github.com", started).await,
                Err(_) => (false, None),
            }
        }
    };

    let (forum, challenge, (github_ok, github_rtt_ms)) =
        tokio::join!(forum_fut, challenge_fut, github_fut);
    summarize_path(forum, challenge, github_ok, github_rtt_ms)
}

fn summarize_path(
    forum: TraceAttemptResult,
    challenge: TraceAttemptResult,
    github_ok: bool,
    github_rtt_ms: Option<u64>,
) -> PathProbeSummary {
    let (egress_ip_match, dual_stack_mismatch) =
        compare_egress_ips(forum.trace.ip.as_deref(), challenge.trace.ip.as_deref());
    let colo_match = match (&forum.trace.colo, &challenge.trace.colo) {
        (Some(a), Some(b)) => Some(a.eq_ignore_ascii_case(b)),
        _ => None,
    };
    PathProbeSummary {
        forum_ok: forum.ok,
        forum_rtt_ms: forum.rtt_ms,
        forum_colo: forum.trace.colo,
        forum_loc: forum.trace.loc,
        forum_err: forum.err_kind,
        forum_tls_reset: forum.tls_reset,
        ech_accepted: forum.ech_accepted,
        challenge_ok: challenge.ok,
        challenge_rtt_ms: challenge.rtt_ms,
        challenge_colo: challenge.trace.colo,
        challenge_err: challenge.err_kind,
        challenge_tls_reset: challenge.tls_reset,
        github_ok,
        github_rtt_ms,
        egress_ip_match,
        dual_stack_mismatch,
        colo_match,
    }
}

pub async fn probe_network_environment(opts: NetProbeOptions) -> Result<NetProbeReport, String> {
    let connector = build_probe_tls_connector()?;
    let started = Instant::now();
    let run = async {
        let (direct_ech, system_route) = tokio::join!(
            probe_direct_ech_path(Arc::clone(&connector), &opts),
            probe_system_route_path(Arc::clone(&connector), &opts)
        );
        NetProbeReport {
            elapsed_ms: started.elapsed().as_millis() as u64,
            direct_ech,
            system_route,
        }
    };
    match timeout(PROBE_TOTAL_BUDGET, run).await {
        Ok(report) => Ok(report),
        Err(_) => Ok(NetProbeReport {
            elapsed_ms: started.elapsed().as_millis() as u64,
            direct_ech: PathProbeSummary {
                forum_err: Some("timeout".to_string()),
                challenge_err: Some("timeout".to_string()),
                ..PathProbeSummary::default()
            },
            system_route: PathProbeSummary {
                forum_err: Some("timeout".to_string()),
                challenge_err: Some("timeout".to_string()),
                ..PathProbeSummary::default()
            },
        }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_cloudflare_trace_and_never_serializes_raw_ip() {
        let sample = "fl=512f12\nh=linux.do\nip=203.0.113.42\nts=1735000000.123\nvisit_scheme=https\ncolo=hkg\nloc=hk\ntls=TLSv1.3\n";
        let parsed = parse_cdn_cgi_trace(sample);
        assert_eq!(parsed.ip.as_deref(), Some("203.0.113.42"));
        assert_eq!(parsed.colo.as_deref(), Some("HKG"));
        assert_eq!(parsed.loc.as_deref(), Some("HK"));
        assert_eq!(parsed.tls.as_deref(), Some("TLSv1.3"));

        let summary = summarize_path(
            TraceAttemptResult {
                ok: true,
                rtt_ms: Some(45),
                trace: parsed.clone(),
                ech_accepted: true,
                err_kind: None,
                tls_reset: false,
            },
            TraceAttemptResult {
                ok: true,
                rtt_ms: Some(50),
                trace: ParsedTrace {
                    ip: Some("203.0.113.42".to_string()),
                    colo: Some("HKG".to_string()),
                    loc: Some("HK".to_string()),
                    tls: Some("TLSv1.3".to_string()),
                },
                ech_accepted: false,
                err_kind: None,
                tls_reset: false,
            },
            true,
            Some(90),
        );
        assert_eq!(summary.egress_ip_match, Some(true));
        assert!(!summary.dual_stack_mismatch);
        assert_eq!(summary.colo_match, Some(true));
        let serialized = serde_json::to_string(&summary).unwrap();
        assert!(
            !serialized.contains("203.0.113.42"),
            "probe summary must NEVER serialize raw client IP addresses"
        );
    }

    #[test]
    fn detects_egress_split_dual_stack_and_tls_reset() {
        assert_eq!(
            compare_egress_ips(Some("198.51.100.1"), Some("198.51.100.2")),
            (Some(false), false)
        );
        assert_eq!(
            compare_egress_ips(Some("198.51.100.1"), Some("2001:db8::1")),
            (Some(false), true)
        );
        assert_eq!(compare_egress_ips(Some("198.51.100.1"), None), (None, false));

        assert!(is_tls_reset_error("Connection reset by peer (os error 104)"));
        assert_eq!(
            classify_probe_error("upstream boringssl connect: unexpected eof"),
            "tls_reset"
        );
        assert_eq!(
            classify_probe_error("upstream proxy rejected CONNECT: 407"),
            "proxy_rejected"
        );
    }
}
