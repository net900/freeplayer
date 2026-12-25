use std::io::{self, BufReader, Read, Seek, SeekFrom};
use std::net::IpAddr;
use std::thread;
use std::time::Duration;

use ureq::unversioned::resolver::{DefaultResolver, ResolvedSocketAddrs, Resolver};
use ureq::unversioned::transport::{DefaultConnector, NextTimeout};
use url::Url;

use super::MediaSource;
use crate::{Error, Result};

const READ_AHEAD: usize = 1 << 20;
/// Forward seeks up to this far are served by reading and discarding instead of a new request.
const SKIP_BY_READING: u64 = 256 * 1024;
const RETRIES: u32 = 3;
/// The first bytes of the stream are kept so that rewinding into them (container probing)
/// works even when the server does not support `Range`.
const HEAD_CACHE: usize = 256 * 1024;

/// A progressive HTTP(S) download using `Range` requests for seeking.
pub struct HttpSource {
    url: Url,
    agent: ureq::Agent,
    expires_at: Option<u64>,
    len: Option<u64>,
    seekable: bool,
    /// Logical read position.
    pos: u64,
    /// Position of `body` in the stream. `pos < body_pos` means reads come from `head`.
    body_pos: u64,
    /// Bytes `0..head.len()` of the stream, while they were read contiguously from the start.
    head: Vec<u8>,
    body: Option<BufReader<ureq::BodyReader<'static>>>,
}

impl HttpSource {
    pub fn open(url: Url) -> Result<Self> {
        Self::open_with_policy(url, None)
    }

    /// Progressive media only. Never uses OS proxy settings or follows a redirect,
    /// including when reconnecting for a Range seek.
    pub fn open_direct_https(url: Url, expires_at: u64) -> Result<Self> {
        let Some(url::Host::Domain(host)) = url.host() else {
            return Err(Error::Http("direct media requires a remote hostname".into()));
        };
        let host = host.trim_end_matches('.');
        if url.scheme() != "https" || !host.contains('.') || host.ends_with(".invalid")
            || host.ends_with(".localhost") || !url.username().is_empty()
            || url.password().is_some() || url.fragment().is_some() {
            return Err(Error::Http("invalid direct media HTTPS target".into()));
        }
        Self::open_with_policy(url, Some(expires_at))
    }

    fn open_with_policy(url: Url, expires_at: Option<u64>) -> Result<Self> {
        let config = ureq::Agent::config_builder()
            .timeout_connect(Some(Duration::from_secs(10)))
            .timeout_recv_response(Some(Duration::from_secs(15)))
            // A body that stops arriving must eventually error so a detached reader thread exits.
            .timeout_recv_body(Some(Duration::from_secs(30)));
        let agent = if expires_at.is_some() {
            let config = config.https_only(true).proxy(None).max_redirects(0).http_status_as_error(false)
                .timeout_resolve(Some(Duration::from_secs(5))).build();
            ureq::Agent::with_parts(config, DefaultConnector::default(), RemoteResolver::default())
        } else {
            config.build().new_agent()
        };
        let mut src = Self {
            url,
            agent,
            expires_at,
            len: None,
            seekable: false,
            pos: 0,
            body_pos: 0,
            head: Vec::new(),
            body: None,
        };
        let resp = src.request(0).map_err(|e| Error::Http(e.to_string()))?;
        if src.expires_at.is_some() {
            validate_direct_response(&resp, 0, None)?;
        }
        let status = resp.status().as_u16();
        let header = |name: &str| {
            resp.headers().get(name).and_then(|v| v.to_str().ok()).map(str::to_owned)
        };
        match status {
            206 => {
                src.seekable = true;
                src.len = header("content-range").as_deref().and_then(parse_content_range_total);
            }
            200 => {
                src.seekable = header("accept-ranges").is_some_and(|v| v.eq_ignore_ascii_case("bytes"));
                src.len = header("content-length").and_then(|v| v.parse().ok());
            }
            other => return Err(Error::Http(format!("unexpected status {other}"))),
        }
        src.body = Some(BufReader::with_capacity(READ_AHEAD, resp.into_body().into_reader()));
        Ok(src)
    }

