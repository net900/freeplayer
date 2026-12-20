//! QuickJS local sources, ported from `local_js_worker.dart` and
//! `local_js_source_api.dart`.
//!
//! V1 sources assign `__FP_SOURCE` for metadata, UI, URL builders and response
//! parsers. Rust owns HTTP, validation and the loopback HLS proxy. Opt-in V2
//! sources assign `__FP_SOURCE_V2` and use a declarative HTTP step contract.
//!
//! Each source runs on its own thread with a 5 s interrupt deadline, a 128 MiB
//! memory limit and no host functions.

use std::collections::{BTreeMap, HashMap, VecDeque};
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use fp_hls::HlsProxy;
use fp_protocol::{
    error_code, str_or, CalendarResult, DanmakuPage, Episode, EpisodePage, FilterGroup, HomeTab,
    Item, ItemPage, ItemStats, MediaPlan, PlayRequest, RankMeta, SourceManifest, SpError, Stream,
    SuggestResult, UIManifest,
};
use regex::Regex;
use reqwest::header::{ACCEPT, ACCEPT_ENCODING, RANGE};
use rquickjs::{Context, Runtime};
use serde_json::{json, Value};
use url::Url;

mod v2;
pub use v2::*;

const DEFAULT_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_MEMORY: usize = 128 << 20;
const MAX_STACK: usize = 1 << 20;
const MAX_DETAIL_CACHE: usize = 12;

const VIDEO_USER_AGENT: &str = "com.phoenix.read/71332 (Linux; U; Android 16; zh_CN; \
25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 \
QuicVersion:c67e9834 2025-09-08)";

fn sp(code: i64, message: impl Into<String>) -> SpError {
    SpError::new(code, message, "")
}

fn text_of(value: &Value) -> String {
    match value {
        Value::Null => String::new(),
        Value::String(text) => text.clone(),
        other => other.to_string(),
    }
}

// --------------------------------------------------------------------- worker

struct Ready {
    meta: String,
    has_hero: bool,
    has_suggest: bool,
    dynamic_headers: bool,
}

#[derive(Clone, Copy)]
enum WorkerSource {
    V1,
    V2(Instant),
}

enum Command {
    Eval {
        expression: String,
        expires_at: Option<Instant>,
        reply: Sender<Result<String, String>>,
    },
    Shutdown,
}

struct LocalJsWorker {
    tx: Mutex<Sender<Command>>,
    timeout: Duration,
    _handle: JoinHandle<()>,
}

impl LocalJsWorker {
    fn start(source: &str, timeout: Duration) -> Result<(Arc<Self>, Ready), SpError> {
        Self::start_for(source, timeout, WorkerSource::V1)
    }

    fn start_for(
        source: &str,
        timeout: Duration,
        kind: WorkerSource,
    ) -> Result<(Arc<Self>, Ready), SpError> {
        let (tx, rx) = mpsc::channel();
        let (ready_tx, ready_rx) = mpsc::sync_channel(1);
        let source = source.to_string();
        let handle = std::thread::Builder::new()
            .name("fp-local-js".to_string())
            .spawn(move || worker_loop(source, timeout, kind, rx, ready_tx))
            .map_err(|error| sp(error_code::UPSTREAM_FAILED, error.to_string()))?;
        let wait = match kind {
            WorkerSource::V1 => timeout + Duration::from_secs(10),
            WorkerSource::V2(expires_at) => expires_at.saturating_duration_since(Instant::now()),
        };
        let ready = ready_rx
            .recv_timeout(wait)
            .map_err(|_| sp(error_code::UPSTREAM_FAILED, "本地源启动超时"))?
            .map_err(|message| sp(error_code::UPSTREAM_FAILED, message))?;
        Ok((
            Arc::new(Self {
                tx: Mutex::new(tx),
                timeout,
                _handle: handle,
            }),
            ready,
        ))
    }

    fn eval(&self, expression: &str) -> Result<String, String> {
        self.eval_until(expression, None)
    }

    fn eval_until(&self, expression: &str, expires_at: Option<Instant>) -> Result<String, String> {
        let (reply_tx, reply_rx) = mpsc::channel();
        self.tx
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .send(Command::Eval {
                expression: expression.to_string(),
                expires_at,
                reply: reply_tx,
            })
            .map_err(|_| "本地源已停止".to_string())?;
        let wait = expires_at
            .map(|at| at.saturating_duration_since(Instant::now()))
            .unwrap_or(self.timeout + Duration::from_secs(5));
        reply_rx
            .recv_timeout(wait)
            .map_err(|_| "本地源执行超时".to_string())?
    }
}

