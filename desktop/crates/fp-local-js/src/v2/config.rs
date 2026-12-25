use std::collections::HashSet;
use std::fs::{self, File};
use std::io::Read;
use std::path::{Component, Path, PathBuf};
use std::sync::Arc;

use serde::Deserialize;
use url::Origin;

use super::{network, LocalV2Source, V2Error, V2HttpPolicy, V2ReqwestTransport};

const MAX_CONFIG_BYTES: usize = 64 * 1024;
pub(super) const MAX_SCRIPT_BYTES: usize = 1024 * 1024;
const MAX_SCRIPT_PATH_BYTES: usize = 4096;
const MAX_PLUGIN_ID_BYTES: usize = 128;
const MAX_ORIGINS: usize = 32;
const MAX_ORIGIN_BYTES: usize = 512;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ConfigWire {
    script: String,
    plugin_id: String,
    metadata_origins: Vec<String>,
    media_origins: Vec<String>,
    #[serde(default)]
    request_headers: Vec<String>,
    #[serde(default)]
    media_domains: Vec<String>,
    #[serde(default)]
    metadata_domains: Vec<String>,
}

struct LiveConfig {
    script: PathBuf,
    policy: V2HttpPolicy,
}

impl LocalV2Source {
    /// Loads a host-trusted local config, without performing any HTTP at startup.
    pub async fn load_live_config(path: impl AsRef<Path>) -> Result<Self, V2Error> {
        let path = path.as_ref();
        let config = LiveConfig::parse(&bounded_file(path, MAX_CONFIG_BYTES, "config")?, path)?;
        Self::load_file(
            config.script,
            config.policy,
            Arc::new(V2ReqwestTransport::new()?),
        )
        .await
    }
}

impl LiveConfig {
    fn parse(text: &str, path: &Path) -> Result<Self, V2Error> {
        let config: ConfigWire = serde_json::from_str(text)
            .map_err(|e| V2Error::host(format!("invalid V2 live config: {e}")))?;
        if config.plugin_id.len() > MAX_PLUGIN_ID_BYTES
            || !config
                .plugin_id
                .as_bytes()
                .first()
                .is_some_and(u8::is_ascii_alphanumeric)
            || !config
                .plugin_id
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'_' | b'.'))
        {
            return Err(V2Error::host("invalid V2 live config plugin_id"));
        }
        let script = Path::new(&config.script);
        if config.script.trim().is_empty()
            || config.script.len() > MAX_SCRIPT_PATH_BYTES
            || config.script.chars().any(|c| c.is_control() || c == ':')
            || config.script.starts_with(['/', '\\'])
            || script.components().any(|c| {
                matches!(
                    c,
                    Component::Prefix(_) | Component::RootDir | Component::ParentDir
                )
            })
        {
            return Err(V2Error::host(
                "V2 live script must be a config-relative file path",
            ));
        }
        let _ = public_origins("metadata_origins", &config.metadata_origins)?;
        let _ = public_origins("media_origins", &config.media_origins)?;
        let metadata: Vec<&str> = config.metadata_origins.iter().map(String::as_str).collect();
        let media: Vec<&str> = config.media_origins.iter().map(String::as_str).collect();
        let headers: Vec<&str> = config.request_headers.iter().map(String::as_str).collect();
        let domains: Vec<&str> = config.media_domains.iter().map(String::as_str).collect();
        let request_domains: Vec<&str> =
            config.metadata_domains.iter().map(String::as_str).collect();
        let policy = V2HttpPolicy::new(config.plugin_id, &metadata)?
            .with_media_origins(&media)?
            .with_headers(&headers)?
            .with_media_domains(&domains)?
            .with_metadata_domains(&request_domains)?;
        Ok(Self {
            script: path.parent().unwrap_or_else(|| Path::new("")).join(script),
            policy,
        })
    }
}

fn public_origins(field: &str, values: &[String]) -> Result<HashSet<Origin>, V2Error> {
    if values.len() > MAX_ORIGINS {
        return Err(V2Error::host(format!(
            "V2 live config {field} exceeds origin count limit"
        )));
    }
    let mut origins = HashSet::new();
    for (index, raw) in values.iter().enumerate() {
        if raw.len() > MAX_ORIGIN_BYTES {
            return Err(V2Error::host(format!(
                "V2 live config {field}[{index}] exceeds size limit"
            )));
        }
        let origin = network::public_origin(raw)
            .map_err(|e| V2Error::host(format!("V2 live config {field}[{index}]: {e}")))?;
        if !origins.insert(origin) {
            return Err(V2Error::host(format!(
                "duplicate origin in V2 live config {field}"
            )));
        }
    }
    Ok(origins)
}

