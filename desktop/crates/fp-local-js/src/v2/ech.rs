//! DoH + ECH direct HTTPS transport for V2 sources that opt in via
//! `manifest.ech`. No system DNS, proxy, redirect or plaintext-SNI fallback:
//! the ECH config list is fetched over DoH (`cloudflare-ech.com` HTTPS RR),
//! the target name is resolved via DNSPod DoH, and the TLS 1.3 handshake must
//! report `EchStatus::Accepted`.

use std::collections::{BTreeMap, HashMap};
use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use base64::Engine;
use rustls::client::{EchConfig, EchMode, EchStatus};
use rustls::crypto::aws_lc_rs::hpke::ALL_SUPPORTED_SUITES;
use rustls::pki_types::{EchConfigListBytes, ServerName};
use rustls::{ClientConfig, ClientConnection, RootCertStore, StreamOwned};
use serde_json::Value;
use url::Url;

use super::{validate_status, V2Error, V2HttpRequest, V2HttpResponse, MAX_RESPONSE_BYTES};

const CONFIG_TTL: Duration = Duration::from_secs(300);
const CONFIG_STALE_LIMIT: Duration = Duration::from_secs(24 * 3600);
const DOH_TIMEOUT: Duration = Duration::from_secs(4);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(3);
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(8);

/// Curated Cloudflare Anycast edge addresses (fallback when DoH A is empty or
/// filtered as polluted). DoH results always come first.
const FALLBACK_EDGE_IPS: &[&str] = &[
    "172.66.166.61",
    "104.20.16.234",
    "104.18.10.118",
    "172.67.150.25",
    "104.18.32.47",
    "104.18.11.118",
];

struct CachedEch {
    list: Vec<u8>,
    fetched: Instant,
}

#[derive(Clone)]
pub struct EchClient {
    config: Arc<Mutex<Option<CachedEch>>>,
    ips: Arc<Mutex<HashMap<String, (Instant, Vec<Ipv4Addr>)>>>,
    cookies: Arc<Mutex<HashMap<String, BTreeMap<String, String>>>>,
    cookie_path: PathBuf,
}

impl Default for EchClient {
    fn default() -> Self {
        Self::new()
    }
}

impl EchClient {
    pub fn new() -> Self {
        let cookie_path = ech_cookie_path();
        let cookies = load_cookie_store(&cookie_path);
        Self {
            config: Arc::new(Mutex::new(None)),
            ips: Arc::new(Mutex::new(HashMap::new())),
            cookies: Arc::new(Mutex::new(cookies)),
            cookie_path,
        }
    }

    pub async fn send(
        self,
        request: V2HttpRequest,
        timeout: Duration,
    ) -> Result<V2HttpResponse, V2Error> {
        let method = request.method().as_str().to_owned();
        let raw_url = request.url().to_string();
        let headers: Vec<(String, String)> = request
            .headers()
            .iter()
            .filter_map(|(name, value)| {
                value
                    .to_str()
                    .ok()
                    .map(|value| (name.as_str().to_owned(), value.to_owned()))
            })
            .collect();
        let body = request.body().map(|bytes| bytes.to_vec());
        tokio::task::spawn_blocking(move || {
            self.fetch(&method, &raw_url, &headers, body.as_deref(), timeout)
        })
        .await
        .map_err(|_| V2Error::host("V2 ECH request failed"))?
    }

    fn fetch(
        &self,
        method: &str,
        raw_url: &str,
        headers: &[(String, String)],
        body: Option<&[u8]>,
        timeout: Duration,
    ) -> Result<V2HttpResponse, V2Error> {
        let initial = Url::parse(raw_url).map_err(|_| V2Error::host("invalid V2 ECH URL"))?;
        if initial.scheme() != "https" {
            return Err(V2Error::host("V2 ECH requires HTTPS"));
        }
        let origin_host = initial
            .host_str()
            .filter(|host| !host.is_empty())
            .ok_or_else(|| V2Error::host("V2 ECH requires a hostname"))?
            .to_ascii_lowercase();
        if origin_host.parse::<IpAddr>().is_ok() {
            return Err(V2Error::host("V2 ECH requires a DNS hostname"));
        }
        let origin_port = initial.port_or_known_default();
        let mut current_url = initial;
        let mut method = method.to_owned();
        let mut base_headers = headers.to_vec();
        let mut body = body.map(|bytes| bytes.to_vec());
        for hop in 0..=5u8 {
            let host = current_url
                .host_str()
                .filter(|host| !host.is_empty())
                .ok_or_else(|| V2Error::host("V2 ECH requires a hostname"))?
                .to_ascii_lowercase();
            if host.parse::<IpAddr>().is_ok() {
                return Err(V2Error::host("V2 ECH requires a DNS hostname"));
            }
            let mut path = current_url.path().to_owned();
            if path.is_empty() {
                path.push('/');
            }
            if let Some(query) = current_url.query() {
                path.push('?');
                path.push_str(query);
            }
            let mut followed = false;
            for attempt in 0..2 {
                let mut request_headers = base_headers.clone();
                self.apply_stored_cookies(&host, &mut request_headers);
                let (status, response_headers, raw_body) = self.fetch_raw(
                    &method,
                    &host,
                    &path,
                    &request_headers,
                    body.as_deref(),
                    timeout,
                )?;
                self.store_response_cookies(&host, &response_headers);
                if attempt == 0 && is_cloudflare_challenge(status, &response_headers, &raw_body) {
                    self.clear_cloudflare_cookies(&host);
                    if self.verify_challenge(&host, &path, &base_headers) {
                        continue;
                    }
                    return Err(V2Error::host(
                        "V2 ECH 需要人工安全验证，请完成验证后重试",
                    ));
                }
                if matches!(status, 301 | 302 | 303 | 307 | 308) {
                    if hop >= 5 {
                        return Err(V2Error::host("V2 HTTP too many redirects"));
                    }
                    let location = response_headers
                        .iter()
                        .find(|(name, _)| name.eq_ignore_ascii_case("location"))
                        .map(|(_, value)| value.trim().to_string())
                        .unwrap_or_default();
                    if location.is_empty() {
                        return Err(V2Error::host("V2 HTTP redirect location is missing"));
                    }
                    let next = current_url
                        .join(&location)
                        .map_err(|_| V2Error::host("V2 HTTP redirect location is invalid"))?;
                    if next.scheme() != "https"
                        || next.host_str().map(|h| h.to_ascii_lowercase()).as_deref()
                            != Some(origin_host.as_str())
                        || next.port_or_known_default() != origin_port
                    {
                        return Err(V2Error::host(
                            "V2 HTTP cross-origin redirects are forbidden",
                        ));
                    }
                    if status == 303
                        || ((status == 301 || status == 302) && method.eq_ignore_ascii_case("POST"))
                    {
                        method = "GET".to_string();
                        body = None;
                        base_headers.retain(|(name, _)| {
                            !name.eq_ignore_ascii_case("content-type")
                                && !name.eq_ignore_ascii_case("content-length")
                        });
                    }
                    current_url = next;
                    followed = true;
                    break;
                }
                validate_status(status)?;
                if raw_body.len() > MAX_RESPONSE_BYTES {
                    return Err(V2Error::host("V2 HTTP response exceeds size limit"));
                }
                let text = String::from_utf8(raw_body)
                    .map_err(|_| V2Error::host("V2 HTTP response is not UTF-8"))?;
                return Ok(V2HttpResponse { status, body: text });
            }
            if !followed {
                return Err(V2Error::host("V2 ECH request failed after verification"));
            }
        }
        Err(V2Error::host("V2 HTTP too many redirects"))
    }

