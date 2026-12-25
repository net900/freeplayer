//! In-app cloud download/update for the source core.
//!
//! The source gateway only announces the core build; the client fetches the
//! DLL itself, verifies its SHA-256 and loads it in-process. An installed core
//! is compared by digest on every launch. Before the window opens a newer build
//! replaces the DLL in place (nothing is mapped yet); while the app is running
//! it is downloaded as `.next` and promoted on the next launch, because Windows
//! cannot replace a mapped module.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use sha2::{Digest, Sha256};

use serde_json::{json, Value};

/// Where the website announces the current core build.
pub const CORE_CHECK_ENDPOINT: &str = "https://free-hg.8a5.cn/api/core/check";
/// The source served by the embedded core (red fruit short dramas).
pub const CORE_SOURCE_ID: &str = "hongguo";
/// Cloud catalogue used by the recommended-source rail.
pub const RECOMMENDED_ENDPOINT: &str = "https://freeplayer.8a5.cn/api/sources?featured=1";

const RETRY_AFTER_FAILURE: Duration = Duration::from_secs(30 * 60);
const MANIFEST_LIMIT: usize = 64 * 1024;
const DESCRIPTOR_LIMIT: u64 = 64 * 1024;
const MAX_CORE_BYTES: u64 = 512 * 1024 * 1024;
const DLL_NAME: &str = "freeplayer_core.dll";
const DESCRIPTOR_NAME: &str = "freeplayer_core.json";

fn valid_sha256(value: &str) -> bool {
    value.len() == 64 && value.bytes().all(|byte| byte.is_ascii_hexdigit())
}

fn safe_download_url(raw: &str) -> bool {
    let Ok(url) = url::Url::parse(raw) else {
        return false;
    };
    matches!(url.scheme(), "http" | "https")
        && url.has_host()
        && url.username().is_empty()
        && url.password().is_none()
        && !url.host_str().is_some_and(|host| host.is_empty())
}

/// One staging download at a time: the startup check and the in-app periodic
/// check can overlap and must not write the same `.next` file.
static STAGING: AtomicBool = AtomicBool::new(false);

#[derive(Clone, Debug, Default)]
pub struct CoreManifest {
    pub version: String,
    pub url: String,
    pub mirror: String,
    pub sha256: String,
    pub size: u64,
}

impl CoreManifest {
    fn from_json(value: &Value) -> Option<Self> {
        let map = value
            .get("data")
            .filter(|data| data.is_object())
            .unwrap_or(value);
        if let Some(code) = value.get("code").and_then(Value::as_i64) {
            if code != 0 {
                return None;
            }
        }
        let url = map
            .get("url")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        if url.is_empty() || !safe_download_url(&url) {
            return None;
        }
        let mirror = map
            .get("mirror")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string();
        let mirror = if safe_download_url(&mirror) {
            mirror
        } else {
            String::new()
        };
        Some(Self {
            version: map
                .get("version")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
            url,
            mirror,
            sha256: map
                .get("sha256")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_ascii_lowercase(),
            size: map
                .get("size")
                .and_then(|value| {
                    value
                        .as_u64()
                        .or_else(|| value.as_str().and_then(|text| text.parse().ok()))
                })
                .unwrap_or(0),
        })
    }
}

/// Outcome of one ensure pass. `updated` means the installed DLL was replaced
/// now; `staged` means a newer build is waiting for the next launch.
#[derive(Clone, Debug, Default)]
pub struct CoreState {
    pub path: Option<PathBuf>,
    pub version: String,
    pub sha256: String,
    pub updated: bool,
    pub staged: bool,
}

/// A newer core downloaded beside the loaded DLL and waiting for a restart.
#[derive(Clone, Debug, Default)]
pub struct StagedInfo {
    pub version: String,
    pub sha256: String,
    pub size: u64,
}

