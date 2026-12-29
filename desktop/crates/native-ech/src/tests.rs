use super::*;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::pin::Pin;
use std::sync::Arc;

use base64::Engine as _;
use boring2::ssl::{Ssl, SslAcceptor, SslConnector, SslMethod, SslVerifyMode};
use boring2::x509::store::X509StoreBuilder;
use foreign_types::ForeignTypeRef;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio_boring2::SslStream;

#[test]
fn test_ca_leaf_minting_and_strict_verification() {
    let (ca1_cert, ca1_key) = ca::generate_root_ca_pem().unwrap();
    let (ca2_cert, ca2_key) = ca::generate_root_ca_pem().unwrap();
    let auth1 = CaAuthority::from_pem(&ca1_cert, &ca1_key).unwrap();
    let auth2 = CaAuthority::from_pem(&ca2_cert, &ca2_key).unwrap();

    let leaf_linuxdo = auth1.leaf_for_host("linux.do").unwrap();
    let der = leaf_linuxdo.cert.to_der().unwrap();
    assert!(auth1.verify_leaf_der(&der, "linux.do"));
    assert!(auth1.verify_leaf_der(&der, "LINUX.DO."));
    assert!(!auth1.verify_leaf_der(&der, "evil.example.com"));
    assert!(!auth1.verify_leaf_der(&der, "notlinux.do"));
    assert!(!auth1.verify_leaf_der(&der, "cdn.ldstatic.com"));
    // Reject certificate signed by another local CA
    assert!(!auth2.verify_leaf_der(&der, "linux.do"));
    // Reject corrupted DER bytes
    assert!(!auth1.verify_leaf_der(b"not-a-der-cert", "linux.do"));
}

#[test]
fn test_dns_wire_encode_decode_https_ech_and_fakeip_filter() {
    let query = doh::build_dns_query("cloudflare-ech.com", doh::QTYPE_HTTPS);
    assert!(query.len() > 18);
    assert_eq!(&query[query.len() - 4..], &[0x00, 65, 0x00, 1]);

    // Synthetic DNS response with 2 answers:
    // 1) A record for linux.do -> 104.16.132.229 (TTL 120)
    // 2) HTTPS (Type 65) record with SvcPriority=1, Target='.', SvcParam key=4 (ipv4hint 172.67.150.25), key=5 (ECH=[0xAA, 0xBB, 0xCC, 0xDD])
    let mut pkt = vec![
        0x00, 0x00, 0x81, 0x80, // Header
        0x00, 0x01, // QDCOUNT=1
        0x00, 0x02, // ANCOUNT=2
        0x00, 0x00, 0x00, 0x00,
    ];
    // Question: cloudflare-ech.com HTTPS IN
    pkt.extend_from_slice(b"\x0ecloudflare-ech\x03com\x00");
    pkt.extend_from_slice(&[0x00, 65, 0x00, 0x01]);
    // Answer 1 (compressed pointer 0xC00C): A 104.16.132.229 TTL=120
    pkt.extend_from_slice(&[0xC0, 0x0C, 0x00, 1, 0x00, 1, 0x00, 0x00, 0x00, 120, 0x00, 4]);
    pkt.extend_from_slice(&[104, 16, 132, 229]);
    // Answer 2 (compressed pointer 0xC00C): HTTPS Type 65 TTL=90
    let https_rdata: Vec<u8> = vec![
        0x00, 0x01, // Priority=1
        0x00,       // TargetName='.'
        0x00, 0x04, 0x00, 0x04, 172, 67, 150, 25, // SvcParamKey=4 ipv4hint
        0x00, 0x05, 0x00, 0x04, 0xAA, 0xBB, 0xCC, 0xDD, // SvcParamKey=5 ECHConfigList
    ];
    pkt.extend_from_slice(&[0xC0, 0x0C, 0x00, 65, 0x00, 1, 0x00, 0x00, 0x00, 90]);
    pkt.extend_from_slice(&(https_rdata.len() as u16).to_be_bytes());
    pkt.extend_from_slice(&https_rdata);

    let parsed = doh::parse_dns_response(&pkt).unwrap();
    assert_eq!(parsed.ipv4, vec![Ipv4Addr::new(104, 16, 132, 229)]);
    assert_eq!(parsed.ipv4_hints, vec![Ipv4Addr::new(172, 67, 150, 25)]);
    assert_eq!(parsed.ech_configs, vec![vec![0xAA, 0xBB, 0xCC, 0xDD]]);
    assert_eq!(parsed.min_ttl_secs, 90);

    // FakeIP / bogon / public IP checks
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(198, 18, 0, 2)));
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(198, 19, 255, 1)));
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(127, 0, 0, 1)));
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(10, 0, 0, 1)));
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(100, 64, 0, 1)));
    assert!(doh::is_valid_public_ipv4(Ipv4Addr::new(104, 16, 132, 229)));
}

#[test]
fn test_doh_cf_ip_filter_rejects_gfw_poison_and_enterprise_1034_ips() {
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(104, 16, 132, 229)));
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(104, 16, 133, 229)));
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(199, 96, 59, 95)));
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(104, 244, 46, 21)));
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(108, 160, 165, 139)));
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(173, 252, 248, 244)));
    assert!(!doh::is_cloudflare_for_linux_do(Ipv4Addr::new(198, 18, 0, 2)));

    assert!(doh::is_cloudflare_for_linux_do(Ipv4Addr::new(104, 18, 10, 118)));
    assert!(doh::is_cloudflare_for_linux_do(Ipv4Addr::new(104, 18, 11, 118)));
    assert!(doh::is_cloudflare_for_linux_do(Ipv4Addr::new(104, 20, 16, 234)));
    assert!(doh::is_cloudflare_for_linux_do(Ipv4Addr::new(172, 66, 166, 61)));
}

#[test]
fn test_mitm_policy_excludes_turnstile_challenges() {
    assert!(proxy::should_mitm_host("linux.do"));
    assert!(proxy::should_mitm_host("LINUX.DO."));
    assert!(proxy::should_mitm_host("cdn.ldstatic.com"));
    assert!(proxy::should_mitm_host("idcflare.com"));
    assert!(!proxy::should_mitm_host("challenges.cloudflare.com"));
    assert!(!proxy::should_mitm_host("static.cloudflareinsights.com"));
    assert!(!proxy::should_mitm_host("github.com"));
}

pub(crate) fn global_test_lock() -> &'static tokio::sync::Mutex<()> {
    static LOCK: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| tokio::sync::Mutex::new(()))
}

#[tokio::test]
async fn test_loopback_ech_gateway_and_tunnel_end_to_end() {
    let _serial = global_test_lock().lock().await;
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    // Mint an upstream server CA + leaf for "linux.do" + an ECH acceptor.
    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();

    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"http/1.1" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert!(!hpke_key.is_null());
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert!(!ech_keys.is_null());
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(
                ech_keys,
                1,
                ech_cfg.as_ptr(),
                ech_cfg.len(),
                hpke_key,
            ),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let upstream_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_addr = upstream_listener.local_addr().unwrap();
    tokio::spawn(async move {
        let (tcp, _) = upstream_listener.accept().await.unwrap();
        let ssl = Ssl::new(up_acceptor.context()).unwrap();
        let mut tls = SslStream::new(ssl, tcp).unwrap();
        Pin::new(&mut tls).accept().await.unwrap();
        assert!(tls.ssl().ech_accepted());
        let mut buf = [0u8; 1024];
        let _ = tls.read(&mut buf).await.unwrap();
        tls.write_all(
            b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 9\r\nConnection: close\r\n\r\nech-works",
        )
        .await
        .unwrap();
        tls.flush().await.unwrap();
    });

    // Start local ECH proxy gateway targeting our loopback ECH server.
    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: upstream_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();

    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    // Client simulates WebView connecting through `HTTP CONNECT linux.do:443`.
    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = vec![0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n]).unwrap().contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder
        .build()
        .configure()
        .unwrap()
        .into_ssl("linux.do")
        .unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();
    cli_tls
        .write_all(b"GET /about.json HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut http_buf = Vec::new();
    cli_tls.read_to_end(&mut http_buf).await.unwrap();
    let text = String::from_utf8_lossy(&http_buf);
    assert!(text.contains("200 OK") && text.contains("ech-works"), "unexpected response: {text}");
    assert!(tls_upstream::ech_handshake_count() >= 1);
    assert!(tls_upstream::last_ech_accepted());

    // Also test transparent non-MITM CONNECT tunnel passthrough.
    let echo_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let echo_addr = echo_listener.local_addr().unwrap();
    tokio::spawn(async move {
        let (mut s, _) = echo_listener.accept().await.unwrap();
        let mut buf = [0u8; 32];
        let n = s.read(&mut buf).await.unwrap();
        s.write_all(&buf[..n]).await.unwrap();
    });
    let mut tun = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    tun.write_all(format!("CONNECT 127.0.0.1:{} HTTP/1.1\r\n\r\n", echo_addr.port()).as_bytes())
        .await
        .unwrap();
    let mut hdr = [0u8; 64];
    let hn = tun.read(&mut hdr).await.unwrap();
    assert!(std::str::from_utf8(&hdr[..hn]).unwrap().contains("200 Connection Established"));
    tun.write_all(b"PING_TURNSTILE").await.unwrap();
    let mut echo = [0u8; 32];
    let en = tun.read(&mut echo).await.unwrap();
    assert_eq!(&echo[..en], b"PING_TURNSTILE");

    server.stop();
}

#[tokio::test]
async fn test_loopback_h2_over_ech_gateway_and_pooled_reuse() {
    let _serial = global_test_lock().lock().await;
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();

    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert!(!hpke_key.is_null());
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert!(!ech_keys.is_null());
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(
                ech_keys,
                1,
                ech_cfg.as_ptr(),
                ech_cfg.len(),
                hpke_key,
            ),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let upstream_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_addr = upstream_listener.local_addr().unwrap();
    let up_accept_count = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let up_accept_count_srv = Arc::clone(&up_accept_count);
    tokio::spawn(async move {
        while let Ok((tcp, _)) = upstream_listener.accept().await {
            up_accept_count_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            let ssl = Ssl::new(up_acceptor.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            assert!(tls.ssl().ech_accepted());
            assert_eq!(tls.ssl().selected_alpn_protocol(), Some(b"h2".as_slice()));
            let svc = hyper::service::service_fn(|req: hyper::Request<hyper::body::Incoming>| async move {
                assert_eq!(req.uri().scheme_str(), Some("https"));
                assert_eq!(req.uri().authority().map(|a| a.as_str()), Some("linux.do"));
                assert!(!req.headers().contains_key(http::header::HOST));
                let pq = req.uri().path_and_query().map(|v| v.as_str()).unwrap_or("/");
                if pq == "/restricted" {
                    return Ok(hyper::Response::builder().status(403).header("content-length", "6")
                        .body(http_body_util::Full::new(bytes::Bytes::from_static(b"denied"))).unwrap());
                }
                let body = format!("h2-ech:{pq}");
                Ok::<_, std::convert::Infallible>(hyper::Response::new(
                    http_body_util::Full::new(bytes::Bytes::from(body)),
                ))
            });
            tokio::spawn(async move {
                let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                    .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                    .await;
            });
        }
    });

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: upstream_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();

    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = vec![0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n]).unwrap().contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder
        .build()
        .configure()
        .unwrap()
        .into_ssl("linux.do")
        .unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    // Request 1 (keep-alive) establishes pooled H2 over ECH.
    cli_tls
        .write_all(
            b"GET /latest.json?ascending=false HTTP/1.1\r\nHost: linux.do\r\nProxy-Connection: keep-alive\r\n\r\n",
        )
        .await
        .unwrap();
    let mut first_buf = Vec::new();
    let mut tmp = [0u8; 1024];
    loop {
        let r = cli_tls.read(&mut tmp).await.unwrap();
        assert!(r > 0, "unexpected EOF waiting for H2 response 1");
        first_buf.extend_from_slice(&tmp[..r]);
        if String::from_utf8_lossy(&first_buf).contains("h2-ech:/latest.json?ascending=false") {
            break;
        }
    }

    // A complete refusal must reach the client without opening another upstream connection.
    cli_tls.write_all(b"GET /restricted HTTP/1.1\r\nHost: linux.do\r\n\r\n").await.unwrap();
    let mut refused = Vec::new();
    while !String::from_utf8_lossy(&refused).contains("denied") {
        let n = tokio::time::timeout(std::time::Duration::from_secs(5), cli_tls.read(&mut tmp))
            .await.expect("timed out waiting for the 403").unwrap();
        assert!(n > 0);
        refused.extend_from_slice(&tmp[..n]);
    }
    assert!(String::from_utf8_lossy(&refused).contains("403 Forbidden"));

    // Request 2 reuses the pooled H2 sender on the same upstream connection.
    cli_tls
        .write_all(b"GET /t/topic/123.json HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut second_buf = Vec::new();
    cli_tls.read_to_end(&mut second_buf).await.unwrap();
    let second_text = String::from_utf8_lossy(&second_buf);
    assert!(
        second_text.contains("200 OK") && second_text.contains("h2-ech:/t/topic/123.json"),
        "unexpected pooled H2 response: {second_text}"
    );
    assert_eq!(
        up_accept_count.load(std::sync::atomic::Ordering::SeqCst),
        1,
        "expected second request to reuse the pooled H2 connection"
    );
    assert!(tls_upstream::ech_handshake_count() >= 1);
    assert!(tls_upstream::last_ech_accepted());

    server.stop();
}

#[tokio::test]
async fn test_dead_pooled_h2_evicts_and_transparently_reconnects() {
    let _serial = global_test_lock().lock().await;
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();

    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(
                ech_keys,
                1,
                ech_cfg.as_ptr(),
                ech_cfg.len(),
                hpke_key,
            ),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let upstream_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_addr = upstream_listener.local_addr().unwrap();
    let up_accept_count = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let up_accept_count_srv = Arc::clone(&up_accept_count);
    let kill_conn1 = Arc::new(tokio::sync::Notify::new());
    let kill_conn1_srv = Arc::clone(&kill_conn1);

    tokio::spawn(async move {
        while let Ok((tcp, _)) = upstream_listener.accept().await {
            let conn_idx = up_accept_count_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst) + 1;
            let ssl = Ssl::new(up_acceptor.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            let svc = hyper::service::service_fn(move |req: hyper::Request<hyper::body::Incoming>| async move {
                let pq = req.uri().path_and_query().map(|v| v.as_str()).unwrap_or("/");
                let body = format!("conn{conn_idx}:{pq}");
                Ok::<_, std::convert::Infallible>(hyper::Response::new(
                    http_body_util::Full::new(bytes::Bytes::from(body)),
                ))
            });
            let conn_kill = Arc::clone(&kill_conn1_srv);
            tokio::spawn(async move {
                let h2_fut = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                    .serve_connection(hyper_util::rt::TokioIo::new(tls), svc);
                if conn_idx == 1 {
                    tokio::select! {
                        _ = h2_fut => {}
                        _ = conn_kill.notified() => {}
                    }
                } else {
                    let _ = h2_fut.await;
                }
            });
        }
    });

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: upstream_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();

    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = vec![0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n]).unwrap().contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    // Request 1 succeeds on conn 1.
    cli_tls
        .write_all(b"GET /step1 HTTP/1.1\r\nHost: linux.do\r\nProxy-Connection: keep-alive\r\n\r\n")
        .await
        .unwrap();
    let mut first_buf = Vec::new();
    let mut tmp = [0u8; 1024];
    loop {
        let r = cli_tls.read(&mut tmp).await.unwrap();
        assert!(r > 0);
        first_buf.extend_from_slice(&tmp[..r]);
        if String::from_utf8_lossy(&first_buf).contains("conn1:/step1") {
            break;
        }
    }

    // Drop upstream connection #1 completely before Request 2.
    kill_conn1.notify_waiters();
    tokio::time::sleep(std::time::Duration::from_millis(40)).await;

    // Request 2 evicts dead conn 1 and reconnects transparently on conn 2.
    cli_tls
        .write_all(b"GET /challenge HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut second_buf = Vec::new();
    cli_tls.read_to_end(&mut second_buf).await.unwrap();
    let second_text = String::from_utf8_lossy(&second_buf);
    assert!(
        second_text.contains("200 OK") && second_text.contains("conn2:/challenge"),
        "expected transparent reconnect onto conn 2, got: {second_text}"
    );
    assert_eq!(
        up_accept_count.load(std::sync::atomic::Ordering::SeqCst),
        2,
        "expected dead pooled connection eviction and reconnect to conn 2"
    );

    server.stop();
}

#[tokio::test]
async fn loopback_proxy_records_connect_stage_without_reply_or_credentials() {
    let _serial = global_test_lock().lock().await;
    let (cert, key) = ca::generate_root_ca_pem().unwrap();
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let proxy_addr = listener.local_addr().unwrap();
    let mode = proxy::GatewayRouteMode::SystemPassThroughSpec {
        spec: proxy::SystemProxySpec::Proxy {
            proxy: proxy::UpstreamProxy::from_socket_addr(proxy_addr),
            bypass: vec![],
        },
    };
    let port = start_gateway_with_mode(&cert, &key, 0, false, mode).unwrap();
    let upstream = tokio::spawn(async move {
        for accepted in [false, true] {
            let (mut sock, _) = listener.accept().await.unwrap();
            let mut req = Vec::new();
            while !req.ends_with(b"\r\n\r\n") {
                req.push(sock.read_u8().await.unwrap());
            }
            assert!(req.starts_with(b"CONNECT linux.do:443 HTTP/1.1"));
            if accepted {
                sock.write_all(b"HTTP/1.1 200 Connection established\r\n\r\n").await.unwrap();
                let mut buf = [0; 5];
                sock.read_exact(&mut buf).await.unwrap();
            } else {
                sock.write_all(b"HTTP/1.1 407 private-proxy-message\r\n\r\n").await.unwrap();
            }
        }
    });
    for (stage, code) in [("connect_rejected", 502), ("closed_before_reply", 200)] {
        let mut client = tokio::net::TcpStream::connect(("127.0.0.1", port)).await.unwrap();
        client.write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n").await.unwrap();
        let mut reply = Vec::new();
        while !reply.ends_with(b"\r\n\r\n") {
            reply.push(client.read_u8().await.unwrap());
        }
        assert!(reply.starts_with(format!("HTTP/1.1 {code}").as_bytes()));
        if code == 200 { client.write_all(b"hello").await.unwrap(); }
        client.shutdown().await.unwrap();
        client.read_to_end(&mut reply).await.unwrap();
        // Peer EOF can arrive before the copy task publishes its final byte counts.
        let status = tokio::time::timeout(std::time::Duration::from_secs(1), async {
            loop {
                let status = get_status_json();
                if status.contains(stage) { break status; }
                tokio::time::sleep(std::time::Duration::from_millis(5)).await;
            }
        }).await.unwrap();
        assert!(!status.contains("private-proxy-message"));
        let data: serde_json::Value = serde_json::from_str(&status).unwrap();
        assert_eq!(data["forumProxyStage"], stage);
        assert_eq!(data["routeMode"], "system_passthrough");
    }
    upstream.await.unwrap();
    notify_network_changed();
    let status: serde_json::Value = serde_json::from_str(&get_status_json()).unwrap();
    assert!(status["forumProxyStage"].is_null());
    stop_gateway();
}

#[tokio::test]
async fn test_system_passthrough_mode_bypasses_mitm_and_chains_http_proxy() {
    let _serial = global_test_lock().lock().await;
    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    assert!(!gw_ca.spki_sha256_base64().unwrap().is_empty());

    let doh = DohResolver::new().unwrap();
    let upstream = UpstreamPool::new(Arc::clone(&doh)).unwrap();
    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, upstream)
        .await
        .unwrap();

    // Spawn a mock upstream HTTP proxy (simulating Clash / V2RayN) and echo target.
    let upstream_proxy_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_proxy_addr = upstream_proxy_listener.local_addr().unwrap();
    let captured_connect = Arc::new(Mutex::new(String::new()));
    let captured_clone = Arc::clone(&captured_connect);

    tokio::spawn(async move {
        let (mut sock, _) = upstream_proxy_listener.accept().await.unwrap();
        let mut buf = [0u8; 512];
        let n = sock.read(&mut buf).await.unwrap();
        *captured_clone.lock() = String::from_utf8_lossy(&buf[..n]).to_string();
        sock.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            .await
            .unwrap();
        let mut payload = [0u8; 64];
        let pn = sock.read(&mut payload).await.unwrap();
        let mut reply = b"PROXY_ECHO:".to_vec();
        reply.extend_from_slice(&payload[..pn]);
        sock.write_all(&reply).await.unwrap();
    });

    server.set_route_mode(proxy::GatewayRouteMode::SystemPassThrough {
        http_proxy: Some(upstream_proxy_addr),
    });
    assert!(matches!(
        server.route_mode(),
        proxy::GatewayRouteMode::SystemPassThrough { .. }
    ));

    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);
    let mut cli = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    // Notice: even for MITM domain `linux.do:443`, SystemPassThrough MUST tunnel transparently without TLS MITM!
    cli.write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut hdr = [0u8; 64];
    let hn = cli.read(&mut hdr).await.unwrap();
    assert!(std::str::from_utf8(&hdr[..hn]).unwrap().contains("200 Connection Established"));

    cli.write_all(b"HELLO_ECH_BYPASS").await.unwrap();
    let mut echoed = [0u8; 64];
    let en = cli.read(&mut echoed).await.unwrap();
    assert_eq!(&echoed[..en], b"PROXY_ECHO:HELLO_ECH_BYPASS");
    assert!(captured_connect.lock().starts_with("CONNECT linux.do:443 HTTP/1.1"));

    server.stop();
}