    /// Raw request path used by the verification proxy (cookies merged, no
    /// nested challenge dialog).
    fn proxy_fetch(
        &self,
        method: &str,
        raw_url: &str,
        headers: &[(String, String)],
        body: Option<&[u8]>,
    ) -> Result<(u16, Vec<(String, String)>, Vec<u8>), V2Error> {
        let url = Url::parse(raw_url).map_err(|_| V2Error::host("invalid proxy URL"))?;
        let host = url
            .host_str()
            .ok_or_else(|| V2Error::host("invalid proxy host"))?
            .to_ascii_lowercase();
        let mut path = url.path().to_owned();
        if path.is_empty() {
            path.push('/');
        }
        if let Some(query) = url.query() {
            path.push('?');
            path.push_str(query);
        }
        let mut merged = headers.to_vec();
        self.apply_stored_cookies(&host, &mut merged);
        let result = self.fetch_raw(method, &host, &path, &merged, body, Duration::from_secs(25))?;
        self.store_response_cookies(&host, &result.1);
        Ok(result)
    }

    fn fetch_raw(
        &self,
        method: &str,
        host: &str,
        path: &str,
        headers: &[(String, String)],
        body: Option<&[u8]>,
        timeout: Duration,
    ) -> Result<(u16, Vec<(String, String)>, Vec<u8>), V2Error> {
        let mut attempts_ips = self.resolve_target(host);
        if attempts_ips.is_empty() {
            return Err(V2Error::host("V2 ECH DNS returned no public addresses"));
        }
        attempts_ips.dedup();

        let mut last_error = V2Error::host("V2 ECH request failed");
        for round in 0..2 {
            let list = match self.config_list(round > 0) {
                Ok(list) => list,
                Err(error) => {
                    last_error = error;
                    break;
                }
            };
            let config = match ech_config(host, &list) {
                Ok(config) => Arc::new(config),
                Err(_) => {
                    self.invalidate();
                    last_error = V2Error::host("V2 ECH config is invalid");
                    continue;
                }
            };
            for ip in &attempts_ips {
                match self.try_ip(ip, host, path, method, headers, body, timeout, &config) {
                    Ok(Some(response)) => return Ok(response),
                    Ok(None) => continue,
                    Err(EchOutcome::Rejected) => {
                        self.invalidate();
                        last_error = V2Error::host("V2 ECH was rejected");
                        break;
                    }
                    Err(EchOutcome::Failed) => continue,
                }
            }
        }
        Err(last_error)
    }

