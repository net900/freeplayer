//! Wire-level tests for the gateway client: envelope handling, error mapping,
//! headers, credentials, endpoint templates and base-path resolution.

use std::collections::BTreeMap;

use fp_protocol::{GatewayClient, GatewayError, PlayRequest};
use httpmock::prelude::*;
use serde_json::json;

fn client(server: &MockServer, base_suffix: &str) -> GatewayClient {
    GatewayClient::new(format!("{}{base_suffix}", server.base_url()), "test-client").unwrap()
}

#[tokio::test]
async fn unwraps_envelope_and_absolutizes_image_paths() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET).path("/v1/meta");
        then.status(200).json_body(json!({
            "code": 0,
            "message": "",
            "data": {
                "name": "x",
                "items": [
                    {"cover": "/v1/hg/c.jpg", "avatar": "/v1/hg/a.jpg"},
                    {"cover": "https://cdn.example/x.jpg"},
                    {"cover": "/elsewhere/x.jpg"}
                ]
            }
        }));
    });

    let data = client(&server, "").meta().await.unwrap();
    let items = data["items"].as_array().unwrap();
    assert_eq!(
        items[0]["cover"],
        format!("{}/v1/hg/c.jpg", server.base_url())
    );
    assert_eq!(
        items[0]["avatar"],
        format!("{}/v1/hg/a.jpg", server.base_url())
    );
    assert_eq!(items[1]["cover"], "https://cdn.example/x.jpg");
    assert_eq!(items[2]["cover"], "/elsewhere/x.jpg");
    mock.assert();
}

#[tokio::test]
async fn sends_identity_headers() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET)
            .path("/v1/meta")
            .header("x-client-id", "test-client")
            .header("x-source-protocol", "1")
            .header("accept", "application/json");
        then.status(200)
            .json_body(json!({"code": 0, "data": {"ok": true}}));
    });

    client(&server, "").meta().await.unwrap();
    mock.assert();
}

#[tokio::test]
async fn protocol_error_keeps_code_message_and_trace() {
    let server = MockServer::start();
    server.mock(|when, then| {
        when.method(GET).path("/v1/meta");
        then.status(200)
            .json_body(json!({"code": 40100, "message": "请先登录", "trace_id": "t-1"}));
    });

    let error = client(&server, "").meta().await.unwrap_err();
    match error {
        GatewayError::Protocol(error) => {
            assert_eq!(error.code, 40100);
            assert_eq!(error.message, "请先登录");
            assert_eq!(error.trace_id, "t-1");
        }
        other => panic!("expected a protocol error, got {other:?}"),
    }
}

#[tokio::test]
async fn http_status_maps_to_a_protocol_code() {
    let server = MockServer::start();
    server.mock(|when, then| {
        when.method(GET).path("/v1/meta");
        then.status(404)
            .json_body(json!({"code": 0, "message": ""}));
    });

    let error = client(&server, "").meta().await.unwrap_err();
    match error {
        GatewayError::Protocol(error) => {
            assert_eq!(error.code, 40400);
            assert_eq!(error.message, "地址返回 HTTP 404");
        }
        other => panic!("expected a protocol error, got {other:?}"),
    }
}

#[tokio::test]
async fn an_html_error_page_is_not_an_empty_payload() {
    let server = MockServer::start();
    server.mock(|when, then| {
        when.method(GET).path("/v1/meta");
        then.status(502).body("<html>bad gateway</html>");
    });

    let error = client(&server, "").meta().await.unwrap_err();
    match error {
        GatewayError::Protocol(error) => {
            assert_eq!(error.code, 50010);
            assert_eq!(error.message, "地址返回 HTTP 502，不是接口数据");
        }
        other => panic!("expected a protocol error, got {other:?}"),
    }
}