/// Reads the descriptor's staged entry and confirms the `.next` file exists at
/// the announced size. The digest is verified again by `promote_staged` before
/// the file is ever loaded, so the UI does not re-hash 11 MB every second.
pub fn staged_info(app_dir: &Path) -> Option<StagedInfo> {
    let descriptor = read_descriptor(app_dir)?;
    let sha = descriptor
        .get("staged_sha256")
        .and_then(Value::as_str)?
        .to_ascii_lowercase();
    if sha.is_empty() {
        return None;
    }
    let size = descriptor
        .get("staged_size")
        .and_then(|value| {
            value
                .as_u64()
                .or_else(|| value.as_str().and_then(|text| text.parse().ok()))
        })
        .unwrap_or(0);
    let staged = core_path(app_dir).with_extension("dll.next");
    let on_disk = std::fs::metadata(&staged).ok()?;
    if !on_disk.is_file() || (size > 0 && on_disk.len() != size) {
        return None;
    }
    Some(StagedInfo {
        version: descriptor
            .get("staged_version")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string(),
        sha256: sha,
        size: on_disk.len(),
    })
}

pub fn core_dir(app_dir: &Path) -> PathBuf {
    app_dir.join("decryptors")
}

pub fn core_path(app_dir: &Path) -> PathBuf {
    core_dir(app_dir).join(DLL_NAME)
}

pub fn descriptor_path(app_dir: &Path) -> PathBuf {
    core_dir(app_dir).join(DESCRIPTOR_NAME)
}

pub fn installed_core(app_dir: &Path) -> Option<PathBuf> {
    let path = core_path(app_dir);
    path.is_file().then_some(path)
}

/// Installed build version when the descriptor still describes the DLL on disk.
pub fn installed_version(app_dir: &Path) -> Option<String> {
    let current = sha256_file(&core_path(app_dir))?;
    let descriptor = read_descriptor(app_dir);
    let sha = descriptor
        .as_ref()?
        .get("sha256")?
        .as_str()?
        .to_ascii_lowercase();
    if sha == current {
        descriptor
            .as_ref()?
            .get("version")?
            .as_str()
            .map(str::to_string)
    } else {
        Some(format!("本地构建 {}", &current[..8.min(current.len())]))
    }
}

/// Cheap descriptor lookup for the settings page (does not hash the 14 MB
/// DLL on every frame).
pub fn installed_info(app_dir: &Path) -> Option<(String, String)> {
    let descriptor = read_descriptor(app_dir)?;
    Some((
        descriptor
            .get("version")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string(),
        descriptor
            .get("sha256")
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string(),
    ))
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex(&hasher.finalize())
}

pub async fn check(client: &reqwest::Client) -> Result<CoreManifest, String> {
    let response = client
        .get(CORE_CHECK_ENDPOINT)
        .header("Accept", "application/json")
        .timeout(Duration::from_secs(4))
        .send()
        .await
        .map_err(|error| format!("检查核心更新失败：{error}"))?;
    if !response.status().is_success() {
        return Err(format!("检查核心更新失败：HTTP {}", response.status()));
    }
    let mut response = response;
    if response
        .content_length()
        .is_some_and(|length| length > MANIFEST_LIMIT as u64)
    {
        return Err("核心清单过大".to_string());
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|error| format!("读取核心清单失败：{error}"))?
    {
        if chunk.len() > MANIFEST_LIMIT - bytes.len() {
            return Err("核心清单过大".to_string());
        }
        bytes.extend_from_slice(&chunk);
    }
    let text = String::from_utf8_lossy(&bytes);
    let value: Value =
        serde_json::from_str(&text).map_err(|error| format!("核心清单格式错误：{error}"))?;
    CoreManifest::from_json(&value).ok_or_else(|| "核心清单缺少下载地址".to_string())
}

