//! Comparison benchmarks for the Rust core.
//!
//! - CENC decrypt/index: Rust (`fp-cenc`) vs the legacy `cenc_decrypt.dll`
//!   built from the old C++ source, on the same fixture and key.
//! - SourceProtocol DTO parsing: Rust (`fp-protocol`) vs the original Dart
//!   `models.dart` (a byte-for-byte copy under `bench/dart`), on the same
//!   generated payload.
//! - Media pipeline: `fp-media` read_all and the loopback decrypt server.
//! - Store: `fp-store` playback ticks.
//!
//! ```text
//! cargo run -p fp-bench --release
//! ```

use std::error::Error;
use std::fs;
use std::hint::black_box;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::Arc;
use std::time::Instant;

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::response::Response;
use axum::routing::get;
use axum::Router;
use fp_media::{DecryptServer, MediaSource};
use fp_protocol::ItemPage;
use fp_store::{LibraryDb, SeriesRecord};
use serde_json::{json, Value};
use tokio::net::TcpListener;

const CENC_DECRYPT_ITERS: usize = 50_000;
const CENC_PARSE_ITERS: usize = 10_000;
const PROTOCOL_ITERS: usize = 200;
const PROTOCOL_ROUNDS: usize = 5;
const MEDIA_LIB_ITERS: usize = 500;
const MEDIA_HTTP_ITERS: usize = 300;
const STORE_ITERS: usize = 5_000;

#[tokio::main]
async fn main() {
    if let Err(error) = run().await {
        eprintln!("error: {error}");
        std::process::exit(1);
    }
}

async fn run() -> Result<(), Box<dyn Error>> {
    let root = workspace_root();
    let bench_dir = root.join("bench");
    fs::create_dir_all(&bench_dir)?;

    let fixtures = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("fixtures");
    let encrypted = fs::read(fixtures.join("enc.mp4"))?;
    let plain = fs::read(fixtures.join("plain.mp4"))?;
    let key_hex = String::from_utf8(fs::read(fixtures.join("key.hex"))?)?
        .trim()
        .to_string();
    let key = fp_media::key_from_hex(&key_hex).ok_or("invalid fixture key")?;

    let payload_path = bench_dir.join("items.json");
    let payload = generate_payload(&payload_path, 1000)?;
    let payload_text = fs::read_to_string(&payload_path)?;

    let legacy_dll = std::env::var("FP_LEGACY_CENC_DLL")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("E:/free_player/native/cenc/build/cenc_decrypt.dll"));

    let cenc = bench_cenc(
        &encrypted,
        &plain,
        &key,
        &legacy_dll,
        CENC_DECRYPT_ITERS,
        CENC_PARSE_ITERS,
    );
    let protocol_rust = bench_protocol(&payload_text, PROTOCOL_ITERS);
    let protocol_dart = bench_dart(&root, &payload_path, PROTOCOL_ITERS);
    let media = bench_media(&encrypted, &plain, &key_hex).await;
    let store = bench_store(STORE_ITERS);

    let rust_ok = cenc["equal_plain"] == Value::Bool(true);
    let dart_ok = protocol_dart["skipped"].is_null()
        && protocol_dart["ops_per_sec"].as_f64().unwrap_or(0.0) > 0.0;
    let media_ok = media["matches_plain"] == Value::Bool(true);

    let report = json!({
        "ok": rust_ok && dart_ok && media_ok,
        "environment": {
            "os": std::env::consts::OS,
            "arch": std::env::consts::ARCH,
            "rustc": command_version("rustc", &["--version"]),
            "dart": dart_version(),
            "fixture_bytes": encrypted.len(),
            "legacy_dll": legacy_dll.display().to_string(),
        },
        "payload": {
            "path": payload_path.display().to_string(),
            "bytes": payload_text.len(),
            "items": payload,
            "iterations": PROTOCOL_ITERS,
        },
        "cenc": cenc,
        "protocol": {"rust": protocol_rust, "dart": protocol_dart},
        "media": media,
        "store": store,
        "binaries": binary_sizes(&root),
        "commands": {
            "demo": "cargo run -p fp-demo --release",
            "bench": "cargo run -p fp-bench --release",
            "tests": "cargo test --workspace",
            "lint": "cargo clippy --workspace --all-targets"
        }
    });

    let path = bench_dir.join("results.json");
    let text = serde_json::to_string_pretty(&report)?;
    fs::write(&path, &text)?;
    println!("{text}");
    if report["ok"] != Value::Bool(true) {
        return Err("benchmark self-check failed".into());
    }
    eprintln!("\nwrote {}", path.display());
    Ok(())
}