    fn expired(&self) -> bool {
        self.expires_at.is_some_and(|expiry| !std::time::UNIX_EPOCH.elapsed()
            .is_ok_and(|elapsed| elapsed.as_secs() < expiry))
    }

    fn request(&self, from: u64) -> std::result::Result<ureq::http::Response<ureq::Body>, ureq::Error> {
        if self.expired() {
            return Err(ureq::Error::Io(io::Error::other("direct media plan expired")));
        }
        let request = self.agent.get(self.url.as_str()).header("Range", format!("bytes={from}-"));
        if self.expires_at.is_some() {
            return request.header("Accept-Encoding", "identity").call();
        }
        request.call()
    }

    /// (Re)connects at `self.pos`, retrying with exponential backoff.
    fn connect(&mut self) -> io::Result<()> {
        let mut last_err = None;
        for attempt in 0..RETRIES {
            if self.expired() { return Err(io::Error::other("direct media plan expired")); }
            if attempt > 0 {
                thread::sleep(Duration::from_millis(200 << attempt));
            }
            match self.request(self.pos) {
                Ok(resp) if self.expires_at.is_some() || resp.status().as_u16() == 206 || self.pos == 0 => {
                    if self.expires_at.is_some() {
                        validate_direct_response(&resp, self.pos, self.len).map_err(io::Error::other)?;
                    }
                    self.body_pos = self.pos;
                    self.body = Some(BufReader::with_capacity(READ_AHEAD, resp.into_body().into_reader()));
                    return Ok(());
                }
                Ok(resp) => {
                    return Err(io::Error::other(format!(
                        "server ignored Range request (status {})",
                        resp.status().as_u16()
                    )));
                }
                Err(e) => last_err = Some(e),
            }
        }
        Err(io::Error::other(format!("HTTP reconnect failed: {}", last_err.unwrap())))
    }

    fn at_end(&self) -> bool {
        self.len.is_some_and(|len| self.pos >= len)
    }
}

impl Read for HttpSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() || self.at_end() {
            return Ok(0);
        }
        if self.pos < self.body_pos {
            // Rewound into the cached head of the stream.
            let start = self.pos as usize;
            let n = buf.len().min(self.body_pos as usize - start);
            buf[..n].copy_from_slice(&self.head[start..start + n]);
            self.pos += n as u64;
            return Ok(n);
        }
        for _ in 0..RETRIES {
            if self.body.is_none() {
                self.connect()?;
            }
            match self.body.as_mut().unwrap().read(buf) {
                // A 0-byte read before the known end means the connection dropped.
                Ok(0) if !self.at_end() && self.len.is_some() && self.seekable => self.body = None,
                Ok(n) => {
                    if self.head.len() as u64 == self.body_pos && self.head.len() < HEAD_CACHE {
                        let keep = n.min(HEAD_CACHE - self.head.len());
                        self.head.extend_from_slice(&buf[..keep]);
                    }
                    self.pos += n as u64;
                    self.body_pos = self.pos;
                    return Ok(n);
                }
                Err(_) if self.seekable => self.body = None,
                Err(e) => return Err(e),
            }
        }
        Err(io::Error::other("HTTP stream kept dropping"))
    }
}

impl Seek for HttpSource {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        let target = match pos {
            SeekFrom::Start(p) => p,
            SeekFrom::Current(d) => self.pos.checked_add_signed(d).ok_or_else(invalid_seek)?,
            SeekFrom::End(d) => {
                let len = self.len.ok_or_else(|| io::Error::other("length unknown"))?;
                len.checked_add_signed(d).ok_or_else(invalid_seek)?
            }
        };
        if target == self.pos {
            return Ok(target);
        }
        if target <= self.body_pos && self.body_pos <= self.head.len() as u64 {
            // Everything up to the body position is cached: no request needed.
            self.pos = target;
            return Ok(target);
        }
        // Past the cache: continue from the body position.
        self.pos = self.pos.max(self.body_pos);
        let forward = target.saturating_sub(self.pos);
        if target > self.pos && (forward <= SKIP_BY_READING || !self.seekable) && !self.at_end() {
            let copied = io::copy(&mut self.by_ref().take(forward), &mut io::sink())?;
            if copied == forward {
                return Ok(target);
            }
        }
        if !self.seekable {
            return Err(io::Error::new(io::ErrorKind::Unsupported, "source is not seekable"));
        }
        self.pos = target;
        self.body_pos = target;
        self.body = None; // reconnect lazily on next read
        Ok(target)
    }

    fn stream_position(&mut self) -> io::Result<u64> {
        Ok(self.pos)
    }
}

