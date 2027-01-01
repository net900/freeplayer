//! SourceProtocol V2 catalog and clear direct playback. QuickJS describes HTTP, but never performs it.

use base64::Engine;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fmt;
use std::future::Future;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, Instant};

use fp_protocol::{
    CalendarResult, CommentPage, DanmakuPage, Episode, EpisodePage, FilterGroup, Item, ItemPage,
    MediaPlan, PlayRequest, RankMeta, SourceManifest, SuggestResult, UIManifest,
};

mod config;
mod ech;
mod network;
mod play;
pub use play::V2DirectPlan;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT, CONTENT_TYPE};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use url::{Origin, Url};

use super::{
    category_scene, normalize_category_filters, LocalJsWorker, WorkerSource,
};

const GLOBAL: &str = "__FP_SOURCE_V2";

tokio::task_local! {
    /// Safe host-fixed headers observed during one play operation. Older
    /// scripts may predate `manifest.policy`; their play steps already send
    /// the CDN-required Referer/Origin/User-Agent for playlist probes.
    static PLAY_MEDIA_HEADERS: Arc<std::sync::Mutex<BTreeMap<String, String>>>;
}

fn capture_play_headers(request: &V2HttpRequest) {
    let Ok(capture) = PLAY_MEDIA_HEADERS.try_with(Arc::clone) else {
        return;
    };
    let Ok(mut map) = capture.lock() else {
        return;
    };
    for (name, value) in request.headers() {
        let key = name.as_str().to_ascii_lowercase();
        if !matches!(
            key.as_str(),
            "user-agent" | "accept" | "accept-language" | "referer" | "origin"
        ) {
            continue;
        }
        let Ok(value) = value.to_str() else {
            continue;
        };
        if value.is_empty() || value.len() > 2048 || value.bytes().any(|b| b < 0x20 || b == 0x7f) {
            continue;
        }
        map.insert(key, value.to_string());
    }
}
const OPERATIONS: &[&str] = &[
    "search",
    "detail",
    "episodes",
    "play",
    "feed",
    "hero",
    "ui_page",
    "suggest",
    "rank",
    "rank_meta",
    "new",
    "calendar",
    "category",
    "category_meta",
    "album",
    "related",
    "comments",
    "comments_reply",
    "danmaku",
    "hot_search",
    "person",
    "person_works",
    "search_filter",
    "auth",
    "related_works",
    "favorites",
    "history",
    "likes",
    "follows",
    "reservations",
    "like",
    "favorite",
    "follow",
    "reserve",
    "reserve_delete",
    "progress",
    "stats",
    "share",
    "comments_like",
    "comments_delete",
    "danmaku_send",
    "emoticons",
    "emojis",
    "report",
    "upload_picture",
    "comment_add",
    "comment_reply",
    "comment_delete",
    "comment_like",
    "report_comment",
    "download",
    "account",
];
const TOTAL_TIMEOUT: Duration = Duration::from_secs(70);
const REQUEST_TIMEOUT: Duration = Duration::from_secs(20);
/// Pure-JS crypto in older sources (e.g. FKTV's AES response decrypt) can take
/// several seconds in QuickJS under load; keep it bounded but not flaky.
const JS_STEP_TIMEOUT: Duration = Duration::from_secs(20);
const MAX_REQUESTS: usize = 24;
const MAX_REQUEST_BYTES: usize = 4 * 1024 * 1024;
const MAX_RESPONSE_BYTES: usize = 8 * 1024 * 1024;
const MAX_STEP_BYTES: usize = 16 * 1024 * 1024;
const MAX_DEVICE_FILE_BYTES: usize = 64 * 1024;
const MAX_MANIFEST_FIELD_BYTES: usize = 256;

pub const HONGGUO_FIXTURE_ORIGIN: &str = "https://hongguo-fixture.invalid";
pub const HONGGUO_FIXTURE_PLUGIN: &str = "hongguo-v2-pilot";
pub const DIRECT_FIXTURE_ORIGIN: &str = "https://direct-fixture.invalid";
pub const DIRECT_FIXTURE_PLUGIN: &str = "direct-v2-pilot";

#[derive(Debug, PartialEq, Eq)]
pub enum V2Error {
    Plugin { code: String, message: String },
    Host(String),
}

impl V2Error {
    fn host(message: impl Into<String>) -> Self {
        Self::Host(message.into())
    }
}

impl fmt::Display for V2Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Plugin { code, message } => write!(f, "{code}: {message}"),
            Self::Host(message) => f.write_str(message),
        }
    }
}

impl std::error::Error for V2Error {}

/// HTTP policy for a V2 plugin. The host can configure a scoped policy, or a
/// manifest can declare `policy` (origins/headers/media domains/media headers).
/// When neither is present the policy is unrestricted over public HTTPS hosts.
pub struct V2HttpPolicy {
    plugin_id: String,
    allow_all: bool,
    origins: HashSet<Origin>,
    media_origins: HashSet<Origin>,
    media_domains: HashSet<String>,
    metadata_domains: HashSet<String>,
    headers: HashSet<HeaderName>,
    /// Host-fixed headers forwarded by the local HLS proxy for this plugin's
    /// media URLs (for example a required Referer/User-Agent). Scripts cannot
    /// supply or widen these.
    media_headers: BTreeMap<String, String>,
    /// Per-source hosts allowed to use the DoH + ECH transport. Empty by
    /// default; filled only from a validated `manifest.ech` declaration.
    ech_domains: HashSet<String>,
    /// Manifest `ech.fallback` (default true): allow direct HTTPS if ECH fails.
    ech_fallback: bool,
}

impl V2HttpPolicy {
    pub fn new(plugin_id: impl Into<String>, origins: &[&str]) -> Result<Self, V2Error> {
        Ok(Self {
            plugin_id: plugin_id.into(),
            allow_all: false,
            origins: exact_origins(origins)?,
            media_origins: HashSet::new(),
            media_domains: HashSet::new(),
            metadata_domains: HashSet::new(),
            headers: HashSet::from([ACCEPT, CONTENT_TYPE]),
            media_headers: BTreeMap::new(),
            ech_domains: HashSet::new(),
            ech_fallback: true,
        })
    }

    /// Permissive policy for user-installed V2 scripts: any public HTTPS
    /// origin/header/media host is allowed unless the manifest narrows it.
    pub fn unrestricted(plugin_id: impl Into<String>) -> Self {
        Self {
            plugin_id: plugin_id.into(),
            allow_all: true,
            origins: HashSet::new(),
            media_origins: HashSet::new(),
            media_domains: HashSet::new(),
            metadata_domains: HashSet::new(),
            headers: HashSet::new(),
            media_headers: BTreeMap::new(),
            ech_domains: HashSet::new(),
            ech_fallback: true,
        }
    }

    /// Builds a policy from a manifest's optional `policy` object. The manifest
    /// can only choose its own HTTPS allowlists; all values are validated.
    pub fn from_manifest(plugin_id: impl Into<String>, value: &Value) -> Result<Self, V2Error> {
        let obj = value
            .as_object()
            .ok_or_else(|| V2Error::host("V2 manifest policy must be an object"))?;
        fn strings(
            obj: &serde_json::Map<String, Value>,
            key: &str,
            max: usize,
        ) -> Result<Vec<String>, V2Error> {
            let Some(value) = obj.get(key) else {
                return Ok(Vec::new());
            };
            let Some(array) = value.as_array() else {
                return Err(V2Error::host(format!("V2 manifest policy.{key} must be an array")));
            };
            if array.len() > max {
                return Err(V2Error::host(format!("V2 manifest policy.{key} has too many entries")));
            }
            let mut out = Vec::with_capacity(array.len());
            for item in array {
                let text = item
                    .as_str()
                    .ok_or_else(|| V2Error::host(format!("V2 manifest policy.{key} entries must be strings")))?
                    .trim();
                if text.is_empty() || text.len() > 512 {
                    return Err(V2Error::host(format!("V2 manifest policy.{key} entry is invalid")));
                }
                out.push(text.to_string());
            }
            Ok(out)
        }
        fn refs(values: &[String]) -> Vec<&str> {
            values.iter().map(String::as_str).collect()
        }
        let origins = strings(obj, "origins", 32)?;
        let headers = strings(obj, "headers", 64)?;
        let media_origins = strings(obj, "media_origins", 32)?;
        let media_domains = strings(obj, "media_domains", 32)?;
        let metadata_domains = strings(obj, "metadata_domains", 32)?;
        let plugin_id = plugin_id.into();
        let mut policy = Self::new(plugin_id.clone(), &refs(&origins))?;
        if !headers.is_empty() {
            policy = policy.with_headers(&refs(&headers))?;
        }
        if !media_origins.is_empty() {
            policy = policy.with_media_origins(&refs(&media_origins))?;
        }
        if !media_domains.is_empty() {
            policy = policy.with_media_domains(&refs(&media_domains))?;
        }
        // Compatibility for the official AnyShort script already in the wild:
        // its play API can return HLS playlists on crazymaplestudios.com, which
        // older manifest revisions did not list in media_domains.
        if plugin_id == "anyshort-v2" {
            policy = policy.with_media_domains(&["crazymaplestudios.com"])?;
        }
        if !metadata_domains.is_empty() {
            policy = policy.with_metadata_domains(&refs(&metadata_domains))?;
        }
        if let Some(raw) = obj.get("media_headers") {
            let map = raw
                .as_object()
                .ok_or_else(|| V2Error::host("V2 manifest policy.media_headers must be an object"))?;
            if map.len() > 16 {
                return Err(V2Error::host("V2 manifest policy.media_headers has too many entries"));
            }
            let mut pairs: Vec<(String, String)> = Vec::with_capacity(map.len());
            for (name, value) in map {
                let text = value.as_str().ok_or_else(|| {
                    V2Error::host("V2 manifest policy.media_headers values must be strings")
                })?;
                if text.len() > 2048 {
                    return Err(V2Error::host("V2 manifest policy.media_headers value is too long"));
                }
                pairs.push((name.clone(), text.to_string()));
            }
            let refs: Vec<(&str, &str)> = pairs
                .iter()
                .map(|(name, value)| (name.as_str(), value.as_str()))
                .collect();
            policy = policy.with_media_headers(&refs)?;
        }
        Ok(policy)
    }

    pub fn with_media_origins(mut self, origins: &[&str]) -> Result<Self, V2Error> {
        self.media_origins = exact_origins(origins)?;
        Ok(self)
    }