#[tokio::test]
async fn test_upstream_send_timeout_and_notify_network_changed_bump_gen() {
    let _serial = global_test_lock().lock().await;
    assert_eq!(tls_upstream::H2_POOL_PROBE_TIMEOUT, std::time::Duration::from_secs(3));
    assert_eq!(tls_upstream::UPSTREAM_TCP_CONNECT_TIMEOUT, std::time::Duration::from_millis(3500));
    assert_eq!(tls_upstream::UPSTREAM_TLS_HANDSHAKE_TIMEOUT, std::time::Duration::from_millis(4000));
    assert_eq!(tls_upstream::UPSTREAM_GET_HEADER_TIMEOUT, std::time::Duration::from_secs(8));
    assert_eq!(
        tls_upstream::upstream_send_timeout_for_path(&http::Method::POST, "/uploads.json"),
        std::time::Duration::from_secs(95)
    );
    assert_eq!(
        tls_upstream::upstream_send_timeout_for_path(&http::Method::POST, "/message-bus/abc123/poll"),
        std::time::Duration::from_secs(35)
    );
    assert_eq!(
        tls_upstream::upstream_send_timeout_for_path(&http::Method::POST, "/posts.json"),
        std::time::Duration::from_secs(25)
    );
    assert_eq!(
        tls_upstream::upstream_send_timeout_for_path(&http::Method::GET, "/latest.json"),
        std::time::Duration::from_secs(8)
    );

    let before_gen = net_bind::network_gen();
    notify_network_changed();
    assert!(net_bind::network_gen() > before_gen);
}

#[tokio::test]
async fn test_tls_handshake_timeout_rotates_sticky_ip_and_recovers() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    // Listener 1 accepts TCP immediately but stalls TLS ServerHello to trigger TLS handshake timeout.
    let stalled_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let stalled_addr = stalled_listener.local_addr().unwrap();
    tokio::spawn(async move {
        if let Ok((_tcp, _)) = stalled_listener.accept().await {
            tokio::time::sleep(std::time::Duration::from_secs(5)).await;
        }
    });

    // Listener 2 completes BoringSSL ECH + H2 cleanly.
    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();
    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let healthy_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let healthy_addr = healthy_listener.local_addr().unwrap();
    tokio::spawn(async move {
        if let Ok((tcp, _)) = healthy_listener.accept().await {
            let ssl = Ssl::new(up_acceptor.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            assert!(tls.ssl().ech_accepted());
            let svc = hyper::service::service_fn(|_req: hyper::Request<hyper::body::Incoming>| async move {
                Ok::<_, std::convert::Infallible>(hyper::Response::new(
                    http_body_util::Full::new(bytes::Bytes::from_static(b"recovered-after-tls-timeout")),
                ))
            });
            let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                .await;
        }
    });

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(104, 18, 11, 118);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list, vec![ip1, ip2]).await;
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip1));

    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip1, stalled_addr);
    ip_map.insert(ip2, healthy_addr);

    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &up_ca_x509,
        ip_map,
        std::time::Duration::from_millis(200),
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut server = GatewayServer::start(Arc::clone(&gw_ca), Arc::clone(&doh), upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n]).unwrap().contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    cli_tls
        .write_all(b"GET /latest.json HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut buf = Vec::new();
    cli_tls.read_to_end(&mut buf).await.unwrap();
    let resp_text = String::from_utf8_lossy(&buf);
    assert!(
        resp_text.contains("200 OK") && resp_text.contains("recovered-after-tls-timeout"),
        "expected retry onto healthy sticky IP after TLS timeout, got: {resp_text}"
    );
    assert_eq!(
        doh.cached_sticky_ip_sync(),
        Some(ip2),
        "expected TLS handshake timeout on ip1 to rotate sticky_ip to ip2"
    );

    server.stop();
}

#[tokio::test]
async fn test_per_host_sharded_connect_lock_does_not_block_other_hosts() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let leaf_main = up_ca.leaf_for_host("linux.do").unwrap();

    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&leaf_main.cert).unwrap();
    up_acc_builder.set_private_key(&leaf_main.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    // Connection 1 (cdn.ldstatic.com) stalls handshake for 650ms; Connection 2 (linux.do) responds immediately.
    let upstream_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_addr = upstream_listener.local_addr().unwrap();
    let conn_seq = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let conn_seq_srv = Arc::clone(&conn_seq);
    tokio::spawn(async move {
        while let Ok((tcp, _)) = upstream_listener.accept().await {
            let idx = conn_seq_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            let acc = Arc::clone(&up_acceptor);
            tokio::spawn(async move {
                if idx == 0 {
                    tokio::time::sleep(std::time::Duration::from_millis(650)).await;
                    return;
                }
                let ssl = Ssl::new(acc.context()).unwrap();
                let mut tls = SslStream::new(ssl, tcp).unwrap();
                Pin::new(&mut tls).accept().await.unwrap();
                let svc = hyper::service::service_fn(|_req: hyper::Request<hyper::body::Incoming>| async move {
                    Ok::<_, std::convert::Infallible>(hyper::Response::new(
                        http_body_util::Full::new(bytes::Bytes::from_static(b"fast-linuxdo")),
                    ))
                });
                let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                    .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                    .await;
            });
        }
    });

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: upstream_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();

    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let gw_ca_cdn = gw_ca_cert.clone();
    let slow_cdn_task = tokio::spawn(async move {
        let mut tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
        tcp.write_all(b"CONNECT cdn.ldstatic.com:443 HTTP/1.1\r\nHost: cdn.ldstatic.com:443\r\n\r\n")
            .await
            .unwrap();
        let mut resp = [0u8; 64];
        let _ = tcp.read(&mut resp).await.unwrap();
        let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
        b.set_verify(SslVerifyMode::PEER);
        let mut s = X509StoreBuilder::new().unwrap();
        s.add_cert(gw_ca_cdn).unwrap();
        b.set_verify_cert_store(s.build()).unwrap();
        let _ = b.set_alpn_protos(b"\x08http/1.1");
        let ssl = b.build().configure().unwrap().into_ssl("cdn.ldstatic.com").unwrap();
        let mut tls = SslStream::new(ssl, tcp).unwrap();
        Pin::new(&mut tls).connect().await.unwrap();
        let _ = tls
            .write_all(b"GET /asset.js HTTP/1.1\r\nHost: cdn.ldstatic.com\r\nConnection: close\r\n\r\n")
            .await;
        let mut out = Vec::new();
        let _ = tls.read_to_end(&mut out).await;
    });

    // Wait until `cdn.ldstatic.com` has accepted TCP on upstream (holding its per-host connect_lock).
    while conn_seq.load(std::sync::atomic::Ordering::SeqCst) == 0 {
        tokio::time::sleep(std::time::Duration::from_millis(10)).await;
    }

    let start = std::time::Instant::now();
    let mut fast_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    fast_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut resp = [0u8; 64];
    let _ = fast_tcp.read(&mut resp).await.unwrap();
    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut s = X509StoreBuilder::new().unwrap();
    s.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(s.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x08http/1.1");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut fast_tls = SslStream::new(ssl, fast_tcp).unwrap();
    Pin::new(&mut fast_tls).connect().await.unwrap();
    fast_tls
        .write_all(b"GET /latest.json HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut out = Vec::new();
    fast_tls.read_to_end(&mut out).await.unwrap();
    let elapsed = start.elapsed();
    let body = String::from_utf8_lossy(&out);
    assert!(body.contains("fast-linuxdo"), "unexpected body: {body}");
    assert!(
        elapsed < std::time::Duration::from_millis(450),
        "expected per-host sharded connect_lock not to wait 650ms for cdn.ldstatic.com, took {elapsed:?}"
    );

    slow_cdn_task.abort();
    server.stop();
}

#[tokio::test]
async fn test_bypass_vpn_never_falls_back_to_unbound_tun_or_fakeip() {
    let _serial = global_test_lock().lock().await;
    net_bind::reset_test_unbound_connect_count();
    net_bind::set_test_force_bind_errno(1); // EPERM on physical interface
    net_bind::update_network(777, true);

    let pub_addr: SocketAddr = "104.18.10.118:443".parse().unwrap();
    let res = net_bind::connect_tcp(pub_addr, std::time::Duration::from_millis(300)).await;
    assert!(res.is_err(), "expected bound socket failure to propagate directly without tun0 fallback");
    assert_eq!(
        net_bind::test_unbound_connect_count(),
        0,
        "MUST NOT fall back to unbound connect_with_handle(..., None) when bypass_vpn == true"
    );
    assert!(!net_bind::last_bound_physical());
    assert_eq!(net_bind::last_bind_errno(), 1);

    // Missing physical handle under bypass_vpn == true must also reject without unbound fallback.
    net_bind::update_network(0, true);
    let res_no_handle = net_bind::connect_tcp(pub_addr, std::time::Duration::from_millis(300)).await;
    assert!(res_no_handle.is_err());
    assert_eq!(net_bind::test_unbound_connect_count(), 0);
    assert!(!net_bind::can_bind_network(0));
    assert!(!net_bind::can_bind_network(u64::MAX));

    // FakeIP literal must be rejected immediately under bypass_vpn == true.
    net_bind::update_network(777, true);
    let doh = DohResolver::new().unwrap();
    assert!(doh.resolve_clean_a("198.18.0.2").await.is_err());

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let upstream = UpstreamPool::new(Arc::clone(&doh)).unwrap();
    let mut server = GatewayServer::start(gw_ca, doh, upstream).await.unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);
    let mut tun = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    tun.write_all(b"CONNECT 198.18.0.2:443 HTTP/1.1\r\nHost: 198.18.0.2:443\r\n\r\n")
        .await
        .unwrap();
    let mut resp = [0u8; 64];
    let n = tun.read(&mut resp).await.unwrap();
    assert!(
        std::str::from_utf8(&resp[..n]).unwrap().contains("502 Bad Gateway"),
        "expected FakeIP tunnel target to fail fast with 502 under bypass_vpn"
    );
    assert_eq!(net_bind::test_unbound_connect_count(), 0);

    server.stop();
    net_bind::set_test_force_bind_errno(0);
    net_bind::update_network(0, false);
}

#[tokio::test]
async fn test_fast_tcp_candidate_ordering_and_rotate_sticky_ip_clears_pool() {
    let _serial = global_test_lock().lock().await;
    net_bind::set_test_force_bind_errno(0);
    net_bind::update_network(0, false);

    // Verify Cloudflare Anycast filter accepts 104.16.x.x for Turnstile while rejecting FakeIP/poison.
    assert!(doh::is_cloudflare_anycast_ipv4(Ipv4Addr::new(104, 16, 132, 229)));
    assert!(doh::is_cloudflare_anycast_ipv4(Ipv4Addr::new(104, 18, 10, 118)));
    assert!(!doh::is_cloudflare_anycast_ipv4(Ipv4Addr::new(198, 18, 0, 2)));
    assert!(!doh::is_cloudflare_anycast_ipv4(Ipv4Addr::new(199, 96, 59, 95)));

    // Candidate 0 is a closed port (immediate ECONNREFUSED); Candidate 1 is a live TCP listener.
    let dead_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let dead_addr = dead_listener.local_addr().unwrap();
    drop(dead_listener);

    let live_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let live_addr = live_listener.local_addr().unwrap();
    tokio::spawn(async move {
        let _ = live_listener.accept().await;
    });

    let ordered = doh::order_socket_addrs_by_fast_tcp(
        &[dead_addr, live_addr],
        std::time::Duration::from_millis(500),
    )
    .await;
    assert_eq!(ordered, vec![live_addr, dead_addr]);

    // Verify `rotate_sticky_ip()` (JNI `nativeRotateStickyIp`) rotates sticky IP WITHOUT bumping
    // NETWORK_GEN (an edge rotation must not abort unrelated in-flight work).
    let (ca_pem, key_pem) = ca::generate_root_ca_pem().unwrap();
    let port = tokio::task::spawn_blocking(move || start_gateway(&ca_pem, &key_pem, 0, false))
        .await
        .unwrap()
        .unwrap();
    assert!(port > 0);

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(104, 18, 11, 118);
    let gw_doh = gateway_lock()
        .lock()
        .as_ref()
        .map(|g| Arc::clone(&g.doh))
        .unwrap();
    gw_doh
        .seed_ech_cache_for_test(vec![0xAA, 0xBB], vec![ip1, ip2])
        .await;

    let gen_before = net_bind::network_gen();
    rotate_sticky_ip();
    let gen_after = net_bind::network_gen();
    assert_eq!(gen_after, gen_before, "rotate_sticky_ip must not bump NETWORK_GEN");

    let status = get_status_json();
    assert!(
        status.contains(&format!("\"stickyIp\":\"{ip2}\"")),
        "expected rotate_sticky_ip to rotate stickyIp from {ip1} to {ip2}, got: {status}"
    );

    stop_gateway();
}

#[tokio::test]
async fn test_blackholed_h2_pool_probe_timeout_rotates_sticky_ip_and_reconnects() {
    let _serial = global_test_lock().lock().await;
    net_bind::set_test_force_bind_errno(0);
    net_bind::update_network(0, false);

    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();
    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    // Listener 1 (ip1): serves /req1, then blackholes /req2 for 10s (simulating NAT/edge silent drop).
    let l1 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let l1_addr = l1.local_addr().unwrap();
    let acc1 = Arc::clone(&up_acceptor);
    tokio::spawn(async move {
        if let Ok((tcp, _)) = l1.accept().await {
            let ssl = Ssl::new(acc1.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            let svc = hyper::service::service_fn(|req: hyper::Request<hyper::body::Incoming>| async move {
                if req.uri().path() == "/req2" {
                    tokio::time::sleep(std::time::Duration::from_secs(10)).await;
                }
                Ok::<_, std::convert::Infallible>(hyper::Response::new(
                    http_body_util::Full::new(bytes::Bytes::from_static(b"ip1-ok")),
                ))
            });
            let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                .await;
        }
    });

    // Listener 2 (ip2): responds immediately.
    let l2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let l2_addr = l2.local_addr().unwrap();
    let acc2 = Arc::clone(&up_acceptor);
    tokio::spawn(async move {
        if let Ok((tcp, _)) = l2.accept().await {
            let ssl = Ssl::new(acc2.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            let svc = hyper::service::service_fn(|_req: hyper::Request<hyper::body::Incoming>| async move {
                Ok::<_, std::convert::Infallible>(hyper::Response::new(
                    http_body_util::Full::new(bytes::Bytes::from_static(b"ip2-recovered")),
                ))
            });
            let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                .await;
        }
    });

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(104, 18, 11, 118);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list, vec![ip1, ip2]).await;

    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip1, l1_addr);
    ip_map.insert(ip2, l2_addr);

    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &up_ca_x509,
        ip_map,
        std::time::Duration::from_secs(4),
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut cli_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let _ = cli_tcp.read(&mut conn_resp).await.unwrap();

    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut s = X509StoreBuilder::new().unwrap();
    s.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(s.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x08http/1.1");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, cli_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    // Request 1 warms h2_pool on ip1.
    cli_tls
        .write_all(b"GET /req1 HTTP/1.1\r\nHost: linux.do\r\nProxy-Connection: keep-alive\r\n\r\n")
        .await
        .unwrap();
    let mut r1 = Vec::new();
    let mut tmp = [0u8; 256];
    loop {
        let n = cli_tls.read(&mut tmp).await.unwrap();
        assert!(n > 0);
        r1.extend_from_slice(&tmp[..n]);
        if String::from_utf8_lossy(&r1).contains("ip1-ok") {
            break;
        }
    }
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip1));

    // Request 2 hits 5s H2_POOL_GET_FAILOVER_TIMEOUT on ip1, rotates sticky_ip -> ip2, and succeeds.
    let t0 = std::time::Instant::now();
    cli_tls
        .write_all(b"GET /req2 HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut r2 = Vec::new();
    cli_tls.read_to_end(&mut r2).await.unwrap();
    let elapsed = t0.elapsed();
    let r2_text = String::from_utf8_lossy(&r2);
    assert!(
        r2_text.contains("200 OK") && r2_text.contains("ip2-recovered"),
        "expected pooled H2 probe timeout to failover onto ip2, got: {r2_text}"
    );
    assert!(
        elapsed < std::time::Duration::from_millis(6500),
        "expected H2 pool failover ~5s + reconnect well below 10s JS timeout, took {elapsed:?}"
    );
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip2));

    server.stop();
}

