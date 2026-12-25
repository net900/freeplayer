//! The loopback decrypt server from `decrypt_proxy.dart` (the registry and
//! HTTP half), running on `127.0.0.1` with an ephemeral port.
//!
//! The player is pointed at `http://127.0.0.1:<port>/v/<id>` and gets plain
//! MP4 bytes with normal Range/HEAD semantics. Nothing is written to disk, and
//! only the ranges the player asks for are fetched and decrypted.

use std::collections::HashMap;
use std::net::Ipv4Addr;
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};

use axum::body::{Body, Bytes};
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode};
use axum::response::Response;
use axum::routing::get;
use axum::Router;
use futures_util::stream;
use tokio::net::TcpListener;

use crate::{MediaError, MediaSource, FIRST_HOP, HOP};

/// The playing episode, up to four upcoming preloads, and a feed preview can
/// all be registered at once. Keeping eight entries avoids evicting the stream
/// the player is actively reading while the next-episode window is warming.
const MAX_ENTRIES: usize = 8;
const IDLE_TTL: Duration = Duration::from_secs(10 * 60);
/// Entries touched in the last 30 seconds are protected from eviction; only
/// when every entry is hot does the least recently used one go. Eviction used
/// to follow insertion order, so a burst of preloads could remove the entry
/// whose ranges the player was still requesting.
const HOT_WINDOW: Duration = Duration::from_secs(30);

/// A registered encrypted stream, exposed over HTTP.
#[derive(Clone)]
pub struct DecryptServer {
    port: u16,
    registry: Arc<Registry>,
    task: Arc<std::sync::Mutex<Option<tokio::task::JoinHandle<()>>>>,
}

impl DecryptServer {
    /// Binds a loopback listener on an ephemeral port and starts serving.
    pub async fn start() -> Result<Self, MediaError> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?;
        let port = listener.local_addr()?.port();
        let registry = Arc::new(Registry::new());
        let app = Router::new()
            .route("/v/{id}", get(handle).head(handle))
            .with_state(registry.clone());
        let task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        Ok(Self {
            port,
            registry,
            task: Arc::new(std::sync::Mutex::new(Some(task))),
        })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    /// Stops the loopback listener and releases the cached decrypt windows.
    pub fn shutdown(&self) {
        if let Ok(mut task) = self.task.lock() {
            if let Some(task) = task.take() {
                task.abort();
            }
        }
    }

    /// Registers an encrypted URL and returns the loopback URL to play. The
    /// same URL+key reuses its proxy: the player and the thumbnail builder ask
    /// for the same stream, and a second registration would evict the playing
    /// entry once the cache fills.
    pub async fn register(&self, url: &str, key_hex: &str) -> Result<String, MediaError> {
        let id = self.registry.register(url, key_hex).await?;
        Ok(format!("http://127.0.0.1:{}/v/{}", self.port, id))
    }

    /// Releases a registration once its decrypted episode file is on disk.
    /// Dropping the entry frees the cached header/index and warmed prefix
    /// immediately instead of waiting for idle expiry or LRU eviction.
    pub fn release(&self, loopback: &str) {
        let Some(id) = loopback
            .trim_end_matches('/')
            .rsplit('/')
            .next()
            .filter(|id| !id.is_empty())
        else {
            return;
        };
        let mut state = self
            .registry
            .state
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        remove(&mut state, id);
    }

    /// Register a queued episode and decrypt its opening prefix in the
    /// background, so switching to it only has to open the loopback URL.
    pub async fn warm_prefix(
        &self,
        url: &str,
        key_hex: &str,
        fraction: f64,
    ) -> Result<(String, usize), MediaError> {
        let id = self.registry.register(url, key_hex).await?;
        let loopback = format!("http://127.0.0.1:{}/v/{}", self.port, id);
        let warmed = if let Some(media) = self.registry.get(&id).await {
            media.warm_prefix(fraction).await.unwrap_or(0)
        } else {
            0
        };
        Ok((loopback, warmed))
    }
}

struct Registry {
    /// Locked only for short, non-awaited registry edits so `release` can run
    /// synchronously from the UI thread without silently missing the lock.
    state: StdMutex<RegistryState>,
    /// One pooled client for every registered stream: building a client per
    /// episode switch dropped the connection pool and re-ran TLS setup.
    client: reqwest::Client,
}

