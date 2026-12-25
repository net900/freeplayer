//! Live end-to-end probe against a real SourceProtocol gateway (Hongguo).
//!
//! ```text
//! fp-real --base http://127.0.0.1:8787
//! fp-real --base http://127.0.0.1:8787 --full --report bench/e2e-real.json
//! ```
//!
//! It deliberately uses only the public protocol: sources → UI → feed → detail
//! → episodes → play → media. With `api.client_decrypt: true` on the gateway,
//! the plan carries the CDN URL and content key and this binary decrypts real
//! samples through `fp-media`/`fp-cenc`, including the loopback decrypt server.

use std::error::Error;
use std::path::{Path, PathBuf};
use std::time::Instant;

use clap::Parser;
use fp_media::{DecryptServer, MediaSource};
use fp_protocol::{GatewayClient, Item, MediaPlan, PlayRequest};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

#[derive(Debug, Parser)]
#[command(
    name = "fp-real",
    about = "Live Hongguo / SourceProtocol end-to-end probe"
)]
struct Args {
    /// Gateway origin.
    #[arg(long, default_value = "http://127.0.0.1:8787")]
    base: String,
    /// Source id; defaults to the first source the gateway advertises.
    #[arg(long)]
    source: Option<String>,
    /// Item id; defaults to the first feed card.
    #[arg(long)]
    item: Option<String>,
    /// Episode id; defaults to the first episode.
    #[arg(long)]
    episode: Option<String>,
    /// Decrypt the whole episode and hash it (slower, tens of MB).
    #[arg(long)]
    full: bool,
    /// Where to write the JSON report.
    #[arg(long, default_value = "bench/e2e-real.json")]
    report: PathBuf,
}

fn ms(started: Instant) -> f64 {
    (started.elapsed().as_secs_f64() * 1000.0).round()
}

fn sha256(data: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(data);
    format!("{:x}", hasher.finalize())
}

fn mask_key(hex: &str) -> String {
    let visible: String = hex.chars().take(8).collect();
    if hex.len() > 8 {
        format!("{visible}…")
    } else {
        visible
    }
}

/// Top-level ISO-BMFF box types present in the first bytes of the plaintext.
fn top_boxes(data: &[u8]) -> Vec<String> {
    let mut out = Vec::new();
    let mut at = 0usize;
    while at + 8 <= data.len() && out.len() < 12 {
        let size =
            u32::from_be_bytes([data[at], data[at + 1], data[at + 2], data[at + 3]]) as usize;
        let name = String::from_utf8_lossy(&data[at + 4..at + 8]).to_string();
        out.push(name);
        if size < 8 || at + size > data.len() {
            break;
        }
        at += size;
    }
    out
}

