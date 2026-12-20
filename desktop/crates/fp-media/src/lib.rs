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
    if clean.len() < 32 || !clean.len().is_multiple_of(2) {
        return None;
    }
    let mut out = Vec::with_capacity(clean.len() / 2);
    for i in (0..clean.len()).step_by(2) {
        out.push(u8::from_str_radix(&clean[i..i + 2], 16).ok()?);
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
            .pool_idle_timeout(Some(Duration::from_secs(20)))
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
            if complete && size <= WHOLE_MAX {
                whole = Some(got.bytes.clone());
            }
            let data = if complete {
                slice(&got.bytes, 0, end)
            } else {
                got.bytes.clone()
            };
            if head.is_none() {
                head = Some(data.clone());
            }
            index = fp_cenc::parse_index_window(&data, 0, size).ok();
            if index.is_some() || window >= size || complete {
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
            whole,
            head,
            plain_prefix: None,
            last_used: Instant::now(),
        })
    }

    pub fn size(&self) -> i64 {
        self.size
    }

    /// Plaintext bytes from the warmed opening prefix, when the requested
    /// range is fully covered.
    pub fn plain_slice(&self, start: i64, end: i64) -> Option<Vec<u8>> {
        let prefix = self.plain_prefix.as_ref()?;
        if start < 0 || end < start {
            return None;
        }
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
        self.last_used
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

    /// Ciphertext for `[start, end]`, from memory when possible.
    pub async fn fetch(&mut self, start: i64, end: i64) -> Result<Vec<u8>, MediaError> {
        self.last_used = Instant::now();
        if let Some(whole) = &self.whole {
            return Ok(slice(whole, start, end));
        }
        if let Some(head) = &self.head {
            if start < head.len() as i64 && end < head.len() as i64 {
                return Ok(slice(head, start, end));
            }
        }
        let got = fetch_range(&self.client, &self.url, start, end).await?;
        if got.status == 200 {
            // Range was ignored: the body starts at offset 0, not at [start].
            if got.bytes.len() as i64 >= self.size && self.size <= WHOLE_MAX {
                self.whole = Some(got.bytes.clone());
            }
            return Ok(slice(&got.bytes, start, end));
        }
        Ok(got.bytes)
    }

    /// Decrypt a prefix of the stream into memory so the first player read
    /// after an episode switch does not touch the CDN or decrypt again.
    pub async fn warm_prefix(&mut self, fraction: f64) -> Result<usize, MediaError> {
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
        let data = self.read_range(0, end).await?;
        let len = data.len();
        self.plain_prefix = Some(data);
        Ok(len)
    }

    /// Plaintext for `[start, end]`, pulling and decrypting hop by hop.
    pub async fn read_range(&mut self, start: i64, end: i64) -> Result<Vec<u8>, MediaError> {
        let mut out = Vec::new();
        let mut cursor = start;
        if let Some(prefix) = &self.plain_prefix {
            let prefix_len = prefix.len() as i64;
            if start < prefix_len {
                let upto = end.min(prefix_len - 1);
                out.extend_from_slice(&prefix[start as usize..=upto as usize]);
                cursor = upto + 1;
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
                chunk_end = span_start + fetched.len() as i64 - 1;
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
    let bytes = response.bytes().await?.to_vec();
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
                    return Ok(length as i64);
                }
            }
        }
    }
    let mut response = open_media_get(client, url, 0, 0, false).await?;
    if response.status() == StatusCode::FORBIDDEN {
        response = open_media_get(client, url, 0, 0, true).await?;
    }
    let range = response
        .headers()
        .get(CONTENT_RANGE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or("")
        .to_string();
    // A host that ignores Range answers this one-byte request with the whole
    // file and no Content-Range; its Content-Length is the size.
    let length = response.content_length();
    let _ = response.bytes().await;
    let from_range = range
        .rsplit('/')
        .next()
        .and_then(|total| total.trim().parse::<i64>().ok())
        .unwrap_or(0);
    if from_range > 0 {
        return Ok(from_range);
    }
    Ok(length.map(|value| value as i64).unwrap_or(0))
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
        media.head = None;
        media.whole = None;
        media.url = format!("{}/missing.mp4", server.origin());
        let error = media.read_range(0, 334).await.unwrap_err();
        assert_eq!(error.to_string(), "上游返回 404");
    }

    use crate::test_server::TestServer;
}
