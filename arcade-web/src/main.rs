mod catalog;
mod db;
mod handlers;
mod mail;
mod security;

use std::net::SocketAddr;
use std::path::PathBuf;

use axum::{
    extract::{DefaultBodyLimit, Request},
    http::{Method, StatusCode},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post, put},
    Json, Router,
};
use serde_json::json;

use catalog::{compute_roms_fingerprint, scan_roms_directory};
use db::Database;
use handlers::AppState;
use security::RateLimiter;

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
    let db_path = std::env::var("DATABASE_PATH").unwrap_or_else(|_| "data/arcade.db".to_string());
    let roms_dir = PathBuf::from(std::env::var("ROMS_DIR").unwrap_or_else(|_| "roms".to_string()));
    let media_dir = PathBuf::from(std::env::var("MEDIA_DIR").unwrap_or_else(|_| "media".to_string()));
    let emulatorjs_dir =
        PathBuf::from(std::env::var("EMULATORJS_DIR").unwrap_or_else(|_| "emulatorjs".to_string()));

    let db = Database::open(&db_path).expect("Failed to open Arcade SQLite database");

    // Auto-scan ROMs on startup so newly mounted files appear immediately
    let mut last_fp = compute_roms_fingerprint(&roms_dir);
    let scanned = scan_roms_directory(&roms_dir);
    if let Ok((vis, hid, bios)) = db.sync_scanned_roms(&scanned) {
        println!(
            "Arcade ROM scan complete: {} visible, {} auto-hidden, {} BIOS",
            vis, hid, bios
        );
    }

    // Background watcher: automatically rescans within 15s whenever ROM files are added/removed
    {
        let watch_dir = roms_dir.clone();
        let watch_db = db.clone();
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(std::time::Duration::from_secs(15));
            interval.tick().await; // skip immediate first tick
            loop {
                interval.tick().await;
                let dir_for_fp = watch_dir.clone();
                let Ok(cur_fp) =
                    tokio::task::spawn_blocking(move || compute_roms_fingerprint(&dir_for_fp))
                        .await
                else {
                    continue;
                };
                if cur_fp != last_fp {
                    last_fp = cur_fp;
                    let dir_for_scan = watch_dir.clone();
                    if let Ok(scanned) =
                        tokio::task::spawn_blocking(move || scan_roms_directory(&dir_for_scan))
                            .await
                    {
                        if let Ok((vis, hid, bios)) = watch_db.sync_scanned_roms(&scanned) {
                            println!(
                                "Arcade ROM auto-rescan complete: {} visible, {} auto-hidden, {} BIOS",
                                vis, hid, bios
                            );
                        }
                    }
                }
            }
        });
    }

    let state = AppState {
        db,
        limiter: RateLimiter::new(60),
        roms_dir,
        media_dir,
        emulatorjs_dir,
    };

    let app = Router::new()
        .route("/", get(handlers::serve_index))
        .route("/favicon.ico", get(|| async { StatusCode::NO_CONTENT }))
        .route("/styles.css", get(handlers::serve_css))
        .route("/app.js", get(handlers::serve_js))
        .route("/player", get(handlers::serve_player_html))
        .route("/player.js", get(handlers::serve_player_js))
        .route("/api/health", get(handlers::health))
        .route("/api/auth/me", get(handlers::auth_me))
        .route("/api/auth/sso/login", get(handlers::auth_sso_start))
        .route("/api/auth/sso/callback", get(handlers::auth_sso_callback))
        .route("/api/auth/register", post(handlers::auth_register))
        .route("/api/auth/login", post(handlers::auth_login))
        .route("/api/auth/logout", post(handlers::auth_logout))
        .route("/api/games", get(handlers::list_games))
        .route("/api/games/stats", get(handlers::library_stats))
        .route("/api/games/:id/favorite", post(handlers::toggle_favorite))
        .route("/api/games/:id/played", post(handlers::record_played))
        .route("/api/roms/:id", get(handlers::stream_rom))
        .route("/api/roms/:id/:filename", get(handlers::stream_rom_named))
        .route("/api/bios/:name", get(handlers::stream_bios))
        .route("/api/media/:id/:kind", get(handlers::stream_media))
        .route("/emulatorjs/*path", get(handlers::serve_emulatorjs))
        .route("/api/admin/scan", post(handlers::admin_scan))
        .route("/api/admin/games/:id", put(handlers::admin_update_game))
        .route("/api/admin/users", get(handlers::admin_list_users))
        .route("/api/admin/users/:id/status", put(handlers::admin_set_user_status))
        .layer(DefaultBodyLimit::max(64 * 1024))
        .layer(middleware::from_fn(csrf_middleware))
        .with_state(state);

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(8086);
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    println!("Private Korean Arcade Launcher running at http://{}", addr);

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("Failed to bind port");
    axum::serve(listener, app).await.expect("Server error");
}