#[tokio::test]
async fn empty_200_is_an_error() {
    let server = MockServer::start();
    server.mock(|when, then| {
        when.method(GET).path("/v1/meta");
        then.status(200).body("");
    });

    let error = client(&server, "").meta().await.unwrap_err();
    match error {
        GatewayError::Protocol(error) => assert_eq!(error.message, "地址返回了空响应"),
        other => panic!("expected a protocol error, got {other:?}"),
    }
}

#[tokio::test]
async fn base_path_is_kept_for_relative_routes() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET).path("/app/v1/meta");
        then.status(200)
            .json_body(json!({"code": 0, "data": {"ok": true}}));
    });

    let data = client(&server, "/app").meta().await.unwrap();
    assert_eq!(data["ok"], json!(true));
    mock.assert();
}

#[tokio::test]
async fn a_base_with_a_path_is_itself_the_sources_endpoint() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET).path("/v1/hg/sources_test.php");
        then.status(200).json_body(json!({
            "code": 0,
            "data": {"sources": [{"id": "hg", "name": "红果"}]}
        }));
    });

    let sources = client(&server, "/v1/hg/sources_test.php")
        .sources()
        .await
        .unwrap();
    assert_eq!(sources.len(), 1);
    assert_eq!(sources[0].id, "hg");
    assert_eq!(sources[0].name, "红果");
    mock.assert();
}

#[tokio::test]
async fn manifest_endpoint_templates_rewrite_the_path() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET).path("/alt/hg/item/42");
        then.status(200)
            .json_body(json!({"code": 0, "data": {"id": "42", "title": "t"}}));
    });

    let gateway = client(&server, "");
    let mut routes = BTreeMap::new();
    routes.insert(
        "detail".to_string(),
        "/alt/{sid}/item/{item_id}".to_string(),
    );
    gateway.set_routes("hg", Some(routes));

    let item = gateway.detail("hg", "42").await.unwrap();
    assert_eq!(item.id, "42");
    mock.assert();
}

#[tokio::test]
async fn credentials_are_attached_per_source() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET)
            .path("/v1/hg/feed")
            .header("authorization", "Bearer tok");
        then.status(200)
            .json_body(json!({"code": 0, "data": {"items": []}}));
    });

    let gateway = client(&server, "");
    let mut credentials = BTreeMap::new();
    credentials.insert("token".to_string(), "tok".to_string());
    gateway.set_credentials("hg", credentials);

    gateway.feed("hg", None, None, 20, false).await.unwrap();
    mock.assert();
}

#[tokio::test]
async fn custom_credential_header_and_prefix_are_honoured() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET)
            .path("/v1/hg/feed")
            .header("x-token", "Token tok");
        then.status(200)
            .json_body(json!({"code": 0, "data": {"items": []}}));
    });

    let gateway = client(&server, "");
    let mut credentials = BTreeMap::new();
    credentials.insert("token".to_string(), "tok".to_string());
    credentials.insert("header".to_string(), "x-token".to_string());
    credentials.insert("prefix".to_string(), "Token ".to_string());
    gateway.set_credentials("hg", credentials);

    gateway.feed("hg", None, None, 20, false).await.unwrap();
    mock.assert();
}

#[tokio::test]
async fn play_posts_the_expected_body() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(POST)
            .path("/v1/hg/play")
            .header("content-type", "application/json")
            .json_body(json!({
                "item_id": "i",
                "episode_id": "e",
                "quality": "auto",
                "prefer": {"max_height": 720},
                "transcode": true,
                "preview": true
            }));
        then.status(200).json_body(json!({
            "code": 0,
            "data": {"streams": [{"url": "https://cdn/x.m3u8", "height": 720}]}
        }));
    });

    let request = PlayRequest {
        max_height: 720,
        transcode: true,
        preview: true,
        ..PlayRequest::new("i", "e")
    };
    let plan = client(&server, "").play("hg", &request).await.unwrap();
    assert_eq!(plan.best_stream().unwrap().url, "https://cdn/x.m3u8");
    mock.assert();
}

