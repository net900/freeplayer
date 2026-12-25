//! Local FFmpeg provisioning for the VVC -> H.264 rebuild performed by the
//! source core.
//!
//! The core shells out to `ffmpeg.exe`; it accepts `FFMPEG_PATH` or a binary on
//! PATH. We look for an existing install first and only download the pinned
//! Windows build when the user asks for it from the missing-codec prompt.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::Duration;

use sha2::{Digest, Sha256};

/// Pinned gyan.dev essentials build: it contains the native VVC decoder and
/// libx264, which is what the core's VVC rebuild needs.
pub const DOWNLOAD_URL: &str =
    "https://www.gyan.dev/ffmpeg/builds/packages/ffmpeg-9.1-essentials_build.zip";
pub const DOWNLOAD_SHA256: &str =
    "b9bbbb3acece000cbeec994f856649354e52c773807841e78908374b24d658fd";
pub const DOWNLOAD_SIZE: u64 = 119_467_219;

pub fn tools_dir() -> PathBuf {
    crate::data_dir().join("tools")
}

pub fn installed_path() -> PathBuf {
    tools_dir().join("ffmpeg.exe")
}

/// Looks for ffmpeg in the order the core understands: explicit env override,
/// the application directory, our tools directory, then PATH.
pub fn find() -> Option<PathBuf> {
    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Some(path) = std::env::var_os("FFMPEG_PATH") {
        candidates.push(PathBuf::from(path));
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(parent) = exe.parent() {
            candidates.push(parent.join("ffmpeg.exe"));
            candidates.push(parent.join("tools").join("ffmpeg.exe"));
        }
    }
    candidates.push(installed_path());
    for candidate in candidates {
        if candidate.is_file() {
            return Some(candidate);
        }
    }
    path_lookup()
}

/// Makes the detected binary visible to the in-process core and returns it.
pub fn ensure_environment() -> Option<PathBuf> {
    let path = find()?;
    std::env::set_var("FFMPEG_PATH", &path);
    Some(path)
}

/// `where`/`which` spawns a child process, so the PATH fallback is resolved at
/// most once per run. Startup probes this from both `main` and the async home
/// job; later calls only re-check the cheap env/exe/tools candidates first.
fn path_lookup() -> Option<PathBuf> {
    static LOOKUP: OnceLock<Option<PathBuf>> = OnceLock::new();
    LOOKUP.get_or_init(path_lookup_once).clone()
}

fn path_lookup_once() -> Option<PathBuf> {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let output = std::process::Command::new("where")
            .arg("ffmpeg")
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .ok()?;
        let text = String::from_utf8_lossy(&output.stdout);
        let path = text.lines().map(str::trim).find(|line| !line.is_empty())?;
        let path = PathBuf::from(path);
        path.is_file().then_some(path)
    }
    #[cfg(not(windows))]
    {
        let output = std::process::Command::new("which")
            .arg("ffmpeg")
            .output()
            .ok()?;
        let text = String::from_utf8_lossy(&output.stdout);
        let path = PathBuf::from(text.trim());
        path.is_file().then_some(path)
    }
}

/// Removes scratch files left behind by a failed install attempt.
struct Scratch {
    paths: Vec<PathBuf>,
    armed: bool,
}

impl Scratch {
    fn new(paths: Vec<PathBuf>) -> Self {
        Self { paths, armed: true }
    }

    fn disarm(&mut self) {
        self.armed = false;
    }
}

impl Drop for Scratch {
    fn drop(&mut self) {
        if !self.armed {
            return;
        }
        for path in &self.paths {
            if path.is_dir() {
                let _ = std::fs::remove_dir_all(path);
            } else {
                let _ = std::fs::remove_file(path);
            }
        }
    }
}