fn workspace_root() -> PathBuf {
    let manifest = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    manifest
        .parent()
        .and_then(Path::parent)
        .expect("workspace root")
        .to_path_buf()
}

fn command_version(program: &str, args: &[&str]) -> String {
    Command::new(program)
        .args(args)
        .output()
        .map(|output| {
            let text = format!(
                "{}{}",
                String::from_utf8_lossy(&output.stdout),
                String::from_utf8_lossy(&output.stderr)
            );
            text.lines().next().unwrap_or("").trim().to_string()
        })
        .unwrap_or_else(|_| "not found".to_string())
}

/// On Windows `dart` is `dart.bat`, which CreateProcess cannot start
/// directly; the Flutter SDK ships both a shell script and a batch file.
fn dart_command() -> Command {
    let mut command = Command::new("cmd");
    command.arg("/C").arg("dart");
    command
}

fn dart_version() -> String {
    dart_command()
        .arg("--version")
        .output()
        .map(|output| {
            let text = format!(
                "{}{}",
                String::from_utf8_lossy(&output.stdout),
                String::from_utf8_lossy(&output.stderr)
            );
            text.lines().next().unwrap_or("").trim().to_string()
        })
        .unwrap_or_else(|_| "not found".to_string())
}

fn ns_per_op(elapsed: std::time::Duration, iterations: usize) -> f64 {
    elapsed.as_nanos() as f64 / iterations as f64
}

// ------------------------------------------------------------------ payload

fn generate_payload(path: &Path, count: usize) -> Result<usize, Box<dyn Error>> {
    let items: Vec<Value> = (0..count)
        .map(|i| {
            json!({
                "id": format!("item-{i:04}"),
                "title": format!("示例短剧 第{i}部 都市逆袭 全集解说"),
                "cover": format!("/v1/demo/cover/{i}.jpg"),
                "description": "一个用于解析基准的较长描述，包含中文与 ASCII text。".repeat(2),
                "type": "short_drama",
                "updated_at": "2026-12-01T12:00:00.000",
                "episode_count": 80 + (i % 20),
                "badges": ["更新至80集", "热播", "独播"],
                "tags": ["短剧", "都市", "逆袭", "甜宠"],
                "extra": {
                    "episode_cnt": 80 + (i % 20),
                    "rating": "8.9",
                    "rank": i,
                    "nested": {"a": i, "b": "x"}
                }
            })
        })
        .collect();
    let page = json!({"items": items, "next": "", "total": count});
    fs::write(path, serde_json::to_string(&page)?)?;
    Ok(count)
}

// --------------------------------------------------------------------- CENC

fn bench_cenc(
    encrypted: &[u8],
    plain: &[u8],
    key: &[u8],
    dll_path: &Path,
    decrypt_iters: usize,
    parse_iters: usize,
) -> Value {
    let index = fp_cenc::parse_index(encrypted, encrypted.len() as i64).unwrap();
    let mut buffer = encrypted.to_vec();
    index.decrypt_window(&mut buffer, 0, key).unwrap();
    index.apply_rewrites(&mut buffer, 0);
    let equal_plain = buffer == plain;

    let started = Instant::now();
    for _ in 0..decrypt_iters {
        buffer.copy_from_slice(encrypted);
        index.decrypt_window(&mut buffer, 0, key).unwrap();
        index.apply_rewrites(&mut buffer, 0);
        black_box(&buffer);
    }
    let rust_decrypt_ns = ns_per_op(started.elapsed(), decrypt_iters);

    let started = Instant::now();
    for _ in 0..parse_iters {
        let parsed = fp_cenc::parse_index(encrypted, encrypted.len() as i64).unwrap();
        black_box(parsed);
    }
    let rust_parse_ns = ns_per_op(started.elapsed(), parse_iters);

    let legacy = match bench_legacy_dll(dll_path, encrypted, plain, key, decrypt_iters, parse_iters)
    {
        Ok(value) => value,
        Err(error) => json!({"skipped": error.to_string(), "path": dll_path.display().to_string()}),
    };

    json!({
        "fixture_bytes": encrypted.len(),
        "decrypt_iterations": decrypt_iters,
        "parse_iterations": parse_iters,
        "equal_plain": equal_plain,
        "rust": {
            "decrypt_ns": rust_decrypt_ns,
            "parse_ns": rust_parse_ns,
            "decrypt_per_sec": 1e9 / rust_decrypt_ns,
        },
        "legacy_cpp": legacy,
    })
}

