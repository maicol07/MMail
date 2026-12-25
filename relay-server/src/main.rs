use std::{
    collections::{HashMap, HashSet},
    env,
    io::{Read, Write},
    net::{SocketAddr, TcpStream},
    process::ExitCode,
    sync::{Arc, RwLock},
    time::Duration,
};

use axum::{
    Json, Router,
    extract::{
        DefaultBodyLimit, Query, State,
        ws::{Message, WebSocket, WebSocketUpgrade},
    },
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use base64::{Engine as _, engine::general_purpose::STANDARD};
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use subtle::ConstantTimeEq;
use tokio::{net::TcpListener, sync::mpsc};
use tower_http::trace::TraceLayer;
use tracing::{error, info, warn};
use tracing_subscriber::{EnvFilter, fmt};
use uuid::Uuid;

const MAX_BODY_BYTES: usize = 1024 * 1024; // 1 MiB
const CLIENT_QUEUE_CAPACITY: usize = 64;

#[derive(Clone)]
struct AppState {
    relay_token: String,
    gmail_webhook_token: Option<String>,
    clients: Arc<RwLock<HashMap<Uuid, ClientEntry>>>,
}

struct ClientEntry {
    tx: mpsc::Sender<String>,
    subscriptions: HashSet<String>,
    gmail_addresses: HashSet<String>,
}

#[derive(Serialize)]
struct HealthResponse {
    ok: bool,
    clients: usize,
}

#[derive(Deserialize)]
struct GraphQuery {
    #[serde(rename = "validationToken")]
    validation_token: Option<String>,
}

#[derive(Deserialize)]
struct GraphNotificationBatch {
    #[serde(default)]
    value: Vec<GraphNotificationItem>,
}

#[derive(Deserialize)]
struct GraphNotificationItem {
    #[serde(rename = "subscriptionId")]
    subscription_id: Option<String>,
}

#[derive(Deserialize)]
struct GmailQuery {
    token: Option<String>,
}

#[derive(Deserialize)]
struct PubSubPushEnvelope {
    message: Option<PubSubMessage>,
}

#[derive(Deserialize)]
struct PubSubMessage {
    data: Option<String>,
}

#[derive(Deserialize)]
struct GmailPushPayload {
    #[serde(rename = "emailAddress")]
    email_address: Option<String>,
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ClientMessage {
    Register {
        #[serde(default)]
        subscriptions: Vec<String>,
        #[serde(default, rename = "gmailAddresses")]
        gmail_addresses: Vec<String>,
    },
    Ping,
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ServerMessage {
    MailChanged {
        provider: &'static str,
        #[serde(skip_serializing_if = "Option::is_none", rename = "subscriptionId")]
        subscription_id: Option<String>,
        #[serde(skip_serializing_if = "Option::is_none", rename = "emailAddress")]
        email_address: Option<String>,
    },
    Pong,
}

#[tokio::main]
async fn main() -> ExitCode {
    let port: u16 = env::var("PORT")
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(8080);

    // Built-in healthcheck for distroless containers (no curl/wget required).
    if env::args().any(|arg| arg == "--healthcheck") {
        return run_healthcheck(port);
    }

    fmt()
        .with_env_filter(EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")))
        .init();

    // Without a token anyone could register for the change alerts of other users.
    let Some(relay_token) = non_empty_env("RELAY_TOKEN") else {
        error!("RELAY_TOKEN is not set");
        return ExitCode::FAILURE;
    };

    let state = AppState {
        relay_token,
        gmail_webhook_token: non_empty_env("GMAIL_WEBHOOK_TOKEN"),
        clients: Arc::new(RwLock::new(HashMap::new())),
    };

    let app = build_router(state);
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    let listener = match TcpListener::bind(addr).await {
        Ok(l) => l,
        Err(err) => {
            warn!("failed to bind {addr}: {err}");
            return ExitCode::FAILURE;
        }
    };

    info!("MMail push relay listening on http://{addr}");
    if let Err(err) = axum::serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await
    {
        warn!("server error: {err}");
        return ExitCode::FAILURE;
    }
    ExitCode::SUCCESS
}

fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/ws", get(ws_handler))
        .route("/webhooks/graph", post(graph_webhook))
        .route("/webhooks/gmail", post(gmail_webhook))
        .layer(DefaultBodyLimit::max(MAX_BODY_BYTES))
        .layer(TraceLayer::new_for_http())
        .with_state(state)
}

async fn health(State(state): State<AppState>) -> Json<HealthResponse> {
    let count = state.clients.read().map(|c| c.len()).unwrap_or(0);
    Json(HealthResponse {
        ok: true,
        clients: count,
    })
}

async fn ws_handler(
    ws: WebSocketUpgrade,
    headers: HeaderMap,
    State(state): State<AppState>,
) -> Response {
    let provided = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .map(str::trim)
        .unwrap_or("");
    if !constant_time_eq(provided, &state.relay_token) {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    ws.on_upgrade(move |socket| handle_socket(socket, state))
}

async fn handle_socket(socket: WebSocket, state: AppState) {
    let client_id = Uuid::new_v4();
    let (tx, mut rx) = mpsc::channel::<String>(CLIENT_QUEUE_CAPACITY);

    if let Ok(mut clients) = state.clients.write() {
        clients.insert(
            client_id,
            ClientEntry {
                tx: tx.clone(),
                subscriptions: HashSet::new(),
                gmail_addresses: HashSet::new(),
            },
        );
    }

    let (mut sender, mut receiver) = socket.split();

    let write_task = tokio::spawn(async move {
        while let Some(payload) = rx.recv().await {
            if sender.send(Message::Text(payload.into())).await.is_err() {
                break;
            }
        }
    });

    while let Some(Ok(frame)) = receiver.next().await {
        match frame {
            Message::Text(text) => {
                if let Ok(msg) = serde_json::from_str::<ClientMessage>(text.as_str()) {
                    match msg {
                        ClientMessage::Register {
                            subscriptions,
                            gmail_addresses,
                        } => {
                            if let Ok(mut clients) = state.clients.write() {
                                if let Some(entry) = clients.get_mut(&client_id) {
                                    entry.subscriptions = subscriptions
                                        .into_iter()
                                        .filter(|s| !s.is_empty())
                                        .collect();
                                    entry.gmail_addresses = gmail_addresses
                                        .into_iter()
                                        .filter(|s| !s.is_empty())
                                        .map(|s| s.to_lowercase())
                                        .collect();
                                }
                            }
                        }
                        ClientMessage::Ping => {
                            if let Ok(pong) = serde_json::to_string(&ServerMessage::Pong) {
                                let _ = tx.try_send(pong);
                            }
                        }
                    }
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    write_task.abort();
    if let Ok(mut clients) = state.clients.write() {
        clients.remove(&client_id);
    }
}

async fn graph_webhook(
    Query(query): Query<GraphQuery>,
    State(state): State<AppState>,
    body: axum::body::Bytes,
) -> Response {
    if let Some(token) = query.validation_token {
        return (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "text/plain; charset=utf-8")],
            token,
        )
            .into_response();
    }

    let batch: GraphNotificationBatch = match serde_json::from_slice(&body) {
        Ok(parsed) => parsed,
        Err(_) => return StatusCode::BAD_REQUEST.into_response(),
    };

    for item in batch.value {
        if let Some(sub_id) = item.subscription_id.filter(|s| !s.is_empty()) {
            broadcast_graph(&state, &sub_id);
        }
    }
    StatusCode::ACCEPTED.into_response()
}

async fn gmail_webhook(
    Query(query): Query<GmailQuery>,
    State(state): State<AppState>,
    Json(envelope): Json<PubSubPushEnvelope>,
) -> StatusCode {
    if let Some(expected) = state.gmail_webhook_token.as_deref() {
        let provided = query.token.as_deref().unwrap_or("");
        if !constant_time_eq(provided, expected) {
            return StatusCode::FORBIDDEN;
        }
    }

    if let Some(encoded) = envelope.message.and_then(|m| m.data).filter(|s| !s.is_empty()) {
        let Ok(decoded) = STANDARD.decode(encoded) else {
            return StatusCode::BAD_REQUEST;
        };
        let Ok(payload) = serde_json::from_slice::<GmailPushPayload>(&decoded) else {
            return StatusCode::BAD_REQUEST;
        };
        if let Some(email) = payload.email_address.filter(|s| !s.is_empty()) {
            broadcast_gmail(&state, &email);
        }
    }

    StatusCode::NO_CONTENT
}

fn broadcast_graph(state: &AppState, subscription_id: &str) {
    let Ok(payload) = serde_json::to_string(&ServerMessage::MailChanged {
        provider: "outlook",
        subscription_id: Some(subscription_id.to_owned()),
        email_address: None,
    }) else {
        return;
    };
    if let Ok(clients) = state.clients.read() {
        for entry in clients.values() {
            if entry.subscriptions.contains(subscription_id) {
                let _ = entry.tx.try_send(payload.clone());
            }
        }
    }
}

fn broadcast_gmail(state: &AppState, email_address: &str) {
    let normalized = email_address.to_lowercase();
    let Ok(payload) = serde_json::to_string(&ServerMessage::MailChanged {
        provider: "google",
        subscription_id: None,
        email_address: Some(normalized.clone()),
    }) else {
        return;
    };
    if let Ok(clients) = state.clients.read() {
        for entry in clients.values() {
            if entry.gmail_addresses.contains(&normalized) {
                let _ = entry.tx.try_send(payload.clone());
            }
        }
    }
}

fn constant_time_eq(a: &str, b: &str) -> bool {
    a.len() == b.len() && bool::from(a.as_bytes().ct_eq(b.as_bytes()))
}

fn non_empty_env(name: &str) -> Option<String> {
    env::var(name)
        .ok()
        .map(|v| v.trim().to_owned())
        .filter(|v| !v.is_empty())
}

fn run_healthcheck(port: u16) -> ExitCode {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_secs(2)) else {
        return ExitCode::FAILURE;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
    if stream
        .write_all(b"GET /health HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
        .is_err()
    {
        return ExitCode::FAILURE;
    }
    let mut response = [0u8; 64];
    let Ok(read) = stream.read(&mut response) else {
        return ExitCode::FAILURE;
    };
    let head = String::from_utf8_lossy(&response[..read]);
    if head.starts_with("HTTP/1.1 200") || head.starts_with("HTTP/1.0 200") {
        ExitCode::SUCCESS
    } else {
        ExitCode::FAILURE
    }
}

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };

    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut sig) = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
            sig.recv().await;
        }
    };

    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        _ = ctrl_c => {},
        _ = terminate => {},
    }
    info!("shutting down gracefully");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn constant_time_comparison_works() {
        assert!(constant_time_eq("secret-token", "secret-token"));
        assert!(!constant_time_eq("secret-token", "secret-tokeN"));
        assert!(!constant_time_eq("short", "longer"));
    }

    #[test]
    fn client_register_message_deserializes() {
        let raw = r#"{"type":"register","subscriptions":["sub-1"],"gmailAddresses":["Alice@Example.com"]}"#;
        let parsed: ClientMessage = serde_json::from_str(raw).unwrap();
        match parsed {
            ClientMessage::Register {
                subscriptions,
                gmail_addresses,
            } => {
                assert_eq!(subscriptions, vec!["sub-1"]);
                assert_eq!(gmail_addresses, vec!["Alice@Example.com"]);
            }
            ClientMessage::Ping => panic!("expected register"),
        }
    }

    #[test]
    fn server_mail_changed_serializes_cleanly() {
        let msg = ServerMessage::MailChanged {
            provider: "outlook",
            subscription_id: Some("sub-42".into()),
            email_address: None,
        };
        let json = serde_json::to_string(&msg).unwrap();
        assert_eq!(
            json,
            r#"{"type":"mail_changed","provider":"outlook","subscriptionId":"sub-42"}"#
        );
    }
}
