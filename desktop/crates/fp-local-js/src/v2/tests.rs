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
                body_base64: None,
                headers: Default::default(),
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

struct ParallelFake {
    seen: std::sync::Mutex<Vec<usize>>,
}

impl V2HttpTransport for ParallelFake {
    fn send<'a>(
        &'a self,
        _: &'a str,
        _: &'a Value,
        index: usize,
        _: V2HttpRequest,
        _: Duration,
    ) -> V2HttpFuture<'a> {
        self.seen.lock().unwrap().push(index);
        Box::pin(async move {
            if index == 0 {
                tokio::time::sleep(Duration::from_millis(60)).await;
            } else {
                tokio::time::sleep(Duration::from_millis(5)).await;
            }
            Ok(V2HttpResponse {
                status: 200,
                body: format!("r{index}"),
                body_base64: None,
                headers: Default::default(),
            })
        })
    }
}

#[tokio::test]
async fn parallel_step_runs_concurrently_preserves_order_and_advertises_capability() {
    let fake = Arc::new(ParallelFake {
        seen: std::sync::Mutex::new(Vec::new()),
    });
    let start = r#"
        if (args.__parallel !== true) throw 'missing parallel capability';
        return {type:'parallel', requests:[
            {method:'GET', url:'https://hongguo-fixture.invalid/a'},
            {method:'GET', url:'https://hongguo-fixture.invalid/b'},
            {method:'GET', url:'https://hongguo-fixture.invalid/c'}
        ], state:{id:'parallel'}};
    "#;
    let resume = r#"
        if (!response.responses || response.responses.length !== 3) throw 'bad responses';
        if (response.responses[0].body !== 'r0' || response.responses[1].body !== 'r1' ||
            response.responses[2].body !== 'r2') throw 'reordered responses';
        return {type:'result', data:{id:state.id, title:response.responses.map(function(r){return r.body;}).join(',')}};
    "#;
    let source = LocalV2Source::load_source(
        &plugin(start, resume),
        V2HttpPolicy::new(
            HONGGUO_FIXTURE_PLUGIN,
            &[HONGGUO_FIXTURE_ORIGIN, "https://hongguo-fixture.invalid"],
        )
        .unwrap(),
        fake.clone(),
    )
    .await
    .unwrap();
    let started = Instant::now();
    let result = source
        .run("search", json!({"q": "parallel"}))
        .await
        .unwrap();
    assert_eq!(result["title"], "r0,r1,r2");
    assert!(
        started.elapsed() < Duration::from_millis(140),
        "parallel requests ran sequentially: {:?}",
        started.elapsed()
    );
    let mut seen = fake.seen.lock().unwrap().clone();
    seen.sort_unstable();
    assert_eq!(seen, vec![0, 1, 2]);
}

#[tokio::test]
async fn parallel_step_degrades_transport_failure_and_rejects_bad_batches() {
    struct FailOne;
    impl V2HttpTransport for FailOne {
        fn send<'a>(
            &'a self,
            _: &'a str,
            _: &'a Value,
            index: usize,
            request: V2HttpRequest,
            _: Duration,
        ) -> V2HttpFuture<'a> {
            Box::pin(async move {
                if request.url().path() == "/fail" {
                    Err(V2Error::host("network down"))
                } else {
                    Ok(V2HttpResponse {
                        status: 200,
                        body: format!("ok{index}"),
                        body_base64: None,
                        headers: Default::default(),
                    })
                }
            })
        }
    }
    let resume = r#"
        if (response.responses[0].status !== 200 || response.responses[0].body !== 'ok0' ||
            response.responses[1].status !== 0 || response.responses[1].body !== '') throw 'bad degradation';
        return {type:'result', data:{id:'degraded', title:'ok'}};
    "#;
    let source = LocalV2Source::load_source(
        &plugin(
            r#"
            if (args.__parallel !== true) throw 'missing parallel capability';
            return {type:'parallel', requests:[
                {method:'GET', url:'https://hongguo-fixture.invalid/ok'},
                {method:'GET', url:'https://hongguo-fixture.invalid/fail'}
            ], state:{}};
        "#,
            resume,
        ),
        V2HttpPolicy::new(
            HONGGUO_FIXTURE_PLUGIN,
            &[HONGGUO_FIXTURE_ORIGIN, "https://hongguo-fixture.invalid"],
        )
        .unwrap(),
        Arc::new(FailOne),
    )
    .await
    .unwrap();
    assert_eq!(
        source.run("search", json!({"q": "x"})).await.unwrap()["title"],
        "ok"
    );

    let nine = (0..9)
        .map(|i| format!("{{method:'GET', url:'https://hongguo-fixture.invalid/{i}'}}"))
        .collect::<Vec<_>>()
        .join(",");
    let bad_start = format!("return {{type:'parallel', requests:[{nine}], state:{{}}}};");
    let bad = LocalV2Source::load_source(
        &plugin(&bad_start, "throw 'must not resume';"),
        policy(),
        Arc::new(Fake::default()),
    )
    .await
    .unwrap();
    let error = bad.run("search", json!({"q": "x"})).await.unwrap_err();
    assert!(error.to_string().contains("out of range"), "{error}");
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

