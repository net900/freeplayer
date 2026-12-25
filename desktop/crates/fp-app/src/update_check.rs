//! GitHub release update check with gh-proxy mirrors for the desktop app.
//!
//! Detection and download both prefer the `v4.gh-proxy.org` mirror and fall
//! back to GitHub directly. The release feed is `net900/freeplayer`; a fixed
//! `version.txt` + `sha256.txt` pair keeps checks working when the GitHub API
//! is unreachable.

use std::cmp::Ordering;
use std::time::Duration;

use serde_json::Value;

pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");
const API_MIRROR: &str =
    "https://v4.gh-proxy.org/https://api.github.com/repos/net900/freeplayer/releases/latest";
const API_DIRECT: &str = "https://api.github.com/repos/net900/freeplayer/releases/latest";
const VERSION_MIRROR: &str =
    "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/version.txt";
const VERSION_DIRECT: &str =
    "https://github.com/net900/freeplayer/releases/latest/download/version.txt";
const SHA_MIRROR: &str =
    "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/sha256.txt";
const SHA_DIRECT: &str = "https://github.com/net900/freeplayer/releases/latest/download/sha256.txt";
const SETUP_MIRROR: &str =
    "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe";
const SETUP_DIRECT: &str =
    "https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe";
const RELEASE_PAGE: &str = "https://github.com/net900/freeplayer/releases/latest";
const RESPONSE_LIMIT: usize = 512 * 1024;

#[derive(Clone, Debug, Default)]
pub struct UpdateInfo {
    pub available: bool,
    pub version: String,
    pub title: String,
    pub notes: String,
    pub manual_url: String,
    /// Mirror URL first; `mirror_url` is the direct GitHub fallback.
    pub download_url: String,
    pub mirror_url: String,
    pub download_name: String,
    pub download_size: u64,
    pub download_sha256: String,
}

fn normalize_version(raw: &str) -> String {
    raw.trim().trim_start_matches(['v', 'V']).trim().to_string()
}

fn version_parts(raw: &str) -> Vec<u64> {
    normalize_version(raw)
        .split('.')
        .map(|part| {
            let digits: String = part.chars().take_while(|ch| ch.is_ascii_digit()).collect();
            digits.parse::<u64>().unwrap_or(0)
        })
        .collect()
}

pub fn compare_versions(candidate: &str, current: &str) -> Ordering {
    let a = version_parts(candidate);
    let b = version_parts(current);
    let len = a.len().max(b.len());
    for i in 0..len {
        let left = a.get(i).copied().unwrap_or(0);
        let right = b.get(i).copied().unwrap_or(0);
        match left.cmp(&right) {
            Ordering::Equal => continue,
            other => return other,
        }
    }
    Ordering::Equal
}

fn extract_text(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).into_owned()
}

fn valid_sha256(value: &str) -> bool {
    value.len() == 64 && value.bytes().all(|byte| byte.is_ascii_hexdigit())
}

/// Reduces a release asset name to a safe single Windows filename. The
/// installer is launched from a shared temp folder, so separators, device
/// names and trailing dots/spaces must never survive.
pub fn sanitize_download_name(raw: &str) -> String {
    let leaf = raw.rsplit(['/', '\\']).next().unwrap_or("").trim();
    let mut cleaned: String = leaf
        .chars()
        .map(|ch| {
            if ch.is_control() || "\\/:*?\"<>|".contains(ch) {
                '_'
            } else {
                ch
            }
        })
        .collect();
    cleaned = cleaned.trim().trim_matches(['.', ' ']).to_string();
    if cleaned.chars().count() > 120 {
        cleaned = cleaned.chars().take(120).collect();
        cleaned = cleaned.trim_end_matches(['.', ' ']).to_string();
    }
    let stem = cleaned.split('.').next().unwrap_or("").to_ascii_uppercase();
    let reserved = matches!(
        stem.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    );
    if cleaned.is_empty() || cleaned == "." || cleaned == ".." || reserved {
        "FreePlayer-Setup.exe".to_string()
    } else {
        cleaned
    }
}

fn extract_sha(text: &str) -> String {
    let lower = text.to_ascii_lowercase();
    let mut run = String::new();
    for ch in lower.chars() {
        if ch.is_ascii_hexdigit() {
            run.push(ch);
            if run.len() == 64 {
                return run;
            }
        } else {
            run.clear();
        }
    }
    String::new()
}