async fn run_pooled_h2_sticky_preservation_case(backdate_idle_ms: Option<u64>, expected_body: &'static str, max_elapsed_ms: u64) {
    let _serial = global_test_lock().lock().await;
    net_bind::set_test_force_bind_errno(0);
    net_bind::update_network(0, false);

    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();
    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    // Listener 1 (ip1): healthy edge whose first pooled socket stalls on /req2 (simulating carrier NAT drop).
    // Second connection on the SAME ip1 answers immediately.
    let l1 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let l1_addr = l1.local_addr().unwrap();
    let acc1 = Arc::clone(&up_acceptor);
    tokio::spawn(async move {
        for conn_idx in 0..2 {
            if let Ok((tcp, _)) = l1.accept().await {
                let acc = Arc::clone(&acc1);
                tokio::spawn(async move {
                    let ssl = Ssl::new(acc.context()).unwrap();
                    let mut tls = SslStream::new(ssl, tcp).unwrap();
                    if Pin::new(&mut tls).accept().await.is_err() {
                        return;
                    }
                    let svc = hyper::service::service_fn(move |req: hyper::Request<hyper::body::Incoming>| async move {
                        if conn_idx == 0 && req.uri().path() == "/req2" {
                            tokio::time::sleep(std::time::Duration::from_secs(10)).await;
                        }
                        let body = if conn_idx == 0 { "ip1-ok" } else { expected_body };
                        Ok::<_, std::convert::Infallible>(hyper::Response::new(
                            http_body_util::Full::new(bytes::Bytes::from_static(body.as_bytes())),
                        ))
                    });
                    let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                        .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                        .await;
                });
            }
        }
    });

    // Listener 2 (ip2): must NOT be used when ip1 is still healthy.
    let l2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let l2_addr = l2.local_addr().unwrap();
    let acc2 = Arc::clone(&up_acceptor);
    tokio::spawn(async move {
        if let Ok((tcp, _)) = l2.accept().await {
            let ssl = Ssl::new(acc2.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            if Pin::new(&mut tls).accept().await.is_err() {
                return;
            }
            let svc = hyper::service::service_fn(|_req: hyper::Request<hyper::body::Incoming>| async move {
                Ok::<_, std::convert::Infallible>(hyper::Response::new(
                    http_body_util::Full::new(bytes::Bytes::from_static(b"ip2-unexpected-rotation")),
                ))
            });
            let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                .await;
        }
    });

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(172, 66, 166, 61);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list, vec![ip1, ip2]).await;

    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip1, l1_addr);
    ip_map.insert(ip2, l2_addr);

    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &up_ca_x509,
        ip_map,
        std::time::Duration::from_secs(4),
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), Arc::clone(&upstream))
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut cli_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let _ = cli_tcp.read(&mut conn_resp).await.unwrap();

    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut s = X509StoreBuilder::new().unwrap();
    s.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(s.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x08http/1.1");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, cli_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    // Warm h2_pool on ip1.
    cli_tls
        .write_all(b"GET /req1 HTTP/1.1\r\nHost: linux.do\r\nProxy-Connection: keep-alive\r\n\r\n")
        .await
        .unwrap();
    let mut r1 = Vec::new();
    let mut tmp = [0u8; 256];
    loop {
        let n = cli_tls.read(&mut tmp).await.unwrap();
        assert!(n > 0);
        r1.extend_from_slice(&tmp[..n]);
        if String::from_utf8_lossy(&r1).contains("ip1-ok") {
            break;
        }
    }
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip1));

    if let Some(idle_ms) = backdate_idle_ms {
        upstream.backdate_pooled_h2_idle_for_test("linux.do", idle_ms);
    }

    let t0 = std::time::Instant::now();
    cli_tls
        .write_all(b"GET /req2 HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut r2 = Vec::new();
    cli_tls.read_to_end(&mut r2).await.unwrap();
    let elapsed = t0.elapsed();
    let r2_text = String::from_utf8_lossy(&r2);
    assert!(
        r2_text.contains("200 OK") && r2_text.contains(expected_body),
        "expected {expected_body}, got: {r2_text}"
    );
    assert!(
        elapsed < std::time::Duration::from_millis(max_elapsed_ms),
        "expected reconnect under {max_elapsed_ms}ms, took {elapsed:?}"
    );
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip1));

    server.stop();
}

#[tokio::test]
async fn test_idle_pooled_h2_sender_evicted_by_wall_clock_without_rotating_sticky_ip() {
    run_pooled_h2_sticky_preservation_case(Some(46_000), "ip1-fresh-after-idle", 1_500).await;
}

#[tokio::test]
async fn test_pooled_h2_get_timeout_reconnects_to_same_sticky_ip_when_edge_healthy() {
    run_pooled_h2_sticky_preservation_case(None, "ip1-reconnected", 6_500).await;
}

#[tokio::test]
async fn test_ech_config_validator_rejects_boringssl_placeholder_and_protects_doh_cache() {
    let _serial = global_test_lock().lock().await;
    let valid_ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();
    let boringssl_poison_placeholder = [0xfe_u8, 0x0d, 0xff, 0xff, 0xff];

    assert!(tls_upstream::is_valid_ech_config_list(&valid_ech_list));
    assert!(!tls_upstream::is_valid_ech_config_list(&[]));
    assert!(!tls_upstream::is_valid_ech_config_list(&boringssl_poison_placeholder));
    assert!(!tls_upstream::is_valid_ech_config_list(&valid_ech_list[..10]));

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(172, 66, 166, 61);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(valid_ech_list.clone(), vec![ip1, ip2]).await;

    // Poison placeholder or empty slice MUST NEVER overwrite cached `ech_config_list`!
    doh.update_ech_retry_configs(boringssl_poison_placeholder.to_vec()).await;
    doh.update_ech_retry_configs(Vec::new()).await;
    let (cached_list, cached_ip) = doh.get_ech_and_sticky_ip().await.unwrap();
    assert_eq!(cached_list, valid_ech_list);
    assert_eq!(cached_ip, ip1);
}

#[tokio::test]
async fn test_hedged_backup_tls_handshake_wins_when_primary_stalls() {
    let _serial = global_test_lock().lock().await;
    // Primary blackholes TLS past the 4 s handshake timeout: it actually failed, so the backup
    // serves the request at once and is promoted once the independent re-check times out.
    let (doh, ip_primary, ip_backup) = run_hedged_backup_case(10_000).await;
    assert_eq!(
        doh.cached_sticky_ip_sync(),
        Some(ip_primary),
        "a backup that merely won the race must not be promoted before the primary failed"
    );
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(7);
    while doh.cached_sticky_ip_sync() != Some(ip_backup) && std::time::Instant::now() < deadline {
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip_backup));
    assert!(doh.is_ip_degraded(ip_primary));
}

#[tokio::test]
async fn test_hedged_backup_win_keeps_slow_but_healthy_primary_sticky() {
    let _serial = global_test_lock().lock().await;
    // Primary completes TLS after ~2.5 s: slower than the 1.5 s hedge, but healthy.
    let (doh, ip_primary, _ip_backup) = run_hedged_backup_case(2_500).await;
    tokio::time::sleep(std::time::Duration::from_millis(4_000)).await;
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip_primary));
    assert!(!doh.is_ip_degraded(ip_primary));
}

fn test_ech_material() -> (Vec<u8>, Vec<u8>, Vec<u8>) {
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();
    (ech_cfg, ech_key, ech_list)
}

/// Builds an ECH-enabled `linux.do` upstream acceptor (h2 only). Returns it with its CA PEM.
fn build_test_ech_upstream_acceptor() -> (Arc<SslAcceptor>, String) {
    let (ech_cfg, ech_key, _) = test_ech_material();
    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();
    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }
    (up_acceptor, up_ca_pem)
}

/// Spawns an upstream that waits `tls_delay_ms` after TCP accept, then serves ECH + H2 and
/// answers every request with `body` after `response_delay_ms`.
async fn spawn_test_ech_upstream(
    acceptor: Arc<SslAcceptor>,
    tls_delay_ms: u64,
    response_delay_ms: u64,
    body: &'static [u8],
) -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((tcp, _)) = listener.accept().await {
            let acc = Arc::clone(&acceptor);
            tokio::spawn(async move {
                tokio::time::sleep(std::time::Duration::from_millis(tls_delay_ms)).await;
                let ssl = Ssl::new(acc.context()).unwrap();
                let mut tls = SslStream::new(ssl, tcp).unwrap();
                if Pin::new(&mut tls).accept().await.is_ok() {
                    let svc = hyper::service::service_fn(move |_req: hyper::Request<hyper::body::Incoming>| async move {
                        tokio::time::sleep(std::time::Duration::from_millis(response_delay_ms)).await;
                        Ok::<_, std::convert::Infallible>(hyper::Response::new(
                            http_body_util::Full::new(bytes::Bytes::from_static(body)),
                        ))
                    });
                    let _ = hyper::server::conn::http2::Builder::new(hyper_util::rt::TokioExecutor::new())
                        .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                        .await;
                }
            });
        }
    });
    addr
}

/// CONNECTs `linux.do:443` through the local gateway, completes the local MITM TLS handshake and
/// performs one HTTP/1.1 GET, returning the raw response text.
async fn mitm_get_via_gateway(listen_port: u16, gw_ca_pem: &str, path: &str) -> String {
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), listen_port);
    let mut cli_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let _ = cli_tcp.read(&mut conn_resp).await.unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut st = X509StoreBuilder::new().unwrap();
    st.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(st.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x08http/1.1");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, cli_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();
    cli_tls
        .write_all(format!("GET {path} HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n").as_bytes())
        .await
        .unwrap();
    let mut resp = Vec::new();
    let _ = cli_tls.read_to_end(&mut resp).await;
    String::from_utf8_lossy(&resp).into_owned()
}

/// Primary edge finishes TLS after `primary_tls_delay_ms`; the backup edge is immediate. Runs one
/// GET through the gateway (hedge fires at 1.5 s) and returns `(doh, primary_ip, backup_ip)`.
async fn run_hedged_backup_case(primary_tls_delay_ms: u64) -> (Arc<DohResolver>, Ipv4Addr, Ipv4Addr) {
    net_bind::update_network(0, false);
    let (_, _, ech_list) = test_ech_material();
    let (up_acceptor, up_ca_pem) = build_test_ech_upstream_acceptor();
    let primary_addr =
        spawn_test_ech_upstream(Arc::clone(&up_acceptor), primary_tls_delay_ms, 0, b"primary-ok").await;
    let backup_addr = spawn_test_ech_upstream(up_acceptor, 0, 0, b"hedged-backup-ok").await;

    let ip_primary = Ipv4Addr::new(104, 18, 10, 118);
    let ip_backup = Ipv4Addr::new(172, 66, 166, 61);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list, vec![ip_primary, ip_backup]).await;

    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip_primary, primary_addr);
    ip_map.insert(ip_backup, backup_addr);
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &up_ca_x509,
        ip_map,
        std::time::Duration::from_secs(4),
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), upstream)
        .await
        .unwrap();

    let t0 = std::time::Instant::now();
    let text = mitm_get_via_gateway(server.listen_port, &gw_ca_pem, "/hedged").await;
    let elapsed = t0.elapsed();
    assert!(
        text.contains("200 OK") && text.contains("hedged-backup-ok"),
        "expected hedged backup to serve response, got: {text}"
    );
    assert!(
        elapsed < std::time::Duration::from_millis(2900),
        "expected 1.5s hedged backup handshake to beat the slow primary, took {elapsed:?}"
    );
    server.stop();
    (doh, ip_primary, ip_backup)
}

