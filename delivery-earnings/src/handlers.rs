use std::sync::atomic::{AtomicUsize, Ordering};

use axum::{
    body::Bytes,
    extract::{Form, Path, Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{AppendHeaders, Html, IntoResponse, Redirect, Response},
    Json,
};
use serde::Deserialize;
use serde_json::json;
use sha2::{Digest, Sha256};

use crate::auth::{
    escape_html, extract_session_token, extract_sso_state_cookie, hash_password, is_https_request,
    is_valid_email, percent_encode_query, sso_state_cookie_header, validate_password_policy,
    verify_password, HOST_SESSION_COOKIE_NAME, SESSION_COOKIE_NAME, SSO_STATE_TTL_SECS,
};
use crate::db::Database;
use crate::models::{
    ActivityLogItemInput, ActivityLogQuery, ActivityLogWebhookRequest, ActivityLogWebhookResponse,
    ApproveQuery, BatchCameraImportRequest, BatchCreateEarningRequest, CameraAutoSyncRequest,
    CameraGeocodeQuery, CreateCameraRequest, CreateEarningRequest, CreateFuelRequest,
    CreateMaintenanceRequest, CreateRideRequest, CsvImportRequest, CsvImportResponse,
    DeleteCameraNearRequest, FuelSettings, FuelWebhookRequest, FuelWebhookResponse, GoalSettings,
    ListQuery, LoginRequest, ManualMissionRequest, MissionWebhookRequest, MissionWebhookResponse,
    OcrScanRequest, Platform, RegisterRequest, ScreenSyncRequest, ScreenSyncResponse, TaxSettings,
    UserPublic, WebhookNotifyRequest, WebhookNotifyResponse, WebhookTokenResponse,
};
use crate::webhook::{
    parse_fuel_webhook_payload, parse_webhook_payload, FuelWebhookOutcome, RateLimiter,
    WebhookParseOutcome,
};

const INDEX_HTML: &str = include_str!("../static/index.html");
const STYLES_CSS: &str = include_str!("../static/styles.css");
const APP_JS: &str = include_str!("../static/app.js");
const PREVIEW_DASHBOARD_PNG: &[u8] = include_bytes!("../static/previews/dashboard.png");
const PREVIEW_ROUTE_MAP_PNG: &[u8] = include_bytes!("../static/previews/route-map.png");
const PREVIEW_OVERLAY_POPUP_PNG: &[u8] = include_bytes!("../static/previews/overlay-popup.png");
const PREVIEW_CAMERA_HUD_PNG: &[u8] = include_bytes!("../static/previews/camera-hud.png");
const PREVIEW_AUTOMATION_PNG: &[u8] = include_bytes!("../static/previews/automation.png");

pub async fn serve_preview_image(Path(name): Path<String>) -> impl IntoResponse {
    let bytes: Option<&'static [u8]> = match name.as_str() {
        "dashboard.png" => Some(PREVIEW_DASHBOARD_PNG),
        "route-map.png" => Some(PREVIEW_ROUTE_MAP_PNG),
        "overlay-popup.png" => Some(PREVIEW_OVERLAY_POPUP_PNG),
        "camera-hud.png" => Some(PREVIEW_CAMERA_HUD_PNG),
        "automation.png" => Some(PREVIEW_AUTOMATION_PNG),
        _ => None,
    };
    match bytes {
        Some(data) => (
            StatusCode::OK,
            [
                (header::CONTENT_TYPE, "image/png"),
                (header::CACHE_CONTROL, "public, max-age=3600"),
                (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
            ],
            data,
        )
            .into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

pub async fn serve_index() -> impl IntoResponse {
    (
        [(header::CACHE_CONTROL, "no-store, must-revalidate")],
        Html(INDEX_HTML),
    )
}

pub async fn serve_css() -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, "text/css; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store, must-revalidate"),
        ],
        STYLES_CSS,
    )
}

pub async fn serve_js() -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, "application/javascript; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store, must-revalidate"),
        ],
        APP_JS,
    )
}

pub async fn health() -> impl IntoResponse {
    Json(json!({ "status": "ok" }))
}

// ---- Auth & Admin Handlers ----

fn require_user(db: &Database, headers: &HeaderMap) -> Result<UserPublic, axum::response::Response> {
    let token = extract_session_token(headers).ok_or_else(|| {
        (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "로그인이 필요합니다." })),
        )
            .into_response()
    })?;
    match db.get_user_by_session(&token) {
        Ok(Some(user)) => Ok(user),
        Ok(None) => Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "세션이 만료되었거나 유효하지 않습니다." })),
        )
            .into_response()),
        Err(err) => Err(internal_error(err)),
    }
}

fn require_admin(db: &Database, headers: &HeaderMap) -> Result<UserPublic, axum::response::Response> {
    let user = require_user(db, headers)?;
    if user.role != "admin" {
        return Err((
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "관리자 권한이 필요합니다." })),
        )
            .into_response());
    }
    Ok(user)
}

fn client_ip_key(headers: &HeaderMap) -> &str {
    headers
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.split(',').next())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("global")
}

fn is_valid_iso_date(raw: &str) -> bool {
    chrono::NaiveDate::parse_from_str(raw.trim(), "%Y-%m-%d").is_ok()
}

fn sanitize_csv_cell(raw: &str) -> String {
    let trimmed = raw.trim_start();
    if trimmed.starts_with('=')
        || trimmed.starts_with('+')
        || trimmed.starts_with('-')
        || trimmed.starts_with('@')
        || raw.starts_with('\t')
        || raw.starts_with('\r')
    {
        format!("'{}", raw)
    } else {
        raw.to_string()
    }
}

fn session_cookie_header(headers: &HeaderMap, token: &str, max_age: i64) -> (header::HeaderName, String) {
    if is_https_request(headers) {
        (
            header::SET_COOKIE,
            format!(
                "{}={}; HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age={}",
                HOST_SESSION_COOKIE_NAME, token, max_age
            ),
        )
    } else {
        (
            header::SET_COOKIE,
            format!(
                "{}={}; HttpOnly; SameSite=Lax; Path=/; Max-Age={}",
                SESSION_COOKIE_NAME, token, max_age
            ),
        )
    }
}

pub async fn auth_me(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    match require_user(&db, &headers) {
        Ok(user) => (StatusCode::OK, Json(json!({ "user": user }))).into_response(),
        Err(resp) => resp,
    }
}

fn validate_full_name(raw: &str) -> Result<String, &'static str> {
    let normalized = raw.split_whitespace().collect::<Vec<_>>().join(" ");
    let char_len = normalized.chars().count();
    if char_len < 2 || char_len > 30 {
        return Err("이름은 2~30자 이내로 입력해 주세요.");
    }
    if normalized
        .chars()
        .any(|c| c.is_control() || c == '<' || c == '>')
    {
        return Err("이름에 사용할 수 없는 문자가 포함되어 있습니다.");
    }
    Ok(normalized)
}

fn validate_and_normalize_phone(raw: &str) -> Result<String, &'static str> {
    let digits: String = raw
        .chars()
        .filter(|c| !matches!(c, ' ' | '-' | '(' | ')' | '.' | '\t'))
        .collect();
    if digits.is_empty() || !digits.bytes().all(|b| b.is_ascii_digit()) || !digits.starts_with('0') {
        return Err("올바른 전화번호를 입력해 주세요. (예: 010-1234-5678)");
    }
    if digits.starts_with("02") {
        return match digits.len() {
            9 => Ok(format!("{}-{}-{}", &digits[..2], &digits[2..5], &digits[5..])),
            10 => Ok(format!("{}-{}-{}", &digits[..2], &digits[2..6], &digits[6..])),
            _ => Err("올바른 서울 지역번호(02) 전화번호를 입력해 주세요."),
        };
    }
    match digits.len() {
        10 => Ok(format!("{}-{}-{}", &digits[..3], &digits[3..6], &digits[6..])),
        11 => Ok(format!("{}-{}-{}", &digits[..3], &digits[3..7], &digits[7..])),
        _ => Err("전화번호는 9~11자리 숫자로 입력해 주세요. (예: 010-1234-5678)"),
    }
}

pub async fn auth_register(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Json(payload): Json<RegisterRequest>,
) -> impl IntoResponse {
    let client_key = client_ip_key(&headers);
    if !limiter.allow(&format!("reg:{}", client_key)) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "가입 요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }
    if db.count_pending_users().unwrap_or(0) >= 100 {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "가입 신청 대기 인원이 너무 많습니다. 관리자에게 문의해 주세요." })),
        )
            .into_response();
    }
    let username = payload.username.trim().to_lowercase();
    let email = payload.email.trim().to_string();

    if username.len() < 3
        || username.len() > 32
        || !username
            .chars()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_' || c == '-')
    {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "아이디는 영문 소문자, 숫자, _, - 로 3~32자여야 합니다." })),
        )
            .into_response();
    }

    if !is_valid_email(&email) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "올바른 이메일 주소를 입력해 주세요." })),
        )
            .into_response();
    }

    let full_name = match validate_full_name(&payload.full_name) {
        Ok(n) => n,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    let phone = match validate_and_normalize_phone(&payload.phone) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    if !payload.privacy_agreed {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "개인정보 수집 및 이용에 동의해 주셔야 회원가입을 진행할 수 있습니다." })),
        )
            .into_response();
    }

    if let Err(msg) = validate_password_policy(&payload.password) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": msg })),
        )
            .into_response();
    }

    let pw_owned = payload.password.clone();
    let password_hash = match tokio::task::spawn_blocking(move || hash_password(&pw_owned)).await {
        Ok(Ok(h)) => h,
        Ok(Err(msg)) => {
            return (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": msg }))).into_response();
        }
        Err(_) => {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "비밀번호 처리 중 오류가 발생했습니다." })),
            )
                .into_response();
        }
    };

    let user_count = db.count_users().unwrap_or(0);
    let is_bootstrap_admin =
        user_count == 0 && (username == "yhlee" || email.eq_ignore_ascii_case("yhlee@yhlee.cloud"));

    let (role, status, approval_token) = if is_bootstrap_admin {
        ("admin", "approved", String::new())
    } else {
        ("user", "pending", crate::webhook::generate_token())
    };
    let webhook_token = crate::webhook::generate_token();

    let created = match db.create_user(
        &username,
        &email,
        &full_name,
        &phone,
        &password_hash,
        role,
        status,
        &approval_token,
        &webhook_token,
    ) {
        Ok(u) => u,
        Err(err) => {
            let msg = err.to_string();
            if msg.contains("UNIQUE") {
                return (
                    StatusCode::CONFLICT,
                    Json(json!({ "error": "이미 사용 중인 아이디입니다." })),
                )
                    .into_response();
            }
            return internal_error(err);
        }
    };

    if is_bootstrap_admin {
        if let Ok(session_tok) = db.create_session(created.id) {
            return (
                StatusCode::CREATED,
                [session_cookie_header(&headers, &session_tok, crate::auth::session_ttl_seconds())],
                Json(json!({
                    "status": "approved",
                    "auto_login": true,
                    "user": created,
                    "message": "관리자 계정이 생성되어 바로 로그인되었습니다."
                })),
            )
                .into_response();
        }
    }

    let mail_result = crate::mail::send_approval_email(
        &created.username,
        &created.email,
        &created.full_name,
        &created.phone,
        &created.privacy_agreed_at,
        &approval_token,
    )
    .await;
    let message = match mail_result {
        Ok(()) => "가입 신청이 완료되었습니다. yhlee@yhlee.cloud 메일 승인 후 로그인할 수 있습니다.".to_string(),
        Err(e) => {
            eprintln!("Approval email send error: {}", e);
            "가입 신청은 접수되었으나 승인 메일 전송에 일시적인 오류가 발생했습니다. 관리자 웹 화면에서 승인할 수 있습니다."
                .to_string()
        }
    };

    (
        StatusCode::CREATED,
        Json(json!({
            "status": "pending",
            "auto_login": false,
            "message": message
        })),
    )
        .into_response()
}