/// Downloads, verifies and extracts the pinned archive, then returns the
/// installed `ffmpeg.exe`. Blocking work runs off the async executor.
pub async fn download(
    client: &reqwest::Client,
    progress: &AtomicU64,
    total: &AtomicU64,
) -> Result<PathBuf, String> {
    let dir = tools_dir();
    std::fs::create_dir_all(&dir).map_err(|error| format!("创建工具目录失败：{error}"))?;
    let archive = dir.join("ffmpeg-download.zip");
    let part = dir.join("ffmpeg-download.zip.part");
    let unpack = dir.join("ffmpeg-unpack");
    let mut scratch = Scratch::new(vec![part.clone(), archive.clone(), unpack.clone()]);

    drop(std::fs::remove_file(&part));
    progress.store(0, Ordering::Relaxed);
    total.store(DOWNLOAD_SIZE, Ordering::Relaxed);

    let response = client
        .get(DOWNLOAD_URL)
        .timeout(Duration::from_secs(900))
        .send()
        .await
        .map_err(|error| format!("下载 FFmpeg 失败：{error}"))?;
    if !response.status().is_success() {
        return Err(format!("下载 FFmpeg 失败：HTTP {}", response.status()));
    }
    let expected = if DOWNLOAD_SIZE > 0 {
        DOWNLOAD_SIZE
    } else {
        response.content_length().unwrap_or(0)
    };
    if expected > 512 * 1024 * 1024
        || response
            .content_length()
            .is_some_and(|length| length > expected.max(DOWNLOAD_SIZE))
    {
        return Err("FFmpeg 压缩包过大".to_string());
    }
    total.store(expected, Ordering::Relaxed);
    let max_received = if expected > 0 {
        expected
    } else {
        512 * 1024 * 1024
    };
    let mut file = std::fs::File::create(&part).map_err(|error| format!("写入失败：{error}"))?;
    let mut hasher = Sha256::new();
    let mut received = 0u64;
    let mut response = response;
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|error| format!("下载 FFmpeg 中断：{error}"))?
    {
        let next = received.saturating_add(chunk.len() as u64);
        if next > max_received {
            return Err("FFmpeg 压缩包过大".to_string());
        }
        file.write_all(&chunk)
            .map_err(|error| format!("写入失败：{error}"))?;
        hasher.update(&chunk);
        received = next;
        progress.store(received, Ordering::Relaxed);
    }
    file.flush().map_err(|error| format!("写入失败：{error}"))?;
    drop(file);
    if expected > 0 && received != expected {
        return Err(format!("下载不完整：{received} / {expected} 字节"));
    }
    let digest = hex(&hasher.finalize());
    if digest != DOWNLOAD_SHA256 {
        return Err("FFmpeg 校验失败：SHA-256 不匹配".to_string());
    }
    std::fs::rename(&part, &archive).map_err(|error| format!("保存压缩包失败：{error}"))?;

    let archive_for_unpack = archive.clone();
    let unpack_for_task = unpack.clone();
    let installed = tokio::task::spawn_blocking(move || -> Result<PathBuf, String> {
        if unpack_for_task.exists() {
            let _ = std::fs::remove_dir_all(&unpack_for_task);
        }
        std::fs::create_dir_all(&unpack_for_task)
            .map_err(|error| format!("创建解压目录失败：{error}"))?;
        extract_zip(&archive_for_unpack, &unpack_for_task)?;
        let found = find_named(&unpack_for_task, "ffmpeg.exe")
            .ok_or_else(|| "压缩包里没有 ffmpeg.exe".to_string())?;
        let target = installed_path();
        install_copy(&found, &target)?;
        // The Go core probes for ffmpeg next to the application as well; keep a
        // copy there when the install directory is writable. This also covers a
        // download performed after the core process already cached its env.
        if let Ok(exe) = std::env::current_exe() {
            if let Some(parent) = exe.parent() {
                let _ = install_copy(&target, &parent.join("ffmpeg.exe"));
            }
        }
        if let Some(ffprobe) = find_named(&unpack_for_task, "ffprobe.exe") {
            let probe_target = tools_dir().join("ffprobe.exe");
            if install_copy(&ffprobe, &probe_target).is_ok() {
                if let Ok(exe) = std::env::current_exe() {
                    if let Some(parent) = exe.parent() {
                        let _ = install_copy(&probe_target, &parent.join("ffprobe.exe"));
                    }
                }
            }
        }
        Ok(target)
    })
    .await
    .map_err(|error| format!("解压任务失败：{error}"))??;

    let _ = std::fs::remove_file(&archive);
    let _ = std::fs::remove_dir_all(&unpack);
    scratch.disarm();
    std::env::set_var("FFMPEG_PATH", &installed);
    Ok(installed)
}