#[tokio::test]
async fn stats_drop_entries_that_carry_an_error() {
    let server = MockServer::start();
    server.mock(|when, then| {
        when.method(GET).path("/v1/hg/stats");
        then.status(200).json_body(json!({
            "code": 0,
            "data": {"stats": {
                "1": {"episode_cnt": 5},
                "2": {"error": "nope"}
            }}
        }));
    });

    let stats = client(&server, "")
        .stats("hg", &["1", "2"], None)
        .await
        .unwrap();
    assert_eq!(stats.len(), 1);
    assert_eq!(stats["1"].episode_count, 5);
}

#[tokio::test]
async fn category_meta_uses_the_type_query() {
    let server = MockServer::start();
    let mock = server.mock(|when, then| {
        when.method(GET)
            .path("/v1/hg/category/meta")
            .query_param("type", "短剧");
        then.status(200).json_body(json!({
            "code": 0,
            "data": {"groups": [{"key": "tag", "title": "标签", "options": []}]}
        }));
    });

    let groups = client(&server, "")
        .category_meta("hg", Some("短剧"), &BTreeMap::new())
        .await
        .unwrap();
    assert_eq!(groups[0].key, "tag");
    mock.assert();
}

#[tokio::test]
async fn category_forwards_every_selector_group_and_legacy_aliases() {
    let server = MockServer::start();
    let mut filters = BTreeMap::new();
    filters.insert("content_type".to_string(), "comic_series".to_string());
    filters.insert("update_status".to_string(), "finished".to_string());
    filters.insert(
        "category_dim_art_style".to_string(),
        "guofeng,ri漫".to_string(),
    );
    filters.insert("category_dim_theme".to_string(), "都市,sweet".to_string());
    let mock = server.mock(|when, then| {
        when.method(GET)
            .path("/v1/hg/category")
            .query_param("tag", "短剧")
            .query_param("content_type", "comic_series")
            .query_param("update_status", "finished")
            .query_param("category_dim_art_style", "guofeng,ri漫")
            .query_param("category_dim_theme", "都市,sweet")
            .query_param("theme", "都市,sweet")
            .query_param("cursor", "20")
            .query_param("limit", "20");
        then.status(200).json_body(json!({
            "code": 0,
            "data": {"items": [], "next": ""}
        }));
    });

    let page = client(&server, "")
        .category("hg", Some("短剧"), &filters, Some("20"), 20)
        .await
        .unwrap();
    assert!(page.items.is_empty());
    mock.assert();
}

#[tokio::test]
async fn category_meta_carries_genre_content_type_and_scene() {
    let server = MockServer::start();
    let mut filters = BTreeMap::new();
    filters.insert("genre".to_string(), "comic_series".to_string());
    filters.insert("content_type".to_string(), "ai_series".to_string());
    filters.insert("update_status".to_string(), "finished".to_string());
    let mock = server.mock(|when, then| {
        when.method(GET)
            .path("/v1/hg/category/meta")
            .query_param("type", "短剧")
            .query_param("tag", "短剧")
            .query_param("genre", "comic_series")
            .query_param("content_type", "ai_series")
            .query_param("update_status", "finished")
            .query_param("scene", "ai_series");
        then.status(200).json_body(json!({
            "code": 0,
            "data": {"groups": [
                {"key": "content_type", "title": "类型", "options": []},
                {"key": "update_status", "title": "状态", "options": []},
                {"key": "category_dim_art_style", "title": "画风", "options": []}
            ]}
        }));
    });

    let groups = client(&server, "")
        .category_meta("hg", Some("短剧"), &filters)
        .await
        .unwrap();
    assert_eq!(
        groups
            .iter()
            .map(|group| group.key.as_str())
            .collect::<Vec<_>>(),
        ["content_type", "update_status", "category_dim_art_style"]
    );
    mock.assert();
}
