//! ECH transport for V2 sources that opt in via `manifest.ech`.
//!
//! HTTPS, DoH, TLS ECH, the sticky edge and the BoringSSL/HTTP-2 pool come from
//! the vendored LinDo `native-ech` gateway (GPL-3.0); this module keeps the V2
//! redirect, cookie-jar and manual Cloudflare verification policy.

use std::collections::{BTreeMap, HashMap};
use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use base64::Engine;
use lindo_ech::proxy::GatewayRouteMode;
use rustls::StreamOwned;
use url::Url;

use super::{
    response_headers_map, validate_status, V2Error, V2HttpRequest, V2HttpResponse,
    MAX_RESPONSE_BYTES,
};

type HttpResponseParts = (u16, Vec<(String, String)>, Vec<u8>);

struct GatewayClient {
    client: reqwest::Client,
    runtime: tokio::runtime::Runtime,
}

/// Starts LinDo's local ECH gateway once and returns a reqwest client that
/// talks to it through the generated local CA.
fn gateway_client() -> Result<&'static GatewayClient, V2Error> {
    static CLIENT: OnceLock<Result<GatewayClient, String>> = OnceLock::new();
    let entry = CLIENT.get_or_init(|| {
        let ca_json = lindo_ech::generate_ca_json()?;
        let value: serde_json::Value =
            serde_json::from_str(&ca_json).map_err(|e| format!("parse CA JSON: {e}"))?;
        let cert_pem = value
            .get("certPem")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "generated CA has no certPem".to_string())?;
        let key_pem = value
            .get("keyPem")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "generated CA has no keyPem".to_string())?;
        let port = lindo_ech::start_gateway_with_mode(
            cert_pem,
            key_pem,
            0,
            false,
            GatewayRouteMode::EchDirect,
        )?;
        let root = reqwest::Certificate::from_pem(cert_pem.as_bytes())
            .map_err(|e| format!("load generated CA: {e}"))?;
        let proxy = reqwest::Proxy::all(format!("http://127.0.0.1:{port}"))
            .map_err(|e| format!("configure gateway proxy: {e}"))?;
        let client = reqwest::Client::builder()
            // Clear ambient/system proxies BEFORE adding the local ECH gateway
            // proxy: `no_proxy()` clears every configured proxy, so calling it
            // after `.proxy(...)` would silently bypass the gateway.
            .no_proxy()
            .proxy(proxy)
            .add_root_certificate(root)
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .map_err(|e| format!("build gateway client: {e}"))?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("fp-native-ech")
            .enable_all()
            .build()
            .map_err(|e| format!("build gateway runtime: {e}"))?;
        Ok(GatewayClient { client, runtime })
    });
    entry
        .as_ref()
        .map_err(|e| V2Error::host(format!("V2 native ECH gateway unavailable: {e}")))
}

#[derive(Clone)]
pub struct EchClient {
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
                let content_type = response_headers
                    .iter()
                    .find(|(name, _)| name.eq_ignore_ascii_case("content-type"))
                    .map(|(_, value)| value.to_ascii_lowercase())
                    .unwrap_or_default();
                let binary = content_type.starts_with("application/octet-stream");
                let headers = response_headers_map(
                    response_headers
                        .iter()
                        .map(|(name, value)| (name.as_str(), value.as_str())),
                );
                if let Ok(text) = String::from_utf8(raw_body.clone()) {
                    return Ok(V2HttpResponse {
                        status,
                        body: text,
                        body_base64: binary.then(|| {
                            base64::engine::general_purpose::STANDARD.encode(&raw_body)
                        }),
                        headers,
                    });
                }
                let encoded = base64::engine::general_purpose::STANDARD.encode(&raw_body);
                return Ok(V2HttpResponse {
                    status,
                    body: String::new(),
                    body_base64: Some(encoded),
                    headers,
                });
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
    ) -> Result<HttpResponseParts, V2Error> {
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
    ) -> Result<HttpResponseParts, V2Error> {
        lindo_ech::proxy::add_mitm_host(host);
        let gateway = gateway_client()?;
        let url = format!("https://{host}{path}");
        let method = reqwest::Method::from_bytes(method.as_bytes())
            .map_err(|_| V2Error::host("V2 ECH invalid method"))?;
        let mut forwarded: Vec<(String, String)> = Vec::with_capacity(headers.len() + 1);
        let mut has_encoding = false;
        for (name, value) in headers {
            let lower = name.to_ascii_lowercase();
            if matches!(
                lower.as_str(),
                "host" | "connection" | "content-length" | "transfer-encoding"
            ) {
                continue;
            }
            if lower == "accept-encoding" {
                has_encoding = true;
            }
            forwarded.push((name.clone(), value.clone()));
        }
        if !has_encoding {
            forwarded.push(("Accept-Encoding".into(), "identity".into()));
        }
        let body = body.map(|bytes| bytes.to_vec());
        gateway.runtime.block_on(async {
            let mut builder = gateway.client.request(method, &url);
            for (name, value) in &forwarded {
                builder = builder.header(name.as_str(), value.as_str());
            }
            if let Some(body) = body {
                builder = builder.body(body);
            }
            let mut response = builder
                .timeout(timeout)
                .send()
                .await
                .map_err(|e| V2Error::host(format!("V2 ECH request failed: {e}")))?;
            let status = response.status().as_u16();
            let response_headers: Vec<(String, String)> = response
                .headers()
                .iter()
                .map(|(name, value)| {
                    (
                        name.as_str().to_owned(),
                        value.to_str().unwrap_or("").to_owned(),
                    )
                })
                .collect();
            let mut body = Vec::new();
            while let Some(chunk) = response
                .chunk()
                .await
                .map_err(|e| V2Error::host(format!("V2 ECH response failed: {e}")))?
            {
                if body.len() + chunk.len() > MAX_RESPONSE_BYTES + 64 * 1024 {
                    return Err(V2Error::host("V2 HTTP response exceeds size limit"));
                }
                body.extend_from_slice(&chunk);
            }
            Ok((status, response_headers, body))
        })
    }
    fn apply_stored_cookies(&self, host: &str, headers: &mut Vec<(String, String)>) {
        let stored = self
            .cookies
            .lock()
            .ok()
            .and_then(|map| map.get(host).cloned())
            .unwrap_or_default();
        let mut merged: BTreeMap<String, String> = BTreeMap::new();
        for (name, value) in stored {
            merged.insert(name, value);
        }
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
}