pub async fn auth_login(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Json(payload): Json<LoginRequest>,
) -> impl IntoResponse {
    let client_key = client_ip_key(&headers);
    let username_norm = payload.username.trim().to_lowercase();
    let user_bucket = format!("login_user:{}", username_norm);
    let ip_bucket = format!("login_ip:{}", client_key);
    if limiter.is_limited(&user_bucket, 10) || limiter.is_limited(&ip_bucket, 60) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "로그인 시도가 너무 많습니다. 1분 후 다시 시도하세요." })),
        )
            .into_response();
    }
    if payload.password.is_empty() || payload.password.len() > 128 {
        limiter.record(&ip_bucket);
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다." })),
        )
            .into_response();
    }
    let user_pair = match db.find_user_for_login(&username_norm) {
        Ok(Some(pair)) => pair,
        Ok(None) => {
            limiter.record(&ip_bucket);
            if !username_norm.is_empty() {
                limiter.record(&user_bucket);
            }
            return (
                StatusCode::UNAUTHORIZED,
                Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다." })),
            )
                .into_response();
        }
        Err(err) => return internal_error(err),
    };

    let (user, hash) = user_pair;
    let pw_check = payload.password.clone();
    let hash_check = hash.clone();
    let pw_ok = tokio::task::spawn_blocking(move || verify_password(&pw_check, &hash_check))
        .await
        .unwrap_or(false);
    if !pw_ok {
        limiter.record(&user_bucket);
        limiter.record(&ip_bucket);
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다." })),
        )
            .into_response();
    }

    if user.status == "pending" {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "yhlee@yhlee.cloud 승인 대기 중인 계정입니다." })),
        )
            .into_response();
    }
    if user.status == "rejected" {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "가입이 거절된 계정입니다." })),
        )
            .into_response();
    }

    limiter.reset(&user_bucket);
    match db.create_session(user.id) {
        Ok(session_tok) => (
            StatusCode::OK,
            [session_cookie_header(&headers, &session_tok, crate::auth::session_ttl_seconds())],
            Json(json!({ "user": user })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn auth_logout(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    if let Some(tok) = extract_session_token(&headers) {
        let _ = db.delete_session(&tok);
    }
    (
        StatusCode::OK,
        [session_cookie_header(&headers, "", 0)],
        Json(json!({ "logged_out": true })),
    )
}

#[derive(Deserialize)]
pub struct SsoCallbackQuery {
    pub code: String,
    pub state: String,
}

#[derive(Deserialize)]
struct SsoExchangeResp {
    user: SsoExchangeUser,
}

#[derive(Deserialize)]
struct SsoExchangeUser {
    username: String,
}

pub async fn auth_sso_start(headers: HeaderMap) -> Response {
    let secret = std::env::var("SSO_INTERNAL_SECRET").unwrap_or_default();
    if secret.trim().len() < 32 {
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(json!({ "error": "통합 로그인(SSO)이 아직 구성되지 않았습니다." })),
        )
            .into_response();
    }
    let authorize_url = std::env::var("SSO_AUTHORIZE_URL")
        .unwrap_or_else(|_| "https://auth.yhlee.cloud/sso/authorize".to_string());
    let client_id = std::env::var("SSO_CLIENT_ID").unwrap_or_else(|_| "delivery".to_string());
    let redirect_uri = std::env::var("SSO_REDIRECT_URI")
        .unwrap_or_else(|_| "https://delivery.yhlee.cloud/api/auth/sso/callback".to_string());

    let csrf_state = crate::webhook::generate_token();
    let target = format!(
        "{}?client={}&redirect_uri={}&state={}",
        authorize_url,
        percent_encode_query(&client_id),
        percent_encode_query(&redirect_uri),
        csrf_state
    );

    (
        [sso_state_cookie_header(&headers, &csrf_state, SSO_STATE_TTL_SECS)],
        Redirect::to(&target),
    )
        .into_response()
}

pub async fn auth_sso_callback(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(q): Query<SsoCallbackQuery>,
) -> Response {
    let secret = std::env::var("SSO_INTERNAL_SECRET").unwrap_or_default();
    if secret.trim().len() < 32 {
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(json!({ "error": "통합 로그인(SSO)이 구성되지 않았습니다." })),
        )
            .into_response();
    }

    let Some(expected_state) = extract_sso_state_cookie(&headers) else {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "SSO 상태 쿠키가 없거나 만료되었습니다. 다시 로그인해 주세요." })),
        )
            .into_response();
    };
    if !crate::webhook::constant_time_eq(&expected_state, &q.state) {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "SSO state 검증에 실패했습니다 (Login CSRF 차단)." })),
        )
            .into_response();
    }

    let exchange_url = std::env::var("SSO_EXCHANGE_URL")
        .unwrap_or_else(|_| "http://auth-sso:8088/internal/sso/exchange".to_string());
    let client_id = std::env::var("SSO_CLIENT_ID").unwrap_or_else(|_| "delivery".to_string());
    let redirect_uri = std::env::var("SSO_REDIRECT_URI")
        .unwrap_or_else(|_| "https://delivery.yhlee.cloud/api/auth/sso/callback".to_string());

    let http_client = match reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(5))
        .build()
    {
        Ok(c) => c,
        Err(_) => {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "내부 HTTP 클라이언트 오류" })),
            )
                .into_response();
        }
    };

    let resp = match http_client
        .post(&exchange_url)
        .header("X-SSO-Secret", secret.trim())
        .json(&json!({
            "code": q.code,
            "client": client_id,
            "redirect_uri": redirect_uri
        }))
        .send()
        .await
    {
        Ok(r) => r,
        Err(_) => {
            return (
                StatusCode::BAD_GATEWAY,
                Json(json!({ "error": "중앙 SSO 서버와 통신할 수 없습니다." })),
            )
                .into_response();
        }
    };

    if !resp.status().is_success() {
        return (
            StatusCode::UNAUTHORIZED,
            [sso_state_cookie_header(&headers, "", 0)],
            Json(json!({ "error": "SSO 인가 코드가 만료되었거나 유효하지 않습니다." })),
        )
            .into_response();
    }

    let Ok(parsed) = resp.json::<SsoExchangeResp>().await else {
        return (
            StatusCode::BAD_GATEWAY,
            [sso_state_cookie_header(&headers, "", 0)],
            Json(json!({ "error": "중앙 SSO 응답 형식이 올바르지 않습니다." })),
        )
            .into_response();
    };

    let uname = parsed.user.username.trim().to_ascii_lowercase();
    // Zero Trust Default-Deny: ONLY allow pre-existing approved delivery users; never auto-provision.
    let approved_user = match db.find_user_for_login(&uname) {
        Ok(Some((u, _))) if u.status == "approved" => u,
        Ok(_) => {
            return (
                [sso_state_cookie_header(&headers, "", 0)],
                Redirect::to("/?sso_error=unapproved"),
            )
                .into_response();
        }
        Err(err) => return internal_error(err),
    };

    match db.create_session(approved_user.id) {
        Ok(session_tok) => (
            AppendHeaders([
                session_cookie_header(&headers, &session_tok, crate::auth::session_ttl_seconds()),
                sso_state_cookie_header(&headers, "", 0),
            ]),
            Redirect::to("/"),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn auth_approve_page(
    State(db): State<Database>,
    Query(query): Query<ApproveQuery>,
) -> impl IntoResponse {
    let approve = query.action.as_deref() != Some("reject");
    let action_val = if approve { "approve" } else { "reject" };
    match db.find_pending_user_by_approval_token(&query.token) {
        Ok(Some(user)) => {
            let safe_user = escape_html(&user.username);
            let safe_email = escape_html(&user.email);
            let safe_name = escape_html(if user.full_name.is_empty() { "-" } else { &user.full_name });
            let safe_phone = escape_html(if user.phone.is_empty() { "-" } else { &user.phone });
            let safe_token = escape_html(query.token.trim());
            let title = if approve { "가입 승인 확인" } else { "가입 거절 확인" };
            let btn_label = if approve { "승인 확정" } else { "거절 확정" };
            let btn_color = if approve { "#10b981" } else { "#ef4444" };
            let desc = if approve {
                format!(
                    "아이디 <strong>{}</strong> ({})<br>이름: <strong>{}</strong> · 전화번호: <strong>{}</strong><br>위 계정의 가입을 승인하시겠습니까?",
                    safe_user, safe_email, safe_name, safe_phone
                )
            } else {
                format!(
                    "아이디 <strong>{}</strong> ({})<br>이름: <strong>{}</strong> · 전화번호: <strong>{}</strong><br>위 계정의 가입 요청을 거절하시겠습니까?",
                    safe_user, safe_email, safe_name, safe_phone
                )
            };
            Html(format!(
                "<!DOCTYPE html><html lang='ko'><head><meta charset='UTF-8'><title>{}</title></head>\
                 <body style='font-family:sans-serif;background:#0b1120;color:#f1f5f9;display:flex;justify-content:center;align-items:center;min-height:100vh;margin:0'>\
                 <div style='background:#111827;border:1px solid #334155;border-radius:14px;padding:28px;max-width:460px;text-align:center'>\
                 <h2>{}</h2><p style='color:#cbd5e1;line-height:1.6'>{}</p>\
                 <form method='POST' action='/api/auth/approve' style='margin-top:18px'>\
                 <input type='hidden' name='token' value='{}'>\
                 <input type='hidden' name='action' value='{}'>\
                 <button type='submit' style='padding:10px 20px;background:{};color:#fff;border:none;border-radius:8px;font-size:15px;font-weight:600;cursor:pointer'>{}</button>\
                 </form>\
                 <a href='/' style='display:inline-block;margin-top:14px;color:#94a3b8;text-decoration:none;font-size:13px'>대시보드로 돌아가기</a>\
                 </div></body></html>",
                title, title, desc, safe_token, action_val, btn_color, btn_label
            ))
            .into_response()
        }
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Html("<!DOCTYPE html><html lang='ko'><head><meta charset='UTF-8'></head><body style='font-family:sans-serif;background:#0b1120;color:#f1f5f9;padding:40px;text-align:center'><h2>유효하지 않거나 이미 처리된 승인 링크입니다.</h2></body></html>"),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn auth_approve_submit(
    State(db): State<Database>,
    Form(form): Form<ApproveQuery>,
) -> impl IntoResponse {
    let approve = form.action.as_deref() != Some("reject");
    match db.approve_by_token(&form.token, approve) {
        Ok(Some(user)) => {
            let safe_user = escape_html(&user.username);
            let safe_email = escape_html(&user.email);
            let label = if approve { "승인 완료" } else { "거절 완료" };
            let desc = if approve {
                format!(
                    "아이디 <strong>{}</strong> ({}) 계정이 승인되어 이제 로그인할 수 있습니다.",
                    safe_user, safe_email
                )
            } else {
                format!(
                    "아이디 <strong>{}</strong> ({}) 가입 요청이 거절되었습니다.",
                    safe_user, safe_email
                )
            };
            Html(format!(
                "<!DOCTYPE html><html lang='ko'><head><meta charset='UTF-8'><title>{}</title></head>\
                 <body style='font-family:sans-serif;background:#0b1120;color:#f1f5f9;display:flex;justify-content:center;align-items:center;min-height:100vh;margin:0'>\
                 <div style='background:#111827;border:1px solid #334155;border-radius:14px;padding:28px;max-width:460px;text-align:center'>\
                 <h2>{}</h2><p style='color:#cbd5e1;line-height:1.6'>{}</p>\
                 <a href='/' style='display:inline-block;margin-top:14px;padding:10px 18px;background:#6366f1;color:#fff;text-decoration:none;border-radius:8px'>대시보드로 이동</a>\
                 </div></body></html>",
                label, label, desc
            ))
            .into_response()
        }
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Html("<!DOCTYPE html><html lang='ko'><head><meta charset='UTF-8'></head><body style='font-family:sans-serif;background:#0b1120;color:#f1f5f9;padding:40px;text-align:center'><h2>유효하지 않거나 이미 처리된 승인 링크입니다.</h2></body></html>"),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn admin_list_users(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_admin(&db, &headers) {
        return resp;
    }
    match db.list_users() {
        Ok(users) => (StatusCode::OK, Json(json!({ "users": users }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn admin_set_user_status(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
    Json(payload): Json<serde_json::Value>,
) -> impl IntoResponse {
    let admin = match require_admin(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if admin.id == id {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "본인 관리자 계정 상태는 변경할 수 없습니다." })),
        )
            .into_response();
    }
    let status = payload["status"].as_str().unwrap_or("");
    if !matches!(status, "approved" | "rejected" | "pending") {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효하지 않은 상태값입니다." })),
        )
            .into_response();
    }
    match db.set_user_status(id, status) {
        Ok(true) => (StatusCode::OK, Json(json!({ "updated": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "사용자를 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

// ---- Earnings & Dashboard Handlers (scoped per logged-in user) ----

pub async fn get_summary(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.get_summary(user.id, &query) {
        Ok(summary) => (StatusCode::OK, Json(json!(summary))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn list_earnings(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.list_earnings(user.id, &query) {
        Ok(items) => (StatusCode::OK, Json(json!({ "items": items }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn create_earning(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CreateEarningRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !is_valid_iso_date(&payload.work_date) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "날짜(work_date)는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    match db.create_earning(user.id, &payload) {
        Ok(entry) => (StatusCode::CREATED, Json(json!(entry))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn batch_create_earnings(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<BatchCreateEarningRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if payload.items.len() > 500 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "한 번에 최대 500건까지 일괄 등록할 수 있습니다." })),
        )
            .into_response();
    }
    let mut saved = 0usize;
    for mut item in payload.items {
        if !is_valid_iso_date(&item.work_date) {
            continue;
        }
        if item.on_duplicate.is_none() {
            item.on_duplicate = payload.on_duplicate.clone();
        }
        if db.create_earning(user.id, &item).is_ok() {
            saved += 1;
        }
    }
    (StatusCode::OK, Json(json!({ "saved": saved }))).into_response()
}

pub async fn update_earning(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
    Json(payload): Json<CreateEarningRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !is_valid_iso_date(&payload.work_date) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "날짜(work_date)는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    match db.update_earning(user.id, id, &payload) {
        Ok(Some(entry)) => (StatusCode::OK, Json(json!(entry))).into_response(),
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "해당 내역을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn delete_earning(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.delete_earning(user.id, id) {
        Ok(true) => (StatusCode::OK, Json(json!({ "deleted": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "해당 내역을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn get_goal(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.get_monthly_goal(user.id) {
        Ok(monthly_goal) => (StatusCode::OK, Json(GoalSettings { monthly_goal })).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn set_goal(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<GoalSettings>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.set_monthly_goal(user.id, payload.monthly_goal) {
        Ok(monthly_goal) => (StatusCode::OK, Json(GoalSettings { monthly_goal })).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn seed_sample(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.seed_sample_data(user.id) {
        Ok(inserted) => (StatusCode::OK, Json(json!({ "inserted": inserted }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn clear_all(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.clear_all(user.id) {
        Ok(deleted) => (StatusCode::OK, Json(json!({ "deleted": deleted }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn export_csv(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let entries = match db.list_earnings(user.id, &query) {
        Ok(list) => list,
        Err(err) => return internal_error(err),
    };

    let mut wtr = csv::Writer::from_writer(Vec::new());
    let _ = wtr.write_record([
        "work_date",
        "platform",
        "delivery_count",
        "base_pay",
        "promo_pay",
        "deduction",
        "net_pay",
        "work_minutes",
        "memo",
    ]);

    for e in entries {
        let _ = wtr.write_record([
            sanitize_csv_cell(&e.work_date),
            e.platform.as_str().to_string(),
            e.delivery_count.to_string(),
            e.base_pay.to_string(),
            e.promo_pay.to_string(),
            e.deduction.to_string(),
            e.net_pay.to_string(),
            e.work_minutes.to_string(),
            sanitize_csv_cell(&e.memo),
        ]);
    }

    let bytes = wtr.into_inner().unwrap_or_default();
    let mut bom_bytes = vec![0xEF, 0xBB, 0xBF];
    bom_bytes.extend_from_slice(&bytes);

    (
        [
            (header::CONTENT_TYPE, "text/csv; charset=utf-8"),
            (
                header::CONTENT_DISPOSITION,
                "attachment; filename=\"delivery-earnings.csv\"",
            ),
        ],
        bom_bytes,
    )
        .into_response()
}

pub async fn import_csv(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CsvImportRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let cleaned = payload.csv_text.trim_start_matches('\u{feff}');
    let mut reader = csv::ReaderBuilder::new()
        .flexible(true)
        .trim(csv::Trim::All)
        .from_reader(cleaned.as_bytes());

    let mut imported = 0usize;
    let mut skipped = 0usize;
    let mut errors = Vec::new();

    for (idx, result) in reader.records().enumerate() {
        if idx >= 2000 {
            errors.push("최대 2,000행까지만 한 번에 가져올 수 있습니다.".to_string());
            break;
        }
        let row_num = idx + 2;
        let record = match result {
            Ok(r) => r,
            Err(e) => {
                skipped += 1;
                errors.push(format!("{}행 파싱 오류: {}", row_num, e));
                continue;
            }
        };

        let work_date = record.get(0).unwrap_or("").trim().to_string();
        let plat_raw = record.get(1).unwrap_or("");
        let platform = match Platform::from_str(plat_raw) {
            Some(p) => p,
            None => {
                skipped += 1;
                errors.push(format!(
                    "{}행: 알 수 없는 플랫폼 '{}' (baemin/coupang 또는 배민/쿠팡 사용)",
                    row_num, plat_raw
                ));
                continue;
            }
        };

        if !is_valid_iso_date(&work_date) {
            skipped += 1;
            errors.push(format!("{}행: 날짜는 YYYY-MM-DD 형식이어야 합니다.", row_num));
            continue;
        }

        let parse_num = |col: usize| -> i64 {
            record
                .get(col)
                .unwrap_or("0")
                .replace(',', "")
                .trim()
                .parse::<i64>()
                .unwrap_or(0)
        };

        let delivery_count = parse_num(2);
        let base_pay = parse_num(3);
        let promo_pay = parse_num(4);
        let deduction = parse_num(5);
        let (work_minutes, memo) = if record.len() >= 9 {
            (parse_num(7), record.get(8).unwrap_or("").to_string())
        } else {
            (parse_num(6), record.get(7).unwrap_or("").to_string())
        };

        let req = CreateEarningRequest {
            work_date,
            platform,
            delivery_count,
            base_pay,
            promo_pay,
            deduction,
            work_minutes,
            memo,
            on_duplicate: None,
        };

        if let Err(e) = db.create_earning(user.id, &req) {
            skipped += 1;
            errors.push(format!("{}행 저장 실패: {}", row_num, e));
        } else {
            imported += 1;
        }
    }

    (
        StatusCode::OK,
        Json(CsvImportResponse {
            imported,
            skipped,
            errors,
        }),
    )
        .into_response()
}

fn internal_error(err: rusqlite::Error) -> axum::response::Response {
    eprintln!("Database error: {}", err);
    (
        StatusCode::INTERNAL_SERVER_ERROR,
        Json(json!({ "error": "서버 내부 데이터베이스 오류가 발생했습니다." })),
    )
        .into_response()
}

fn authenticate_webhook_user(
    db: &Database,
    limiter: &RateLimiter,
    headers: &HeaderMap,
) -> Result<i64, axum::response::Response> {
    let client_key = client_ip_key(headers);
    let provided_token = extract_bearer_or_header_token(headers).unwrap_or("");
    let user_id = match db.find_user_id_by_webhook_token(provided_token) {
        Ok(Some(uid)) => uid,
        Ok(None) => {
            if !limiter.allow_with_limit(&format!("webhook_invalid:{}", client_key), 30) {
                return Err((
                    StatusCode::TOO_MANY_REQUESTS,
                    Json(json!({ "error": "잘못된 토큰 요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
                )
                    .into_response());
            }
            return Err((
                StatusCode::UNAUTHORIZED,
                Json(json!({ "error": "유효하지 않은 Webhook 토큰입니다." })),
            )
                .into_response());
        }
        Err(err) => return Err(internal_error(err)),
    };

    if !limiter.allow_with_limit(&format!("webhook_user:{}", user_id), 60) {
        return Err((
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response());
    }

    Ok(user_id)
}

pub async fn get_webhook_token(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.get_or_init_user_webhook_token(user.id) {
        Ok(token) => (
            StatusCode::OK,
            Json(WebhookTokenResponse {
                token,
                env_managed: false,
            }),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn rotate_webhook_token(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.rotate_user_webhook_token(user.id) {
        Ok(token) => (
            StatusCode::OK,
            Json(WebhookTokenResponse {
                token,
                env_managed: false,
            }),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_notify(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };

    let payload: WebhookNotifyRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    let (req, source_hash) = match parse_webhook_payload(&payload) {
        Ok(WebhookParseOutcome::Create(req, hash)) => (req, hash),
        Ok(WebhookParseOutcome::Ignore(reason)) => {
            return (
                StatusCode::OK,
                Json(WebhookNotifyResponse {
                    status: "ignored_non_settlement".to_string(),
                    duplicate: false,
                    ignored: true,
                    reason: Some(reason),
                    entry: None,
                }),
            )
                .into_response();
        }
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    match db.create_earning_if_unique(user_id, &req, &source_hash) {
        Ok((Some(entry), false)) => (
            StatusCode::CREATED,
            Json(WebhookNotifyResponse {
                status: "created".to_string(),
                duplicate: false,
                ignored: false,
                reason: None,
                entry: Some(entry),
            }),
        )
            .into_response(),
        Ok((_, true)) => (
            StatusCode::OK,
            Json(WebhookNotifyResponse {
                status: "duplicate_ignored".to_string(),
                duplicate: true,
                ignored: false,
                reason: None,
                entry: None,
            }),
        )
            .into_response(),
        Ok((None, false)) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "Unexpected state" })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_fuel(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };

    let mut payload: FuelWebhookRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    if payload.force.is_none()
        && db.get_vehicle_type(user_id).unwrap_or_default() == "car"
    {
        payload.force = Some(true);
    }

    let (req, source_hash) = match parse_fuel_webhook_payload(&payload) {
        Ok(FuelWebhookOutcome::Create(req, hash)) => (req, hash),
        Ok(FuelWebhookOutcome::Ignore {
            status,
            reason,
            excluded_as_car,
        }) => {
            return (
                StatusCode::OK,
                Json(FuelWebhookResponse {
                    status: status.to_string(),
                    duplicate: false,
                    ignored: true,
                    excluded_as_car,
                    reason: Some(reason),
                    fuel_log: None,
                }),
            )
                .into_response();
        }
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    match db.create_fuel_log_if_unique(user_id, &req, &source_hash) {
        Ok((Some(log), false)) => (
            StatusCode::CREATED,
            Json(FuelWebhookResponse {
                status: "created".to_string(),
                duplicate: false,
                ignored: false,
                excluded_as_car: false,
                reason: None,
                fuel_log: Some(log),
            }),
        )
            .into_response(),
        Ok((_, true)) => (
            StatusCode::OK,
            Json(FuelWebhookResponse {
                status: "duplicate_ignored".to_string(),
                duplicate: true,
                ignored: false,
                excluded_as_car: false,
                reason: None,
                fuel_log: None,
            }),
        )
            .into_response(),
        Ok((None, false)) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "Unexpected state" })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_screen_sync(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };

    let payload: ScreenSyncRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    if payload.items.is_empty() || payload.items.len() > 31 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "items는 1~31건 범위여야 합니다." })),
        )
            .into_response();
    }

    let mut created = 0usize;
    let mut updated = 0usize;
    let mut skipped = 0usize;

    for item in &payload.items {
        let Some(platform) = Platform::from_str(&item.platform) else {
            skipped += 1;
            continue;
        };
        let work_date = item.work_date.trim();
        if chrono::NaiveDate::parse_from_str(work_date, "%Y-%m-%d").is_err() {
            skipped += 1;
            continue;
        }
        if item.delivery_count <= 0
            || item.delivery_count > 500
            || item.base_pay <= 0
            || item.base_pay > 10_000_000
        {
            skipped += 1;
            continue;
        }
        let default_memo = match platform {
            Platform::Baemin => "배민커넥트 일일 배달내역 (자동수집)",
            Platform::Coupang => "쿠팡이츠 일별 배달 수수료 (자동수집)",
        };
        let memo = if item.memo.trim().is_empty() {
            default_memo
        } else {
            item.memo.trim()
        };

        match db.upsert_screen_sync_item(
            user_id,
            platform,
            work_date,
            item.delivery_count,
            item.base_pay,
            memo,
        ) {
            Ok("created") => created += 1,
            Ok("updated") => updated += 1,
            Ok(_) => skipped += 1,
            Err(err) => return internal_error(err),
        }
    }

    let all_skipped = created == 0 && updated == 0;
    let status = if created > 0 || updated > 0 {
        "synced"
    } else {
        "unchanged"
    };
    let reason = format!("신규 {}건 · 갱신 {}건 · 유지 {}건", created, updated, skipped);

    (
        if created > 0 {
            StatusCode::CREATED
        } else {
            StatusCode::OK
        },
        Json(ScreenSyncResponse {
            status: status.to_string(),
            duplicate: all_skipped,
            created,
            updated,
            skipped,
            reason: Some(reason),
        }),
    )
        .into_response()
}

pub async fn webhook_mission(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };

    let payload: MissionWebhookRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    if payload.items.is_empty() || payload.items.len() > 31 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "items는 1~31건 범위여야 합니다." })),
        )
            .into_response();
    }

    let mut added = 0usize;
    let mut skipped = 0usize;

    for item in &payload.items {
        let Some(platform) = Platform::from_str(&item.platform) else {
            skipped += 1;
            continue;
        };
        let work_date = item.work_date.trim();
        if chrono::NaiveDate::parse_from_str(work_date, "%Y-%m-%d").is_err() {
            skipped += 1;
            continue;
        }
        if item.amount < 1_000 || item.amount > 500_000 || item.amount % 100 != 0 {
            skipped += 1;
            continue;
        }
        let title: String = item.title.trim().chars().take(60).collect();
        if title.contains("정산") || title.contains("원천징수") || title.contains("실지급") {
            skipped += 1;
            continue;
        }
        let norm_title: String = title
            .to_lowercase()
            .chars()
            .filter(|c| !c.is_whitespace())
            .collect();
        let claim_key = if item.claim_key.trim().is_empty() {
            format!("mission|{}|{}|{}|{}", platform.as_str(), work_date, item.amount, norm_title)
        } else {
            item.claim_key.trim().chars().take(120).collect()
        };
        let source = if item.source.trim().is_empty() {
            "mission_auto"
        } else {
            item.source.trim()
        };

        match db.add_mission_bonus(
            user_id,
            platform,
            work_date,
            item.amount,
            &title,
            &claim_key,
            source,
        ) {
            Ok("added") => added += 1,
            Ok(_) => skipped += 1,
            Err(err) => return internal_error(err),
        }
    }

    let all_dup = added == 0;
    let status = if added > 0 { "synced" } else { "duplicate_ignored" };
    let reason = format!("미션보상금 {}건 적립 · 중복/유지 {}건", added, skipped);
    (
        if added > 0 { StatusCode::CREATED } else { StatusCode::OK },
        Json(MissionWebhookResponse {
            status: status.to_string(),
            duplicate: all_dup,
            added,
            skipped,
            reason: Some(reason),
        }),
    )
        .into_response()
}

pub async fn create_manual_mission(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<ManualMissionRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };

    let Some(platform) = Platform::from_str(&payload.platform) else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "플랫폼은 baemin 또는 coupang 이어야 합니다." })),
        )
            .into_response();
    };
    let work_date = payload.work_date.trim();
    if chrono::NaiveDate::parse_from_str(work_date, "%Y-%m-%d").is_err() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "날짜는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    if payload.amount <= 0 || payload.amount > 5_000_000 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "미션보상금은 1원 이상 500만원 이하로 입력해 주세요." })),
        )
            .into_response();
    }

    let title: String = payload.title.trim().chars().take(60).collect();
    let claim_key = format!(
        "web_manual_mission|{}|{}|{}|{}",
        platform.as_str(),
        work_date,
        payload.amount,
        chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0)
    );

    match db.add_mission_bonus(
        user.id,
        platform,
        work_date,
        payload.amount,
        &title,
        &claim_key,
        "web_manual",
    ) {
        Ok(_) => (
            StatusCode::CREATED,
            Json(json!({
                "status": "added",
                "amount": payload.amount,
                "work_date": work_date,
                "platform": platform.as_str()
            })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

fn parse_webhook_json<T: serde::de::DeserializeOwned>(raw_body: &str) -> Result<T, String> {
    if let Ok(parsed) = serde_json::from_str::<T>(raw_body) {
        return Ok(parsed);
    }
    let mut sanitized = String::with_capacity(raw_body.len());
    let mut in_string = false;
    let mut escaped = false;
    for ch in raw_body.chars() {
        if in_string {
            if escaped {
                sanitized.push(ch);
                escaped = false;
            } else if ch == '\\' {
                sanitized.push(ch);
                escaped = true;
            } else if ch == '"' {
                sanitized.push(ch);
                in_string = false;
            } else if ch == '\n' || ch == '\t' {
                sanitized.push(' ');
            } else if (ch as u32) < 0x20 {
                // Skip other unescaped control chars (e.g. \r) inside string literals
            } else {
                sanitized.push(ch);
            }
        } else {
            if ch == '"' {
                in_string = true;
            }
            sanitized.push(ch);
        }
    }
    serde_json::from_str::<T>(&sanitized).map_err(|e| format!("JSON 파싱 실패: {}", e))
}

fn extract_bearer_or_header_token(headers: &HeaderMap) -> Option<&str> {
    if let Some(auth) = headers.get(header::AUTHORIZATION).and_then(|v| v.to_str().ok()) {
        if let Some(token) = auth.strip_prefix("Bearer ").or_else(|| auth.strip_prefix("bearer ")) {
            return Some(token.trim());
        }
    }
    headers
        .get("x-webhook-token")
        .and_then(|v| v.to_str().ok())
        .map(str::trim)
}

pub async fn ocr_scan(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Json(payload): Json<OcrScanRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !limiter.allow(&format!("ocr:{}", user.id)) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "OCR 스캔 요청이 너무 많습니다. 1분 후 다시 시도하세요." })),
        )
            .into_response();
    }
    let gemini_key = db.get_gemini_api_key().ok().and_then(|(k, _)| k);
    match crate::ocr::scan_image_with_optional_gemini(
        &payload.image_base64,
        gemini_key.as_deref(),
        payload.pdf_password.as_deref(),
    )
    .await
    {
        Ok(parsed) => (StatusCode::OK, Json(json!(parsed))).into_response(),
        Err(msg) => {
            if let Some(clean_msg) = msg.strip_prefix("PDF_PASSWORD_REQUIRED:") {
                return (
                    StatusCode::UNPROCESSABLE_ENTITY,
                    Json(json!({ "error": clean_msg, "password_required": true })),
                )
                    .into_response();
            }
            (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response()
        }
    }
}

pub async fn get_ocr_config(State(db): State<Database>, headers: HeaderMap) -> impl IntoResponse {
    if let Err(resp) = require_user(&db, &headers) {
        return resp;
    }
    match db.get_gemini_api_key() {
        Ok((key, env_managed)) => (
            StatusCode::OK,
            Json(json!({
                "gemini_configured": key.is_some(),
                "env_managed": env_managed
            })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn set_ocr_config(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<serde_json::Value>,
) -> impl IntoResponse {
    if let Err(resp) = require_admin(&db, &headers) {
        return resp;
    }
    if let Ok((Some(_), true)) = db.get_gemini_api_key() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "GEMINI_API_KEY 환경변수로 관리 중입니다." })),
        )
            .into_response();
    }
    let key = payload["gemini_api_key"].as_str().unwrap_or("");
    match db.set_gemini_api_key(key) {
        Ok(()) => (
            StatusCode::OK,
            Json(json!({ "gemini_configured": !key.trim().is_empty() })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

// ---- Fuel Logs & Receipt OCR Handlers ----

pub async fn get_fuel_settings(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.get_vehicle_type(user.id) {
        Ok(vehicle_type) => (StatusCode::OK, Json(FuelSettings { vehicle_type })).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn set_fuel_settings(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<FuelSettings>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let vt = payload.vehicle_type.trim().to_lowercase();
    if vt != "motorcycle" && vt != "car" {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "운행 수단은 motorcycle 또는 car만 선택할 수 있습니다." })),
        )
            .into_response();
    }
    match db.set_vehicle_type(user.id, &vt) {
        Ok(vehicle_type) => (StatusCode::OK, Json(FuelSettings { vehicle_type })).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn list_fuel_logs(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let vehicle_type = db
        .get_vehicle_type(user.id)
        .unwrap_or_else(|_| "motorcycle".to_string());
    match db.list_fuel_logs(
        user.id,
        query.start_date.as_deref(),
        query.end_date.as_deref(),
    ) {
        Ok((items, summary)) => (
            StatusCode::OK,
            Json(json!({ "items": items, "summary": summary, "vehicle_type": vehicle_type })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn create_fuel_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CreateFuelRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !is_valid_iso_date(&payload.fuel_date) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "주유 날짜는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    let is_car_user = db.get_vehicle_type(user.id).unwrap_or_default() == "car";
    if payload.total_cost >= 20_000 && !payload.force && !is_car_user {
        return (
            StatusCode::UNPROCESSABLE_ENTITY,
            Json(json!({
                "excluded_as_car": true,
                "error": "20,000원 이상은 자동차 주유로 간주되어 자동 등록에서 제외되었습니다."
            })),
        )
            .into_response();
    }
    match db.create_fuel_log(user.id, &payload) {
        Ok(item) => (StatusCode::CREATED, Json(json!(item))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn update_fuel_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
    Json(payload): Json<CreateFuelRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !is_valid_iso_date(&payload.fuel_date) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "주유 날짜는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    match db.update_fuel_log(user.id, id, &payload) {
        Ok(Some(item)) => (StatusCode::OK, Json(json!(item))).into_response(),
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "주유 내역을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn delete_fuel_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.delete_fuel_log(user.id, id) {
        Ok(true) => (StatusCode::OK, Json(json!({ "deleted": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "주유 내역을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn scan_fuel_receipt(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Json(payload): Json<OcrScanRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !limiter.allow(&format!("ocr:{}", user.id)) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "영수증 스캔 요청이 너무 많습니다. 1분 후 다시 시도하세요." })),
        )
            .into_response();
    }
    let is_car_user = db.get_vehicle_type(user.id).unwrap_or_default() == "car";
    let gemini_key = db.get_gemini_api_key().ok().and_then(|(k, _)| k);
    match crate::ocr::scan_fuel_receipt(&payload.image_base64, gemini_key.as_deref()).await {
        Ok(mut parsed) => {
            if is_car_user {
                parsed.excluded_as_car = false;
                parsed.exclude_reason = None;
            }
            (StatusCode::OK, Json(json!(parsed))).into_response()
        }
        Err(msg) => (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    }
}

const APK_DIR: &str = "/app/apk";
const APK_FILENAME: &str = "delivery-rider-notifier.apk";
const LOCAL_APK_DIR: &str = "/app/apk-local";
const LOCAL_APK_FILENAME: &str = "delivery-ledger-local.apk";

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut out = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{:02x}", b);
    }
    out
}

fn has_apk_sig_block_v2(bytes: &[u8]) -> bool {
    const MAGIC: &[u8] = b"APK Sig Block 42";
    bytes.windows(MAGIC.len()).any(|w| w == MAGIC)
}

fn validate_release_apk_bytes(bytes: &[u8]) -> Result<(), &'static str> {
    if bytes.len() < 500_000 || bytes.len() > 26_000_000 {
        return Err("APK 크기 범위(500KB~26MB)가 올바르지 않습니다.");
    }
    if bytes.len() < 4 || &bytes[0..4] != b"PK\x03\x04" {
        return Err("올바른 ZIP/APK 파일 헤더가 아닙니다.");
    }
    if !has_apk_sig_block_v2(bytes) {
        return Err("서명된 릴리즈 APK(v2/v3 서명 블록)만 게시할 수 있습니다.");
    }
    Ok(())
}

fn require_user_or_webhook(db: &Database, headers: &HeaderMap) -> Result<i64, axum::response::Response> {
    if let Some(tok) = extract_bearer_or_header_token(headers) {
        if let Ok(Some(uid)) = db.find_user_id_by_webhook_token(tok) {
            return Ok(uid);
        }
    }
    require_user(db, headers).map(|u| u.id)
}

fn read_apk_metadata(dir: &str, filename: &str, default_notes: &str) -> serde_json::Value {
    let apk_path = std::path::Path::new(dir).join(filename);
    let meta = match std::fs::metadata(&apk_path) {
        Ok(m) if m.is_file() => m,
        _ => {
            return json!({
                "available": false,
                "filename": filename,
                "version": "",
                "version_code": 0,
                "sha256": "",
                "size_bytes": 0,
                "updated_at": "",
                "notes": "APK 파일이 아직 준비되지 않았습니다."
            });
        }
    };

    let size_bytes = meta.len();
    let updated_at = meta
        .modified()
        .ok()
        .map(|st| {
            let dt: chrono::DateTime<chrono::Local> = st.into();
            dt.format("%Y-%m-%d %H:%M").to_string()
        })
        .unwrap_or_default();

    let version_path = std::path::Path::new(dir).join("version.json");
    let vjson: Option<serde_json::Value> = std::fs::read_to_string(&version_path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok());

    let version = vjson
        .as_ref()
        .and_then(|v| v.get("version").and_then(|x| x.as_str()))
        .unwrap_or("최신")
        .to_string();
    let version_code = vjson
        .as_ref()
        .and_then(|v| v.get("version_code").and_then(|x| x.as_u64()))
        .unwrap_or(0);
    let mut sha256 = vjson
        .as_ref()
        .and_then(|v| v.get("sha256").and_then(|x| x.as_str()))
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    if sha256.len() != 64 || !sha256.bytes().all(|b| b.is_ascii_hexdigit()) {
        sha256 = std::fs::read(&apk_path)
            .map(|b| sha256_hex(&b))
            .unwrap_or_default();
    }
    let notes = vjson
        .as_ref()
        .and_then(|v| v.get("notes").and_then(|x| x.as_str()))
        .unwrap_or(default_notes)
        .to_string();

    json!({
        "available": true,
        "filename": filename,
        "version": version,
        "version_code": version_code,
        "sha256": sha256,
        "size_bytes": size_bytes,
        "updated_at": updated_at,
        "notes": notes
    })
}

fn build_android_app_info_json() -> serde_json::Value {
    let web = read_apk_metadata(
        APK_DIR,
        APK_FILENAME,
        "배민커넥트·쿠팡이츠 배달 자동수집, 주유 결제 알림 자동기록 및 웹 서버 실시간 동기화",
    );
    let local = read_apk_metadata(
        LOCAL_APK_DIR,
        LOCAL_APK_FILENAME,
        "완전 로컬 SQLite DB · 승인 계정 로그인(오프라인 7일) · JSON/CSV 백업·복원 (지인 배포용)",
    );
    json!({
        "available": web["available"],
        "filename": web["filename"],
        "version": web["version"],
        "version_code": web["version_code"],
        "sha256": web["sha256"],
        "size_bytes": web["size_bytes"],
        "updated_at": web["updated_at"],
        "notes": web["notes"],
        "web": web,
        "local": local
    })
}

pub async fn get_android_app_info(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_user_or_webhook(&db, &headers) {
        return resp;
    }
    (StatusCode::OK, Json(build_android_app_info_json())).into_response()
}

pub async fn webhook_app_info(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = authenticate_webhook_user(&db, &limiter, &headers) {
        return resp;
    }
    (StatusCode::OK, Json(build_android_app_info_json())).into_response()
}

async fn serve_apk_file(dir: &str, filename: &str) -> axum::response::Response {
    let apk_path = std::path::Path::new(dir).join(filename);
    let bytes = match tokio::fs::read(&apk_path).await {
        Ok(b) => b,
        Err(_) => {
            return (
                StatusCode::NOT_FOUND,
                Json(json!({ "error": "APK 파일을 찾을 수 없습니다." })),
            )
                .into_response();
        }
    };

    let sha256 = sha256_hex(&bytes);
    let disp = format!("attachment; filename=\"{}\"", filename);
    (
        StatusCode::OK,
        [
            (header::CONTENT_TYPE, "application/vnd.android.package-archive".to_string()),
            (header::CONTENT_DISPOSITION, disp),
            (header::CACHE_CONTROL, "no-store".to_string()),
            (header::X_CONTENT_TYPE_OPTIONS, "nosniff".to_string()),
            (
                header::HeaderName::from_static("x-apk-sha256"),
                sha256,
            ),
        ],
        bytes,
    )
        .into_response()
}

pub async fn download_android_apk(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_user_or_webhook(&db, &headers) {
        return resp;
    }
    serve_apk_file(APK_DIR, APK_FILENAME).await
}

pub async fn download_local_android_apk(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_user_or_webhook(&db, &headers) {
        return resp;
    }
    serve_apk_file(LOCAL_APK_DIR, LOCAL_APK_FILENAME).await
}

pub async fn webhook_app_download(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Path(target): Path<String>,
) -> impl IntoResponse {
    if let Err(resp) = authenticate_webhook_user(&db, &limiter, &headers) {
        return resp;
    }
    match target.trim().to_ascii_lowercase().as_str() {
        "web" | "rider" => serve_apk_file(APK_DIR, APK_FILENAME).await,
        "local" | "ledger" => serve_apk_file(LOCAL_APK_DIR, LOCAL_APK_FILENAME).await,
        _ => (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "target은 web 또는 local 이어야 합니다." })),
        )
            .into_response(),
    }
}

pub async fn webhook_publish_apk(
    State(limiter): State<RateLimiter>,
    headers: HeaderMap,
    body: Bytes,
) -> impl IntoResponse {
    let client_key = client_ip_key(&headers);
    if !limiter.allow_with_limit(&format!("apk_publish:{}", client_key), 10) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "APK 게시 요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }

    let expected_token = std::env::var("APK_DEPLOY_TOKEN").unwrap_or_default();
    let expected_trimmed = expected_token.trim();
    if expected_trimmed.len() < 32 {
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(json!({ "error": "서버에 APK_DEPLOY_TOKEN이 설정되지 않았습니다." })),
        )
            .into_response();
    }
    let provided_token = extract_bearer_or_header_token(&headers).unwrap_or("");
    if !crate::webhook::constant_time_eq(expected_trimmed, provided_token) {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "유효하지 않은 APK 배포 토큰입니다." })),
        )
            .into_response();
    }

    let header_str = |name: &str| -> String {
        headers
            .get(name)
            .and_then(|v| v.to_str().ok())
            .map(str::trim)
            .unwrap_or("")
            .to_string()
    };

    let target = header_str("x-apk-target").to_ascii_lowercase();
    let (dir, filename) = match target.as_str() {
        "web" | "rider" => (APK_DIR, APK_FILENAME),
        "local" | "ledger" => (LOCAL_APK_DIR, LOCAL_APK_FILENAME),
        _ => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "X-Apk-Target 헤더는 web 또는 local 이어야 합니다." })),
            )
                .into_response();
        }
    };

    let version = header_str("x-apk-version");
    if version.is_empty()
        || version.len() > 32
        || !version
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_'))
    {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "X-Apk-Version 형식이 올바르지 않습니다." })),
        )
            .into_response();
    }

    let version_code: u64 = match header_str("x-apk-version-code").parse::<u64>() {
        Ok(v) if v > 0 && v < 1_000_000 => v,
        _ => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "X-Apk-Version-Code는 양의 정수여야 합니다." })),
            )
                .into_response();
        }
    };

    let expected_sha = header_str("x-apk-sha256").to_ascii_lowercase();
    if expected_sha.len() != 64 || !expected_sha.bytes().all(|b| b.is_ascii_hexdigit()) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "X-Apk-Sha256(64자리 hex) 헤더가 필요합니다." })),
        )
            .into_response();
    }

    if let Err(msg) = validate_release_apk_bytes(&body) {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
    }

    let actual_sha = sha256_hex(&body);
    if !crate::webhook::constant_time_eq(&expected_sha, &actual_sha) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "APK SHA-256 무결성 검증에 실패했습니다." })),
        )
            .into_response();
    }

    let force = header_str("x-apk-force").eq_ignore_ascii_case("true");
    let version_path = std::path::Path::new(dir).join("version.json");
    if !force {
        if let Ok(raw) = tokio::fs::read_to_string(&version_path).await {
            if let Ok(v) = serde_json::from_str::<serde_json::Value>(&raw) {
                let cur_code = v.get("version_code").and_then(|x| x.as_u64()).unwrap_or(0);
                if version_code < cur_code {
                    return (
                        StatusCode::CONFLICT,
                        Json(json!({
                            "error": format!("버전 다운그레이드 차단 (현재 code={} > 요청 code={})", cur_code, version_code)
                        })),
                    )
                        .into_response();
                }
            }
        }
    }

    let notes_b64 = header_str("x-apk-notes-b64");
    let notes = if !notes_b64.is_empty() {
        match crate::ocr::decode_base64(&notes_b64)
            .ok()
            .and_then(|b| String::from_utf8(b).ok())
        {
            Some(s) if !s.trim().is_empty() => s.trim().chars().take(400).collect::<String>(),
            _ => format!("GitHub Actions 자동 빌드 v{}", version),
        }
    } else {
        format!("GitHub Actions 자동 빌드 v{}", version)
    };

    let apk_path = std::path::Path::new(dir).join(filename);
    let apk_tmp = std::path::Path::new(dir).join(format!(".{}.tmp", filename));
    if let Err(e) = tokio::fs::write(&apk_tmp, &body).await {
        eprintln!("APK write error ({}): {}", apk_tmp.display(), e);
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "APK 파일 저장에 실패했습니다." })),
        )
            .into_response();
    }
    if let Err(e) = tokio::fs::rename(&apk_tmp, &apk_path).await {
        let _ = tokio::fs::remove_file(&apk_tmp).await;
        eprintln!("APK rename error ({}): {}", apk_path.display(), e);
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "APK 파일 교체에 실패했습니다." })),
        )
            .into_response();
    }

    let published_at = chrono::Local::now().format("%Y-%m-%d %H:%M:%S").to_string();
    let vjson_str = serde_json::to_string_pretty(&json!({
        "version": version,
        "version_code": version_code,
        "filename": filename,
        "sha256": actual_sha,
        "notes": notes,
        "published_at": published_at
    }))
    .unwrap_or_default();
    let ver_tmp = std::path::Path::new(dir).join(".version.json.tmp");
    if let Err(e) = tokio::fs::write(&ver_tmp, vjson_str.as_bytes()).await {
        eprintln!("version.json write error: {}", e);
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "version.json 저장에 실패했습니다." })),
        )
            .into_response();
    }
    if let Err(e) = tokio::fs::rename(&ver_tmp, &version_path).await {
        let _ = tokio::fs::remove_file(&ver_tmp).await;
        eprintln!("version.json rename error: {}", e);
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "version.json 교체에 실패했습니다." })),
        )
            .into_response();
    }

    (
        StatusCode::OK,
        Json(json!({
            "status": "published",
            "target": target,
            "filename": filename,
            "version": version,
            "version_code": version_code,
            "size_bytes": body.len(),
            "sha256": actual_sha,
            "published_at": published_at
        })),
    )
        .into_response()
}