impl Drop for LocalJsWorker {
    fn drop(&mut self) {
        if let Ok(tx) = self.tx.lock() {
            let _ = tx.send(Command::Shutdown);
        }
    }
}

fn worker_loop(
    source: String,
    timeout: Duration,
    kind: WorkerSource,
    rx: mpsc::Receiver<Command>,
    ready: mpsc::SyncSender<Result<Ready, String>>,
) {
    let runtime = match Runtime::new() {
        Ok(runtime) => runtime,
        Err(error) => {
            let _ = ready.send(Err(error.to_string()));
            return;
        }
    };
    runtime.set_memory_limit(MAX_MEMORY);
    runtime.set_max_stack_size(MAX_STACK);
    let context = match Context::full(&runtime) {
        Ok(context) => context,
        Err(error) => {
            let _ = ready.send(Err(error.to_string()));
            return;
        }
    };

    let deadline = Arc::new(Mutex::new(None::<Instant>));
    {
        let deadline = deadline.clone();
        runtime.set_interrupt_handler(Some(Box::new(move || {
            deadline
                .lock()
                .unwrap_or_else(|error| error.into_inner())
                .map(|at| Instant::now() >= at)
                .unwrap_or(false)
        })));
    }

    let startup_deadline = match kind {
        WorkerSource::V1 => Instant::now() + timeout,
        WorkerSource::V2(expires_at) => expires_at.min(Instant::now() + timeout),
    };
    if let Err(error) = eval_unit(&context, &source, &deadline, startup_deadline) {
        let _ = ready.send(Err(format!("本地源脚本执行失败：{error}")));
        return;
    }

    let initialized = match kind {
        WorkerSource::V1 => ready_v1(&context, &deadline, timeout),
        WorkerSource::V2(expires_at) => eval_json_until(
            &context,
            "(typeof __FP_SOURCE_V2 === 'object' && __FP_SOURCE_V2 && \
              typeof __FP_SOURCE_V2.start === 'function' && \
              typeof __FP_SOURCE_V2.resume === 'function') ? __FP_SOURCE_V2.manifest : null",
            &deadline,
            expires_at.min(Instant::now() + timeout),
        )
        .map(|meta| Ready {
            meta,
            has_hero: false,
            has_suggest: false,
            dynamic_headers: false,
        }),
    };
    if ready.send(initialized).is_err() {
        return;
    }

    while let Ok(command) = rx.recv() {
        match command {
            Command::Eval {
                expression,
                expires_at,
                reply,
            } => {
                let at = Instant::now() + timeout;
                let result = eval_json_until(
                    &context,
                    &expression,
                    &deadline,
                    expires_at.map_or(at, |expires| at.min(expires)),
                );
                let _ = reply.send(result);
            }
            Command::Shutdown => break,
        }
    }
}

fn ready_v1(
    context: &Context,
    deadline: &Arc<Mutex<Option<Instant>>>,
    timeout: Duration,
) -> Result<Ready, String> {
    let source_type = eval_json(context, "typeof __FP_SOURCE", deadline, timeout)
        .ok()
        .and_then(|raw| serde_json::from_str::<String>(&raw).ok())
        .unwrap_or_default();
    if source_type != "object" {
        return Err("本地源缺少 __FP_SOURCE".to_string());
    }

    Ok(Ready {
        meta: eval_json(context, "__FP_SOURCE", deadline, timeout)?,
        has_hero: type_is_function(context, "__FP_SOURCE.urls.hero", deadline, timeout),
        has_suggest: type_is_function(context, "__FP_SOURCE.urls.suggest", deadline, timeout),
        dynamic_headers: type_is_function(context, "__FP_SOURCE.headers", deadline, timeout),
    })
}

fn type_is_function(
    context: &Context,
    expression: &str,
    deadline: &Arc<Mutex<Option<Instant>>>,
    timeout: Duration,
) -> bool {
    let source = format!("typeof ({expression})");
    match eval_json(context, &source, deadline, timeout) {
        Ok(raw) => serde_json::from_str::<String>(&raw).unwrap_or(raw).trim() == "function",
        Err(_) => false,
    }
}

