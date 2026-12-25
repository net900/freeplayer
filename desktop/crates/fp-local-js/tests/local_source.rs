use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode, Uri};
use axum::response::Response;
use axum::routing::any;
use axum::Router;
use fp_local_js::LocalSource;
use fp_protocol::{error_code, PlayRequest};
use serde_json::Value;
use tokio::net::TcpListener;

const ITEM: &str = r#"{"id":"item-1","title":"示例短剧","cover":"/cover.jpg","description":"d","type":"short_drama","extra":{"episode_cnt":2}}"#;

#[derive(Clone)]
struct OriginState {
    files: Arc<HashMap<String, (String, Vec<u8>)>>,
    hits: Arc<Mutex<HashMap<String, usize>>>,
    require_token: bool,
}

struct Origin {
    base: String,
    hits: Arc<Mutex<HashMap<String, usize>>>,
    handle: tokio::task::JoinHandle<()>,
}

impl Origin {
    async fn start(require_token: bool) -> Self {
        let mut files = HashMap::new();
        let list = format!(r#"{{"items":[{ITEM}],"next":"","total":1}}"#);
        for path in ["/feed", "/search", "/rank", "/new", "/category"] {
            files.insert(
                path.to_string(),
                ("application/json".to_string(), list.clone().into_bytes()),
            );
        }
        files.insert(
            "/detail/item-1".to_string(),
            (
                "application/json".to_string(),
                format!(
                    r#"{{"item":{ITEM},"lines":[
                        {{"sid":"1","name":"线路1","episodes":[
                            {{"nid":"101","title":"第1集","index":1}},
                            {{"nid":"102","title":"第2集"}}
                        ]}},
                        {{"sid":"2","name":"线路2","episodes":[
                            {{"nid":"101","title":"第1集","index":1}}
                        ]}}
                    ]}}"#
                )
                .into_bytes(),
            ),
        );
        files.insert(
            "/detail-empty/item-1".to_string(),
            (
                "application/json".to_string(),
                format!(r#"{{"item":{ITEM},"lines":[]}}"#).into_bytes(),
            ),
        );
        files.insert(
            "/hero".to_string(),
            (
                "application/json".to_string(),
                format!(r#"{{"items":[{ITEM}]}}"#).into_bytes(),
            ),
        );
        files.insert(
            "/suggest".to_string(),
            (
                "application/json".to_string(),
                r#"{"words":["示例"],"items":[]}"#.as_bytes().to_vec(),
            ),
        );
        files.insert(
            "/live/master.m3u8".to_string(),
            (
                "application/vnd.apple.mpegurl".to_string(),
                b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\nindex.m3u8\n"
                    .to_vec(),
            ),
        );
        files.insert(
            "/live/index.m3u8".to_string(),
            (
                "application/vnd.apple.mpegurl".to_string(),
                b"#EXTM3U\n#EXTINF:4,\nseg0.ts\n".to_vec(),
            ),
        );
        files.insert(
            "/live/seg0.ts".to_string(),
            ("video/mp2t".to_string(), (0..=31).collect()),
        );
        files.insert(
            "/video.mp4".to_string(),
            ("video/mp4".to_string(), (1..=64).collect()),
        );

        let hits = Arc::new(Mutex::new(HashMap::new()));
        let state = OriginState {
            files: Arc::new(files),
            hits: hits.clone(),
            require_token,
        };
        let app = Router::new().fallback(any(handler)).with_state(state);
        let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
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
}

impl Drop for Origin {
    fn drop(&mut self) {
        self.handle.abort();
    }
}

async fn handler(
    State(state): State<OriginState>,
    uri: Uri,
    headers: HeaderMap,
    method: Method,
) -> Response {
    let path = uri.path().to_string();
    *state.hits.lock().unwrap().entry(path.clone()).or_insert(0) += 1;
    if state.require_token
        && headers.get("x-token").and_then(|value| value.to_str().ok()) != Some("abc")
    {
        return plain(StatusCode::FORBIDDEN);
    }
    let host = headers
        .get(header::HOST)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("127.0.0.1");
    if path.starts_with("/play/") || path.starts_with("/play-direct/") {
        let url = if path.starts_with("/play-direct/") {
            format!("http://{host}/video.mp4")
        } else {
            format!("http://{host}/live/master.m3u8")
        };
        let body = format!(r#"{{"streams":[{{"url":"{url}","name":"720p","height":720}}]}}"#);
        return response(
            StatusCode::OK,
            "application/json",
            body.into_bytes(),
            method,
        );
    }
    let Some((content_type, body)) = state.files.get(&path) else {
        return plain(StatusCode::NOT_FOUND);
    };
    response(StatusCode::OK, content_type, body.clone(), method)
}

fn response(status: StatusCode, content_type: &str, body: Vec<u8>, method: Method) -> Response {
    let length = body.len();
    let body = if method == Method::HEAD {
        Body::empty()
    } else {
        Body::from(body)
    };
    let mut response = Response::new(body);
    *response.status_mut() = status;
    response.headers_mut().insert(
        header::CONTENT_TYPE,
        HeaderValue::from_str(content_type).unwrap(),
    );
    response.headers_mut().insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&length.to_string()).unwrap(),
    );
    response
}

