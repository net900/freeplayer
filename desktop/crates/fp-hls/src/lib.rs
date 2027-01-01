//! Loopback HLS proxy, ported from `local_hls_proxy.dart`.
//!
//! A local JS source only returns upstream playlist URLs. This proxy fetches
//! the playlist with the source's headers, rewrites every URI (variant
//! playlists, keys and segments) to `127.0.0.1`, forwards the bytes, caches
//! whole segments and prefetches the next few while the player is busy.
//!
//! The player never sees the upstream host or its Referer requirements.

use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::net::Ipv4Addr;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

use axum::body::{Body, Bytes};
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode};
use axum::response::Response;
use axum::routing::get;
use axum::Router;
use regex::Regex;
use reqwest::header::{ACCEPT_ENCODING, CONTENT_RANGE, CONTENT_TYPE, RANGE};
use reqwest::redirect::{Action, Attempt, Policy};
use thiserror::Error;
use tokio::net::TcpListener;
use url::{Host, Url};

const MAX_STREAMS: usize = 24;
const MAX_TOKENS: usize = 6_000;
const MAX_CACHE_BYTES: usize = 64 << 20;
const MAX_PREFETCH_BYTES: usize = 32 << 20;
const MAX_PLAYLIST_BYTES: usize = 16 << 20;
const MAX_RESPONSE_BYTES: usize = 64 << 20;
const MAX_REDIRECTS: usize = 5;
const PREFETCH_AHEAD: usize = 8;
const PREFETCH_CONCURRENCY: usize = 3;

fn same_media_site(previous: &Url, next: &Url) -> bool {
    let (Some(Host::Domain(left)), Some(Host::Domain(right))) = (previous.host(), next.host()) else {
        return false;
    };
    let left = left.trim_end_matches('.').to_ascii_lowercase();
    let right = right.trim_end_matches('.').to_ascii_lowercase();
    left == right
        || (left.contains('.') && right.ends_with(&format!(".{left}")))
        || (right.contains('.') && left.ends_with(&format!(".{right}")))
}

fn redirect_action(attempt: Attempt<'_>) -> Action {
    if attempt.previous().len() >= MAX_REDIRECTS {
        return attempt.error("too many redirects");
    }
    let Some(previous) = attempt.previous().last() else {
        return attempt.follow();
    };
    let next = attempt.url();
    if !matches!(next.scheme(), "http" | "https")
        || next.host_str().is_none()
        || !next.username().is_empty()
        || next.password().is_some()
    {
        return attempt.error("unsafe redirect target");
    }
    if !same_media_site(previous, next) || (previous.scheme() == "https" && next.scheme() == "http") {
        return attempt.error("cross-origin redirect is not allowed");
    }
    let previous_port = previous.port_or_known_default();
    let next_port = next.port_or_known_default();
    let upgrade = previous.scheme() == "http"
        && next.scheme() == "https"
        && previous_port == Some(80)
        && next_port == Some(443);
    if previous_port != next_port && !upgrade {
        return attempt.error("redirect port change is not allowed");
    }
    attempt.follow()
}

