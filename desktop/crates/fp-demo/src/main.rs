//! End-to-end demo of the Rust core.
//!
//! It starts two local servers — a SourceProtocol v1 gateway with canned data
//! and an "encrypted CDN" that serves the shared CENC fixture with Range
//! support — then drives the real `fp-protocol` client, the real loopback
//! decrypt server, and a real SQLite library. Every response is checked, and
//! the decrypted bytes must hash the same as the reference plaintext.
//!
//! ```text
//! cargo run -p fp-demo --release
//! ```

use std::error::Error;
use std::fs;
use std::net::Ipv4Addr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Instant;

use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode};
use axum::response::Response;
use axum::routing::{get, post};
use axum::{Json, Router};
use fp_media::DecryptServer;
use fp_protocol::{GatewayClient, PlayRequest};
use fp_store::{DownloadRecord, LibraryDb, SeriesRecord};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tokio::net::TcpListener;

fn fixture(name: &str) -> Vec<u8> {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("fixtures")
        .join(name);
    fs::read(&path).unwrap_or_else(|error| panic!("read {}: {error}", path.display()))
}

fn sha256_hex(bytes: &[u8]) -> String {
    Sha256::digest(bytes)
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

#[tokio::main]
async fn main() {
    match run().await {
        Ok(report) => {
            let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
                .join("../../bench")
                .join("e2e-report.json");
            if let Some(parent) = path.parent() {
                let _ = fs::create_dir_all(parent);
            }
            let text = serde_json::to_string_pretty(&report).unwrap();
            if let Err(error) = fs::write(&path, &text) {
                eprintln!("warning: could not write {}: {error}", path.display());
            }
            println!("{text}");
            if report["ok"] != Value::Bool(true) {
                std::process::exit(1);
            }
        }
        Err(error) => {
            eprintln!("error: {error}");
            std::process::exit(1);
        }
    }
}

async fn run() -> Result<Value, Box<dyn Error>> {
    let started = Instant::now();
    let mut steps: Vec<Value> = Vec::new();

    let encrypted = fixture("enc.mp4");
    let plain = fixture("plain.mp4");
    let key_hex = String::from_utf8(fixture("key.hex"))?.trim().to_string();
    let plain_hash = sha256_hex(&plain);

    // ---------------------------------------------------------- local servers

    let cdn_origin = start_cdn(encrypted.clone()).await?;
    let cdn_url = format!("{cdn_origin}/media.mp4");
    let gateway_origin = start_gateway(cdn_url.clone(), key_hex.clone()).await?;
    let client = GatewayClient::new(&gateway_origin, "fp-demo")?;

    // ------------------------------------------------------------- protocol

    let at = Instant::now();
    let sources = client.sources().await?;
    let source = sources.first().ok_or("gateway returned no sources")?;
    if source.id != "demo" || source.name != "Demo Source" {
        return Err(format!("unexpected source manifest: {source:?}").into());
    }
    steps.push(json!({
        "name": "gateway.sources",
        "ok": true,
        "ms": ms(at),
        "info": {"count": sources.len(), "id": source.id.clone(), "name": source.name.clone(),
                 "capabilities": source.capabilities.clone()}
    }));

    let at = Instant::now();
    let ui = client
        .ui("demo", &["home.feed", "detail", "player"])
        .await?;
    if ui.navigation.is_empty() || ui.home_tabs.is_empty() {
        return Err("ui manifest is missing navigation or home tabs".into());
    }
    steps.push(json!({
        "name": "protocol.ui",
        "ok": true,
        "ms": ms(at),
        "info": {"navigation": ui.navigation.len(), "home_tabs": ui.home_tabs.len(),
                 "label_feed_all": ui.labels.get("feed_all")}
    }));

    let at = Instant::now();
    let feed = client.feed("demo", Some("hot"), None, 20, false).await?;
    let first = feed.items.first().ok_or("empty feed")?;
    if !first.cover.starts_with(&gateway_origin) {
        return Err(format!("cover was not absolutized: {}", first.cover).into());
    }
    steps.push(json!({
        "name": "protocol.feed",
        "ok": true,
        "ms": ms(at),
        "info": {"items": feed.items.len(), "first_id": first.id.clone(),
                 "first_title": first.title.clone(), "cover_absolute": first.cover.clone()}
    }));

    let at = Instant::now();
    let detail = client.detail("demo", "item-1").await?;
    if detail.episode_count != 12 {
        return Err(format!("episode_cnt fallback failed: {}", detail.episode_count).into());
    }
    steps.push(json!({
        "name": "protocol.detail",
        "ok": true,
        "ms": ms(at),
        "info": {"id": detail.id.clone(), "episode_count": detail.episode_count,
                 "tags": detail.tags.clone()}
    }));

    let at = Instant::now();
    let episodes = client.episodes("demo", "item-1", None).await?;
    if episodes.episodes.len() != 2 {
        return Err(format!("expected 2 episodes, got {}", episodes.episodes.len()).into());
    }
    steps.push(json!({
        "name": "protocol.episodes",
        "ok": true,
        "ms": ms(at),
        "info": {"count": episodes.episodes.len(),
                 "ids": episodes.episodes.iter().map(|e| e.id.clone()).collect::<Vec<_>>()}
    }));

    // ------------------------------------------------------------ media plan

    let at = Instant::now();
    let plan = client
        .play("demo", &PlayRequest::new("item-1", "ep-1"))
        .await?;
    let stream = plan.best_stream().ok_or("play returned no streams")?;
    if stream.url != cdn_url || plan.decryption.key_hex != key_hex {
        return Err("play plan does not point at the encrypted fixture".into());
    }
    steps.push(json!({
        "name": "protocol.play",
        "ok": true,
        "ms": ms(at),
        "info": {"quality": stream.quality.clone(), "height": stream.height,
                 "algorithm": plan.decryption.algorithm.clone(),
                 "location": plan.decryption.location.clone(),
                 "duration_ms": plan.duration_ms}
    }));

    // ------------------------------------------------------- decrypt proxy

    let at = Instant::now();
    let proxy = DecryptServer::start().await?;
    let play_url = proxy
        .register(&stream.url, &plan.decryption.key_hex)
        .await?;
    steps.push(json!({
        "name": "decrypt.register",
        "ok": true,
        "ms": ms(at),
        "info": {"port": proxy.port(), "url": play_url}
    }));

    let at = Instant::now();
    let response = reqwest::get(&play_url).await?;
    let status = response.status();
    let body = response.bytes().await?;
    if status != StatusCode::OK || body.as_ref() != plain.as_slice() {
        return Err(format!(
            "decrypted body mismatch: status={status} bytes={} expected={}",
            body.len(),
            plain.len()
        )
        .into());
    }
    let decrypted_hash = sha256_hex(&body);
    steps.push(json!({
        "name": "decrypt.full",
        "ok": decrypted_hash == plain_hash,
        "ms": ms(at),
        "info": {"status": status.as_u16(), "bytes": body.len(),
                 "sha256": decrypted_hash, "matches_plain": decrypted_hash == plain_hash}
    }));

    let at = Instant::now();
    let ranged = reqwest::Client::new()
        .get(&play_url)
        .header(header::RANGE, "bytes=100-199")
        .send()
        .await?;
    let ranged_status = ranged.status();
    let ranged_body = ranged.bytes().await?;
    if ranged_status != StatusCode::PARTIAL_CONTENT || ranged_body.as_ref() != &plain[100..200] {
        return Err(format!("range mismatch: status={ranged_status}").into());
    }
    steps.push(json!({
        "name": "decrypt.range",
        "ok": true,
        "ms": ms(at),
        "info": {"status": ranged_status.as_u16(), "bytes": ranged_body.len(),
                 "range": "100-199", "content_range": "bytes 100-199/335"}
    }));

    // -------------------------------------------------------------- storage

    let at = Instant::now();
    let dir = tempfile::tempdir()?;
    let mut db = LibraryDb::open(dir.path().join("library.db"))?;
    let record = SeriesRecord {
        series_key: "demo|item-1".to_string(),
        title: detail.title.clone(),
        cover: detail.cover.clone(),
        source_id: "demo".to_string(),
        item_id: detail.id.clone(),
        episode_id: "ep-1".to_string(),
        episode_index: 1,
        position_sec: 33,
        duration_sec: 100,
        updated_at: "2026-12-02T00:00:00.000".to_string(),
        episode_count: detail.episode_count,
        finished: false,
        category: "短剧".to_string(),
    };
    db.record_playback(&record, 33, 100, false)?;
    let resume = db.episode_resume("demo|item-1", "ep-1")?;
    db.toggle_favorite(&record)?;
    let favorite = db.is_favorite("demo|item-1")?;
    db.add_download(&DownloadRecord {
        asset_id: "download-1".to_string(),
        series_key: record.series_key.clone(),
        title: record.title.clone(),
        path: "C:/tmp/ep-1.mp4".to_string(),
        bytes: plain.len() as i64,
        state: "done".to_string(),
        created_at: record.updated_at.clone(),
        episode_id: "ep-1".to_string(),
        episode_label: "第1集".to_string(),
        quality: "720p".to_string(),
        cover: record.cover.clone(),
        episode_index: 1,
        segments_done: 1,
        segments_total: 1,
    })?;
    let history = db.history()?;
    let downloads = db.downloads()?;
    if resume != 33 || !favorite || history.len() != 1 || downloads.len() != 1 {
        return Err("store round trip failed".into());
    }
    steps.push(json!({
        "name": "store.roundtrip",
        "ok": true,
        "ms": ms(at),
        "info": {"history": history.len(), "resume_sec": resume,
                 "favorite": favorite, "downloads": downloads.len(),
                 "playback_rate": db.playback_rate()?}
    }));
    db.close()?;

    let failed = steps
        .iter()
        .filter(|step| step["ok"] != Value::Bool(true))
        .count();
    Ok(json!({
        "ok": failed == 0,
        "steps": steps,
        "summary": {
            "steps": steps.len(),
            "failed": failed,
            "total_ms": ms(started)
        },
        "hashes": {
            "plain_sha256": plain_hash,
            "decrypted_sha256": decrypted_hash,
            "match": decrypted_hash == plain_hash
        },
        "environment": {
            "gateway": gateway_origin,
            "cdn": cdn_origin,
            "fixture_bytes": plain.len()
        }
    }))
}

fn ms(started: Instant) -> f64 {
    (started.elapsed().as_secs_f64() * 1000.0 * 1000.0).round() / 1000.0
}

// ------------------------------------------------------------------ gateway

#[derive(Clone)]
struct GatewayState {
    cdn_url: String,
    key_hex: String,
}

fn envelope(data: Value) -> Json<Value> {
    Json(json!({"code": 0, "message": "", "data": data}))
}

fn item_json() -> Value {
    json!({
        "id": "item-1",
        "title": "示例短剧",
        "cover": "/v1/demo/cover.jpg",
        "description": "用旧项目同一份 CENC fixture 演示整条客户端管线。",
        "type": "short_drama",
        "updated_at": "2026-12-01T00:00:00.000",
        "badges": ["更新至2集"],
        "tags": ["短剧", "示例"],
        "extra": {"episode_cnt": 12, "rating": "8.9"}
    })
}

async fn start_gateway(cdn_url: String, key_hex: String) -> Result<String, Box<dyn Error>> {
    let state = GatewayState { cdn_url, key_hex };
    let app = Router::new()
        .route(
            "/v1/meta",
            get(|| async { envelope(json!({"name": "freeplayer-demo"})) }),
        )
        .route(
            "/v1/sources",
            get(|| async {
                envelope(json!({"sources": [{
                    "id": "demo",
                    "name": "Demo Source",
                    "protocol": "1",
                    "capabilities": ["feed", "search", "rank", "comments"],
                    "endpoints": {}
                }]}))
            }),
        )
        .route(
            "/v1/demo/ui",
            get(|| async {
                envelope(json!({
                    "navigation": [{"title": "首页", "items": [
                        {"title": "推荐", "page": "home.feed", "params": {"channel": "hot"}}
                    ]}],
                    "home_tabs": [{"key": "hot", "title": "热门", "channel": "hot"}],
                    "labels": {"feed_all": "全部"}
                }))
            }),
        )
        .route(
            "/v1/demo/feed",
            get(
                |axum::extract::Query(query): axum::extract::Query<
                    std::collections::HashMap<String, String>,
                >| async move {
                    let channel = query.get("channel").cloned().unwrap_or_default();
                    envelope(json!({
                        "items": [item_json()],
                        "next": "",
                        "total": 1,
                        "channel": channel
                    }))
                },
            ),
        )
        .route(
            "/v1/demo/detail/{id}",
            get(|Path(id): Path<String>| async move {
                let mut item = item_json();
                item["id"] = json!(id);
                envelope(item)
            }),
        )
        .route(
            "/v1/demo/episodes/{id}",
            get(|| async {
                envelope(json!({"episodes": [
                    {"id": "ep-1", "index": 1, "title": "第1集", "duration_sec": 61},
                    {"id": "ep-2", "index": 2, "title": "第2集", "duration_sec": 62}
                ], "next": ""}))
            }),
        )
        .route(
            "/v1/demo/play",
            post(|State(state): State<GatewayState>| async move {
                envelope(json!({
                    "item_id": "item-1",
                    "episode_id": "ep-1",
                    "streams": [{
                        "id": "s1",
                        "quality": "720p",
                        "height": 720,
                        "width": 1280,
                        "codec": "hevc",
                        "container": "mp4",
                        "url": state.cdn_url
                    }],
                    "decryption": {
                        "required": true,
                        "algorithm": "cenc-aes-ctr",
                        "location": "client",
                        "key_hex": state.key_hex
                    },
                    "duration_ms": 61000,
                    "next_episode_id": "ep-2"
                }))
            }),
        )
        .route(
            "/v1/demo/progress",
            post(|| async { envelope(json!({"id": "progress-1"})) }),
        )
        .route(
            "/v1/demo/stats",
            get(|| async {
                envelope(json!({"stats": {"item-1": {"episode_cnt": "2", "liked": true}}}))
            }),
        )
        .route(
            "/v1/demo/danmaku",
            get(|| async { envelope(json!({"items": [], "has_more": false})) }),
        )
        .with_state(state);

    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?;
    let addr = listener.local_addr()?;
    tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    Ok(format!("http://{addr}"))
}

// ---------------------------------------------------------------------- cdn

async fn start_cdn(data: Vec<u8>) -> Result<String, Box<dyn Error>> {
    let app = Router::new()
        .route("/media.mp4", get(cdn_get).head(cdn_head))
        .with_state(Arc::new(data));
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await?;
    let addr = listener.local_addr()?;
    tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    Ok(format!("http://{addr}"))
}

async fn cdn_head(State(data): State<Arc<Vec<u8>>>) -> Response {
    // Hyper derives Content-Length from the body and drops the body for HEAD.
    Response::new(Body::from(data.to_vec()))
}

async fn cdn_get(State(data): State<Arc<Vec<u8>>>, method: Method, headers: HeaderMap) -> Response {
    if method == Method::HEAD {
        return cdn_head(State(data)).await;
    }
    let range = headers
        .get(header::RANGE)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| parse_range(value, data.len()));
    match range {
        Some((start, end)) => {
            let mut response = Response::new(Body::from(data[start..=end].to_vec()));
            *response.status_mut() = StatusCode::PARTIAL_CONTENT;
            response.headers_mut().insert(
                header::CONTENT_RANGE,
                HeaderValue::from_str(&format!("bytes {start}-{end}/{}", data.len())).unwrap(),
            );
            response
        }
        None => Response::new(Body::from(data.to_vec())),
    }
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