    fn try_ip(
        &self,
        ip: &Ipv4Addr,
        host: &str,
        path: &str,
        method: &str,
        headers: &[(String, String)],
        body: Option<&[u8]>,
        timeout: Duration,
        config: &Arc<ClientConfig>,
    ) -> Result<Option<(u16, Vec<(String, String)>, Vec<u8>)>, EchOutcome> {
        let addr = SocketAddr::new(IpAddr::V4(*ip), 443);
        let mut tcp = TcpStream::connect_timeout(&addr, CONNECT_TIMEOUT).map_err(|_| EchOutcome::Failed)?;
        let _ = tcp.set_read_timeout(Some(timeout.min(HANDSHAKE_TIMEOUT)));
        let _ = tcp.set_write_timeout(Some(timeout.min(HANDSHAKE_TIMEOUT)));
        let server_name = ServerName::try_from(host.to_owned()).map_err(|_| EchOutcome::Failed)?;
        let mut conn = ClientConnection::new(config.clone(), server_name).map_err(|_| EchOutcome::Failed)?;
        let deadline = Instant::now() + HANDSHAKE_TIMEOUT.min(timeout);
        while conn.is_handshaking() {
            if Instant::now() >= deadline {
                return Err(EchOutcome::Failed);
            }
            match conn.complete_io(&mut tcp) {
                Ok(_) => {}
                Err(_) => {
                    // An ECH rejection ends the handshake with a protocol error
                    // before acceptance; refresh the config and retry.
                    return Err(if conn.ech_status() == EchStatus::Accepted {
                        EchOutcome::Failed
                    } else {
                        EchOutcome::Rejected
                    });
                }
            }
        }
        if conn.ech_status() != EchStatus::Accepted {
            return Err(EchOutcome::Rejected);
        }
        let _ = tcp.set_read_timeout(Some(timeout));
        let _ = tcp.set_write_timeout(Some(timeout));
        let mut stream = StreamOwned::new(conn, tcp);
        let request = build_http_request(host, path, method, headers, body);
        if stream.write_all(&request).is_err() || stream.flush().is_err() {
            return Err(EchOutcome::Failed);
        }
        let mut raw = Vec::new();
        let limit = MAX_RESPONSE_BYTES + 64 * 1024;
        let mut buf = [0u8; 16 * 1024];
        loop {
            match stream.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if raw.len() + n > limit {
                        return Err(EchOutcome::Failed);
                    }
                    raw.extend_from_slice(&buf[..n]);
                }
                Err(error)
                    if matches!(
                        error.kind(),
                        std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                    ) =>
                {
                    if raw.is_empty() {
                        return Err(EchOutcome::Failed);
                    }
                    break;
                }
                Err(_) => {
                    if raw.is_empty() {
                        return Err(EchOutcome::Failed);
                    }
                    break;
                }
            }
        }
        let (status, response_headers, body) = parse_http_response(&raw).map_err(|_| EchOutcome::Failed)?;
        if body.len() > MAX_RESPONSE_BYTES {
            return Err(EchOutcome::Failed);
        }
        Ok(Some((status, response_headers, body)))
    }

    fn invalidate(&self) {
        if let Ok(mut guard) = self.config.lock() {
            *guard = None;
        }
    }

    fn config_list(&self, refresh: bool) -> Result<Vec<u8>, V2Error> {
        if !refresh {
            if let Ok(guard) = self.config.lock() {
                if let Some(cached) = guard.as_ref() {
                    if cached.fetched.elapsed() < CONFIG_TTL {
                        return Ok(cached.list.clone());
                    }
                }
            }
        }
        match fetch_ech_config_list() {
            Ok(list) => {
                if let Ok(mut guard) = self.config.lock() {
                    *guard = Some(CachedEch {
                        list: list.clone(),
                        fetched: Instant::now(),
                    });
                }
                Ok(list)
            }
            Err(error) => {
                // A stale list can still work briefly if DoH is temporarily
                // unreachable; ECH rejection above still forces a fresh round.
                if let Ok(guard) = self.config.lock() {
                    if let Some(cached) = guard.as_ref() {
                        if cached.fetched.elapsed() < CONFIG_STALE_LIMIT {
                            return Ok(cached.list.clone());
                        }
                    }
                }
                Err(error)
            }
        }
    }

    fn apply_stored_cookies(&self, host: &str, headers: &mut Vec<(String, String)>) {
        let stored = self
            .cookies
            .lock()
            .ok()
            .and_then(|map| map.get(host).cloned())
            .unwrap_or_default();
        let mut merged: BTreeMap<String, String> = BTreeMap::new();
        if let Some(index) = headers
            .iter()
            .position(|(name, _)| name.eq_ignore_ascii_case("cookie"))
        {
            let (_, value) = headers.remove(index);
            for pair in value.split(';') {
                if let Some((name, cookie)) = pair.split_once('=') {
                    let name = name.trim();
                    if !name.is_empty() {
                        merged.insert(name.to_string(), cookie.trim().to_string());
                    }
                }
            }
        }
        for (name, value) in stored {
            merged.insert(name, value);
        }
        if !merged.is_empty() {
            let value = merged
                .iter()
                .map(|(name, value)| format!("{name}={value}"))
                .collect::<Vec<_>>()
                .join("; ");
            headers.push(("Cookie".into(), value));
        }
    }

    fn store_response_cookies(&self, host: &str, response_headers: &[(String, String)]) {
        let mut changed = false;
        if let Ok(mut map) = self.cookies.lock() {
            let entry = map.entry(host.to_string()).or_default();
            for (name, value) in response_headers {
                if !name.eq_ignore_ascii_case("set-cookie") {
                    continue;
                }
                let first = value.split(';').next().unwrap_or("").trim();
                let Some((cookie_name, cookie_value)) = first.split_once('=') else {
                    continue;
                };
                let cookie_name = cookie_name.trim();
                if cookie_name.is_empty() || cookie_name.contains(' ') {
                    continue;
                }
                let cookie_value = cookie_value.trim();
                if cookie_value.is_empty() {
                    entry.remove(cookie_name);
                } else {
                    entry.insert(cookie_name.to_string(), cookie_value.to_string());
                }
                changed = true;
            }
            if entry.is_empty() {
                map.remove(host);
            }
        }
        if changed {
            self.persist_cookies();
        }
    }

    fn persist_cookies(&self) {
        if let Some(parent) = self.cookie_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        if let Ok(map) = self.cookies.lock() {
            if let Ok(text) = serde_json::to_string(&*map) {
                let temp = self.cookie_path.with_extension("tmp");
                if std::fs::write(&temp, text).is_ok() && std::fs::rename(&temp, &self.cookie_path).is_err() {
                    let _ = std::fs::remove_file(&temp);
                }
            }
        }
    }

    fn clear_cloudflare_cookies(&self, host: &str) {
        if let Ok(mut map) = self.cookies.lock() {
            if let Some(entry) = map.get_mut(host) {
                entry.retain(|name, _| {
                    !(name.eq_ignore_ascii_case("cf_clearance")
                        || name.eq_ignore_ascii_case("__cf_bm")
                        || name.eq_ignore_ascii_case("_cfuvid")
                        || name.to_ascii_lowercase().starts_with("cf_chl_"))
                });
                if entry.is_empty() {
                    map.remove(host);
                }
            }
        }
        self.persist_cookies();
    }

    fn has_clearance(&self, host: &str) -> bool {
        self.cookies
            .lock()
            .ok()
            .and_then(|map| map.get(host).cloned())
            .is_some_and(|entry| entry.keys().any(|name| name.eq_ignore_ascii_case("cf_clearance")))
    }

    fn verify_challenge(&self, host: &str, path: &str, headers: &[(String, String)]) -> bool {
        static VERIFY_LOCK: Mutex<()> = Mutex::new(());
        let _guard = VERIFY_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        // Another task may have completed verification while we waited.
        if self.has_clearance(host) {
            return true;
        }
        let Ok(listener) = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)) else {
            return false;
        };
        let Ok(address) = listener.local_addr() else {
            return false;
        };
        let port = address.port();
        let _ = listener.set_nonblocking(true);
        let verified = Arc::new(AtomicBool::new(false));
        let stop = Arc::new(AtomicBool::new(false));
        let client = self.clone();
        let target_host = host.to_string();
        let proxy_verified = verified.clone();
        let proxy_stop = stop.clone();
        let accept_thread = std::thread::spawn(move || {
            while !proxy_stop.load(Ordering::Acquire) {
                match listener.accept() {
                    Ok((stream, _)) => {
                        let client = client.clone();
                        let target = target_host.clone();
                        let verified = proxy_verified.clone();
                        std::thread::spawn(move || {
                            handle_proxy_connection(stream, &client, &target, &verified);
                        });
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                        std::thread::sleep(Duration::from_millis(20));
                    }
                    Err(_) => break,
                }
            }
        });
        let ua = headers
            .iter()
            .find(|(name, _)| name.eq_ignore_ascii_case("user-agent"))
            .map(|(_, value)| value.clone())
            .unwrap_or_else(|| DEFAULT_ECH_UA.to_string());
        let mut browser = launch_verification_browser(port, host, path, &ua);
        let deadline = Instant::now() + Duration::from_secs(180);
        while Instant::now() < deadline {
            if verified.load(Ordering::Acquire) {
                break;
            }
            if let Some((process, _)) = browser.as_mut() {
                if process.try_wait().ok().flatten().is_some() && self.has_clearance(host) {
                    break;
                }
            }
            std::thread::sleep(Duration::from_millis(120));
        }
        if let Some((mut process, profile)) = browser {
            let _ = process.kill();
            let _ = process.wait();
            let _ = std::fs::remove_dir_all(profile);
        }
        stop.store(true, Ordering::Release);
        let _ = TcpStream::connect(("127.0.0.1", port));
        let _ = accept_thread.join();
        verified.load(Ordering::Acquire) || self.has_clearance(host)
    }

    fn resolve_target(&self, host: &str) -> Vec<Ipv4Addr> {
        if let Ok(guard) = self.ips.lock() {
            if let Some((at, ips)) = guard.get(host) {
                if at.elapsed() < CONFIG_TTL && !ips.is_empty() {
                    return ips.clone();
                }
            }
        }
        let mut out = Vec::new();
        if let Ok(ips) = fetch_doh_ips(host) {
            for ip in ips {
                if is_public_ipv4(&ip) && !out.contains(&ip) {
                    out.push(ip);
                }
            }
        }
        for raw in FALLBACK_EDGE_IPS {
            if let Ok(ip) = raw.parse::<Ipv4Addr>() {
                if !out.contains(&ip) {
                    out.push(ip);
                }
            }
        }
        if let Ok(mut guard) = self.ips.lock() {
            guard.insert(host.to_owned(), (Instant::now(), out.clone()));
        }
        out
    }
}