fn plain(status: StatusCode) -> Response {
    let mut response = Response::new(Body::empty());
    *response.status_mut() = status;
    response
}

fn source(upstream: &str) -> String {
    r#"
globalThis.__FP_SOURCE = {
  id: "local-demo",
  name: "本地示例源",
  version: "1.0.0",
  capabilities: ["feed", "search", "rank"],
  upstream: "__UPSTREAM__",
  headers: {"x-token": "abc"},
  ui: {
    navigation: [{title: "首页", items: [
      {title: "推荐", page: "home.feed", params: {channel: "hot"}}
    ]}],
    home_tabs: [{key: "hot", title: "热门", channel: "hot"}],
    labels: {feed_all: "全部"}
  },
  urls: {
    feed: (o) => `/feed?channel=${o.channel}&page=${o.page}&limit=${o.limit}`,
    search: (o) => `/search?q=${encodeURIComponent(o.q)}&page=${o.page}`,
    rank: (o) => `/rank?type=${o.type}&time=${o.time}`,
    new: (o) => `/new?gender=${o.gender}&page=${o.page}`,
    category: (o) => `/category?type=${o.type}&page=${o.page}`,
    hero: () => `/hero`,
    suggest: (o) => `/suggest?q=${encodeURIComponent(o.q)}`,
    detail: (o) => `/detail/${o.id}`,
    play: (o) => `/play/${o.item_id}?sid=${o.sid}&nid=${o.nid}`,
    categoryMeta: (o) => `/category?type=${o.type}`
  },
  parseList: (html, ctx) => {
    if (ctx && ctx.content_type === "comic_series") {
      if (ctx.update_status !== "finished" || ctx.category_dim_art_style !== "guofeng,shouhui" ||
          ctx.area !== "都市" || ctx.scene !== "comic_series" || ctx.type !== "短剧") {
        throw new Error("missing category filters: " + JSON.stringify(ctx));
      }
    }
    return JSON.parse(html);
  },
  parseRank: (html) => JSON.parse(html),
  parseDetail: (html) => JSON.parse(html),
  parsePlay: (html) => JSON.parse(html),
  parseHero: (html) => JSON.parse(html),
  parseSuggest: (html) => JSON.parse(html),
  parseCategoryMeta: (html, ctx) => {
    if (ctx.content_type === "comic_series" || ctx.genre === "comic_series") {
      return {groups: [
        {key: "content_type", title: "类型", options: [{id: "comic_series", label: "漫剧"}]},
        {key: "category_dim_art_style", title: "画风", options: [{id: "guofeng", label: "国风"}]}
      ]};
    }
    return {groups: [{key: "genre", title: "体裁", options: [{id: "ai_series", label: "AI剧"}]}]};
  },
  rankMeta: () => ({groups: [], defaults: {}})
};
"#
    .replace("__UPSTREAM__", upstream)
}

async fn load(origin: &Origin) -> LocalSource {
    LocalSource::load_source(&source(&origin.base))
        .await
        .unwrap()
}