/// QuickJS reports a thrown value, not the `Error` display text; pull the
/// message (or the thrown string) out of the pending exception.
fn caught_message(ctx: &rquickjs::Ctx<'_>) -> String {
    let value = ctx.catch();
    match value.try_into_exception() {
        Ok(exception) => exception
            .message()
            .unwrap_or_else(|| "Exception generated by QuickJS".to_string()),
        Err(other) => other
            .as_string()
            .and_then(|text| text.to_string().ok())
            .unwrap_or_else(|| "Exception generated by QuickJS".to_string()),
    }
}

fn eval_unit(
    context: &Context,
    source: &str,
    deadline: &Arc<Mutex<Option<Instant>>>,
    expires_at: Instant,
) -> Result<(), String> {
    // `;void 0;` keeps the completion value undefined, so assigning
    // `globalThis.__FP_SOURCE` is not mistaken for a bad return value.
    let source = format!("{source}\n;void 0;");
    if Instant::now() >= expires_at {
        return Err("本地源执行超时".to_string());
    }
    *deadline.lock().unwrap_or_else(|error| error.into_inner()) = Some(expires_at);
    let result = context.with(|ctx| match ctx.eval::<(), _>(source) {
        Ok(value) => Ok(value),
        Err(_) => Err(caught_message(&ctx)),
    });
    *deadline.lock().unwrap_or_else(|error| error.into_inner()) = None;
    result
}

fn eval_json(
    context: &Context,
    expression: &str,
    deadline: &Arc<Mutex<Option<Instant>>>,
    timeout: Duration,
) -> Result<String, String> {
    eval_json_until(context, expression, deadline, Instant::now() + timeout)
}

fn eval_json_until(
    context: &Context,
    expression: &str,
    deadline: &Arc<Mutex<Option<Instant>>>,
    expires_at: Instant,
) -> Result<String, String> {
    let wrapped = format!(
        "(function(){{const v=({expression}); \
         return v===undefined?\"undefined\":JSON.stringify(v);}})()"
    );
    if Instant::now() >= expires_at {
        return Err("本地源执行超时".to_string());
    }
    *deadline.lock().unwrap_or_else(|error| error.into_inner()) = Some(expires_at);
    let result = context.with(|ctx| match ctx.eval::<String, _>(wrapped) {
        Ok(value) => Ok(value),
        Err(_) => Err(caught_message(&ctx)),
    });
    *deadline.lock().unwrap_or_else(|error| error.into_inner()) = None;
    result
}

// --------------------------------------------------------------------- source

type DetailCache = Arc<Mutex<(HashMap<String, Value>, VecDeque<String>)>>;

#[derive(Clone)]
pub struct LocalSource {
    worker: Arc<LocalJsWorker>,
    manifest: SourceManifest,
    ui: UIManifest,
    upstream: String,
    headers: BTreeMap<String, String>,
    dynamic_headers: bool,
    direct_media: bool,
    has_hero: bool,
    has_suggest: bool,
    hls: HlsProxy,
    http: reqwest::Client,
    direct_hosts: Arc<Mutex<HashMap<String, bool>>>,
    detail_cache: DetailCache,
    filter_cache: Arc<Mutex<HashMap<String, Vec<FilterGroup>>>>,
}

impl LocalSource {
    pub async fn load_file(path: impl AsRef<std::path::Path>) -> Result<Self, SpError> {
        let source = std::fs::read_to_string(path)
            .map_err(|error| sp(error_code::BAD_REQUEST, error.to_string()))?;
        Self::load_source(&source).await
    }

    pub async fn load_source(source: &str) -> Result<Self, SpError> {
        Self::load_source_with_timeout(source, DEFAULT_TIMEOUT).await
    }