enum EchOutcome {
    Failed,
    Rejected,
}

impl From<V2Error> for EchOutcome {
    fn from(_: V2Error) -> Self {
        EchOutcome::Failed
    }
}

fn ech_config(_host: &str, list: &[u8]) -> Result<ClientConfig, ()> {
    let ech = EchConfig::new(EchConfigListBytes::from(list), ALL_SUPPORTED_SUITES).map_err(|_| ())?;
    let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
    let roots = root_store();
    let config = ClientConfig::builder_with_provider(provider)
        .with_ech(EchMode::Enable(ech))
        .map_err(|_| ())?
        .with_root_certificates(roots)
        .with_no_client_auth();
    Ok(config)
}

fn root_store() -> RootCertStore {
    let mut roots = RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    roots
}

fn plain_tls_get(ip: Ipv4Addr, sni: &str, path: &str) -> Result<Vec<u8>, ()> {
    let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
    let config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|_| ())?
        .with_root_certificates(root_store())
        .with_no_client_auth();
    let addr = SocketAddr::new(IpAddr::V4(ip), 443);
    let tcp = TcpStream::connect_timeout(&addr, CONNECT_TIMEOUT).map_err(|_| ())?;
    let _ = tcp.set_read_timeout(Some(DOH_TIMEOUT));
    let _ = tcp.set_write_timeout(Some(DOH_TIMEOUT));
    let server_name = ServerName::try_from(sni.to_owned()).map_err(|_| ())?;
    let conn = ClientConnection::new(Arc::new(config), server_name).map_err(|_| ())?;
    let mut stream = StreamOwned::new(conn, tcp);
    let headers: Vec<(String, String)> = vec![
        ("Host".into(), sni.to_owned()),
        ("Accept".into(), "application/dns-json".into()),
        ("Accept-Encoding".into(), "identity".into()),
        ("Connection".into(), "close".into()),
    ];
    let request = build_http_request(sni, path, "GET", &headers, None);
    stream.write_all(&request).map_err(|_| ())?;
    stream.flush().map_err(|_| ())?;
    let mut raw = Vec::new();
    let mut buf = [0u8; 4096];
    loop {
        match stream.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                if raw.len() + n > 256 * 1024 {
                    return Err(());
                }
                raw.extend_from_slice(&buf[..n]);
            }
            Err(_) => {
                if raw.is_empty() {
                    return Err(());
                }
                break;
            }
        }
    }
    let (status, _headers, body) = parse_http_response(&raw)?;
    if status != 200 {
        return Err(());
    }
    Ok(body)
}