#[tokio::test]
async fn test_slow_get_on_fresh_connection_does_not_rotate_sticky_ip() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);
    let (_, _, ech_list) = test_ech_material();
    let (up_acceptor, up_ca_pem) = build_test_ech_upstream_acceptor();
    // Healthy edge, slow origin: response headers arrive after the 8 s GET budget.
    let slow_addr = spawn_test_ech_upstream(Arc::clone(&up_acceptor), 0, 9_000, b"too-slow").await;
    let other_addr = spawn_test_ech_upstream(up_acceptor, 0, 0, b"other-edge").await;

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(172, 66, 166, 61);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list, vec![ip1, ip2]).await;
    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip1, slow_addr);
    ip_map.insert(ip2, other_addr);
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &up_ca_x509,
        ip_map,
        std::time::Duration::from_secs(4),
    )
    .unwrap();
    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), upstream)
        .await
        .unwrap();
    let gen_before = net_bind::network_gen();

    let text = mitm_get_via_gateway(server.listen_port, &gw_ca_pem, "/t/1.json").await;
    assert!(text.contains("502"), "expected header timeout to surface as 502, got: {text}");
    assert_eq!(doh.cached_sticky_ip_sync(), Some(ip1), "slow origin must not rotate sticky IP");
    assert!(!doh.is_ip_degraded(ip1));
    assert_eq!(net_bind::network_gen(), gen_before);
    server.stop();
}

#[tokio::test]
async fn test_stale_ech_bootstrap_is_served_while_doh_is_down() {
    let _serial = global_test_lock().lock().await;
    // bypass_vpn with no physical handle: every DoH connect fails immediately.
    net_bind::update_network(0, true);
    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(172, 66, 166, 61);
    let (_, _, ech_list) = test_ech_material();
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list.clone(), vec![ip1, ip2]).await;

    // Past its DNS TTL (300 s) but well inside the 24 h stale cap.
    doh.backdate_ech_cache_for_test(std::time::Duration::from_secs(301));
    let t0 = std::time::Instant::now();
    let (list, sticky) = doh.get_ech_and_sticky_ip().await.expect("stale entry must be served");
    assert!(t0.elapsed() < std::time::Duration::from_millis(200));
    assert_eq!(list, ech_list);
    assert_eq!(sticky, ip1);
    // The failed background refresh must leave the last good entry in place.
    tokio::time::sleep(std::time::Duration::from_millis(300)).await;
    let (_, sticky_again) = doh.get_ech_and_sticky_ip().await.expect("still served after failed refresh");
    assert_eq!(sticky_again, ip1);

    // Beyond the stale cap the caller has to wait for (failing) DoH again.
    if doh.backdate_ech_cache_for_test(doh::ECH_CACHE_MAX_STALE + std::time::Duration::from_secs(1)) {
        assert!(doh.get_ech_and_sticky_ip().await.is_err());
    }
    net_bind::update_network(0, false);
}

#[tokio::test]
async fn test_bypass_routes_third_party_hosts_via_os_but_keeps_forum_hosts_fail_closed() {
    let _serial = global_test_lock().lock().await;
    // bypass_vpn on but no bindable physical handle: any physically-bound connect (and DoH)
    // fails immediately, which is exactly what forum/challenge hosts must do (fail closed).
    net_bind::update_network(0, true);

    let echo = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let echo_port = echo.local_addr().unwrap().port();
    tokio::spawn(async move {
        while let Ok((mut s, _)) = echo.accept().await {
            tokio::spawn(async move {
                let mut buf = [0u8; 16];
                if let Ok(n) = s.read(&mut buf).await {
                    let _ = s.write_all(&buf[..n]).await;
                }
            });
        }
    });

    let doh = DohResolver::new().unwrap();
    let upstream = UpstreamPool::new(Arc::clone(&doh)).unwrap();
    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let mut server = GatewayServer::start(gw_ca, doh, upstream).await.unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    // Third-party hostname: OS DNS + OS route (would have been DoH-only and 502 before).
    let mut tun = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    tun.write_all(format!("CONNECT localhost:{echo_port} HTTP/1.1\r\nHost: localhost:{echo_port}\r\n\r\n").as_bytes())
        .await
        .unwrap();
    let mut resp = [0u8; 64];
    let n = tun.read(&mut resp).await.unwrap();
    assert!(
        std::str::from_utf8(&resp[..n]).unwrap().contains("200 Connection Established"),
        "third-party host must use the OS route under bypass_vpn"
    );
    tun.write_all(b"ping").await.unwrap();
    let n = tun.read(&mut resp).await.unwrap();
    assert_eq!(&resp[..n], b"ping");

    // Forum (non-443 port reaches the tunnel) and Cloudflare challenge hosts stay fail-closed.
    for target in ["cdn.ldstatic.com:8443", "challenges.cloudflare.com:443"] {
        let mut tun = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
        tun.write_all(format!("CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n\r\n").as_bytes())
            .await
            .unwrap();
        let n = tun.read(&mut resp).await.unwrap();
        assert!(
            std::str::from_utf8(&resp[..n]).unwrap().contains("502 Bad Gateway"),
            "{target} must not leave through the VPN route under bypass_vpn"
        );
    }

    server.stop();
    net_bind::update_network(0, false);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn test_start_gateway_from_inside_tokio_worker_does_not_panic() {
    let _serial = global_test_lock().lock().await;
    let (cert_pem, key_pem) = ca::generate_root_ca_pem().unwrap();
    let port = start_gateway(&cert_pem, &key_pem, 0, false)
        .expect("start_gateway inside async Tokio worker must not panic on nested block_on");
    assert!(port > 0);
    let leaf_pem = mint_active_gateway_leaf_pem("linux.do")
        .expect("active gateway must mint cached leaf PEM for linux.do");
    assert!(leaf_pem.contains("BEGIN CERTIFICATE"));
    set_gateway_route_mode(proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None });
    let leaf_der = ca::CaAuthority::from_pem(&cert_pem, &key_pem)
        .unwrap()
        .leaf_for_host("linux.do")
        .unwrap()
        .cert
        .to_der()
        .unwrap();
    // Verify active gateway's own leaf cert passes `verify_leaf_der` under `SystemTlsBridge` too
    let active_leaf_der = boring2::x509::X509::from_pem(leaf_pem.as_bytes())
        .unwrap()
        .to_der()
        .unwrap();
    let _ = leaf_der;
    assert!(verify_leaf_der(&active_leaf_der, "linux.do"));
    stop_gateway();
}

#[tokio::test]
async fn test_system_tls_bridge_mitms_forum_and_tunnels_turnstile() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    // 1. Upstream mock origin TLS server for `linux.do` + raw tunnel target for `challenges.cloudflare.com`
    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();
    let mut up_acc_builder =
        SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());

    let origin_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let origin_addr = origin_listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((tcp, _)) = origin_listener.accept().await {
            let acc = Arc::clone(&up_acceptor);
            tokio::spawn(async move {
                let ssl = Ssl::new(acc.context()).unwrap();
                let mut tls = SslStream::new(ssl, tcp).unwrap();
                if Pin::new(&mut tls).accept().await.is_ok() {
                    let svc = hyper::service::service_fn(
                        |_req: hyper::Request<hyper::body::Incoming>| async move {
                            Ok::<_, std::convert::Infallible>(hyper::Response::new(
                                http_body_util::Full::new(bytes::Bytes::from_static(
                                    b"{\"bridge\":\"system-tls-h2-ok\"}",
                                )),
                            ))
                        },
                    );
                    let _ = hyper::server::conn::http2::Builder::new(
                        hyper_util::rt::TokioExecutor::new(),
                    )
                    .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                    .await;
                }
            });
        }
    });

    let turnstile_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let turnstile_addr = turnstile_listener.local_addr().unwrap();
    tokio::spawn(async move {
        if let Ok((mut s, _)) = turnstile_listener.accept().await {
            let mut buf = [0u8; 32];
            let n = s.read(&mut buf).await.unwrap_or(0);
            if &buf[..n] == b"TURNSTILE_RAW" {
                let _ = s.write_all(b"TURNSTILE_PASSTHROUGH_OK").await;
            }
        }
    });

    // 2. Mock upstream HTTP CONNECT proxy routing `linux.do:443` -> `origin_addr` and `challenges.cloudflare.com:443` -> `turnstile_addr`
    let up_proxy_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let up_proxy_addr = up_proxy_listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((stream, _)) = up_proxy_listener.accept().await {
            tokio::spawn(async move {
                let mut reader = tokio::io::BufReader::new(stream);
                let mut req_line = String::new();
                let _ = tokio::io::AsyncBufReadExt::read_line(&mut reader, &mut req_line).await;
                loop {
                    let mut hdr = String::new();
                    let n = tokio::io::AsyncBufReadExt::read_line(&mut reader, &mut hdr)
                        .await
                        .unwrap_or(0);
                    if n == 0 || hdr == "\r\n" || hdr == "\n" {
                        break;
                    }
                }
                let mut cli = reader.into_inner();
                let dst = if req_line.contains("challenges.cloudflare.com:443") {
                    turnstile_addr
                } else {
                    origin_addr
                };
                let mut remote = tokio::net::TcpStream::connect(dst).await.unwrap();
                let _ = cli
                    .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
                    .await;
                let _ = tokio::io::copy_bidirectional(&mut cli, &mut remote).await;
            });
        }
    });

    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: origin_addr,
            ech_config_list: Vec::new(),
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), upstream)
        .await
        .unwrap();
    server.set_route_mode(proxy::GatewayRouteMode::SystemTlsBridge {
        http_proxy: Some(up_proxy_addr),
    });
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    // A. `linux.do:443` is locally terminated and bridged upstream via BoringSSL H2
    let mut cli_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let n = cli_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n])
        .unwrap()
        .contains("200 Connection Established"));

    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut s = X509StoreBuilder::new().unwrap();
    s.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(s.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x08http/1.1");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, cli_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();
    cli_tls
        .write_all(b"GET /u/jedilus.json HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut resp = Vec::new();
    cli_tls.read_to_end(&mut resp).await.unwrap();
    let text = String::from_utf8_lossy(&resp);
    assert!(
        text.contains("200 OK") && text.contains("system-tls-h2-ok"),
        "expected SystemTlsBridge BoringSSL H2 response, got: {text}"
    );

    // B. `challenges.cloudflare.com:443` is NEVER MITM'd (transparent raw TCP tunnel)
    let mut cf_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cf_tcp
        .write_all(
            b"CONNECT challenges.cloudflare.com:443 HTTP/1.1\r\nHost: challenges.cloudflare.com:443\r\n\r\n",
        )
        .await
        .unwrap();
    let mut cf_conn = [0u8; 64];
    let cn = cf_tcp.read(&mut cf_conn).await.unwrap();
    assert!(std::str::from_utf8(&cf_conn[..cn])
        .unwrap()
        .contains("200 Connection Established"));
    cf_tcp.write_all(b"TURNSTILE_RAW").await.unwrap();
    let mut cf_out = [0u8; 64];
    let rn = cf_tcp.read(&mut cf_out).await.unwrap();
    assert_eq!(&cf_out[..rn], b"TURNSTILE_PASSTHROUGH_OK");

    server.stop();
}

#[tokio::test]
async fn test_live_route_switch_on_persistent_local_h2_connection() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();

    let make_acceptor = |with_ech: bool| {
        let mut b = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
        b.set_certificate(&up_leaf.cert).unwrap();
        b.set_private_key(&up_leaf.key).unwrap();
        b.set_alpn_select_callback(|_, protos| {
            let mut p = 0usize;
            while p < protos.len() {
                let l = protos[p] as usize;
                p += 1;
                if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                    return Ok(&protos[p..p + l]);
                }
                p += l;
            }
            Err(boring2::ssl::AlpnError::NOACK)
        });
        let acc = Arc::new(b.build());
        if with_ech {
            unsafe {
                boring_sys2::init();
                let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
                assert_eq!(
                    boring_sys2::EVP_HPKE_KEY_init(
                        hpke_key,
                        boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                        ech_key.as_ptr(),
                        ech_key.len(),
                    ),
                    1
                );
                let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
                assert_eq!(
                    boring_sys2::SSL_ECH_KEYS_add(
                        ech_keys,
                        1,
                        ech_cfg.as_ptr(),
                        ech_cfg.len(),
                        hpke_key,
                    ),
                    1
                );
                assert_eq!(
                    boring_sys2::SSL_CTX_set1_ech_keys(
                        acc.context().as_ptr() as *mut _,
                        ech_keys,
                    ),
                    1
                );
                boring_sys2::SSL_ECH_KEYS_free(ech_keys);
                boring_sys2::EVP_HPKE_KEY_free(hpke_key);
            }
        }
        acc
    };

    // Origin A: SystemTlsBridge upstream (behind mock HTTP CONNECT proxy)
    let sys_acc = make_acceptor(false);
    let sys_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let sys_origin_addr = sys_listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((tcp, _)) = sys_listener.accept().await {
            let acc = Arc::clone(&sys_acc);
            tokio::spawn(async move {
                let ssl = Ssl::new(acc.context()).unwrap();
                let mut tls = SslStream::new(ssl, tcp).unwrap();
                if Pin::new(&mut tls).accept().await.is_ok() {
                    let svc = hyper::service::service_fn(
                        |_req: hyper::Request<hyper::body::Incoming>| async move {
                            Ok::<_, std::convert::Infallible>(hyper::Response::new(
                                http_body_util::Full::new(bytes::Bytes::from_static(
                                    b"route=system-bridge",
                                )),
                            ))
                        },
                    );
                    let _ = hyper::server::conn::http2::Builder::new(
                        hyper_util::rt::TokioExecutor::new(),
                    )
                    .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                    .await;
                }
            });
        }
    });

    let up_proxy_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let up_proxy_addr = up_proxy_listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((stream, _)) = up_proxy_listener.accept().await {
            tokio::spawn(async move {
                let mut reader = tokio::io::BufReader::new(stream);
                loop {
                    let mut hdr = String::new();
                    let n = tokio::io::AsyncBufReadExt::read_line(&mut reader, &mut hdr)
                        .await
                        .unwrap_or(0);
                    if n == 0 || hdr == "\r\n" || hdr == "\n" {
                        break;
                    }
                }
                let mut cli = reader.into_inner();
                let mut remote = tokio::net::TcpStream::connect(sys_origin_addr).await.unwrap();
                let _ = cli
                    .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
                    .await;
                let _ = tokio::io::copy_bidirectional(&mut cli, &mut remote).await;
            });
        }
    });

    // Origin B: EchDirect upstream
    let ech_acc = make_acceptor(true);
    let ech_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let ech_origin_addr = ech_listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((tcp, _)) = ech_listener.accept().await {
            let acc = Arc::clone(&ech_acc);
            tokio::spawn(async move {
                let ssl = Ssl::new(acc.context()).unwrap();
                let mut tls = SslStream::new(ssl, tcp).unwrap();
                if Pin::new(&mut tls).accept().await.is_ok() {
                    let svc = hyper::service::service_fn(
                        |_req: hyper::Request<hyper::body::Incoming>| async move {
                            Ok::<_, std::convert::Infallible>(hyper::Response::new(
                                http_body_util::Full::new(bytes::Bytes::from_static(
                                    b"route=ech-direct",
                                )),
                            ))
                        },
                    );
                    let _ = hyper::server::conn::http2::Builder::new(
                        hyper_util::rt::TokioExecutor::new(),
                    )
                    .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                    .await;
                }
            });
        }
    });

    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: ech_origin_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), Arc::clone(&upstream))
        .await
        .unwrap();
    server.set_route_mode(proxy::GatewayRouteMode::SystemTlsBridge {
        http_proxy: Some(up_proxy_addr),
    });
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    // Establish ONE persistent local HTTP/2 client session (matching WebKit2GTK libsoup3 behavior)
    let mut cli_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let n = cli_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n])
        .unwrap()
        .contains("200 Connection Established"));

    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut s = X509StoreBuilder::new().unwrap();
    s.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(s.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x02h2");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, cli_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();
    assert_eq!(cli_tls.ssl().selected_alpn_protocol(), Some(b"h2".as_slice()));

    let (mut h2_sender, h2_driver) = hyper::client::conn::http2::Builder::new(
        hyper_util::rt::TokioExecutor::new(),
    )
    .handshake::<_, http_body_util::Empty<bytes::Bytes>>(hyper_util::rt::TokioIo::new(cli_tls))
    .await
    .unwrap();
    tokio::spawn(async move {
        let _ = h2_driver.await;
    });

    let send_one = |sender: &mut hyper::client::conn::http2::SendRequest<
        http_body_util::Empty<bytes::Bytes>,
    >,
                    path: &'static str| {
        let mut s_clone = sender.clone();
        async move {
            s_clone.ready().await.unwrap();
            let req = http::Request::builder()
                .method("GET")
                .uri(format!("https://linux.do{path}"))
                .body(http_body_util::Empty::new())
                .unwrap();
            let resp = s_clone.send_request(req).await.unwrap();
            assert_eq!(resp.status(), http::StatusCode::OK);
            let body = http_body_util::BodyExt::collect(resp.into_body())
                .await
                .unwrap()
                .to_bytes();
            String::from_utf8_lossy(&body).to_string()
        }
    };

    // Stream 1: SystemTlsBridge
    assert_eq!(send_one(&mut h2_sender, "/s1").await, "route=system-bridge");

    // Live toggle OFF VPN -> EchDirect on the SAME local HTTP/2 connection!
    server.set_route_mode(proxy::GatewayRouteMode::EchDirect);
    upstream.clear_h2_pool();
    assert_eq!(send_one(&mut h2_sender, "/s2").await, "route=ech-direct");

    // Live toggle ON VPN -> SystemTlsBridge on the SAME local HTTP/2 connection!
    server.set_route_mode(proxy::GatewayRouteMode::SystemTlsBridge {
        http_proxy: Some(up_proxy_addr),
    });
    upstream.clear_h2_pool();
    assert_eq!(send_one(&mut h2_sender, "/s3").await, "route=system-bridge");

    server.stop();
}