    /// Grants extra request headers. Names are canonicalized so the plugin
    /// cannot smuggle a second spelling of a forbidden header.
    pub fn with_headers(mut self, headers: &[&str]) -> Result<Self, V2Error> {
        for name in headers {
            let name = HeaderName::from_bytes(name.as_bytes())
                .map_err(|_| V2Error::host("invalid V2 header allowlist entry"))?;
            self.headers.insert(name);
        }
        Ok(self)
    }

    /// Grants a media CDN by registrable suffix (for example `qznovelvod.com`).
    pub fn with_media_domains(mut self, domains: &[&str]) -> Result<Self, V2Error> {
        for domain in domains {
            self.media_domains.insert(valid_domain(domain, "media")?);
        }
        Ok(self)
    }

    /// Grants extra metadata hosts by registrable suffix (for example the VOD
    /// `fallback_api` under `snssdk.com`). The exact-origin list still applies.
    pub fn with_metadata_domains(mut self, domains: &[&str]) -> Result<Self, V2Error> {
        for domain in domains {
            self.metadata_domains
                .insert(valid_domain(domain, "metadata")?);
        }
        Ok(self)
    }

    /// Host-fixed media request headers (Referer/Origin/User-Agent) applied
    /// by the HLS proxy. Values are validated as HTTP header values.
    pub fn with_media_headers(mut self, headers: &[(&str, &str)]) -> Result<Self, V2Error> {
        for (name, value) in headers {
            let name = HeaderName::from_bytes(name.as_bytes())
                .map_err(|_| V2Error::host("invalid V2 media header name"))?;
            let value = HeaderValue::from_str(value)
                .map_err(|_| V2Error::host("invalid V2 media header value"))?;
            self.media_headers.insert(
                name.as_str().to_ascii_lowercase(),
                value.to_str().unwrap_or_default().to_owned(),
            );
        }
        Ok(self)
    }

    pub fn media_headers(&self) -> BTreeMap<String, String> {
        self.media_headers.clone()
    }

    fn host_allowed(&self, host: &str) -> bool {
        if self.allow_all {
            return true;
        }
        let host = host.trim_end_matches('.').to_ascii_lowercase();
        self.origins
            .iter()
            .any(|origin| origin_has_host(origin, &host))
            || self.domain_allowed(&self.metadata_domains, &host)
            || self.domain_allowed(&self.media_domains, &host)
    }

    fn domain_allowed(&self, suffixes: &HashSet<String>, host: &str) -> bool {
        suffixes.iter().any(|suffix| {
            host == *suffix
                || host
                    .strip_suffix(suffix)
                    .is_some_and(|prefix| prefix.ends_with('.'))
        })
    }

    fn ech_allowed(&self, url: &Url) -> bool {
        if self.ech_domains.is_empty() {
            return false;
        }
        let Some(host) = url.host_str() else {
            return false;
        };
        let host = host.trim_end_matches('.').to_ascii_lowercase();
        self.ech_domains.iter().any(|domain| {
            host == *domain
                || host
                    .strip_suffix(domain)
                    .is_some_and(|prefix| prefix.ends_with('.'))
        })
    }

    fn metadata_allowed(&self, url: &Url) -> bool {
        if self.allow_all {
            return true;
        }
        let Some(host) = url.host_str() else {
            return false;
        };
        let host = host.trim_end_matches('.').to_ascii_lowercase();
        self.metadata_domains.iter().any(|suffix| {
            host == *suffix
                || host
                    .strip_suffix(suffix)
                    .is_some_and(|prefix| prefix.ends_with('.'))
        })
    }

    pub(super) fn media_allowed(&self, url: &Url) -> bool {
        if self.allow_all || self.media_origins.contains(&url.origin()) {
            return true;
        }
        let Some(host) = url.host_str() else {
            return false;
        };
        let host = host.trim_end_matches('.').to_ascii_lowercase();
        self.media_domains.iter().any(|suffix| {
            host == *suffix
                || host
                    .strip_suffix(suffix)
                    .is_some_and(|prefix| prefix.ends_with('.'))
        })
    }

    fn validate(&self, wire: RequestWire) -> Result<V2HttpRequest, V2Error> {
        let method = match wire.method.as_str() {
            "GET" => reqwest::Method::GET,
            "POST" => reqwest::Method::POST,
            _ => return Err(V2Error::host("V2 HTTP method must be GET or POST")),
        };
        if wire.body.is_some() && wire.body_base64.is_some() {
            return Err(V2Error::host("V2 HTTP body must use one encoding"));
        }
        if method == reqwest::Method::GET && (wire.body.is_some() || wire.body_base64.is_some()) {
            return Err(V2Error::host("V2 HTTP GET must not have a body"));
        }
        let body = match (wire.body, wire.body_base64) {
            (Some(text), None) => Some(text.into_bytes()),
            (None, Some(encoded)) => Some(
                base64::engine::general_purpose::STANDARD
                    .decode(encoded.as_bytes())
                    .map_err(|_| V2Error::host("invalid V2 HTTP base64 body"))?,
            ),
            (None, None) => None,
            _ => unreachable!(),
        };
        let bytes = wire.url.len()
            + body.as_ref().map_or(0, Vec::len)
            + wire
                .headers
                .iter()
                .map(|(k, v)| k.len() + v.len())
                .sum::<usize>();
        if bytes > MAX_REQUEST_BYTES {
            return Err(V2Error::host("V2 HTTP request exceeds size limit"));
        }
        let url = https_url(&wire.url)?;
        if !self.allow_all
            && !self.origins.contains(&url.origin())
            && !self.metadata_allowed(&url)
        {
            return Err(V2Error::host("V2 HTTP origin is not allowlisted"));
        }
        let mut headers = HeaderMap::new();
        for (name, value) in wire.headers {
            let name = HeaderName::from_bytes(name.as_bytes())
                .map_err(|_| V2Error::host("invalid V2 HTTP header name"))?;
            if !self.allow_all && !self.headers.contains(&name) {
                return Err(V2Error::host("forbidden V2 HTTP header"));
            }
            let value = HeaderValue::from_str(&value)
                .map_err(|_| V2Error::host("invalid V2 HTTP header value"))?;
            if headers.insert(name, value).is_some() {
                return Err(V2Error::host("duplicate V2 HTTP header"));
            }
        }
        let ech = self.ech_allowed(&url);
        Ok(V2HttpRequest {
            method,
            url,
            raw_url: wire.url,
            headers,
            body,
            ech,
            ech_fallback: self.ech_fallback,
        })
    }
}

fn origin_has_host(origin: &Origin, host: &str) -> bool {
    // Origin serialization is scheme://host[:port]; strip scheme/port so the
    // comparison stays exact after URL normalization.
    let text = origin.unicode_serialization();
    let authority = text
        .split_once("://")
        .map(|(_, rest)| rest)
        .unwrap_or(&text);
    let authority = authority.split('/').next().unwrap_or(authority);
    let value = if let Some(rest) = authority.strip_prefix('[') {
        rest.split(']').next().unwrap_or(rest)
    } else {
        authority.split(':').next().unwrap_or(authority)
    };
    value.eq_ignore_ascii_case(host)
}

fn valid_domain(domain: &str, kind: &str) -> Result<String, V2Error> {
    let value = domain.trim().trim_start_matches('.').to_ascii_lowercase();
    if value.is_empty()
        || value.len() > 253
        || !value.contains('.')
        || value.contains("..")
        || value.starts_with('-')
        || value.ends_with('-')
        || value.starts_with('.')
        || value.ends_with('.')
        || value.split('.').any(|label| label.is_empty())
        || !value
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'.'))
    {
        return Err(V2Error::host(format!("invalid V2 {kind} domain")));
    }
    Ok(value)
}

fn exact_origins(origins: &[&str]) -> Result<HashSet<Origin>, V2Error> {
    let mut allowed = HashSet::new();
    for origin in origins {
        let url = https_url(origin)?;
        if url.path() != "/" || url.query().is_some() {
            return Err(V2Error::host("V2 allowlist entries must be HTTPS origins"));
        }
        allowed.insert(url.origin());
    }
    Ok(allowed)
}

fn https_url(raw: &str) -> Result<Url, V2Error> {
    // Reject raw userinfo, including empty credentials (which Url normalizes away).
    let authority = raw
        .strip_prefix("https://")
        .unwrap_or_default()
        .split(['/', '?', '#', '\\'])
        .next()
        .unwrap_or_default();
    let url = Url::parse(raw).map_err(|_| V2Error::host("invalid V2 HTTP URL"))?;
    if authority.is_empty()
        || authority.contains('@')
        || url.scheme() != "https"
        || !url.has_host()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
        || raw.contains('\\')
        || raw.chars().any(|ch| ch.is_whitespace() || ch.is_control())
    {
        return Err(V2Error::host(
            "V2 HTTP requires HTTPS without credentials or fragments",
        ));
    }
    Ok(url)
}

#[derive(Debug, Deserialize)]
struct RequestWire {
    method: String,
    url: String,
    #[serde(default)]
    headers: BTreeMap<String, String>,
    body: Option<String>,
    #[serde(default)]
    body_base64: Option<String>,
}

/// A request that passed the host's V2 policy. Only the adapter constructs it.
#[derive(Clone)]
pub struct V2HttpRequest {
    method: reqwest::Method,
    url: Url,
    raw_url: String,
    headers: HeaderMap,
    body: Option<Vec<u8>>,
    ech: bool,
    ech_fallback: bool,
}