impl Registry {
    fn new() -> Self {
        let client = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .read_timeout(Duration::from_secs(30))
            .pool_idle_timeout(Some(Duration::from_secs(20)))
            .redirect(crate::redirect_policy())
            .build()
            .unwrap_or_else(|_| reqwest::Client::new());
        Self {
            state: StdMutex::default(),
            client,
        }
    }

    async fn register(&self, url: &str, key_hex: &str) -> Result<String, MediaError> {
        let source_key = format!("{url}|{key_hex}");
        {
            let state = self.state.lock().unwrap_or_else(|error| error.into_inner());
            if let Some(id) = state.by_source.get(&source_key) {
                if state.media.contains_key(id) {
                    return Ok(id.clone());
                }
            }
        }

        let media = MediaSource::open_with_client(&self.client, url, key_hex).await?;

        let mut state = self.state.lock().unwrap_or_else(|error| error.into_inner());
        // Another task may have registered the same stream while we opened it.
        if let Some(id) = state.by_source.get(&source_key) {
            if state.media.contains_key(id) {
                return Ok(id.clone());
            }
        }

        let now = Instant::now();
        let stale: Vec<String> = state
            .last_used
            .iter()
            .filter(|(_, at)| now.saturating_duration_since(**at) > IDLE_TTL)
            .map(|(id, _)| id.clone())
            .collect();
        for id in stale {
            remove(&mut state, &id);
        }

        state.sequence = state.sequence.wrapping_add(1);
        let id = next_registration_id(&state);
        state.media.insert(id.clone(), Arc::new(media));
        state.by_source.insert(source_key, id.clone());
        state.last_used.insert(id.clone(), now);
        evict(&mut state, now);
        Ok(id)
    }

    async fn get(&self, id: &str) -> Option<Arc<MediaSource>> {
        let mut state = self.state.lock().unwrap_or_else(|error| error.into_inner());
        let media = state.media.get(id).cloned();
        if media.is_some() {
            if let Some(at) = state.last_used.get_mut(id) {
                *at = Instant::now();
            }
        }
        media
    }
}

#[derive(Default)]
struct RegistryState {
    media: HashMap<String, Arc<MediaSource>>,
    by_source: HashMap<String, String>,
    last_used: HashMap<String, Instant>,
    sequence: u64,
}

/// Loopback registrations are unguessable so another local process or a web
/// page cannot enumerate `/v/m1` and read a decrypted stream.
fn next_registration_id(state: &RegistryState) -> String {
    use std::hash::{BuildHasher, Hash, Hasher};
    loop {
        let mut hasher = std::collections::hash_map::RandomState::new().build_hasher();
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|value| value.as_nanos())
            .unwrap_or(0)
            .hash(&mut hasher);
        std::process::id().hash(&mut hasher);
        state.sequence.hash(&mut hasher);
        let id = format!("m{:016x}", hasher.finish());
        if !state.media.contains_key(&id) {
            return id;
        }
    }
}

fn remove(state: &mut RegistryState, id: &str) {
    state.media.remove(id);
    state.last_used.remove(id);
    state.by_source.retain(|_, value| value != id);
}

fn evict(state: &mut RegistryState, now: Instant) {
    while state.media.len() > MAX_ENTRIES {
        let mut victim: Option<(String, Instant)> = None;
        for (id, at) in &state.last_used {
            if now.saturating_duration_since(*at) < HOT_WINDOW {
                continue;
            }
            if victim
                .as_ref()
                .map(|(_, oldest)| at < oldest)
                .unwrap_or(true)
            {
                victim = Some((id.clone(), *at));
            }
        }
        if victim.is_none() {
            for (id, at) in &state.last_used {
                if victim
                    .as_ref()
                    .map(|(_, oldest)| at < oldest)
                    .unwrap_or(true)
                {
                    victim = Some((id.clone(), *at));
                }
            }
        }
        let Some((id, _)) = victim else {
            break;
        };
        remove(state, &id);
    }
}