#[test]
fn test_upstream_proxy_and_pac_parsers_handle_socks5_hostnames_and_bypass() {
    use proxy::{
        host_matches_bypass, parse_pac_proxy_list, parse_proxy_bypass_list,
        parse_upstream_proxy, PacCandidate, UpstreamProxy, UpstreamProxyScheme,
    };

    // Hostname HTTP proxy
    let corp = parse_upstream_proxy("proxy.corp.local:8080").unwrap();
    assert_eq!(corp, UpstreamProxy::http("proxy.corp.local", 8080));

    // Windows Registry SOCKS5 format
    let win_socks = parse_upstream_proxy("socks=127.0.0.1:1080").unwrap();
    assert_eq!(win_socks, UpstreamProxy::socks5("127.0.0.1", 1080));

    let win_socks_host = parse_upstream_proxy("socks=socks.corp.internal:1080").unwrap();
    assert_eq!(
        win_socks_host,
        UpstreamProxy::socks5("socks.corp.internal", 1080)
    );

    // Windows per-protocol preference: https > socks > http (including explicit scheme URLs)
    let win_multi =
        parse_upstream_proxy("http=127.0.0.1:7890;socks=127.0.0.1:1080").unwrap();
    assert_eq!(win_multi, UpstreamProxy::socks5("127.0.0.1", 1080));
    let win_https_wins =
        parse_upstream_proxy("http=127.0.0.1:7890;https=proxy.lan:7891;socks=127.0.0.1:1080")
            .unwrap();
    assert_eq!(win_https_wins, UpstreamProxy::http("proxy.lan", 7891));
    let win_scheme_urls =
        parse_upstream_proxy("http=http://127.0.0.1:7890;https=http://proxy.lan:7891").unwrap();
    assert_eq!(win_scheme_urls, UpstreamProxy::http("proxy.lan", 7891));
    let win_socks_scheme_url =
        parse_upstream_proxy("socks=socks5://127.0.0.1:1080").unwrap();
    assert_eq!(win_socks_scheme_url, UpstreamProxy::socks5("127.0.0.1", 1080));

    // Explicit socks5h:// with credentials containing `=` (redacted on Display)
    let auth_socks =
        parse_upstream_proxy("socks5h://alice:s3cr=3t@proxy.example:1080/").unwrap();
    assert_eq!(auth_socks.scheme, UpstreamProxyScheme::Socks5);
    assert_eq!(auth_socks.host, "proxy.example");
    assert_eq!(auth_socks.port, 1080);
    assert_eq!(auth_socks.username.as_deref(), Some("alice"));
    assert_eq!(auth_socks.password.as_deref(), Some("s3cr=3t"));
    assert_eq!(auth_socks.display_redacted(), "socks5://proxy.example:1080");

    // PAC multi-entry parsing (semicolon, WinHTTP space-delimited, and mixed `k=v` failover)
    let pac = parse_pac_proxy_list(
        "PROXY proxy.corp.local:8080; SOCKS5 127.0.0.1:1080; DIRECT",
    );
    assert_eq!(
        pac,
        vec![
            PacCandidate::Proxy(UpstreamProxy::http("proxy.corp.local", 8080)),
            PacCandidate::Proxy(UpstreamProxy::socks5("127.0.0.1", 1080)),
            PacCandidate::Direct,
        ]
    );
    assert_eq!(
        parse_pac_proxy_list("127.0.0.1:7890 127.0.0.1:7891"),
        vec![
            PacCandidate::Proxy(UpstreamProxy::http("127.0.0.1", 7890)),
            PacCandidate::Proxy(UpstreamProxy::http("127.0.0.1", 7891)),
        ]
    );
    assert_eq!(
        parse_pac_proxy_list("127.0.0.1:7890;socks=127.0.0.1:1080"),
        vec![
            PacCandidate::Proxy(UpstreamProxy::http("127.0.0.1", 7890)),
            PacCandidate::Proxy(UpstreamProxy::socks5("127.0.0.1", 1080)),
        ]
    );
    assert_eq!(
        parse_pac_proxy_list("http=127.0.0.1:7890;https=127.0.0.1:7891"),
        vec![
            PacCandidate::Proxy(UpstreamProxy::http("127.0.0.1", 7891)),
            PacCandidate::Proxy(UpstreamProxy::http("127.0.0.1", 7890)),
        ]
    );
    assert_eq!(parse_pac_proxy_list("DIRECT"), vec![PacCandidate::Direct]);

    // Bypass matching
    let bypass = parse_proxy_bypass_list("localhost;127.*;*.corp.local;<local>");
    assert!(host_matches_bypass("localhost", 443, &bypass));
    assert!(host_matches_bypass("127.0.0.1", 443, &bypass));
    assert!(host_matches_bypass("git.corp.local", 443, &bypass));
    assert!(host_matches_bypass("intranet", 443, &bypass));
    assert!(!host_matches_bypass("linux.do", 443, &bypass));
}

#[tokio::test]
async fn test_system_passthrough_spec_tunnels_socks5_hostname_and_fails_closed() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    // 1. Mock SOCKS5 server (no-auth + ATYP=0x03 domain CONNECT)
    let socks_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let socks_addr = socks_listener.local_addr().unwrap();
    let captured_target = Arc::new(Mutex::new(String::new()));
    let cap_clone = Arc::clone(&captured_target);
    tokio::spawn(async move {
        let (mut sock, _) = socks_listener.accept().await.unwrap();
        let mut greet = [0u8; 3];
        sock.read_exact(&mut greet).await.unwrap();
        assert_eq!(greet, [0x05, 0x01, 0x00]);
        sock.write_all(&[0x05, 0x00]).await.unwrap();

        let mut hdr = [0u8; 4];
        sock.read_exact(&mut hdr).await.unwrap();
        assert_eq!(hdr[0], 0x05);
        assert_eq!(hdr[1], 0x01); // CONNECT
        assert_eq!(hdr[3], 0x03); // DOMAINNAME (remote DNS!)
        let mut dlen = [0u8; 1];
        sock.read_exact(&mut dlen).await.unwrap();
        let mut domain = vec![0u8; dlen[0] as usize];
        sock.read_exact(&mut domain).await.unwrap();
        let mut port_b = [0u8; 2];
        sock.read_exact(&mut port_b).await.unwrap();
        let port = u16::from_be_bytes(port_b);
        *cap_clone.lock() = format!("{}:{}", String::from_utf8_lossy(&domain), port);

        // Reply success (IPv4 127.0.0.1:0)
        sock.write_all(&[0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0])
            .await
            .unwrap();

        let mut payload = [0u8; 64];
        let pn = sock.read(&mut payload).await.unwrap();
        let mut reply = b"SOCKS5_OK:".to_vec();
        reply.extend_from_slice(&payload[..pn]);
        sock.write_all(&reply).await.unwrap();
    });

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let doh = DohResolver::new().unwrap();
    let upstream = UpstreamPool::new(Arc::clone(&doh)).unwrap();
    let mut server = GatewayServer::start(gw_ca, doh, upstream).await.unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    // Route via SOCKS5 using hostname "localhost" to exercise both hostname resolution and SOCKS5!
    server.set_route_mode(proxy::GatewayRouteMode::SystemPassThroughSpec {
        spec: proxy::SystemProxySpec::Proxy {
            proxy: proxy::UpstreamProxy::socks5("localhost", socks_addr.port()),
            bypass: Vec::new(),
        },
    });

    let mut cli = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli.write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut hdr = [0u8; 64];
    let hn = cli.read(&mut hdr).await.unwrap();
    assert!(std::str::from_utf8(&hdr[..hn])
        .unwrap()
        .contains("200 Connection Established"));
    cli.write_all(b"PING_SOCKS5").await.unwrap();
    let mut echoed = [0u8; 64];
    let en = cli.read(&mut echoed).await.unwrap();
    assert_eq!(&echoed[..en], b"SOCKS5_OK:PING_SOCKS5");
    assert_eq!(*captured_target.lock(), "linux.do:443");

    // 2. Fail-closed verification: when an explicit upstream proxy is unreachable (or Unresolvable),
    // gateway MUST return 502 instead of silently leaking a direct TCP connection!
    let echo_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let echo_port = echo_listener.local_addr().unwrap().port();
    let direct_hit = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let hit_clone = Arc::clone(&direct_hit);
    tokio::spawn(async move {
        if let Ok((_s, _)) = echo_listener.accept().await {
            hit_clone.store(true, std::sync::atomic::Ordering::SeqCst);
        }
    });

    // Closed port proxy
    let closed_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let closed_port = closed_listener.local_addr().unwrap().port();
    drop(closed_listener);

    server.set_route_mode(proxy::GatewayRouteMode::SystemPassThroughSpec {
        spec: proxy::SystemProxySpec::Proxy {
            proxy: proxy::UpstreamProxy::socks5("127.0.0.1", closed_port),
            bypass: Vec::new(),
        },
    });

    let mut cli2 = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli2.write_all(
        format!("CONNECT 127.0.0.1:{echo_port} HTTP/1.1\r\nHost: 127.0.0.1:{echo_port}\r\n\r\n")
            .as_bytes(),
    )
    .await
    .unwrap();
    let mut resp2 = [0u8; 128];
    let n2 = cli2.read(&mut resp2).await.unwrap();
    assert!(
        std::str::from_utf8(&resp2[..n2])
            .unwrap()
            .contains("502 Bad Gateway"),
        "expected 502 Bad Gateway when configured proxy is unreachable, got: {}",
        String::from_utf8_lossy(&resp2[..n2])
    );
    assert!(
        !direct_hit.load(std::sync::atomic::Ordering::SeqCst),
        "gateway MUST NOT bypass unreachable configured proxy to direct TCP!"
    );

    server.stop();
}

#[tokio::test]
async fn test_parse_jni_route_mode_and_status_payload() {
    let _serial = global_test_lock().lock().await;
    assert_eq!(
        parse_jni_route_mode(0, "", 0).unwrap(),
        proxy::GatewayRouteMode::EchDirect
    );
    assert_eq!(
        parse_jni_route_mode(1, "", 0).unwrap(),
        proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None }
    );
    assert_eq!(
        parse_jni_route_mode(1, "127.0.0.1", 7890).unwrap(),
        proxy::GatewayRouteMode::SystemTlsBridge {
            http_proxy: Some("127.0.0.1:7890".parse().unwrap())
        }
    );
    assert_eq!(
        parse_jni_route_mode(1, "localhost", 10809).unwrap(),
        proxy::GatewayRouteMode::SystemTlsBridge {
            http_proxy: Some("127.0.0.1:10809".parse().unwrap())
        }
    );
    assert_eq!(
        parse_jni_route_mode(1, "[::1]", 7890).unwrap(),
        proxy::GatewayRouteMode::SystemTlsBridge {
            http_proxy: Some("[::1]:7890".parse().unwrap())
        }
    );
    assert!(parse_jni_route_mode(1, "127.0.0.1", 0).is_err());
    assert!(parse_jni_route_mode(1, "proxy.example.com", 8080).is_err());
    assert!(parse_jni_route_mode(99, "", 0).is_err());

    stop_gateway();
    assert!(
        !set_gateway_route_mode(proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None }),
        "set_gateway_route_mode must return false when no gateway is running"
    );

    let (cert_pem, key_pem) = ca::generate_root_ca_pem().unwrap();
    let port = start_gateway_with_mode(
        &cert_pem,
        &key_pem,
        0,
        false,
        proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None },
    )
    .unwrap();
    assert!(port > 0);
    let status_bridge = get_status_json();
    assert!(
        status_bridge.contains("\"routeMode\":\"system_tls_bridge\""),
        "expected system_tls_bridge in status JSON, got: {status_bridge}"
    );
    assert_eq!(
        current_gateway_route_mode(),
        Some(proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None })
    );
    assert!(set_gateway_route_mode(proxy::GatewayRouteMode::EchDirect));
    let status_ech = get_status_json();
    assert!(
        status_ech.contains("\"routeMode\":\"ech_direct\""),
        "expected ech_direct in status JSON, got: {status_ech}"
    );
    stop_gateway();
}

#[tokio::test]
async fn test_doh_rotation_prefers_distinct_prefix16_and_remembers_multiple_degraded_ips() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    let ip_a1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip_a2 = Ipv4Addr::new(104, 18, 11, 118);
    let ip_b1 = Ipv4Addr::new(172, 66, 166, 61);
    let ip_c1 = Ipv4Addr::new(104, 20, 16, 234);

    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(vec![0x00, 0x06, 0xfe, 0x0d, 0x00, 0x02, 0x01, 0x02], vec![ip_a1, ip_a2, ip_b1, ip_c1])
        .await;

    // Rotating off 104.18.10.118 MUST skip same-/16 sibling 104.18.11.118 and jump to 172.66.166.61.
    let next1 = doh.rotate_sticky_ip(ip_a1).await;
    assert_eq!(next1, Some(ip_b1), "rotation must prefer distinct /16 prefix over same-/16 sibling");

    // Rotating again off 172.66.166.61 must remember ip_a1 is STILL degraded and jump to 104.20.16.234.
    let next2 = doh.rotate_sticky_ip(ip_b1).await;
    assert_eq!(next2, Some(ip_c1), "rotation must not bounce back to previously degraded ip_a1");

    // Hedged backup peek for ip_a1 should also prefer a non-degraded distinct-/16 candidate.
    assert_eq!(doh.peek_alternate_sticky_ip(ip_a1).await, Some(ip_c1));

    // Diversity ordering leads with healthy distinct-/16 IPs and pushes all degraded IPs to tail.
    let mut degraded = std::collections::HashMap::new();
    degraded.insert(ip_a1, std::time::Instant::now());
    degraded.insert(ip_b1, std::time::Instant::now());
    let ordered = doh::order_candidates_by_diversity(&[ip_a1, ip_a2, ip_b1, ip_c1], &degraded);
    assert_eq!(&ordered[..2], &[ip_a2, ip_c1]);
    assert!(ordered[2..].contains(&ip_a1) && ordered[2..].contains(&ip_b1));
}

#[tokio::test]
async fn test_establish_tls_ech_rotates_away_on_final_attempt_rst_instead_of_pinning_bad_ip() {
    let _serial = global_test_lock().lock().await;
    net_bind::update_network(0, false);

    // Two TCP listeners that accept and immediately close/reset the connection (simulating TLS RST).
    let rst1 = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let rst1_addr = rst1.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((stream, _)) = rst1.accept().await {
            drop(stream);
        }
    });
    let rst2 = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let rst2_addr = rst2.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((stream, _)) = rst2.accept().await {
            drop(stream);
        }
    });

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let ip2 = Ipv4Addr::new(172, 66, 166, 61);
    let ip3 = Ipv4Addr::new(104, 20, 16, 234);

    let doh = DohResolver::new().unwrap();
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();
    doh.seed_ech_cache_for_test(ech_cfg, vec![ip1, ip2, ip3]).await;

    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip1, rst1_addr);
    ip_map.insert(ip2, rst2_addr);

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &gw_ca_cert,
        ip_map,
        std::time::Duration::from_millis(500),
    )
    .unwrap();

    let mut server = GatewayServer::start(Arc::clone(&gw_ca), Arc::clone(&doh), upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n]).unwrap().contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    cli_tls
        .write_all(b"GET /latest.json HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut buf = Vec::new();
    cli_tls.read_to_end(&mut buf).await.unwrap();
    let resp_text = String::from_utf8_lossy(&buf);
    assert!(
        resp_text.contains("502 Bad Gateway") && resp_text.contains("upstream boringssl connect linux.do:"),
        "expected local 502 boringssl error body, got: {resp_text}"
    );
    // Critical regression check: BOTH attempt 0 (ip1) and attempt 1 (ip2) failed; sticky_ip MUST
    // have rotated away from ip2 onto ip3 instead of staying pinned to failing ip2 forever.
    assert_eq!(
        doh.cached_sticky_ip_sync(),
        Some(ip3),
        "final-attempt TLS RST must rotate sticky_ip off ip2 onto ip3"
    );

    server.stop();
}