    pub async fn load_source_with_timeout(
        source: &str,
        timeout: Duration,
    ) -> Result<Self, SpError> {
        let (worker, ready) = LocalJsWorker::start(source, timeout)?;
        let meta: Value = serde_json::from_str(&ready.meta)
            .map_err(|_| sp(error_code::UPSTREAM_FAILED, "本地源缺少 __FP_SOURCE"))?;
        if !meta.is_object() {
            return Err(sp(error_code::UPSTREAM_FAILED, "本地源缺少 __FP_SOURCE"));
        }
        let id = str_or(meta.get("id"));
        let name = str_or(meta.get("name"));
        if id.is_empty() || name.is_empty() {
            return Err(sp(error_code::UPSTREAM_FAILED, "本地源缺少 id 或名称"));
        }
        let manifest_json = json!({
            "id": id,
            "name": name,
            "version": str_or(meta.get("version")),
            "protocol": "1",
            "description": str_or(meta.get("description")),
            "icon": str_or(meta.get("icon")),
            "brand": meta.get("brand").cloned().unwrap_or(Value::Null),
            "capabilities": meta.get("capabilities").cloned().unwrap_or(Value::Null),
            "auth": meta.get("auth").cloned().unwrap_or(Value::Null),
            "endpoints": {}
        });
        let manifest = SourceManifest::from_json(&manifest_json);
        let ui = UIManifest::from_json(meta.get("ui").unwrap_or(&Value::Null));

        let mut headers = BTreeMap::new();
        if !ready.dynamic_headers {
            if let Some(Value::Object(map)) = meta.get("headers") {
                for (key, value) in map {
                    if !value.is_null() {
                        headers.insert(key.clone(), text_of(value));
                    }
                }
            }
        }

        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(15))
            .pool_idle_timeout(Some(Duration::from_secs(20)))
            .build()
            .map_err(|error| sp(error_code::UPSTREAM_FAILED, error.to_string()))?;
        let hls = HlsProxy::start().await.map_err(|error| {
            sp(
                error_code::UPSTREAM_FAILED,
                format!("播放代理启动失败：{error}"),
            )
        })?;

