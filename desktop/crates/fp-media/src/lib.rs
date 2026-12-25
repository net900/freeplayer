//! Range-aware fetching of CENC-encrypted media, ported from
//! `shell/lib/core/decryptor/decrypt_proxy.dart` (the worker half).
//!
//! The player asks for bytes; this module pulls only the ranges it needs from
//! the CDN, widens them to whole CENC samples, decrypts in memory and hands
//! back plaintext. Nothing is written to disk.
//!
//! Behavior kept from the Dart proxy:
//!
//! - The reference client's video User-Agent and `Accept-Encoding: identity`.
//! - Size from HEAD, falling back to a one-byte range (and retrying with a
//!   Referer when an edge answers 403).
//! - `moov` located by trying 256 KiB, 2 MiB and 8 MiB heads, then an 8 MiB
//!   tail for non-faststart files.
//! - A host that ignores Range and answers 200 is sliced locally once; files
//!   up to 64 MiB are kept, larger ones are not.
//! - The first 256 KiB of the open is kept: the player asks for that range
//!   next, so it is served without another CDN round trip.

use std::time::{Duration, Instant};

use fp_cenc::{CencError, Index};
use reqwest::header::{ACCEPT_ENCODING, CONTENT_RANGE, RANGE, REFERER, USER_AGENT};
use reqwest::redirect::{Attempt, Policy};
use reqwest::{Client, StatusCode};
use thiserror::Error;

mod server;

#[cfg(test)]
mod test_server;

pub use server::DecryptServer;

/// UA the reference client sends when pulling media directly from the CDN.
pub const VIDEO_USER_AGENT: &str = "com.phoenix.read/71332 (Linux; U; Android 16; zh_CN; \
25053RT47C; Build/BP2A.250605.031.A3; Cronet/TTNetVersion:04657795 2026-01-23 \
QuicVersion:c67e9834 2025-09-08)";

pub(crate) const FIRST_HOP: i64 = 256 * 1024;
pub(crate) const HOP: i64 = 2 * 1024 * 1024;
/// A host that ignores Range answers every request with the whole file. The
/// first such answer is kept and sliced locally; larger media are not held in
/// RAM.
const WHOLE_MAX: i64 = 64 << 20;
const MAX_REDIRECTS: usize = 5;

pub(crate) fn redirect_policy() -> Policy {
    Policy::custom(|attempt: Attempt<'_>| {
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
    })
}