#[tokio::test]
async fn test_gateway_restart_and_stop_reset_ech_handshake_count() {
    let _serial = global_test_lock().lock().await;
    stop_gateway();
    assert_eq!(tls_upstream::ech_handshake_count(), 0);
    assert!(!tls_upstream::last_ech_accepted());

    let (cert_pem, key_pem) = ca::generate_root_ca_pem().unwrap();
    let port = start_gateway_with_mode(
        &cert_pem,
        &key_pem,
        0,
        false,
        proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None },
    )
    .unwrap();
    assert!(port > 0);
    let status = get_status_json();
    assert!(
        status.contains("\"echHandshakeCount\":0"),
        "fresh gateway must start with echHandshakeCount=0, got: {status}"
    );
    stop_gateway();
    assert_eq!(tls_upstream::ech_handshake_count(), 0);
    assert!(!tls_upstream::last_ech_accepted());
}

#[tokio::test]
async fn test_local_mitm_gateway_strips_hsts_and_alt_svc_headers() {
    let _serial = global_test_lock().lock().await;
    net_bind::set_test_force_bind_errno(0);
    net_bind::update_network(0, false);

    // 1. Direct unit check on header sanitizer
    let mut hdrs = http::HeaderMap::new();
    hdrs.insert(
        http::header::STRICT_TRANSPORT_SECURITY,
        http::HeaderValue::from_static("max-age=31536000; includeSubDomains; preload"),
    );
    hdrs.insert(
        http::header::ALT_SVC,
        http::HeaderValue::from_static("h3=\":443\"; ma=86400"),
    );
    hdrs.insert("x-custom-keep", http::HeaderValue::from_static("ok"));
    proxy::sanitize_local_mitm_response_headers(&mut hdrs);
    assert!(!hdrs.contains_key(http::header::STRICT_TRANSPORT_SECURITY));
    assert!(!hdrs.contains_key(http::header::ALT_SVC));
    assert_eq!(hdrs.get("x-custom-keep").unwrap(), "ok");

    // 2. End-to-end local MITM gateway check
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();
    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let up_addr = listener.local_addr().unwrap();
    let acc = Arc::clone(&up_acceptor);
    tokio::spawn(async move {
        if let Ok((tcp, _)) = listener.accept().await {
            let ssl = Ssl::new(acc.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            if Pin::new(&mut tls).accept().await.is_err() {
                return;
            }
            let svc = hyper::service::service_fn(|_req: hyper::Request<hyper::body::Incoming>| async move {
                let resp = hyper::Response::builder()
                    .status(200)
                    .header("strict-transport-security", "max-age=31536000; includeSubDomains; preload")
                    .header("alt-svc", "h3=\":443\"; ma=86400")
                    .header("x-custom-keep", "ok")
                    .header("set-cookie", "_t=keep; Path=/; HttpOnly")
                    .body(http_body_util::Full::new(bytes::Bytes::from_static(b"mitm-hsts-stripped")))
                    .unwrap();
                Ok::<_, std::convert::Infallible>(resp)
            });
            let _ = hyper_util::server::conn::auto::Builder::new(hyper_util::rt::TokioExecutor::new())
                .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                .await;
        }
    });

    let ip1 = Ipv4Addr::new(104, 18, 10, 118);
    let doh = DohResolver::new().unwrap();
    doh.seed_ech_cache_for_test(ech_list, vec![ip1]).await;
    let mut ip_map = std::collections::HashMap::new();
    ip_map.insert(ip1, up_addr);
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_for_doh_rotation_test(
        Arc::clone(&doh),
        &up_ca_x509,
        ip_map,
        std::time::Duration::from_secs(4),
    )
    .unwrap();

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let mut server = GatewayServer::start(gw_ca, Arc::clone(&doh), Arc::clone(&upstream))
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut cli_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    cli_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let _ = cli_tcp.read(&mut conn_resp).await.unwrap();

    let mut b = SslConnector::builder(SslMethod::tls_client()).unwrap();
    b.set_verify(SslVerifyMode::PEER);
    let mut s = X509StoreBuilder::new().unwrap();
    s.add_cert(gw_ca_cert).unwrap();
    b.set_verify_cert_store(s.build()).unwrap();
    let _ = b.set_alpn_protos(b"\x08http/1.1");
    let ssl = b.build().configure().unwrap().into_ssl("linux.do").unwrap();
    let mut cli_tls = SslStream::new(ssl, cli_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    cli_tls
        .write_all(b"GET /about HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut raw_resp = Vec::new();
    cli_tls.read_to_end(&mut raw_resp).await.unwrap();
    let text = String::from_utf8_lossy(&raw_resp);
    let lower = text.to_ascii_lowercase();
    assert!(text.contains("200 OK") && text.contains("mitm-hsts-stripped"), "got: {text}");
    assert!(lower.contains("x-custom-keep: ok"), "expected x-custom-keep header, got: {text}");
    assert!(lower.contains("set-cookie: _t=keep"), "expected set-cookie preserved, got: {text}");
    assert!(
        !lower.contains("strict-transport-security"),
        "Strict-Transport-Security must be stripped by local MITM gateway, got: {text}"
    );
    assert!(
        !lower.contains("alt-svc"),
        "Alt-Svc must be stripped by local MITM gateway, got: {text}"
    );

    server.stop();
}

#[test]
fn verify_leaf_der_checked_enforces_bounds_and_mitm_host_for_jni_and_c_abi() {
    let oversized = vec![0x30u8; 65_537];
    assert!(!verify_leaf_der_checked(&[], "linux.do"));
    assert!(!verify_leaf_der_checked(&oversized, "linux.do"));
    assert!(!verify_leaf_der_checked(&[0x30, 0x82, 0x01, 0x00], ""));
    assert!(!verify_leaf_der_checked(&[0x30, 0x82, 0x01, 0x00], "example.com"));

    // Positive + negative MITM host gate check with real gateway-minted leaf DER.
    let (cert_pem, key_pem) = ca::generate_root_ca_pem().unwrap();
    let auth = CaAuthority::from_pem(&cert_pem, &key_pem).unwrap();
    let linux_leaf_der = auth.leaf_for_host("linux.do").unwrap().cert.to_der().unwrap();
    let other_leaf_der = auth.leaf_for_host("example.com").unwrap().cert.to_der().unwrap();
    assert!(linux_leaf_der.len() <= 65_536);
    assert!(proxy::should_mitm_host("linux.do"));
    assert!(proxy::should_mitm_host("cdn.ldstatic.com"));
    assert!(!proxy::should_mitm_host("example.com"));
    assert!(auth.verify_leaf_der(&linux_leaf_der, "linux.do"));
    assert!(auth.verify_leaf_der(&other_leaf_der, "example.com"));
    // Even with a CA-valid cert for example.com, verify_leaf_der_checked must reject non-MITM hosts.
    assert!(!verify_leaf_der_checked(&other_leaf_der, "example.com"));
}

#[test]
fn c_abi_verify_leaf_der_validates_bounds_utf8_and_mitm_host() {
    let host = std::ffi::CString::new("linux.do").unwrap();
    let non_mitm = std::ffi::CString::new("example.com").unwrap();
    let sample = [0x30u8, 0x82, 0x01, 0x00];
    let bad_utf8: [std::os::raw::c_char; 3] = [-1, -2, 0];

    unsafe {
        assert_eq!(lindo_ech_verify_leaf_der(std::ptr::null(), 4, host.as_ptr()), 0);
        assert_eq!(lindo_ech_verify_leaf_der(sample.as_ptr(), 0, host.as_ptr()), 0);
        assert_eq!(lindo_ech_verify_leaf_der(sample.as_ptr(), 65_537, host.as_ptr()), 0);
        assert_eq!(lindo_ech_verify_leaf_der(sample.as_ptr(), sample.len(), std::ptr::null()), 0);
        assert_eq!(lindo_ech_verify_leaf_der(sample.as_ptr(), sample.len(), bad_utf8.as_ptr()), 0);
        assert_eq!(lindo_ech_verify_leaf_der(sample.as_ptr(), sample.len(), non_mitm.as_ptr()), 0);
    }
}

#[test]
fn parse_dns_response_extracts_nxdomain_and_servfail_rcodes() {
    // Minimal 12-byte DNS response header: QR=1, RCODE=3 (NXDOMAIN), QDCOUNT=0, ANCOUNT=0
    let nxdomain_pkt = [0x12, 0x34, 0x81, 0x83, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00];
    let parsed_nx = doh::parse_dns_response(&nxdomain_pkt).expect("valid NXDOMAIN packet");
    assert_eq!(parsed_nx.rcode, 3);
    assert!(parsed_nx.ipv4.is_empty());

    // RCODE=2 (SERVFAIL)
    let servfail_pkt = [0x12, 0x34, 0x81, 0x82, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00];
    let parsed_sf = doh::parse_dns_response(&servfail_pkt).expect("valid SERVFAIL packet");
    assert_eq!(parsed_sf.rcode, 2);
    assert!(parsed_sf.ipv4.is_empty());
}

#[test]
fn challenge_tunnel_aux_shard_failure_never_overwrites_healthy_primary() {
    proxy::clear_challenge_tunnel_for_test();
    let opened = std::time::Instant::now();

    // Primary Turnstile host establishes & exchanges traffic cleanly
    let primary = proxy::begin_challenge_tunnel_for_test("challenges.cloudflare.com", 443);
    proxy::update_challenge_tunnel_for_test(primary, "exchanged");
    assert_eq!(proxy::recent_challenge_tunnel_stage(), Some("exchanged"));

    // Auxiliary shard `brunhild.challenges.cloudflare.com` fails with dns_nxdomain / connect_failed
    let aux = proxy::begin_challenge_tunnel_for_test("brunhild.challenges.cloudflare.com", 443);
    proxy::update_challenge_tunnel_for_test(aux, "dns_nxdomain");
    assert_eq!(proxy::recent_challenge_tunnel_stage(), Some("exchanged"));
    assert_eq!(proxy::challenge_tunnel_since(opened).map(|(_, s)| s), Some("exchanged"));

    let aux2 = proxy::begin_challenge_tunnel_for_test("brunhild.challenges.cloudflare.com", 443);
    proxy::update_challenge_tunnel_for_test(aux2, "connect_failed");
    assert_eq!(proxy::recent_challenge_tunnel_stage(), Some("exchanged"));

    // Clear and test aux-only: dns_nxdomain shard miss must not pose as broken tunnel
    proxy::clear_challenge_tunnel_for_test();
    let aux_only = proxy::begin_challenge_tunnel_for_test("brunhild.challenges.cloudflare.com", 443);
    proxy::update_challenge_tunnel_for_test(aux_only, "dns_nxdomain");
    assert_eq!(proxy::recent_challenge_tunnel_stage(), None);

    // Primary itself failing IS surfaced immediately
    let primary_fail = proxy::begin_challenge_tunnel_for_test("challenges.cloudflare.com", 443);
    proxy::update_challenge_tunnel_for_test(primary_fail, "connect_timeout");
    assert_eq!(proxy::recent_challenge_tunnel_stage(), Some("connect_timeout"));
    proxy::clear_challenge_tunnel_for_test();
}

#[test]
fn test_fakeip_test_net_and_ipv6_ula_rejected_and_enetunreach_vs_rst_classification() {
    // M3: Reject Surge/Loon TEST-NET-2 (`198.51.100.2`), TEST-NET-1/3, and sing-box IPv6 ULA (`fdfe:dcba:9876::2`)
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(198, 51, 100, 2)));
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(192, 0, 2, 1)));
    assert!(!doh::is_valid_public_ipv4(Ipv4Addr::new(203, 0, 113, 5)));
    assert!(doh::is_valid_public_ipv4(Ipv4Addr::new(104, 18, 10, 118)));

    assert!(!doh::is_valid_public_ipv6("fdfe:dcba:9876::2".parse().unwrap()));
    assert!(!doh::is_valid_public_ipv6("fe80::1".parse().unwrap()));
    assert!(!doh::is_valid_public_ipv6("2001:db8::1".parse().unwrap()));
    assert!(!doh::is_valid_public_ipv6("::1".parse().unwrap()));
    assert!(doh::is_valid_public_ipv6("2606:4700:4700::1111".parse().unwrap()));

    // H2: Local offline / no-route errors (ENETUNREACH 101 / EHOSTUNREACH 113/65) must be separated
    // from upstream RST (os error 104) so offline drops never penalize healthy CF sticky IPs.
    assert!(tls_upstream::is_local_no_route_tcp_error(
        "Network unreachable (os error 101)"
    ));
    assert!(tls_upstream::is_local_no_route_tcp_error(
        "No route to host (os error 113)"
    ));
    assert!(!tls_upstream::is_local_no_route_tcp_error(
        "Connection reset by peer (os error 104)"
    ));

    // M6: Fresh-connection H2/H1 reset errors are recognized for edge degradation
    assert!(tls_upstream::is_upstream_reset_error(
        "h2 send: Connection reset by peer (os error 104)"
    ));
    assert!(tls_upstream::is_upstream_reset_error("http1 send: broken pipe"));
    assert!(!tls_upstream::is_upstream_reset_error(
        "Network unreachable (os error 101)"
    ));
}

#[test]
fn test_doh_negative_consensus_protects_ech_from_domestic_stripping_and_prevents_single_nxdomain_poisoning() {
    // AddressHints / Ipv4 (`allow_nodata_abort = true`): 2 negative votes abort blocked overseas upstreams
    assert!(!doh::should_abort_wave_on_negative_consensus(true, 0, 0));
    assert!(!doh::should_abort_wave_on_negative_consensus(true, 1, 0));
    assert!(!doh::should_abort_wave_on_negative_consensus(true, 0, 1));
    assert!(doh::should_abort_wave_on_negative_consensus(true, 2, 0));
    assert!(doh::should_abort_wave_on_negative_consensus(true, 0, 2));
    assert!(doh::should_abort_wave_on_negative_consensus(true, 1, 1));

    // DnsGoal::Ech / QTYPE_HTTPS ECH probe (`allow_nodata_abort = false`):
    // 2 domestic DoH servers stripping `SVC_PARAM_ECH` (`nodata_votes = 2`) MUST NOT abort reachable `1.1.1.1`!
    assert!(!doh::should_abort_wave_on_negative_consensus(false, 0, 2));
    assert!(!doh::should_abort_wave_on_negative_consensus(false, 1, 1));
    assert!(doh::should_abort_wave_on_negative_consensus(false, 2, 0));
}