fn contains(data: &[u8], needle: &[u8]) -> bool {
    data.windows(needle.len()).any(|window| window == needle)
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn Error>> {
    let args = Args::parse();
    let started = Instant::now();
    let client = GatewayClient::new(&args.base, "freeplayer2")?;

    let meta_started = Instant::now();
    let meta = client.meta().await?;
    let meta_ms = ms(meta_started);

    let sources_started = Instant::now();
    let sources = client.sources().await?;
    let sources_ms = ms(sources_started);
    let source = match &args.source {
        Some(id) => sources
            .iter()
            .find(|source| &source.id == id)
            .ok_or_else(|| format!("source {id} not advertised by gateway"))?
            .clone(),
        None => sources
            .first()
            .ok_or("gateway returned no sources")?
            .clone(),
    };
    let source_id = source.id.clone();

    let ui_started = Instant::now();
    let _ui = client
        .ui(&source_id, &["home.feed", "search", "detail", "player"])
        .await?;
    let ui_ms = ms(ui_started);

    let feed_started = Instant::now();
    let feed = client.feed(&source_id, None, None, 12, false).await?;
    let feed_ms = ms(feed_started);
    let item = match &args.item {
        Some(id) => client.detail(&source_id, id).await?,
        None => feed
            .items
            .first()
            .cloned()
            .ok_or("feed returned no items")?,
    };
    let item_id = item.id.clone();

    let detail_started = Instant::now();
    let detail: Item = client.detail(&source_id, &item_id).await?;
    let detail_ms = ms(detail_started);

    let episodes_started = Instant::now();
    let episode_page = client.episodes(&source_id, &item_id, None).await?;
    let episodes_ms = ms(episodes_started);
    let episode = match &args.episode {
        Some(id) => episode_page
            .episodes
            .iter()
            .find(|episode| &episode.id == id)
            .ok_or_else(|| format!("episode {id} not in the episode list"))?
            .clone(),
        None => episode_page
            .episodes
            .first()
            .cloned()
            .ok_or("episode list is empty")?,
    };

    let play_started = Instant::now();
    let plan: MediaPlan = client
        .play(
            &source_id,
            &PlayRequest::new(item_id.clone(), episode.id.clone()),
        )
        .await?;
    let play_ms = ms(play_started);

    let stream = plan
        .best_stream()
        .cloned()
        .ok_or("play plan has no streams")?;
    let spec = stream
        .decryption
        .clone()
        .filter(|spec| spec.required)
        .unwrap_or_else(|| plan.decryption.clone());

    let mut report = json!({
        "ok": false,
        "base": args.base,
        "gateway": meta,
        "source": {"id": source.id, "name": source.name},
        "feed": {
            "items": feed.items.len(),
            "first_title": feed.items.first().map(|item| item.title.clone()),
        },
        "detail": {
            "item_id": item_id,
            "title": detail.title,
            "episode_count": detail.episode_count,
            "tags": detail.tags,
        },
        "episodes": {"count": episode_page.episodes.len()},
        "play": {
            "episode_id": episode.id,
            "episode_title": episode.title,
            "quality": stream.quality,
            "codec": stream.codec,
            "width": stream.width,
            "height": stream.height,
            "bandwidth": stream.bandwidth,
            "url_host": url_host(&stream.url),
            "decryption": {
                "location": spec.location,
                "algorithm": spec.algorithm,
                "required": spec.required,
                "key": mask_key(&spec.key_hex),
            },
        },
        "timings_ms": {
            "meta": meta_ms,
            "sources": sources_ms,
            "ui": ui_ms,
            "feed": feed_ms,
            "detail": detail_ms,
            "episodes": episodes_ms,
            "play": play_ms,
        },
    });

    let ok;
    if spec.required && !spec.key_hex.is_empty() {
        let media_started = Instant::now();
        let mut media = MediaSource::open(&stream.url, &spec.key_hex).await?;
        let open_ms = ms(media_started);
        let index = media.index().clone();
        let size = media.size();

        let prefix_len = size.clamp(1, 1 << 20);
        let prefix_started = Instant::now();
        let prefix = media.read_range(0, prefix_len - 1).await?;
        let prefix_ms = ms(prefix_started);
        let boxes = top_boxes(&prefix);
        let prefix_sha = sha256(&prefix);

        let server_started = Instant::now();
        let server = DecryptServer::start().await?;
        let loopback = server.register(&stream.url, &spec.key_hex).await?;
        let response = reqwest::Client::new()
            .get(&loopback)
            .header(reqwest::header::RANGE, "bytes=0-65535")
            .send()
            .await?;
        let status = response.status().as_u16();
        let content_range = response
            .headers()
            .get(reqwest::header::CONTENT_RANGE)
            .and_then(|value| value.to_str().ok())
            .unwrap_or_default()
            .to_string();
        let body = response.bytes().await?;
        let compare = prefix.len().min(body.len()).min(65_536);
        let loopback_match = compare > 0 && prefix[..compare] == body[..compare];
        let server_ms = ms(server_started);

        let full = if args.full {
            let full_started = Instant::now();
            let plain = media.read_all().await?;
            json!({
                "bytes": plain.len(),
                "sha256": sha256(&plain),
                "boxes": top_boxes(&plain),
                "encv_present": contains(&plain, b"encv"),
                "has_hvc1": contains(&plain, b"hvc1"),
                "ms": ms(full_started),
            })
        } else {
            Value::Null
        };

        let prefix_path = args
            .report
            .parent()
            .unwrap_or_else(|| Path::new("."))
            .join("real-media-prefix.mp4");
        if let Some(parent) = prefix_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let _ = std::fs::write(&prefix_path, &prefix);

        ok = status == 206 && loopback_match && !boxes.is_empty();
        report["media"] = json!({
            "url_host": url_host(&stream.url),
            "file_size": size,
            "samples": index.samples.len(),
            "rewrites": index.rewrites.len(),
            "moov_end": index.moov_end,
            "rewrite_list": index.rewrites.iter().map(|r| json!({
                "offset": r.offset,
                "value": String::from_utf8_lossy(&r.value),
            })).collect::<Vec<_>>(),
            "open_ms": open_ms,
        });
        report["decrypt"] = json!({
            "prefix_bytes": prefix.len(),
            "prefix_sha256": prefix_sha,
            "prefix_boxes": boxes,
            "prefix_has_hvc1": contains(&prefix, b"hvc1"),
            "prefix_has_encv": contains(&prefix, b"encv"),
            "read_ms": prefix_ms,
            "full": full,
            "prefix_file": prefix_path.to_string_lossy(),
        });
        report["loopback"] = json!({
            "status": status,
            "content_range": content_range,
            "bytes": body.len(),
            "prefix_match": loopback_match,
            "ms": server_ms,
        });
    } else {
        // Server-side decryption: the plan URL is the gateway asset endpoint.
        let started = Instant::now();
        let response = reqwest::Client::new()
            .get(&stream.url)
            .header(reqwest::header::RANGE, "bytes=0-65535")
            .send()
            .await?;
        let status = response.status().as_u16();
        let content_range = response
            .headers()
            .get(reqwest::header::CONTENT_RANGE)
            .and_then(|value| value.to_str().ok())
            .unwrap_or_default()
            .to_string();
        let body = response.bytes().await?;
        ok = (status == 206 || status == 200) && !body.is_empty();
        report["asset"] = json!({
            "status": status,
            "content_range": content_range,
            "bytes": body.len(),
            "boxes": top_boxes(&body),
            "ms": ms(started),
        });
    }

    report["ok"] = json!(ok);
    report["total_ms"] = json!(ms(started));
    if let Some(parent) = args.report.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::write(&args.report, serde_json::to_vec_pretty(&report)?)?;

    println!("{}", serde_json::to_string_pretty(&report)?);
    if !ok {
        return Err("probe checks failed".into());
    }
    println!("\nreport written to {}", args.report.display());
    Ok(())
}

fn url_host(url: &str) -> String {
    url::Url::parse(url)
        .ok()
        .and_then(|url| url.host_str().map(str::to_string))
        .unwrap_or_else(|| "invalid".to_string())
}
