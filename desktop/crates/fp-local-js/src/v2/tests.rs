use super::*;
use std::sync::atomic::{AtomicUsize, Ordering};

const PILOT: &str = "https://hongguo-fixture.invalid/test";

fn policy() -> V2HttpPolicy {
    V2HttpPolicy::new(HONGGUO_FIXTURE_PLUGIN, &[HONGGUO_FIXTURE_ORIGIN]).unwrap()
}

fn plugin(start: &str, resume: &str) -> String {
    format!(
        r#"var __FP_SOURCE_V2 = {{
      manifest: {{id: '{HONGGUO_FIXTURE_PLUGIN}', name: 'Test', protocol: '2',
                  capabilities: ['search','detail','episodes']}},
      start: function(operation, args) {{ {start} }},
      resume: function(state, response) {{ {resume} }}
    }};"#
    )
}

fn http_step(request: Value) -> String {
    format!(
        "return {};",
        json!({"type": "http", "request": request, "state": {"id":"synthetic"}})
    )
}

fn get_step() -> String {
    http_step(json!({"method":"GET", "url": PILOT}))
}

struct Fake {
    count: AtomicUsize,
    delay: Duration,
    status: u16,
    body: String,
}

impl Default for Fake {
    fn default() -> Self {
        Self {
            count: AtomicUsize::new(0),
            delay: Duration::ZERO,
            status: 200,
            body: "body".into(),
        }
    }
}

impl V2HttpTransport for Fake {
    fn send<'a>(
        &'a self,
        _: &'a str,
        _: &'a Value,
        index: usize,
        request: V2HttpRequest,
        _: Duration,
    ) -> V2HttpFuture<'a> {
        Box::pin(async move {
            assert_eq!(request.url().as_str(), PILOT);
            assert_eq!(index, self.count.fetch_add(1, Ordering::SeqCst));
            if !self.delay.is_zero() {
                tokio::time::sleep(self.delay).await;
            }
            Ok(V2HttpResponse {
                status: self.status,
                body: self.body.clone(),
            })
        })
    }
}

#[tokio::test]
async fn shared_catalog_fixtures() {
    let Some(dir) = std::env::var_os("FP_SOURCE_V2_FIXTURE_DIR") else {
        eprintln!("set FP_SOURCE_V2_FIXTURE_DIR to validate the shared V2 catalog fixtures");
        return;
    };
    let dir = std::path::PathBuf::from(dir);
    let fixtures =
        Arc::new(V2FixtureTransport::load_file(dir.join("catalog-fixtures.json")).unwrap());
    assert!(!fixtures.cases.is_empty());
    let source =
        LocalV2Source::load_file(dir.join("hongguo-catalog.js"), policy(), fixtures.clone())
            .await
            .unwrap();
    assert_eq!(source.manifest().protocol, "2");
    for case in &fixtures.cases {
        let terminal = match source.run(&case.operation, case.args.clone()).await {
            Ok(data) => json!({"type":"result", "data":data}),
            Err(V2Error::Plugin { code, message }) => {
                json!({"type":"error", "code":code, "message":message})
            }
            Err(error) => panic!("{}: {error}", case.name),
        };
        assert_eq!(terminal, case.expected, "{}", case.name);
    }
    let first_search = fixtures
        .cases
        .iter()
        .find(|case| case.operation == "search" && case.expected["data"]["has_more"] == true)
        .unwrap();
    let page = source
        .search(first_search.args["q"].as_str().unwrap(), "", 3)
        .await
        .unwrap();
    assert_eq!(page.next, "3");
    assert_eq!(page.items.len(), 2);
    let id = &page.items[0].id;
    assert_eq!(id, "7947012345678901234");
    assert_eq!(source.detail(id).await.unwrap().episode_count, 2);
    let episodes = source.episodes(id, "").await.unwrap();
    assert_eq!(episodes.episodes.len(), 2);
    assert_eq!(episodes.episodes[0].id, "7947012345678901111");
    assert_eq!(episodes.episodes[0].duration_sec, 83);
    assert_eq!(episodes.episodes[1].index, 2);
    assert!(!episodes.has_more());
    assert_eq!(
        source.detail("missing/series").await.unwrap_err(),
        V2Error::Plugin {
            code: "not_found".into(),
            message: "item not found".into()
        }
    );
}

