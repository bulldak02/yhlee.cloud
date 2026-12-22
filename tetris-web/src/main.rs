mod db;
mod engine;
mod handlers;
mod security;

use std::net::SocketAddr;

use axum::{
    extract::{DefaultBodyLimit, Request},
    http::{Method, StatusCode},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post},
    Json, Router,
};
use serde_json::json;

use db::Database;
use handlers::AppState;
use security::{RateLimiter, SessionStore};

async fn csrf_middleware(req: Request, next: Next) -> Response {
    if matches!(
        *req.method(),
        Method::POST | Method::PUT | Method::DELETE | Method::PATCH
    ) {
        if let Err(msg) = security::verify_same_origin(req.headers()) {
            return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
        }
    }
    next.run(req).await
}

#[tokio::main]
async fn main() {
    let db_path = std::env::var("DATABASE_PATH").unwrap_or_else(|_| "data/tetris.db".to_string());
    let db = Database::open(&db_path).expect("Failed to open Tetris SQLite database");

    let state = AppState {
        db,
        sessions: SessionStore::new(2000, 2 * 3600),
        limiter: RateLimiter::new(60),
    };

    let app = Router::new()
        .route("/", get(handlers::serve_index))
        .route("/favicon.ico", get(|| async { StatusCode::NO_CONTENT }))
        .route("/styles.css", get(handlers::serve_css))
        .route("/game.js", get(handlers::serve_js))
        .route("/api/health", get(handlers::health))
        .route("/api/game/start", post(handlers::start_game))
        .route(
            "/api/scores",
            get(handlers::list_scores).post(handlers::submit_score),
        )
        .layer(DefaultBodyLimit::max(128 * 1024))
        .layer(middleware::from_fn(csrf_middleware))
        .with_state(state);

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(8085);
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    println!("Secure Tetris server running at http://{}", addr);

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("Failed to bind port");
    axum::serve(listener, app).await.expect("Server error");
}