        Ok(Self {
            worker,
            manifest,
            ui,
            upstream: str_or(meta.get("upstream")),
            headers,
            dynamic_headers: ready.dynamic_headers,
            direct_media: meta.get("direct_media") == Some(&Value::Bool(true)),
            has_hero: ready.has_hero,
            has_suggest: ready.has_suggest,
            hls,
            http,
            direct_hosts: Arc::new(Mutex::new(HashMap::new())),
            detail_cache: Arc::new(Mutex::new((HashMap::new(), VecDeque::new()))),
            filter_cache: Arc::new(Mutex::new(HashMap::new())),
        })
    }

    pub fn manifest(&self) -> &SourceManifest {
        &self.manifest
    }

    pub fn ui(&self) -> &UIManifest {
        &self.ui
    }

    pub fn upstream(&self) -> &str {
        &self.upstream
    }

    pub fn hls_port(&self) -> u16 {
        self.hls.port()
    }

    pub fn close(&self) {
        if let Ok(tx) = self.worker.tx.lock() {
            let _ = tx.send(Command::Shutdown);
        }
    }

    // ------------------------------------------------------------ JavaScript

    async fn eval(&self, expression: String) -> Result<String, SpError> {
        let worker = self.worker.clone();
        tokio::task::spawn_blocking(move || worker.eval(&expression))
            .await
            .map_err(|error| sp(error_code::UPSTREAM_FAILED, error.to_string()))?
            .map_err(|error| sp(error_code::UPSTREAM_FAILED, error))
    }

    async fn json_expr(&self, expression: String) -> Result<Value, SpError> {
        let raw = self.eval(expression).await?;
        if raw == "undefined" {
            return Ok(Value::Null);
        }
        serde_json::from_str(&raw).map_err(|error| {
            sp(
                error_code::UPSTREAM_FAILED,
                format!("本地源返回了无效数据：{error}"),
            )
        })
    }

    async fn call(&self, name: &str, args: &[Value]) -> Result<Option<Value>, SpError> {
        let encoded = args
            .iter()
            .map(|value| serde_json::to_string(value).unwrap_or_else(|_| "null".to_string()))
            .collect::<Vec<_>>()
            .join(",");
        let value = self
            .json_expr(format!("__FP_SOURCE.{name}({encoded})"))
            .await?;
        if value.is_null() {
            return Ok(None);
        }
        if !value.is_object() {
            return Err(sp(error_code::UPSTREAM_FAILED, "本地源返回了无效数据"));
        }
        Ok(Some(value))
    }

    async fn call_required(&self, name: &str, args: &[Value]) -> Result<Value, SpError> {
        self.call(name, args)
            .await?
            .ok_or_else(|| sp(error_code::UPSTREAM_FAILED, "本地源没有返回数据"))
    }

    async fn url_for(&self, name: &str, context: &Value) -> Result<Url, SpError> {
        let encoded = serde_json::to_string(context).unwrap_or_else(|_| "{}".to_string());
        let value = self
            .json_expr(format!("__FP_SOURCE.urls.{name}({encoded})"))
            .await?;
        let relative = value
            .as_str()
            .filter(|value| !value.is_empty())
            .ok_or_else(|| sp(error_code::NOT_FOUND, format!("本地源没有生成 {name} 地址")))?;
        let base = Url::parse(&self.upstream)
            .map_err(|_| sp(error_code::UPSTREAM_FAILED, "本地源没有配置上游地址"))?;
        if base.host_str().map(str::is_empty).unwrap_or(true) {
            return Err(sp(error_code::UPSTREAM_FAILED, "本地源没有配置上游地址"));
        }
        base.join(relative)
            .map_err(|error| sp(error_code::UPSTREAM_FAILED, error.to_string()))
    }

    // -------------------------------------------------------------- HTTP

    async fn request_headers(
        &self,
        name: &str,
        url: &Url,
        method: &str,
    ) -> Result<BTreeMap<String, String>, SpError> {
        if !self.dynamic_headers {
            return Ok(self.headers.clone());
        }
        let context = json!({"name": name, "url": url.as_str(), "method": method});
        let value = self
            .json_expr(format!(
                "__FP_SOURCE.headers({})",
                serde_json::to_string(&context).unwrap()
            ))
            .await?;
        let Some(map) = value.as_object() else {
            return Err(sp(error_code::UPSTREAM_FAILED, "本地源没有生成请求头"));
        };
        let mut headers = BTreeMap::new();
        for (key, value) in map {
            if !value.is_null() {
                headers.insert(key.clone(), text_of(value));
            }
        }
        Ok(headers)
    }

    async fn fetch_text(
        &self,
        url: &Url,
        headers: Option<&BTreeMap<String, String>>,
        name: &str,
    ) -> Result<String, SpError> {
        let owned;
        let headers = match headers {
            Some(headers) => headers,
            None => {
                owned = self.request_headers(name, url, "GET").await?;
                &owned
            }
        };
        let mut request = self
            .http
            .get(url.clone())
            .header(ACCEPT, "text/html,application/json,*/*")
            .header(ACCEPT_ENCODING, "identity")
            .timeout(Duration::from_secs(25));
        for (key, value) in headers {
            request = request.header(key, value);
        }
        let response = request.send().await.map_err(|error| {
            sp(
                error_code::UPSTREAM_FAILED,
                format!("上游请求失败：{error}"),
            )
        })?;
        let status = response.status().as_u16();
        if !(200..400).contains(&status) {
            return Err(sp(
                error_code::UPSTREAM_FAILED,
                format!("上游返回 {status}"),
            ));
        }
        let bytes = response.bytes().await.map_err(|error| {
            sp(
                error_code::UPSTREAM_FAILED,
                format!("上游读取失败：{error}"),
            )
        })?;
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }

    fn media_headers(&self) -> BTreeMap<String, String> {
        if !self.dynamic_headers && !self.headers.is_empty() {
            self.headers.clone()
        } else {
            let mut headers = BTreeMap::new();
            headers.insert("User-Agent".to_string(), VIDEO_USER_AGENT.to_string());
            headers.insert("Accept-Encoding".to_string(), "identity".to_string());
            headers
        }
    }

    async fn valid_playlist(&self, url: &str, headers: &BTreeMap<String, String>) -> bool {
        let Ok(parsed) = Url::parse(url) else {
            return false;
        };
        match self.fetch_text(&parsed, Some(headers), "play").await {
            Ok(text) => text.trim_start().starts_with("#EXTM3U"),
            Err(_) => false,
        }
    }

    // ------------------------------------------------------------- catalog

    pub async fn feed(&self, channel: &str, cursor: &str, limit: i64) -> Result<ItemPage, SpError> {
        let context = json!({
            "channel": channel,
            "cursor": cursor,
            "page": page(cursor),
            "limit": limit,
            "paged": !channel.is_empty() && channel != "home",
        });
        let url = self.url_for("feed", &context).await?;
        self.list(url, context, "feed").await
    }

    pub async fn search(&self, query: &str, cursor: &str, limit: i64) -> Result<ItemPage, SpError> {
        let context = json!({
            "q": query,
            "cursor": cursor,
            "page": page(cursor),
            "limit": limit,
        });
        let url = self.url_for("search", &context).await?;
        self.list(url, context, "search").await
    }

    pub async fn rank(
        &self,
        kind: &str,
        sub: &str,
        filter: &str,
        time: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, SpError> {
        let context = json!({
            "type": if !kind.is_empty() { kind } else if !filter.is_empty() { filter } else { "movie" },
            "time": if !time.is_empty() { time } else if !sub.is_empty() { sub } else { "total" },
            "cursor": cursor,
            "page": page(cursor),
            "limit": limit,
        });
        let url = self.url_for("rank", &context).await?;
        let html = self.fetch_text(&url, None, "rank").await?;
        let parsed = self
            .call_required("parseRank", &[json!(html), context])
            .await?;
        Ok(ItemPage::from_json(&parsed))
    }

    pub async fn new_items(
        &self,
        gender: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, SpError> {
        let context = json!({
            "gender": gender,
            "cursor": cursor,
            "page": page(cursor),
            "limit": limit,
            "paged": false,
        });
        let url = self.url_for("new", &context).await?;
        self.list(url, context, "new").await
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn category(
        &self,
        tag: &str,
        genre: &str,
        theme: &str,
        role: &str,
        epoch: &str,
        sort: &str,
        gender: &str,
        online_time: &str,
        cursor: &str,
        limit: i64,
    ) -> Result<ItemPage, SpError> {
        let context = json!({
            "type": tag,
            "genre": genre,
            "area": theme,
            "role": role,
            "year": if !epoch.is_empty() { epoch } else { online_time },
            "sort": sort,
            "gender": gender,
            "cursor": cursor,
            "page": page(cursor),
            "limit": limit,
        });
        let url = self.url_for("category", &context).await?;
        self.list(url, context, "category").await
    }

    async fn list(&self, url: Url, context: Value, name: &str) -> Result<ItemPage, SpError> {
        let html = self.fetch_text(&url, None, name).await?;
        let parsed = self
            .call_required("parseList", &[json!(html), context])
            .await?;
        Ok(ItemPage::from_json(&parsed))
    }

    pub async fn rank_meta(&self) -> Result<RankMeta, SpError> {
        let value = self.json_expr("__FP_SOURCE.rankMeta()".to_string()).await?;
        if value.is_object() {
            Ok(RankMeta::from_json(&value))
        } else {
            Ok(RankMeta::default())
        }
    }

    pub async fn category_meta(&self, tag: &str) -> Result<Vec<FilterGroup>, SpError> {
        if let Some(cached) = self
            .filter_cache
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .get(tag)
            .cloned()
        {
            return Ok(cached);
        }
        let context = json!({"type": tag});
        let url = self.url_for("categoryMeta", &context).await?;
        let html = self.fetch_text(&url, None, "categoryMeta").await?;
        let parsed = self
            .call_required("parseCategoryMeta", &[json!(html), context])
            .await?;
        let groups = fp_protocol::list_or(parsed.get("groups"))
            .iter()
            .map(FilterGroup::from_json)
            .collect::<Vec<_>>();
        self.filter_cache
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .insert(tag.to_string(), groups.clone());
        Ok(groups)
    }

    pub async fn hero(&self) -> Result<Vec<Item>, SpError> {
        if !self.has_hero {
            return Ok(Vec::new());
        }
        let context = json!({});
        let url = self.url_for("hero", &context).await?;
        let html = self.fetch_text(&url, None, "hero").await?;
        let parsed = self.call("parseHero", &[json!(html), context]).await?;
        Ok(match parsed {
            Some(parsed) => fp_protocol::list_or(parsed.get("items"))
                .iter()
                .map(Item::from_json)
                .collect(),
            None => Vec::new(),
        })
    }

    pub async fn suggest(&self, query: &str, limit: i64) -> Result<SuggestResult, SpError> {
        if !self.has_suggest || query.trim().is_empty() {
            return Ok(SuggestResult::default());
        }
        let context = json!({"q": query, "limit": limit});
        let url = self.url_for("suggest", &context).await?;
        let html = self.fetch_text(&url, None, "suggest").await?;
        Ok(
            match self.call("parseSuggest", &[json!(html), context]).await? {
                Some(parsed) => SuggestResult::from_json(&parsed),
                None => SuggestResult::default(),
            },
        )
    }

    pub async fn tabs(&self) -> Vec<HomeTab> {
        self.ui.home_tabs.clone()
    }

    // -------------------------------------------------------------- detail

    async fn detail_value(&self, item_id: &str) -> Result<Value, SpError> {
        if let Some(cached) = self
            .detail_cache
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .0
            .get(item_id)
            .cloned()
        {
            return Ok(cached);
        }
        let context = json!({"id": item_id});
        let url = self.url_for("detail", &context).await?;
        let html = self.fetch_text(&url, None, "detail").await?;
        let parsed = self
            .call_required("parseDetail", &[json!(html), context])
            .await?;
        let mut cache = self
            .detail_cache
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        if !cache.0.contains_key(item_id) {
            cache.0.insert(item_id.to_string(), parsed.clone());
            cache.1.push_back(item_id.to_string());
            while cache.1.len() > MAX_DETAIL_CACHE {
                if let Some(oldest) = cache.1.pop_front() {
                    cache.0.remove(&oldest);
                }
            }
        }
        Ok(parsed)
    }

    pub async fn detail(&self, item_id: &str) -> Result<Item, SpError> {
        let parsed = self.detail_value(item_id).await?;
        Ok(Item::from_json(parsed.get("item").unwrap_or(&Value::Null)))
    }

    pub async fn episodes(&self, item_id: &str) -> Result<EpisodePage, SpError> {
        let parsed = self.detail_value(item_id).await?;
        let lines = fp_protocol::list_or(parsed.get("lines"));
        let line = primary_line(&lines).ok_or_else(|| sp(error_code::NOT_FOUND, "没有可用剧集"))?;
        let sid = str_or(line.get("sid"));
        let episodes = fp_protocol::list_or(line.get("episodes"));
        let mut out = Vec::with_capacity(episodes.len());
        for (position, raw) in episodes.iter().enumerate() {
            let nid = str_or(raw.get("nid"));
            let id = format!("{item_id}-{sid}-{nid}");
            let index = fp_protocol::int_or(raw.get("index"), 0);
            let mut extra = serde_json::Map::new();
            extra.insert("sid".to_string(), Value::String(sid.clone()));
            extra.insert("nid".to_string(), Value::String(nid));
            extra.insert(
                "line_name".to_string(),
                Value::String(str_or(line.get("name"))),
            );
            out.push(Episode {
                id,
                index: if index > 0 {
                    index
                } else {
                    position as i64 + 1
                },
                title: str_or(raw.get("title")),
                duration_sec: 0,
                extra,
            });
        }
        Ok(EpisodePage {
            episodes: out,
            next: String::new(),
        })
    }

    // ---------------------------------------------------------------- play

    /// A `direct_media` source may let the player fetch the m3u8/CDN itself;
    /// probe the host once (plain Range request, no custom headers) and cache it.
    async fn direct_playable(&self, url: &str) -> bool {
        let host = Url::parse(url)
            .ok()
            .and_then(|parsed| parsed.host_str().map(str::to_string))
            .unwrap_or_default();
        if host.is_empty() {
            return false;
        }
        if let Some(cached) = self
            .direct_hosts
            .lock()
            .ok()
            .and_then(|map| map.get(&host).copied())
        {
            return cached;
        }
        let ok = self
            .http
            .get(url)
            .header(RANGE, "bytes=0-1")
            .timeout(Duration::from_secs(6))
            .send()
            .await
            .map(|response| response.status().is_success())
            .unwrap_or(false);
        if let Ok(mut map) = self.direct_hosts.lock() {
            map.insert(host, ok);
        }
        ok
    }

    pub async fn play(&self, request: &PlayRequest) -> Result<MediaPlan, SpError> {
        let parsed = self.detail_value(&request.item_id).await?;
        let lines = fp_protocol::list_or(parsed.get("lines"));
        if lines.is_empty() {
            return Err(sp(error_code::NOT_FOUND, "没有可用播放线路"));
        }

        let mut sid = String::new();
        let mut nid = String::new();
        if let Ok(pattern) = Regex::new(r"^(\d+)-(\d+)-(\d+)$") {
            if let Some(captures) = pattern.captures(&request.episode_id) {
                sid = captures[2].to_string();
                nid = captures[3].to_string();
            }
        }

        let mut selected: Option<Value> = None;
        for line in &lines {
            if !request.quality.is_empty()
                && request.quality != "auto"
                && str_or(line.get("name")) == request.quality
            {
                selected = Some(line.clone());
                break;
            }
            if !sid.is_empty() && str_or(line.get("sid")) == sid {
                selected = Some(line.clone());
            }
        }
        let selected = selected
            .or_else(|| primary_line(&lines).cloned())
            .ok_or_else(|| sp(error_code::NOT_FOUND, "没有可用播放线路"))?;
        let episodes = fp_protocol::list_or(selected.get("episodes"));
        if nid.is_empty() {
            nid = episodes
                .first()
                .map(|episode| str_or(episode.get("nid")))
                .unwrap_or_default();
        }
        if nid.is_empty() {
            return Err(sp(error_code::NOT_FOUND, "没有可用剧集"));
        }

        let mut candidates = vec![selected.clone()];
        for line in &lines {
            if line == &selected {
                continue;
            }
            let has_episode = fp_protocol::list_or(line.get("episodes"))
                .iter()
                .any(|episode| str_or(episode.get("nid")) == nid);
            if has_episode {
                candidates.push(line.clone());
            }
        }

        for attempt in 0..3 {
            'line: for line in candidates.iter().take(4) {
                let line_sid = str_or(line.get("sid"));
                let context = json!({
                    "item_id": request.item_id,
                    "sid": line_sid,
                    "nid": nid,
                    "line_name": str_or(line.get("name")),
                    "quality": request.quality,
                });
                let url = match self.url_for("play", &context).await {
                    Ok(url) => url,
                    Err(_) => continue,
                };
                let html = match self.fetch_text(&url, None, "play").await {
                    Ok(html) => html,
                    Err(_) => continue,
                };
                let play = match self
                    .call("parsePlay", &[json!(html), context.clone()])
                    .await
                {
                    Ok(Some(play)) => play,
                    _ => continue,
                };

                let raw_streams = fp_protocol::list_or(play.get("streams"));
                let variants: Vec<Value> = if !raw_streams.is_empty() {
                    raw_streams
                } else {
                    vec![json!({
                        "url": str_or(play.get("url")),
                        "name": str_or(play.get("name")),
                    })]
                };

                let media_headers = self.media_headers();
                let mut streams = Vec::new();
                for (index, variant) in variants.iter().enumerate() {
                    let upstream = str_or(variant.get("url"));
                    if upstream.is_empty() {
                        continue;
                    }
                    let is_hls = upstream.to_lowercase().contains(".m3u8");
                    let direct =
                        self.direct_media && (!is_hls || self.direct_playable(&upstream).await);
                    let play_url = if direct {
                        upstream.clone()
                    } else {
                        if !self.valid_playlist(&upstream, &media_headers).await {
                            continue;
                        }
                        match self.hls.register(&upstream, &media_headers).await {
                            Ok(url) => url,
                            Err(_) => continue 'line,
                        }
                    };
                    let name = str_or(variant.get("name"));
                    streams.push(Stream {
                        id: format!("{line_sid}-{index}"),
                        quality: if name.is_empty() {
                            str_or(line.get("name"))
                        } else {
                            name
                        },
                        height: fp_protocol::int_or(variant.get("height"), 0),
                        container: "hls".to_string(),
                        url: play_url,
                        mime_type: "application/vnd.apple.mpegurl".to_string(),
                        ..Stream::default()
                    });
                }
                if streams.is_empty() {
                    continue;
                }
                let mut next_id = String::new();
                for index in 0..episodes.len() {
                    if str_or(episodes[index].get("nid")) != nid {
                        continue;
                    }
                    if index + 1 < episodes.len() {
                        next_id = format!(
                            "{}-{}-{}",
                            request.item_id,
                            line_sid,
                            str_or(episodes[index + 1].get("nid"))
                        );
                    }
                    break;
                }
                return Ok(MediaPlan {
                    item_id: request.item_id.clone(),
                    episode_id: format!("{}-{}-{}", request.item_id, line_sid, nid),
                    next_episode_id: next_id,
                    streams,
                    ..MediaPlan::default()
                });
            }
            if attempt < 2 {
                tokio::time::sleep(Duration::from_millis(200)).await;
            }
        }
        Err(sp(error_code::UPSTREAM_FAILED, "没有可用的播放线路"))
    }

    // ----------------------------------------------------- unsupported parts

    pub fn stats(&self, _item_ids: &[&str], _vid: &str) -> BTreeMap<String, ItemStats> {
        BTreeMap::new()
    }

    pub fn calendar(&self) -> CalendarResult {
        CalendarResult::default()
    }

    pub fn danmaku(&self) -> DanmakuPage {
        DanmakuPage::default()
    }
}

fn page(cursor: &str) -> i64 {
    match cursor.parse::<i64>() {
        Ok(page) if page >= 1 => page,
        _ => 1,
    }
}

fn primary_line(lines: &[Value]) -> Option<&Value> {
    let mut best = None;
    let mut best_count = -1i64;
    for line in lines {
        let count = fp_protocol::list_or(line.get("episodes")).len() as i64;
        if count > best_count {
            best = Some(line);
            best_count = count;
        }
    }
    best
}