#[tokio::test]
async fn test_race_fastest_cf_ip_prefers_low_tls_rtt_over_fast_tcp_synack_middlebox() {
    let _serial = global_test_lock().lock().await;
    let (ca_pem, ca_key) = ca::generate_root_ca_pem().unwrap();
    let ca_auth = CaAuthority::from_pem(&ca_pem, &ca_key).unwrap();
    let leaf = ca_auth.leaf_for_host("cloudflare-ech.com").unwrap();

    let mut acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    acc_builder.set_certificate(&leaf.cert).unwrap();
    acc_builder.set_private_key(&leaf.key).unwrap();
    let acceptor = Arc::new(acc_builder.build());

    // Edge A (simulating distant EU `-AMS`/`-FRA` behind local TCP proxy/CGNAT):
    // instant TCP accept (0ms), but slow TLS 1.3 ServerHello (420ms).
    let slow_tls_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let slow_tls_addr = slow_tls_listener.local_addr().unwrap();
    let acc_slow = Arc::clone(&acceptor);
    let slow_task = tokio::spawn(async move {
        if let Ok((tcp, _)) = slow_tls_listener.accept().await {
            tokio::time::sleep(std::time::Duration::from_millis(420)).await;
            let ssl = Ssl::new(acc_slow.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            let _ = Pin::new(&mut tls).accept().await;
        }
    });

    // Edge B (simulating nearby `-HKG`/`-SJC`): slightly later TCP accept (25ms),
    // but fast end-to-end TLS 1.3 handshake (total ~45ms).
    let fast_tls_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let fast_tls_addr = fast_tls_listener.local_addr().unwrap();
    let acc_fast = Arc::clone(&acceptor);
    let fast_task = tokio::spawn(async move {
        if let Ok((tcp, _)) = fast_tls_listener.accept().await {
            tokio::time::sleep(std::time::Duration::from_millis(25)).await;
            let ssl = Ssl::new(acc_fast.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            let _ = Pin::new(&mut tls).accept().await;
        }
    });

    let mut conn_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    conn_builder.set_verify(SslVerifyMode::PEER);
    let mut store = X509StoreBuilder::new().unwrap();
    store
        .add_cert(boring2::x509::X509::from_pem(ca_pem.as_bytes()).unwrap())
        .unwrap();
    conn_builder.set_verify_cert_store(store.build()).unwrap();
    let connector = Arc::new(conn_builder.build());

    let eu_ip = Ipv4Addr::new(172, 67, 150, 25);
    let asia_ip = Ipv4Addr::new(104, 18, 10, 118);
    let winner = doh::race_fastest_cf_ip_with_addrs(
        &connector,
        &[(eu_ip, slow_tls_addr), (asia_ip, fast_tls_addr)],
        "cloudflare-ech.com",
        std::time::Duration::from_millis(1000),
        std::time::Duration::from_millis(1000),
    )
    .await;

    assert_eq!(
        winner,
        Some(asia_ip),
        "verified TLS RTT race must pick low-RTT TLS PoP over shallow TCP SYN-ACK"
    );
    slow_task.abort();
    fast_task.abort();
}

#[tokio::test]
async fn test_rfc9849_zero_doh_bootstrap_harvests_authenticated_retry_configs() {
    let _serial = global_test_lock().lock().await;
    // Build a real BoringSSL ECH server whose outer public_name certificate is `cloudflare-ech.com`
    // and whose active ECH key (config_id = 7) differs from the client's bootstrap placeholder (config_id = 254).
    let placeholder = doh::build_rfc9849_bootstrap_ech_config_list("cloudflare-ech.com");
    assert!(tls_upstream::is_valid_ech_config_list(&placeholder));

    // SSL_ECH_KEYS_add expects a single ECHConfig (starting with 0xfe0d, stripping u16 list_len).
    let mut server_ech_cfg = placeholder[2..].to_vec();
    server_ech_cfg[4] = 0x07; // active server config_id = 7 != placeholder 0xfe
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    // Derive matching X25519 public key into server_ech_cfg[9..41] via BoringSSL EVP_HPKE_KEY
    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let outer_leaf = up_ca.leaf_for_host("cloudflare-ech.com").unwrap();
    let mut acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    acc_builder.set_certificate(&outer_leaf.cert).unwrap();
    acc_builder.set_private_key(&outer_leaf.key).unwrap();
    let acceptor = Arc::new(acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let mut pub_buf = [0u8; 32];
        let mut pub_len = 0usize;
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_public_key(
                hpke_key,
                pub_buf.as_mut_ptr(),
                &mut pub_len,
                pub_buf.len(),
            ),
            1
        );
        assert_eq!(pub_len, 32);
        server_ech_cfg[9..41].copy_from_slice(&pub_buf);

        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(
                ech_keys,
                1,
                server_ech_cfg.as_ptr(),
                server_ech_cfg.len(),
                hpke_key,
            ),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let srv_addr = listener.local_addr().unwrap();
    let acc_srv = Arc::clone(&acceptor);
    let srv_task = tokio::spawn(async move {
        for _ in 0..2 {
            let Ok((tcp, _)) = listener.accept().await else { break };
            let ssl = Ssl::new(acc_srv.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            let _ = Pin::new(&mut tls).accept().await;
        }
    });

    let mut conn_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    conn_builder.set_verify(SslVerifyMode::PEER);
    let mut store = X509StoreBuilder::new().unwrap();
    store
        .add_cert(boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap())
        .unwrap();
    conn_builder.set_verify_cert_store(store.build()).unwrap();
    let connector = Arc::new(conn_builder.build());

    let edge_ip = Ipv4Addr::new(104, 20, 16, 234);
    let (harvested_ech_list, winner_ip) = doh::bootstrap_ech_via_retry_configs_with_addrs(
        &connector,
        &[(edge_ip, srv_addr)],
        "cloudflare-ech.com",
        "linux.do",
        std::time::Duration::from_secs(2),
        std::time::Duration::from_secs(2),
    )
    .await
    .expect("RFC 9849 retry_configs bootstrap should harvest live server ECHConfigList");

    assert_eq!(winner_ip, edge_ip);
    assert!(tls_upstream::is_valid_ech_config_list(&harvested_ech_list));
    assert_eq!(
        harvested_ech_list[6], 0x07,
        "harvested retry_configs must contain server's active config_id=7"
    );

    // Second handshake using the harvested retry_configs must achieve `ech_accepted() == true`!
    let (tcp2, _) = net_bind::connect_tcp(srv_addr, std::time::Duration::from_secs(2))
        .await
        .unwrap();
    let mut cfg2 = connector.configure().unwrap();
    cfg2.set_ech_config_list(&harvested_ech_list).unwrap();
    // Server cert in this test is `cloudflare-ech.com`; inner host with ECH accepted uses inner cert,
    // so verify with `cloudflare-ech.com` inner host here to confirm ECH decryption succeeded!
    let ssl2 = cfg2.into_ssl("cloudflare-ech.com").unwrap();
    let mut tls2 = SslStream::new(ssl2, tcp2).unwrap();
    Pin::new(&mut tls2).connect().await.unwrap();
    assert!(
        tls2.ssl().ech_accepted(),
        "harvested retry_configs must produce an accepted ECH handshake"
    );
    srv_task.abort();
}

#[test]
fn test_desktop_linux_tls_profile_uses_classic_gnutls_compatible_curves_without_permutation() {
    let (permute, curves) = tls_upstream::desktop_linux_tls_profile();
    assert!(
        !permute,
        "WebKit2GTK / GnuTLS does not permute TLS ClientHello extensions"
    );
    assert_eq!(curves, "X25519:P-256:P-384");
    assert!(!curves.contains("MLKEM"));
    assert!(!curves.contains("P-521"));
}

fn parse_client_hello_extensions_and_groups(record: &[u8]) -> (Vec<u16>, Vec<u16>) {
    assert!(record.len() >= 9, "TLS record too short: {}", record.len());
    assert_eq!(record[0], 0x16, "expected TLS Handshake record (0x16)");
    let rec_len = usize::from(u16::from_be_bytes([record[3], record[4]]));
    assert!(record.len() >= 5 + rec_len, "incomplete TLS record");
    let hs = &record[5..5 + rec_len];
    assert_eq!(hs[0], 0x01, "expected ClientHello (0x01)");
    let hs_len = (usize::from(hs[1]) << 16) | (usize::from(hs[2]) << 8) | usize::from(hs[3]);
    assert!(hs.len() >= 4 + hs_len, "incomplete ClientHello body");
    let body = &hs[4..4 + hs_len];

    // legacy_version (2) + random (32)
    let mut pos = 34;
    let sid_len = usize::from(body[pos]);
    pos += 1 + sid_len;
    let cs_len = usize::from(u16::from_be_bytes([body[pos], body[pos + 1]]));
    pos += 2 + cs_len;
    let comp_len = usize::from(body[pos]);
    pos += 1 + comp_len;
    let ext_total_len = usize::from(u16::from_be_bytes([body[pos], body[pos + 1]]));
    pos += 2;
    let ext_end = pos + ext_total_len;
    assert!(body.len() >= ext_end, "incomplete ClientHello extensions");

    let mut ext_types = Vec::new();
    let mut groups = Vec::new();
    while pos + 4 <= ext_end {
        let ext_type = u16::from_be_bytes([body[pos], body[pos + 1]]);
        let ext_len = usize::from(u16::from_be_bytes([body[pos + 2], body[pos + 3]]));
        pos += 4;
        let ext_data = &body[pos..pos + ext_len];
        pos += ext_len;
        ext_types.push(ext_type);
        if ext_type == 0x000a && ext_data.len() >= 2 {
            let list_len = usize::from(u16::from_be_bytes([ext_data[0], ext_data[1]]));
            let mut gpos = 2;
            while gpos + 2 <= 2 + list_len && gpos + 2 <= ext_data.len() {
                groups.push(u16::from_be_bytes([ext_data[gpos], ext_data[gpos + 1]]));
                gpos += 2;
            }
        }
    }
    (ext_types, groups)
}

async fn capture_chromium_wire_client_hello(major: u32) -> (Vec<u16>, Vec<u16>) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();

    let server_task = tokio::spawn(async move {
        let (mut tcp, _) = listener.accept().await.unwrap();
        let mut buf = Vec::with_capacity(2048);
        let mut hdr = [0u8; 5];
        tcp.read_exact(&mut hdr).await.unwrap();
        let rec_len = usize::from(u16::from_be_bytes([hdr[3], hdr[4]]));
        buf.extend_from_slice(&hdr);
        let mut payload = vec![0u8; rec_len];
        tcp.read_exact(&mut payload).await.unwrap();
        buf.extend_from_slice(&payload);
        drop(tcp);
        buf
    });

    let mut builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    builder.set_grease_enabled(true);
    let _ = builder.set_alpn_protos(b"\x02h2\x08http/1.1");
    tls_upstream::apply_chromium_tls_profile_to_builder(&mut builder, major);
    let connector = builder.build();

    let tcp_cli = tokio::net::TcpStream::connect(addr).await.unwrap();
    let mut cfg = connector.configure().unwrap();
    let _ = cfg.add_application_settings(b"h2");
    cfg.set_alps_use_new_codepoint(tls_upstream::chromium_alps_use_new_codepoint(major));
    cfg.set_enable_ech_grease(true);
    let ssl = cfg.into_ssl("linux.do").unwrap();
    let mut tls_cli = SslStream::new(ssl, tcp_cli).unwrap();
    let _ = Pin::new(&mut tls_cli).connect().await;

    let raw = server_task.await.unwrap();
    parse_client_hello_extensions_and_groups(&raw)
}

#[tokio::test]
async fn test_chromium_client_hello_wire_curves_and_alps_match_major_version() {
    let _serial = global_test_lock().lock().await;
    const GROUP_X25519_MLKEM768: u16 = 0x11ec;
    const GROUP_X25519: u16 = 0x001d;
    const EXT_ALPS_NEW: u16 = 17613; // 0x44cd (Chrome 134+)
    const EXT_ALPS_OLD: u16 = 17513; // 0x4469 (Chrome <= 133)

    // Boot default `0` and modern `134`: ML-KEM768 + new ALPS 17613
    for modern_major in [0u32, 134] {
        let (exts, groups) = capture_chromium_wire_client_hello(modern_major).await;
        assert!(
            groups.contains(&GROUP_X25519_MLKEM768),
            "major={modern_major} must advertise X25519MLKEM768, got groups={groups:x?}"
        );
        assert!(
            exts.contains(&EXT_ALPS_NEW) && !exts.contains(&EXT_ALPS_OLD),
            "major={modern_major} must send ALPS 17613 (0x44cd), got exts={exts:?}"
        );
    }

    // HarmonyOS / legacy WebView `114`: classic X25519 (NO ML-KEM768) + legacy ALPS 17513
    let (exts_114, groups_114) = capture_chromium_wire_client_hello(114).await;
    assert!(
        !groups_114.contains(&GROUP_X25519_MLKEM768) && groups_114.contains(&GROUP_X25519),
        "Chrome 114 must NOT advertise X25519MLKEM768, got groups={groups_114:x?}"
    );
    assert!(
        exts_114.contains(&EXT_ALPS_OLD) && !exts_114.contains(&EXT_ALPS_NEW),
        "Chrome 114 must send legacy ALPS 17513 (0x4469), got exts={exts_114:?}"
    );

    // Chrome `132`: has X25519MLKEM768 (>= 131), but still legacy ALPS 17513 (< 134)
    let (exts_132, groups_132) = capture_chromium_wire_client_hello(132).await;
    assert!(
        groups_132.contains(&GROUP_X25519_MLKEM768),
        "Chrome 132 must advertise X25519MLKEM768, got groups={groups_132:x?}"
    );
    assert!(
        exts_132.contains(&EXT_ALPS_OLD) && !exts_132.contains(&EXT_ALPS_NEW),
        "Chrome 132 must send legacy ALPS 17513 (0x4469), got exts={exts_132:?}"
    );
}

#[tokio::test]
async fn test_upstream_pool_hot_updates_chromium_major_rebuilds_connector_and_clears_h2_pool() {
    let _serial = global_test_lock().lock().await;
    set_browser_major_version(0);
    stop_gateway();

    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();

    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let upstream_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_addr = upstream_listener.local_addr().unwrap();
    let up_accept_count = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let up_accept_count_srv = Arc::clone(&up_accept_count);
    let srv_task = tokio::spawn(async move {
        while let Ok((tcp, _)) = upstream_listener.accept().await {
            let conn_idx =
                up_accept_count_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst) + 1;
            let ssl = Ssl::new(up_acceptor.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            assert!(tls.ssl().ech_accepted());
            let svc = hyper::service::service_fn(
                move |req: hyper::Request<hyper::body::Incoming>| async move {
                    let pq = req.uri().path_and_query().map(|v| v.as_str()).unwrap_or("/");
                    let body = format!("hot-conn{conn_idx}:{pq}");
                    Ok::<_, std::convert::Infallible>(hyper::Response::new(
                        http_body_util::Full::new(bytes::Bytes::from(body)),
                    ))
                },
            );
            tokio::spawn(async move {
                let _ = hyper::server::conn::http2::Builder::new(
                    hyper_util::rt::TokioExecutor::new(),
                )
                .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
                .await;
            });
        }
    });

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: upstream_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();
    assert_eq!(upstream.current_chromium_major(), 0);
    let conn_initial = upstream.connector_arc_for_test();

    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, Arc::clone(&upstream))
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n])
        .unwrap()
        .contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder
        .build()
        .configure()
        .unwrap()
        .into_ssl("linux.do")
        .unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    // 1. First request populates H2 pool under boot default `major = 0`.
    cli_tls
        .write_all(b"GET /step1 HTTP/1.1\r\nHost: linux.do\r\n\r\n")
        .await
        .unwrap();
    let mut buf = Vec::new();
    let mut tmp = [0u8; 512];
    loop {
        let r = cli_tls.read(&mut tmp).await.unwrap();
        assert!(r > 0);
        buf.extend_from_slice(&tmp[..r]);
        if String::from_utf8_lossy(&buf).contains("hot-conn1:/step1") {
            break;
        }
    }
    assert_eq!(up_accept_count.load(std::sync::atomic::Ordering::SeqCst), 1);
    assert_eq!(upstream.pooled_h2_count_for_test(), 1);

    // 2. Hot-update `0 -> 114`: must rebuild SslConnector, update atomic major, and clear h2_pool.
    upstream.set_chromium_major(114);
    assert_eq!(upstream.current_chromium_major(), 114);
    let conn_114 = upstream.connector_arc_for_test();
    assert!(
        !Arc::ptr_eq(&conn_initial, &conn_114),
        "set_chromium_major(0 -> 114) must rebuild and swap SslConnector"
    );
    assert_eq!(
        upstream.pooled_h2_count_for_test(),
        0,
        "set_chromium_major(0 -> 114) must clear stale pooled H2 connections"
    );

    // 3. Subsequent request establishes a fresh upstream TLS+ECH connection (#2) with rebuilt connector.
    cli_tls
        .write_all(b"GET /step2 HTTP/1.1\r\nHost: linux.do\r\nConnection: close\r\n\r\n")
        .await
        .unwrap();
    let mut second_buf = Vec::new();
    cli_tls.read_to_end(&mut second_buf).await.unwrap();
    let second_text = String::from_utf8_lossy(&second_buf);
    assert!(
        second_text.contains("hot-conn2:/step2"),
        "expected fresh connection #2 after set_chromium_major, got: {second_text}"
    );
    assert_eq!(up_accept_count.load(std::sync::atomic::Ordering::SeqCst), 2);
    assert_eq!(upstream.pooled_h2_count_for_test(), 1);

    // 4. Calling set_chromium_major(114) again with the same major is a no-op (keeps connector & H2 pool).
    upstream.set_chromium_major(114);
    assert!(Arc::ptr_eq(&conn_114, &upstream.connector_arc_for_test()));
    assert_eq!(upstream.pooled_h2_count_for_test(), 1);

    server.stop();
    srv_task.abort();

    // 5. Verify global `set_browser_major_version(114)` dynamically updates active `GatewayState.upstream`.
    let _port = start_gateway_with_mode(
        &gw_ca_pem,
        &gw_ca_key,
        0,
        false,
        proxy::GatewayRouteMode::SystemTlsBridge { http_proxy: None },
    )
    .unwrap();
    let gw_conn_before = {
        let guard = gateway_lock().lock();
        let st = guard.as_ref().expect("gateway should be active");
        assert_eq!(st.upstream.current_chromium_major(), 0);
        st.upstream.connector_arc_for_test()
    };
    set_browser_major_version(114);
    assert_eq!(tls_upstream::chromium_major_version(), 114);
    {
        let guard = gateway_lock().lock();
        let st = guard.as_ref().expect("gateway should remain active");
        assert_eq!(st.upstream.current_chromium_major(), 114);
        assert!(
            !Arc::ptr_eq(&gw_conn_before, &st.upstream.connector_arc_for_test()),
            "set_browser_major_version(114) must hot-swap active GatewayState.upstream connector"
        );
    }
    set_browser_major_version(0);
    stop_gateway();
}

