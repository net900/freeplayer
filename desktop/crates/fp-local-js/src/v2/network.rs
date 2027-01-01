//! Network policy for the explicitly configured live V2 transport.

use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, SocketAddr};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};

use reqwest::dns::{Name, Resolve, Resolving};
use url::{Host, Origin, Url};

use super::{https_url, V2Error};

pub(super) fn public_origin(raw: &str) -> Result<Origin, V2Error> {
    let raw = raw.strip_suffix('/').unwrap_or(raw);
    let url = https_url(raw)?;
    let host = public_url_host(&url)?;
    let authority = raw.strip_prefix("https://").unwrap_or_default();
    // Compare the full authority, not the normalized URL path. A URL parser
    // can turn paths such as /a/.. into /, and accept escaped host spellings.
    let port = url.port_or_known_default().unwrap_or_default();
    if port == 0 || !(authority == format!("{host}:{port}") || (port == 443 && authority == host)) {
        return Err(V2Error::host(
            "V2 live allowlist entries must be exact HTTPS origins",
        ));
    }
    Ok(url.origin())
}

pub(super) fn public_url_host(url: &Url) -> Result<&str, V2Error> {
    match url.host() {
        Some(Host::Domain(host)) if is_public_host(host) => Ok(host),
        _ => Err(V2Error::host("V2 live HTTP requires a public DNS hostname")),
    }
}

fn is_public_host(host: &str) -> bool {
    let Some((_, tld)) = host.rsplit_once('.') else {
        return false;
    };
    host.len() <= 253
        && tld.as_bytes().iter().any(u8::is_ascii_alphabetic)
        && !matches!(
            tld,
            "alt"
                | "arpa"
                | "corp"
                | "example"
                | "home"
                | "internal"
                | "invalid"
                | "lan"
                | "local"
                | "localdomain"
                | "localhost"
                | "onion"
                | "test"
        )
        && ![
            "example.com",
            "example.net",
            "example.org",
            "localhost.localdomain",
        ]
        .iter()
        .any(|reserved| {
            host == *reserved
                || host
                    .strip_suffix(reserved)
                    .is_some_and(|s| s.ends_with('.'))
        })
        && host.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && !label.starts_with('-')
                && !label.ends_with('-')
                && label
                    .bytes()
                    .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'-')
        })
}

const DNS_TTL: Duration = Duration::from_secs(300);
type DnsEntry = (Instant, Vec<SocketAddr>);
static DNS_CACHE: LazyLock<Mutex<HashMap<String, DnsEntry>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

pub(super) struct PublicResolver;

impl Resolve for PublicResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let host = name.as_str().to_owned();
        Box::pin(async move {
            if !is_public_host(&host) {
                return Err(io::Error::other("V2 DNS requires a public hostname").into());
            }
            if let Some(addresses) = {
                let cache = DNS_CACHE.lock().unwrap_or_else(|e| e.into_inner());
                cache.get(&host).and_then(|(at, addresses)| {
                    (at.elapsed() < DNS_TTL).then(|| addresses.clone())
                })
            } {
                if !addresses.is_empty() {
                    return Ok(Box::new(addresses.into_iter()) as reqwest::dns::Addrs);
                }
            }
            // Look up an absolute name (no OS search suffix). Give reqwest
            // only the filtered socket addresses; it does not resolve again.
            // The connection still uses the original hostname for TLS/SNI.
            let absolute = format!("{host}.");
            let addresses = tokio::net::lookup_host((absolute.as_str(), 0)).await;
            let filtered = match addresses {
                Ok(addresses) => public_addresses(addresses),
                Err(error) => {
                    // Fall back to a stale cached answer while DNS is flaky.
                    let cache = DNS_CACHE.lock().unwrap_or_else(|e| e.into_inner());
                    if let Some((_, stale)) = cache.get(&host) {
                        return Ok(Box::new(stale.clone().into_iter())
                            as reqwest::dns::Addrs);
                    }
                    return Err(error.into());
                }
            }?;
            let stored: Vec<SocketAddr> = filtered.clone().collect();
            {
                let mut cache = DNS_CACHE.lock().unwrap_or_else(|e| e.into_inner());
                if cache.len() >= 128 {
                    cache.clear();
                }
                cache.insert(host, (Instant::now(), stored));
            }
            Ok(Box::new(filtered) as reqwest::dns::Addrs)
        })
    }
}

fn public_addresses(
    addresses: impl Iterator<Item = SocketAddr>,
) -> io::Result<std::vec::IntoIter<SocketAddr>> {
    let filtered: Vec<_> = addresses.filter(|addr| is_public_ip(addr.ip())).collect();
    if filtered.is_empty() {
        return Err(io::Error::other("V2 DNS returned no public addresses"));
    }
    Ok(filtered.into_iter())
}

fn is_public_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => !matches!(
            ip.octets(),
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
            // Only ordinary global unicast; exclude IETF special assignments,
            // documentation and transition (6to4) space inside 2000::/3.
            let [a, b, ..] = ip.segments();
            a & 0xe000 == 0x2000
                && !(a == 0x2001 && (b <= 0x01ff || b == 0x0db8))
                && a != 0x2002
                && !(a == 0x3fff && b <= 0x0fff)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolver_filters_non_public_socket_answers_and_rejects_empty_results() {
        let blocked = [
            "0.0.0.0:0",
            "10.0.0.1:0",
            "100.64.0.1:0",
            "127.0.0.1:0",
            "169.254.169.254:0",
            "172.16.1.1:0",
            "192.0.0.8:0",
            "192.0.2.1:0",
            "192.168.1.1:0",
            "198.18.1.1:0",
            "198.51.100.1:0",
            "203.0.113.1:0",
            "224.0.0.1:0",
            "240.0.0.1:0",
            "[::1]:0",
            "[::ffff:127.0.0.1]:0",
            "[64:ff9b::7f00:1]:0",
            "[2001::1]:0",
            "[2001:db8::1]:0",
            "[2002:7f00:1::1]:0",
            "[3fff::1]:0",
            "[fc00::1]:0",
            "[fe80::1]:0",
        ]
        .map(|addr| addr.parse::<SocketAddr>().unwrap());
        let public = ["93.184.215.14:0", "[2606:4700::1]:0"].map(|addr| addr.parse().unwrap());
        assert!(public_addresses(blocked.into_iter()).is_err());
        assert_eq!(
            public_addresses(blocked.into_iter().chain(public))
                .unwrap()
                .collect::<Vec<_>>(),
            public
        );
    }
}