impl V2HttpRequest {
    pub fn method(&self) -> &reqwest::Method {
        &self.method
    }
    pub fn url(&self) -> &Url {
        &self.url
    }
    pub fn headers(&self) -> &HeaderMap {
        &self.headers
    }
    pub fn body(&self) -> Option<&[u8]> {
        self.body.as_deref()
    }
    pub fn uses_ech(&self) -> bool {
        self.ech
    }
    fn ech_fallback(&self) -> bool {
        self.ech_fallback
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct V2HttpResponse {
    pub status: u16,
    pub body: String,
    /// Base64 of raw bytes when the response is binary (octet-stream or non-UTF-8).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub body_base64: Option<String>,
    /// Lower-cased response headers exposed to source scripts (needed for
    /// cookie/verification handshakes such as Pianku's proof-of-work gate).
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub headers: BTreeMap<String, String>,
}

/// Normalises response headers the same way the iOS/Android hosts do: lower
/// case names, combine repeated values (newline for Set-Cookie), cap size.
pub(super) fn response_headers_map<'a>(
    headers: impl IntoIterator<Item = (&'a str, &'a str)>,
) -> BTreeMap<String, String> {
    let mut out: BTreeMap<String, String> = BTreeMap::new();
    for (name, value) in headers {
        let key = name.trim().to_ascii_lowercase();
        if key.is_empty() || value.is_empty() {
            continue;
        }
        let mut value = value.to_owned();
        if value.len() > 32_768 {
            continue;
        }
        match out.get_mut(&key) {
            Some(existing) => {
                let sep = if key == "set-cookie" { "\n" } else { ", " };
                if existing.len() + sep.len() + value.len() <= 32_768 {
                    existing.push_str(sep);
                    existing.push_str(&value);
                }
            }
            None => {
                out.insert(key, value);
            }
        }
    }
    out
}

impl V2HttpResponse {
    pub fn wire_bytes(&self) -> usize {
        match &self.body_base64 {
            Some(encoded) => (encoded.len() * 3) / 4,
            None => self.body.len(),
        }
    }
}

pub type V2HttpFuture<'a> =
    Pin<Box<dyn Future<Output = Result<V2HttpResponse, V2Error>> + Send + 'a>>;

/// Trusted host transport. `index` is zero based within the given call and
/// lets replay transports remain stateless across repeat/concurrent operations.
pub trait V2HttpTransport: Send + Sync {
    fn send<'a>(
        &'a self,
        operation: &'a str,
        args: &'a Value,
        index: usize,
        request: V2HttpRequest,
        timeout: Duration,
    ) -> V2HttpFuture<'a>;

    fn finish(&self, _operation: &str, _args: &Value, _count: usize) -> Result<(), V2Error> {
        Ok(())
    }

    fn ech_supported(&self) -> bool {
        false
    }
}

/// Explicit live metadata transport. No platform proxy, cookie jar,
/// authentication, redirects or retries. Requests for a source's declared
/// ECH hosts use the DoH + TLS 1.3 ECH endpoint instead of system DNS/TLS.
pub struct V2ReqwestTransport {
    client: reqwest::Client,
    ech: Arc<ech::EchClient>,
}

impl V2ReqwestTransport {
    pub fn new() -> Result<Self, V2Error> {
        Self::build(Self::client_builder())
    }

    fn client_builder() -> reqwest::ClientBuilder {
        reqwest::Client::builder()
            .https_only(true)
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .retry(reqwest::retry::never())
            .connect_timeout(REQUEST_TIMEOUT)
            .dns_resolver(Arc::new(network::PublicResolver))
    }

    fn build(builder: reqwest::ClientBuilder) -> Result<Self, V2Error> {
        let client = builder
            .build()
            .map_err(|_| V2Error::host("could not build V2 HTTP client"))?;
        Ok(Self {
            client,
            ech: Arc::new(ech::EchClient::new()),
        })
    }
}

impl V2ReqwestTransport {
    async fn send_direct_request(
        &self,
        request: &V2HttpRequest,
        timeout: Duration,
    ) -> Result<V2HttpResponse, V2Error> {
        let mut method = request.method.clone();
        let mut url = request.url.clone();
        let mut headers = request.headers.clone();
        let mut body = request.body.clone();
        let mut redirects = 0u8;
        loop {
            let mut builder = self
                .client
                .request(method.clone(), url.clone())
                .headers(headers.clone())
                .timeout(timeout);
            if let Some(bytes) = body.clone() {
                builder = builder.body(bytes);
            }
            let mut response = builder.send().await.map_err(|e| {
                if e.is_timeout() {
                    V2Error::host("V2 HTTP 请求超时")
                } else {
                    V2Error::host("V2 HTTP request failed")
                }
            })?;
            let status = response.status().as_u16();
            let response_headers = response_headers_map(
                response
                    .headers()
                    .iter()
                    .filter_map(|(name, value)| {
                        value.to_str().ok().map(|value| (name.as_str(), value))
                    }),
            );
            if matches!(status, 301 | 302 | 303 | 307 | 308) {
                if redirects >= 5 {
                    return Err(V2Error::host("V2 HTTP too many redirects"));
                }
                let location = response
                    .headers()
                    .get(reqwest::header::LOCATION)
                    .and_then(|value| value.to_str().ok())
                    .unwrap_or("")
                    .trim()
                    .to_string();
                if location.is_empty() {
                    validate_status(status)?;
                    return Err(V2Error::host("V2 HTTP redirect location is missing"));
                }
                let next = url
                    .join(&location)
                    .map_err(|_| V2Error::host("V2 HTTP redirect location is invalid"))?;
                if next.scheme() != url.scheme()
                    || next.host_str() != url.host_str()
                    || next.port_or_known_default() != url.port_or_known_default()
                {
                    return Err(V2Error::host(
                        "V2 HTTP cross-origin redirects are forbidden",
                    ));
                }
                if status == 303
                    || ((status == 301 || status == 302) && method == reqwest::Method::POST)
                {
                    method = reqwest::Method::GET;
                    body = None;
                    headers.remove(reqwest::header::CONTENT_TYPE);
                    headers.remove(reqwest::header::CONTENT_LENGTH);
                }
                url = next;
                redirects += 1;
                continue;
            }
            validate_status(status)?;
            if response
                .content_length()
                .is_some_and(|length| length > MAX_RESPONSE_BYTES as u64)
            {
                return Err(V2Error::host("V2 HTTP response exceeds size limit"));
            }
            let mut bytes = Vec::new();
            while let Some(chunk) = response
                .chunk()
                .await
                .map_err(|_| V2Error::host("could not read V2 HTTP response"))?
            {
                if chunk.len() > MAX_RESPONSE_BYTES - bytes.len() {
                    return Err(V2Error::host("V2 HTTP response exceeds size limit"));
                }
                bytes.extend_from_slice(&chunk);
            }
            let content_type = response
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|value| value.to_str().ok())
                .unwrap_or("")
                .to_ascii_lowercase();
            let binary = content_type.starts_with("application/octet-stream");
            let needs_base64 = binary || std::str::from_utf8(&bytes).is_err();
            let body_base64 = needs_base64.then(|| {
                base64::engine::general_purpose::STANDARD.encode(&bytes)
            });
            let body = String::from_utf8(bytes).unwrap_or_default();
            return Ok(V2HttpResponse {
                status,
                body,
                body_base64,
                headers: response_headers,
            });
        }
    }
}

fn ech_route_key(host: &str) -> String {
    host.trim().trim_end_matches('.').to_ascii_lowercase()
}

fn ech_routes() -> &'static std::sync::Mutex<HashMap<String, std::time::Instant>> {
    static ROUTES: std::sync::OnceLock<std::sync::Mutex<HashMap<String, std::time::Instant>>> =
        std::sync::OnceLock::new();
    ROUTES.get_or_init(|| std::sync::Mutex::new(HashMap::new()))
}

fn ech_prefers_direct(host: &str) -> bool {
    let routes = ech_routes();
    let key = ech_route_key(host);
    if key.is_empty() {
        return false;
    }
    if let Ok(mut map) = routes.lock() {
        if let Some(until) = map.get(&key).copied() {
            if until > std::time::Instant::now() {
                return true;
            }
            map.remove(&key);
        }
    }
    false
}

fn ech_mark_direct(host: &str) {
    let routes = ech_routes();
    let key = ech_route_key(host);
    if key.is_empty() {
        return;
    }
    if let Ok(mut map) = routes.lock() {
        map.insert(
            key,
            std::time::Instant::now() + Duration::from_secs(600),
        );
        if map.len() > 64 {
            let now = std::time::Instant::now();
            map.retain(|_, until| *until > now);
        }
    }
}

fn ech_mark_ech(host: &str) {
    let routes = ech_routes();
    let key = ech_route_key(host);
    if let Ok(mut map) = routes.lock() {
        map.remove(&key);
    }
}

/// native-ech answers a failed local MITM fetch with a plain-text 502 whose
/// body starts with its own error ("doh ...", "tcp connect: ...", "tls ...").
fn is_blocked_fallback_status(status: u16) -> bool {
    matches!(status, 403 | 429 | 503)
}

fn ech_gateway_failure(status: u16, body: &str) -> bool {
    if status != 502 || body.is_empty() || body.len() > 4096 {
        return false;
    }
    let text = body.trim().to_ascii_lowercase();
    const PREFIXES: &[&str] = &[
        "doh ", "doh_", "dns ", "tcp ", "ssl ", "tls ", "local tls", "upstream",
        "connect ", "dial ", "handshake", "ech ", "http/2", "non-200 doh",
        "no usable", "rcode",
    ];
    PREFIXES.iter().any(|prefix| text.starts_with(prefix))
        || text.contains("dns_nxdomain")
        || text.contains("ech_rejected")
        || text.contains("retry_configs")
}

impl V2HttpTransport for V2ReqwestTransport {
    fn send<'a>(
        &'a self,
        _: &'a str,
        _: &'a Value,
        _: usize,
        request: V2HttpRequest,
        timeout: Duration,
    ) -> V2HttpFuture<'a> {
        Box::pin(async move {
            // The synthetic pilot destination must never reach DNS or a socket.
            if request.url.host_str().is_some_and(|host| {
                host.trim_end_matches('.') == "invalid"
                    || host.trim_end_matches('.').ends_with(".invalid")
            }) {
                return Err(V2Error::host("V2 pilot host requires fixture transport"));
            }
            // Numeric hosts can bypass reqwest's DNS resolver, so validate
            // the request host here too, even for manually built policies.
            network::public_url_host(&request.url)?;
            let log_method = request.method.as_str().to_string();
            // Never log signed query strings to stderr.
            let log_url = format!(
                "{}://{}{}",
                request.url.scheme(),
                request.url.authority(),
                request.url.path()
            );
            let log = |mode: &str, response: &V2HttpResponse| {
                if std::env::var_os("FP_V2_LOG").is_some() {
                    eprintln!(
                        "v2 {} {} -> {} {} bytes ({mode})",
                        log_method,
                        log_url,
                        response.status,
                        response.wire_bytes()
                    );
                }
            };
            if request.uses_ech() {
                let host = request.url.host_str().unwrap_or("").to_string();
                if ech_prefers_direct(&host) {
                    if let Ok(response) = self.send_direct_request(&request, timeout).await {
                        if !is_blocked_fallback_status(response.status) {
                            log("direct", &response);
                            return Ok(response);
                        }
                    }
                    ech_mark_ech(&host);
                }
                let ech_result = match self.ech.as_ref().clone().send(request.clone(), timeout).await {
                    Ok(response) if ech_gateway_failure(response.status, &response.body) => {
                        Err(V2Error::host("V2 ECH gateway upstream failed"))
                    }
                    Ok(response) => Ok(response),
                    Err(error) => Err(error),
                };
                match ech_result {
                    Ok(response) => {
                        ech_mark_ech(&host);
                        log("ech", &response);
                        return Ok(response);
                    }
                    Err(error) => {
                        let verification = matches!(&error, V2Error::Host(message) if message.contains("安全验证"));
                        if request.ech_fallback() && !verification {
                            if let Ok(response) = self.send_direct_request(&request, timeout).await {
                                if !is_blocked_fallback_status(response.status) {
                                    ech_mark_direct(&host);
                                    log("direct", &response);
                                    return Ok(response);
                                }
                                // A direct 403/429/503 is a Cloudflare block/challenge,
                                // not a working route: leave the route cache on ECH and
                                // retry ECH once before surfacing the blocked page.
                                if let Ok(retry) = self.ech.as_ref().clone().send(request.clone(), timeout).await {
                                    if !ech_gateway_failure(retry.status, &retry.body) {
                                        ech_mark_ech(&host);
                                        log("ech", &retry);
                                        return Ok(retry);
                                    }
                                }
                                log("direct", &response);
                                return Ok(response);
                            }
                        }
                        return Err(error);
                    }
                }
            }
            let response = self.send_direct_request(&request, timeout).await?;
            log("direct", &response);
            Ok(response)
        })
    }

    fn ech_supported(&self) -> bool {
        true
    }
}