fn extract_zip(archive: &Path, destination: &Path) -> Result<(), String> {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let tar = PathBuf::from(r"C:\Windows\System32\tar.exe");
        let status = std::process::Command::new(&tar)
            .args([
                "-xf",
                &archive.display().to_string(),
                "-C",
                &destination.display().to_string(),
            ])
            .creation_flags(CREATE_NO_WINDOW)
            .status();
        if status.is_ok_and(|status| status.success()) {
            return Ok(());
        }
        let script = format!(
            "Expand-Archive -LiteralPath '{}' -DestinationPath '{}' -Force",
            archive.display().to_string().replace('\'', "''"),
            destination.display().to_string().replace('\'', "''")
        );
        let status = std::process::Command::new("powershell")
            .args([
                "-NoProfile",
                "-ExecutionPolicy",
                "Bypass",
                "-WindowStyle",
                "Hidden",
                "-Command",
                &script,
            ])
            .creation_flags(CREATE_NO_WINDOW)
            .status()
            .map_err(|error| format!("解压 FFmpeg 失败：{error}"))?;
        if status.success() {
            Ok(())
        } else {
            Err("解压 FFmpeg 失败".to_string())
        }
    }
    #[cfg(not(windows))]
    {
        let _ = (archive, destination);
        Err("当前平台暂不支持自动安装 FFmpeg".to_string())
    }
}

/// Copies an executable to a temporary sibling, verifies the full length, then
/// renames it into place so a crash or short read can never leave a truncated
/// binary at the discoverable path.
fn install_copy(source: &Path, target: &Path) -> Result<(), String> {
    let source_len = std::fs::metadata(source)
        .map_err(|error| format!("读取 {} 失败：{error}", source.display()))?
        .len();
    if source_len == 0 {
        return Err(format!("{} 是空文件", source.display()));
    }
    let name = target
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("ffmpeg.exe");
    let part = target.with_file_name(format!("{name}.tmp"));
    let _ = std::fs::remove_file(&part);
    let result = (|| -> Result<(), String> {
        std::fs::copy(source, &part).map_err(|error| format!("安装 {name} 失败：{error}"))?;
        let copied = std::fs::metadata(&part)
            .map_err(|error| format!("校验 {name} 失败：{error}"))?
            .len();
        if copied != source_len {
            return Err(format!("{name} 复制不完整：{copied}/{source_len} 字节"));
        }
        std::fs::rename(&part, target).map_err(|error| format!("替换 {name} 失败：{error}"))?;
        Ok(())
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&part);
    }
    result
}

fn find_named(root: &Path, name: &str) -> Option<PathBuf> {
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let entries = std::fs::read_dir(&dir).ok()?;
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_dir() {
                stack.push(path);
            } else if path
                .file_name()
                .and_then(|file| file.to_str())
                .is_some_and(|file| file.eq_ignore_ascii_case(name))
            {
                return Some(path);
            }
        }
    }
    None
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

    fn temp_dir(name: &str) -> PathBuf {
        let stamp = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|value| value.as_nanos())
            .unwrap_or(0);
        std::env::temp_dir().join(format!("fp-ffmpeg-{name}-{stamp}"))
    }

    #[test]
    fn pinned_archive_metadata_is_present() {
        assert!(DOWNLOAD_URL.ends_with(".zip"));
        assert_eq!(DOWNLOAD_SHA256.len(), 64);
    }

    #[test]
    fn install_copy_replaces_atomically_after_length_check() {
        let dir = temp_dir("copy");
        std::fs::create_dir_all(&dir).unwrap();
        let source = dir.join("source.exe");
        let target = dir.join("ffmpeg.exe");
        std::fs::write(&source, b"fresh-binary").unwrap();
        std::fs::write(&target, b"old").unwrap();
        install_copy(&source, &target).unwrap();
        assert_eq!(std::fs::read(&target).unwrap(), b"fresh-binary");
        assert!(!dir.join("ffmpeg.exe.tmp").exists());

        let empty = dir.join("empty.exe");
        std::fs::write(&empty, b"").unwrap();
        assert!(install_copy(&empty, &target).is_err());
        assert_eq!(std::fs::read(&target).unwrap(), b"fresh-binary");
        assert!(!dir.join("ffmpeg.exe.tmp").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