fn doh_json(sni: &str, path: &str, ips: &[&str]) -> Result<Value, V2Error> {
    for raw in ips {
        let Ok(ip) = raw.parse::<Ipv4Addr>() else {
            continue;
        };
        if let Ok(body) = plain_tls_get(ip, sni, path) {
            if let Ok(value) = serde_json::from_slice::<Value>(&body) {
                return Ok(value);
            }
        }
    }
    Err(V2Error::host("V2 ECH DoH request failed"))
}

fn fetch_ech_config_list() -> Result<Vec<u8>, V2Error> {
    let value = doh_json(
        "dns.alidns.com",
        "/resolve?name=cloudflare-ech.com&type=HTTPS",
        &["223.5.5.5", "223.6.6.6"],
    )?;
    let answers = value
        .get("Answer")
        .and_then(Value::as_array)
        .ok_or_else(|| V2Error::host("V2 ECH DoH answer is missing"))?;
    for answer in answers {
        let record_type = answer.get("type").and_then(Value::as_u64).unwrap_or(0);
        if record_type != 65 {
            continue;
        }
        let Some(data) = answer.get("data").and_then(Value::as_str) else {
            continue;
        };
        let Some(start) = data.find("ech=\"") else {
            continue;
        };
        let rest = &data[start + 5..];
        let Some(end) = rest.find('"') else {
            continue;
        };
        let encoded = &rest[..end];
        let Ok(raw) = base64::engine::general_purpose::STANDARD.decode(encoded) else {
            continue;
        };
        if raw.len() < 4 {
            continue;
        }
        let has_prefix = (raw[0] == 0xfe && raw[1] == 0x0d)
            || (raw[2] == 0xfe && raw[3] == 0x0d);
        if has_prefix {
            return Ok(raw);
        }
    }
    Err(V2Error::host("V2 ECH config has no ech parameter"))
}

fn fetch_doh_ips(host: &str) -> Result<Vec<Ipv4Addr>, V2Error> {
    let path = format!("/dns-query?name={host}&type=A");
    let value = doh_json("doh.pub", &path, &["1.12.12.12", "120.53.53.53"])?;
    let answers = value
        .get("Answer")
        .and_then(Value::as_array)
        .ok_or_else(|| V2Error::host("V2 ECH DNS answer is missing"))?;
    let mut out = Vec::new();
    for answer in answers {
        if answer.get("type").and_then(Value::as_u64) != Some(1) {
            continue;
        }
        if let Some(ip) = answer
            .get("data")
            .and_then(Value::as_str)
            .and_then(|raw| raw.parse::<Ipv4Addr>().ok())
        {
            out.push(ip);
        }
    }
    if out.is_empty() {
        return Err(V2Error::host("V2 ECH DNS returned no addresses"));
    }
    Ok(out)
}

fn is_public_ipv4(ip: &Ipv4Addr) -> bool {
    let [a, b, ..] = ip.octets();
    !matches!(
        [a, b],
        [0, _] | [10, _] | [100, 64..=127] | [127, _] | [169, 254] | [172, 16..=31]
            | [192, 0] | [192, 2] | [192, 88] | [192, 168] | [198, 18] | [198, 19]
            | [198, 51] | [203, 0]
    ) && a < 224
}

fn canonical_header_name(name: &str) -> String {
    match name.to_ascii_lowercase().as_str() {
        "host" => "Host".into(),
        "user-agent" => "User-Agent".into(),
        "accept" => "Accept".into(),
        "accept-language" => "Accept-Language".into(),
        "accept-encoding" => "Accept-Encoding".into(),
        "referer" => "Referer".into(),
        "origin" => "Origin".into(),
        "content-type" => "Content-Type".into(),
        "cookie" => "Cookie".into(),
        "connection" => "Connection".into(),
        _ => name.to_string(),
    }
}