/// Downloads, verifies and installs the announced core when needed.
///
/// `allow_background_stage` keeps a running app responsive: when a core is
/// already installed a newer build is downloaded beside it and promoted at
/// the next launch instead of being awaited here.
pub async fn ensure_core(
    client: &reqwest::Client,
    app_dir: &Path,
    allow_background_stage: bool,
    progress: &mut (dyn FnMut(u64, u64) + Send),
) -> Result<CoreState, String> {
    // A mapped core (background update while running) cannot be replaced on
    // disk; attempting the rename would only stall the check for seconds.
    if !allow_background_stage {
        promote_staged(app_dir);
    }
    let target = core_path(app_dir);
    let current = sha256_file(&target);
    let descriptor = read_descriptor(app_dir);
    if let (Some(current), Some(descriptor)) = (current.as_deref(), descriptor.as_ref()) {
        if descriptor.get("pinned").and_then(Value::as_bool) == Some(true)
            && descriptor.get("sha256").and_then(Value::as_str) == Some(current)
        {
            return Ok(state_for(app_dir, false, false));
        }
    }
    // Surface check failures: startup/automatic callers already fall back to
    // the installed core silently, while a manual "check update" should report
    // the failure instead of claiming the core is merely running.
    let manifest = check(client).await?;
    if manifest.sha256.is_empty() {
        return Ok(state_for(app_dir, false, false));
    }
    if !valid_sha256(&manifest.sha256) {
        return Err("核心清单缺少有效的 SHA-256".to_string());
    }
    if current.as_deref() == Some(manifest.sha256.as_str()) {
        // A stale staged copy is no longer useful; leaving it would show a
        // permanent "restart to apply" notice for a build already in place.
        let _ = std::fs::remove_file(target.with_extension("dll.next"));
        write_descriptor(app_dir, &manifest);
        return Ok(state_for(app_dir, false, false));
    }
    if recent_failure(app_dir, &manifest.sha256) {
        return Ok(state_for(app_dir, false, false));
    }
    if target.is_file() && allow_background_stage {
        stage_in_background(client.clone(), app_dir.to_path_buf(), manifest.clone());
        let mut state = state_for(app_dir, false, true);
        state.version = manifest.version;
        state.sha256 = manifest.sha256;
        return Ok(state);
    }
    let part = target.with_extension("dll.part");
    match download(client, &manifest, &part, progress).await {
        Ok(()) => {
            if replace_file(&part, &target) {
                write_descriptor(app_dir, &manifest);
                return Ok(CoreState {
                    path: Some(target),
                    version: manifest.version,
                    sha256: manifest.sha256,
                    updated: true,
                    staged: false,
                });
            }
            let _ = std::fs::remove_file(&part);
            Err("核心下载完成但无法替换旧文件（程序正在使用）".to_string())
        }
        Err(error) => {
            let _ = std::fs::remove_file(&part);
            write_failure(app_dir, &manifest);
            // The installed core stays usable, but report the failure so a
            // manual check does not claim the update succeeded.
            Err(error)
        }
    }
}

fn state_for(app_dir: &Path, updated: bool, staged: bool) -> CoreState {
    let path = installed_core(app_dir);
    CoreState {
        version: installed_version(app_dir).unwrap_or_default(),
        sha256: sha256_file(&core_path(app_dir)).unwrap_or_default(),
        path,
        updated,
        staged,
    }
}

fn stage_in_background(client: reqwest::Client, app_dir: PathBuf, manifest: CoreManifest) {
    if STAGING.swap(true, Ordering::AcqRel) {
        return;
    }
    std::thread::spawn(move || {
        struct StagingGuard;
        impl Drop for StagingGuard {
            fn drop(&mut self) {
                STAGING.store(false, Ordering::Release);
            }
        }
        let _guard = StagingGuard;
        let runtime = match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime,
            Err(_) => return,
        };
        runtime.block_on(async move {
            let target = core_path(&app_dir);
            let staged = target.with_extension("dll.next");
            let part = target.with_extension("dll.next.part");
            if let Ok(existing) = std::fs::read(&staged) {
                if sha256_hex(&existing) == manifest.sha256 {
                    // The download finished but the descriptor write was lost
                    // (crash between the two); re-announce it so the UI and the
                    // next-launch promotion can both see it.
                    record_staged(&app_dir, &manifest);
                    return;
                }
                let _ = std::fs::remove_file(&staged);
            }
            let _ = std::fs::remove_file(&part);
            let downloaded = download(&client, &manifest, &part, &mut |_, _| {})
                .await
                .is_ok();
            if downloaded {
                let _ = std::fs::remove_file(&staged);
                if std::fs::rename(&part, &staged).is_ok() {
                    record_staged(&app_dir, &manifest);
                } else {
                    let _ = std::fs::remove_file(&part);
                }
            } else {
                // Never leave a partial `.next` behind: staged_info only trusts
                // the descriptor written after this rename.
                let _ = std::fs::remove_file(&part);
            }
        });
    });
}