#[derive(Debug, Error)]
pub enum HlsError {
    #[error("{0}")]
    Message(String),
    #[error(transparent)]
    Http(#[from] reqwest::Error),
    #[error(transparent)]
    Io(#[from] std::io::Error),
    #[error(transparent)]
    Url(#[from] url::ParseError),
}

fn msg(message: impl Into<String>) -> HlsError {
    HlsError::Message(message.into())
}

#[derive(Clone)]
pub struct HlsProxy {
    inner: Arc<ProxyInner>,
}

struct ProxyInner {
    port: u16,
    state: Arc<ProxyState>,
    task: Mutex<Option<tokio::task::JoinHandle<()>>>,
}

impl Drop for ProxyInner {
    fn drop(&mut self) {
        if let Ok(mut task) = self.task.lock() {
            if let Some(task) = task.take() {
                task.abort();
            }
        }
    }
}

impl HlsProxy {
    pub async fn start() -> Result<Self, HlsError> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?;
        let port = listener.local_addr()?.port();
        let state = Arc::new(ProxyState {
            client: reqwest::Client::builder()
                // The app's V2 transport bypasses system proxies; the proxy must
                // reach the same CDN edge directly even if the OS has a proxy note.
                .no_proxy()
                .connect_timeout(Duration::from_secs(15))
                // Slow US CDNs can take 40s+ for one segment. Never use a total
                // request timeout here; only fail when the socket actually stalls.
                .read_timeout(Duration::from_secs(60))
                .pool_idle_timeout(Some(Duration::from_secs(20)))
                .redirect(Policy::custom(redirect_action))
                .build()?,
            registry: Mutex::new(Registry::default()),
        });
        let app = Router::new()
            .route("/p/{id}/{key}", get(playlist).head(playlist))
            .route("/r/{id}/{token}", get(resource).head(resource))
            .with_state(state.clone());
        let task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        Ok(Self {
            inner: Arc::new(ProxyInner {
                port,
                state,
                task: Mutex::new(Some(task)),
            }),
        })
    }

    pub fn port(&self) -> u16 {
        self.inner.port
    }

    /// Registers a playlist and returns the loopback URL to play.
    pub async fn register(
        &self,
        playlist_url: &str,
        headers: &BTreeMap<String, String>,
    ) -> Result<String, HlsError> {
        let url = Url::parse(playlist_url)?;
        if !matches!(url.scheme(), "http" | "https")
            || !url.has_host()
            || !url.username().is_empty()
            || url.password().is_some()
        {
            return Err(msg("播放地址无效"));
        }
        let (id, key) = self.inner.state.register(url, headers.clone());
        Ok(format!(
            "http://127.0.0.1:{}/p/{id}/{key}.m3u8",
            self.inner.port
        ))
    }
}

struct ProxyState {
    client: reqwest::Client,
    registry: Mutex<Registry>,
}

#[derive(Default)]
struct Registry {
    streams: HashMap<String, Arc<Mutex<Stream>>>,
    order: VecDeque<String>,
    sequence: u64,
}

struct Stream {
    url: Url,
    key: String,
    headers: BTreeMap<String, String>,
    tokens: HashMap<String, Url>,
    token_order: VecDeque<String>,
    by_url: HashMap<String, String>,
    order: Vec<Url>,
    /// Same order as `order`, already stringified so a segment request does
    /// not allocate one String per playlist entry while locating itself.
    order_keys: Vec<String>,
    cache: HashMap<String, Fetched>,
    cache_order: VecDeque<String>,
    cache_bytes: usize,
    fetching: HashSet<String>,
}

impl Stream {
    fn new(url: Url, headers: BTreeMap<String, String>) -> Self {
        Self {
            url,
            key: random_hex(),
            headers,
            tokens: HashMap::new(),
            token_order: VecDeque::new(),
            by_url: HashMap::new(),
            order: Vec::new(),
            order_keys: Vec::new(),
            cache: HashMap::new(),
            cache_order: VecDeque::new(),
            cache_bytes: 0,
            fetching: HashSet::new(),
        }
    }

    fn token_for_key(&mut self, key: &str, url: &Url) -> String {
        if let Some(token) = self.by_url.get(key) {
            return token.clone();
        }
        let token = random_hex();
        self.by_url.insert(key.to_string(), token.clone());
        self.tokens.insert(token.clone(), url.clone());
        self.token_order.push_back(token.clone());
        while self.tokens.len() > MAX_TOKENS {
            let Some(oldest) = self.token_order.pop_front() else {
                break;
            };
            self.tokens.remove(&oldest);
            self.by_url.retain(|_, value| value != &oldest);
        }
        token
    }

    fn token_for(&mut self, url: &Url) -> String {
        let key = url.to_string();
        self.token_for_key(&key, url)
    }

    fn cache_put(&mut self, key: String, fetched: Fetched) {
        if self.cache.contains_key(&key) || fetched.body.len() > MAX_CACHE_BYTES {
            return;
        }
        self.cache_bytes += fetched.body.len();
        self.cache.insert(key.clone(), fetched);
        self.cache_order.push_back(key);
        while self.cache_bytes > MAX_CACHE_BYTES && !self.cache_order.is_empty() {
            let Some(oldest) = self.cache_order.pop_front() else {
                break;
            };
            if let Some(removed) = self.cache.remove(&oldest) {
                self.cache_bytes -= removed.body.len();
            }
        }
    }
}

impl ProxyState {
    fn register(&self, url: Url, headers: BTreeMap<String, String>) -> (String, String) {
        let mut registry = self
            .registry
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        registry.sequence += 1;
        let id = format!("h{}", registry.sequence);
        let stream = Stream::new(url, headers);
        let key = stream.key.clone();
        registry
            .streams
            .insert(id.clone(), Arc::new(Mutex::new(stream)));
        registry.order.push_back(id.clone());
        while registry.streams.len() > MAX_STREAMS {
            let Some(oldest) = registry.order.pop_front() else {
                break;
            };
            registry.streams.remove(&oldest);
        }
        (id, key)
    }

    fn stream(&self, id: &str) -> Option<Arc<Mutex<Stream>>> {
        self.registry
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .streams
            .get(id)
            .cloned()
    }

    async fn fetch(
        &self,
        url: &Url,
        headers: &BTreeMap<String, String>,
        range: Option<&str>,
        limit: usize,
    ) -> Result<Fetched, HlsError> {
        // Transient CDN/network failures are common on mobile-style edges; a
        // short retry keeps the local proxy from turning them into a fatal 502.
        let mut attempt = 0u8;
        loop {
            let result = self.fetch_once(url, headers, range, limit).await;
            let retry = match &result {
                Ok(fetched) => fetched.status == 408 || fetched.status == 429 || fetched.status >= 500,
                Err(_) => true,
            };
            if !retry || attempt >= 3 {
                return result;
            }
            attempt += 1;
            tokio::time::sleep(Duration::from_millis(180 * attempt as u64)).await;
        }
    }

    async fn fetch_once(
        &self,
        url: &Url,
        headers: &BTreeMap<String, String>,
        range: Option<&str>,
        limit: usize,
    ) -> Result<Fetched, HlsError> {
        let mut request = self
            .client
            .get(url.clone())
            .header(ACCEPT_ENCODING, "identity");
        let mut has_accept = false;
        for (name, value) in headers {
            if name.eq_ignore_ascii_case("accept") {
                has_accept = true;
            }
            request = request.header(name, value);
        }
        if !has_accept {
            request = request.header(reqwest::header::ACCEPT, "*/*");
        }
        if let Some(range) = range.filter(|range| !range.is_empty()) {
            request = request.header(RANGE, range);
        }
        let mut response = request.send().await?;
        let status = response.status().as_u16();
        let content_type = response
            .headers()
            .get(CONTENT_TYPE)
            .and_then(|value| value.to_str().ok())
            .map(str::to_string);
        let content_range = response
            .headers()
            .get(CONTENT_RANGE)
            .and_then(|value| value.to_str().ok())
            .map(str::to_string);
        if response
            .content_length()
            .is_some_and(|length| length > limit as u64)
        {
            return Err(msg("上游响应过大"));
        }
        let mut body = Vec::new();
        while let Some(chunk) = response.chunk().await? {
            if chunk.len() > limit - body.len() {
                return Err(msg("上游响应过大"));
            }
            body.extend_from_slice(&chunk);
        }
        Ok(Fetched {
            status,
            body: Bytes::from(body),
            content_type,
            content_range,
        })
    }
}

#[derive(Clone)]
struct Fetched {
    status: u16,
    /// Reference-counted so cache inserts and HTTP responses never copy a
    /// segment body.
    body: Bytes,
    content_type: Option<String>,
    content_range: Option<String>,
}

async fn playlist(
    State(state): State<Arc<ProxyState>>,
    Path((id, key_segment)): Path<(String, String)>,
    method: Method,
) -> Response {
    if method != Method::GET && method != Method::HEAD {
        return plain(StatusCode::METHOD_NOT_ALLOWED);
    }
    let Some(supplied) = key_segment.strip_suffix(".m3u8") else {
        return plain(StatusCode::NOT_FOUND);
    };
    let Some(stream) = state.stream(&id) else {
        return plain(StatusCode::NOT_FOUND);
    };
    let (url, headers, key) = {
        let stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        (
            stream.url.clone(),
            stream.headers.clone(),
            stream.key.clone(),
        )
    };
    if !constant_time_eq(&key, supplied) {
        return plain(StatusCode::NOT_FOUND);
    }
    let log_errors = std::env::var_os("FP_HLS_LOG").is_some();
    let redacted = format!("{}://{}{}", url.scheme(), url.authority(), url.path());
    let fetched = match state.fetch(&url, &headers, None, MAX_PLAYLIST_BYTES).await {
        Ok(fetched) => fetched,
        Err(error) => {
            if log_errors {
                eprintln!("hls playlist fetch failed upstream={redacted} err={error}");
            }
            return plain(StatusCode::BAD_GATEWAY);
        }
    };
    if !(200..300).contains(&fetched.status) {
        if log_errors {
            eprintln!("hls playlist upstream={redacted} status={}", fetched.status);
        }
        return plain(StatusCode::BAD_GATEWAY);
    }
    let text = String::from_utf8_lossy(&fetched.body);
    if !text.trim_start().starts_with("#EXTM3U") {
        if log_errors {
            eprintln!(
                "hls playlist upstream={redacted} not-m3u8 content_type={:?} head={:?}",
                fetched.content_type,
                text.chars().take(120).collect::<String>()
            );
        }
        return plain(StatusCode::BAD_GATEWAY);
    }
    let body = rewrite(&id, &stream, &text, &url);
    playlist_response(&body, method)
}

async fn resource(
    State(state): State<Arc<ProxyState>>,
    Path((id, token)): Path<(String, String)>,
    method: Method,
    headers: HeaderMap,
) -> Response {
    if method != Method::GET && method != Method::HEAD {
        return plain(StatusCode::METHOD_NOT_ALLOWED);
    }
    let Some(stream) = state.stream(&id) else {
        return plain(StatusCode::NOT_FOUND);
    };
    let url = {
        let stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        stream.tokens.get(&token).cloned()
    };
    let Some(url) = url else {
        return plain(StatusCode::NOT_FOUND);
    };

    let range = headers
        .get(RANGE)
        .and_then(|value| value.to_str().ok())
        .map(str::to_string);
    let whole = range
        .as_deref()
        .map(|range| range.is_empty() || range == "bytes=0-")
        .unwrap_or(true);
    let key = url.to_string();

    if whole {
        let hit = {
            let stream = stream.lock().unwrap_or_else(|error| error.into_inner());
            stream.cache.get(&key).cloned()
        };
        if let Some(hit) = hit {
            prefetch(&state, &stream, &url);
            return fetched_response(&hit, method);
        }
    }

    let upstream_headers = {
        let stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        stream.headers.clone()
    };
    let fetched = match state
        .fetch(
            &url,
            &upstream_headers,
            range.as_deref(),
            MAX_RESPONSE_BYTES,
        )
        .await
    {
        Ok(fetched) => fetched,
        Err(_) => return plain(StatusCode::BAD_GATEWAY),
    };
    if !(200..300).contains(&fetched.status) {
        return plain(StatusCode::BAD_GATEWAY);
    }

    let looks_playlist = fetched
        .content_type
        .as_deref()
        .map(|value| {
            let value = value.to_ascii_lowercase();
            value.contains("mpegurl") || value.contains("m3u8")
        })
        .unwrap_or(false)
        || starts_with_playlist(&fetched.body);
    if looks_playlist {
        let text = String::from_utf8_lossy(&fetched.body);
        if text.trim_start().starts_with("#EXTM3U") {
            let body = rewrite(&id, &stream, &text, &url);
            return playlist_response(&body, method);
        }
    }

    if whole && fetched.status == 200 {
        {
            let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
            stream.cache_put(key, fetched.clone());
        }
        prefetch(&state, &stream, &url);
    }
    fetched_response(&fetched, method)
}

/// Downloads the following segments while the player is busy with this one.
fn prefetch(state: &Arc<ProxyState>, stream: &Arc<Mutex<Stream>>, url: &Url) {
    let key = url.to_string();
    let (planned, headers): (Vec<(String, Url)>, BTreeMap<String, String>) = {
        let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        let Some(index) = stream.order_keys.iter().position(|item| item == &key) else {
            return;
        };
        let mut planned = Vec::new();
        for step in 1..=PREFETCH_AHEAD {
            let Some(next) = stream.order.get(index + step).cloned() else {
                break;
            };
            let next_key = next.to_string();
            if stream.cache.contains_key(&next_key) || stream.fetching.contains(&next_key) {
                continue;
            }
            if stream.fetching.len() >= PREFETCH_CONCURRENCY {
                break;
            }
            stream.fetching.insert(next_key.clone());
            planned.push((next_key, next));
        }
        (planned, stream.headers.clone())
    };

    for (key, next) in planned {
        let state = state.clone();
        let stream = stream.clone();
        let headers = headers.clone();
        tokio::spawn(async move {
            if let Ok(fetched) = state.fetch(&next, &headers, None, MAX_PREFETCH_BYTES).await {
                if fetched.status == 200 && fetched.body.len() <= MAX_PREFETCH_BYTES {
                    let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
                    stream.cache_put(key.clone(), fetched);
                }
            }
            let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
            stream.fetching.remove(&key);
        });
    }
}

/// Compiled once: playlists are re-fetched every few seconds during playback.
static URI_PATTERN: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r#"URI="([^"]+)""#).expect("uri pattern"));

fn resolve_media(base: &Url, raw: &str) -> Option<Url> {
    let raw = raw.trim();
    if raw.is_empty() {
        return None;
    }
    let resolved = base.join(raw).ok()?;
    (matches!(resolved.scheme(), "http" | "https") && resolved.has_host()).then_some(resolved)
}

fn constant_time_eq(left: &str, right: &str) -> bool {
    let (left, right) = (left.as_bytes(), right.as_bytes());
    if left.len() != right.len() {
        return false;
    }
    left.iter()
        .zip(right)
        .fold(0u8, |acc, (a, b)| acc | (a ^ b))
        == 0
}

fn rewrite(id: &str, stream: &Arc<Mutex<Stream>>, source: &str, base: &Url) -> String {
    let variants = source.contains("#EXT-X-STREAM-INF");
    let normalized = source.replace("\r\n", "\n");
    let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
    let mut out = Vec::new();
    let mut order = Vec::new();
    let mut order_keys = Vec::new();

    for line in normalized.split('\n') {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            out.push(line.to_string());
            continue;
        }
        if trimmed.starts_with('#') {
            let stream_ref = &mut *stream;
            let rewritten = URI_PATTERN
                .replace_all(trimmed, |captures: &regex::Captures| {
                    match resolve_media(base, &captures[1]) {
                        Some(resolved) => {
                            let token = stream_ref.token_for(&resolved);
                            format!("URI=\"/r/{id}/{token}\"")
                        }
                        None => "URI=\"\"".to_string(),
                    }
                })
                .to_string();
            out.push(rewritten);
            continue;
        }
        let Some(resolved) = resolve_media(base, trimmed) else {
            continue;
        };
        let key = resolved.to_string();
        let token = stream.token_for_key(&key, &resolved);
        if !variants {
            order.push(resolved);
            order_keys.push(key);
        }
        out.push(format!("/r/{id}/{token}"));
    }

    if !variants {
        stream.order = order;
        stream.order_keys = order_keys;
    }
    out.join("\n")
}

fn random_hex() -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut bytes = [0u8; 12];
    rand::fill(&mut bytes);
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

fn starts_with_playlist(body: &[u8]) -> bool {
    if body.len() < 7 {
        return false;
    }
    let end = body.len().min(16);
    String::from_utf8_lossy(&body[..end])
        .trim_start()
        .starts_with("#EXTM3U")
}

fn playlist_response(body: &str, method: Method) -> Response {
    let bytes = Bytes::copy_from_slice(body.as_bytes());
    let mut response = Response::new(if method == Method::HEAD {
        Body::empty()
    } else {
        Body::from(bytes.clone())
    });
    *response.status_mut() = StatusCode::OK;
    let headers = response.headers_mut();
    headers.insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("application/vnd.apple.mpegurl"),
    );
    headers.insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&bytes.len().to_string()).unwrap(),
    );
    headers.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    response
}