fn build_http_request(
    host: &str,
    path: &str,
    method: &str,
    headers: &[(String, String)],
    body: Option<&[u8]>,
) -> Vec<u8> {
    let mut out = Vec::with_capacity(512 + body.map_or(0, |b| b.len()));
    out.extend_from_slice(format!("{method} {path} HTTP/1.1
").as_bytes());
    out.extend_from_slice(format!("Host: {host}
").as_bytes());
    let mut seen_ua = false;
    for (name, value) in headers {
        let lower = name.to_ascii_lowercase();
        if lower == "accept-encoding"
            || lower == "content-length"
            || lower == "connection"
            || lower == "host"
        {
            continue;
        }
        if lower == "user-agent" {
            seen_ua = true;
        }
        out.extend_from_slice(format!("{}: {value}
", canonical_header_name(name)).as_bytes());
    }
    if !seen_ua {
        out.extend_from_slice(
            b"User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36
",
        );
    }
    out.extend_from_slice(b"Accept-Encoding: identity
Connection: close
");
    if let Some(body) = body {
        out.extend_from_slice(format!("Content-Length: {}
", body.len()).as_bytes());
    }
    out.extend_from_slice(b"
");
    if let Some(body) = body {
        out.extend_from_slice(body);
    }
    out
}

fn parse_http_response(raw: &[u8]) -> Result<(u16, Vec<(String, String)>, Vec<u8>), ()> {
    let head_end = raw.windows(4).position(|w| w == b"\r\n\r\n").ok_or(())?;
    let head = std::str::from_utf8(&raw[..head_end]).map_err(|_| ())?;
    let mut lines = head.split("\r\n");
    let status_line = lines.next().ok_or(())?;
    let mut parts = status_line.split_whitespace();
    let _version = parts.next().ok_or(())?;
    let status: u16 = parts.next().ok_or(())?.parse().map_err(|_| ())?;
    let mut content_length: Option<usize> = None;
    let mut chunked = false;
    let mut response_headers = Vec::new();
    for line in lines {
        let Some((name, value)) = line.split_once(':') else {
            continue;
        };
        let name = name.trim().to_string();
        let value = value.trim().to_string();
        let lower = name.to_ascii_lowercase();
        if lower == "content-length" {
            content_length = value.parse().ok();
        } else if lower == "transfer-encoding" && value.to_ascii_lowercase().contains("chunked") {
            chunked = true;
        }
        response_headers.push((name, value));
    }
    let body_raw = &raw[head_end + 4..];
    let body = if chunked {
        decode_chunked(body_raw)?
    } else if let Some(length) = content_length {
        let mut body = body_raw.to_vec();
        if body.len() > length {
            body.truncate(length);
        }
        body
    } else {
        body_raw.to_vec()
    };
    Ok((status, response_headers, body))
}

fn decode_chunked(raw: &[u8]) -> Result<Vec<u8>, ()> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    loop {
        let line_end = raw[pos..]
            .windows(2)
            .position(|w| w == b"\r\n")
            .ok_or(())?
            + pos;
        let line = std::str::from_utf8(&raw[pos..line_end]).map_err(|_| ())?;
        let size_text = line.split(';').next().unwrap_or("").trim();
        let size = usize::from_str_radix(size_text, 16).map_err(|_| ())?;
        pos = line_end + 2;
        if size == 0 {
            break;
        }
        if pos + size > raw.len() {
            return Err(());
        }
        out.extend_from_slice(&raw[pos..pos + size]);
        pos += size;
        if raw.get(pos..pos + 2) != Some(b"\r\n") {
            return Err(());
        }
        pos += 2;
    }
    Ok(out)
}

const DEFAULT_ECH_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

fn ech_cookie_path() -> PathBuf {
    if let Some(appdata) = std::env::var_os("APPDATA") {
        return PathBuf::from(appdata).join("FreePlayer2").join("ech_cookies.json");
    }
    std::env::temp_dir().join("freeplayer2_ech_cookies.json")
}

fn load_cookie_store(path: &PathBuf) -> HashMap<String, BTreeMap<String, String>> {
    std::fs::read_to_string(path)
        .ok()
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default()
}

fn is_cloudflare_challenge(status: u16, headers: &[(String, String)], body: &[u8]) -> bool {
    if headers.iter().any(|(name, value)| {
        name.eq_ignore_ascii_case("cf-mitigated") && value.eq_ignore_ascii_case("challenge")
    }) {
        return true;
    }
    if !matches!(status, 403 | 429 | 503) {
        return false;
    }
    let text = String::from_utf8_lossy(body).to_ascii_lowercase();
    text.contains("just a moment")
        || text.contains("attention required! | cloudflare")
        || text.contains("challenges.cloudflare.com")
        || text.contains("cdn-cgi/challenge-platform")
        || text.contains("__cf_chl")
        || text.contains("cf-challenge")
}

struct ProxyRequest {
    method: String,
    path: String,
    headers: Vec<(String, String)>,
    body: Option<Vec<u8>>,
}

fn read_proxy_request<S: Read>(stream: &mut S) -> Option<ProxyRequest> {
    let mut raw = Vec::new();
    let mut buffer = [0u8; 8192];
    let head_end = loop {
        if let Some(position) = raw.windows(4).position(|window| window == b"\r\n\r\n") {
            break position;
        }
        if raw.len() > 64 * 1024 {
            return None;
        }
        let read = stream.read(&mut buffer).ok()?;
        if read == 0 {
            return None;
        }
        raw.extend_from_slice(&buffer[..read]);
    };
    let head = std::str::from_utf8(&raw[..head_end]).ok()?;
    let mut lines = head.split("\r\n");
    let request_line = lines.next()?;
    let mut parts = request_line.split_whitespace();
    let method = parts.next()?.to_string();
    let path = parts.next()?.to_string();
    let mut headers = Vec::new();
    let mut content_length = 0usize;
    let mut chunked = false;
    for line in lines {
        let Some((name, value)) = line.split_once(':') else {
            continue;
        };
        let name = name.trim().to_string();
        let value = value.trim().to_string();
        let lower = name.to_ascii_lowercase();
        if lower == "content-length" {
            content_length = value.parse().unwrap_or(0);
        } else if lower == "transfer-encoding" && value.to_ascii_lowercase().contains("chunked") {
            chunked = true;
        }
        headers.push((name, value));
    }
    let mut body = raw[head_end + 4..].to_vec();
    if chunked {
        // Read the whole chunked body until the zero-length chunk.
        loop {
            if let Some((decoded, _)) = decode_chunked_prefix(&body) {
                body = decoded;
                break;
            }
            let read = stream.read(&mut buffer).ok()?;
            if read == 0 {
                break;
            }
            body.extend_from_slice(&buffer[..read]);
        }
        return Some(ProxyRequest { method, path, headers, body: Some(body) });
    }
    if content_length > 0 {
        while body.len() < content_length {
            let read = stream.read(&mut buffer).ok()?;
            if read == 0 {
                break;
            }
            body.extend_from_slice(&buffer[..read]);
        }
        body.truncate(content_length);
        return Some(ProxyRequest { method, path, headers, body: Some(body) });
    }
    Some(ProxyRequest { method, path, headers, body: None })
}

fn decode_chunked_prefix(raw: &[u8]) -> Option<(Vec<u8>, usize)> {
    let mut out = Vec::new();
    let mut position = 0usize;
    loop {
        let line_end = raw[position..].windows(2).position(|window| window == b"\r\n")? + position;
        let line = std::str::from_utf8(&raw[position..line_end]).ok()?;
        let size = usize::from_str_radix(line.split(';').next()?.trim(), 16).ok()?;
        position = line_end + 2;
        if size == 0 {
            return Some((out, position));
        }
        if position + size + 2 > raw.len() {
            return None;
        }
        out.extend_from_slice(&raw[position..position + size]);
        position += size + 2;
    }
}

fn handle_proxy_connection(
    mut stream: TcpStream,
    client: &EchClient,
    target_host: &str,
    verified: &AtomicBool,
) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(15)));
    let mut raw = Vec::new();
    let mut buffer = [0u8; 4096];
    let head_end = loop {
        if let Some(position) = raw.windows(4).position(|window| window == b"\r\n\r\n") {
            break position;
        }
        if raw.len() > 32 * 1024 {
            return;
        }
        match stream.read(&mut buffer) {
            Ok(0) | Err(_) => return,
            Ok(read) => raw.extend_from_slice(&buffer[..read]),
        }
    };
    let head = String::from_utf8_lossy(&raw[..head_end]);
    let request_line = head.lines().next().unwrap_or("");
    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let authority = parts.next().unwrap_or("");
    if !method.eq_ignore_ascii_case("CONNECT") {
        let _ = stream.write_all(b"HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        return;
    }
    let (host, port) = authority
        .rsplit_once(':')
        .map(|(host, port)| (host.trim_matches(['[', ']']), port.parse::<u16>().unwrap_or(443)))
        .unwrap_or((authority, 443));
    let mitm = host.eq_ignore_ascii_case(target_host)
        || host
            .to_ascii_lowercase()
            .ends_with(&format!(".{}", target_host.to_ascii_lowercase()));
    if !mitm {
        let Ok(remote) = TcpStream::connect((host, port)) else {
            let _ = stream.write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            return;
        };
        let _ = stream.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n");
        let _ = stream.flush();
        tunnel(stream, remote);
        return;
    }
    if stream.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n").is_err() || stream.flush().is_err() {
        return;
    }
    let Some(config) = verify_server_config() else {
        return;
    };
    let Ok(conn) = rustls::ServerConnection::new(config) else {
        return;
    };
    let mut tls = StreamOwned::new(conn, stream);
    let deadline = Instant::now() + Duration::from_secs(15);
    while tls.conn.is_handshaking() {
        if Instant::now() >= deadline || tls.conn.complete_io(&mut tls.sock).is_err() {
            return;
        }
    }
    let Some(request) = read_proxy_request(&mut tls) else {
        return;
    };
    let mut upstream_headers = Vec::new();
    for (name, value) in request.headers {
        let lower = name.to_ascii_lowercase();
        if matches!(
            lower.as_str(),
            "proxy-connection" | "connection" | "content-length" | "accept-encoding" | "host"
        ) {
            continue;
        }
        upstream_headers.push((name, value));
    }
    let url = format!("https://{target_host}{}", request.path);
    let response = client.proxy_fetch(&request.method, &url, &upstream_headers, request.body.as_deref());
    match response {
        Ok((status, response_headers, body)) => {
            let challenge = is_cloudflare_challenge(status, &response_headers, &body);
            if !challenge && client.has_clearance(target_host) {
                verified.store(true, Ordering::Release);
            }
            let mut out = format!("HTTP/1.1 {status} {}\r\n", status_reason(status));
            for (name, value) in &response_headers {
                let lower = name.to_ascii_lowercase();
                if matches!(
                    lower.as_str(),
                    "connection" | "transfer-encoding" | "content-length" | "content-encoding" | "keep-alive"
                ) {
                    continue;
                }
                out.push_str(&format!("{name}: {value}\r\n"));
            }
            out.push_str(&format!("Content-Length: {}\r\nConnection: close\r\n\r\n", body.len()));
            let _ = tls.write_all(out.as_bytes());
            let _ = tls.write_all(&body);
            let _ = tls.flush();
        }
        Err(_) => {
            let _ = tls.write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            let _ = tls.flush();
        }
    }
}

fn tunnel(client: TcpStream, remote: TcpStream) {
    let Ok(mut client_read) = client.try_clone() else {
        return;
    };
    let Ok(mut remote_write) = remote.try_clone() else {
        return;
    };
    let forward = std::thread::spawn(move || {
        let _ = std::io::copy(&mut client_read, &mut remote_write);
        let _ = remote_write.shutdown(std::net::Shutdown::Both);
    });
    let mut client_write = client;
    let mut remote_read = remote;
    let _ = std::io::copy(&mut remote_read, &mut client_write);
    let _ = client_write.shutdown(std::net::Shutdown::Both);
    let _ = forward.join();
}

fn status_reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        201 => "Created",
        204 => "No Content",
        301 => "Moved Permanently",
        302 => "Found",
        303 => "See Other",
        304 => "Not Modified",
        307 => "Temporary Redirect",
        308 => "Permanent Redirect",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        409 => "Conflict",
        429 => "Too Many Requests",
        500 => "Internal Server Error",
        502 => "Bad Gateway",
        503 => "Service Unavailable",
        504 => "Gateway Timeout",
        _ => "OK",
    }
}

fn verify_server_config() -> Option<Arc<rustls::ServerConfig>> {
    static CERT: &[u8] = include_bytes!("verify_cert.der");
    static KEY: &[u8] = include_bytes!("verify_key.der");
    let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
    let cert = rustls::pki_types::CertificateDer::from(CERT.to_vec());
    let key = rustls::pki_types::PrivateKeyDer::Pkcs8(
        rustls::pki_types::PrivatePkcs8KeyDer::from(KEY.to_vec()),
    );
    let config = rustls::ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .ok()?
        .with_no_client_auth()
        .with_single_cert(vec![cert], key)
        .ok()?;
    Some(Arc::new(config))
}

fn browser_candidates() -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Some(value) = std::env::var_os("ProgramFiles(x86)") {
        out.push(PathBuf::from(value).join("Microsoft/Edge/Application/msedge.exe"));
        out.push(PathBuf::from(std::env::var_os("ProgramFiles(x86)").unwrap()).join("Google/Chrome/Application/chrome.exe"));
    }
    if let Some(value) = std::env::var_os("ProgramFiles") {
        out.push(PathBuf::from(&value).join("Microsoft/Edge/Application/msedge.exe"));
        out.push(PathBuf::from(&value).join("Google/Chrome/Application/chrome.exe"));
    }
    if let Some(value) = std::env::var_os("LOCALAPPDATA") {
        out.push(PathBuf::from(&value).join("Microsoft/Edge/Application/msedge.exe"));
        out.push(PathBuf::from(value).join("Google/Chrome/Application/chrome.exe"));
    }
    out.push(PathBuf::from("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"));
    out.push(PathBuf::from("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"));
    out.push(PathBuf::from("/usr/bin/google-chrome"));
    out.push(PathBuf::from("/usr/bin/chromium"));
    out.push(PathBuf::from("/usr/bin/chromium-browser"));
    out
}

fn launch_verification_browser(
    port: u16,
    host: &str,
    path: &str,
    user_agent: &str,
) -> Option<(std::process::Child, PathBuf)> {
    let executable = browser_candidates()
        .into_iter()
        .find(|candidate| candidate.is_file())?;
    let profile = std::env::temp_dir().join(format!(
        "fp-ech-verify-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|value| value.as_millis())
            .unwrap_or(0)
    ));
    let _ = std::fs::create_dir_all(&profile);
    let url = format!(
        "https://{host}{}",
        if path.starts_with('/') {
            path.to_string()
        } else {
            format!("/{path}")
        }
    );
    let child = Command::new(executable)
        .arg(format!("--user-agent={user_agent}"))
        .arg(format!("--proxy-server=http://127.0.0.1:{port}"))
        .arg("--ignore-certificate-errors")
        .arg("--no-first-run")
        .arg("--no-default-browser-check")
        .arg("--disable-features=Translate,MediaRouter")
        .arg("--window-size=560,760")
        .arg(format!("--user-data-dir={}", profile.display()))
        .arg(url)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    Some((child, profile))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    #[ignore]
    fn live_ech_fetch() {
        let client = EchClient::new();
        let headers: Vec<(String, String)> = vec![
            ("user-agent".into(), "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36".into()),
            ("accept".into(), "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8".into()),
            ("accept-language".into(), "zh-CN,zh;q=0.9,en;q=0.8".into()),
        ];
        let response = client
            .fetch("GET", "https://thisav2.com/cn/dldss-604", &headers, None, Duration::from_secs(20))
            .expect("ECH fetch");
        assert_eq!(response.status, 200);
        assert!(response.body.contains("DLDSS-604"));
    }

    #[test]
    fn public_ipv4_filter_rejects_local_and_documentation_ranges() {
        for blocked in ["10.0.0.1", "127.0.0.1", "172.16.0.1", "192.168.1.1", "203.0.113.1", "224.0.0.1"] {
            assert!(!is_public_ipv4(&blocked.parse().unwrap()), "{blocked}");
        }
        for public in ["104.26.6.212", "172.67.73.157"] {
            assert!(is_public_ipv4(&public.parse().unwrap()), "{public}");
        }
    }
}