fn record_staged(app_dir: &Path, manifest: &CoreManifest) {
    let mut descriptor = read_descriptor(app_dir).unwrap_or_else(|| json!({}));
    if let Some(map) = descriptor.as_object_mut() {
        map.insert("staged_sha256".into(), json!(manifest.sha256));
        map.insert("staged_version".into(), json!(manifest.version));
        map.insert("staged_size".into(), json!(manifest.size));
    }
    write_descriptor_value(app_dir, &descriptor);
}

fn promote_staged(app_dir: &Path) {
    let target = core_path(app_dir);
    let staged = target.with_extension("dll.next");
    if !staged.is_file() {
        return;
    }
    let descriptor = read_descriptor(app_dir).unwrap_or_else(|| json!({}));
    let want = descriptor
        .get("staged_sha256")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_ascii_lowercase();
    let have = sha256_file(&staged).unwrap_or_default();
    if want.is_empty() || have != want {
        let _ = std::fs::remove_file(&staged);
        return;
    }
    if !replace_file(&staged, &target) {
        return;
    }
    let version = descriptor
        .get("staged_version")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let size = descriptor
        .get("staged_size")
        .and_then(Value::as_u64)
        .unwrap_or(0);
    write_descriptor_value(
        app_dir,
        &json!({
            "version": version,
            "sha256": have,
            "size": size,
        }),
    );
}

async fn download(
    client: &reqwest::Client,
    manifest: &CoreManifest,
    dest: &Path,
    progress: &mut (dyn FnMut(u64, u64) + Send),
) -> Result<(), String> {
    if let Some(parent) = dest.parent() {
        std::fs::create_dir_all(parent).map_err(|error| format!("创建核心目录失败：{error}"))?;
    }
    let mut last_error = String::new();
    for url in [manifest.url.as_str(), manifest.mirror.as_str()] {
        if url.is_empty() || !safe_download_url(url) {
            continue;
        }
        match download_one(client, url, manifest, dest, progress).await {
            Ok(()) => return Ok(()),
            Err(error) => last_error = error,
        }
    }
    Err(if last_error.is_empty() {
        "核心下载失败：没有可用的下载地址".to_string()
    } else {
        last_error
    })
}

async fn download_one(
    client: &reqwest::Client,
    url: &str,
    manifest: &CoreManifest,
    dest: &Path,
    progress: &mut (dyn FnMut(u64, u64) + Send),
) -> Result<(), String> {
    let response = client
        .get(url)
        // The host can be slow for some users (the reference measured
        // ~50 KB/s); per-request timeout overrides the app's 20 s client.
        .timeout(Duration::from_secs(600))
        .send()
        .await
        .map_err(|error| format!("下载核心失败：{error}"))?;
    if !response.status().is_success() {
        return Err(format!("下载核心失败：HTTP {}", response.status()));
    }
    let total = if manifest.size > 0 {
        manifest.size
    } else {
        response.content_length().unwrap_or(0)
    };
    if total > MAX_CORE_BYTES || manifest.size > MAX_CORE_BYTES {
        return Err("核心文件过大".to_string());
    }
    let max_received = if manifest.size > 0 {
        manifest.size
    } else {
        MAX_CORE_BYTES
    };
    let mut file = std::fs::File::create(dest).map_err(|error| format!("写入核心失败：{error}"))?;
    let mut hasher = Sha256::new();
    let mut received = 0u64;
    let mut response = response;
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|error| format!("下载核心中断：{error}"))?
    {
        let next = received.saturating_add(chunk.len() as u64);
        if next > max_received {
            return Err("核心文件过大".to_string());
        }
        file.write_all(&chunk)
            .map_err(|error| format!("写入核心失败：{error}"))?;
        hasher.update(&chunk);
        received = next;
        progress(received, total);
    }
    file.flush()
        .map_err(|error| format!("写入核心失败：{error}"))?;
    drop(file);
    if manifest.size > 0 && received != manifest.size {
        return Err(format!(
            "核心下载不完整：{received} / {} 字节",
            manifest.size
        ));
    }
    let digest = hex(&hasher.finalize());
    if !valid_sha256(&manifest.sha256) || digest != manifest.sha256 {
        return Err("核心校验失败：SHA-256 不匹配".to_string());
    }
    Ok(())
}