#[tokio::test]
async fn loads_manifest_ui_and_catalog() {
    let origin = Origin::start(true).await;
    let source = load(&origin).await;
    assert_eq!(source.manifest().id, "local-demo");
    assert_eq!(source.manifest().name, "本地示例源");
    assert_eq!(source.manifest().version, "1.0.0");
    assert_eq!(source.ui().home_tabs.len(), 1);
    assert_eq!(
        source.ui().labels.get("feed_all").map(String::as_str),
        Some("全部")
    );

    let feed = source.feed("hot", "", 20).await.unwrap();
    assert_eq!(feed.items.len(), 1);
    assert_eq!(feed.items[0].id, "item-1");
    assert_eq!(feed.items[0].cover, "/cover.jpg");

    for page in [
        source.search("示例", "", 20).await.unwrap(),
        source.rank("movie", "", "", "", "", 20).await.unwrap(),
        source.new_items("2", "", 20).await.unwrap(),
        source.category("", &BTreeMap::new(), "", 20).await.unwrap(),
    ] {
        assert_eq!(page.items.len(), 1);
    }

    assert_eq!(source.hero().await.unwrap().len(), 1);
    assert_eq!(
        source.suggest("示例", 10).await.unwrap().words,
        vec!["示例".to_string()]
    );
    assert_eq!(source.tabs().await.len(), 1);
    assert!(source.rank_meta().await.unwrap().groups.is_empty());
}

#[tokio::test]
async fn category_and_meta_forward_all_selector_groups_and_refresh_by_scene() {
    let origin = Origin::start(true).await;
    let source = load(&origin).await;
    let filters = BTreeMap::from([
        ("content_type".to_string(), "comic_series".to_string()),
        ("update_status".to_string(), "finished".to_string()),
        (
            "category_dim_art_style".to_string(),
            "guofeng,shouhui".to_string(),
        ),
        ("category_dim_theme".to_string(), "都市".to_string()),
    ]);
    let page = source.category("短剧", &filters, "", 20).await.unwrap();
    assert_eq!(page.items.len(), 1);

    let comic = source.category_meta("短剧", &filters).await.unwrap();
    assert_eq!(
        comic
            .iter()
            .map(|group| group.key.as_str())
            .collect::<Vec<_>>(),
        ["content_type", "category_dim_art_style"]
    );
    let ai_filters = BTreeMap::from([
        ("content_type".to_string(), "ai_series".to_string()),
        ("genre".to_string(), "ai_series".to_string()),
    ]);
    let ai = source.category_meta("短剧", &ai_filters).await.unwrap();
    assert_eq!(
        ai.iter()
            .map(|group| group.key.as_str())
            .collect::<Vec<_>>(),
        ["genre"]
    );
    // Switching genre must not reuse the previous panel from the cache.
    let comic_again = source.category_meta("短剧", &filters).await.unwrap();
    assert_eq!(comic_again, comic);
}

#[tokio::test]
async fn detail_and_episodes_follow_the_dart_mapping() {
    let origin = Origin::start(true).await;
    let source = load(&origin).await;
    let detail = source.detail("item-1").await.unwrap();
    assert_eq!(detail.id, "item-1");
    assert_eq!(detail.episode_count, 2);
    assert_eq!(detail.tags, Vec::<String>::new());

    let episodes = source.episodes("item-1").await.unwrap();
    assert_eq!(episodes.episodes.len(), 2);
    assert_eq!(episodes.episodes[0].id, "item-1-1-101");
    assert_eq!(episodes.episodes[0].index, 1);
    assert_eq!(episodes.episodes[1].id, "item-1-1-102");
    assert_eq!(episodes.episodes[1].index, 2);
    assert_eq!(
        episodes.episodes[0]
            .extra
            .get("line_name")
            .and_then(Value::as_str),
        Some("线路1")
    );
}

#[tokio::test]
async fn play_registers_hls_and_serves_segments() {
    let origin = Origin::start(true).await;
    let source = load(&origin).await;
    let plan = source
        .play(&PlayRequest::new("item-1", "item-1-1-101"))
        .await
        .unwrap();
    assert_eq!(plan.episode_id, "item-1-1-101");
    assert_eq!(plan.next_episode_id, "item-1-1-102");
    assert_eq!(plan.streams.len(), 1);
    let stream = &plan.streams[0];
    assert_eq!(stream.quality, "720p");
    assert_eq!(stream.height, 720);
    assert!(stream.url.starts_with("http://127.0.0.1:"));
    assert!(stream.url.ends_with(".m3u8"));

    let client = reqwest::Client::new();
    let master = client.get(&stream.url).send().await.unwrap();
    assert_eq!(master.status(), StatusCode::OK);
    let body = master.text().await.unwrap();
    assert!(body.starts_with("#EXTM3U"), "{body}");
    let variant_path = body
        .lines()
        .find(|line| !line.trim().is_empty() && !line.trim_start().starts_with('#'))
        .unwrap()
        .to_string();

    let variant_url = format!(
        "{}://{}{}",
        url::Url::parse(&stream.url).unwrap().scheme(),
        url::Url::parse(&stream.url).unwrap().authority(),
        variant_path
    );

    let variant = client.get(&variant_url).send().await.unwrap();
    assert_eq!(variant.status(), StatusCode::OK);
    let variant_body = variant.text().await.unwrap();
    let segment_path = variant_body
        .lines()
        .find(|line| !line.trim().is_empty() && !line.trim_start().starts_with('#'))
        .unwrap()
        .to_string();
    let segment_url = format!(
        "{}://{}{}",
        url::Url::parse(&stream.url).unwrap().scheme(),
        url::Url::parse(&stream.url).unwrap().authority(),
        segment_path
    );
    let segment = client.get(&segment_url).send().await.unwrap();
    assert_eq!(segment.status(), StatusCode::OK);
    assert_eq!(
        segment.bytes().await.unwrap().as_ref(),
        &(0..=31).collect::<Vec<u8>>()
    );
}

