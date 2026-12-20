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
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode};
use axum::response::Response;
use axum::routing::get;
use axum::Router;
use regex::Regex;
use reqwest::header::{ACCEPT_ENCODING, CONTENT_RANGE, CONTENT_TYPE, RANGE};
use thiserror::Error;
use tokio::net::TcpListener;
use url::Url;

const MAX_STREAMS: usize = 24;
const MAX_TOKENS: usize = 6_000;
const MAX_CACHE_BYTES: usize = 64 << 20;
const MAX_PREFETCH_BYTES: usize = 32 << 20;
const PREFETCH_AHEAD: usize = 8;
const PREFETCH_CONCURRENCY: usize = 3;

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
    port: u16,
    state: Arc<ProxyState>,
}

impl HlsProxy {
    pub async fn start() -> Result<Self, HlsError> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?;
        let port = listener.local_addr()?.port();
        let state = Arc::new(ProxyState {
            client: reqwest::Client::builder()
                .connect_timeout(Duration::from_secs(15))
                .pool_idle_timeout(Some(Duration::from_secs(20)))
                .build()?,
            registry: Mutex::new(Registry::default()),
        });
        let app = Router::new()
            .route("/p/{id}", get(playlist).head(playlist))
            .route("/r/{id}/{token}", get(resource).head(resource))
            .with_state(state.clone());
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        Ok(Self { port, state })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    /// Registers a playlist and returns the loopback URL to play.
    pub async fn register(
        &self,
        playlist_url: &str,
        headers: &BTreeMap<String, String>,
    ) -> Result<String, HlsError> {
        let url = Url::parse(playlist_url)?;
        if !matches!(url.scheme(), "http" | "https") {
            return Err(msg("播放地址无效"));
        }
        let id = self.state.register(url, headers.clone());
        Ok(format!("http://127.0.0.1:{}/p/{id}.m3u8", self.port))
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
    headers: BTreeMap<String, String>,
    tokens: HashMap<String, Url>,
    token_order: VecDeque<String>,
    by_url: HashMap<String, String>,
    order: Vec<Url>,
    cache: HashMap<String, Fetched>,
    cache_order: VecDeque<String>,
    cache_bytes: usize,
    fetching: HashSet<String>,
}

impl Stream {
    fn new(url: Url, headers: BTreeMap<String, String>) -> Self {
        Self {
            url,
            headers,
            tokens: HashMap::new(),
            token_order: VecDeque::new(),
            by_url: HashMap::new(),
            order: Vec::new(),
            cache: HashMap::new(),
            cache_order: VecDeque::new(),
            cache_bytes: 0,
            fetching: HashSet::new(),
        }
    }

    fn token_for(&mut self, url: &Url) -> String {
        let key = url.to_string();
        if let Some(token) = self.by_url.get(&key) {
            return token.clone();
        }
        let token = random_hex();
        self.by_url.insert(key, token.clone());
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

    fn cache_put(&mut self, key: String, fetched: Fetched) {
        if self.cache.contains_key(&key) {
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
    fn register(&self, url: Url, headers: BTreeMap<String, String>) -> String {
        let mut registry = self
            .registry
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        registry.sequence += 1;
        let id = format!("h{}", registry.sequence);
        registry
            .streams
            .insert(id.clone(), Arc::new(Mutex::new(Stream::new(url, headers))));
        registry.order.push_back(id.clone());
        while registry.streams.len() > MAX_STREAMS {
            let Some(oldest) = registry.order.pop_front() else {
                break;
            };
            registry.streams.remove(&oldest);
        }
        id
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
    ) -> Result<Fetched, HlsError> {
        let mut request = self
            .client
            .get(url.clone())
            .header(ACCEPT_ENCODING, "identity")
            .timeout(Duration::from_secs(30));
        for (name, value) in headers {
            request = request.header(name, value);
        }
        if let Some(range) = range.filter(|range| !range.is_empty()) {
            request = request.header(RANGE, range);
        }
        let response = request.send().await?;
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
        let body = response.bytes().await?.to_vec();
        Ok(Fetched {
            status,
            body,
            content_type,
            content_range,
        })
    }
}

#[derive(Clone)]
struct Fetched {
    status: u16,
    body: Vec<u8>,
    content_type: Option<String>,
    content_range: Option<String>,
}

async fn playlist(
    State(state): State<Arc<ProxyState>>,
    Path(id): Path<String>,
    method: Method,
) -> Response {
    if method != Method::GET && method != Method::HEAD {
        return plain(StatusCode::METHOD_NOT_ALLOWED);
    }
    let id = id.strip_suffix(".m3u8").unwrap_or(&id).to_string();
    let Some(stream) = state.stream(&id) else {
        return plain(StatusCode::NOT_FOUND);
    };
    let (url, headers) = {
        let stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        (stream.url.clone(), stream.headers.clone())
    };
    let fetched = match state.fetch(&url, &headers, None).await {
        Ok(fetched) => fetched,
        Err(_) => return plain(StatusCode::BAD_GATEWAY),
    };
    if fetched.status >= 400 {
        return plain(StatusCode::BAD_GATEWAY);
    }
    let text = String::from_utf8_lossy(&fetched.body);
    if !text.trim_start().starts_with("#EXTM3U") {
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
    let fetched = match state.fetch(&url, &upstream_headers, range.as_deref()).await {
        Ok(fetched) => fetched,
        Err(_) => return plain(StatusCode::BAD_GATEWAY),
    };
    if fetched.status >= 400 {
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
    let planned: Vec<Url> = {
        let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        let Some(index) = stream.order.iter().position(|item| item.to_string() == key) else {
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
            stream.fetching.insert(next_key);
            planned.push(next);
        }
        planned
    };

    for next in planned {
        let state = state.clone();
        let stream = stream.clone();
        let headers = {
            let stream = stream.lock().unwrap_or_else(|error| error.into_inner());
            stream.headers.clone()
        };
        tokio::spawn(async move {
            let key = next.to_string();
            if let Ok(fetched) = state.fetch(&next, &headers, None).await {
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

fn rewrite(id: &str, stream: &Arc<Mutex<Stream>>, source: &str, base: &Url) -> String {
    let variants = source.contains("#EXT-X-STREAM-INF");
    let normalized = source.replace("\r\n", "\n");
    let uri_pattern = Regex::new(r#"URI="([^"]+)""#).expect("uri pattern");
    let mut out = Vec::new();
    let mut order = Vec::new();

    for line in normalized.split('\n') {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            out.push(line.to_string());
            continue;
        }
        if trimmed.starts_with('#') {
            let rewritten = uri_pattern
                .replace_all(trimmed, |captures: &regex::Captures| {
                    let resolved = base.join(&captures[1]).unwrap_or_else(|_| base.clone());
                    let token = token_for(stream, &resolved);
                    format!("URI=\"/r/{id}/{token}\"")
                })
                .to_string();
            out.push(rewritten);
            continue;
        }
        let resolved = base.join(trimmed).unwrap_or_else(|_| base.clone());
        if !variants {
            order.push(resolved.clone());
        }
        out.push(format!("/r/{id}/{}", token_for(stream, &resolved)));
    }

    if !variants {
        let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
        stream.order = order;
    }
    out.join("\n")
}

fn token_for(stream: &Arc<Mutex<Stream>>, url: &Url) -> String {
    let mut stream = stream.lock().unwrap_or_else(|error| error.into_inner());
    stream.token_for(url)
}

fn random_hex() -> String {
    let mut bytes = [0u8; 12];
    rand::fill(&mut bytes);
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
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
    let bytes = body.as_bytes().to_vec();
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