fn bench_legacy_dll(
    path: &Path,
    encrypted: &[u8],
    plain: &[u8],
    key: &[u8],
    decrypt_iters: usize,
    parse_iters: usize,
) -> Result<Value, Box<dyn Error>> {
    type Create = unsafe extern "C" fn(*const u8, i32, i64, i64) -> *mut std::ffi::c_void;
    type Free = unsafe extern "C" fn(*mut std::ffi::c_void);
    type Decrypt =
        unsafe extern "C" fn(*mut std::ffi::c_void, *const u8, i32, *mut u8, i32, i64) -> i32;

    unsafe {
        let library = libloading::Library::new(path)?;
        let create: libloading::Symbol<Create> = library.get(b"fp_cenc_index_create\0")?;
        let free: libloading::Symbol<Free> = library.get(b"fp_cenc_index_free\0")?;
        let decrypt: libloading::Symbol<Decrypt> = library.get(b"fp_cenc_decrypt\0")?;

        let handle = create(
            encrypted.as_ptr(),
            encrypted.len() as i32,
            0,
            encrypted.len() as i64,
        );
        if handle.is_null() {
            return Err("fp_cenc_index_create returned null".into());
        }

        let mut buffer = encrypted.to_vec();
        let rc = decrypt(
            handle,
            key.as_ptr(),
            key.len() as i32,
            buffer.as_mut_ptr(),
            buffer.len() as i32,
            0,
        );
        if rc != 0 {
            free(handle);
            return Err(format!("fp_cenc_decrypt returned {rc}").into());
        }
        let equal_plain = buffer == plain;

        let started = Instant::now();
        for _ in 0..decrypt_iters {
            buffer.copy_from_slice(encrypted);
            let rc = decrypt(
                handle,
                key.as_ptr(),
                key.len() as i32,
                buffer.as_mut_ptr(),
                buffer.len() as i32,
                0,
            );
            if rc != 0 {
                free(handle);
                return Err(format!("fp_cenc_decrypt returned {rc}").into());
            }
            black_box(&buffer);
        }
        let decrypt_ns = ns_per_op(started.elapsed(), decrypt_iters);

        let started = Instant::now();
        for _ in 0..parse_iters {
            let index = create(
                encrypted.as_ptr(),
                encrypted.len() as i32,
                0,
                encrypted.len() as i64,
            );
            black_box(index);
            if !index.is_null() {
                free(index);
            }
        }
        let parse_ns = ns_per_op(started.elapsed(), parse_iters);

        free(handle);
        Ok(json!({
            "decrypt_ns": decrypt_ns,
            "parse_ns": parse_ns,
            "decrypt_per_sec": 1e9 / decrypt_ns,
            "equal_plain": equal_plain,
            "path": path.display().to_string(),
        }))
    }
}

// ----------------------------------------------------------------- protocol

/// Time `rounds` repetitions of `op` and return the fastest one.
fn best_round(rounds: usize, mut op: impl FnMut()) -> std::time::Duration {
    let mut best = std::time::Duration::MAX;
    for _ in 0..rounds {
        let started = Instant::now();
        op();
        best = best.min(started.elapsed());
    }
    best
}