async fn handle(
    State(registry): State<Arc<Registry>>,
    Path(id): Path<String>,
    method: Method,
    headers: HeaderMap,
) -> Response {
    let Some(media) = registry.get(&id).await else {
        return plain(StatusCode::NOT_FOUND);
    };
    if method != Method::GET && method != Method::HEAD {
        return plain(StatusCode::METHOD_NOT_ALLOWED);
    }

    let size = media.size();
    if size <= 0 {
        return plain(StatusCode::NOT_FOUND);
    }
    let mut start = 0i64;
    let mut end = size - 1;
    let mut partial = false;
    if let Some(value) = headers
        .get(header::RANGE)
        .and_then(|value| value.to_str().ok())
        .filter(|value| !value.is_empty())
    {
        match parse_range(value, size) {
            Some((from, to)) => {
                start = from;
                end = to;
                partial = true;
            }
            None => {
                let mut response = plain(StatusCode::RANGE_NOT_SATISFIABLE);
                response.headers_mut().insert(
                    header::CONTENT_RANGE,
                    HeaderValue::from_str(&format!("bytes */{size}")).unwrap(),
                );
                return response;
            }
        }
    }

    let length = end - start + 1;
    let body = if method == Method::HEAD {
        Body::empty()
    } else {
        hop_body(media, start, end)
    };
    let mut response = Response::new(body);
    *response.status_mut() = if partial {
        StatusCode::PARTIAL_CONTENT
    } else {
        StatusCode::OK
    };
    let out = response.headers_mut();
    out.insert(header::CONTENT_TYPE, HeaderValue::from_static("video/mp4"));
    out.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    out.insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&length.to_string()).unwrap(),
    );
    out.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    if partial {
        out.insert(
            header::CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes {start}-{end}/{size}")).unwrap(),
        );
    }
    response
}

fn plain(status: StatusCode) -> Response {
    let mut response = Response::new(Body::empty());
    *response.status_mut() = status;
    response
}

fn hop_body(media: Arc<MediaSource>, start: i64, end: i64) -> Body {
    struct Hop {
        media: Arc<MediaSource>,
        cursor: i64,
        end: i64,
        first: bool,
    }

    let initial = Hop {
        media,
        cursor: start,
        end,
        first: true,
    };
    let stream = stream::unfold(initial, |mut hop| async move {
        loop {
            if hop.cursor > hop.end {
                return None;
            }
            // Small first hop so the player gets its opening bytes quickly,
            // then larger hops to keep upstream request counts low.
            let hop_size = if hop.first { FIRST_HOP } else { HOP };
            hop.first = false;
            let mut chunk_end = hop.cursor.saturating_add(hop_size - 1).min(hop.end);

            if let Some(bytes) = hop.media.plain_slice(hop.cursor, chunk_end) {
                hop.cursor = chunk_end.saturating_add(1);
                return Some((Ok::<Bytes, std::io::Error>(Bytes::from(bytes)), hop));
            }
            let (span_start, span_end) = hop.media.span_for(hop.cursor, chunk_end);
            let mut fetched = match hop.media.fetch(span_start, span_end).await {
                Ok(fetched) => fetched,
                Err(_) => return None,
            };
            if fetched.is_empty() {
                return None;
            }
            if (fetched.len() as i64) < span_end.saturating_sub(span_start) + 1 {
                let available_end = span_start.saturating_add(fetched.len() as i64);
                let safe_end = hop.media.index().safe_end(span_start, available_end);
                chunk_end = chunk_end.min(safe_end.saturating_sub(1));
                if chunk_end < hop.cursor {
                    return None;
                }
            }
            if hop.media.decrypt_window(&mut fetched, span_start).is_err() {
                return None;
            }

            let from = (hop.cursor - span_start) as usize;
            let to = (chunk_end.min(span_end).saturating_sub(span_start) + 1) as usize;
            hop.cursor = chunk_end.min(span_end).saturating_add(1);
            if to > from && to <= fetched.len() {
                return Some((
                    Ok::<Bytes, std::io::Error>(Bytes::copy_from_slice(&fetched[from..to])),
                    hop,
                ));
            }
            // This hop produced nothing new (a gap between samples); advance.
        }
    });
    Body::from_stream(stream)
}