#[derive(Debug, Error)]
pub enum MediaError {
    #[error("{0}")]
    Message(String),
    #[error(transparent)]
    Http(#[from] reqwest::Error),
    #[error(transparent)]
    Cenc(#[from] CencError),
    #[error(transparent)]
    Io(#[from] std::io::Error),
    #[error("size probe task failed: {0}")]
    Join(#[from] tokio::task::JoinError),
}

fn msg(message: impl Into<String>) -> MediaError {
    MediaError::Message(message.into())
}

/// `keyFromHex` from `cenc_native.dart`: fewer than 32 hex characters means
/// "no key"; invalid pairs are an error.
pub fn key_from_hex(hex: &str) -> Option<Vec<u8>> {
    let clean = hex.trim();
    if clean.len() < 32 || !clean.len().is_multiple_of(2) || !clean.is_ascii() {
        return None;
    }
    let mut out = Vec::with_capacity(clean.len() / 2);
    for pair in clean.as_bytes().as_chunks::<2>().0 {
        let nibble = |byte: u8| (byte as char).to_digit(16);
        out.push((nibble(pair[0])? * 16 + nibble(pair[1])?) as u8);
    }
    Some(out)
}

#[derive(Debug)]
pub struct MediaSource {
    client: Client,
    url: String,
    key: Vec<u8>,
    size: i64,
    index: Index,
    /// Memory caches mutated while requests run concurrently. The lock is only
    /// held for short slice/inspect operations, never across a network fetch.
    cache: std::sync::Mutex<MediaCache>,
}

#[derive(Debug)]
struct MediaCache {
    whole: Option<Vec<u8>>,
    head: Option<Vec<u8>>,
    plain_prefix: Option<Vec<u8>>,
    last_used: Instant,
}

impl MediaSource {
    /// Opens an encrypted URL with a default client.
    pub async fn open(url: &str, key_hex: &str) -> Result<Self, MediaError> {
        let client = Client::builder()
            .connect_timeout(Duration::from_secs(15))
            // A stalled CDN read must not hold the decrypt proxy and player in
            // "loading" forever; ranges are small enough for a 30 s read gap.
            .read_timeout(Duration::from_secs(30))
            .pool_idle_timeout(Some(Duration::from_secs(20)))
            .redirect(redirect_policy())
            .build()?;
        Self::open_with_client(&client, url, key_hex).await
    }

    /// Registers an encrypted URL and builds its index.
    pub async fn open_with_client(
        client: &Client,
        url: &str,
        key_hex: &str,
    ) -> Result<Self, MediaError> {
        let key = key_from_hex(key_hex).ok_or_else(|| msg("解密库不可用或密钥无效"))?;
        if key.is_empty() {
            return Err(msg("解密库不可用或密钥无效"));
        }

        // Size discovery and the first head fetch run together: waiting for
        // the HEAD round trip before every episode switch was the bulk of the
        // one-second delay between episodes.
        let mut size_probe = Some(tokio::spawn({
            let client = client.clone();
            let url = url.to_string();
            async move { probe_size(&client, &url).await }
        }));

        let mut whole: Option<Vec<u8>> = None;
        let mut index: Option<Index> = None;
        // A 200 answer already contains the whole file: retrying larger
        // windows would download it again for nothing.
        let mut complete = false;
        let mut size = 0i64;
        let mut head: Option<Vec<u8>> = None;

        for window in [256 << 10i64, 2 << 20, 8 << 20] {
            let end = if size > 0 {
                window.min(size) - 1
            } else {
                window - 1
            };
            let got = fetch_range(client, url, 0, end).await?;
            if size <= 0 {
                let probe = size_probe.take().expect("size probe only awaited once");
                size = probe.await??;
                if size <= 0 {
                    return Err(msg("无法获取视频大小"));
                }
            }
            complete = got.status == 200 && got.bytes.len() as i64 >= size;
            if complete {
                if size <= WHOLE_MAX {
                    whole = Some(got.bytes.clone());
                }
                // The body already holds the whole file, so parse it directly:
                // a non-faststart file keeps `moov` after the first probe window.
                if head.is_none() {
                    head = Some(slice(&got.bytes, 0, end));
                }
                index = fp_cenc::parse_index_window(&got.bytes, 0, size).ok();
                break;
            }
            if head.is_none() {
                head = Some(got.bytes.clone());
            }
            index = fp_cenc::parse_index_window(&got.bytes, 0, size).ok();
            if index.is_some() || window >= size {
                break;
            }
        }

        if index.is_none() && !complete && size > (8 << 20) {
            let start = size - (8 << 20);
            let got = fetch_range(client, url, start, size - 1).await?;
            if got.status == 200 && size <= WHOLE_MAX {
                whole = Some(got.bytes.clone());
            }
            let source = whole.clone().unwrap_or_else(|| got.bytes.clone());
            let data = if got.status == 200 {
                slice(&source, start, size - 1)
            } else {
                got.bytes.clone()
            };
            index = fp_cenc::parse_index_window(&data, start, size).ok();
        }

        let index =
            index.ok_or_else(|| msg("无法解析视频索引：moov not found in the probed windows"))?;

        Ok(Self {
            client: client.clone(),
            url: url.to_string(),
            key,
            size,
            index,
            cache: std::sync::Mutex::new(MediaCache {
                whole,
                head,
                plain_prefix: None,
                last_used: Instant::now(),
            }),
        })
    }

    pub fn size(&self) -> i64 {
        self.size
    }

    /// Plaintext bytes from the warmed opening prefix, when the requested
    /// range is fully covered.
    pub fn plain_slice(&self, start: i64, end: i64) -> Option<Vec<u8>> {
        if start < 0 || end < start {
            return None;
        }
        let cache = self.cache.lock().unwrap_or_else(|error| error.into_inner());
        let prefix = cache.plain_prefix.as_ref()?;
        let len = prefix.len() as i64;
        if end >= len {
            return None;
        }
        Some(prefix[start as usize..=end as usize].to_vec())
    }

    pub fn index(&self) -> &Index {
        &self.index
    }

    pub fn last_used(&self) -> Instant {
        self.cache
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .last_used
    }

    /// Widens `[start, end]` so every overlapping sample is fetched whole.
    pub fn span_for(&self, start: i64, end: i64) -> (i64, i64) {
        self.index.span_for(start, end)
    }

    /// Decrypts samples fully covered by `data`, which starts at `start`.
    pub fn decrypt_window(&self, data: &mut [u8], start: i64) -> Result<(), MediaError> {
        // The native DLL does both in one call: sample CTR plus the `moov`
        // box renames (encv -> hvc1, senc/sinf -> free). Keep them together so
        // the plaintext is actually playable.
        self.index.decrypt_window(data, start, &self.key)?;
        self.index.apply_rewrites(data, start);
        Ok(())
    }

    /// Ciphertext for `[start, end]`, from memory when possible. The cache lock
    /// is released before the upstream request so concurrent range reads and
    /// metadata queries are not serialized behind one slow CDN hop.
    pub async fn fetch(&self, start: i64, end: i64) -> Result<Vec<u8>, MediaError> {
        if start < 0 || end < start {
            return Ok(Vec::new());
        }
        {
            let mut cache = self.cache.lock().unwrap_or_else(|error| error.into_inner());
            cache.last_used = Instant::now();
            if let Some(whole) = &cache.whole {
                return Ok(slice(whole, start, end));
            }
            if let Some(head) = &cache.head {
                if start < head.len() as i64 && end < head.len() as i64 {
                    return Ok(slice(head, start, end));
                }
            }
        }
        let got = fetch_range(&self.client, &self.url, start, end).await?;
        if got.status == 200 {
            // Range was ignored: the body starts at offset 0, not at [start].
            if got.bytes.len() as i64 >= self.size && self.size <= WHOLE_MAX {
                let mut cache = self.cache.lock().unwrap_or_else(|error| error.into_inner());
                if cache.whole.is_none() {
                    cache.whole = Some(got.bytes.clone());
                }
            }
            return Ok(slice(&got.bytes, start, end));
        }
        Ok(got.bytes)
    }

    /// Decrypt a prefix of the stream into memory so the first player read
    /// after an episode switch does not touch the CDN or decrypt again.
    pub async fn warm_prefix(&self, fraction: f64) -> Result<usize, MediaError> {
        if self.size <= 0 || fraction <= 0.0 {
            return Ok(0);
        }
        let end = ((self.size as f64 * fraction).ceil() as i64)
            .min(self.size)
            .min(2 << 20)
            - 1;
        if end < 0 {
            return Ok(0);
        }
        let data = self.read_range_inner(0, end).await?;
        let len = data.len();
        self.cache
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .plain_prefix = Some(data);
        Ok(len)
    }

    /// Plaintext for `[start, end]`, pulling and decrypting hop by hop.
    pub async fn read_range(&mut self, start: i64, end: i64) -> Result<Vec<u8>, MediaError> {
        self.read_range_inner(start, end).await
    }

    async fn read_range_inner(&self, start: i64, end: i64) -> Result<Vec<u8>, MediaError> {
        if start < 0 || end < start {
            return Err(msg("无效的读取范围"));
        }
        if self.size <= 0 {
            return Ok(Vec::new());
        }
        let end = end.min(self.size - 1);
        if end < start {
            return Ok(Vec::new());
        }
        let mut out = Vec::new();
        let mut cursor = start;
        {
            let cache = self.cache.lock().unwrap_or_else(|error| error.into_inner());
            if let Some(prefix) = &cache.plain_prefix {
                let prefix_len = prefix.len() as i64;
                if start < prefix_len {
                    let upto = end.min(prefix_len - 1);
                    out.extend_from_slice(&prefix[start as usize..=upto as usize]);
                    cursor = upto + 1;
                }
            }
        }
        while cursor <= end {
            let hop = if cursor == start { FIRST_HOP } else { HOP };
            let mut chunk_end = (cursor + hop - 1).min(end);
            let (span_start, span_end) = self.span_for(cursor, chunk_end);
            let mut fetched = self.fetch(span_start, span_end).await?;
            if fetched.is_empty() {
                break;
            }
            if (fetched.len() as i64) < span_end - span_start + 1 {
                // Never hand back bytes beyond the caller's requested end and
                // stop before a sample that a short response cut in half.
                let available_end = span_start.saturating_add(fetched.len() as i64);
                let safe_end = self.index.safe_end(span_start, available_end);
                chunk_end = chunk_end.min(safe_end - 1);
                if chunk_end < cursor {
                    break;
                }
            }
            self.decrypt_window(&mut fetched, span_start)?;
            let from = (cursor - span_start) as usize;
            let to = (chunk_end.min(span_end) - span_start + 1) as usize;
            if to > from && to <= fetched.len() {
                out.extend_from_slice(&fetched[from..to]);
            }
            cursor = chunk_end.min(span_end) + 1;
        }
        Ok(out)
    }

    /// Whole decrypted file. Only for tests and the no-Range fallback path;
    /// playback should use [`MediaSource::read_range`].
    pub async fn read_all(&mut self) -> Result<Vec<u8>, MediaError> {
        self.read_range(0, self.size - 1).await
    }
}

struct Fetched {
    bytes: Vec<u8>,
    status: u16,
}

async fn open_media_get(
    client: &Client,
    url: &str,
    start: i64,
    end: i64,
    with_referer: bool,
) -> Result<reqwest::Response, MediaError> {
    let mut request = client
        .get(url)
        .header(RANGE, format!("bytes={start}-{end}"))
        .header(USER_AGENT, VIDEO_USER_AGENT)
        .header(ACCEPT_ENCODING, "identity");
    if with_referer {
        if let Ok(uri) = reqwest::Url::parse(url) {
            if let Some(host) = uri.host_str() {
                request = request.header(REFERER, format!("{}://{}/", uri.scheme(), host));
            }
        }
    }
    Ok(request.send().await?)
}

/// A range GET with the media headers. `with_referer` is the one-shot retry
/// for edges that answer 403 until a Referer is present.
async fn fetch_range(
    client: &Client,
    url: &str,
    start: i64,
    end: i64,
) -> Result<Fetched, MediaError> {
    let mut response = open_media_get(client, url, start, end, false).await?;
    if response.status() == StatusCode::FORBIDDEN {
        response = open_media_get(client, url, start, end, true).await?;
    }
    let status = response.status().as_u16();
    if status != 200 && status != 206 {
        return Err(msg(format!("上游返回 {status}")));
    }
    let limit = usize::try_from(WHOLE_MAX).unwrap_or(usize::MAX);
    if response
        .content_length()
        .is_some_and(|length| length > limit as u64)
    {
        return Err(msg("上游响应过大"));
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await? {
        if chunk.len() > limit - bytes.len() {
            return Err(msg("上游响应过大"));
        }
        bytes.extend_from_slice(&chunk);
    }
    if status == 206 {
        if let Some(range) = response
            .headers()
            .get(CONTENT_RANGE)
            .and_then(|value| value.to_str().ok())
        {
            let range = range.trim();
            let expected_prefix = format!("bytes {start}-");
            if !range.to_ascii_lowercase().starts_with(&expected_prefix) {
                return Err(msg("上游返回了不匹配的 Content-Range"));
            }
        }
        let expected = end
            .checked_sub(start)
            .and_then(|length| length.checked_add(1))
            .unwrap_or(0);
        if expected > 0 && bytes.len() as i64 > expected {
            return Err(msg("上游返回了超出请求范围的数据"));
        }
    }
    Ok(Fetched { bytes, status })
}

async fn probe_size(client: &Client, url: &str) -> Result<i64, MediaError> {
    if let Ok(response) = client
        .head(url)
        .header(USER_AGENT, VIDEO_USER_AGENT)
        .header(ACCEPT_ENCODING, "identity")
        .send()
        .await
    {
        if response.status().is_success() {
            if let Some(length) = response.content_length() {
                if length > 0 {
                    return i64::try_from(length).map_err(|_| msg("上游返回的文件大小无效"));
                }
            }
        }
    }
    let mut response = open_media_get(client, url, 0, 0, false).await?;
    if response.status() == StatusCode::FORBIDDEN {
        response = open_media_get(client, url, 0, 0, true).await?;
    }
    let status = response.status();
    if status != StatusCode::OK && status != StatusCode::PARTIAL_CONTENT {
        return Err(msg(format!("上游返回 {}", status.as_u16())));
    }
    let range = response
        .headers()
        .get(CONTENT_RANGE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("")
        .to_string();
    // A host that ignores Range answers this one-byte request with the whole
    // file and no Content-Range; its Content-Length is the size. Read only the
    // headers and drop the response instead of downloading the whole video.
    let length = response.content_length();
    drop(response);
    let from_range = range
        .rsplit('/')
        .next()
        .and_then(|total| total.trim().parse::<u64>().ok())
        .and_then(|total| i64::try_from(total).ok())
        .unwrap_or(0);
    if from_range > 0 {
        return Ok(from_range);
    }
    Ok(length
        .and_then(|value| i64::try_from(value).ok())
        .unwrap_or(0))
}

fn slice(data: &[u8], start: i64, end: i64) -> Vec<u8> {
    if start < 0 || start as usize >= data.len() {
        return Vec::new();
    }
    let start = start as usize;
    let stop = ((end + 1).max(0) as usize).min(data.len());
    if stop <= start {
        return Vec::new();
    }
    data[start..stop].to_vec()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture(name: &str) -> Vec<u8> {
        let path = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("tests/fixtures")
            .join(name);
        std::fs::read(&path).unwrap_or_else(|error| panic!("read {}: {error}", path.display()))
    }

    fn key_hex() -> String {
        String::from_utf8(fixture("key.hex"))
            .unwrap()
            .trim()
            .to_string()
    }

    #[test]
    fn key_hex_requires_32_characters() {
        assert_eq!(key_from_hex("00").map(|key| key.len()), None);
        assert_eq!(key_from_hex("xyz"), None);
        assert_eq!(
            key_from_hex("00112233445566778899aabbccddeeff").map(|key| key.len()),
            Some(16)
        );
        assert_eq!(
            key_from_hex("00112233445566778899aabbccddeeff0011223344556677").map(|key| key.len()),
            Some(24)
        );
        // Non-ASCII bytes must be rejected, never sliced at a char boundary.
        assert_eq!(key_from_hex(&"😀".repeat(8)), None);
        assert_eq!(key_from_hex("00112233445566778899aabbccddee😀"), None);
        assert_eq!(
            key_from_hex("00112233445566778899AABBCCDDEEFF").map(|key| key.len()),
            Some(16)
        );
    }

    #[test]
    fn slice_clamps_like_the_dart_helper() {
        let data = [0u8, 1, 2, 3, 4];
        assert_eq!(slice(&data, 0, 99), vec![0, 1, 2, 3, 4]);
        assert_eq!(slice(&data, 2, 3), vec![2, 3]);
        assert_eq!(slice(&data, 5, 9), Vec::<u8>::new());
        assert_eq!(slice(&data, 3, 1), Vec::<u8>::new());
    }

    #[tokio::test]
    async fn opens_and_reads_the_shared_fixture() {
        let server = TestServer::start(fixture("enc.mp4"), false, None).await;
        let mut media = MediaSource::open(&server.url(), &key_hex()).await.unwrap();
        assert_eq!(media.size(), fixture("enc.mp4").len() as i64);
        assert!(!media.index().samples.is_empty());

        let plain = media.read_all().await.unwrap();
        assert_eq!(plain, fixture("plain.mp4"));
    }

    #[tokio::test]
    async fn ranged_reads_match_the_plain_slice() {
        let encrypted = fixture("enc.mp4");
        let plain = fixture("plain.mp4");
        let server = TestServer::start(encrypted.clone(), false, None).await;
        let mut media = MediaSource::open(&server.url(), &key_hex()).await.unwrap();

        for (start, end) in [(0i64, 31i64), (100, 199), (300, 334), (120, 120)] {
            let got = media.read_range(start, end).await.unwrap();
            assert_eq!(
                got,
                plain[start as usize..=(end as usize).min(plain.len() - 1)],
                "range {start}..={end}"
            );
        }
    }

    #[tokio::test]
    async fn a_host_that_ignores_range_is_sliced_locally() {
        let encrypted = fixture("enc.mp4");
        let plain = fixture("plain.mp4");
        let server = TestServer::start(encrypted, true, None).await;
        let mut media = MediaSource::open(&server.url(), &key_hex()).await.unwrap();
        assert_eq!(media.read_range(100, 199).await.unwrap(), plain[100..200]);
        assert_eq!(media.read_all().await.unwrap(), plain);
    }

    #[tokio::test]
    async fn a_403_is_retried_once_with_a_referer() {
        let encrypted = fixture("enc.mp4");
        let plain = fixture("plain.mp4");
        let server = TestServer::start(encrypted, false, Some("http://127.0.0.1/")).await;
        let mut media = MediaSource::open(&server.url(), &key_hex()).await.unwrap();
        assert_eq!(media.read_all().await.unwrap(), plain);
    }

    #[tokio::test]
    async fn an_invalid_key_is_rejected_before_any_request() {
        let error = MediaSource::open("http://127.0.0.1:1/x.mp4", "not-a-key")
            .await
            .unwrap_err();
        assert_eq!(error.to_string(), "解密库不可用或密钥无效");
    }

    #[tokio::test]
    async fn an_upstream_error_is_reported() {
        let server = TestServer::start(fixture("enc.mp4"), false, None).await;
        let mut media = MediaSource::open(&server.url(), &key_hex()).await.unwrap();
        // Drop the memory caches and point at a missing path: the next read
        // has to go upstream.
        {
            let mut cache = media.cache.lock().unwrap();
            cache.head = None;
            cache.whole = None;
        }
        media.url = format!("{}/missing.mp4", server.origin());
        let error = media.read_range(0, 334).await.unwrap_err();
        assert_eq!(error.to_string(), "上游返回 404");
    }

    fn boxed(typ: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(8 + payload.len());
        out.extend_from_slice(&((8 + payload.len()) as u32).to_be_bytes());
        out.extend_from_slice(typ);
        out.extend_from_slice(payload);
        out
    }

    fn full_box(typ: &[u8; 4], body: &[u8]) -> Vec<u8> {
        let mut payload = vec![0, 0, 0, 0];
        payload.extend_from_slice(body);
        boxed(typ, &payload)
    }

    #[tokio::test]
    async fn a_complete_range_ignored_response_with_a_late_moov_is_parsed() {
        // A non-faststart file keeps moov after the first 256 KiB probe window.
        // The origin ignores Range and answers every request with the whole file.
        let stsz = full_box(b"stsz", &[0, 0, 0, 8, 0, 0, 0, 1]);
        let stsc = full_box(b"stsc", &[0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1]);
        let stco = full_box(b"stco", &[0, 0, 0, 1, 0, 0, 0, 16]);
        let mut trak_payload = Vec::new();
        trak_payload.extend_from_slice(&stsz);
        trak_payload.extend_from_slice(&stsc);
        trak_payload.extend_from_slice(&stco);
        let moov = boxed(b"moov", &boxed(b"trak", &trak_payload));
        let mut file = boxed(b"free", &vec![0u8; 300 * 1024]);
        file.extend_from_slice(&moov);
        let size = file.len() as i64;

        let server = TestServer::start(file, true, None).await;
        let media = MediaSource::open(&server.url(), &key_hex()).await.unwrap();
        assert_eq!(media.size(), size);
        assert_eq!(media.index().samples.len(), 1);
    }

    use crate::test_server::TestServer;
}
