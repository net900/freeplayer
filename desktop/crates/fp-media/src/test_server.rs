//! A tiny range-capable "CDN" for tests: serves one byte buffer over HTTP.

use std::sync::Arc;

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode as AxumStatus};
use axum::response::Response;
use axum::routing::get;
use axum::Router;

#[derive(Clone)]
struct StateData {
    data: Arc<Vec<u8>>,
    ignore_range: bool,
    require_referer: Option<String>,
}

pub(crate) struct TestServer {
    origin: String,
    handle: tokio::task::JoinHandle<()>,
}

impl TestServer {
    pub(crate) async fn start(
        data: Vec<u8>,
        ignore_range: bool,
        require_referer: Option<&str>,
    ) -> Self {
        let state = StateData {
            data: Arc::new(data),
            ignore_range,
            require_referer: require_referer.map(str::to_string),
        };
        let app = Router::new()
            .route("/media.mp4", get(media).head(media))
            .with_state(state);
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = tokio::spawn(async move {
            axum::serve(listener, app).await.unwrap();
        });
        Self {
            origin: format!("http://{addr}"),
            handle,
        }
    }

    pub(crate) fn url(&self) -> String {
        format!("{}/media.mp4", self.origin)
    }

    pub(crate) fn origin(&self) -> &str {
        &self.origin
    }
}

impl Drop for TestServer {
    fn drop(&mut self) {
        self.handle.abort();
    }
}

async fn media(State(state): State<StateData>, method: Method, headers: HeaderMap) -> Response {
    if let Some(expected) = &state.require_referer {
        let got = headers
            .get(header::REFERER)
            .and_then(|value| value.to_str().ok())
            .unwrap_or("");
        if got != expected {
            return response(AxumStatus::FORBIDDEN, Vec::new(), Vec::new());
        }
    }
    if method == Method::HEAD {
        // Hyper derives Content-Length from the body and drops the body
        // itself, which is what a real CDN does for HEAD.
        return response(AxumStatus::OK, Vec::new(), state.data.to_vec());
    }
    let data = &state.data;
    if state.ignore_range {
        return response(AxumStatus::OK, vec![], data.to_vec());
    }
    let range = headers
        .get(header::RANGE)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| parse_range(value, data.len()));
    match range {
        Some((start, end)) => response(
            AxumStatus::PARTIAL_CONTENT,
            vec![(
                header::CONTENT_RANGE,
                format!("bytes {start}-{end}/{}", data.len()),
            )],
            data[start..=end].to_vec(),
        ),
        None => response(AxumStatus::OK, vec![], data.to_vec()),
    }
}

fn response(
    status: AxumStatus,
    headers: Vec<(header::HeaderName, String)>,
    body: Vec<u8>,
) -> Response {
    let mut response = Response::new(Body::from(body));
    *response.status_mut() = status;
    for (name, value) in headers {
        response
            .headers_mut()
            .insert(name, HeaderValue::from_str(&value).unwrap());
    }
    response
}

fn parse_range(value: &str, size: usize) -> Option<(usize, usize)> {
    let spec = value.strip_prefix("bytes=")?.split(',').next()?.trim();
    let (left, right) = spec.split_once('-')?;
    let start: usize = left.trim().parse().ok()?;
    let end = if right.trim().is_empty() {
        size - 1
    } else {
        right.trim().parse::<usize>().ok()?.min(size - 1)
    };
    (start < size && end >= start).then_some((start, end))
}