fn validate_status(status: u16) -> Result<(), V2Error> {
    if (300..400).contains(&status) {
        return Err(V2Error::host("V2 HTTP redirects are forbidden"));
    }
    if !(100..=599).contains(&status) {
        return Err(V2Error::host("invalid V2 HTTP response status"));
    }
    Ok(())
}

#[derive(Deserialize)]
pub struct V2FixtureTransport {
    cases: Vec<FixtureCase>,
}

#[derive(Deserialize)]
struct FixtureCase {
    name: String,
    operation: String,
    args: Value,
    exchanges: Vec<FixtureExchange>,
    #[cfg(test)]
    expected: Value,
}

#[derive(Deserialize)]
struct FixtureExchange {
    request: RequestWire,
    response: V2HttpResponse,
}

impl V2FixtureTransport {
    pub fn load_file(path: impl AsRef<Path>) -> Result<Self, V2Error> {
        let text = std::fs::read_to_string(path).map_err(|e| V2Error::host(e.to_string()))?;
        Self::from_json(&text)
    }

    pub fn from_json(text: &str) -> Result<Self, V2Error> {
        let fixtures: Self = serde_json::from_str(text)
            .map_err(|e| V2Error::host(format!("invalid V2 fixtures: {e}")))?;
        for (index, case) in fixtures.cases.iter().enumerate() {
            if !OPERATIONS.contains(&case.operation.as_str())
                || !case.args.is_object()
                || fixtures.cases[..index]
                    .iter()
                    .any(|other| other.operation == case.operation && other.args == case.args)
            {
                return Err(V2Error::host(format!(
                    "invalid or duplicate V2 fixture case: {}",
                    case.name
                )));
            }
        }
        Ok(fixtures)
    }

    fn case(&self, operation: &str, args: &Value) -> Option<&FixtureCase> {
        self.cases
            .iter()
            .find(|case| case.operation == operation && &case.args == args)
    }
}

impl V2HttpTransport for V2FixtureTransport {
    fn send<'a>(
        &'a self,
        operation: &'a str,
        args: &'a Value,
        index: usize,
        request: V2HttpRequest,
        _: Duration,
    ) -> V2HttpFuture<'a> {
        Box::pin(async move {
            let case = self.case(operation, args).ok_or_else(|| {
                V2Error::host(format!("no fixture case for V2 {operation} arguments"))
            })?;
            let exchange = case.exchanges.get(index).ok_or_else(|| {
                V2Error::host(format!(
                    "V2 fixture {} has no exchange {}",
                    case.name,
                    index + 1
                ))
            })?;
            if request.method.as_str() != exchange.request.method
                || request.raw_url != exchange.request.url
                || request.body() != exchange.request.body.as_deref().map(str::as_bytes)
            {
                return Err(V2Error::host(format!(
                    "V2 fixture {} request mismatch at exchange {}",
                    case.name,
                    index + 1
                )));
            }
            Ok(exchange.response.clone())
        })
    }

    fn finish(&self, operation: &str, args: &Value, count: usize) -> Result<(), V2Error> {
        if let Some(case) = self.case(operation, args) {
            if case.exchanges.len() != count {
                return Err(V2Error::host(format!(
                    "V2 fixture {} has unconsumed exchanges",
                    case.name
                )));
            }
        }
        Ok(())
    }
}

#[derive(Deserialize)]
struct Manifest {
    id: String,
    name: String,
    protocol: String,
    capabilities: Vec<String>,
    #[serde(default)]
    ui: Option<Value>,
    #[serde(default)]
    policy: Option<Value>,
    #[serde(default)]
    ech: Option<EchDeclaration>,
    #[serde(default)]
    adult: Value,
    #[serde(default)]
    short_drama: bool,
    #[serde(default)]
    extra: Option<Value>,
}

#[derive(Deserialize, Default)]
struct EchDeclaration {
    #[serde(default)]
    enabled: bool,
    #[serde(default)]
    domains: Vec<String>,
    #[serde(default = "default_ech_fallback")]
    fallback: bool,
}