fn validate_maintenance_req(req: &CreateMaintenanceRequest) -> Result<(), &'static str> {
    if chrono::NaiveDate::parse_from_str(req.service_date.trim(), "%Y-%m-%d").is_err() {
        return Err("정비 날짜는 YYYY-MM-DD 형식이어야 합니다.");
    }
    if req.item_name.trim().is_empty() || req.item_name.trim().chars().count() > 120 {
        return Err("정비 항목 이름을 1~120자 이내로 입력해 주세요.");
    }
    if req.cost < 0 || req.cost > 50_000_000 {
        return Err("정비 비용은 0원 이상 5,000만원 이하로 입력해 주세요.");
    }
    if req.odometer < 0 || req.odometer > 2_000_000 {
        return Err("누적 주행거리(km) 범위가 올바르지 않습니다.");
    }
    if req.next_due_km < 0 || req.next_due_km > 2_000_000 {
        return Err("다음 교체 예정 거리(km) 범위가 올바르지 않습니다.");
    }
    let nd = req.next_due_date.trim();
    if !nd.is_empty() && chrono::NaiveDate::parse_from_str(nd, "%Y-%m-%d").is_err() {
        return Err("다음 점검 예정일은 YYYY-MM-DD 형식이어야 합니다.");
    }
    Ok(())
}