fn bench_protocol(payload: &str, iterations: usize) -> Value {
    let value: Value = serde_json::from_str(payload).unwrap();

    for _ in 0..10 {
        let page = ItemPage::parse(payload).unwrap();
        black_box(page);
    }

    // Primary metric: one pass straight into the DTOs, like `jsonDecode` +
    // `ItemPage.fromJson` on the Dart side but without the intermediate map
    // tree. `ItemPage::parse` uses the lenient `Deserialize` impls.
    //
    // Each path runs several rounds and the report keeps the fastest round:
    // a busy desktop can otherwise shift a 1-2 s window by 2x, which swamps
    // the difference being measured. The Dart script uses the same rule.
    let total = best_round(PROTOCOL_ROUNDS, || {
        for _ in 0..iterations {
            black_box(ItemPage::parse(payload).unwrap());
        }
    });

    // The old two-step path, kept so the report shows the improvement.
    let legacy = best_round(PROTOCOL_ROUNDS, || {
        for _ in 0..iterations {
            let parsed: Value = serde_json::from_str(payload).unwrap();
            black_box(ItemPage::from_json(&parsed));
        }
    });

    let json_only = best_round(PROTOCOL_ROUNDS, || {
        for _ in 0..iterations {
            black_box(serde_json::from_str::<Value>(payload).unwrap());
        }
    });

    let model_only = best_round(PROTOCOL_ROUNDS, || {
        for _ in 0..iterations {
            black_box(ItemPage::from_json(&value));
        }
    });

    let same_output = ItemPage::parse(payload).unwrap() == ItemPage::from_json(&value);

    let micros = total.as_secs_f64() * 1e6;
    let legacy_micros = legacy.as_secs_f64() * 1e6;
    json!({
        "n": iterations,
        "rounds": PROTOCOL_ROUNDS,
        "items": value["items"].as_array().map(Vec::len).unwrap_or(0),
        "bytes": payload.len(),
        "total_ms": micros / 1000.0,
        "ops_per_sec": iterations as f64 * 1e6 / micros,
        "mb_per_sec": payload.len() as f64 * iterations as f64 / (micros / 1e6) / (1024.0 * 1024.0),
        "same_output": same_output,
        "legacy_total_ms": legacy_micros / 1000.0,
        "legacy_ops_per_sec": iterations as f64 * 1e6 / legacy_micros,
        "json_only_ms": json_only.as_secs_f64() * 1000.0,
        "model_only_ms": model_only.as_secs_f64() * 1000.0,
    })
}

fn bench_dart(root: &Path, payload: &Path, iterations: usize) -> Value {
    let script = root.join("bench/dart/parse_bench.dart");
    if !script.exists() {
        return json!({"skipped": "bench/dart/parse_bench.dart not found"});
    }
    let executable = root.join("bench/dart/parse_bench.exe");

    let compiled = dart_command()
        .args([
            "compile",
            "exe",
            script.to_str().unwrap_or(""),
            "-o",
            executable.to_str().unwrap_or(""),
        ])
        .current_dir(root)
        .output();

    let (mode, output) = match compiled {
        Ok(result) if result.status.success() => (
            "aot",
            Command::new(&executable)
                .arg(payload)
                .arg(iterations.to_string())
                .output(),
        ),
        _ => (
            "jit",
            dart_command()
                .arg("run")
                .arg(&script)
                .arg(payload)
                .arg(iterations.to_string())
                .current_dir(root)
                .output(),
        ),
    };

    let output = match output {
        Ok(output) if output.status.success() => output,
        Ok(output) => {
            return json!({
                "skipped": "dart benchmark failed",
                "mode": mode,
                "stderr": String::from_utf8_lossy(&output.stderr).trim(),
            })
        }
        Err(error) => return json!({"skipped": error.to_string(), "mode": mode}),
    };

    let stdout = String::from_utf8_lossy(&output.stdout);
    let parsed = stdout
        .lines()
        .rev()
        .find(|line| line.trim_start().starts_with('{'))
        .and_then(|line| serde_json::from_str::<Value>(line).ok());
    match parsed {
        Some(mut value) => {
            value["mode"] = json!(mode);
            value["dart"] = json!(dart_version());
            value
        }
        None => json!({
            "skipped": "could not parse dart output",
            "mode": mode,
            "stdout": stdout.trim(),
        }),
    }
}

// -------------------------------------------------------------------- media