#[tokio::test]
async fn dynamic_headers_are_evaluated_per_request() {
    let origin = Origin::start(true).await;
    let js = source(&origin.base).replace(
        r#"headers: {"x-token": "abc"},"#,
        r#"headers: (o) => ({"x-token": "abc"}),"#,
    );
    let source = LocalSource::load_source(&js).await.unwrap();
    let feed = source.feed("hot", "", 20).await.unwrap();
    assert_eq!(feed.items.len(), 1);
}

#[tokio::test]
async fn missing_headers_surface_an_upstream_error() {
    let origin = Origin::start(true).await;
    let js = source(&origin.base).replace(r#""x-token": "abc""#, r#""x-token": "wrong""#);
    let source = LocalSource::load_source(&js).await.unwrap();
    let error = source.feed("hot", "", 20).await.unwrap_err();
    assert_eq!(error.code, error_code::UPSTREAM_FAILED);
    assert!(error.message.contains("上游返回 403"));
}

#[tokio::test]
async fn direct_media_passes_non_hls_urls_through() {
    let origin = Origin::start(true).await;
    let js = source(&origin.base)
        .replace("capabilities:", "direct_media: true, capabilities:")
        .replace("/play/${o.item_id}", "/play-direct/${o.item_id}");
    let source = LocalSource::load_source(&js).await.unwrap();
    let plan = source
        .play(&PlayRequest::new("item-1", "item-1-1-101"))
        .await
        .unwrap();
    assert_eq!(plan.streams[0].url, origin.url("/video.mp4"));
}

#[tokio::test]
async fn no_lines_is_not_found() {
    let origin = Origin::start(true).await;
    let js = source(&origin.base).replace("/detail/${o.id}", "/detail-empty/${o.id}");
    let source = LocalSource::load_source(&js).await.unwrap();
    let error = source
        .play(&PlayRequest::new("item-1", "item-1-1-101"))
        .await
        .unwrap_err();
    assert_eq!(error.code, error_code::NOT_FOUND);
    assert_eq!(error.message, "没有可用播放线路");
}

#[tokio::test]
async fn an_invalid_source_is_rejected() {
    let error = LocalSource::load_source("globalThis.x = 1;")
        .await
        .err()
        .unwrap();
    assert!(error.message.contains("本地源缺少 __FP_SOURCE"));

    let error = LocalSource::load_source("throw new Error('boom')")
        .await
        .err()
        .unwrap();
    assert!(error.message.contains("本地源脚本执行失败"));
}

#[tokio::test]
async fn a_runaway_script_is_interrupted() {
    let origin = Origin::start(true).await;
    let js = source(&origin.base).replace(
        "feed: (o) => `/feed?channel=${o.channel}&page=${o.page}&limit=${o.limit}`,",
        "feed: (o) => { while (true) {} },",
    );
    let started = Instant::now();
    let source = LocalSource::load_source_with_timeout(&js, Duration::from_millis(150))
        .await
        .unwrap();
    let error = source.feed("hot", "", 20).await.unwrap_err();
    assert!(started.elapsed() < Duration::from_secs(5));
    assert!(error.message.contains("interrupted") || error.message.contains("超时"));
}

#[tokio::test]
async fn the_same_detail_page_is_cached() {
    let origin = Origin::start(true).await;
    let source = load(&origin).await;
    source.detail("item-1").await.unwrap();
    source.detail("item-1").await.unwrap();
    let hits = *origin
        .hits
        .lock()
        .unwrap()
        .get("/detail/item-1")
        .unwrap_or(&0);
    assert_eq!(hits, 1);
}
