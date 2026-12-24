mod db;
mod handlers;
mod security;

use std::net::SocketAddr;
use std::path::PathBuf;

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
use security::RateLimiter;

async fn csrf_middleware(req: Request, next: Next) -> Response {
    // Internal back-channel endpoint uses X-SSO-Secret and rejects X-Forwarded-For directly.
    if req.uri().path().starts_with("/internal/") {
        return next.run(req).await;
    }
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
    let db_path = std::env::var("DATABASE_PATH").unwrap_or_else(|_| "data/auth.db".to_string());
    let dovecot_users_path = PathBuf::from(
        std::env::var("DOVECOT_USERS_PATH").unwrap_or_else(|_| "/var/mail/dovecot-users".to_string()),
    );
    let mail_domain = std::env::var("MAIL_DOMAIN").unwrap_or_else(|_| "yhlee.cloud".to_string());
    let admin_users: Vec<String> = std::env::var("ADMIN_USERS")
        .unwrap_or_else(|_| "yhlee,root".to_string())
        .split(',')
        .map(|s| s.trim().to_ascii_lowercase())
        .filter(|s| !s.is_empty())
        .collect();
    let internal_secret = std::env::var("SSO_INTERNAL_SECRET")
        .expect("SSO_INTERNAL_SECRET environment variable must be set (min 32 chars)");
    assert!(
        internal_secret.len() >= 32,
        "SSO_INTERNAL_SECRET must be at least 32 characters"
    );

    let db = Database::open(&db_path).expect("Failed to open auth-sso SQLite database");

    let state = AppState {
        db,
        limiter: RateLimiter::new(60),
        dovecot_users_path,
        mail_domain,
        admin_users,
        internal_secret,
    };

    let app = Router::new()
        .route("/", get(handlers::serve_index))
        .route("/login", get(handlers::serve_index))
        .route("/favicon.ico", get(|| async { StatusCode::NO_CONTENT }))
        .route("/styles.css", get(handlers::serve_css))
        .route("/app.js", get(handlers::serve_js))
        .route("/previews/:name", get(handlers::serve_preview_image))
        .route("/api/health", get(handlers::health))
        .route("/api/me", get(handlers::api_me))
        .route("/api/login", post(handlers::api_login))
        .route("/api/logout", post(handlers::api_logout))
        .route("/sso/authorize", get(handlers::sso_authorize))
        .route("/internal/sso/exchange", post(handlers::internal_sso_exchange))
        .layer(DefaultBodyLimit::max(16 * 1024))
        .layer(middleware::from_fn(csrf_middleware))
        .with_state(state);

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(8088);
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    println!("yhlee.cloud Central SSO IdP running at http://{}", addr);

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("Failed to bind port");
    axum::serve(listener, app).await.expect("Server error");
}