fn fetched_response(fetched: &Fetched, method: Method) -> Response {
    let mut response = Response::new(if method == Method::HEAD {
        Body::empty()
    } else {
        Body::from(fetched.body.clone())
    });
    *response.status_mut() = if fetched.status == 206 {
        StatusCode::PARTIAL_CONTENT
    } else {
        StatusCode::OK
    };
    let headers = response.headers_mut();
    headers.insert(
        header::CONTENT_TYPE,
        HeaderValue::from_str(
            fetched
                .content_type
                .as_deref()
                .unwrap_or("application/octet-stream"),
        )
        .unwrap_or_else(|_| HeaderValue::from_static("application/octet-stream")),
    );
    headers.insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&fetched.body.len().to_string()).unwrap(),
    );
    headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    headers.insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("private, max-age=3600"),
    );
    if let Some(content_range) = &fetched.content_range {
        if let Ok(value) = HeaderValue::from_str(content_range) {
            headers.insert(header::CONTENT_RANGE, value);
        }
    }
    response
}

fn plain(status: StatusCode) -> Response {
    let mut response = Response::new(Body::empty());
    *response.status_mut() = status;
    response
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    use axum::extract::State as AxumState;
    use axum::http::HeaderMap as AxumHeaders;
    use axum::http::Uri;

    struct Origin {
        base: String,
        hits: Arc<Mutex<HashMap<String, usize>>>,
        handle: tokio::task::JoinHandle<()>,
    }

    impl Origin {
        async fn start(files: HashMap<String, (String, Vec<u8>)>, require_token: bool) -> Self {
            let hits = Arc::new(Mutex::new(HashMap::new()));
            let state = (Arc::new(files), hits.clone(), require_token);
            let app = Router::new().fallback(origin_handler).with_state(state);
            let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
            let addr = listener.local_addr().unwrap();
            let handle = tokio::spawn(async move {
                let _ = axum::serve(listener, app).await;
            });
            Self {
                base: format!("http://{addr}"),
                hits,
                handle,
            }
        }

        fn url(&self, path: &str) -> String {
            format!("{}{}", self.base, path)
        }

        fn hits(&self, path: &str) -> usize {
            *self.hits.lock().unwrap().get(path).unwrap_or(&0)
        }
    }

    impl Drop for Origin {
        fn drop(&mut self) {
            self.handle.abort();
        }
    }

    type OriginState = (
        Arc<HashMap<String, (String, Vec<u8>)>>,
        Arc<Mutex<HashMap<String, usize>>>,
        bool,
    );

    async fn origin_handler(
        AxumState((files, hits, require_token)): AxumState<OriginState>,
        uri: Uri,
        headers: AxumHeaders,
        method: Method,
    ) -> Response {
        let path = uri.path().to_string();
        *hits.lock().unwrap().entry(path.clone()).or_insert(0) += 1;
        if require_token
            && headers.get("x-token").and_then(|value| value.to_str().ok()) != Some("abc")
        {
            return plain(StatusCode::FORBIDDEN);
        }
        let Some((content_type, body)) = files.get(&path) else {
            return plain(StatusCode::NOT_FOUND);
        };
        if method == Method::HEAD {
            return response_with(StatusCode::OK, content_type, Vec::new(), None);
        }
        let range = headers
            .get(header::RANGE)
            .and_then(|value| value.to_str().ok())
            .and_then(|value| parse_range(value, body.len()));
        match range {
            Some((start, end)) => response_with(
                StatusCode::PARTIAL_CONTENT,
                content_type,
                body[start..=end].to_vec(),
                Some(format!("bytes {start}-{end}/{}", body.len())),
            ),
            None => response_with(StatusCode::OK, content_type, body.clone(), None),
        }
    }

    fn response_with(
        status: StatusCode,
        content_type: &str,
        body: Vec<u8>,
        content_range: Option<String>,
    ) -> Response {
        let length = body.len();
        let mut response = Response::new(Body::from(body));
        *response.status_mut() = status;
        response.headers_mut().insert(
            header::CONTENT_TYPE,
            HeaderValue::from_str(content_type).unwrap(),
        );
        response.headers_mut().insert(
            header::CONTENT_LENGTH,
            HeaderValue::from_str(&length.to_string()).unwrap(),
        );
        if let Some(range) = content_range {
            response.headers_mut().insert(
                header::CONTENT_RANGE,
                HeaderValue::from_str(&range).unwrap(),
            );
        }
        response
    }

    fn parse_range(value: &str, size: usize) -> Option<(usize, usize)> {
        let spec = value.strip_prefix("bytes=")?.split(',').next()?.trim();
        let (left, right) = spec.split_once('-')?;
        let start: usize = left.trim().parse().ok()?;
        let end = if right.trim().is_empty() {
            size - 1
        } else {
            right.trim().parse::<usize>().ok()?.min(size - 1)
        };
        (start < size && end >= start).then_some((start, end))
    }

    fn fixtures() -> HashMap<String, (String, Vec<u8>)> {
        let mut files = HashMap::new();
        files.insert(
            "/master.m3u8".to_string(),
            (
                "application/vnd.apple.mpegurl".to_string(),
                b"#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\nv1/index.m3u8\n".to_vec(),
            ),
        );
        files.insert(
            "/v1/index.m3u8".to_string(),
            (
                "application/vnd.apple.mpegurl".to_string(),
                b"#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"../key.bin\"\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg0.ts\n#EXTINF:4,\nseg1.ts\n".to_vec(),
            ),
        );
        files.insert(
            "/v1/seg0.ts".to_string(),
            ("video/mp2t".to_string(), (0..=15).collect()),
        );
        files.insert(
            "/v1/seg1.ts".to_string(),
            ("video/mp2t".to_string(), (100..=131).collect()),
        );
        files.insert(
            "/key.bin".to_string(),
            ("application/octet-stream".to_string(), vec![9u8; 16]),
        );
        files
    }

    async fn setup(require_token: bool) -> (Origin, HlsProxy, String) {
        let origin = Origin::start(fixtures(), require_token).await;
        let proxy = HlsProxy::start().await.unwrap();
        let mut headers = BTreeMap::new();
        headers.insert("x-token".to_string(), "abc".to_string());
        let url = proxy
            .register(&origin.url("/master.m3u8"), &headers)
            .await
            .unwrap();
        (origin, proxy, url)
    }

    fn lines(text: &str) -> Vec<String> {
        text.lines()
            .filter(|line| !line.trim().is_empty() && !line.trim_start().starts_with('#'))
            .map(str::to_string)
            .collect()
    }

    #[tokio::test]
    async fn rewrites_master_and_variant_playlists() {
        let (origin, _proxy, url) = setup(true).await;
        let client = reqwest::Client::new();
        let master = client.get(&url).send().await.unwrap();
        assert_eq!(master.status(), StatusCode::OK);
        assert_eq!(
            master
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|value| value.to_str().ok()),
            Some("application/vnd.apple.mpegurl")
        );
        let body = master.text().await.unwrap();
        assert!(body.contains("URI=\"/r/h1/"), "{body}");
        assert!(!body.contains("v1/index.m3u8"), "{body}");
        let variant_path = lines(&body)[0].clone();
        assert!(variant_path.starts_with("/r/h1/"));

        let variant = client
            .get(format!("http://127.0.0.1:{}{variant_path}", _proxy.port()))
            .send()
            .await
            .unwrap();
        assert_eq!(variant.status(), StatusCode::OK);
        let variant_body = variant.text().await.unwrap();
        assert_eq!(lines(&variant_body).len(), 2);
        assert!(variant_body.contains("URI=\"/r/h1/"), "{variant_body}");
        assert!(origin.hits("/v1/index.m3u8") == 1);
    }

    #[tokio::test]
    async fn forwards_segments_and_caches_whole_objects() {
        let (origin, proxy, url) = setup(true).await;
        let client = reqwest::Client::new();
        let master = client.get(&url).send().await.unwrap().text().await.unwrap();
        let variant_path = lines(&master)[0].clone();
        let variant = client
            .get(format!("http://127.0.0.1:{}{variant_path}", proxy.port()))
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        let segments = lines(&variant);
        let first = client
            .get(format!("http://127.0.0.1:{}{}", proxy.port(), segments[0]))
            .send()
            .await
            .unwrap();
        assert_eq!(first.status(), StatusCode::OK);
        assert_eq!(
            first.bytes().await.unwrap().as_ref(),
            &(0..=15).collect::<Vec<u8>>()
        );
        assert_eq!(origin.hits("/v1/seg0.ts"), 1);

        // The second request is a cache hit: the origin is not asked again.
        let second = client
            .get(format!("http://127.0.0.1:{}{}", proxy.port(), segments[0]))
            .send()
            .await
            .unwrap();
        assert_eq!(
            second.bytes().await.unwrap().as_ref(),
            &(0..=15).collect::<Vec<u8>>()
        );
        assert_eq!(origin.hits("/v1/seg0.ts"), 1);
    }

    #[tokio::test]
    async fn forwards_range_requests() {
        let (origin, proxy, url) = setup(true).await;
        let client = reqwest::Client::new();
        let master = client.get(&url).send().await.unwrap().text().await.unwrap();
        let variant_path = lines(&master)[0].clone();
        let variant = client
            .get(format!("http://127.0.0.1:{}{variant_path}", proxy.port()))
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        let segments = lines(&variant);
        let ranged = client
            .get(format!("http://127.0.0.1:{}{}", proxy.port(), segments[1]))
            .header(header::RANGE, "bytes=0-3")
            .send()
            .await
            .unwrap();
        assert_eq!(ranged.status(), StatusCode::PARTIAL_CONTENT);
        assert_eq!(
            ranged
                .headers()
                .get(header::CONTENT_RANGE)
                .and_then(|value| value.to_str().ok()),
            Some("bytes 0-3/32")
        );
        assert_eq!(
            ranged.bytes().await.unwrap().as_ref(),
            &[100, 101, 102, 103]
        );
        assert!(origin.hits("/v1/seg1.ts") >= 1);
    }

    #[tokio::test]
    async fn prefetches_following_segments() {
        let (origin, proxy, url) = setup(true).await;
        let client = reqwest::Client::new();
        let master = client.get(&url).send().await.unwrap().text().await.unwrap();
        let variant_path = lines(&master)[0].clone();
        let variant = client
            .get(format!("http://127.0.0.1:{}{variant_path}", proxy.port()))
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        let segments = lines(&variant);
        let _ = client
            .get(format!("http://127.0.0.1:{}{}", proxy.port(), segments[0]))
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();

        let deadline = Instant::now() + Duration::from_secs(3);
        while Instant::now() < deadline && origin.hits("/v1/seg1.ts") == 0 {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        assert!(origin.hits("/v1/seg1.ts") >= 1);
    }

    #[tokio::test]
    async fn requires_the_source_headers() {
        let origin = Origin::start(fixtures(), true).await;
        let proxy = HlsProxy::start().await.unwrap();
        let no_headers = proxy
            .register(&origin.url("/master.m3u8"), &BTreeMap::new())
            .await
            .unwrap();
        let response = reqwest::get(no_headers).await.unwrap();
        assert_eq!(response.status(), StatusCode::BAD_GATEWAY);

        let mut headers = BTreeMap::new();
        headers.insert("x-token".to_string(), "abc".to_string());
        let with_headers = proxy
            .register(&origin.url("/master.m3u8"), &headers)
            .await
            .unwrap();
        let response = reqwest::get(with_headers).await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
    }

    #[tokio::test]
    async fn dropping_the_last_proxy_clone_releases_the_listener() {
        let proxy = HlsProxy::start().await.unwrap();
        let port = proxy.port();
        let clone = proxy.clone();
        drop(proxy);
        // A live clone keeps the loopback server running.
        assert!(tokio::net::TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .is_ok());
        drop(clone);
        let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
        loop {
            match tokio::net::TcpStream::connect((Ipv4Addr::LOCALHOST, port)).await {
                Err(_) => break,
                Ok(stream) => {
                    drop(stream);
                    assert!(
                        tokio::time::Instant::now() < deadline,
                        "listener still accepting after the last proxy dropped"
                    );
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
            }
        }
    }

    #[tokio::test]
    async fn rejects_non_playlists_and_unknown_ids() {
        let mut files = fixtures();
        files.insert(
            "/master.m3u8".to_string(),
            ("text/html".to_string(), b"<html>nope</html>".to_vec()),
        );
        let origin = Origin::start(files, false).await;
        let proxy = HlsProxy::start().await.unwrap();
        let url = proxy
            .register(&origin.url("/master.m3u8"), &BTreeMap::new())
            .await
            .unwrap();
        let response = reqwest::get(&url).await.unwrap();
        assert_eq!(response.status(), StatusCode::BAD_GATEWAY);

        let missing = reqwest::get(format!("http://127.0.0.1:{}/p/nope.m3u8", proxy.port()))
            .await
            .unwrap();
        assert_eq!(missing.status(), StatusCode::NOT_FOUND);
    }

    #[tokio::test]
    async fn head_returns_headers_without_a_body() {
        let (_origin, _proxy, url) = setup(true).await;
        let response = reqwest::Client::new().head(&url).send().await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        let length = response
            .headers()
            .get(header::CONTENT_LENGTH)
            .and_then(|value| value.to_str().ok())
            .unwrap()
            .parse::<usize>()
            .unwrap();
        assert!(length > 0);
        assert!(response.bytes().await.unwrap().is_empty());
    }

    #[test]
    fn repeated_playlist_rewrites_reuse_tokens_and_keep_order() {
        let base = Url::parse("https://example.com/v/index.m3u8").unwrap();
        let stream = Arc::new(Mutex::new(Stream::new(base.clone(), BTreeMap::new())));
        let source = "#EXTM3U\n#EXTINF:4,\nseg0.ts\n#EXTINF:4,\nseg1.ts\n";
        let first = rewrite("h1", &stream, source, &base);
        let second = rewrite("h1", &stream, source, &base);
        assert_eq!(first, second);
        let guard = stream.lock().unwrap();
        assert_eq!(guard.tokens.len(), 2);
        assert_eq!(guard.by_url.len(), 2);
        assert_eq!(guard.order.len(), 2);
        assert_eq!(guard.order_keys.len(), 2);
        assert!(guard.order_keys[0].ends_with("/v/seg0.ts"));
        assert!(guard.order_keys[1].ends_with("/v/seg1.ts"));
    }

    #[tokio::test]
    async fn accepts_https_and_rejects_other_schemes() {
        let proxy = HlsProxy::start().await.unwrap();
        let error = proxy
            .register("file:///tmp/x.m3u8", &BTreeMap::new())
            .await
            .unwrap_err();
        assert_eq!(error.to_string(), "播放地址无效");
        assert!(proxy
            .register("https://example.com/x.m3u8", &BTreeMap::new())
            .await
            .is_ok());
    }
}