#[tokio::test]
async fn category_passes_arbitrary_filter_groups_and_meta_scene() {
    let script = r#"
var __FP_SOURCE_V2 = {
  manifest: {id: 'hongguo-v2-pilot', name: 'Test', protocol: '2',
             capabilities: ['category','category_meta']},
  start: function(operation, args) {
    if (operation === 'category') {
      var p = args.params || {};
      if (p.content_type !== 'comic_series' ||
          p.update_status !== 'finished' ||
          p.category_dim_art_style !== 'guofeng' ||
          p.category_dim_theme !== '都市' ||
          p.theme !== '都市') {
        throw new Error('missing category params: ' + JSON.stringify(args));
      }
      return {type: 'result', data: {items: [{id: 'a', title: 't', cover: ''}], has_more: false, total: 1}};
    }
    if (operation === 'category_meta') {
      var p = args.params || {};
      if (args.tag !== '短剧' || args.genre !== 'comic_series' ||
          args.content_type !== 'comic_series' || args.scene !== 'comic_series' ||
          args.req_scene !== 'comic_series' || p.update_status !== 'finished') {
        throw new Error('missing category meta args: ' + JSON.stringify(args));
      }
      return {type: 'result', data: {groups: [
        {key: 'content_type', title: '类型', options: []},
        {key: 'update_status', title: '状态', options: []},
        {key: 'category_dim_art_style', title: '画风', options: []}
      ]}};
    }
    throw new Error('unexpected operation ' + operation);
  },
  resume: function() { throw new Error('no HTTP call expected'); }
};
"#;
    let source = LocalV2Source::load_source(script, policy(), Arc::new(Fake::default()))
        .await
        .unwrap();
    let filters = BTreeMap::from([
        ("genre".to_string(), "comic_series".to_string()),
        ("content_type".to_string(), "comic_series".to_string()),
        ("update_status".to_string(), "finished".to_string()),
        ("category_dim_art_style".to_string(), "guofeng".to_string()),
        ("category_dim_theme".to_string(), "都市".to_string()),
    ]);
    let page = source.category("短剧", &filters, "", 20).await.unwrap();
    assert_eq!(page.items.len(), 1);
    let groups = source.category_meta("短剧", &filters).await.unwrap();
    assert_eq!(
        groups
            .iter()
            .map(|group| group.key.as_str())
            .collect::<Vec<_>>(),
        ["content_type", "update_status", "category_dim_art_style"]
    );

    // AI剧 uses a different scene and asks for its own panel.
    let ai = BTreeMap::from([
        ("content_type".to_string(), "ai_series".to_string()),
        ("genre".to_string(), "ai_series".to_string()),
    ]);
    assert!(source.category_meta("短剧", &ai).await.is_err());
}

#[test]
fn json_argument_escapes_once_and_round_trips() {
    let raw = r#"{"text":"a\"b\n[1]"} "#;
    let arg = json_argument(raw);
    assert!(arg.starts_with("JSON.parse(\""));
    assert!(arg.ends_with("\")"));
    let inner = &arg["JSON.parse(".len()..arg.len() - 1];
    let decoded: String = serde_json::from_str(inner).unwrap();
    assert_eq!(decoded, raw);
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
