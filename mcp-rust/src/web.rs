use std::{collections::HashMap, sync::Arc};

use axum::{
    Json, Router,
    extract::{Query, Request, State},
    http::{HeaderMap, StatusCode, header},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::get,
};
use rmcp::transport::streamable_http_server::{
    StreamableHttpServerConfig, StreamableHttpService,
    session::{SessionManager, local::LocalSessionManager},
};
use serde::Deserialize;
use serde_json::Value;
use tokio::sync::Mutex;
use tokio_util::sync::CancellationToken;

use crate::{
    bridge::Bridge,
    mcp::{Catalogue, Extensions, FactoryAccess, Mcp},
    monitor::Factory,
};

#[derive(Clone)]
struct Access {
    port: u16,
    sessions: Arc<LocalSessionManager>,
    opening: Arc<Mutex<()>>,
    closing: Arc<Mutex<HashMap<String, CancellationToken>>>,
}

#[derive(Clone)]
pub struct HttpSession(pub CancellationToken);

impl Access {
    async fn track_session(&self, id: String, lifetime: CancellationToken) {
        self.closing
            .lock()
            .await
            .insert(id.clone(), lifetime.clone());
        let sessions = self.sessions.clone();
        let closing = self.closing.clone();
        tokio::spawn(async move {
            lifetime.cancelled().await;
            if closing.lock().await.remove(&id).is_some() {
                let _ = sessions.close_session(&id.into()).await;
            }
        });
    }
}

pub fn router(
    bridge: Bridge,
    catalogue: Arc<Catalogue>,
    extensions: Extensions,
    factory: Factory,
    port: u16,
) -> Router {
    let sessions = Arc::new(LocalSessionManager::default());
    let mcp_factory = factory.clone();
    let hosts = local_hosts(port);
    let mut config = StreamableHttpServerConfig::default();
    config.allowed_hosts = hosts.to_vec();
    config.allowed_origins = hosts.iter().map(|host| format!("http://{host}")).collect();
    let service = StreamableHttpService::new(
        move || {
            Ok(Mcp::new(
                bridge.clone(),
                catalogue.clone(),
                extensions.clone(),
                FactoryAccess::Local(mcp_factory.clone()),
                false,
            ))
        },
        sessions.clone(),
        config,
    );
    Router::new()
        .route(
            "/",
            get(|| async {
                static_asset(
                    "text/html; charset=utf-8",
                    include_str!("../web/index.html"),
                )
            }),
        )
        .route(
            "/style.css",
            get(|| async {
                static_asset("text/css; charset=utf-8", include_str!("../web/style.css"))
            }),
        )
        .route(
            "/app.js",
            get(|| async {
                static_asset(
                    "text/javascript; charset=utf-8",
                    include_str!("../web/app.js"),
                )
            }),
        )
        .route(
            "/favicon.ico",
            get(|| async {
                static_bytes("image/x-icon", include_bytes!("../web/favicon.ico"))
            }),
        )
        .route("/api/overview", get(overview))
        .route("/api/history", get(history))
        .route_service("/mcp", service)
        .with_state(factory)
        .layer(middleware::from_fn_with_state(
            Access {
                port,
                sessions,
                opening: Arc::new(Mutex::new(())),
                closing: Arc::default(),
            },
            local_only,
        ))
}

fn static_asset(content_type: &'static str, content: &'static str) -> impl IntoResponse {
    static_bytes(content_type, content.as_bytes())
}

fn static_bytes(content_type: &'static str, content: &'static [u8]) -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, content_type),
            (header::CACHE_CONTROL, "no-cache"),
            (
                header::CONTENT_SECURITY_POLICY,
                "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'",
            ),
        ],
        content,
    )
}

async fn overview(State(factory): State<Factory>) -> Json<Value> {
    Json(factory.overview().await)
}

