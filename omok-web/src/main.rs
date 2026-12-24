mod ai;
mod board_handlers;
mod board_room;
mod chess;
mod db;
mod handlers;
mod janggi;
mod lobby;
mod room;
mod rules;
mod security;

use std::net::SocketAddr;
use std::time::Duration;

use axum::{
    extract::{DefaultBodyLimit, Request},
    http::{Method, StatusCode},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post, put},
    Json, Router,
};
use serde_json::json;

use board_room::BoardGameHub;
use db::Database;
use handlers::AppState;
use lobby::LobbyHub;
use room::GameHub;
use security::RateLimiter;

async fn csrf_middleware(req: Request, next: Next) -> Response {
    if matches!(
        *req.method(),
        Method::POST | Method::PUT | Method::DELETE | Method::PATCH
    ) {
        if let Err(msg) = security::verify_same_origin(req.headers(), true) {
            return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
        }
    }
    next.run(req).await
}

#[tokio::main]
async fn main() {
    let db_path = std::env::var("DATABASE_PATH").unwrap_or_else(|_| "data/omok.db".to_string());
    let sso_authorize_url = std::env::var("SSO_AUTHORIZE_URL")
        .unwrap_or_else(|_| "https://auth.yhlee.cloud/sso/authorize".to_string());
    let sso_exchange_url = std::env::var("SSO_EXCHANGE_URL")
        .unwrap_or_else(|_| "http://auth-sso:8088/internal/sso/exchange".to_string());
    let sso_redirect_uri = std::env::var("SSO_REDIRECT_URI")
        .unwrap_or_else(|_| "https://omok.yhlee.cloud/api/auth/sso/callback".to_string());
    let sso_client_id = std::env::var("SSO_CLIENT_ID").unwrap_or_else(|_| "omok".to_string());
    let sso_internal_secret = std::env::var("SSO_INTERNAL_SECRET")
        .expect("SSO_INTERNAL_SECRET must be set (min 32 chars)");
    assert!(
        sso_internal_secret.len() >= 32,
        "SSO_INTERNAL_SECRET must be at least 32 characters"
    );

    let db = Database::open(&db_path).expect("Failed to open omok SQLite database");
    let hub = GameHub::new();
    let board_hub = BoardGameHub::new();
    let lobby = LobbyHub::new();
    let http_client = reqwest::Client::builder()
        .timeout(Duration::from_secs(5))
        .build()
        .expect("reqwest client");

    // Background 1s loop for turn timeouts & stale room cleanup (Omok + Janggi + Chess)
    let bg_hub = hub.clone();
    let bg_board_hub = board_hub.clone();
    let bg_db = db.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(1));
        loop {
            interval.tick().await;
            bg_hub.tick(&bg_db);
            bg_board_hub.tick(&bg_db);
        }
    });

    let state = AppState {
        db,
        hub,
        board_hub,
        lobby,
        limiter: RateLimiter::new(60),
        http_client,
        sso_authorize_url,
        sso_exchange_url,
        sso_redirect_uri,
        sso_client_id,
        sso_internal_secret,
    };

    let app = Router::new()
        .route("/", get(handlers::serve_index))
        .route("/janggi", get(board_handlers::serve_janggi))
        .route("/janggi/", get(board_handlers::serve_janggi))
        .route("/chess", get(board_handlers::serve_chess))
        .route("/chess/", get(board_handlers::serve_chess))
        .route("/favicon.ico", get(|| async { StatusCode::NO_CONTENT }))
        .route("/styles.css", get(handlers::serve_css))
        .route("/omok.js", get(handlers::serve_js))
        .route("/board.css", get(board_handlers::serve_board_css))
        .route("/board.js", get(board_handlers::serve_board_js))
        .route("/previews/:name", get(handlers::serve_preview_image))
        .route("/api/health", get(handlers::health))
        .route("/api/auth/me", get(handlers::auth_me))
        .route("/api/auth/sso/start", get(handlers::auth_sso_start))
        .route("/api/auth/sso/callback", get(handlers::auth_sso_callback))
        .route("/api/auth/logout", post(handlers::auth_logout))
        .route("/api/profile/nickname", put(handlers::update_nickname))
        .route("/api/leaderboard", get(handlers::leaderboard))
        .route("/api/ai/start", post(handlers::ai_start))
        .route("/api/ai/move", post(handlers::ai_move))
        .route("/api/ai/undo", post(handlers::ai_undo))
        .route("/api/ai/hint", post(handlers::ai_hint))
        .route("/api/rooms", get(handlers::list_rooms).post(handlers::create_room))
        .route("/api/lobby", get(handlers::lobby_snapshot))
        .route("/ws/lobby", get(handlers::ws_lobby))
        .route("/ws/room/:code", get(handlers::ws_room))
        // Janggi & Chess unified board APIs + WebSocket
        .route("/api/board/:game/me", get(board_handlers::board_me))
        .route("/api/board/:game/leaderboard", get(board_handlers::board_leaderboard))
        .route("/api/board/:game/ai/start", post(board_handlers::board_ai_start))
        .route("/api/board/:game/ai/move", post(board_handlers::board_ai_move))
        .route("/api/board/:game/ai/undo", post(board_handlers::board_ai_undo))
        .route("/api/board/:game/ai/hint", post(board_handlers::board_ai_hint))
        .route(
            "/api/board/:game/rooms",
            get(board_handlers::board_list_rooms).post(board_handlers::board_create_room),
        )
        .route("/ws/board/:game/room/:code", get(board_handlers::ws_board_room))
        .layer(DefaultBodyLimit::max(32 * 1024))
        .layer(middleware::from_fn(csrf_middleware))
        .with_state(state);

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(8087);
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    println!("Korean Omok Web Server running at http://{}", addr);

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("Failed to bind port");
    axum::serve(listener, app).await.expect("Server error");
}