fn release_notes(body: &str) -> String {
    let mut out = Vec::new();
    for line in body.lines() {
        let line = line.trim().trim_start_matches(['-', '*']).trim();
        if line.is_empty() {
            continue;
        }
        out.push(line.to_string());
        if out.len() >= 12 {
            break;
        }
    }
    let text = out.join("\n");
    text.chars().take(1800).collect()
}

/// Parses a GitHub `releases/latest` payload into the offer shown in the UI.
pub fn parse_github_release(
    value: &Value,
    current: &str,
    sha_fallback: &str,
) -> Option<UpdateInfo> {
    let tag = value.get("tag_name")?.as_str()?.trim();
    if tag.is_empty() {
        return None;
    }
    let version = normalize_version(tag);
    if version.is_empty() {
        return None;
    }
    let available = compare_versions(&version, current) == Ordering::Greater;
    let notes = release_notes(value.get("body").and_then(Value::as_str).unwrap_or(""));
    let title = value
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|name| !name.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| format!("Free Player {version}"));
    let mut download_name = "FreePlayer-Setup.exe".to_string();
    let mut download_size = 0u64;
    let mut sha = String::new();
    if let Some(assets) = value.get("assets").and_then(Value::as_array) {
        let mut chosen: Option<&Value> = None;
        for asset in assets {
            let name = asset.get("name").and_then(Value::as_str).unwrap_or("");
            if name.eq_ignore_ascii_case("FreePlayer-Setup.exe") {
                chosen = Some(asset);
                break;
            }
            if chosen.is_none() && name.to_ascii_lowercase().ends_with(".exe") {
                chosen = Some(asset);
            }
        }
        if let Some(asset) = chosen {
            if let Some(name) = asset.get("name").and_then(Value::as_str) {
                if !name.trim().is_empty() {
                    download_name = sanitize_download_name(name);
                }
            }
            download_size = asset
                .get("size")
                .and_then(|size| size.as_u64().or_else(|| size.as_str()?.parse().ok()))
                .unwrap_or(0);
            sha = asset
                .get("digest")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_ascii_lowercase();
            sha = sha.strip_prefix("sha256:").unwrap_or(&sha).to_string();
            if !valid_sha256(&sha) {
                sha.clear();
            }
        }
    }
    if sha.is_empty() && valid_sha256(sha_fallback) {
        sha = sha_fallback.to_ascii_lowercase();
    }
    Some(UpdateInfo {
        available,
        version,
        title,
        notes,
        manual_url: RELEASE_PAGE.to_string(),
        download_url: SETUP_MIRROR.to_string(),
        mirror_url: SETUP_DIRECT.to_string(),
        download_name,
        download_size,
        download_sha256: sha,
    })
}

/// Candidate download URLs for a GitHub release asset, ordered by latest
/// measured speed. `wget.la`, the two gh-proxy hosts and GitHub direct are all
/// probed concurrently on a bounded Range request before the installer starts.
pub fn download_candidates(urls: &[String]) -> Vec<String> {
    let direct = urls
        .iter()
        .find(|url| url.starts_with("https://github.com/"))
        .cloned();
    let Some(direct) = direct else {
        return urls
            .iter()
            .filter(|url| !url.is_empty())
            .cloned()
            .collect();
    };
    let mut out = Vec::new();
    for candidate in [
        format!("https://wget.la/{direct}"),
        format!("https://v4.gh-proxy.org/{direct}"),
        format!("https://gh-proxy.org/{direct}"),
        direct,
    ] {
        if !out.contains(&candidate) {
            out.push(candidate);
        }
    }
    out
}