pub(super) fn bounded_file(path: &Path, limit: usize, kind: &str) -> Result<String, V2Error> {
    let io_error = |e| {
        V2Error::host(format!(
            "could not read V2 {kind} file {}: {e}",
            path.display()
        ))
    };
    let check = |metadata: fs::Metadata| {
        if !metadata.is_file() {
            return Err(V2Error::host(format!(
                "V2 {kind} path must name a regular file"
            )));
        }
        if metadata.len() > limit as u64 {
            return Err(V2Error::host(format!("V2 {kind} file exceeds size limit")));
        }
        Ok(())
    };
    check(fs::metadata(path).map_err(io_error)?)?;
    let file = File::open(path).map_err(io_error)?;
    check(file.metadata().map_err(io_error)?)?;
    let mut bytes = Vec::new();
    file.take(limit as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(io_error)?;
    if bytes.len() > limit {
        return Err(V2Error::host(format!("V2 {kind} file exceeds size limit")));
    }
    String::from_utf8(bytes).map_err(|_| V2Error::host(format!("V2 {kind} file must be UTF-8")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    const HOST: &str = "v2-metadata.freeplayer-test.dev";
    const SCRIPT: &str = r#"var __FP_SOURCE_V2 = {
        manifest: {id: 'test-v2', name: 'Test', protocol: '2', capabilities: ['search']},
        start: function(op, args) {
            return {type:'result', data:{items:[{id: args.q, title:'Test result'}], has_more:false}};
        },
        resume: function() { throw 'unexpected resume'; }
    };"#;

    fn config_value() -> Value {
        json!({"script":"scripts/source.js", "plugin_id":"test-v2",
            "metadata_origins":[format!("https://{HOST}:444/")],
            "media_origins":["https://v2-media.freeplayer-test.dev"]})
    }

    fn parse(wire: &Value) -> Result<LiveConfig, V2Error> {
        LiveConfig::parse(&wire.to_string(), Path::new("configs/source.json"))
    }

    #[test]
    fn live_config_requires_exact_public_origins_in_each_role() {
        let config = parse(&config_value()).unwrap();
        assert_eq!(
            config.script,
            Path::new("configs").join("scripts/source.js")
        );
        for (url, allowed) in [
            (format!("https://{HOST}:444/catalog?q=x"), true),
            (format!("https://{HOST}/catalog"), false),
            (format!("https://sub.{HOST}:444/catalog"), false),
            ("https://v2-media.freeplayer-test.dev/catalog".into(), false),
        ] {
            let request = super::super::RequestWire {
                method: "GET".into(),
                url,
                headers: Default::default(),
                body: None,
                body_base64: None,
            };
            assert_eq!(config.policy.validate(request).is_ok(), allowed);
        }
        for origin in [
            "http://host.domain.dev",
            "https://host.domain.dev/path",
            "https://host.domain.dev/a/..",
            "https://host.domain.dev//",
            "https://host.domain.dev?",
            "https://host.domain.dev#",
            "https://host.domain.dev:",
            "https://host.domain.dev:0",
            "https://host.domain.dev:0443",
            "https://@host.domain.dev",
            "https://*.domain.dev",
            "https://%68ost.domain.dev",
            "https://host.domain.dev.",
            "https://host..domain.dev",
            "https://host_name.domain.dev",
            "https://localhost",
            "https://service.localhost",
            "https://local",
            "https://device.local",
            "https://gateway.internal",
            "https://router.home.arpa",
            "https://service.invalid",
            "https://service.test",
            "https://service.example",
            "https://api.example.com",
            "https://127.1",
            "https://2130706433",
            "https://[::1]",
            "https://8.8.8.8",
        ] {
            for field in ["metadata_origins", "media_origins"] {
                let mut wire = config_value();
                wire[field] = json!([origin]);
                assert!(parse(&wire).is_err(), "accepted {origin} in {field}");
            }
        }
        let mut wire = config_value();
        wire["media_origins"] = json!(["https://host.domain.dev", "https://host.domain.dev:443/"]);
        assert!(parse(&wire).is_err(), "accepted duplicate default port");
    }

    #[test]
    fn live_config_limits_and_schema_fail_closed() {
        for (field, value) in [
            ("script", json!("")),
            ("script", json!("/absolute.js")),
            ("script", json!("C:drive.js")),
            ("script", json!("\\\\server\\share\\source.js")),
            ("script", json!("a".repeat(MAX_SCRIPT_PATH_BYTES + 1))),
            ("plugin_id", json!("")),
            ("plugin_id", json!(" leading")),
            ("plugin_id", json!("a".repeat(MAX_PLUGIN_ID_BYTES + 1))),
            ("media_origins", json!(["a".repeat(MAX_ORIGIN_BYTES + 1)])),
            (
                "metadata_origins",
                json!(vec![format!("https://{HOST}"); MAX_ORIGINS + 1]),
            ),
            ("extra", json!(true)),
        ] {
            let mut wire = config_value();
            wire[field] = value;
            assert!(parse(&wire).is_err(), "accepted invalid {field}");
        }
        for field in ["script", "plugin_id", "metadata_origins", "media_origins"] {
            let mut wire = config_value();
            wire.as_object_mut().unwrap().remove(field);
            assert!(parse(&wire).is_err(), "accepted missing {field}");
        }
        let duplicate = r#"{"script":"one.js","script":"two.js","plugin_id":"test-v2","metadata_origins":[],"media_origins":[]}"#;
        assert!(LiveConfig::parse(duplicate, Path::new("config.json")).is_err());
    }

    #[tokio::test]
    async fn live_config_loads_relative_script_and_enforces_manifest_binding_and_file_limits() {
        let dir = tempfile::tempdir().unwrap();
        let config = dir.path().join("source.json");
        let script = dir.path().join("scripts/source.js");
        fs::create_dir(script.parent().unwrap()).unwrap();
        fs::write(&config, config_value().to_string()).unwrap();
        fs::write(&script, SCRIPT).unwrap();
        let source = LocalV2Source::load_live_config(&config).await.unwrap();
        assert_eq!(source.manifest().id, "test-v2");
        assert_eq!(
            source.search("query", "", 30).await.unwrap().items[0].id,
            "query"
        );

        fs::write(&script, SCRIPT.replace("test-v2", "other-v2")).unwrap();
        assert!(load_error(&config).await.contains("plugin id"));
        fs::write(&script, SCRIPT.replace("'search'", "'play'")).unwrap();
        let mut wire = config_value();
        wire["media_origins"] = json!([]);
        fs::write(&config, wire.to_string()).unwrap();
        assert!(load_error(&config).await.contains("media allowlist"));
        fs::write(&script, vec![b'x'; MAX_SCRIPT_BYTES + 1]).unwrap();
        assert!(load_error(&config)
            .await
            .contains("script file exceeds size limit"));
        fs::write(&script, [0xff]).unwrap();
        assert!(load_error(&config)
            .await
            .contains("script file must be UTF-8"));
        fs::remove_file(&script).unwrap();
        assert!(load_error(&config)
            .await
            .contains("could not read V2 script file"));
        fs::write(&config, vec![b' '; MAX_CONFIG_BYTES + 1]).unwrap();
        assert!(load_error(&config)
            .await
            .contains("config file exceeds size limit"));
    }

    async fn load_error(path: &Path) -> String {
        LocalV2Source::load_live_config(path)
            .await
            .err()
            .expect("expected startup failure")
            .to_string()
    }

    #[tokio::test]
    async fn live_metadata_uses_verified_reqwest_tls_without_following_redirects() {
        use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
        use std::io::{BufRead, BufReader, Write};
        use std::net::TcpListener;
        use std::time::{Duration, Instant};

        const CA: &[u8] = include_bytes!("../../tests/fixtures/v2-loopback-ca.der");
        const LEAF: &[u8] = include_bytes!("../../tests/fixtures/v2-loopback-leaf.der");
        const KEY: &[u8] = include_bytes!("../../tests/fixtures/v2-loopback-leaf-key.der");
        let tls = Arc::new(
            rustls::ServerConfig::builder_with_provider(Arc::new(
                rustls::crypto::ring::default_provider(),
            ))
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(
                vec![CertificateDer::from(LEAF)],
                PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(KEY)),
            )
            .unwrap(),
        );
        let listener = TcpListener::bind((std::net::Ipv4Addr::LOCALHOST, 0)).unwrap();
        listener.set_nonblocking(true).unwrap();
        let addr = listener.local_addr().unwrap();
        let origin = format!("https://{HOST}:{}", addr.port());
        let server = std::thread::spawn(move || {
            for route in ["catalog", "redirect", "large"] {
                let deadline = Instant::now() + Duration::from_secs(6);
                let socket = loop {
                    match listener.accept() {
                        Ok((socket, _)) => break socket,
                        Err(e)
                            if e.kind() == std::io::ErrorKind::WouldBlock
                                && Instant::now() < deadline =>
                        {
                            std::thread::sleep(Duration::from_millis(10));
                        }
                        Err(e) => panic!("no TLS connection for {route}: {e}"),
                    }
                };
                socket.set_nonblocking(false).unwrap();
                socket
                    .set_read_timeout(Some(Duration::from_secs(5)))
                    .unwrap();
                socket
                    .set_write_timeout(Some(Duration::from_secs(5)))
                    .unwrap();
                let mut stream = rustls::StreamOwned::new(
                    rustls::ServerConnection::new(tls.clone()).unwrap(),
                    socket,
                );
                let mut reader = BufReader::new(&mut stream);
                let mut first = String::new();
                reader.read_line(&mut first).unwrap();
                assert_eq!(first.trim_end(), format!("GET /{route} HTTP/1.1"));
                let mut encoding = false;
                loop {
                    let mut header = String::new();
                    assert_ne!(reader.read_line(&mut header).unwrap(), 0);
                    if header == "\r\n" {
                        break;
                    }
                    encoding |= header
                        .trim_end()
                        .to_ascii_lowercase()
                        .starts_with("accept-encoding:");
                }
                assert!(encoding);
                let response = match route {
                    "catalog" => {
                        let body = r#"{"items":[{"id":"tls-result","title":"Trusted HTTPS"}],"has_more":false}"#;
                        format!("HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len())
                    }
                    "redirect" => "HTTP/1.1 302 Found\r\nLocation: /catalog\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".into(),
                    _ => format!("HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", super::super::MAX_RESPONSE_BYTES + 1),
                };
                stream.write_all(response.as_bytes()).unwrap();
                stream.conn.send_close_notify();
                stream.flush().unwrap();
            }
        });
        let dir = tempfile::tempdir().unwrap();
        let script = format!(
            r#"var __FP_SOURCE_V2 = {{
            manifest: {{id:'test-v2', name:'TLS metadata', protocol:'2', capabilities:['search']}},
            start: function(op, args) {{
                return {{type:'http', request:{{method:'GET', url:'{origin}/' + args.q}}, state:{{}}}};
            }},
            resume: function(state, response) {{
                if (response.status !== 200) throw 'unexpected response status';
                return {{type:'result', data:JSON.parse(response.body)}};
            }}
        }};"#
        );
        let mut wire = config_value();
        wire["metadata_origins"] = json!([origin]);
        let config = LiveConfig::parse(&wire.to_string(), &dir.path().join("source.json")).unwrap();
        fs::create_dir(config.script.parent().unwrap()).unwrap();
        fs::write(&config.script, script).unwrap();
        // Scoped to this unit test: production has neither a loopback DNS override
        // nor this CA, and TLS still verifies the certificate and DNS identity.
        let builder = V2ReqwestTransport::client_builder()
            .tls_built_in_root_certs(false)
            .add_root_certificate(reqwest::Certificate::from_der(CA).unwrap())
            .resolve(HOST, addr);
        let transport = Arc::new(V2ReqwestTransport::build(builder).unwrap());
        let source = LocalV2Source::load_file(config.script, config.policy, transport)
            .await
            .unwrap();
        let page = source.search("catalog", "", 30).await.unwrap();
        assert_eq!(page.items[0].id, "tls-result");
        assert!(source
            .search("redirect", "", 30)
            .await
            .unwrap_err()
            .to_string()
            .contains("redirects are forbidden"));
        assert!(source
            .search("large", "", 30)
            .await
            .unwrap_err()
            .to_string()
            .contains("response exceeds size limit"));
        server.join().unwrap();
    }
}
