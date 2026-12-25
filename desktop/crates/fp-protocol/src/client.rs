//! HTTP client for SourceProtocol v1, ported from
//! `shell/lib/core/gateway/gateway_client.dart`.
//!
//! It only understands the protocol envelope and the source's declared
//! endpoint templates; it never knows a specific source. Behavior kept from
//! the Dart client on purpose:
//!
//! - GETs retry up to three times on transport failures, writes never retry.
//! - A non-JSON body or an empty 200 is an error, not an empty payload.
//! - `source-relative` image fields (`/v1/...`) become absolute URLs.
//! - Credentials are attached per source and can be snapshotted/restored.

use std::collections::{BTreeMap, HashMap};
use std::sync::RwLock;
use std::time::Duration;

use percent_encoding::{percent_decode_str, utf8_percent_encode, AsciiSet, NON_ALPHANUMERIC};
use reqwest::header::{HeaderName, HeaderValue, ACCEPT, ACCEPT_ENCODING, AUTHORIZATION, COOKIE};
use reqwest::redirect::{Action, Attempt, Policy};
use reqwest::{Client, Method as HttpMethod};
use serde_json::Value;
use url::Url;

const MAX_RESPONSE_BYTES: usize = 8 * 1024 * 1024;
const MAX_REDIRECTS: usize = 5;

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
    let same_host = previous
        .host_str()
        .zip(next.host_str())
        .is_some_and(|(left, right)| left.eq_ignore_ascii_case(right));
    if !same_host || (previous.scheme() == "https" && next.scheme() == "http") {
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

fn protocol_error(code: i64, message: impl Into<String>) -> GatewayError {
    SpError::new(code, message, "").into()
}

use crate::model::{
    error_code, AccountUser, ApiEnvelope, CalendarResult, CommentPage, DanmakuPage, EpisodePage,
    FilterGroup, HomeTab, Item, ItemPage, ItemStats, JsonMap, LoginQr, LoginStatus, MediaPlan,
    PlayRequest, RankMeta, SmsLoginSession, SourceManifest, SpError, SuggestResult, UIManifest,
};

/// Dart's `Uri.encodeComponent` leaves RFC 3986 unreserved characters plus
/// `!*'()` alone.
const COMPONENT: &AsciiSet = &NON_ALPHANUMERIC
    .remove(b'-')
    .remove(b'_')
    .remove(b'.')
    .remove(b'!')
    .remove(b'~')
    .remove(b'*')
    .remove(b'\'')
    .remove(b'(')
    .remove(b')');

fn encode_component(value: &str) -> String {
    utf8_percent_encode(value, COMPONENT).to_string()
}

fn decode_component(value: &str) -> String {
    percent_decode_str(value).decode_utf8_lossy().into_owned()
}

#[derive(Debug, thiserror::Error)]
pub enum GatewayError {
    #[error(transparent)]
    Protocol(#[from] SpError),
    #[error(transparent)]
    Http(#[from] reqwest::Error),
    #[error(transparent)]
    Url(#[from] url::ParseError),
}

impl GatewayError {
    /// The protocol error code, when the gateway answered with a protocol
    /// error (or the HTTP status mapped to one).
    pub fn code(&self) -> Option<i64> {
        match self {
            Self::Protocol(error) => Some(error.code),
            _ => None,
        }
    }
}

#[derive(Clone, Copy)]
enum Verb {
    Get,
    Post,
}

impl Verb {
    fn http(self) -> HttpMethod {
        match self {
            Self::Get => HttpMethod::GET,
            Self::Post => HttpMethod::POST,
        }
    }
}

/// HTTP client for SourceProtocol v1.
pub struct GatewayClient {
    base: Url,
    client_id: String,
    timeout: Duration,
    http: Client,
    /// source id -> logical action -> path template.
    routes: RwLock<HashMap<String, BTreeMap<String, String>>>,
    /// source id -> login credentials returned by /auth/login.
    credentials: RwLock<HashMap<String, BTreeMap<String, String>>>,
}

impl GatewayClient {
    pub fn new(
        base_url: impl AsRef<str>,
        client_id: impl Into<String>,
    ) -> Result<Self, GatewayError> {
        let base = Url::parse(base_url.as_ref())?;
        if !matches!(base.scheme(), "http" | "https")
            || !base.has_host()
            || !base.username().is_empty()
            || base.password().is_some()
        {
            return Err(protocol_error(
                error_code::BAD_REQUEST,
                "网关地址必须是有效的 HTTP(S) 地址",
            ));
        }
        let client_id = client_id.into();
        if client_id.len() > 128
            || HeaderValue::from_str(&client_id).is_err()
            || client_id.chars().any(|ch| ch.is_control())
        {
            return Err(protocol_error(error_code::BAD_REQUEST, "无效的客户端标识"));
        }
        let http = Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .redirect(Policy::custom(redirect_action))
            .build()?;
        Ok(Self {
            base,
            client_id,
            timeout: Duration::from_secs(15),
            http,
            routes: RwLock::new(HashMap::new()),
            credentials: RwLock::new(HashMap::new()),
        })
    }

    pub fn with_timeout(mut self, timeout: Duration) -> Self {
        self.timeout = timeout;
        self
    }

    pub fn base(&self) -> &Url {
        &self.base
    }

    pub fn set_routes(&self, source_id: &str, routes: Option<BTreeMap<String, String>>) {
        let mut guard = self.routes.write().expect("routes lock");
        match routes {
            Some(routes) if !routes.is_empty() => {
                guard.insert(source_id.to_string(), routes);
            }
            _ => {
                guard.remove(source_id);
            }
        }
    }

    pub fn set_credentials(&self, source_id: &str, credentials: BTreeMap<String, String>) {
        let mut guard = self.credentials.write().expect("credentials lock");
        if credentials.is_empty() {
            guard.remove(source_id);
        } else {
            guard.insert(source_id.to_string(), credentials);
        }
    }

    pub fn clear_credentials(&self, source_id: &str) {
        self.credentials
            .write()
            .expect("credentials lock")
            .remove(source_id);
    }

    /// Snapshot for a client that replaces this one (source switch): without
    /// it the new client starts logged out.
    pub fn credentials_snapshot(&self) -> HashMap<String, BTreeMap<String, String>> {
        self.credentials.read().expect("credentials lock").clone()
    }

    pub fn restore_credentials(&self, saved: HashMap<String, BTreeMap<String, String>>) {
        let mut guard = self.credentials.write().expect("credentials lock");
        for (source_id, credentials) in saved {
            if !credentials.is_empty() {
                guard.insert(source_id, credentials);
            }
        }
    }

    // ---- endpoints -------------------------------------------------------

    pub async fn meta(&self) -> Result<JsonMap, GatewayError> {
        self.get("/v1/meta", &[], None, None).await
    }

    pub async fn sources(&self) -> Result<Vec<SourceManifest>, GatewayError> {
        // The address may be a path-prefixed gateway (`https://host/app`) or
        // itself a source-list endpoint (`https://host/v1/xxx/sources.php`).
        // Try the default route under the configured base first, then fall
        // back to requesting the typed address directly.
        let path = self.base.path();
        let has_path = !path.is_empty() && path != "/";
        let data = if !has_path {
            self.get("/v1/sources", &[], None, None).await?
        } else {
            match self.get("/v1/sources", &[], None, None).await {
                Ok(data) if !list_objects(data.get("sources")).is_empty() => data,
                _ => {
                    self.send(Verb::Get, self.base.clone(), None, None, None, None)
                        .await?
                }
            }
        };
        Ok(list_objects(data.get("sources"))
            .iter()
            .map(SourceManifest::from_json)
            .collect())
    }

    pub async fn ui_json(
        &self,
        source_id: &str,
        client_pages: &[&str],
    ) -> Result<JsonMap, GatewayError> {
        let path = format!("/v1/{}/ui", encode_component(source_id));
        let pages = client_pages.join(",");
        self.get(
            &path,
            &[],
            Some(&[("X-Client-Pages", pages.as_str())]),
            None,
        )
        .await
    }

    pub async fn ui(
        &self,
        source_id: &str,
        client_pages: &[&str],
    ) -> Result<UIManifest, GatewayError> {
        let data = self.ui_json(source_id, client_pages).await?;
        Ok(UIManifest::from_json(&Value::Object(data)))
    }

    pub async fn search(
        &self,
        source_id: &str,
        query: &str,
        cursor: Option<&str>,
        limit: i64,
        tab_type: i64,
    ) -> Result<ItemPage, GatewayError> {
        let mut params = vec![("q", query.to_string())];
        push_non_empty(&mut params, "cursor", cursor);
        if tab_type > 0 {
            params.push(("tab_type", tab_type.to_string()));
        }
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}/search", encode_component(source_id));
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn detail(&self, source_id: &str, item_id: &str) -> Result<Item, GatewayError> {
        let path = format!(
            "/v1/{}/detail/{}",
            encode_component(source_id),
            encode_component(item_id)
        );
        Ok(Item::from_json(&Value::Object(
            self.get(&path, &[], None, None).await?,
        )))
    }

    pub async fn episodes(
        &self,
        source_id: &str,
        item_id: &str,
        cursor: Option<&str>,
    ) -> Result<EpisodePage, GatewayError> {
        let path = format!(
            "/v1/{}/episodes/{}",
            encode_component(source_id),
            encode_component(item_id)
        );
        let mut params = Vec::new();
        push_non_empty(&mut params, "cursor", cursor);
        Ok(EpisodePage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn play(
        &self,
        source_id: &str,
        request: &PlayRequest,
    ) -> Result<MediaPlan, GatewayError> {
        let path = format!("/v1/{}/play", encode_component(source_id));
        let data = self.post(&path, request.to_json(), None).await?;
        Ok(MediaPlan::from_json(&Value::Object(data)))
    }

    pub async fn feed(
        &self,
        source_id: &str,
        channel: Option<&str>,
        cursor: Option<&str>,
        limit: i64,
        refresh: bool,
    ) -> Result<ItemPage, GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "channel", channel);
        push_non_empty(&mut params, "cursor", cursor);
        if refresh {
            params.push(("refresh", "1".to_string()));
        }
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}/feed", encode_component(source_id));
        // Feed pages are prefetched in the background and may wait for an
        // in-flight page build; give them time to land instead of failing and
        // re-requesting the same slow cell.
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, Some(Duration::from_secs(26)))
                .await?,
        )))
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn rank(
        &self,
        source_id: &str,
        kind: Option<&str>,
        sub: Option<&str>,
        panel: Option<&str>,
        time: Option<&str>,
        filter: Option<&str>,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "type", kind);
        push_non_empty(&mut params, "filter", filter);
        push_non_empty(&mut params, "sub", sub);
        push_non_empty(&mut params, "panel", panel);
        push_non_empty(&mut params, "time", time);
        push_non_empty(&mut params, "cursor", cursor);
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}/rank", encode_component(source_id));
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn prefetch_feed(
        &self,
        source_id: &str,
        channel: Option<&str>,
    ) -> Result<(), GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "channel", channel);
        let path = format!("/v1/{}/prefetch", encode_component(source_id));
        self.get(&path, &params, None, None).await?;
        Ok(())
    }

    pub async fn rank_meta(
        &self,
        source_id: &str,
        kind: Option<&str>,
        sub: Option<&str>,
    ) -> Result<RankMeta, GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "type", kind);
        push_non_empty(&mut params, "sub", sub);
        let path = format!("/v1/{}/rank/meta", encode_component(source_id));
        Ok(RankMeta::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn new_items(
        &self,
        source_id: &str,
        gender: Option<&str>,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "gender", gender);
        push_non_empty(&mut params, "cursor", cursor);
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}/new", encode_component(source_id));
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn calendar(
        &self,
        source_id: &str,
        date: Option<&str>,
        cursor: Option<&str>,
    ) -> Result<CalendarResult, GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "date", date);
        push_non_empty(&mut params, "cursor", cursor);
        let path = format!("/v1/{}/calendar", encode_component(source_id));
        Ok(CalendarResult::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    /// Category listing with the full filter selection. `filters` is keyed by
    /// the selector group id returned by [`Self::category_meta`] (for example
    /// `genre`, `content_type`, `update_status` or `category_dim_art_style`);
    /// multi-select values are comma joined. Legacy aliases (`theme`, `role`,
    /// `epoch`, `online`) and their canonical `category_dim_*`/`online_time`
    /// names are kept in sync for older gateways.
    pub async fn category(
        &self,
        source_id: &str,
        tag: Option<&str>,
        filters: &BTreeMap<String, String>,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        let normalized = normalize_category_filters(filters);
        let mut params: Vec<(&str, String)> = Vec::new();
        push_non_empty(&mut params, "tag", tag);
        for (key, value) in &normalized {
            if key == "tag" && tag.is_some_and(|tag| !tag.is_empty()) {
                continue;
            }
            params.push((key.as_str(), value.clone()));
        }
        push_non_empty(&mut params, "cursor", cursor);
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}/category", encode_component(source_id));
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    /// Category selector panels. The current selection (notably `genre` and
    /// `content_type`) is forwarded alongside the legacy `type` tag so the
    /// gateway can return the matching panel for the active genre.
    pub async fn category_meta(
        &self,
        source_id: &str,
        tag: Option<&str>,
        filters: &BTreeMap<String, String>,
    ) -> Result<Vec<FilterGroup>, GatewayError> {
        let path = format!("/v1/{}/category/meta", encode_component(source_id));
        let normalized = normalize_category_filters(filters);
        let mut params: Vec<(&str, String)> = Vec::new();
        let tag = tag.filter(|tag| !tag.is_empty());
        push_non_empty(&mut params, "type", tag);
        push_non_empty(&mut params, "tag", tag);
        for (key, value) in &normalized {
            if key == "tag" && tag.is_some() {
                continue;
            }
            params.push((key.as_str(), value.clone()));
        }
        if !normalized.contains_key("genre") {
            if let Some(genre) = tag {
                params.push(("genre", genre.to_string()));
            }
        }
        params.push(("scene", category_scene(&normalized, tag).to_string()));
        let data = self.get(&path, &params, None, None).await?;
        Ok(list_objects(data.get("groups"))
            .iter()
            .map(FilterGroup::from_json)
            .collect())
    }

    pub async fn tabs(&self, source_id: &str) -> Result<Vec<HomeTab>, GatewayError> {
        let path = format!("/v1/{}/tabs", encode_component(source_id));
        let data = self.get(&path, &[], None, None).await?;
        Ok(list_objects(data.get("tabs"))
            .iter()
            .map(HomeTab::from_json)
            .collect())
    }

    pub async fn suggest(
        &self,
        source_id: &str,
        query: &str,
        limit: i64,
    ) -> Result<SuggestResult, GatewayError> {
        let params = vec![("q", query.to_string()), ("limit", limit.to_string())];
        let path = format!("/v1/{}/suggest", encode_component(source_id));
        Ok(SuggestResult::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn stats(
        &self,
        source_id: &str,
        item_ids: &[&str],
        vid: Option<&str>,
    ) -> Result<BTreeMap<String, ItemStats>, GatewayError> {
        let mut params = vec![("ids", item_ids.join(","))];
        push_non_empty(&mut params, "vid", vid);
        let path = format!("/v1/{}/stats", encode_component(source_id));
        let data = self.get(&path, &params, None, None).await?;
        Ok(crate::model::map_or(data.get("stats"))
            .into_iter()
            .filter_map(|(key, value)| ItemStats::from_json(Some(&value)).map(|stats| (key, stats)))
            .collect())
    }

    pub async fn danmaku(
        &self,
        source_id: &str,
        item_id: &str,
        episode_id: &str,
        duration_sec: i64,
        offset_sec: i64,
    ) -> Result<DanmakuPage, GatewayError> {
        let mut params = vec![
            ("item_id", item_id.to_string()),
            ("episode_id", episode_id.to_string()),
        ];
        if duration_sec > 0 {
            params.push(("duration", duration_sec.to_string()));
        }
        if offset_sec > 0 {
            params.push(("offset", offset_sec.to_string()));
        }
        let path = format!("/v1/{}/danmaku", encode_component(source_id));
        Ok(DanmakuPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn send_danmaku(
        &self,
        source_id: &str,
        item_id: &str,
        episode_id: &str,
        text: &str,
        offset_sec: i64,
    ) -> Result<String, GatewayError> {
        let body = serde_json::json!({
            "item_id": item_id,
            "episode_id": episode_id,
            "kind": "danmaku",
            "text": text,
            "offset_sec": offset_sec,
        });
        let path = format!("/v1/{}/danmaku", encode_component(source_id));
        let data = self.post(&path, body, None).await?;
        Ok(crate::model::str_or(data.get("id")))
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn replies(
        &self,
        source_id: &str,
        item_id: &str,
        episode_id: Option<&str>,
        kind: &str,
        comment_id: &str,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<CommentPage, GatewayError> {
        let mut params = vec![("item_id", item_id.to_string())];
        push_non_empty(&mut params, "episode_id", episode_id);
        params.push(("kind", kind.to_string()));
        push_non_empty(&mut params, "cursor", cursor);
        params.push(("limit", limit.to_string()));
        let path = format!(
            "/v1/{}/comments/{}/replies",
            encode_component(source_id),
            encode_component(comment_id)
        );
        Ok(CommentPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn comments(
        &self,
        source_id: &str,
        item_id: &str,
        episode_id: Option<&str>,
        kind: &str,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<CommentPage, GatewayError> {
        let mut params = vec![("item_id", item_id.to_string())];
        push_non_empty(&mut params, "episode_id", episode_id);
        params.push(("kind", kind.to_string()));
        push_non_empty(&mut params, "cursor", cursor);
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}/comments", encode_component(source_id));
        Ok(CommentPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn add_comment(
        &self,
        source_id: &str,
        item_id: &str,
        episode_id: Option<&str>,
        kind: &str,
        text: &str,
        offset_sec: i64,
    ) -> Result<String, GatewayError> {
        let mut body = JsonMap::new();
        body.insert("item_id".into(), Value::String(item_id.to_string()));
        if let Some(episode_id) = episode_id.filter(|v| !v.is_empty()) {
            body.insert("episode_id".into(), Value::String(episode_id.to_string()));
        }
        body.insert("kind".into(), Value::String(kind.to_string()));
        body.insert("text".into(), Value::String(text.to_string()));
        body.insert("offset_sec".into(), Value::from(offset_sec));
        let path = format!("/v1/{}/comments", encode_component(source_id));
        let data = self.post(&path, Value::Object(body), None).await?;
        Ok(crate::model::str_or(data.get("id")))
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn reply_comment(
        &self,
        source_id: &str,
        item_id: &str,
        comment_id: &str,
        episode_id: Option<&str>,
        kind: &str,
        text: &str,
        offset_sec: i64,
    ) -> Result<String, GatewayError> {
        let mut body = JsonMap::new();
        body.insert("item_id".into(), Value::String(item_id.to_string()));
        if let Some(episode_id) = episode_id.filter(|v| !v.is_empty()) {
            body.insert("episode_id".into(), Value::String(episode_id.to_string()));
        }
        body.insert("kind".into(), Value::String(kind.to_string()));
        body.insert("text".into(), Value::String(text.to_string()));
        body.insert("offset_sec".into(), Value::from(offset_sec));
        let path = format!(
            "/v1/{}/comments/{}/reply",
            encode_component(source_id),
            encode_component(comment_id)
        );
        let data = self.post(&path, Value::Object(body), None).await?;
        Ok(crate::model::str_or(data.get("id")))
    }

    pub async fn delete_comment(
        &self,
        source_id: &str,
        comment_id: &str,
        kind: &str,
    ) -> Result<(), GatewayError> {
        let path = format!(
            "/v1/{}/comments/{}/delete",
            encode_component(source_id),
            encode_component(comment_id)
        );
        self.post(&path, serde_json::json!({ "kind": kind }), None)
            .await?;
        Ok(())
    }

    pub async fn like_comment(
        &self,
        source_id: &str,
        comment_id: &str,
        kind: &str,
        liked: bool,
        item_id: Option<&str>,
        episode_id: Option<&str>,
    ) -> Result<(), GatewayError> {
        let mut body = JsonMap::new();
        body.insert("kind".into(), Value::String(kind.to_string()));
        body.insert("liked".into(), Value::Bool(liked));
        if let Some(item_id) = item_id.filter(|v| !v.is_empty()) {
            body.insert("item_id".into(), Value::String(item_id.to_string()));
        }
        if let Some(episode_id) = episode_id.filter(|v| !v.is_empty()) {
            body.insert("episode_id".into(), Value::String(episode_id.to_string()));
        }
        let path = format!(
            "/v1/{}/comments/{}/like",
            encode_component(source_id),
            encode_component(comment_id)
        );
        self.post(&path, Value::Object(body), None).await?;
        Ok(())
    }

    pub async fn emoticons(&self, source_id: &str) -> Result<Vec<JsonMap>, GatewayError> {
        let path = format!("/v1/{}/emoticons", encode_component(source_id));
        let data = self.get(&path, &[], None, None).await?;
        Ok(list_maps(data.get("info_list")))
    }

    pub async fn delete_reservations(
        &self,
        source_id: &str,
        item_ids: &[&str],
        online: bool,
    ) -> Result<(), GatewayError> {
        let path = format!("/v1/{}/reservations/delete", encode_component(source_id));
        self.post(
            &path,
            serde_json::json!({ "item_ids": item_ids, "online": online }),
            None,
        )
        .await?;
        Ok(())
    }

    pub async fn set_like(
        &self,
        source_id: &str,
        item_id: &str,
        liked: bool,
        episode_id: Option<&str>,
    ) -> Result<(), GatewayError> {
        let mut body = JsonMap::new();
        body.insert("item_id".into(), Value::String(item_id.to_string()));
        if let Some(episode_id) = episode_id.filter(|v| !v.is_empty()) {
            body.insert("episode_id".into(), Value::String(episode_id.to_string()));
        }
        body.insert("liked".into(), Value::Bool(liked));
        let path = format!("/v1/{}/like", encode_component(source_id));
        self.post(&path, Value::Object(body), None).await?;
        Ok(())
    }

    pub async fn set_favorite(
        &self,
        source_id: &str,
        item_id: &str,
        favorite: bool,
    ) -> Result<(), GatewayError> {
        let path = format!("/v1/{}/favorite", encode_component(source_id));
        self.post(
            &path,
            serde_json::json!({ "item_id": item_id, "favorite": favorite }),
            None,
        )
        .await?;
        Ok(())
    }

    pub async fn set_follow(
        &self,
        source_id: &str,
        item_id: &str,
        followed: bool,
    ) -> Result<(), GatewayError> {
        let path = format!("/v1/{}/follow", encode_component(source_id));
        self.post(
            &path,
            serde_json::json!({ "item_id": item_id, "followed": followed }),
            None,
        )
        .await?;
        Ok(())
    }

    pub async fn set_reservation(
        &self,
        source_id: &str,
        item_id: &str,
        reserve: bool,
    ) -> Result<(), GatewayError> {
        let path = format!("/v1/{}/subscribe", encode_component(source_id));
        self.post(
            &path,
            serde_json::json!({ "item_id": item_id, "reserve": reserve }),
            None,
        )
        .await?;
        Ok(())
    }

    pub async fn login_qr_code(&self, source_id: &str) -> Result<LoginQr, GatewayError> {
        let path = format!("/v1/{}/auth/qrcode", encode_component(source_id));
        Ok(LoginQr::from_json(&Value::Object(
            self.get(&path, &[], None, None).await?,
        )))
    }

    pub async fn login_qr_status(
        &self,
        source_id: &str,
        token: &str,
    ) -> Result<LoginStatus, GatewayError> {
        let path = format!("/v1/{}/auth/qrcode/status", encode_component(source_id));
        let params = vec![("token", token.to_string())];
        Ok(LoginStatus::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn sms_login_status(
        &self,
        source_id: &str,
        session_id: &str,
    ) -> Result<LoginStatus, GatewayError> {
        let path = format!("/v1/{}/auth/sms/status", encode_component(source_id));
        let params = vec![("session_id", session_id.to_string())];
        Ok(LoginStatus::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    /// Creates the browser-hosted SMS login session. The gateway performs the
    /// phone/code/slider steps on its own page and keeps the upstream cookie.
    pub async fn create_sms_login(
        &self,
        source_id: &str,
        return_url: Option<&str>,
        state: Option<&str>,
    ) -> Result<SmsLoginSession, GatewayError> {
        let path = format!("/v1/{}/auth/sms/send", encode_component(source_id));
        let mut body = serde_json::Map::new();
        if let Some(return_url) = return_url.filter(|value| !value.is_empty()) {
            body.insert(
                "return_url".to_string(),
                Value::String(return_url.to_string()),
            );
        }
        if let Some(state) = state.filter(|value| !value.is_empty()) {
            body.insert("state".to_string(), Value::String(state.to_string()));
        }
        let data = self.post(&path, Value::Object(body), None).await?;
        Ok(SmsLoginSession::from_json(&Value::Object(data)))
    }

    pub async fn account(&self, source_id: &str) -> Result<AccountUser, GatewayError> {
        let path = format!("/v1/{}/auth/me", encode_component(source_id));
        Ok(AccountUser::from_json(&Value::Object(
            self.get(&path, &[], None, None).await?,
        )))
    }

    pub async fn logout(&self, source_id: &str) -> Result<(), GatewayError> {
        let path = format!("/v1/{}/auth/logout", encode_component(source_id));
        self.post(&path, Value::Object(JsonMap::new()), None)
            .await?;
        Ok(())
    }

    pub async fn login(
        &self,
        source_id: &str,
        method: &str,
        fields: &BTreeMap<String, String>,
    ) -> Result<JsonMap, GatewayError> {
        let path = format!("/v1/{}/auth/login", encode_component(source_id));
        self.post(
            &path,
            serde_json::json!({ "method": method, "fields": fields }),
            None,
        )
        .await
    }

    pub async fn send_sms_code(
        &self,
        source_id: &str,
        mobile: &str,
    ) -> Result<JsonMap, GatewayError> {
        let path = format!("/v1/{}/auth/sms/send", encode_component(source_id));
        self.post(&path, serde_json::json!({ "mobile": mobile }), None)
            .await
    }

    pub async fn sms_login(
        &self,
        source_id: &str,
        mobile: &str,
        code: &str,
    ) -> Result<AccountUser, GatewayError> {
        let path = format!("/v1/{}/auth/sms/login", encode_component(source_id));
        let mut data = self
            .post(
                &path,
                serde_json::json!({ "mobile": mobile, "code": code }),
                None,
            )
            .await?;
        data.insert("logged_in".into(), Value::Bool(true));
        Ok(AccountUser::from_json(&Value::Object(data)))
    }

    pub async fn favorites(
        &self,
        source_id: &str,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        self.paged_items("/favorites", source_id, cursor, limit, &[])
            .await
    }

    pub async fn history(
        &self,
        source_id: &str,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        self.paged_items("/history", source_id, cursor, limit, &[])
            .await
    }

    pub async fn follows(
        &self,
        source_id: &str,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        self.paged_items("/follows", source_id, cursor, limit, &[])
            .await
    }

    pub async fn reservations(
        &self,
        source_id: &str,
        cursor: Option<&str>,
        limit: i64,
        online: Option<bool>,
    ) -> Result<ItemPage, GatewayError> {
        let mut extra = Vec::new();
        if let Some(online) = online {
            extra.push((
                "state",
                if online { "online" } else { "offline" }.to_string(),
            ));
        }
        self.paged_items("/reservations", source_id, cursor, limit, &extra)
            .await
    }

    pub async fn likes(
        &self,
        source_id: &str,
        cursor: Option<&str>,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        self.paged_items("/likes", source_id, cursor, limit, &[])
            .await
    }

    pub async fn album(
        &self,
        source_id: &str,
        item_id: &str,
        album_id: Option<&str>,
    ) -> Result<ItemPage, GatewayError> {
        let path = format!(
            "/v1/{}/album/{}",
            encode_component(source_id),
            encode_component(item_id)
        );
        let mut params = Vec::new();
        push_non_empty(&mut params, "album_id", album_id);
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn related(
        &self,
        source_id: &str,
        item_id: &str,
        scene: &str,
        from: &str,
        limit: i64,
    ) -> Result<ItemPage, GatewayError> {
        let path = format!("/v1/{}/plan", encode_component(source_id));
        let params = vec![
            ("item_id", item_id.to_string()),
            ("scene", scene.to_string()),
            ("from", from.to_string()),
            ("limit", limit.to_string()),
        ];
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    pub async fn progress(&self, source_id: &str, item_id: &str) -> Result<JsonMap, GatewayError> {
        let path = format!("/v1/{}/progress", encode_component(source_id));
        let params = vec![("item_id", item_id.to_string())];
        self.get(&path, &params, None, None).await
    }

    pub async fn save_progress(
        &self,
        source_id: &str,
        item_id: &str,
        episode_id: &str,
        index: i64,
        position_sec: i64,
        duration_sec: i64,
    ) -> Result<(), GatewayError> {
        let path = format!("/v1/{}/progress", encode_component(source_id));
        self.post(
            &path,
            serde_json::json!({
                "item_id": item_id,
                "episode_id": episode_id,
                "index": index,
                "position_sec": position_sec,
                "duration_sec": duration_sec,
            }),
            None,
        )
        .await?;
        Ok(())
    }

    pub async fn share_link(
        &self,
        source_id: &str,
        item_id: Option<&str>,
        episode_id: Option<&str>,
    ) -> Result<String, GatewayError> {
        let path = format!("/v1/{}/share", encode_component(source_id));
        let body = serde_json::json!({
            "item_id": item_id.unwrap_or(""),
            "episode_id": episode_id.unwrap_or(""),
        });
        let data = self.post(&path, body, None).await?;
        Ok(crate::model::str_or(data.get("url")))
    }

    pub async fn endpoints(&self, source_id: &str) -> Result<Vec<JsonMap>, GatewayError> {
        let path = format!("/v1/{}/endpoints", encode_component(source_id));
        let data = self.get(&path, &[], None, None).await?;
        Ok(list_maps(data.get("endpoints")))
    }

    /// Shared shape for the account list endpoints.
    async fn paged_items(
        &self,
        suffix: &str,
        source_id: &str,
        cursor: Option<&str>,
        limit: i64,
        extra: &[(&str, String)],
    ) -> Result<ItemPage, GatewayError> {
        let mut params = Vec::new();
        push_non_empty(&mut params, "cursor", cursor);
        params.extend(extra.iter().cloned());
        params.push(("limit", limit.to_string()));
        let path = format!("/v1/{}{}", encode_component(source_id), suffix);
        Ok(ItemPage::from_json(&Value::Object(
            self.get(&path, &params, None, None).await?,
        )))
    }

    // ---- transport -------------------------------------------------------

    async fn get(
        &self,
        path: &str,
        query: &[(&str, String)],
        headers: Option<&[(&str, &str)]>,
        timeout: Option<Duration>,
    ) -> Result<JsonMap, GatewayError> {
        self.request(Verb::Get, path, query, headers, None, timeout)
            .await
    }

    async fn post(
        &self,
        path: &str,
        body: Value,
        headers: Option<&[(&str, &str)]>,
    ) -> Result<JsonMap, GatewayError> {
        self.request(Verb::Post, path, &[], headers, Some(body), None)
            .await
    }

    async fn request(
        &self,
        verb: Verb,
        path: &str,
        query: &[(&str, String)],
        headers: Option<&[(&str, &str)]>,
        body: Option<Value>,
        timeout: Option<Duration>,
    ) -> Result<JsonMap, GatewayError> {
        // Read the source id before route mapping: the final path may be a
        // source-defined URL that no longer contains /v1/<sid>/.
        let source_id = source_id_from_path(path);
        let mapped = self.map_route(path);
        let url = self.resolve(&mapped, query)?;
        self.send(verb, url, source_id.as_deref(), headers, body, timeout)
            .await
    }

    /// One request, retried for reads when the connection itself fails.
    async fn send(
        &self,
        verb: Verb,
        url: Url,
        source_id: Option<&str>,
        headers: Option<&[(&str, &str)]>,
        body: Option<Value>,
        timeout: Option<Duration>,
    ) -> Result<JsonMap, GatewayError> {
        let attempts = match verb {
            Verb::Get => 3,
            Verb::Post => 1,
        };
        let mut attempt = 0;
        loop {
            match self
                .send_once(verb, url.clone(), source_id, headers, body.clone(), timeout)
                .await
            {
                Ok(data) => return Ok(data),
                Err(error) => {
                    if attempt + 1 >= attempts || !is_transient(&error) {
                        return Err(error);
                    }
                    attempt += 1;
                    tokio::time::sleep(Duration::from_millis(200 * attempt as u64)).await;
                }
            }
        }
    }

    async fn send_once(
        &self,
        verb: Verb,
        url: Url,
        source_id: Option<&str>,
        headers: Option<&[(&str, &str)]>,
        body: Option<Value>,
        timeout: Option<Duration>,
    ) -> Result<JsonMap, GatewayError> {
        let started = std::time::Instant::now();
        let mut request = self
            .http
            .request(verb.http(), url.clone())
            .timeout(timeout.unwrap_or(self.timeout))
            .header(ACCEPT, "application/json")
            .header(ACCEPT_ENCODING, "identity")
            .header("X-Client-Id", &self.client_id)
            .header("X-Source-Protocol", "1");

        request =
            self.attach_credentials(request, source_id, url.origin() == self.base.origin())?;
        if let Some(headers) = headers {
            for (name, value) in headers {
                request = request.header(*name, *value);
            }
        }
        if let Some(body) = body {
            request = request.json(&body);
        }

        let mut response = request
            .send()
            .await
            .map_err(|error| GatewayError::Http(error.without_url()))?;
        let status = response.status().as_u16();
        if response
            .content_length()
            .is_some_and(|length| length > MAX_RESPONSE_BYTES as u64)
        {
            return Err(protocol_error(error_code::UPSTREAM_FAILED, "网关响应过大"));
        }
        let mut bytes = Vec::new();
        while let Some(chunk) = response
            .chunk()
            .await
            .map_err(|error| GatewayError::Http(error.without_url()))?
        {
            if chunk.len() > MAX_RESPONSE_BYTES - bytes.len() {
                return Err(protocol_error(error_code::UPSTREAM_FAILED, "网关响应过大"));
            }
            bytes.extend_from_slice(&chunk);
        }

        let result = self.decode(status, &bytes);
        log::debug!(
            "gw {} {} status={} {}ms",
            match verb {
                Verb::Get => "GET",
                Verb::Post => "POST",
            },
            url.path(),
            status,
            started.elapsed().as_millis()
        );
        result
    }

    fn decode(&self, status: u16, bytes: &[u8]) -> Result<JsonMap, GatewayError> {
        let text = String::from_utf8_lossy(bytes);
        let value: Option<Value> = if text.trim().is_empty() {
            None
        } else {
            match serde_json::from_str(&text) {
                Ok(value) => Some(value),
                Err(_) => {
                    // A plain web page or an nginx error page landed here.
                    let message = if status >= 400 {
                        format!("地址返回 HTTP {status}，不是接口数据")
                    } else {
                        "地址返回的不是接口数据".to_string()
                    };
                    return Err(SpError::new(status_to_code(status), message, "").into());
                }
            }
        };

        if value.is_none() && status == 200 {
            // A proxy or a restarting gateway can answer 200 with nothing;
            // treating that as a valid empty payload once blanked the stored
            // UI manifest.
            return Err(SpError::new(status_to_code(status), "地址返回了空响应", "").into());
        }

        // Inspect the envelope without copying the body: a feed page is
        // hundreds of kilobytes and cloning it here used to cost as much as
        // decoding it.
        let envelope = value
            .as_ref()
            .map(ApiEnvelope::from_json_meta)
            .unwrap_or_default();
        let has_data = value
            .as_ref()
            .and_then(|value| value.get("data"))
            .is_some_and(Value::is_object);
        if !envelope.ok() {
            let code = if envelope.code == 0 {
                status_to_code(status)
            } else {
                envelope.code
            };
            let message = if envelope.message.is_empty() {
                format!("地址返回 HTTP {status}")
            } else {
                envelope.message
            };
            return Err(SpError::new(code, message, envelope.trace_id).into());
        }
        if status >= 400 {
            return Err(SpError::new(
                status_to_code(status),
                format!("地址返回 HTTP {status}"),
                "",
            )
            .into());
        }

        let mut data = match value {
            Some(Value::Object(map)) => map,
            _ => JsonMap::new(),
        };
        // A well-formed envelope carries the payload under `data`; otherwise
        // the body itself is the payload. Move it out instead of cloning.
        if has_data {
            if let Some(Value::Object(inner)) = data.remove("data") {
                data = inner;
            }
        }
        let mut data = Value::Object(data);
        self.abs_images(&mut data);
        Ok(match data {
            Value::Object(map) => map,
            _ => JsonMap::new(),
        })
    }

    fn attach_credentials(
        &self,
        mut request: reqwest::RequestBuilder,
        source_id: Option<&str>,
        same_origin: bool,
    ) -> Result<reqwest::RequestBuilder, GatewayError> {
        if !same_origin {
            return Ok(request);
        }
        let Some(source_id) = source_id else {
            return Ok(request);
        };
        let credentials = self
            .credentials
            .read()
            .expect("credentials lock")
            .get(source_id)
            .cloned();
        let Some(credentials) = credentials else {
            return Ok(request);
        };

        let authorization = credentials
            .get("authorization")
            .cloned()
            .unwrap_or_default();
        if !authorization.is_empty() {
            request = request.header(AUTHORIZATION, header_value(&authorization)?);
        } else {
            let token = credentials.get("token").cloned().unwrap_or_default();
            if !token.is_empty() {
                let header = credentials
                    .get("header")
                    .map(|value| value.trim().to_string())
                    .unwrap_or_default();
                let prefix = credentials
                    .get("prefix")
                    .cloned()
                    .unwrap_or_else(|| "Bearer ".to_string());
                if !header.is_empty() {
                    request = request.header(
                        credential_header_name(&header)?,
                        header_value(&format!("{prefix}{token}"))?,
                    );
                } else {
                    request =
                        request.header(AUTHORIZATION, header_value(&format!("Bearer {token}"))?);
                }
            }
        }

        let cookie = credentials.get("cookie").cloned().unwrap_or_default();
        if !cookie.is_empty() {
            request = request.header(COOKIE, header_value(&cookie)?);
        }
        Ok(request)
    }

    fn map_route(&self, path: &str) -> String {
        let Some((source_id, rest)) = split_source_path(path) else {
            return path.to_string();
        };
        let routes = self.routes.read().expect("routes lock");
        let Some(routes) = routes.get(&source_id) else {
            return path.to_string();
        };
        let Some(template) = routes.get(route_key(rest)) else {
            return path.to_string();
        };
        if template.is_empty() {
            return path.to_string();
        }
        fill_template(template, &source_id, rest)
    }

    fn resolve(&self, path: &str, query: &[(&str, String)]) -> Result<Url, GatewayError> {
        let mut url = if path.starts_with("http://") || path.starts_with("https://") {
            Url::parse(path)?
        } else {
            // A gateway can live under a path (`https://host/app`); dropping
            // it sent every route to the origin root and 404ed.
            let prefix = self.base.path().trim_end_matches('/');
            let relative = if path.starts_with('/') {
                path.to_string()
            } else {
                format!("/{path}")
            };
            Url::parse(&format!(
                "{}://{}{}{}",
                self.base.scheme(),
                self.base.authority(),
                prefix,
                relative
            ))?
        };
        if !matches!(url.scheme(), "http" | "https")
            || !url.has_host()
            || !url.username().is_empty()
            || url.password().is_some()
            || (self.base.scheme() == "https" && url.scheme() == "http")
        {
            return Err(protocol_error(error_code::BAD_REQUEST, "网关请求地址无效"));
        }
        if !query.is_empty() {
            let mut pairs: Vec<(String, String)> = url
                .query_pairs()
                .map(|(key, value)| (key.into_owned(), value.into_owned()))
                .collect();
            for (key, value) in query {
                pairs.retain(|(existing, _)| existing != key);
                pairs.push(((*key).to_string(), value.clone()));
            }
            url.set_query(None);
            url.query_pairs_mut().extend_pairs(pairs);
        }
        Ok(url)
    }

    /// Source-relative image paths (the HEIC cover proxy) become absolute.
    fn abs_images(&self, value: &mut Value) {
        match value {
            Value::Object(map) => {
                for (key, value) in map.iter_mut() {
                    self.abs_images(value);
                    if let Value::String(path) = value {
                        if path.starts_with("/v1/")
                            && matches!(
                                key.as_str(),
                                "cover" | "avatar" | "thumb_url" | "episode_cover"
                            )
                        {
                            *path = format!(
                                "{}://{}{}{}",
                                self.base.scheme(),
                                self.base.authority(),
                                self.base.path().trim_end_matches('/'),
                                path
                            );
                        }
                    }
                }
            }
            Value::Array(items) => {
                for item in items {
                    self.abs_images(item);
                }
            }
            _ => {}
        }
    }
}

fn push_non_empty<'a>(params: &mut Vec<(&'a str, String)>, key: &'a str, value: Option<&str>) {
    if let Some(value) = value.filter(|value| !value.is_empty()) {
        params.push((key, value.to_string()));
    }
}

/// Normalizes a category filter selection map without dropping any selector
/// group. Legacy aliases stay wire-compatible in both directions.
fn normalize_category_filters(filters: &BTreeMap<String, String>) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    for (key, value) in filters {
        let key = key.trim();
        let value = value.trim();
        if key.is_empty() || value.is_empty() {
            continue;
        }
        out.insert(key.to_string(), value.to_string());
    }
    for (alias, canonical) in [
        ("theme", "category_dim_theme"),
        ("role", "category_dim_role"),
        ("epoch", "category_dim_epoch"),
        ("online", "online_time"),
    ] {
        let value = out.get(canonical).or_else(|| out.get(alias)).cloned();
        if let Some(value) = value {
            out.insert(alias.to_string(), value.clone());
            out.insert(canonical.to_string(), value);
        }
    }
    out
}

/// Mirrors the gateway's short-filter scene selection so category metadata can
/// be requested for the active genre even through legacy gateways.
fn category_scene(filters: &BTreeMap<String, String>, tag: Option<&str>) -> &'static str {
    let raw = filters
        .get("content_type")
        .or_else(|| filters.get("genre"))
        .map(String::as_str)
        .or(tag)
        .unwrap_or("");
    let first = raw.split(',').next().unwrap_or("").trim();
    match first {
        "comic_series" | "漫剧" => "comic_series",
        "ai_series" | "AI剧" | "ai剧" => "ai_series",
        _ => "default",
    }
}

fn list_maps(value: Option<&Value>) -> Vec<JsonMap> {
    match value {
        Some(Value::Array(items)) => items
            .iter()
            .map(|item| crate::model::map_or(Some(item)))
            .collect(),
        _ => Vec::new(),
    }
}

fn list_objects(value: Option<&Value>) -> Vec<Value> {
    list_maps(value).into_iter().map(Value::Object).collect()
}

fn is_transient(error: &GatewayError) -> bool {
    match error {
        GatewayError::Http(error) => {
            error.is_timeout()
                || error.is_connect()
                || error.is_request()
                || error.is_body()
                || error.is_decode()
        }
        _ => false,
    }
}

fn status_to_code(status: u16) -> i64 {
    match status {
        400 => error_code::BAD_REQUEST,
        401 => error_code::UNAUTHORIZED,
        403 => error_code::FORBIDDEN,
        404 => error_code::NOT_FOUND,
        429 => error_code::RATE_LIMITED,
        _ if status >= 500 => error_code::UPSTREAM_FAILED,
        _ => error_code::BAD_REQUEST,
    }
}

fn split_source_path(path: &str) -> Option<(String, &str)> {
    let rest = path.strip_prefix("/v1/")?;
    let (source_id, tail) = rest.split_once('/')?;
    Some((decode_component(source_id), tail))
}

fn source_id_from_path(path: &str) -> Option<String> {
    split_source_path(path).map(|(source_id, _)| source_id)
}

/// `_routeKey` from the Dart client: the logical action a default path maps to.
fn route_key(rest: &str) -> &str {
    if rest.starts_with("auth/qrcode/status") {
        return "auth_qrcode_status";
    }
    if rest.starts_with("auth/qrcode") {
        return "auth_qrcode";
    }
    if rest.starts_with("auth/sms/send") {
        return "auth_sms_send";
    }
    if rest.starts_with("auth/sms/login") {
        return "auth_sms_login";
    }
    if rest.starts_with("auth/login") {
        return "auth_login";
    }
    if rest.starts_with("auth/me") {
        return "auth_me";
    }
    if rest.starts_with("auth/logout") {
        return "auth_logout";
    }
    if rest.starts_with("rank/meta") {
        return "rank_meta";
    }
    if rest.starts_with("category/meta") {
        return "category_meta";
    }
    if let Some(tail) = rest.strip_prefix("comments/") {
        if tail.ends_with("/reply") {
            return "comments_reply";
        }
        if tail.ends_with("/like") {
            return "comments_like";
        }
        if tail.ends_with("/delete") {
            return "comments_delete";
        }
    }
    if rest.starts_with("reservations/delete") {
        return "reservations_delete";
    }
    rest.split('/').next().unwrap_or("")
}

fn fill_template(template: &str, source_id: &str, rest: &str) -> String {
    let parts: Vec<&str> = rest.split('/').collect();
    let mut item_id: Option<String> = None;
    if parts.len() >= 2
        && (rest.starts_with("detail/")
            || rest.starts_with("episodes/")
            || rest.starts_with("album/"))
    {
        item_id = Some(decode_component(parts[1]));
    }
    let mut comment_id: Option<String> = None;
    if rest.starts_with("comments/") && parts.len() >= 2 {
        comment_id = Some(decode_component(parts[1]));
    }
    let item = item_id.as_deref().unwrap_or("");
    let comment = comment_id.as_deref().unwrap_or("");
    template
        .replace("{source_id}", &encode_component(source_id))
        .replace("{sid}", &encode_component(source_id))
        .replace("{item_id}", &encode_component(item))
        .replace("{comment_id}", &encode_component(comment))
        .replace("{album_id}", &encode_component(item))
}

fn header_value(raw: &str) -> Result<HeaderValue, GatewayError> {
    if raw.len() > 16 * 1024 || raw.chars().any(|ch| ch.is_control()) {
        return Err(protocol_error(error_code::BAD_REQUEST, "网关登录凭据无效"));
    }
    HeaderValue::from_str(raw)
        .map_err(|_| protocol_error(error_code::BAD_REQUEST, "网关登录凭据无效"))
}

fn credential_header_name(raw: &str) -> Result<HeaderName, GatewayError> {
    let name = HeaderName::from_bytes(raw.as_bytes())
        .map_err(|_| protocol_error(error_code::BAD_REQUEST, "网关登录凭据头无效"))?;
    if matches!(
        name.as_str(),
        "host"
            | "content-length"
            | "transfer-encoding"
            | "connection"
            | "upgrade"
            | "te"
            | "trailer"
            | "proxy-authorization"
            | "proxy-connection"
            | "x-client-id"
            | "x-source-protocol"
    ) {
        return Err(protocol_error(
            error_code::BAD_REQUEST,
            "网关登录凭据头无效",
        ));
    }
    Ok(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_like_dart_encode_component() {
        assert_eq!(
            encode_component("红果 source"),
            "%E7%BA%A2%E6%9E%9C%20source"
        );
        assert_eq!(
            encode_component("a-b_c.d!e~f*g'h(i)j"),
            "a-b_c.d!e~f*g'h(i)j"
        );
        assert_eq!(encode_component("a/b?c=d&e"), "a%2Fb%3Fc%3Dd%26e");
    }

    #[test]
    fn route_keys_match_the_dart_order() {
        assert_eq!(route_key("auth/qrcode/status"), "auth_qrcode_status");
        assert_eq!(route_key("auth/qrcode"), "auth_qrcode");
        assert_eq!(route_key("rank/meta"), "rank_meta");
        assert_eq!(route_key("comments/9/reply"), "comments_reply");
        assert_eq!(route_key("comments/9/like"), "comments_like");
        assert_eq!(route_key("reservations/delete"), "reservations_delete");
        assert_eq!(route_key("feed"), "feed");
    }

    #[test]
    fn fills_every_placeholder() {
        let template = "/x/{source_id}/{sid}/{item_id}/{comment_id}/{album_id}";
        assert_eq!(
            fill_template(template, "红 果", "detail/i d"),
            "/x/%E7%BA%A2%20%E6%9E%9C/%E7%BA%A2%20%E6%9E%9C/i%20d//i%20d"
        );
    }

    #[test]
    fn splits_source_paths_only_at_v1() {
        assert_eq!(source_id_from_path("/v1/hg/feed").as_deref(), Some("hg"));
        assert_eq!(source_id_from_path("/v2/hg/feed"), None);
        assert_eq!(source_id_from_path("/v1/sources"), None);
    }
}