pub async fn list_maintenance_logs(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.list_maintenance_logs(user.id, query.start_date.as_deref(), query.end_date.as_deref()) {
        Ok((logs, summary)) => (
            StatusCode::OK,
            Json(json!({ "logs": logs, "summary": summary })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn create_maintenance_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CreateMaintenanceRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if let Err(msg) = validate_maintenance_req(&payload) {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
    }
    match db.create_maintenance_log(user.id, &payload) {
        Ok(log) => (StatusCode::CREATED, Json(json!({ "log": log }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn update_maintenance_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
    Json(payload): Json<CreateMaintenanceRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if let Err(msg) = validate_maintenance_req(&payload) {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
    }
    match db.update_maintenance_log(user.id, id, &payload) {
        Ok(Some(log)) => (StatusCode::OK, Json(json!({ "log": log }))).into_response(),
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "정비 이력을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn delete_maintenance_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.delete_maintenance_log(user.id, id) {
        Ok(true) => (StatusCode::OK, Json(json!({ "deleted": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "정비 이력을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn get_tax_settings(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.get_tax_settings(user.id) {
        Ok(cfg) => (StatusCode::OK, Json(cfg)).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn set_tax_settings(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<TaxSettings>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.set_tax_settings(user.id, &payload) {
        Ok(cfg) => (StatusCode::OK, Json(cfg)).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn list_ride_sessions(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.list_ride_sessions(user.id, query.start_date.as_deref(), query.end_date.as_deref()) {
        Ok((sessions, summary)) => (
            StatusCode::OK,
            Json(json!({ "sessions": sessions, "summary": summary })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn create_ride_session(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CreateRideRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if chrono::NaiveDate::parse_from_str(payload.work_date.trim(), "%Y-%m-%d").is_err() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "운행 날짜는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    if payload.duration_sec <= 0 || payload.duration_sec > 86_400 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "운행 시간은 1초~24시간 범위여야 합니다." })),
        )
            .into_response();
    }
    match db.create_ride_session(user.id, &payload) {
        Ok(session) => (StatusCode::CREATED, Json(json!({ "session": session }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn delete_ride_session(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.delete_ride_session(user.id, id) {
        Ok(true) => (StatusCode::OK, Json(json!({ "deleted": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "운행 기록을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

fn is_valid_kr_coord(lat: f64, lng: f64) -> bool {
    lat.is_finite() && lng.is_finite() && (32.5..=39.2).contains(&lat) && (124.0..=132.5).contains(&lng)
}

pub async fn list_rear_cameras(
    State(db): State<Database>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&db, &headers) {
        return resp;
    }
    match db.list_rear_cameras() {
        Ok(cameras) => {
            let last_sync_at = db.get_setting("camera_last_sync_at").unwrap_or_default();
            let last_sync_summary = db.get_setting("camera_last_sync_summary").unwrap_or_default();
            (
                StatusCode::OK,
                Json(json!({
                    "cameras": cameras,
                    "count": cameras.len(),
                    "last_sync_at": last_sync_at,
                    "last_sync_summary": last_sync_summary,
                })),
            )
                .into_response()
        }
        Err(err) => internal_error(err),
    }
}

pub async fn create_rear_camera(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CreateCameraRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !is_valid_kr_coord(payload.lat, payload.lng) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "대한민국 위도(32.5~39.2)·경도(124.0~132.5) 범위의 좌표를 입력하세요." })),
        )
            .into_response();
    }
    match db.create_rear_camera(user.id, &user.username, &payload) {
        Ok((camera, duplicate)) => (
            if duplicate { StatusCode::OK } else { StatusCode::CREATED },
            Json(json!({ "camera": camera, "duplicate": duplicate })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn import_rear_cameras(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<BatchCameraImportRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if payload.items.is_empty() || payload.items.len() > 1000 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "한 번에 1~1,000건까지 가져올 수 있습니다." })),
        )
            .into_response();
    }
    let mut added = 0usize;
    let mut skipped = 0usize;
    for item in &payload.items {
        if !is_valid_kr_coord(item.lat, item.lng) {
            skipped += 1;
            continue;
        }
        match db.create_rear_camera(user.id, &user.username, item) {
            Ok((_, false)) => added += 1,
            Ok((_, true)) => skipped += 1,
            Err(_) => skipped += 1,
        }
    }
    (
        StatusCode::OK,
        Json(json!({ "added": added, "skipped": skipped })),
    )
        .into_response()
}

pub async fn auto_sync_rear_cameras(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<CameraAutoSyncRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let mode = if payload.mode.trim().is_empty() {
        "rear_nationwide"
    } else {
        payload.mode.trim()
    };
    let reporter = format!("공공데이터({})", user.username);
    match crate::camera_sync::sync_public_cameras(&db, user.id, &reporter, mode, &payload.region).await {
        Ok(stats) => (StatusCode::OK, Json(json!({ "ok": true, "stats": stats }))).into_response(),
        Err(msg) => (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    }
}

pub async fn geocode_rear_camera(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<CameraGeocodeQuery>,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&db, &headers) {
        return resp;
    }
    match crate::camera_sync::geocode_vworld(&query.q).await {
        Ok(items) => (StatusCode::OK, Json(json!({ "items": items }))).into_response(),
        Err(msg) => (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    }
}

pub async fn delete_rear_camera_near(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<DeleteCameraNearRequest>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if !is_valid_kr_coord(payload.lat, payload.lng) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효한 좌표가 아닙니다." })),
        )
            .into_response();
    }
    let is_admin = user.role == "admin";
    match db.delete_rear_camera_near(user.id, is_admin, payload.lat, payload.lng) {
        Ok(deleted) => (StatusCode::OK, Json(json!({ "deleted": deleted }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn delete_rear_camera(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let is_admin = user.role == "admin";
    match db.delete_rear_camera(user.id, is_admin, id) {
        Ok(true) => (StatusCode::OK, Json(json!({ "deleted": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "삭제 권한이 없거나 카메라 지점을 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_ride(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: CreateRideRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };
    if chrono::NaiveDate::parse_from_str(payload.work_date.trim(), "%Y-%m-%d").is_err() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "work_date는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    if payload.duration_sec <= 0 || payload.duration_sec > 86_400 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "duration_sec 범위가 올바르지 않습니다." })),
        )
            .into_response();
    }
    match db.create_ride_session(user_id, &payload) {
        Ok(session) => (
            StatusCode::CREATED,
            Json(json!({ "status": "created", "duplicate": false, "session": session })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_list_cameras(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = authenticate_webhook_user(&db, &limiter, &headers) {
        return resp;
    }
    match db.list_rear_cameras() {
        Ok(cameras) => {
            let last_sync_at = db.get_setting("camera_last_sync_at").unwrap_or_default();
            let last_sync_summary = db.get_setting("camera_last_sync_summary").unwrap_or_default();
            (
                StatusCode::OK,
                Json(json!({
                    "cameras": cameras,
                    "count": cameras.len(),
                    "last_sync_at": last_sync_at,
                    "last_sync_summary": last_sync_summary,
                })),
            )
                .into_response()
        }
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_create_camera(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: CreateCameraRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };
    if !is_valid_kr_coord(payload.lat, payload.lng) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "대한민국 좌표 범위를 벗어났습니다." })),
        )
            .into_response();
    }
    let uname = db.get_username_by_id(user_id);
    match db.create_rear_camera(user_id, &uname, &payload) {
        Ok((camera, duplicate)) => (
            if duplicate { StatusCode::OK } else { StatusCode::CREATED },
            Json(json!({ "status": if duplicate { "duplicate" } else { "created" }, "duplicate": duplicate, "camera": camera })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_delete_camera_near(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: DeleteCameraNearRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };
    if !is_valid_kr_coord(payload.lat, payload.lng) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "대한민국 좌표 범위를 벗어났습니다." })),
        )
            .into_response();
    }
    let is_admin = db.is_user_admin(user_id);
    match db.delete_rear_camera_near(user_id, is_admin, payload.lat, payload.lng) {
        Ok(deleted) => (StatusCode::OK, Json(json!({ "status": "ok", "deleted": deleted }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_today_summary(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    match db.get_today_hud_summary(user_id) {
        Ok((today_net, today_deliveries, today_duration_sec, today_distance_km)) => (
            StatusCode::OK,
            Json(json!({
                "today_net": today_net,
                "today_deliveries": today_deliveries,
                "today_duration_sec": today_duration_sec,
                "today_distance_km": today_distance_km
            })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_dashboard(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Query(query): Query<ListQuery>,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let start_ref = query.start_date.as_deref().filter(|s| !s.trim().is_empty());
    let end_ref = query.end_date.as_deref().filter(|s| !s.trim().is_empty());
    if let Some(s) = start_ref {
        if chrono::NaiveDate::parse_from_str(s.trim(), "%Y-%m-%d").is_err() {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": "start_date 형식이 올바르지 않습니다." }))).into_response();
        }
    }
    if let Some(e) = end_ref {
        if chrono::NaiveDate::parse_from_str(e.trim(), "%Y-%m-%d").is_err() {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": "end_date 형식이 올바르지 않습니다." }))).into_response();
        }
    }

    let summary = match db.get_summary(user_id, &query) {
        Ok(s) => s,
        Err(err) => return internal_error(err),
    };
    let mut earnings = match db.list_earnings(user_id, &query) {
        Ok(v) => v,
        Err(err) => return internal_error(err),
    };
    earnings.truncate(400);

    let (mut fuel_logs, fuel_summary) = match db.list_fuel_logs(user_id, start_ref, end_ref) {
        Ok(v) => v,
        Err(err) => return internal_error(err),
    };
    fuel_logs.truncate(150);

    let (mut maintenance_logs, maint_summary) = match db.list_maintenance_logs(user_id, start_ref, end_ref) {
        Ok(v) => v,
        Err(err) => return internal_error(err),
    };
    maintenance_logs.truncate(100);

    let (mut rides, ride_summary) = match db.list_ride_sessions(user_id, start_ref, end_ref) {
        Ok(v) => v,
        Err(err) => return internal_error(err),
    };
    rides.truncate(150);
    for r in &mut rides {
        r.track_json.clear();
        r.events_json.clear();
    }

    let tax_settings = match db.get_tax_settings(user_id) {
        Ok(t) => t,
        Err(err) => return internal_error(err),
    };

    (
        StatusCode::OK,
        Json(json!({
            "summary": summary,
            "fuel_summary": fuel_summary,
            "maint_summary": maint_summary,
            "ride_summary": ride_summary,
            "tax_settings": tax_settings,
            "earnings": earnings,
            "fuel_logs": fuel_logs,
            "maintenance_logs": maintenance_logs,
            "rides": rides
        })),
    )
        .into_response()
}

pub async fn webhook_create_earning(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: CreateEarningRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    if chrono::NaiveDate::parse_from_str(payload.work_date.trim(), "%Y-%m-%d").is_err() {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "work_date는 YYYY-MM-DD 형식이어야 합니다." }))).into_response();
    }
    if payload.delivery_count < 0 || payload.base_pay < 0 || payload.promo_pay < 0 || payload.deduction < 0 || payload.work_minutes < 0 {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "금액·건수는 음수일 수 없습니다." }))).into_response();
    }
    match db.create_earning(user_id, &payload) {
        Ok(entry) => (StatusCode::CREATED, Json(json!({ "status": "created", "entry": entry }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_create_fuel_entry(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: CreateFuelRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    if chrono::NaiveDate::parse_from_str(payload.fuel_date.trim(), "%Y-%m-%d").is_err() {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "fuel_date는 YYYY-MM-DD 형식이어야 합니다." }))).into_response();
    }
    if payload.total_cost <= 0 {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "주유 금액은 0보다 커야 합니다." }))).into_response();
    }
    match db.create_fuel_log(user_id, &payload) {
        Ok(log) => (StatusCode::CREATED, Json(json!({ "status": "created", "fuel_log": log }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_create_maintenance(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: CreateMaintenanceRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    if chrono::NaiveDate::parse_from_str(payload.service_date.trim(), "%Y-%m-%d").is_err() {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "service_date는 YYYY-MM-DD 형식이어야 합니다." }))).into_response();
    }
    if payload.item_name.trim().is_empty() || payload.cost < 0 {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "정비 항목명과 비용을 올바르게 입력해 주세요." }))).into_response();
    }
    match db.create_maintenance_log(user_id, &payload) {
        Ok(log) => (StatusCode::CREATED, Json(json!({ "status": "created", "log": log }))).into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn webhook_get_ride(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let session = match db.get_ride_session(user_id, id) {
        Ok(Some(s)) => s,
        Ok(None) => return (StatusCode::NOT_FOUND, Json(json!({ "error": "운행 기록을 찾을 수 없습니다." }))).into_response(),
        Err(err) => return internal_error(err),
    };
    let q = ListQuery {
        start_date: Some(session.work_date.clone()),
        end_date: Some(session.work_date.clone()),
        platform: None,
        search: None,
    };
    let (day_net, day_deliveries) = match db.get_summary(user_id, &q) {
        Ok(sum) => (sum.total_net, sum.total_deliveries),
        Err(_) => (0, 0),
    };
    (
        StatusCode::OK,
        Json(json!({
            "session": session,
            "day_net": day_net,
            "day_deliveries": day_deliveries
        })),
    )
        .into_response()
}

pub async fn webhook_get_rides_by_date(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Path(work_date): Path<String>,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let clean_date = work_date.trim().to_string();
    if chrono::NaiveDate::parse_from_str(&clean_date, "%Y-%m-%d").is_err() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "work_date는 YYYY-MM-DD 형식이어야 합니다." })),
        )
            .into_response();
    }
    let (mut sessions, _) = match db.list_ride_sessions(user_id, Some(&clean_date), Some(&clean_date)) {
        Ok(res) => res,
        Err(err) => return internal_error(err),
    };
    if sessions.is_empty() {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "해당 날짜의 운행 기록이 없습니다." })),
        )
            .into_response();
    }
    sessions.sort_by(|a, b| {
        let sa = if a.started_at.is_empty() { "99:99" } else { a.started_at.as_str() };
        let sb = if b.started_at.is_empty() { "99:99" } else { b.started_at.as_str() };
        sa.cmp(sb).then(a.id.cmp(&b.id))
    });
    let q = ListQuery {
        start_date: Some(clean_date.clone()),
        end_date: Some(clean_date.clone()),
        platform: None,
        search: None,
    };
    let (day_net, day_deliveries) = match db.get_summary(user_id, &q) {
        Ok(sum) => (sum.total_net, sum.total_deliveries),
        Err(_) => (0, 0),
    };
    (
        StatusCode::OK,
        Json(json!({
            "work_date": clean_date,
            "sessions": sessions,
            "day_net": day_net,
            "day_deliveries": day_deliveries
        })),
    )
        .into_response()
}

fn tile_center_lat_lng(z: u32, x: u32, y: u32) -> (f64, f64) {
    let n = (1u64 << z) as f64;
    let lng = ((x as f64 + 0.5) / n) * 360.0 - 180.0;
    let lat_rad = (std::f64::consts::PI * (1.0 - 2.0 * (y as f64 + 0.5) / n))
        .sinh()
        .atan();
    (lat_rad.to_degrees(), lng)
}

static TILE_CACHE_WRITES: AtomicUsize = AtomicUsize::new(0);
const MAX_TILE_CACHE_WRITES: usize = 15_000;

pub async fn proxy_map_tile(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    Path((z, x, y_raw)): Path<(u32, u32, String)>,
) -> impl IntoResponse {
    // 웹 세션 쿠키 또는 Bearer Webhook 토큰 인증 필수 (Default-Deny)
    let auth_user_id: Option<i64> = if let Ok(u) = require_user(&db, &headers) {
        Some(u.id)
    } else if let Some(tok) = extract_bearer_or_header_token(&headers) {
        db.find_user_id_by_webhook_token(tok).ok().flatten()
    } else {
        None
    };
    let Some(uid) = auth_user_id else {
        return (StatusCode::UNAUTHORIZED, Json(json!({ "error": "인증이 필요합니다." }))).into_response();
    };
    if !limiter.allow(&format!("tile:{}", uid)) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "지도 타일 요청이 너무 많습니다." })),
        )
            .into_response();
    }

    let y_str = y_raw.trim_end_matches(".png");
    let y: u32 = match y_str.parse() {
        Ok(v) => v,
        Err(_) => return StatusCode::BAD_REQUEST.into_response(),
    };
    if !(10..=18).contains(&z) {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let max_coord = 1u32 << z;
    if x >= max_coord || y >= max_coord {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let (lat, lng) = tile_center_lat_lng(z, x, y);
    if !(32.0..=39.5).contains(&lat) || !(123.5..=132.8).contains(&lng) {
        return StatusCode::BAD_REQUEST.into_response();
    }

    let vworld_key = std::env::var("VWORLD_API_KEY").ok().map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    let candidates: Vec<(&'static str, String)> = match &vworld_key {
        Some(key) => vec![
            (
                "vworld",
                format!("https://api.vworld.kr/req/wmts/1.0.0/{}/Base/{}/{}/{}.png", key, z, y, x),
            ),
            (
                "osm",
                format!("https://tile.openstreetmap.org/{}/{}/{}.png", z, x, y),
            ),
        ],
        None => vec![(
            "osm",
            format!("https://tile.openstreetmap.org/{}/{}/{}.png", z, x, y),
        )],
    };

    let db_path = std::env::var("DATABASE_PATH").unwrap_or_else(|_| "data/earnings.db".to_string());
    let base_dir = std::path::Path::new(&db_path)
        .parent()
        .unwrap_or_else(|| std::path::Path::new("data"));

    let primary_provider = candidates[0].0;
    let primary_dir = base_dir.join("tile_cache").join(primary_provider).join(z.to_string()).join(x.to_string());
    let primary_file = primary_dir.join(format!("{}.png", y));

    if let Ok(bytes) = tokio::fs::read(&primary_file).await {
        if bytes.len() > 8 && &bytes[0..4] == b"\x89PNG" {
            return (
                StatusCode::OK,
                [
                    (header::CONTENT_TYPE, "image/png"),
                    (header::CACHE_CONTROL, "private, max-age=604800"),
                    (header::HeaderName::from_static("x-map-attribution"), primary_provider),
                ],
                bytes,
            )
                .into_response();
        }
    }

    let client = match reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(8))
        .user_agent("yhlee-delivery-dashboard/1.7 (https://delivery.yhlee.cloud)")
        .build()
    {
        Ok(c) => c,
        Err(_) => return StatusCode::BAD_GATEWAY.into_response(),
    };

    for (provider, upstream_url) in candidates {
        let mut req = client.get(&upstream_url);
        if provider == "vworld" {
            req = req.header(header::REFERER, "https://delivery.yhlee.cloud/");
        }
        let resp = match req.send().await {
            Ok(r) if r.status().is_success() => r,
            _ => continue,
        };
        let bytes = match resp.bytes().await {
            Ok(b) if b.len() > 8 && b.len() <= 262_144 && &b[0..4] == b"\x89PNG" => b.to_vec(),
            _ => continue,
        };
        if TILE_CACHE_WRITES.load(Ordering::Relaxed) < MAX_TILE_CACHE_WRITES {
            let cache_dir = base_dir.join("tile_cache").join(provider).join(z.to_string()).join(x.to_string());
            let cache_file = cache_dir.join(format!("{}.png", y));
            if tokio::fs::create_dir_all(&cache_dir).await.is_ok()
                && tokio::fs::write(&cache_file, &bytes).await.is_ok()
            {
                TILE_CACHE_WRITES.fetch_add(1, Ordering::Relaxed);
            }
        }

        return (
            StatusCode::OK,
            [
                (header::CONTENT_TYPE, "image/png"),
                (header::CACHE_CONTROL, "private, max-age=604800"),
                (header::HeaderName::from_static("x-map-attribution"), provider),
            ],
            bytes,
        )
            .into_response();
    }

    StatusCode::BAD_GATEWAY.into_response()
}

// ---- Activity Logs & Cycle Analytics Handlers ----

fn format_duration_korean(sec: i64) -> String {
    if sec <= 0 {
        return String::new();
    }
    let h = sec / 3600;
    let m = (sec % 3600) / 60;
    let s = sec % 60;
    if h > 0 && m > 0 {
        format!("{}시간 {}분", h, m)
    } else if h > 0 {
        format!("{}시간", h)
    } else if m > 0 && s > 0 {
        format!("{}분 {}초", m, s)
    } else if m > 0 {
        format!("{}분", m)
    } else {
        format!("{}초", s)
    }
}

pub async fn list_activity_logs(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(query): Query<ActivityLogQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.list_activity_logs(user.id, &query) {
        Ok((items, summary)) => (
            StatusCode::OK,
            Json(json!({ "items": items, "summary": summary })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn create_activity_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Json(payload): Json<ActivityLogItemInput>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    if payload.message.trim().is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "활동 로그 내용을 입력해 주세요." })),
        )
            .into_response();
    }
    match db.insert_activity_log(user.id, &payload) {
        Ok((log, duplicate)) => (
            if duplicate { StatusCode::OK } else { StatusCode::CREATED },
            Json(json!({ "item": log, "duplicate": duplicate })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn delete_activity_log(
    State(db): State<Database>,
    headers: HeaderMap,
    Path(id): Path<i64>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match db.delete_activity_log(user.id, id) {
        Ok(true) => (StatusCode::OK, Json(json!({ "deleted": true }))).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "활동 로그를 찾을 수 없습니다." })),
        )
            .into_response(),
        Err(err) => internal_error(err),
    }
}

pub async fn export_activity_logs_csv(
    State(db): State<Database>,
    headers: HeaderMap,
    Query(mut query): Query<ActivityLogQuery>,
) -> impl IntoResponse {
    let user = match require_user(&db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    query.limit = Some(3000);
    let (items, _) = match db.list_activity_logs(user.id, &query) {
        Ok(v) => v,
        Err(err) => return internal_error(err),
    };

    let mut wtr = csv::Writer::from_writer(Vec::new());
    let _ = wtr.write_record([
        "날짜",
        "발생시각",
        "구분",
        "플랫폼",
        "주문번호",
        "매장명",
        "사이클번호",
        "건수",
        "거리(km)",
        "소요시간(초)",
        "소요시간",
        "조리대기(초)",
        "가격(원)",
        "제시금액(원)",
        "차액(원)",
        "km당단가(원)",
        "시급환산(원)",
        "시작시각",
        "종료시각",
        "후속콜",
        "상세내용",
    ]);
    for item in items {
        let diff_won = if item.expected_fee_won > 0 && item.fee_won > 0 {
            Some(item.fee_won - item.expected_fee_won)
        } else {
            None
        };
        let won_per_km = if item.fee_won > 0 && item.cycle_distance_km >= 0.1 {
            Some(((item.fee_won as f64) / item.cycle_distance_km).round() as i64)
        } else {
            None
        };
        let hourly = if item.fee_won > 0 && item.cycle_duration_sec >= 60 {
            Some((item.fee_won * 3600) / item.cycle_duration_sec)
        } else {
            None
        };
        let _ = wtr.write_record([
            sanitize_csv_cell(&item.work_date),
            sanitize_csv_cell(&item.occurred_at),
            sanitize_csv_cell(&item.category),
            sanitize_csv_cell(&item.platform),
            sanitize_csv_cell(&item.order_code),
            sanitize_csv_cell(&item.store_name),
            if item.cycle_seq > 0 { item.cycle_seq.to_string() } else { String::new() },
            if item.cycle_orders > 0 { item.cycle_orders.to_string() } else { String::new() },
            if item.cycle_distance_km > 0.0 || matches!(item.category.as_str(), "사이클" | "픽업" | "완료") {
                format!("{:.2}", item.cycle_distance_km)
            } else {
                String::new()
            },
            if item.cycle_duration_sec > 0 { item.cycle_duration_sec.to_string() } else { String::new() },
            format_duration_korean(item.cycle_duration_sec),
            if item.cook_wait_sec > 0 { item.cook_wait_sec.to_string() } else { String::new() },
            if item.fee_won > 0 { item.fee_won.to_string() } else { String::new() },
            if item.expected_fee_won > 0 { item.expected_fee_won.to_string() } else { String::new() },
            diff_won.map(|d| d.to_string()).unwrap_or_default(),
            won_per_km.map(|v| v.to_string()).unwrap_or_default(),
            hourly.map(|v| v.to_string()).unwrap_or_default(),
            sanitize_csv_cell(&item.start_clock),
            sanitize_csv_cell(&item.end_clock),
            if item.next_anchored { "Y".to_string() } else { String::new() },
            sanitize_csv_cell(&item.message),
        ]);
    }
    let bytes = wtr.into_inner().unwrap_or_default();
    let mut bom_bytes = vec![0xEF, 0xBB, 0xBF];
    bom_bytes.extend_from_slice(&bytes);

    (
        [
            (header::CONTENT_TYPE, "text/csv; charset=utf-8"),
            (
                header::CONTENT_DISPOSITION,
                "attachment; filename=\"delivery-activity-logs.csv\"",
            ),
        ],
        bom_bytes,
    )
        .into_response()
}

pub async fn webhook_activity_logs(
    State((db, limiter)): State<(Database, RateLimiter)>,
    headers: HeaderMap,
    raw_body: String,
) -> impl IntoResponse {
    let user_id = match authenticate_webhook_user(&db, &limiter, &headers) {
        Ok(uid) => uid,
        Err(resp) => return resp,
    };
    let payload: ActivityLogWebhookRequest = match parse_webhook_json(&raw_body) {
        Ok(p) => p,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };
    if payload.items.is_empty() || payload.items.len() > 100 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "활동 로그는 한 번에 1~100건까지 전송할 수 있습니다." })),
        )
            .into_response();
    }
    let mut added = 0usize;
    let mut skipped = 0usize;
    for item in &payload.items {
        match db.insert_activity_log(user_id, item) {
            Ok((Some(_), false)) => added += 1,
            Ok(_) => skipped += 1,
            Err(err) => return internal_error(err),
        }
    }
    let status = if added > 0 { "created" } else { "duplicate" };
    (
        if added > 0 { StatusCode::CREATED } else { StatusCode::OK },
        Json(ActivityLogWebhookResponse {
            status: status.to_string(),
            duplicate: added == 0,
            added,
            skipped,
            reason: if added > 0 {
                Some(format!("활동 로그 {}건 저장", added))
            } else {
                Some("중복 활동 로그 건너뜀".to_string())
            },
        }),
    )
        .into_response()
}