impl MediaSource for HttpSource {
    fn byte_len(&self) -> Option<u64> {
        self.len
    }
    fn is_seekable(&self) -> bool {
        self.seekable
    }
    fn is_live(&self) -> bool {
        false
    }
    fn description(&self) -> String {
        self.url.to_string()
    }
}

fn validate_direct_response<T>(resp: &ureq::http::Response<T>, from: u64, len: Option<u64>) -> Result<()> {
    let headers = resp.headers();
    if headers.get_all("content-encoding").iter().any(|encoding|
        !encoding.to_str().is_ok_and(|value| value.eq_ignore_ascii_case("identity"))) {
        return Err(Error::Http("encoded direct media response".into()));
    }
    let status = resp.status().as_u16();
    if status == 200 && from == 0 && !headers.contains_key("content-range") {
        return Ok(());
    }
    if status != 206 {
        return Err(Error::Http(format!("unexpected direct media status {status}")));
    }
    let range = headers.get("content-range").and_then(|value| value.to_str().ok())
        .and_then(|value| value.strip_prefix("bytes ")).and_then(|range| {
            let (span, total) = range.split_once('/')?;
            let (start, end) = span.split_once('-')?;
            Some((start.parse::<u64>().ok()?, end.parse::<u64>().ok()?, total.parse::<u64>().ok()?))
        });
    let Some((start, end, total)) = range else { return Err(Error::Http("invalid direct media Content-Range".into())); };
    if start != from || start > end || end >= total || len.is_some_and(|known| total != known)
        || headers.get("content-length").is_some_and(|value|
            value.to_str().ok().and_then(|value| value.parse::<u64>().ok()) != Some(end - start + 1)) {
        return Err(Error::Http("mismatched direct media Content-Range".into()));
    }
    Ok(())
}

#[derive(Debug, Default)]
struct RemoteResolver(DefaultResolver);

impl Resolver for RemoteResolver {
    fn resolve(&self, uri: &ureq::http::Uri, config: &ureq::config::Config, timeout: NextTimeout)
        -> std::result::Result<ResolvedSocketAddrs, ureq::Error> {
        let addresses = self.0.resolve(uri, config, timeout)?;
        let mut remote = self.empty();
        for address in addresses.iter() {
            if is_remote(address.ip()) { remote.push(*address); }
        }
        if remote.is_empty() { Err(ureq::Error::HostNotFound) } else { Ok(remote) }
    }
}

fn is_remote(ip: IpAddr) -> bool {
    // This is only used for direct HTTPS, not the legacy HTTP source. Match
    // the V2 metadata resolver's exclusions for special-use address space.
    match ip {
        IpAddr::V4(ip) => !matches!(ip.octets(),
            [0 | 10 | 127 | 224..=255, ..]
            | [100, 64..=127, ..]
            | [169, 254, ..]
            | [172, 16..=31, ..]
            | [192, 0, 0 | 2, _]
            | [192, 88, 99, _]
            | [192, 168, ..]
            | [198, 18 | 19, ..]
            | [198, 51, 100, _]
            | [203, 0, 113, _]
        ),
        IpAddr::V6(ip) => {
            let [a, b, ..] = ip.segments();
            a & 0xe000 == 0x2000
                && !(a == 0x2001 && (b <= 0x01ff || b == 0x0db8))
                && a != 0x2002
                && !(a == 0x3fff && b <= 0x0fff)
        }
    }
}

fn invalid_seek() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidInput, "seek out of range")
}

/// `bytes 0-99/1234` -> `Some(1234)`; `bytes 0-99/*` -> `None`.
fn parse_content_range_total(v: &str) -> Option<u64> {
    v.rsplit('/').next()?.trim().parse().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_content_range() {
        assert_eq!(parse_content_range_total("bytes 0-99/1234"), Some(1234));
        assert_eq!(parse_content_range_total("bytes 0-99/*"), None);
    }
}