#[derive(Deserialize)]
struct History {
    series: Option<String>,
    #[serde(default)]
    since: u64,
    limit: Option<usize>,
}

async fn history(State(factory): State<Factory>, Query(query): Query<History>) -> Json<Value> {
    Json(
        factory
            .history(
                query.series.as_deref(),
                query.since,
                query.limit.unwrap_or(120),
            )
            .await,
    )
}

fn local_hosts(port: u16) -> [String; 3] {
    ["127.0.0.1", "localhost", "[::1]"].map(|host| format!("{host}:{port}"))
}

fn allowed(headers: &HeaderMap, port: u16) -> bool {
    let hosts = local_hosts(port);
    let single = |name| {
        let mut values = headers.get_all(name).iter();
        let value = values.next().and_then(|value| value.to_str().ok());
        (values.next().is_none()).then_some(value).flatten()
    };
    single(header::HOST).is_some_and(|host| {
        hosts
            .iter()
            .any(|allowed| allowed.eq_ignore_ascii_case(host))
    }) && (!headers.contains_key(header::ORIGIN)
        || single(header::ORIGIN).is_some_and(|origin| {
            hosts
                .iter()
                .any(|host| format!("http://{host}").eq_ignore_ascii_case(origin))
        }))
}

async fn local_only(State(access): State<Access>, mut request: Request, next: Next) -> Response {
    if !allowed(request.headers(), access.port) {
        return (
            StatusCode::FORBIDDEN,
            "Forbidden: only local clients may use this server.",
        )
            .into_response();
    }
    let mcp = request.uri().path() == "/mcp";
    let initializing = mcp
        && request.method() == axum::http::Method::POST
        && !request.headers().contains_key("mcp-session-id");
    let mut response = if initializing {
        let _guard = access.opening.lock().await;
        if access.sessions.sessions.read().await.len() >= 32 {
            return (
                StatusCode::SERVICE_UNAVAILABLE,
                "Too many open MCP sessions.",
            )
                .into_response();
        }
        let lifetime = CancellationToken::new();
        request
            .extensions_mut()
            .insert(HttpSession(lifetime.clone()));
        let response = next.run(request).await;
        if let Some(id) = response
            .headers()
            .get("mcp-session-id")
            .and_then(|id| id.to_str().ok())
        {
            access.track_session(id.to_owned(), lifetime).await;
        }
        response
    } else if mcp && request.method() == axum::http::Method::DELETE {
        let id = request
            .headers()
            .get("mcp-session-id")
            .and_then(|id| id.to_str().ok())
            .map(str::to_owned);
        let response = next.run(request).await;
        if response.status().is_success()
            && let Some(id) = id
            && let Some(lifetime) = access.closing.lock().await.remove(&id)
        {
            lifetime.cancel();
        }
        response
    } else {
        next.run(request).await
    };
    response
        .headers_mut()
        .insert(header::X_CONTENT_TYPE_OPTIONS, "nosniff".parse().unwrap());
    if !response.headers().contains_key(header::CACHE_CONTROL) {
        response
            .headers_mut()
            .insert(header::CACHE_CONTROL, "no-store".parse().unwrap());
    }
    response
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[tokio::test]
    async fn ended_peer_reclaims_session_without_delete_or_another_client() {
        let access = Access {
            port: 0,
            sessions: Arc::default(),
            opening: Arc::default(),
            closing: Arc::default(),
        };
        let (id, _transport) = access.sessions.create_session().await.unwrap();
        let lifetime = CancellationToken::new();
        access.track_session(id.to_string(), lifetime.clone()).await;
        assert!(access.sessions.has_session(&id).await.unwrap());
        lifetime.cancel();
        tokio::time::timeout(Duration::from_secs(2), async {
            while access.sessions.has_session(&id).await.unwrap() {
                tokio::task::yield_now().await;
            }
        })
        .await
        .unwrap();
        assert!(access.closing.lock().await.is_empty());
    }
}