async fn probe_download_speed(client: &reqwest::Client, url: &str) -> Option<(f64, String)> {
    const PROBE_BYTES: usize = 256 * 1024;
    let started = std::time::Instant::now();
    let response = tokio::time::timeout(
        Duration::from_secs(6),
        client
            .get(url)
            .header(reqwest::header::RANGE, format!("bytes=0-{}", PROBE_BYTES - 1))
            .header(reqwest::header::ACCEPT_ENCODING, "identity")
            .header("User-Agent", format!("FreePlayer/{}", APP_VERSION))
            .timeout(Duration::from_secs(6))
            .send(),
    )
    .await
    .ok()?
    .ok()?;
    if !response.status().is_success() {
        return None;
    }
    let mut response = response;
    let mut received = 0usize;
    let deadline = std::time::Instant::now() + Duration::from_secs(5);
    while received < PROBE_BYTES {
        let remaining = deadline.saturating_duration_since(std::time::Instant::now());
        if remaining.is_zero() {
            break;
        }
        match tokio::time::timeout(remaining.min(Duration::from_secs(2)), response.chunk()).await {
            Ok(Ok(Some(chunk))) => {
                received += chunk.len();
            }
            _ => break,
        }
    }
    if received < 32 * 1024 {
        return None;
    }
    let elapsed = started.elapsed().as_secs_f64().max(0.001);
    Some((received as f64 / elapsed, url.to_string()))
}

/// Race the candidate mirrors with a bounded Range download and return the
/// fastest reachable URL first; failed/slow candidates stay as fallbacks.
pub async fn rank_download_urls(client: &reqwest::Client, urls: &[String]) -> Vec<String> {
    let candidates = download_candidates(urls);
    let mut handles = Vec::new();
    for url in &candidates {
        let client = client.clone();
        let url = url.clone();
        handles.push(tokio::spawn(async move {
            probe_download_speed(&client, &url).await
        }));
    }
    let mut scored: Vec<(f64, String)> = Vec::new();
    for (index, handle) in handles.into_iter().enumerate() {
        if let Ok(Some((speed, url))) = handle.await {
            scored.push((speed, url));
        } else if let Some(url) = candidates.get(index) {
            // Keep an unreachable candidate only as a last-resort fallback.
            let _ = url;
        }
    }
    scored.sort_by(|left, right| right.0.total_cmp(&left.0));
    let mut ordered: Vec<String> = scored.into_iter().map(|(_, url)| url).collect();
    for url in candidates {
        if !ordered.contains(&url) {
            ordered.push(url);
        }
    }
    ordered
}