#[tokio::test]
async fn test_silent_challenge_sentinel_rewrites_path_and_strips_only_cf_clearance_on_single_request() {
    let _serial = global_test_lock().lock().await;

    // 1. Unit checks: origin-form & H2 full-URI, query preservation, multi-header cookies, empty-cookie removal.
    let mut req1 = http::Request::builder()
        .uri("/__lindo_silent_challenge__")
        .header(
            http::header::COOKIE,
            "_t=tok_1; cf_clearance=old_cf_val; _forum_session=sess_2; __cf_bm=bm_3; _cfuvid=uv_4",
        )
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut req1));
    assert_eq!(req1.uri().to_string(), "/challenge");
    assert_eq!(
        req1.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
        "_t=tok_1; _forum_session=sess_2; __cf_bm=bm_3; _cfuvid=uv_4"
    );

    // H2 full URI with query string + multiple `cookie` header fields + similar cookie names
    let mut req_h2 = http::Request::builder()
        .uri("https://linux.do/__lindo_silent_challenge__?__lindo_probe=1&ts=42")
        .header(http::header::COOKIE, "_t=b64=val==")
        .header(http::header::COOKIE, "cf_clearance=drop_only_this_header")
        .header(
            http::header::COOKIE,
            "my_cf_clearance=keep_a; cf_clearance=drop_b; cf_clearance_v2=keep_c; __cf_bm=bm_ok",
        )
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("LINUX.DO.", &mut req_h2));
    assert_eq!(
        req_h2.uri().to_string(),
        "https://linux.do/challenge?__lindo_probe=1&ts=42"
    );
    let h2_cookies: Vec<&str> = req_h2
        .headers()
        .get_all(http::header::COOKIE)
        .iter()
        .map(|v| v.to_str().unwrap())
        .collect();
    assert_eq!(
        h2_cookies,
        vec![
            "_t=b64=val==",
            "my_cf_clearance=keep_a; cf_clearance_v2=keep_c; __cf_bm=bm_ok"
        ]
    );

    // Removing `cf_clearance` when it is the sole cookie must drop the `Cookie` header completely.
    let mut req_only_cf = http::Request::builder()
        .uri("/__lindo_silent_challenge__?x=1")
        .header(http::header::COOKIE, "cf_clearance=stale_1; cf_clearance=stale_2")
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut req_only_cf));
    assert_eq!(req_only_cf.uri().to_string(), "/challenge?x=1");
    assert!(!req_only_cf.headers().contains_key(http::header::COOKIE));

    // Normal `/challenge`, `/latest.json`, subpath `/__lindo_silent_challenge__/sub`, and non-MITM hosts stay untouched.
    for (host, path) in [
        ("linux.do", "/challenge"),
        ("linux.do", "/latest.json"),
        ("linux.do", "/__lindo_silent_challenge__/sub"),
        ("challenges.cloudflare.com", "/__lindo_silent_challenge__"),
    ] {
        let mut untouched = http::Request::builder()
            .uri(path)
            .header(http::header::COOKIE, "_t=t1; cf_clearance=keep_live")
            .body(())
            .unwrap();
        assert!(!proxy::rewrite_silent_challenge_request(host, &mut untouched));
        assert_eq!(untouched.uri().to_string(), path);
        assert_eq!(
            untouched.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
            "_t=t1; cf_clearance=keep_live"
        );
    }

    // 1b. Armed single-shot strip & continuation protection (prevents 12s infinite challenge loop):
    // - Request 1 (`GET /__lindo_silent_challenge__` with stale `old_cf`) strips `old_cf` once.
    // - Challenge continuation (`POST /__lindo_silent_challenge__` or `?__cf_chl_...`) rewrites path
    //   to `/challenge` WITHOUT stripping `cf_clearance`.
    // - Post-challenge reload (`GET /__lindo_silent_challenge__` carrying freshly minted `fresh_cf`)
    //   rewrites path to `/challenge` AND PRESERVES `fresh_cf`!
    proxy::arm_silent_challenge_strip(vec!["stale_wifi_cf".to_string()]);
    let mut armed_initial = http::Request::builder()
        .uri("/__lindo_silent_challenge__")
        .header(http::header::COOKIE, "_t=t1; cf_clearance=stale_wifi_cf")
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut armed_initial));
    assert_eq!(armed_initial.uri().to_string(), "/challenge");
    assert_eq!(
        armed_initial.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
        "_t=t1"
    );

    let mut post_continuation = http::Request::builder()
        .method(http::Method::POST)
        .uri("/__lindo_silent_challenge__?__cf_chl_f_tk=abc123")
        .header(http::header::COOKIE, "_t=t1; cf_clearance=fresh_5g_cf")
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut post_continuation));
    assert_eq!(post_continuation.uri().to_string(), "/challenge?__cf_chl_f_tk=abc123");
    assert_eq!(
        post_continuation.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
        "_t=t1; cf_clearance=fresh_5g_cf"
    );

    let mut reload_with_fresh = http::Request::builder()
        .uri("/__lindo_silent_challenge__")
        .header(http::header::COOKIE, "_t=t1; cf_clearance=fresh_5g_cf")
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut reload_with_fresh));
    assert_eq!(reload_with_fresh.uri().to_string(), "/challenge");
    assert_eq!(
        reload_with_fresh.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
        "_t=t1; cf_clearance=fresh_5g_cf",
        "Newly minted cf_clearance MUST NEVER be stripped on post-challenge reload"
    );

    // Even if freshly re-armed with `stale_wifi_cf`, a fresh ticket NOT in the armed set is never stripped,
    // and GET with `__cf_chl_tk=` query token is never stripped.
    proxy::arm_silent_challenge_strip(vec!["stale_wifi_cf".to_string()]);
    let mut query_chl_get = http::Request::builder()
        .uri("/__lindo_silent_challenge__?__cf_chl_tk=tok999")
        .header(http::header::COOKIE, "_t=t1; cf_clearance=stale_wifi_cf")
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut query_chl_get));
    assert_eq!(query_chl_get.uri().to_string(), "/challenge?__cf_chl_tk=tok999");
    assert_eq!(
        query_chl_get.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
        "_t=t1; cf_clearance=stale_wifi_cf"
    );
    let mut already_fresh = http::Request::builder()
        .uri("/__lindo_silent_challenge__")
        .header(http::header::COOKIE, "_t=t1; cf_clearance=brand_new_cf")
        .body(())
        .unwrap();
    assert!(proxy::rewrite_silent_challenge_request("linux.do", &mut already_fresh));
    assert_eq!(
        already_fresh.headers().get(http::header::COOKIE).unwrap().to_str().unwrap(),
        "_t=t1; cf_clearance=brand_new_cf"
    );
    proxy::disarm_silent_challenge_strip();

    // 2. End-to-end local MITM gateway -> ECH H2 upstream verification:
    // Request 1 (`/__lindo_silent_challenge__?renew=1`) arrives upstream as `/challenge?renew=1` WITHOUT `cf_clearance`,
    // while Request 2 (`/latest.json`) on the very same session preserves `cf_clearance=live_cf`!
    let ech_cfg = base64::engine::general_purpose::STANDARD
        .decode("/g0AOgAAIAAguy8p4+MFfgQZ1S/F9EEYd2+NthzqT992B5uTYGxaYkgACAABAAEAAQADAAdlY2guY29tAAA=")
        .unwrap();
    let ech_key = base64::engine::general_purpose::STANDARD
        .decode("nx3rjPVWNbMfaatuM+8AnorXKBktqxI3lEvHfD+pH4I=")
        .unwrap();
    let ech_list = base64::engine::general_purpose::STANDARD
        .decode("AD7+DQA6AAAgACC7Lynj4wV+BBnVL8X0QRh3b422HOpP33YHm5NgbFpiSAAIAAEAAQABAAMAB2VjaC5jb20AAA==")
        .unwrap();

    let (up_ca_pem, up_ca_key) = ca::generate_root_ca_pem().unwrap();
    let up_ca = CaAuthority::from_pem(&up_ca_pem, &up_ca_key).unwrap();
    let up_leaf = up_ca.leaf_for_host("linux.do").unwrap();

    let mut up_acc_builder = SslAcceptor::mozilla_intermediate_v5(SslMethod::tls_server()).unwrap();
    up_acc_builder.set_certificate(&up_leaf.cert).unwrap();
    up_acc_builder.set_private_key(&up_leaf.key).unwrap();
    up_acc_builder.set_alpn_select_callback(|_, protos| {
        let mut p = 0usize;
        while p < protos.len() {
            let l = protos[p] as usize;
            p += 1;
            if p + l <= protos.len() && &protos[p..p + l] == b"h2" {
                return Ok(&protos[p..p + l]);
            }
            p += l;
        }
        Err(boring2::ssl::AlpnError::NOACK)
    });
    let up_acceptor = Arc::new(up_acc_builder.build());
    unsafe {
        boring_sys2::init();
        let hpke_key = boring_sys2::EVP_HPKE_KEY_new();
        assert_eq!(
            boring_sys2::EVP_HPKE_KEY_init(
                hpke_key,
                boring_sys2::EVP_hpke_x25519_hkdf_sha256(),
                ech_key.as_ptr(),
                ech_key.len(),
            ),
            1
        );
        let ech_keys = boring_sys2::SSL_ECH_KEYS_new();
        assert_eq!(
            boring_sys2::SSL_ECH_KEYS_add(ech_keys, 1, ech_cfg.as_ptr(), ech_cfg.len(), hpke_key),
            1
        );
        assert_eq!(
            boring_sys2::SSL_CTX_set1_ech_keys(up_acceptor.context().as_ptr() as *mut _, ech_keys),
            1
        );
        boring_sys2::SSL_ECH_KEYS_free(ech_keys);
        boring_sys2::EVP_HPKE_KEY_free(hpke_key);
    }

    let upstream_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let upstream_addr = upstream_listener.local_addr().unwrap();
    let srv_task = tokio::spawn(async move {
        if let Ok((tcp, _)) = upstream_listener.accept().await {
            let ssl = Ssl::new(up_acceptor.context()).unwrap();
            let mut tls = SslStream::new(ssl, tcp).unwrap();
            Pin::new(&mut tls).accept().await.unwrap();
            let svc = hyper::service::service_fn(
                |req: hyper::Request<hyper::body::Incoming>| async move {
                    let pq = req
                        .uri()
                        .path_and_query()
                        .map(|v| v.as_str())
                        .unwrap_or("/")
                        .to_string();
                    let cookies: Vec<String> = req
                        .headers()
                        .get_all(http::header::COOKIE)
                        .iter()
                        .filter_map(|v| v.to_str().ok().map(str::to_string))
                        .collect();
                    let joined = cookies.join(" | ");
                    let body = format!("UPSTREAM pq={pq} cookies=[{joined}]");
                    Ok::<_, std::convert::Infallible>(
                        hyper::Response::builder()
                            .status(200)
                            .header("content-length", body.len().to_string())
                            .body(http_body_util::Full::new(bytes::Bytes::from(body)))
                            .unwrap(),
                    )
                },
            );
            let _ = hyper::server::conn::http2::Builder::new(
                hyper_util::rt::TokioExecutor::new(),
            )
            .serve_connection(hyper_util::rt::TokioIo::new(tls), svc)
            .await;
        }
    });

    let (gw_ca_pem, gw_ca_key) = ca::generate_root_ca_pem().unwrap();
    let gw_ca = CaAuthority::from_pem(&gw_ca_pem, &gw_ca_key).unwrap();
    let gw_ca_cert = boring2::x509::X509::from_pem(gw_ca_pem.as_bytes()).unwrap();
    let doh = DohResolver::new().unwrap();
    let up_ca_x509 = boring2::x509::X509::from_pem(up_ca_pem.as_bytes()).unwrap();
    let upstream = UpstreamPool::new_with_test_override(
        Arc::clone(&doh),
        tls_upstream::TestTargetOverride {
            addr: upstream_addr,
            ech_config_list: ech_list,
            ca_cert: up_ca_x509,
        },
    )
    .unwrap();
    let mut server = GatewayServer::start(Arc::clone(&gw_ca), doh, upstream)
        .await
        .unwrap();
    let proxy_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), server.listen_port);

    let mut client_tcp = tokio::net::TcpStream::connect(proxy_addr).await.unwrap();
    client_tcp
        .write_all(b"CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n")
        .await
        .unwrap();
    let mut conn_resp = [0u8; 64];
    let n = client_tcp.read(&mut conn_resp).await.unwrap();
    assert!(std::str::from_utf8(&conn_resp[..n])
        .unwrap()
        .contains("200 Connection Established"));

    let mut cli_builder = SslConnector::builder(SslMethod::tls_client()).unwrap();
    cli_builder.set_verify(SslVerifyMode::PEER);
    let mut cli_store = X509StoreBuilder::new().unwrap();
    cli_store.add_cert(gw_ca_cert).unwrap();
    cli_builder.set_verify_cert_store(cli_store.build()).unwrap();
    let _ = cli_builder.set_alpn_protos(b"\x08http/1.1");
    let ssl = cli_builder
        .build()
        .configure()
        .unwrap()
        .into_ssl("linux.do")
        .unwrap();
    let mut cli_tls = SslStream::new(ssl, client_tcp).unwrap();
    Pin::new(&mut cli_tls).connect().await.unwrap();

    // Request 1: silent challenge sentinel
    cli_tls
        .write_all(
            b"GET /__lindo_silent_challenge__?renew=1 HTTP/1.1\r\n\
              Host: linux.do\r\n\
              Cookie: _t=live_t; cf_clearance=live_cf; _forum_session=live_fs; __cf_bm=live_bm; _cfuvid=live_uv\r\n\r\n",
        )
        .await
        .unwrap();
    let mut r1 = Vec::new();
    let mut tmp = [0u8; 512];
    let expected_r1 =
        "UPSTREAM pq=/challenge?renew=1 cookies=[_t=live_t; _forum_session=live_fs; __cf_bm=live_bm; _cfuvid=live_uv]";
    loop {
        let n = cli_tls.read(&mut tmp).await.unwrap();
        assert!(n > 0);
        r1.extend_from_slice(&tmp[..n]);
        if String::from_utf8_lossy(&r1).contains(expected_r1) {
            break;
        }
    }
    assert!(
        !String::from_utf8_lossy(&r1).contains("cf_clearance"),
        "cf_clearance must be stripped from silent challenge wire request: {}",
        String::from_utf8_lossy(&r1)
    );

    // Request 2: normal forum request on the same connection keeps `cf_clearance=live_cf` intact!
    cli_tls
        .write_all(
            b"GET /latest.json HTTP/1.1\r\n\
              Host: linux.do\r\n\
              Cookie: _t=live_t; cf_clearance=live_cf; _forum_session=live_fs\r\n\
              Connection: close\r\n\r\n",
        )
        .await
        .unwrap();
    let mut r2 = Vec::new();
    cli_tls.read_to_end(&mut r2).await.unwrap();
    let r2_text = String::from_utf8_lossy(&r2);
    assert!(
        r2_text.contains(
            "UPSTREAM pq=/latest.json cookies=[_t=live_t; cf_clearance=live_cf; _forum_session=live_fs]"
        ),
        "subsequent normal request must preserve live cf_clearance, got: {r2_text}"
    );

    server.stop();
    srv_task.abort();
}