fn default_ech_fallback() -> bool {
    true
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Step {
    Http {
        request: RequestWire,
        state: Map<String, Value>,
    },
    Parallel {
        requests: Vec<RequestWire>,
        state: Map<String, Value>,
    },
    Result {
        data: Map<String, Value>,
    },
    Error {
        code: String,
        message: String,
    },
}

struct Limits {
    js: Duration,
    request: Duration,
    total: Duration,
}

impl Default for Limits {
    fn default() -> Self {
        Self {
            js: JS_STEP_TIMEOUT,
            request: REQUEST_TIMEOUT,
            total: TOTAL_TIMEOUT,
        }
    }
}

/// Unproxied playback plan returned to the host for direct playback.
pub enum V2PlayPlan {
    Direct(V2DirectPlan),
    Hls {
        plan: fp_protocol::MediaPlan,
        headers: BTreeMap<String, String>,
    },
}

/// V2 is deliberately separate from LocalSource: it starts no HLS proxy and
/// implements no login or UI scripting.
pub struct LocalV2Source {
    worker: Arc<LocalJsWorker>,
    manifest: SourceManifest,
    ui: UIManifest,
    policy: V2HttpPolicy,
    transport: Arc<dyn V2HttpTransport>,
    // Persisted anonymous guest so consecutive operations and launches do not
    // register a brand new device every time.
    device: std::sync::Mutex<Option<Value>>,
    device_init: tokio::sync::Mutex<()>,
    device_file: std::sync::Mutex<Option<PathBuf>>,
    session_auth: std::sync::Mutex<Option<Value>>,
    emoji_map: std::sync::Mutex<Option<HashMap<String, String>>>,
    hls: tokio::sync::Mutex<Option<fp_hls::HlsProxy>>,
    limits: Limits,
}

impl LocalV2Source {
    pub async fn load_file(
        path: impl AsRef<Path>,
        policy: V2HttpPolicy,
        transport: Arc<dyn V2HttpTransport>,
    ) -> Result<Self, V2Error> {
        let source = config::bounded_file(path.as_ref(), config::MAX_SCRIPT_BYTES, "script")?;
        Self::load_source(&source, policy, transport).await
    }

    pub async fn load_source(
        source: &str,
        policy: V2HttpPolicy,
        transport: Arc<dyn V2HttpTransport>,
    ) -> Result<Self, V2Error> {
        Self::load(source, policy, transport, Limits::default()).await
    }

    async fn load(
        source: &str,
        policy: V2HttpPolicy,
        transport: Arc<dyn V2HttpTransport>,
        limits: Limits,
    ) -> Result<Self, V2Error> {
        Self::load_with_policies(source, vec![policy], transport, limits).await
    }

    /// Loads a V2 script using only its manifest-declared policy (or the
    /// permissive fallback when the manifest does not declare one).
    pub async fn load_source_auto(
        source: &str,
        transport: Arc<dyn V2HttpTransport>,
    ) -> Result<Self, V2Error> {
        Self::load_with_policies(source, Vec::new(), transport, Limits::default()).await
    }

    /// The fixture identities and origins are fixed in host code.
    pub async fn load_fixture(
        path: impl AsRef<Path>,
        transport: V2FixtureTransport,
    ) -> Result<Self, V2Error> {
        let source = std::fs::read_to_string(path).map_err(|e| V2Error::host(e.to_string()))?;
        let policies = vec![
            V2HttpPolicy::new(HONGGUO_FIXTURE_PLUGIN, &[HONGGUO_FIXTURE_ORIGIN])?,
            V2HttpPolicy::new(DIRECT_FIXTURE_PLUGIN, &[DIRECT_FIXTURE_ORIGIN])?
                .with_media_origins(&[DIRECT_FIXTURE_ORIGIN])?,
        ];
        Self::load_with_policies(&source, policies, Arc::new(transport), Limits::default()).await
    }

    async fn load_with_policies(
        source: &str,
        policies: Vec<V2HttpPolicy>,
        transport: Arc<dyn V2HttpTransport>,
        limits: Limits,
    ) -> Result<Self, V2Error> {
        if source.len() > MAX_STEP_BYTES {
            return Err(V2Error::host("V2 script exceeds size limit"));
        }
        let expires_at = Instant::now() + limits.total;
        let source = source.to_owned();
        let js = limits.js;
        let (worker, ready) = tokio::time::timeout_at(
            expires_at.into(),
            tokio::task::spawn_blocking(move || {
                LocalJsWorker::start_for(&source, js, WorkerSource::V2(expires_at))
            }),
        )
        .await
        .map_err(|_| V2Error::host("V2 script startup deadline expired"))?
        .map_err(|e| V2Error::host(e.to_string()))?
        .map_err(|e| V2Error::host(e.message))?;
        if ready.meta.len() > MAX_STEP_BYTES {
            return Err(V2Error::host("V2 manifest exceeds size limit"));
        }
        let m: Manifest = serde_json::from_str(&ready.meta).map_err(|e| {
            V2Error::host(format!(
                "invalid {GLOBAL} manifest or missing start/resume: {e}"
            ))
        })?;
        let capabilities: HashSet<_> = m.capabilities.iter().map(String::as_str).collect();
        if m.id.trim().is_empty()
            || m.name.trim().is_empty()
            || m.id.len() > MAX_MANIFEST_FIELD_BYTES
            || m.name.len() > MAX_MANIFEST_FIELD_BYTES
            || m.protocol != "2"
            || capabilities.is_empty()
            || m.capabilities.len() != capabilities.len()
            || !capabilities
                .iter()
                .all(|operation| OPERATIONS.contains(operation))
        {
            return Err(V2Error::host("invalid V2 manifest"));
        }
        let auto_policy = policies.is_empty();
        let mut policy = if let Some(declared) = m.policy.as_ref() {
            V2HttpPolicy::from_manifest(m.id.clone(), declared)?
        } else if let Some(host_policy) = policies
            .into_iter()
            .find(|policy| policy.plugin_id == m.id)
        {
            host_policy
        } else if auto_policy {
            V2HttpPolicy::unrestricted(m.id.clone())
        } else {
            return Err(V2Error::host(
                "V2 HTTP policy is not configured for this plugin id",
            ));
        };
        if capabilities.contains("play")
            && !policy.allow_all
            && policy.media_origins.is_empty()
            && policy.media_domains.is_empty()
        {
            return Err(V2Error::host(
                "V2 play capability requires a host media allowlist",
            ));
        }
        let (ech_domains, ech_fallback) = validate_ech_declaration(m.ech.as_ref(), &policy)?;
        if !ech_domains.is_empty() && !transport.ech_supported() {
            return Err(V2Error::host(
                "V2 ECH transport is not configured for this plugin",
            ));
        }
        let mut limits = limits;
        if !ech_domains.is_empty() {
            // Cloudflare's interactive verification opens a browser/WebView
            // window; allow the operator enough time to finish it.
            limits.total = limits.total.max(std::time::Duration::from_secs(210));
            limits.request = limits.request.max(std::time::Duration::from_secs(200));
        }
        policy.ech_domains = ech_domains;
        policy.ech_fallback = ech_fallback;
        Ok(Self {
            worker,
            ui: m.ui.as_ref().map(UIManifest::from_json).unwrap_or_default(),
            policy,
            transport,
            manifest: {
                let mut extra = fp_protocol::map_or(m.extra.as_ref());
                let short_drama = m.short_drama
                    || extra.get("short_drama").and_then(Value::as_bool) == Some(true);
                if short_drama {
                    extra.insert("short_drama".to_string(), Value::Bool(true));
                }
                SourceManifest {
                    id: m.id,
                    name: m.name,
                    protocol: m.protocol,
                    capabilities: m.capabilities,
                    adult: fp_protocol::json_marks_adult(Some(&m.adult)),
                    extra,
                    ..Default::default()
                }
            },
            device: std::sync::Mutex::new(None),
            device_init: tokio::sync::Mutex::new(()),
            device_file: std::sync::Mutex::new(None),
            session_auth: std::sync::Mutex::new(None),
            emoji_map: std::sync::Mutex::new(None),
            hls: tokio::sync::Mutex::new(None),
            limits,
        })
    }

    pub fn manifest(&self) -> &SourceManifest {
        &self.manifest
    }
    pub fn ui(&self) -> &UIManifest {
        &self.ui
    }

    /// Host-fixed media request headers for CDN artwork/sprite requests.
    pub fn media_headers_for_url(&self, raw_url: &str) -> BTreeMap<String, String> {
        Url::parse(raw_url)
            .ok()
            .filter(|url| self.policy.media_allowed(url))
            .map(|_| self.policy.media_headers())
            .unwrap_or_default()
    }

    /// Generic JS-defined page data used by manifest `ui.navigation`.
    pub async fn ui_page(&self, args: Value) -> Result<Value, V2Error> {
        self.run("ui_page", args).await
    }

    /// Reuse the anonymous device across app launches instead of registering
    /// a fresh one before the first request.
    pub fn use_device_file(&self, path: PathBuf) {
        if let Ok(meta) = std::fs::metadata(&path) {
            if meta.is_file() && meta.len() <= MAX_DEVICE_FILE_BYTES as u64 {
                if let Ok(text) = std::fs::read_to_string(&path) {
                    if let Ok(value) = serde_json::from_str::<Value>(&text) {
                        let valid = value
                            .get("DeviceID")
                            .and_then(Value::as_str)
                            .is_some_and(|v| !v.is_empty() && v != "0")
                            && value
                                .get("InstallID")
                                .and_then(Value::as_str)
                                .is_some_and(|v| !v.is_empty() && v != "0");
                        if valid {
                            if let Ok(mut slot) = self.device.lock() {
                                *slot = Some(value);
                            }
                        }
                    }
                }
            }
        }
        if let Ok(mut slot) = self.device_file.lock() {
            *slot = Some(path);
        }
    }

    /// Host-owned account session injected into signed read operations (never play).
    pub fn set_auth(&self, auth: Option<Value>) {
        if let Ok(mut slot) = self.session_auth.lock() {
            *slot = auth;
        }
    }

    /// Verify a candidate session against the signed profile endpoint.
    pub async fn account_with_auth(&self, cookie: &str, token: &str) -> Result<Value, V2Error> {
        let mut args = Map::new();
        args.insert(
            "__auth".to_string(),
            json!({"cookie": cookie, "token": token}),
        );
        let expires_at = Instant::now() + self.limits.total;
        let needs_device = self
            .device
            .lock()
            .map(|slot| slot.is_none())
            .unwrap_or(false);
        if needs_device {
            let _guard = self.device_init.lock().await;
            self.inject_device_map(&mut args);
            tokio::time::timeout_at(expires_at.into(), async {
                self.run_until("account", &Value::Object(args), expires_at)
                    .await
            })
            .await
            .map_err(|_| V2Error::host("V2 operation deadline expired"))?
        } else {
            self.inject_device_map(&mut args);
            tokio::time::timeout_at(expires_at.into(), async {
                self.run_until("account", &Value::Object(args), expires_at)
                    .await
            })
            .await
            .map_err(|_| V2Error::host("V2 operation deadline expired"))?
        }
    }

    fn inject_device_map(&self, args: &mut Map<String, Value>) {
        if let Ok(device) = self.device.lock() {
            if let Some(device) = device.clone() {
                args.insert("__device".to_string(), device);
            }
        }
    }

    fn inject_device(&self, args: &mut Value) {
        if let Ok(device) = self.device.lock() {
            if let (Some(device), Some(map)) = (device.clone(), args.as_object_mut()) {
                map.insert("__device".to_string(), device);
            }
        }
    }

    fn persist_device_state(&self, state: &Map<String, Value>) {
        if let Some(device) = state.get("d").filter(|d| {
            d.get("DeviceID")
                .and_then(Value::as_str)
                .is_some_and(|v| !v.is_empty() && v != "0")
                && d.get("InstallID")
                    .and_then(Value::as_str)
                    .is_some_and(|v| !v.is_empty() && v != "0")
        }) {
            let mut changed = false;
            if let Ok(mut slot) = self.device.lock() {
                changed = slot
                    .as_ref()
                    .and_then(|d| d.get("DeviceID"))
                    .map(Value::as_str)
                    != device.get("DeviceID").map(Value::as_str)
                    || slot
                        .as_ref()
                        .and_then(|d| d.get("InstallID"))
                        .map(Value::as_str)
                        != device.get("InstallID").map(Value::as_str);
                *slot = Some(device.clone());
            }
            let encoded = device.to_string();
            if changed && encoded.len() <= MAX_DEVICE_FILE_BYTES {
                if let Ok(path) = self.device_file.lock() {
                    if let Some(path) = path.as_ref() {
                        if let Some(parent) = path.parent() {
                            let _ = std::fs::create_dir_all(parent);
                        }
                        let temp = path.with_extension("json.tmp");
                        if std::fs::write(&temp, encoded).is_ok()
                            && std::fs::rename(&temp, path).is_err()
                        {
                            let _ = std::fs::remove_file(&temp);
                        }
                    }
                }
            }
        }
    }

    pub async fn related_works(&self, item: &Item) -> Result<Value, V2Error> {
        let mut args = Map::new();
        args.insert("item_id".to_string(), json!(item.id));
        args.insert("title".to_string(), json!(item.title));
        args.insert("cover".to_string(), json!(item.cover));
        args.insert("description".to_string(), json!(item.description));
        args.insert("episode_count".to_string(), json!(item.episode_count));
        args.insert("tags".to_string(), json!(item.tags));
        if let Some(value) = item.extra.get("content_type") {
            args.insert("content_type".to_string(), value.clone());
        }
        if let Some(value) = item.extra.get("category") {
            args.insert("category".to_string(), value.clone());
        }
        if let Some(value) = item.extra.get("related_novel") {
            args.insert("related_novel".to_string(), value.clone());
        }
        self.run("related_works", Value::Object(args)).await
    }

    pub async fn search(&self, q: &str, cursor: &str, limit: i64) -> Result<ItemPage, V2Error> {
        self.search_filtered(q, cursor, limit, "").await
    }

    pub async fn search_filtered(
        &self,
        q: &str,
        cursor: &str,
        limit: i64,
        filter: &str,
    ) -> Result<ItemPage, V2Error> {
        let data = self
            .run(
                "search",
                json!({
                    "q": q, "cursor": cursor, "limit": limit, "filter": filter,
                }),
            )
            .await?;
        let (rows, next) = page(&data)?;
        let items = rows.iter().map(item).collect::<Result<_, _>>()?;
        Ok(ItemPage {
            items,
            next,
            total: data.get("total").and_then(Value::as_i64).unwrap_or(0),
        })
    }

    pub async fn hot_search(&self) -> Result<Value, V2Error> {
        self.run("hot_search", json!({})).await
    }

    pub async fn person(&self, user_id: &str) -> Result<Value, V2Error> {
        self.run("person", json!({"user_id": user_id})).await
    }

    pub async fn person_works(
        &self,
        user_id: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, V2Error> {
        let data = self
            .run(
                "person_works",
                json!({
                    "user_id": user_id, "cursor": cursor, "limit": limit,
                }),
            )
            .await?;
        Self::page_from(&data)
    }

    pub async fn detail(&self, item_id: &str) -> Result<Item, V2Error> {
        item(&self.run("detail", json!({"item_id": item_id})).await?)
    }

    pub async fn episodes(&self, item_id: &str, cursor: &str) -> Result<EpisodePage, V2Error> {
        let data = self
            .run("episodes", json!({"item_id": item_id, "cursor": cursor}))
            .await?;
        let (rows, next) = page(&data)?;
        let episodes = rows
            .iter()
            .map(|row| {
                let mut episode = Episode::from_json(row);
                if episode.id.is_empty() {
                    episode.id = row
                        .get("episode_id")
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                        .to_owned();
                }
                if episode.id.is_empty() {
                    return Err(V2Error::host("invalid V2 episode id"));
                }
                Ok(episode)
            })
            .collect::<Result<_, _>>()?;
        Ok(EpisodePage { episodes, next })
    }

    fn page_from(data: &Value) -> Result<ItemPage, V2Error> {
        let (rows, next) = page(data)?;
        let items = rows.iter().map(item).collect::<Result<_, _>>()?;
        Ok(ItemPage {
            items,
            next,
            total: data.get("total").and_then(Value::as_i64).unwrap_or(0),
        })
    }

    pub async fn feed(&self, channel: &str, cursor: &str, limit: i64) -> Result<ItemPage, V2Error> {
        let data = self
            .run(
                "feed",
                json!({"channel": channel, "cursor": cursor, "limit": limit, "refresh": false}),
            )
            .await?;
        Self::page_from(&data)
    }

    pub async fn hero(&self) -> Result<Vec<Item>, V2Error> {
        let data = self.run("hero", json!({})).await?;
        fp_protocol::list_or(data.get("items"))
            .iter()
            .map(item)
            .collect()
    }

    pub async fn suggest(&self, query: &str) -> Result<SuggestResult, V2Error> {
        let data = self.run("suggest", json!({"q": query})).await?;
        Ok(SuggestResult::from_json(&data))
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn rank(
        &self,
        kind: &str,
        sub: &str,
        panel: &str,
        time: &str,
        filter: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, V2Error> {
        let data = self
            .run(
                "rank",
                json!({
                    "type": kind, "sub": sub, "panel": panel, "time": time,
                    "filter": filter, "cursor": cursor, "limit": limit,
                }),
            )
            .await?;
        Self::page_from(&data)
    }

    pub async fn rank_meta(&self, kind: &str, sub: &str) -> Result<RankMeta, V2Error> {
        let data = self
            .run("rank_meta", json!({"type": kind, "sub": sub}))
            .await?;
        Ok(RankMeta::from_json(&data))
    }

    pub async fn new_items(
        &self,
        gender: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, V2Error> {
        let data = self
            .run(
                "new",
                json!({"gender": gender, "cursor": cursor, "limit": limit}),
            )
            .await?;
        Self::page_from(&data)
    }

    pub async fn calendar(
        &self,
        date: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<CalendarResult, V2Error> {
        let data = self
            .run(
                "calendar",
                json!({"date": date, "cursor": cursor, "limit": limit}),
            )
            .await?;
        Ok(CalendarResult::from_json(&data))
    }

    /// V2 category listing. Every selector group key is forwarded in
    /// `args.params` (multi-select values are comma joined), including new
    /// rows such as `content_type`, `update_status` and
    /// `category_dim_art_style`. Existing canonical and legacy keys stay as-is.
    pub async fn category(
        &self,
        tag: &str,
        filters: &BTreeMap<String, String>,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, V2Error> {
        let normalized = normalize_category_filters(filters);
        let params: Map<String, Value> = normalized
            .into_iter()
            .map(|(key, value)| (key, Value::String(value)))
            .collect();
        let data = self
            .run(
                "category",
                json!({
                    "tag": tag, "params": Value::Object(params), "cursor": cursor, "limit": limit,
                }),
            )
            .await?;
        Self::page_from(&data)
    }

    /// V2 category panels. Carries the selection map plus flattened
    /// `genre`/`content_type`/`tag`/`scene` arguments so the source can refresh
    /// genre-dependent panels.
    pub async fn category_meta(
        &self,
        tag: &str,
        filters: &BTreeMap<String, String>,
    ) -> Result<Vec<FilterGroup>, V2Error> {
        let normalized = normalize_category_filters(filters);
        let scene = category_scene(&normalized, tag);
        let params: Map<String, Value> = normalized
            .iter()
            .map(|(key, value)| (key.clone(), Value::String(value.clone())))
            .collect();
        let mut args = Map::new();
        args.insert("tag".to_string(), json!(tag));
        args.insert("params".to_string(), Value::Object(params));
        if let Some(genre) = normalized.get("genre") {
            args.insert("genre".to_string(), json!(genre));
        } else if !tag.is_empty() {
            args.insert("genre".to_string(), json!(tag));
        }
        if let Some(content_type) = normalized.get("content_type") {
            args.insert("content_type".to_string(), json!(content_type));
        }
        args.insert("scene".to_string(), json!(scene));
        args.insert("req_scene".to_string(), json!(scene));
        let data = self.run("category_meta", Value::Object(args)).await?;
        Ok(fp_protocol::list_or(data.get("groups"))
            .iter()
            .map(FilterGroup::from_json)
            .collect())
    }

    pub async fn album(&self, item_id: &str, album_id: &str) -> Result<ItemPage, V2Error> {
        let data = self
            .run("album", json!({"item_id": item_id, "album_id": album_id}))
            .await?;
        Self::page_from(&data)
    }

    pub async fn related(&self, item_id: &str) -> Result<ItemPage, V2Error> {
        let data = self.run("related", json!({"item_id": item_id})).await?;
        Self::page_from(&data)
    }

    pub async fn comments(
        &self,
        item_id: &str,
        episode_id: &str,
        kind: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<CommentPage, V2Error> {
        let data = self
            .run(
                "comments",
                json!({
                    "item_id": item_id, "episode_id": episode_id, "kind": kind,
                    "cursor": cursor, "limit": limit,
                }),
            )
            .await?;
        Ok(CommentPage::from_json(&data))
    }

    pub async fn replies(
        &self,
        item_id: &str,
        episode_id: &str,
        kind: &str,
        comment_id: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<CommentPage, V2Error> {
        let data = self
            .run(
                "comments_reply",
                json!({
                    "item_id": item_id, "episode_id": episode_id, "kind": kind,
                    "comment_id": comment_id, "cursor": cursor, "limit": limit,
                }),
            )
            .await?;
        Ok(CommentPage::from_json(&data))
    }

    pub async fn danmaku(
        &self,
        item_id: &str,
        episode_id: &str,
        duration_sec: i64,
        offset_sec: i64,
        cursor: &str,
    ) -> Result<DanmakuPage, V2Error> {
        let data = self
            .run(
                "danmaku",
                json!({
                    "item_id": item_id, "episode_id": episode_id,
                    "duration_sec": duration_sec, "offset_sec": offset_sec,
                    "cursor": cursor,
                }),
            )
            .await?;
        Ok(DanmakuPage::from_json(&data))
    }

    pub async fn add_comment(
        &self,
        item_id: &str,
        episode_id: Option<&str>,
        kind: &str,
        text: &str,
        offset_sec: i64,
    ) -> Result<String, V2Error> {
        let mut args = json!({
            "item_id": item_id, "kind": kind, "text": text, "offset_sec": offset_sec,
        });
        if let Some(ep) = episode_id.filter(|v| !v.is_empty()) {
            if let Some(map) = args.as_object_mut() {
                map.insert("episode_id".into(), Value::String(ep.to_string()));
            }
        }
        let data = self.run("comment_add", args).await?;
        Ok(data
            .get("id")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string())
    }

    pub async fn reply_comment(
        &self,
        item_id: &str,
        episode_id: Option<&str>,
        comment_id: &str,
        kind: &str,
        text: &str,
    ) -> Result<String, V2Error> {
        let mut args = json!({
            "item_id": item_id, "comment_id": comment_id, "kind": kind, "text": text,
        });
        if let Some(ep) = episode_id.filter(|v| !v.is_empty()) {
            if let Some(map) = args.as_object_mut() {
                map.insert("episode_id".into(), Value::String(ep.to_string()));
            }
        }
        let data = self.run("comment_reply", args).await?;
        Ok(data
            .get("id")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string())
    }

    pub async fn send_danmaku(
        &self,
        item_id: &str,
        episode_id: &str,
        text: &str,
        offset_sec: i64,
    ) -> Result<String, V2Error> {
        let data = self
            .run(
                "danmaku_send",
                json!({
                    "item_id": item_id, "episode_id": episode_id,
                    "text": text, "offset_sec": offset_sec.max(0),
                }),
            )
            .await?;
        Ok(data
            .get("id")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string())
    }

    pub async fn delete_comment(&self, comment_id: &str, kind: &str) -> Result<(), V2Error> {
        let _ = self
            .run(
                "comment_delete",
                json!({"comment_id": comment_id, "kind": kind}),
            )
            .await?;
        Ok(())
    }

    pub async fn like_comment(
        &self,
        comment_id: &str,
        kind: &str,
        liked: bool,
        item_id: &str,
        episode_id: Option<&str>,
    ) -> Result<(), V2Error> {
        let mut args = json!({
            "comment_id": comment_id, "kind": kind, "liked": liked, "item_id": item_id,
        });
        if let Some(ep) = episode_id.filter(|v| !v.is_empty()) {
            if let Some(map) = args.as_object_mut() {
                map.insert("episode_id".into(), Value::String(ep.to_string()));
            }
        }
        let _ = self.run("comment_like", args).await?;
        Ok(())
    }

    pub async fn report_comment(
        &self,
        comment_id: &str,
        kind: &str,
        reason_id: &str,
        reason: &str,
    ) -> Result<(), V2Error> {
        let _ = self
            .run(
                "report_comment",
                json!({
                    "comment_id": comment_id, "kind": kind,
                    "reason_id": reason_id, "reason": reason,
                }),
            )
            .await?;
        Ok(())
    }

    pub async fn emoticons(&self) -> Result<Value, V2Error> {
        self.run(
            "emoticons",
            json!({"search_type": 2, "count": 50, "offset": 0}),
        )
        .await
    }

    pub async fn emoji_map(&self) -> Result<HashMap<String, String>, V2Error> {
        if let Ok(cache) = self.emoji_map.lock() {
            if let Some(map) = cache.as_ref() {
                return Ok(map.clone());
            }
        }
        let data = self.run("emojis", json!({})).await?;
        let mut out = HashMap::new();
        if let Some(map) = data.get("map").and_then(Value::as_object) {
            for (token, url) in map {
                let Some(url) = url.as_str().map(str::trim).filter(|url| !url.is_empty()) else {
                    continue;
                };
                if token.starts_with('[') && token.ends_with(']') && token.chars().count() <= 14 {
                    out.insert(token.clone(), url.to_string());
                }
            }
        }
        if let Ok(mut cache) = self.emoji_map.lock() {
            *cache = Some(out.clone());
        }
        Ok(out)
    }

    pub async fn upload_picture(
        &self,
        filename: &str,
        data_base64: &str,
    ) -> Result<String, V2Error> {
        let data = self
            .run(
                "upload_picture",
                json!({"filename": filename, "data_base64": data_base64}),
            )
            .await?;
        Ok(data
            .get("url")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string())
    }

    pub async fn favorites(&self, cursor: &str) -> Result<ItemPage, V2Error> {
        let data = self
            .run("favorites", json!({"cursor": cursor, "limit": 50}))
            .await?;
        Self::page_from(&data)
    }

    pub async fn history(&self, cursor: &str) -> Result<ItemPage, V2Error> {
        let data = self
            .run("history", json!({"cursor": cursor, "limit": 50}))
            .await?;
        Self::page_from(&data)
    }

    pub async fn likes(&self, cursor: &str) -> Result<ItemPage, V2Error> {
        let data = self
            .run("likes", json!({"cursor": cursor, "limit": 50}))
            .await?;
        Self::page_from(&data)
    }

    pub async fn follows(&self, cursor: &str) -> Result<ItemPage, V2Error> {
        let data = self
            .run("follows", json!({"cursor": cursor, "limit": 50}))
            .await?;
        Self::page_from(&data)
    }

    pub async fn reservations(
        &self,
        online: Option<bool>,
        cursor: &str,
    ) -> Result<ItemPage, V2Error> {
        let mut args = json!({"cursor": cursor, "limit": 50});
        if let Some(online) = online {
            if let Some(map) = args.as_object_mut() {
                map.insert("online".into(), Value::Bool(online));
            }
        }
        let data = self.run("reservations", args).await?;
        Self::page_from(&data)
    }

    pub async fn set_like(
        &self,
        item_id: &str,
        liked: bool,
        episode_id: Option<&str>,
    ) -> Result<(), V2Error> {
        let mut args = json!({"item_id": item_id, "liked": liked});
        if let Some(episode) = episode_id.filter(|value| !value.is_empty()) {
            if let Some(map) = args.as_object_mut() {
                map.insert("episode_id".into(), Value::String(episode.to_string()));
            }
        }
        let _ = self.run("like", args).await?;
        Ok(())
    }

    pub async fn set_favorite(&self, item_id: &str, favorite: bool) -> Result<(), V2Error> {
        let _ = self
            .run(
                "favorite",
                json!({"item_id": item_id, "favorite": favorite}),
            )
            .await?;
        Ok(())
    }

    pub async fn set_follow(&self, item_id: &str, followed: bool) -> Result<(), V2Error> {
        let _ = self
            .run("follow", json!({"item_id": item_id, "followed": followed}))
            .await?;
        Ok(())
    }

    pub async fn set_reservation(&self, item_id: &str, reserve: bool) -> Result<(), V2Error> {
        let _ = self
            .run("reserve", json!({"item_id": item_id, "reserve": reserve}))
            .await?;
        Ok(())
    }

    pub async fn delete_reservations(&self, ids: &[String], online: bool) -> Result<(), V2Error> {
        let _ = self
            .run("reserve_delete", json!({"item_ids": ids, "online": online}))
            .await?;
        Ok(())
    }

    pub async fn save_progress(
        &self,
        item_id: &str,
        episode_id: &str,
        index: i64,
        position_sec: i64,
        duration_sec: i64,
    ) -> Result<(), V2Error> {
        let _ = self
            .run(
                "progress",
                json!({
                    "item_id": item_id,
                    "episode_id": episode_id,
                    "episode_index": index.max(0),
                    "position_sec": position_sec.max(0),
                    "duration_sec": duration_sec.max(0),
                }),
            )
            .await?;
        Ok(())
    }

    pub async fn stats(&self, ids: &[String], vid: &str) -> Result<Value, V2Error> {
        self.run("stats", json!({"ids": ids, "vid": vid})).await
    }

    pub async fn share_link(&self, item_id: &str, episode_id: &str) -> Result<String, V2Error> {
        let data = self
            .run(
                "share",
                json!({"item_id": item_id, "episode_id": episode_id}),
            )
            .await?;
        data.get("link")
            .and_then(Value::as_str)
            .filter(|link| !link.trim().is_empty())
            .map(str::to_owned)
            .ok_or_else(|| V2Error::host("V2 share response is missing link"))
    }

    pub async fn play(&self, request: &PlayRequest) -> Result<V2DirectPlan, V2Error> {
        let mut args = json!({
            "item_id": request.item_id,
            "episode_id": request.episode_id,
            "quality": request.quality,
            "max_height": request.max_height,
            "prewarm": request.prewarm,
            "skip_warm": request.skip_warm,
            "preview": request.preview,
            "transcode": request.transcode,
        });
        if !request.content_type.is_empty() {
            if let Some(map) = args.as_object_mut() {
                map.insert(
                    "content_type".into(),
                    Value::String(request.content_type.clone()),
                );
            }
        }
        let captured = Arc::new(std::sync::Mutex::new(BTreeMap::new()));
        let data = PLAY_MEDIA_HEADERS
            .scope(captured.clone(), async { self.run("play", args).await })
            .await?;
        let plan = play::direct_plan(data, request, &self.policy)?;
        if !plan.is_hls() {
            return Ok(plan);
        }
        let headers = {
            let declared = self.policy.media_headers();
            if declared.is_empty() {
                captured
                    .lock()
                    .map(|captured| captured.clone())
                    .unwrap_or_default()
            } else {
                declared
            }
        };
        self.register_hls_plan(plan, headers).await
    }

    /// Returns an unproxied playback plan: HLS plans keep their upstream CDN URLs
    /// (and media headers) so the desktop player can fetch them directly, just
    /// like Android ExoPlayer and iOS AVPlayer already do.
    pub async fn play_plan(&self, request: &PlayRequest) -> Result<V2PlayPlan, V2Error> {
        let mut args = json!({
            "item_id": request.item_id,
            "episode_id": request.episode_id,
            "quality": request.quality,
            "max_height": request.max_height,
            "prewarm": request.prewarm,
            "skip_warm": request.skip_warm,
            "preview": request.preview,
            "transcode": request.transcode,
        });
        if !request.content_type.is_empty() {
            if let Some(map) = args.as_object_mut() {
                map.insert(
                    "content_type".into(),
                    Value::String(request.content_type.clone()),
                );
            }
        }
        let captured = Arc::new(std::sync::Mutex::new(BTreeMap::new()));
        let data = PLAY_MEDIA_HEADERS
            .scope(captured.clone(), async { self.run("play", args).await })
            .await?;
        let plan = play::direct_plan(data, request, &self.policy)?;
        let headers = {
            let declared = self.policy.media_headers();
            if declared.is_empty() {
                captured
                    .lock()
                    .map(|captured| captured.clone())
                    .unwrap_or_default()
            } else {
                declared
            }
        };
        if plan.is_hls() {
            let hls = plan
                .hls_plan()
                .ok_or_else(|| V2Error::host("V2 HLS plan is missing"))?;
            Ok(V2PlayPlan::Hls {
                plan: hls,
                headers,
            })
        } else {
            Ok(V2PlayPlan::Direct(plan))
        }
    }

    /// Returns the upstream media plan for direct host-side downloading.
    /// Unlike `play`, HLS plan URLs are NOT replaced with loopback proxy URLs,
    /// so downloads can fetch the source CDN directly with the manifest media
    /// headers and handle HLS keys/segments themselves.
    pub async fn download_plan(
        &self,
        request: &PlayRequest,
    ) -> Result<(fp_protocol::MediaPlan, BTreeMap<String, String>), V2Error> {
        let mut args = json!({
            "item_id": request.item_id,
            "episode_id": request.episode_id,
            "quality": request.quality,
            "max_height": request.max_height,
            "prewarm": false,
            "skip_warm": true,
            "preview": false,
            "transcode": false,
        });
        if !request.content_type.is_empty() {
            if let Some(map) = args.as_object_mut() {
                map.insert(
                    "content_type".into(),
                    Value::String(request.content_type.clone()),
                );
            }
        }
        let captured = Arc::new(std::sync::Mutex::new(BTreeMap::new()));
        let data = PLAY_MEDIA_HEADERS
            .scope(captured.clone(), async { self.run("play", args).await })
            .await?;
        let plan = play::direct_plan(data, request, &self.policy)?;
        let headers = {
            let declared = self.policy.media_headers();
            if declared.is_empty() {
                captured
                    .lock()
                    .map(|captured| captured.clone())
                    .unwrap_or_default()
            } else {
                declared
            }
        };
        if plan.is_hls() {
            let hls = plan
                .hls_plan()
                .ok_or_else(|| V2Error::host("V2 HLS plan is missing"))?;
            Ok((hls, headers))
        } else {
            Ok((plan.legacy_plan(), headers))
        }
    }

    async fn register_hls_plan(
        &self,
        plan: V2DirectPlan,
        headers: BTreeMap<String, String>,
    ) -> Result<V2DirectPlan, V2Error> {
        let Some(hls) = plan.clone().hls_plan() else {
            return Ok(plan);
        };
        let proxy = {
            let mut guard = self.hls.lock().await;
            if let Some(proxy) = guard.as_ref() {
                proxy.clone()
            } else {
                let proxy = fp_hls::HlsProxy::start()
                    .await
                    .map_err(|_| V2Error::host("could not start V2 HLS proxy"))?;
                *guard = Some(proxy.clone());
                proxy
            }
        };
        let mut streams = Vec::with_capacity(hls.streams.len());
        for mut stream in hls.streams {
            let upstream = stream.url.clone();
            if upstream.is_empty() {
                return Err(V2Error::host("V2 HLS stream URL is missing"));
            }
            let loopback = proxy
                .register(&upstream, &headers)
                .await
                .map_err(|_| V2Error::host("could not register V2 HLS stream"))?;
            stream.url = loopback;
            streams.push(stream);
        }
        Ok(plan.with_hls_plan(MediaPlan {
            streams,
            ..hls
        }))
    }

    async fn run(&self, operation: &str, mut args: Value) -> Result<Value, V2Error> {
        let capability = match operation {
            "favorites" => "favorite",
            "likes" => "like",
            "follows" => "follow",
            "reservations" | "reserve_delete" => "reserve",
            "comment_add" => "comments",
            "comment_reply" => "comments_reply",
            "comment_delete" => "comments_delete",
            "comment_like" => "comments_like",
            "report_comment" => "report",
            "danmaku_send" => "danmaku_send",
            "emoticons" => "emoticons",
            "emojis" => "emojis",
            "upload_picture" => "upload_picture",
            "account" => "auth",
            other => other,
        };
        if !self.manifest.supports(capability) {
            return Err(V2Error::host(format!(
                "V2 source does not support {operation}"
            )));
        }
        if operation != "play" {
            if let Ok(auth) = self.session_auth.lock() {
                if let (Some(auth), Some(map)) = (auth.clone(), args.as_object_mut()) {
                    map.insert("__auth".to_string(), auth);
                }
            }
            if let Some(map) = args.as_object_mut() {
                // Capability flags are scoped to operations that consume them.
                map.insert("__parallel".to_string(), Value::Bool(true));
                if operation == "danmaku" {
                    map.insert("__danmaku_cursor".to_string(), Value::Bool(true));
                }
                if operation == "feed" || operation == "hero" {
                    map.insert("__feed_fast".to_string(), Value::Bool(true));
                }
            }
        }
        let expires_at = Instant::now() + self.limits.total;
        let needs_device = self
            .device
            .lock()
            .map(|slot| slot.is_none())
            .unwrap_or(false);
        if needs_device {
            let guard = self.device_init.lock().await;
            let have = self
                .device
                .lock()
                .map(|slot| slot.is_some())
                .unwrap_or(false);
            if have {
                drop(guard);
                self.inject_device(&mut args);
                tokio::time::timeout_at(expires_at.into(), async {
                    self.run_until(operation, &args, expires_at).await
                })
                .await
                .map_err(|_| V2Error::host("V2 operation deadline expired"))?
            } else {
                self.inject_device(&mut args);
                tokio::time::timeout_at(expires_at.into(), async {
                    self.run_until(operation, &args, expires_at).await
                })
                .await
                .map_err(|_| V2Error::host("V2 operation deadline expired"))?
            }
        } else {
            self.inject_device(&mut args);
            tokio::time::timeout_at(expires_at.into(), async {
                self.run_until(operation, &args, expires_at).await
            })
            .await
            .map_err(|_| V2Error::host("V2 operation deadline expired"))?
        }
    }

    async fn run_until(
        &self,
        operation: &str,
        args: &Value,
        expires_at: Instant,
    ) -> Result<Value, V2Error> {
        let encoded_args = args.to_string();
        if encoded_args.len() > MAX_REQUEST_BYTES {
            return Err(V2Error::host("V2 operation arguments exceed size limit"));
        }
        // Escape the arguments once per operation, not once per HTTP step;
        // upload/play arguments can carry large base64 payloads.
        let encoded_args = json_argument(&encoded_args);
        let mut call = format!("{GLOBAL}.start({}, {encoded_args})", json!(operation));
        let mut count = 0;
        loop {
            let worker = self.worker.clone();
            let at = expires_at.min(Instant::now() + self.limits.js);
            let raw = tokio::task::spawn_blocking(move || worker.eval_until(&call, Some(at)))
                .await
                .map_err(|e| V2Error::host(e.to_string()))?
                .map_err(V2Error::host)?;
            if raw.len() > MAX_STEP_BYTES {
                return Err(V2Error::host("V2 step exceeds size limit"));
            }
            let step = serde_json::from_str(&raw)
                .map_err(|e| V2Error::host(format!("invalid V2 step: {e}")))?;
            match step {
                Step::Result { data } => {
                    self.transport.finish(operation, args, count)?;
                    return Ok(Value::Object(data));
                }
                Step::Error { code, message } => {
                    self.transport.finish(operation, args, count)?;
                    return Err(V2Error::Plugin { code, message });
                }
                Step::Http { request, state } => {
                    self.persist_device_state(&state);
                    if count >= MAX_REQUESTS {
                        return Err(V2Error::host("V2 HTTP request count limit exceeded"));
                    }
                    let request = self.policy.validate(request)?;
                    capture_play_headers(&request);
                    let now = Instant::now();
                    let at = expires_at.min(now + self.limits.request);
                    if at <= now {
                        return Err(V2Error::host("V2 operation deadline expired"));
                    }
                    let response = tokio::time::timeout_at(
                        at.into(),
                        self.transport
                            .send(operation, args, count, request, at - now),
                    )
                    .await
                    .map_err(|_| V2Error::host("V2 HTTP request timed out"))??;
                    count += 1;
                    validate_status(response.status)?;
                    if response.wire_bytes() > MAX_RESPONSE_BYTES {
                        return Err(V2Error::host("V2 HTTP response exceeds size limit"));
                    }
                    let state_json = Value::Object(state).to_string();
                    let response_json =
                        serde_json::to_string(&response).expect("HTTP response is serializable");
                    if state_json.len().saturating_add(response_json.len()) > MAX_STEP_BYTES {
                        return Err(V2Error::host("V2 step exceeds size limit"));
                    }
                    call = format!(
                        "{GLOBAL}.resume({}, {})",
                        json_argument(&state_json),
                        json_argument(&response_json)
                    );
                }
                Step::Parallel { requests, state } => {
                    self.persist_device_state(&state);
                    let batch = requests.len();
                    if !(1..=8).contains(&batch) {
                        return Err(V2Error::host("V2 parallel request count is out of range"));
                    }
                    if count + batch > MAX_REQUESTS {
                        return Err(V2Error::host("V2 HTTP request count budget exceeded"));
                    }
                    let mut prepared = Vec::with_capacity(batch);
                    for request in requests {
                        let request = self.policy.validate(request)?;
                        capture_play_headers(&request);
                        prepared.push(request);
                    }
                    let now = Instant::now();
                    let at = expires_at.min(now + self.limits.request);
                    if at <= now {
                        return Err(V2Error::host("V2 operation deadline expired"));
                    }
                    let timeout = at - now;
                    let per_response_cap = (MAX_RESPONSE_BYTES / batch).max(1);
                    let mut handles = Vec::with_capacity(batch);
                    for (offset, request) in prepared.into_iter().enumerate() {
                        let transport = self.transport.clone();
                        let operation = operation.to_string();
                        let args = args.clone();
                        let index = count + offset;
                        handles.push(tokio::spawn(async move {
                            match tokio::time::timeout_at(
                                at.into(),
                                transport.send(&operation, &args, index, request, timeout),
                            )
                            .await
                            {
                                Ok(Ok(response)) => {
                                    if validate_status(response.status).is_err() {
                                        Ok(json!({"status": 0, "body": ""}))
                                    } else if response.wire_bytes() > per_response_cap {
                                        Err(V2Error::host("V2 HTTP response exceeds size limit"))
                                    } else {
                                        let mut row =
                                            json!({"status": response.status, "body": response.body});
                                        if let Some(encoded) = response.body_base64 {
                                            row["body_base64"] = Value::String(encoded);
                                        }
                                        if !response.headers.is_empty() {
                                            row["headers"] = serde_json::to_value(&response.headers)
                                                .unwrap_or(Value::Null);
                                        }
                                        Ok(row)
                                    }
                                }
                                Ok(Err(_)) | Err(_) => Ok(json!({"status": 0, "body": ""})),
                            }
                        }));
                    }
                    let mut responses = Vec::with_capacity(batch);
                    let mut total_bytes = 0usize;
                    for handle in handles {
                        let response = handle.await.map_err(|e| V2Error::host(e.to_string()))??;
                        let bytes = response
                            .get("body_base64")
                            .and_then(Value::as_str)
                            .map_or_else(
                                || {
                                    response
                                        .get("body")
                                        .and_then(Value::as_str)
                                        .map_or(0, str::len)
                                },
                                |encoded| (encoded.len() * 3) / 4,
                            );
                        total_bytes = total_bytes.saturating_add(bytes);
                        responses.push(response);
                    }
                    if total_bytes > MAX_RESPONSE_BYTES {
                        return Err(V2Error::host("V2 HTTP response exceeds size limit"));
                    }
                    count += batch;
                    let state_json = Value::Object(state).to_string();
                    let response_json = serde_json::to_string(&json!({"responses": responses}))
                        .expect("parallel responses are serializable");
                    if state_json.len().saturating_add(response_json.len()) > MAX_STEP_BYTES {
                        return Err(V2Error::host("V2 step exceeds size limit"));
                    }
                    call = format!(
                        "{GLOBAL}.resume({}, {})",
                        json_argument(&state_json),
                        json_argument(&response_json)
                    );
                }
            }
        }
    }
}

// Passing parsed JSON rather than an object literal preserves keys such as
// `__proto__` and prevents text received from HTTP being evaluated as code.
fn validate_ech_declaration(
    declaration: Option<&EchDeclaration>,
    policy: &V2HttpPolicy,
) -> Result<(HashSet<String>, bool), V2Error> {
    let Some(declaration) = declaration else {
        return Ok((HashSet::new(), true));
    };
    if !declaration.enabled {
        return Ok((HashSet::new(), true));
    }
    if declaration.domains.is_empty() || declaration.domains.len() > 16 {
        return Err(V2Error::host("invalid V2 manifest ech domains"));
    }
    let mut domains = HashSet::new();
    for raw in &declaration.domains {
        let domain = valid_domain(raw, "manifest ech")?;
        if !policy.host_allowed(&domain) {
            return Err(V2Error::host(
                "V2 manifest ech domain is not granted by the host policy",
            ));
        }
        domains.insert(domain);
    }
    Ok((domains, declaration.fallback))
}

fn json_argument(raw: &str) -> String {
    // Serialize the string once and wrap it in the JSON.parse call; `json!`
    // used to clone the whole raw payload into a temporary Value first.
    let escaped = serde_json::to_string(raw).unwrap_or_else(|_| "\"\"".to_string());
    let mut out = String::with_capacity(escaped.len() + 12);
    out.push_str("JSON.parse(");
    out.push_str(&escaped);
    out.push(')');
    out
}

fn item(data: &Value) -> Result<Item, V2Error> {
    let item = Item::from_json(data);
    if item.id.is_empty() {
        return Err(V2Error::host("invalid V2 item id"));
    }
    Ok(item)
}

fn page(data: &Value) -> Result<(&[Value], String), V2Error> {
    let invalid = || V2Error::host("invalid V2 page");
    let rows = data
        .get("items")
        .and_then(Value::as_array)
        .ok_or_else(invalid)?;
    let more = data
        .get("has_more")
        .and_then(Value::as_bool)
        .ok_or_else(invalid)?;
    let cursor = match data.get("next_cursor") {
        Some(Value::String(cursor)) => cursor.as_str(),
        None => "",
        _ => return Err(invalid()),
    };
    if more && cursor.is_empty() {
        return Err(invalid());
    }
    Ok((
        rows,
        if more {
            cursor.to_owned()
        } else {
            String::new()
        },
    ))
}

#[cfg(test)]
mod tests;
