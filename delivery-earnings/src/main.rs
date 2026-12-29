mod auth;
mod camera_sync;
mod db;
mod handlers;
mod mail;
mod models;
mod ocr;
mod webhook;

use std::net::SocketAddr;

use axum::{
    extract::{DefaultBodyLimit, Request},
    http::{Method, StatusCode},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{delete, get, post, put},
    Json, Router,
};
use serde_json::json;

use db::Database;
use webhook::RateLimiter;

async fn csrf_protection_middleware(req: Request, next: Next) -> Response {
    let method = req.method();
    if matches!(
        *method,
        Method::POST | Method::PUT | Method::DELETE | Method::PATCH
    ) {
        let path = req.uri().path();
        if !path.starts_with("/api/webhook/") || path.starts_with("/api/webhook/token") {
            let require_ajax_or_json = path != "/api/auth/approve";
            if let Err(msg) = crate::auth::verify_same_origin(req.headers(), require_ajax_or_json) {
                return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
            }
        }
    }
    next.run(req).await
}

#[tokio::main]
async fn main() {
    let db_path = std::env::var("DATABASE_PATH").unwrap_or_else(|_| "data/earnings.db".to_string());
    let db = Database::open(&db_path).expect("Failed to open SQLite database");
    camera_sync::spawn_weekly_camera_sync(db.clone());
    let webhook_limiter = RateLimiter::new(60, 60);
    let apk_publish_limiter = RateLimiter::new(10, 60);
    let auth_limiter = RateLimiter::new(10, 60);
    let ocr_limiter = RateLimiter::new(20, 60);
    let tile_limiter = RateLimiter::new(120, 60);

    let webhook_routes = Router::new()
        .route("/api/webhook/notify", post(handlers::webhook_notify))
        .route("/api/webhook/fuel", post(handlers::webhook_fuel))
        .route("/api/webhook/screen-sync", post(handlers::webhook_screen_sync))
        .route("/api/webhook/mission", post(handlers::webhook_mission))
        .route("/api/webhook/ride", post(handlers::webhook_ride))
        .route("/api/webhook/cameras", get(handlers::webhook_list_cameras))
        .route("/api/webhook/camera", post(handlers::webhook_create_camera))
        .route("/api/webhook/camera/delete-near", post(handlers::webhook_delete_camera_near))
        .route("/api/webhook/today-summary", get(handlers::webhook_today_summary))
        .route("/api/webhook/dashboard", get(handlers::webhook_dashboard))
        .route("/api/webhook/ride/:id", get(handlers::webhook_get_ride))
        .route("/api/webhook/rides-by-date/:work_date", get(handlers::webhook_get_rides_by_date))
        .route("/api/webhook/earning", post(handlers::webhook_create_earning))
        .route("/api/webhook/fuel-entry", post(handlers::webhook_create_fuel_entry))
        .route("/api/webhook/maintenance", post(handlers::webhook_create_maintenance))
        .route("/api/webhook/activity-logs", post(handlers::webhook_activity_logs))
        .route("/api/webhook/app/info", get(handlers::webhook_app_info))
        .route("/api/webhook/app/download/:target", get(handlers::webhook_app_download))
        .layer(DefaultBodyLimit::max(512 * 1024))
        .with_state((db.clone(), webhook_limiter));

    let apk_publish_routes = Router::new()
        .route("/api/webhook/apk/publish", post(handlers::webhook_publish_apk))
        .layer(DefaultBodyLimit::max(30 * 1024 * 1024))
        .with_state(apk_publish_limiter);

    let auth_rate_limited_routes = Router::new()
        .route("/api/auth/register", post(handlers::auth_register))
        .route("/api/auth/login", post(handlers::auth_login))
        .layer(DefaultBodyLimit::max(16 * 1024))
        .with_state((db.clone(), auth_limiter));

    let ocr_routes = Router::new()
        .route("/api/ocr/scan", post(handlers::ocr_scan))
        .route("/api/fuel/scan", post(handlers::scan_fuel_receipt))
        .layer(DefaultBodyLimit::max(12 * 1024 * 1024))
        .with_state((db.clone(), ocr_limiter));

    let tile_routes = Router::new()
        .route("/api/map-tiles/:z/:x/:y", get(handlers::proxy_map_tile))
        .with_state((db.clone(), tile_limiter));

    let app = Router::new()
        .route("/", get(handlers::serve_index))
        .route("/favicon.ico", get(|| async { axum::http::StatusCode::NO_CONTENT }))
        .route("/styles.css", get(handlers::serve_css))
        .route("/app.js", get(handlers::serve_js))
        .route("/previews/:name", get(handlers::serve_preview_image))
        .route("/api/health", get(handlers::health))
        .route("/api/app/info", get(handlers::get_android_app_info))
        .route("/api/app/download", get(handlers::download_android_apk))
        .route("/api/app/download/local", get(handlers::download_local_android_apk))
        .route("/api/auth/me", get(handlers::auth_me))
        .route("/api/auth/logout", post(handlers::auth_logout))
        .route("/api/auth/sso/login", get(handlers::auth_sso_start))
        .route("/api/auth/sso/callback", get(handlers::auth_sso_callback))
        .route(
            "/api/auth/approve",
            get(handlers::auth_approve_page).post(handlers::auth_approve_submit),
        )
        .route("/api/admin/users", get(handlers::admin_list_users))
        .route(
            "/api/admin/users/:id/status",
            put(handlers::admin_set_user_status),
        )
        .route("/api/summary", get(handlers::get_summary))
        .route(
            "/api/earnings",
            get(handlers::list_earnings).post(handlers::create_earning),
        )
        .route(
            "/api/earnings/batch",
            post(handlers::batch_create_earnings),
        )
        .route(
            "/api/earnings/mission",
            post(handlers::create_manual_mission),
        )
        .route(
            "/api/earnings/:id",
            put(handlers::update_earning).delete(handlers::delete_earning),
        )
        .route("/api/goal", get(handlers::get_goal).put(handlers::set_goal))
        .route("/api/seed", post(handlers::seed_sample))
        .route("/api/clear", post(handlers::clear_all))
        .route("/api/export/csv", get(handlers::export_csv))
        .route("/api/import/csv", post(handlers::import_csv))
        .route("/api/webhook/token", get(handlers::get_webhook_token))
        .route(
            "/api/webhook/token/rotate",
            post(handlers::rotate_webhook_token),
        )
        .route(
            "/api/ocr/config",
            get(handlers::get_ocr_config).put(handlers::set_ocr_config),
        )
        .route(
            "/api/fuel",
            get(handlers::list_fuel_logs).post(handlers::create_fuel_log),
        )
        .route(
            "/api/fuel/settings",
            get(handlers::get_fuel_settings).put(handlers::set_fuel_settings),
        )
        .route(
            "/api/fuel/:id",
            put(handlers::update_fuel_log).delete(handlers::delete_fuel_log),
        )
        .route(
            "/api/maintenance",
            get(handlers::list_maintenance_logs).post(handlers::create_maintenance_log),
        )
        .route(
            "/api/maintenance/:id",
            put(handlers::update_maintenance_log).delete(handlers::delete_maintenance_log),
        )
        .route(
            "/api/tax/settings",
            get(handlers::get_tax_settings).put(handlers::set_tax_settings),
        )
        .route(
            "/api/rides",
            get(handlers::list_ride_sessions).post(handlers::create_ride_session),
        )
        .route("/api/rides/:id", delete(handlers::delete_ride_session))
        .route(
            "/api/cameras",
            get(handlers::list_rear_cameras).post(handlers::create_rear_camera),
        )
        .route("/api/cameras/import", post(handlers::import_rear_cameras))
        .route("/api/cameras/auto-sync", post(handlers::auto_sync_rear_cameras))
        .route("/api/cameras/geocode", get(handlers::geocode_rear_camera))
        .route("/api/cameras/delete-near", post(handlers::delete_rear_camera_near))
        .route("/api/cameras/:id", delete(handlers::delete_rear_camera))
        .route(
            "/api/activity-logs",
            get(handlers::list_activity_logs).post(handlers::create_activity_log),
        )
        .route("/api/activity-logs/export/csv", get(handlers::export_activity_logs_csv))
        .route("/api/activity-logs/:id", delete(handlers::delete_activity_log))
        .with_state(db)
        .merge(webhook_routes)
        .merge(apk_publish_routes)
        .merge(auth_rate_limited_routes)
        .merge(ocr_routes)
        .merge(tile_routes)
        .layer(middleware::from_fn(csrf_protection_middleware));

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(8080);
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    println!("Delivery Earnings Dashboard running at http://{}", addr);

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("Failed to bind port");
    axum::serve(listener, app).await.expect("Server error");
}