async fn bench_media(encrypted: &[u8], plain: &[u8], key_hex: &str) -> Value {
    let cdn = match start_cdn(encrypted.to_vec()).await {
        Ok(origin) => origin,
        Err(error) => return json!({"error": error.to_string()}),
    };
    let url = format!("{cdn}/media.mp4");

    let mut media = match MediaSource::open(&url, key_hex).await {
        Ok(media) => media,
        Err(error) => return json!({"error": error.to_string()}),
    };
    let first = media.read_all().await.unwrap_or_default();
    let matches_plain = first == plain;

    let started = Instant::now();
    for _ in 0..MEDIA_LIB_ITERS {
        black_box(media.read_all().await.unwrap_or_default());
    }
    let library_ns = ns_per_op(started.elapsed(), MEDIA_LIB_ITERS);

    let proxy = match DecryptServer::start().await {
        Ok(proxy) => proxy,
        Err(error) => return json!({"error": error.to_string()}),
    };
    let proxy_url = match proxy.register(&url, key_hex).await {
        Ok(url) => url,
        Err(error) => return json!({"error": error.to_string()}),
    };
    let client = reqwest::Client::new();

    // Warm the loopback connection and the proxy's caches.
    let _ = client.get(&proxy_url).send().await;

    let started = Instant::now();
    for _ in 0..MEDIA_HTTP_ITERS {
        match client.get(&proxy_url).send().await {
            Ok(response) => {
                black_box(response.bytes().await.unwrap_or_default());
            }
            Err(error) => return json!({"error": error.to_string()}),
        }
    }
    let http_ns = ns_per_op(started.elapsed(), MEDIA_HTTP_ITERS);

    json!({
        "bytes": plain.len(),
        "matches_plain": matches_plain,
        "library": {
            "iterations": MEDIA_LIB_ITERS,
            "ns": library_ns,
            "per_sec": 1e9 / library_ns,
        },
        "proxy_http": {
            "iterations": MEDIA_HTTP_ITERS,
            "ns": http_ns,
            "per_sec": 1e9 / http_ns,
            "url": proxy_url,
        }
    })
}

async fn start_cdn(data: Vec<u8>) -> Result<String, Box<dyn Error>> {
    let app = Router::new()
        .route("/media.mp4", get(cdn_get).head(cdn_head))
        .with_state(Arc::new(data));
    let listener = TcpListener::bind(("127.0.0.1", 0)).await?;
    let addr = listener.local_addr()?;
    tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });
    Ok(format!("http://{addr}"))
}

async fn cdn_head(State(data): State<Arc<Vec<u8>>>) -> Response {
    Response::new(Body::from(data.to_vec()))
}

async fn cdn_get(State(data): State<Arc<Vec<u8>>>, headers: HeaderMap) -> Response {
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

// -------------------------------------------------------------------- store

fn bench_store(iterations: usize) -> Value {
    let dir = tempfile::tempdir().unwrap();
    let mut db = LibraryDb::open(dir.path().join("bench.db")).unwrap();
    let started = Instant::now();
    for i in 0..iterations {
        let record = SeriesRecord {
            series_key: format!("series-{}", i % 300),
            title: format!("剧 {i}"),
            cover: "cover".to_string(),
            source_id: "demo".to_string(),
            item_id: format!("item-{}", i % 300),
            episode_id: "ep-1".to_string(),
            episode_index: 1,
            position_sec: 33,
            duration_sec: 100,
            updated_at: format!("2026-12-02T00:{:02}:00.000", i % 60),
            episode_count: 80,
            finished: false,
            category: "短剧".to_string(),
        };
        if let Err(error) = db.record_playback(&record, 33, 100, false) {
            return json!({"error": error.to_string()});
        }
        black_box(db.episode_resume(&record.series_key, "ep-1").unwrap_or(-1));
    }
    let elapsed = started.elapsed();
    json!({
        "iterations": iterations,
        "ns_per_op": ns_per_op(elapsed, iterations),
        "ops_per_sec": 1e9 / ns_per_op(elapsed, iterations),
        "rows": db.history().map(|rows| rows.len()).unwrap_or(0),
    })
}

// ----------------------------------------------------------------- binaries

fn binary_sizes(root: &Path) -> Value {
    let mut sizes = serde_json::Map::new();
    for name in ["fp-cli.exe", "fp-demo.exe", "fp-bench.exe"] {
        let path = root.join("target/release").join(name);
        if let Ok(metadata) = fs::metadata(&path) {
            sizes.insert(name.to_string(), json!(metadata.len()));
        }
    }
    Value::Object(sizes)
}