async fn fetch_text(client: &reqwest::Client, url: &str, accept: &str) -> Result<String, String> {
    let response = client
        .get(url)
        .header("Accept", accept)
        .header("User-Agent", format!("FreePlayer/{}", APP_VERSION))
        .timeout(Duration::from_secs(8))
        .send()
        .await
        .map_err(|error| format!("{error}"))?;
    if !response.status().is_success() {
        return Err(format!("HTTP {}", response.status()));
    }
    let mut response = response;
    if response
        .content_length()
        .is_some_and(|length| length > RESPONSE_LIMIT as u64)
    {
        return Err("更新信息过大".to_string());
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|error| format!("{error}"))? {
        if chunk.len() > RESPONSE_LIMIT - bytes.len() {
            return Err("更新信息过大".to_string());
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(extract_text(&bytes))
}

async fn fetch_sha(client: &reqwest::Client) -> Option<String> {
    for url in [SHA_MIRROR, SHA_DIRECT] {
        if let Ok(text) = fetch_text(client, url, "text/plain, */*").await {
            let sha = extract_sha(&text);
            if sha.len() == 64 {
                return Some(sha);
            }
        }
    }
    None
}

/// Checks GitHub Releases through the gh-proxy mirror, then directly, then
/// falls back to the release `version.txt`/`sha256.txt` files.
pub async fn check(client: &reqwest::Client) -> Result<UpdateInfo, String> {
    let mut last_error = String::from("更新服务暂时不可用");
    for url in [API_MIRROR, API_DIRECT] {
        let text =
            match fetch_text(client, url, "application/vnd.github+json, application/json").await {
                Ok(text) => text,
                Err(error) => {
                    last_error = format!("检查更新失败：{error}");
                    continue;
                }
            };
        let value: Value = match serde_json::from_str(&text) {
            Ok(value) => value,
            Err(error) => {
                last_error = format!("更新信息格式错误：{error}");
                continue;
            }
        };
        let mut info = match parse_github_release(&value, APP_VERSION, "") {
            Some(info) => info,
            None => continue,
        };
        if info.available && info.download_sha256.is_empty() {
            if let Some(sha) = fetch_sha(client).await {
                info.download_sha256 = sha;
            }
        }
        if info.available && info.download_sha256.is_empty() {
            last_error = "更新清单缺少 SHA-256".to_string();
            continue;
        }
        return Ok(info);
    }

    for url in [VERSION_MIRROR, VERSION_DIRECT] {
        let text = match fetch_text(client, url, "text/plain, */*").await {
            Ok(text) => text,
            Err(_) => continue,
        };
        let version = normalize_version(text.split_whitespace().next().unwrap_or(""));
        if version.is_empty() || !version.chars().next().is_some_and(|ch| ch.is_ascii_digit()) {
            continue;
        }
        if compare_versions(&version, APP_VERSION) != Ordering::Greater {
            return Ok(UpdateInfo {
                available: false,
                version,
                manual_url: RELEASE_PAGE.to_string(),
                download_url: SETUP_MIRROR.to_string(),
                mirror_url: SETUP_DIRECT.to_string(),
                download_name: "FreePlayer-Setup.exe".to_string(),
                ..UpdateInfo::default()
            });
        }
        let sha = fetch_sha(client).await.unwrap_or_default();
        if sha.is_empty() {
            last_error = "更新校验信息缺失".to_string();
            continue;
        }
        return Ok(UpdateInfo {
            available: true,
            version: version.clone(),
            title: format!("Free Player {version}"),
            notes: String::new(),
            manual_url: RELEASE_PAGE.to_string(),
            download_url: SETUP_MIRROR.to_string(),
            mirror_url: SETUP_DIRECT.to_string(),
            download_name: "FreePlayer-Setup.exe".to_string(),
            download_size: 0,
            download_sha256: sha,
        });
    }
    Err(last_error)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compares_dotted_versions_numerically() {
        assert_eq!(compare_versions("v0.1.7", "0.1.7"), Ordering::Equal);
        assert_eq!(compare_versions("0.1.7", "0.1.6"), Ordering::Greater);
        assert_eq!(compare_versions("0.1.10", "0.1.9"), Ordering::Greater);
        assert_eq!(compare_versions("0.1.6", "0.1.7"), Ordering::Less);
    }

    #[test]
    fn parses_github_release_payload() {
        let value = serde_json::json!({
            "tag_name": "v0.1.7",
            "name": "Free Player 0.1.7",
            "body": "- 新增在线更新\r\n- 移除内置红果 JS",
            "assets": [
                {"name": "FreePlayer-Android.apk", "size": 123},
                {
                    "name": "FreePlayer-Setup.exe",
                    "size": 38132224,
                    "digest": "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                }
            ]
        });
        let info = parse_github_release(&value, "0.1.6", "").unwrap();
        assert!(info.available);
        assert_eq!(info.version, "0.1.7");
        assert_eq!(info.download_name, "FreePlayer-Setup.exe");
        assert_eq!(info.download_size, 38132224);
        assert_eq!(info.download_sha256, "a".repeat(64));
        assert!(info
            .download_url
            .starts_with("https://v4.gh-proxy.org/https://github.com/"));
        assert!(info.mirror_url.starts_with("https://github.com/"));
        assert!(info.notes.contains("新增在线更新"));
    }

    #[test]
    fn same_release_is_not_available() {
        let value = serde_json::json!({"tag_name": "v0.1.7", "assets": []});
        let info = parse_github_release(&value, "0.1.7", &"b".repeat(64)).unwrap();
        assert!(!info.available);
        assert_eq!(info.download_sha256, "b".repeat(64));
    }

    #[test]
    fn extracts_sha256_from_release_file() {
        assert_eq!(
            extract_sha(&format!("{}  FreePlayer-Setup.exe\n", "c".repeat(64))),
            "c".repeat(64)
        );
        assert_eq!(extract_sha("no digest here"), "");
    }

    #[test]
    fn download_name_cannot_escape_the_update_directory() {
        assert_eq!(sanitize_download_name(r"..\..\evil.exe"), "evil.exe");
        assert_eq!(sanitize_download_name("CON.exe"), "FreePlayer-Setup.exe");
        assert_eq!(
            sanitize_download_name("FreePlayer-Setup.exe"),
            "FreePlayer-Setup.exe"
        );
        let value = serde_json::json!({
            "tag_name": "v0.2.0",
            "assets": [{
                "name": "..\\..\\evil.exe",
                "size": 1,
                "digest": "sha256:zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"
            }]
        });
        let info = parse_github_release(&value, "0.1.0", "").unwrap();
        assert_eq!(info.download_name, "evil.exe");
        assert!(info.download_sha256.is_empty());
    }
}