/// Windows keeps a just-unmapped DLL busy for a moment after an installer
/// relaunch, so a few short retries cover that window. `fs::rename` replaces
/// the destination on Windows; never unlink the working copy first.
fn replace_file(source: &Path, target: &Path) -> bool {
    for attempt in 0..8u32 {
        if std::fs::rename(source, target).is_ok() {
            return true;
        }
        std::thread::sleep(Duration::from_millis(300 + u64::from(attempt) * 200));
    }
    false
}

fn read_descriptor(app_dir: &Path) -> Option<Value> {
    let path = descriptor_path(app_dir);
    let metadata = std::fs::metadata(&path).ok()?;
    if !metadata.is_file() || metadata.len() > DESCRIPTOR_LIMIT {
        return None;
    }
    let mut text = String::new();
    std::fs::File::open(&path)
        .ok()?
        .take(DESCRIPTOR_LIMIT + 1)
        .read_to_string(&mut text)
        .ok()?;
    if text.len() as u64 > DESCRIPTOR_LIMIT {
        return None;
    }
    serde_json::from_str(&text).ok()
}

fn write_descriptor(app_dir: &Path, manifest: &CoreManifest) {
    write_descriptor_value(
        app_dir,
        &json!({
            "version": manifest.version,
            "url": manifest.url,
            "sha256": manifest.sha256,
            "size": manifest.size,
        }),
    );
}

fn write_descriptor_value(app_dir: &Path, value: &Value) {
    let path = descriptor_path(app_dir);
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    // Write beside the descriptor and replace atomically-like so a crash or
    // full disk cannot leave a truncated JSON file.
    let part = path.with_extension("json.tmp");
    if std::fs::write(&part, value.to_string()).is_ok() {
        if std::fs::rename(&part, &path).is_err() {
            let _ = std::fs::remove_file(&part);
        }
    } else {
        let _ = std::fs::remove_file(&part);
    }
}

fn write_failure(app_dir: &Path, manifest: &CoreManifest) {
    let mut descriptor = read_descriptor(app_dir).unwrap_or_else(|| json!({}));
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0);
    if let Some(map) = descriptor.as_object_mut() {
        map.insert("failed_sha256".into(), json!(manifest.sha256));
        map.insert("failed_at".into(), json!(now));
    }
    write_descriptor_value(app_dir, &descriptor);
}

fn recent_failure(app_dir: &Path, sha256: &str) -> bool {
    let Some(descriptor) = read_descriptor(app_dir) else {
        return false;
    };
    if descriptor.get("failed_sha256").and_then(Value::as_str) != Some(sha256) {
        return false;
    }
    let Some(at) = descriptor.get("failed_at").and_then(Value::as_i64) else {
        return false;
    };
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0);
    let age = now - at;
    age >= 0 && age < RETRY_AFTER_FAILURE.as_millis() as i64
}