#[tokio::test]
async fn resumes_with_json_text_and_preserves_state() {
    let fake = Arc::new(Fake {
        status: 404,
        body: "\" ); throw 'not JS'; //\n中文".into(),
        ..Fake::default()
    });
    let start = format!(
        r#"
        return {{type:'http', request:{{method:'POST', url:'{PILOT}',
          headers:{{'Content-Type':'application/json'}}, body:'{{}}'}},
          state:JSON.parse('{{"__proto__":{{"value":1}},"id":"synthetic"}}')}};
    "#
    );
    let source = LocalV2Source::load_source(
        &plugin(
            &start,
            r#"
        if (response.status !== 404 || !state.hasOwnProperty('__proto__')) throw 'lost state';
        return {type:'result', data:{id:state.id, title:response.body}};
    "#,
        ),
        policy(),
        fake.clone(),
    )
    .await
    .unwrap();
    let item = source.detail("synthetic").await.unwrap();
    assert_eq!(item.id, "synthetic");
    assert_eq!(item.title, fake.body);
    assert_eq!(fake.count.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn blocks_invalid_requests_before_transport() {
    let fake = Arc::new(Fake::default());
    for request in [
        json!({"method":"GET", "url":"http://hongguo-fixture.invalid/test"}),
        json!({"method":"GET", "url":"https://other.hongguo-fixture.invalid/test"}),
        json!({"method":"GET", "url":"https://hongguo-fixture.invalid.evil.invalid/test"}),
        json!({"method":"GET", "url":"https://hongguo-fixture.invalid:444/test"}),
        json!({"method":"GET", "url":"https://user:pass@hongguo-fixture.invalid/test"}),
        json!({"method":"GET", "url":"https://@hongguo-fixture.invalid/test"}),
        json!({"method":"GET", "url":"https://hongguo-fixture.invalid/test#secret"}),
        json!({"method":"PUT", "url":PILOT}),
        json!({"method":"GET", "url":PILOT, "body":"body"}),
        json!({"method":"GET", "url":PILOT, "headers":{"Cookie":"secret"}}),
        json!({"method":"GET", "url":PILOT, "headers":{"Authorization":"secret"}}),
        json!({"method":"GET", "url":PILOT, "headers":{"X-Random":"secret"}}),
        json!({"method":"GET", "url":PILOT, "headers":{"Accept":"text/plain\r\nInjected: x"}}),
        json!({"method":"POST", "url":PILOT, "body":"x".repeat(MAX_REQUEST_BYTES)}),
    ] {
        let source =
            LocalV2Source::load_source(&plugin(&http_step(request), ""), policy(), fake.clone())
                .await
                .unwrap();
        assert!(matches!(
            source.detail("synthetic").await,
            Err(V2Error::Host(_))
        ));
    }
    assert_eq!(fake.count.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn manifest_policy_and_declared_capabilities_are_enforced() {
    let fake = Arc::new(Fake::default());
    let script = plugin(&get_step(), "");
    let unconfigured = V2HttpPolicy::new("other", &[HONGGUO_FIXTURE_ORIGIN]).unwrap();
    assert!(
        LocalV2Source::load_source(&script, unconfigured, fake.clone())
            .await
            .is_err()
    );
    // Play is valid only when the host has also configured media origins.
    for invalid in ["[]", "['search','search']", "['login']", "['play']"] {
        let script = script.replace("['search','detail','episodes']", invalid);
        assert!(LocalV2Source::load_source(&script, policy(), fake.clone())
            .await
            .is_err());
    }
    let search_only = script.replace("['search','detail','episodes']", "['search']");
    let source = LocalV2Source::load_source(&search_only, policy(), fake.clone())
        .await
        .unwrap();
    assert!(source
        .detail("synthetic")
        .await
        .unwrap_err()
        .to_string()
        .contains("does not support detail"));
    assert_eq!(fake.count.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn limits_request_count_status_response_and_reserved_host() {
    let fake = Arc::new(Fake::default());
    let start = get_step();
    let source = LocalV2Source::load_source(&plugin(&start, &start), policy(), fake.clone())
        .await
        .unwrap();
    assert!(source
        .detail("synthetic")
        .await
        .unwrap_err()
        .to_string()
        .contains("request count"));
    assert_eq!(fake.count.load(Ordering::SeqCst), MAX_REQUESTS);

    for (status, body, message) in [
        (302, "".into(), "redirects"),
        (
            200,
            "x".repeat(MAX_RESPONSE_BYTES + 1),
            "response exceeds size limit",
        ),
    ] {
        let fake = Arc::new(Fake {
            status,
            body,
            ..Fake::default()
        });
        let source =
            LocalV2Source::load_source(&plugin(&start, "throw 'must not resume';"), policy(), fake)
                .await
                .unwrap();
        assert!(source
            .detail("synthetic")
            .await
            .unwrap_err()
            .to_string()
            .contains(message));
    }
    let live = Arc::new(V2ReqwestTransport::new().unwrap());
    let source = LocalV2Source::load_source(&plugin(&start, ""), policy(), live)
        .await
        .unwrap();
    assert!(source
        .detail("synthetic")
        .await
        .unwrap_err()
        .to_string()
        .contains("requires fixture transport"));
}

#[tokio::test]
async fn enforces_js_http_and_total_deadlines() {
    let fake = Arc::new(Fake::default());
    let script = plugin("for (;;) {}", "");
    let source = LocalV2Source::load(
        &script,
        policy(),
        fake.clone(),
        Limits {
            js: Duration::from_millis(80),
            ..Limits::default()
        },
    )
    .await
    .unwrap();
    assert!(source.detail("synthetic").await.is_err());
    assert_eq!(fake.count.load(Ordering::SeqCst), 0);

    let never_fast = Arc::new(Fake {
        delay: Duration::from_secs(10),
        ..Fake::default()
    });
    let start = get_step();
    let source = LocalV2Source::load(
        &plugin(&start, ""),
        policy(),
        never_fast,
        Limits {
            request: Duration::from_millis(30),
            ..Limits::default()
        },
    )
    .await
    .unwrap();
    assert!(source
        .detail("synthetic")
        .await
        .unwrap_err()
        .to_string()
        .contains("HTTP request timed out"));

    let repeated = Arc::new(Fake {
        delay: Duration::from_millis(80),
        ..Fake::default()
    });
    let source = LocalV2Source::load(
        &plugin(&start, &start),
        policy(),
        repeated.clone(),
        Limits {
            request: Duration::from_secs(1),
            total: Duration::from_millis(210),
            ..Limits::default()
        },
    )
    .await
    .unwrap();
    assert!(source.detail("synthetic").await.is_err());
    assert!((1..MAX_REQUESTS).contains(&repeated.count.load(Ordering::SeqCst)));
}

#[tokio::test]
async fn rejects_malformed_steps_and_pages() {
    for start in [
        "return null;",
        "return {type:'http',request:{method:'GET',url:'https://hongguo-fixture.invalid/test'},state:[]};",
        "return {type:'result',data:[]};",
        "return {type:'result',data:{items:[],has_more:true}};",
        "return {type:'result',data:{items:[null],has_more:false}};",
        "return {type:'error',code:999,message:'bad code'};",
    ] {
        let fake = Arc::new(Fake::default());
        let source = LocalV2Source::load_source(&plugin(start, ""), policy(), fake.clone()).await.unwrap();
        assert!(matches!(source.search("hello", "", 3).await, Err(V2Error::Host(_))));
        assert_eq!(fake.count.load(Ordering::SeqCst), 0);
    }
}

#[test]
fn metadata_domain_suffix_allows_the_vod_fallback_only() {
    use super::RequestWire;
    use std::collections::BTreeMap;

    let policy = V2HttpPolicy::new("hongguo-v2", &["https://api.example.com"])
        .unwrap()
        .with_metadata_domains(&["snssdk.com"])
        .unwrap();
    let allowed = policy
        .validate(RequestWire {
            method: "GET".into(),
            url: "https://vas-lf-x.snssdk.com/video/fplay/1/x?codec_type=3".into(),
            headers: BTreeMap::new(),
            body: None,
            body_base64: None,
        })
        .is_ok();
    let rejected = policy
        .validate(RequestWire {
            method: "GET".into(),
            url: "https://snssdk.com.evil.com/video/fplay/1/x".into(),
            headers: BTreeMap::new(),
            body: None,
            body_base64: None,
        })
        .is_err();
    assert!(allowed);
    assert!(rejected);
}