/// `_parseRange` from the Dart proxy, including suffix and open-ended forms.
fn parse_range(header: &str, size: i64) -> Option<(i64, i64)> {
    let spec = header.strip_prefix("bytes=")?.split(',').next()?.trim();
    let (left, right) = spec.split_once('-')?;
    let (left, right) = (left.trim(), right.trim());
    if left.is_empty() {
        let suffix: i64 = right.parse().ok()?;
        if suffix <= 0 {
            return None;
        }
        return Some(((size - suffix).max(0), size - 1));
    }
    let start: i64 = left.parse().ok()?;
    if start < 0 || start >= size {
        return None;
    }
    if right.is_empty() {
        return Some((start, size - 1));
    }
    let end: i64 = right.parse().ok()?;
    if end < start {
        return None;
    }
    Some((start, end.min(size - 1)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_server::TestServer;
    use reqwest::Client;

    fn fixture(name: &str) -> Vec<u8> {
        let path = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("tests/fixtures")
            .join(name);
        std::fs::read(&path).unwrap_or_else(|error| panic!("read {}: {error}", path.display()))
    }

    fn key_hex() -> String {
        String::from_utf8(fixture("key.hex"))
            .unwrap()
            .trim()
            .to_string()
    }

    async fn setup() -> (TestServer, DecryptServer, String) {
        let cdn = TestServer::start(fixture("enc.mp4"), false, None).await;
        let server = DecryptServer::start().await.unwrap();
        let url = server.register(&cdn.url(), &key_hex()).await.unwrap();
        (cdn, server, url)
    }

    #[tokio::test]
    async fn serves_the_whole_file_as_plaintext() {
        let (_cdn, _server, url) = setup().await;
        let response = Client::new().get(&url).send().await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        assert_eq!(
            response
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|value| value.to_str().ok()),
            Some("video/mp4")
        );
        assert_eq!(
            response
                .headers()
                .get(header::ACCEPT_RANGES)
                .and_then(|value| value.to_str().ok()),
            Some("bytes")
        );
        let expected = fixture("plain.mp4").len().to_string();
        assert_eq!(
            response
                .headers()
                .get(header::CONTENT_LENGTH)
                .and_then(|value| value.to_str().ok()),
            Some(expected.as_str())
        );
        assert_eq!(
            response.bytes().await.unwrap().as_ref(),
            fixture("plain.mp4")
        );
    }

    #[tokio::test]
    async fn serves_a_range_with_206_and_content_range() {
        let (_cdn, _server, url) = setup().await;
        let response = Client::new()
            .get(&url)
            .header(header::RANGE, "bytes=100-199")
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::PARTIAL_CONTENT);
        assert_eq!(
            response
                .headers()
                .get(header::CONTENT_RANGE)
                .and_then(|value| value.to_str().ok()),
            Some("bytes 100-199/335")
        );
        assert_eq!(
            response.bytes().await.unwrap().as_ref(),
            &fixture("plain.mp4")[100..200]
        );
    }

    #[tokio::test]
    async fn serves_suffix_and_open_ended_ranges() {
        let (_cdn, _server, url) = setup().await;
        let plain = fixture("plain.mp4");
        let suffix = Client::new()
            .get(&url)
            .header(header::RANGE, "bytes=-100")
            .send()
            .await
            .unwrap();
        assert_eq!(suffix.status(), StatusCode::PARTIAL_CONTENT);
        assert_eq!(
            suffix
                .headers()
                .get(header::CONTENT_RANGE)
                .and_then(|value| value.to_str().ok()),
            Some("bytes 235-334/335")
        );
        assert_eq!(
            suffix.bytes().await.unwrap().as_ref(),
            &plain[plain.len() - 100..]
        );

        let open = Client::new()
            .get(&url)
            .header(header::RANGE, "bytes=300-")
            .send()
            .await
            .unwrap();
        assert_eq!(open.bytes().await.unwrap().as_ref(), &plain[300..]);
    }

    #[tokio::test]
    async fn head_has_length_but_no_body() {
        let (_cdn, _server, url) = setup().await;
        let response = Client::new().head(&url).send().await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        assert_eq!(
            response
                .headers()
                .get(header::CONTENT_LENGTH)
                .and_then(|value| value.to_str().ok()),
            Some("335")
        );
        assert!(response.bytes().await.unwrap().is_empty());
    }

    #[tokio::test]
    async fn an_unsatisfiable_range_is_416_with_the_size() {
        let (_cdn, _server, url) = setup().await;
        let response = Client::new()
            .get(&url)
            .header(header::RANGE, "bytes=999-1000")
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::RANGE_NOT_SATISFIABLE);
        assert_eq!(
            response
                .headers()
                .get(header::CONTENT_RANGE)
                .and_then(|value| value.to_str().ok()),
            Some("bytes */335")
        );
    }

    #[tokio::test]
    async fn unknown_ids_are_404_and_other_methods_are_405() {
        let (_cdn, server, url) = setup().await;
        let client = Client::new();
        let missing = client
            .get(format!("http://127.0.0.1:{}/v/nope", server.port()))
            .send()
            .await
            .unwrap();
        assert_eq!(missing.status(), StatusCode::NOT_FOUND);

        let wrong_method = client.post(&url).send().await.unwrap();
        assert_eq!(wrong_method.status(), StatusCode::METHOD_NOT_ALLOWED);
    }

    #[tokio::test]
    async fn the_same_url_and_key_reuse_the_proxy() {
        let cdn = TestServer::start(fixture("enc.mp4"), false, None).await;
        let server = DecryptServer::start().await.unwrap();
        let first = server.register(&cdn.url(), &key_hex()).await.unwrap();
        let second = server.register(&cdn.url(), &key_hex()).await.unwrap();
        assert_eq!(first, second);
    }

    #[tokio::test]
    async fn releasing_a_loopback_url_frees_its_registration() {
        let cdn = TestServer::start(fixture("enc.mp4"), false, None).await;
        let server = DecryptServer::start().await.unwrap();
        let url = server.register(&cdn.url(), &key_hex()).await.unwrap();
        assert_eq!(
            Client::new().get(&url).send().await.unwrap().status(),
            StatusCode::OK
        );
        server.release(&url);
        assert_eq!(
            Client::new().get(&url).send().await.unwrap().status(),
            StatusCode::NOT_FOUND
        );
    }

    #[tokio::test]
    async fn the_registry_is_capped_at_eight_entries() {
        let cdn = TestServer::start(fixture("enc.mp4"), false, None).await;
        let server = DecryptServer::start().await.unwrap();
        let mut urls = Vec::new();
        for i in 0..9 {
            let url = format!("{}?n={i}", cdn.url());
            urls.push(server.register(&url, &key_hex()).await.unwrap());
        }
        let client = Client::new();
        let first = client.get(&urls[0]).send().await.unwrap();
        assert_eq!(first.status(), StatusCode::NOT_FOUND);
        let last = client.get(&urls[8]).send().await.unwrap();
        assert_eq!(last.status(), StatusCode::OK);
    }

    #[tokio::test]
    async fn release_waits_for_the_registry_lock_instead_of_dropping_the_request() {
        let cdn = TestServer::start(fixture("enc.mp4"), false, None).await;
        let server = DecryptServer::start().await.unwrap();
        let url = server.register(&cdn.url(), &key_hex()).await.unwrap();
        let thread = {
            let guard = server.registry.state.lock().unwrap();
            let releasing = server.clone();
            let target = url.clone();
            let thread = std::thread::spawn(move || releasing.release(&target));
            std::thread::sleep(Duration::from_millis(30));
            assert_eq!(guard.media.len(), 1, "release must wait, not miss");
            thread
        };
        thread.join().unwrap();
        let response = Client::new().get(&url).send().await.unwrap();
        assert_eq!(response.status(), StatusCode::NOT_FOUND);
    }

    #[tokio::test]
    async fn concurrent_range_reads_both_work() {
        let (_cdn, _server, url) = setup().await;
        let client = Client::new();
        let a = client.get(&url).header(header::RANGE, "bytes=0-99").send();
        let b = client
            .get(&url)
            .header(header::RANGE, "bytes=200-299")
            .send();
        let (a, b) = tokio::join!(a, b);
        let plain = fixture("plain.mp4");
        assert_eq!(a.unwrap().bytes().await.unwrap().as_ref(), &plain[0..100]);
        assert_eq!(b.unwrap().bytes().await.unwrap().as_ref(), &plain[200..300]);
    }

    #[test]
    fn range_parser_matches_the_dart_cases() {
        assert_eq!(parse_range("bytes=0-99", 335), Some((0, 99)));
        assert_eq!(parse_range("bytes=0-", 335), Some((0, 334)));
        assert_eq!(parse_range("bytes=-100", 335), Some((235, 334)));
        assert_eq!(parse_range("bytes=-0", 335), None);
        assert_eq!(parse_range("bytes=335-", 335), None);
        assert_eq!(parse_range("bytes=10-5", 335), None);
        assert_eq!(parse_range("items=0-1", 335), None);
        assert_eq!(parse_range("bytes=0-999", 335), Some((0, 334)));
    }
}