pub fn sha256_file(path: &Path) -> Option<String> {
    let bytes = std::fs::read(path).ok()?;
    if bytes.is_empty() {
        return None;
    }
    Some(sha256_hex(&bytes))
}

fn hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        out.push_str(&format!("{byte:02x}"));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_wrapped_and_flat_manifests() {
        let wrapped = json!({
            "code": 0,
            "message": "ok",
            "data": {
                "version": "1.0.3",
                "url": "http://host/core.dll",
                "sha256": "AA",
                "size": "12"
            }
        });
        let manifest = CoreManifest::from_json(&wrapped).unwrap();
        assert_eq!(manifest.version, "1.0.3");
        assert_eq!(manifest.url, "http://host/core.dll");
        assert_eq!(manifest.sha256, "aa");
        assert_eq!(manifest.size, 12);

        let flat = json!({"version": "2", "url": "http://host/core.dll", "size": 5});
        let manifest = CoreManifest::from_json(&flat).unwrap();
        assert_eq!(manifest.version, "2");

        assert!(CoreManifest::from_json(&json!({"code": 1, "message": "no"})).is_none());
    }

    #[test]
    fn sha256_matches_known_digest() {
        assert_eq!(
            sha256_hex(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn promoted_staged_file_replaces_the_target() {
        let stamp = std::time::SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|value| value.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("fp-core-promote-{stamp}"));
        let decryptors = dir.join("decryptors");
        std::fs::create_dir_all(&decryptors).unwrap();
        let target = decryptors.join(DLL_NAME);
        let staged = target.with_extension("dll.next");
        std::fs::write(&target, b"old").unwrap();
        std::fs::write(&staged, b"new").unwrap();
        std::fs::write(
            decryptors.join(DESCRIPTOR_NAME),
            json!({
                "version": "1.0.0",
                "sha256": sha256_hex(b"old"),
                "staged_sha256": sha256_hex(b"new"),
                "staged_version": "2.0.0",
                "staged_size": 3
            })
            .to_string(),
        )
        .unwrap();
        promote_staged(&dir);
        assert_eq!(std::fs::read(&target).unwrap(), b"new");
        assert!(!staged.exists());
        assert!(staged_info(&dir).is_none());
        let descriptor: Value = serde_json::from_str(
            &std::fs::read_to_string(decryptors.join(DESCRIPTOR_NAME)).unwrap(),
        )
        .unwrap();
        assert_eq!(
            descriptor.get("version").and_then(Value::as_str),
            Some("2.0.0")
        );
        assert!(descriptor.get("staged_sha256").is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn staged_info_checks_file_and_size() {
        let stamp = std::time::SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|value| value.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("fp-core-stage-{stamp}"));
        let decryptors = dir.join("decryptors");
        std::fs::create_dir_all(&decryptors).unwrap();
        std::fs::write(decryptors.join("freeplayer_core.dll.next"), b"abc").unwrap();
        std::fs::write(
            decryptors.join("freeplayer_core.json"),
            json!({
                "staged_sha256": "AA",
                "staged_version": "2.0.0",
                "staged_size": 3
            })
            .to_string(),
        )
        .unwrap();
        let info = staged_info(&dir).unwrap();
        assert_eq!(info.version, "2.0.0");
        assert_eq!(info.sha256, "aa");
        assert_eq!(info.size, 3);

        std::fs::write(
            decryptors.join("freeplayer_core.json"),
            json!({"staged_sha256": "aa", "staged_size": 4}).to_string(),
        )
        .unwrap();
        assert!(staged_info(&dir).is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn descriptor_write_is_atomic_and_leaves_no_temp() {
        let stamp = std::time::SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|value| value.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("fp-core-desc-{stamp}"));
        write_descriptor_value(&dir, &json!({"version": "1"}));
        assert_eq!(
            read_descriptor(&dir).and_then(|value| value
                .get("version")
                .and_then(Value::as_str)
                .map(str::to_string)),
            Some("1".to_string())
        );
        assert!(!descriptor_path(&dir).with_extension("json.tmp").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
