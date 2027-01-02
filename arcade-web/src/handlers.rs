use std::path::{Path, PathBuf};

use axum::{
    body::Body,
    extract::{Path as AxumPath, Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{AppendHeaders, Html, IntoResponse, Redirect, Response},
    Json,
};
use serde::Deserialize;
use serde_json::json;
use tokio_util::io::ReaderStream;

use crate::catalog::scan_roms_directory;
use crate::db::{Database, UserPublic};
use crate::security::{
    constant_time_eq, extract_session_token, extract_sso_state_cookie, generate_token,
    hash_password, percent_encode_query, safe_resolve_under, session_cookie_header,
    sso_state_cookie_header, validate_password_policy, validate_username, verify_password,
    RateLimiter, SESSION_TTL_SECS, SSO_STATE_TTL_SECS,
};

const INDEX_HTML: &str = include_str!("../static/index.html");
const STYLES_CSS: &str = include_str!("../static/styles.css");
const APP_JS: &str = include_str!("../static/app.js");
const PLAYER_HTML: &str = include_str!("../static/player.html");
const PLAYER_JS: &str = include_str!("../static/player.js");

#[derive(Clone)]
pub struct AppState {
    pub db: Database,
    pub limiter: RateLimiter,
    pub roms_dir: PathBuf,
    pub media_dir: PathBuf,
    pub emulatorjs_dir: PathBuf,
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

pub async fn serve_player_html(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&state.db, &headers) {
        return resp;
    }
    (
        [(header::CACHE_CONTROL, "no-store, must-revalidate")],
        Html(PLAYER_HTML),
    )
        .into_response()
}

pub async fn serve_player_js(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&state.db, &headers) {
        return resp;
    }
    (
        [
            (header::CONTENT_TYPE, "application/javascript; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store, must-revalidate"),
        ],
        PLAYER_JS,
    )
        .into_response()
}

pub async fn health() -> impl IntoResponse {
    (StatusCode::OK, Json(json!({ "status": "ok" })))
}

fn db_err(err: rusqlite::Error) -> Response {
    eprintln!("Arcade DB error: {}", err);
    (
        StatusCode::INTERNAL_SERVER_ERROR,
        Json(json!({ "error": "서버 내부 오류가 발생했습니다." })),
    )
        .into_response()
}

fn client_key(headers: &HeaderMap) -> String {
    headers
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.split(',').next().unwrap_or(s).trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "local".to_string())
}

fn require_user(db: &Database, headers: &HeaderMap) -> Result<UserPublic, Response> {
    let token = extract_session_token(headers).ok_or_else(|| {
        (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "로그인이 필요합니다." })),
        )
            .into_response()
    })?;
    match db.get_user_by_session(&token) {
        Ok(Some(u)) => Ok(u),
        Ok(None) => Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "세션이 만료되었거나 유효하지 않습니다." })),
        )
            .into_response()),
        Err(err) => Err(db_err(err)),
    }
}

fn require_admin(db: &Database, headers: &HeaderMap) -> Result<UserPublic, Response> {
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

// ---- Auth Handlers ----

#[derive(Deserialize)]
pub struct AuthPayload {
    pub username: String,
    pub password: String,
}

#[derive(Deserialize)]
pub struct RegisterPayload {
    pub username: String,
    pub password: String,
    #[serde(default)]
    pub full_name: String,
    #[serde(default)]
    pub phone: String,
    #[serde(default)]
    pub privacy_agreed: bool,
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

pub async fn auth_me(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    let has_users = state.db.count_users().unwrap_or(0) > 0;
    match require_user(&state.db, &headers) {
        Ok(user) => {
            let pending_users = if user.role == "admin" {
                state.db.count_pending_users().unwrap_or(0)
            } else {
                0
            };
            (
                StatusCode::OK,
                Json(json!({
                    "authenticated": true,
                    "has_users": has_users,
                    "pending_users": pending_users,
                    "user": user
                })),
            )
                .into_response()
        }
        Err(_) => (
            StatusCode::OK,
            Json(json!({ "authenticated": false, "has_users": has_users })),
        )
            .into_response(),
    }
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
    #[serde(default)]
    role: String,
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
    let client_id = std::env::var("SSO_CLIENT_ID").unwrap_or_else(|_| "arcade".to_string());
    let redirect_uri = std::env::var("SSO_REDIRECT_URI")
        .unwrap_or_else(|_| "https://arcade.yhlee.cloud/api/auth/sso/callback".to_string());

    let csrf_state = generate_token();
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
    State(state): State<AppState>,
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
            [sso_state_cookie_header(&headers, "", 0)],
            Redirect::to("/?sso_error=expired"),
        )
            .into_response();
    };
    if !constant_time_eq(&expected_state, &q.state) {
        return (
            [sso_state_cookie_header(&headers, "", 0)],
            Redirect::to("/?sso_error=expired"),
        )
            .into_response();
    }

    let exchange_url = std::env::var("SSO_EXCHANGE_URL")
        .unwrap_or_else(|_| "http://auth-sso:8088/internal/sso/exchange".to_string());
    let client_id = std::env::var("SSO_CLIENT_ID").unwrap_or_else(|_| "arcade".to_string());
    let redirect_uri = std::env::var("SSO_REDIRECT_URI")
        .unwrap_or_else(|_| "https://arcade.yhlee.cloud/api/auth/sso/callback".to_string());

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
            [sso_state_cookie_header(&headers, "", 0)],
            Redirect::to("/?sso_error=expired"),
        )
            .into_response();
    }

    let Ok(parsed) = resp.json::<SsoExchangeResp>().await else {
        return (
            [sso_state_cookie_header(&headers, "", 0)],
            Redirect::to("/?sso_error=failed"),
        )
            .into_response();
    };

    let uname = parsed.user.username.trim().to_ascii_lowercase();
    // Approved central yhlee.cloud mail/SSO users are automatically provisioned and approved,
    // while accounts explicitly marked `rejected` by the arcade admin remain blocked.
    let approved_user = match state.db.upsert_sso_user(&uname, &parsed.user.role) {
        Ok(Ok(u)) => u,
        Ok(Err(_)) => {
            return (
                [sso_state_cookie_header(&headers, "", 0)],
                Redirect::to("/?sso_error=rejected"),
            )
                .into_response();
        }
        Err(err) => return db_err(err),
    };

    match state.db.create_session(approved_user.id) {
        Ok(tok) => (
            AppendHeaders([
                session_cookie_header(&headers, &tok, SESSION_TTL_SECS),
                sso_state_cookie_header(&headers, "", 0),
            ]),
            Redirect::to("/"),
        )
            .into_response(),
        Err(err) => db_err(err),
    }
}

pub async fn auth_register(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<RegisterPayload>,
) -> impl IntoResponse {
    let ip_key = format!("reg:{}", client_key(&headers));
    if state.limiter.is_limited(&ip_key, 10) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "가입 요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }
    state.limiter.record(&ip_key);

    if state.db.count_pending_users().unwrap_or(0) >= 100 {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "가입 신청이 너무 많습니다. 관리자에게 문의해 주세요." })),
        )
            .into_response();
    }

    let raw_uname = payload
        .username
        .trim()
        .strip_suffix("@yhlee.cloud")
        .unwrap_or(payload.username.trim());
    let username = match validate_username(raw_uname) {
        Ok(u) => u,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    let full_name = match validate_full_name(&payload.full_name) {
        Ok(n) => n,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    let phone = match validate_and_normalize_phone(&payload.phone) {
        Ok(p) => p,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    if !payload.privacy_agreed {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "개인정보 수집 및 이용에 동의해 주셔야 가입 신청이 가능합니다." })),
        )
            .into_response();
    }
    if let Err(msg) = validate_password_policy(&payload.password) {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
    }
    let pw_owned = payload.password.clone();
    let password_hash = match tokio::task::spawn_blocking(move || hash_password(&pw_owned)).await {
        Ok(Ok(h)) => h,
        _ => {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "비밀번호 처리 중 오류가 발생했습니다." })),
            )
                .into_response();
        }
    };

    // First registered user becomes bootstrap admin; all subsequent users require admin approval
    let is_first = state.db.count_users().unwrap_or(1) == 0;
    let (role, status) = if is_first {
        ("admin", "approved")
    } else {
        ("user", "pending")
    };

    let user = match state
        .db
        .create_user(&username, &full_name, &phone, &password_hash, role, status)
    {
        Ok(u) => u,
        Err(err) => {
            if err.to_string().contains("UNIQUE") {
                return (
                    StatusCode::CONFLICT,
                    Json(json!({ "error": "이미 사용 중인 아이디입니다." })),
                )
                    .into_response();
            }
            return db_err(err);
        }
    };

    if is_first {
        if let Ok(tok) = state.db.create_session(user.id) {
            return (
                StatusCode::CREATED,
                [session_cookie_header(&headers, &tok, SESSION_TTL_SECS)],
                Json(json!({
                    "auto_login": true,
                    "user": user,
                    "message": "최초 관리자 계정이 생성되어 자동 로그인되었습니다."
                })),
            )
                .into_response();
        }
    }

    // Notify admin mailbox (triggers phone mail app push automatically)
    let notify_user = user.username.clone();
    let notify_name = user.full_name.clone();
    let notify_phone = user.phone.clone();
    let notify_agreed = user.privacy_agreed_at.clone();
    let notify_ip = client_key(&headers);
    if let Err(err) = crate::mail::send_signup_notification(
        &notify_user,
        &notify_name,
        &notify_phone,
        &notify_agreed,
        &notify_ip,
    )
    .await
    {
        eprintln!("[arcade-web] signup notify email failed for {}: {}", notify_user, err);
    }

    (
        StatusCode::CREATED,
        Json(json!({
            "auto_login": false,
            "message": "가입 신청이 접수되었습니다. 관리자 승인 후 로그인할 수 있습니다."
        })),
    )
        .into_response()
}

pub async fn auth_login(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<AuthPayload>,
) -> impl IntoResponse {
    let uname_raw = payload.username.trim().to_ascii_lowercase();
    let uname = uname_raw
        .strip_suffix("@yhlee.cloud")
        .unwrap_or(&uname_raw)
        .to_string();
    let user_key = format!("login_u:{}", uname);
    let ip_key = format!("login_ip:{}", client_key(&headers));

    if state.limiter.is_limited(&user_key, 10) || state.limiter.is_limited(&ip_key, 60) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "로그인 시도가 너무 많습니다. 1분 후 다시 시도하세요." })),
        )
            .into_response();
    }

    if payload.password.is_empty() || payload.password.len() > 128 {
        state.limiter.record(&ip_key);
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다." })),
        )
            .into_response();
    }

    let Some((user, hash)) = (match state.db.find_user_for_login(&uname) {
        Ok(pair) => pair,
        Err(err) => return db_err(err),
    }) else {
        state.limiter.record(&ip_key);
        if !uname.is_empty() {
            state.limiter.record(&user_key);
        }
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다." })),
        )
            .into_response();
    };

    if hash == "!sso-only!" {
        state.limiter.record(&ip_key);
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다. (메일 계정은 통합 로그인을 이용해 주세요.)" })),
        )
            .into_response();
    }

    let pw_check = payload.password.clone();
    let hash_check = hash.clone();
    let pw_ok = tokio::task::spawn_blocking(move || verify_password(&pw_check, &hash_check))
        .await
        .unwrap_or(false);
    if !pw_ok {
        state.limiter.record(&user_key);
        state.limiter.record(&ip_key);
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "아이디 또는 비밀번호가 올바르지 않습니다." })),
        )
            .into_response();
    }

    if user.status != "approved" {
        let msg = if user.status == "pending" {
            "관리자 승인 대기 중인 계정입니다."
        } else {
            "사용이 중지된 계정입니다."
        };
        return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
    }

    state.limiter.reset(&user_key);
    let pending_users = if user.role == "admin" {
        state.db.count_pending_users().unwrap_or(0)
    } else {
        0
    };
    match state.db.create_session(user.id) {
        Ok(tok) => (
            StatusCode::OK,
            [session_cookie_header(&headers, &tok, SESSION_TTL_SECS)],
            Json(json!({ "user": user, "pending_users": pending_users })),
        )
            .into_response(),
        Err(err) => db_err(err),
    }
}

pub async fn auth_logout(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Some(tok) = extract_session_token(&headers) {
        let _ = state.db.delete_session(&tok);
    }
    (
        StatusCode::OK,
        [session_cookie_header(&headers, "", 0)],
        Json(json!({ "logged_out": true })),
    )
}

// ---- Protected Library & Streaming Handlers ----

#[derive(Deserialize)]
pub struct GamesQuery {
    pub q: Option<String>,
    pub genre: Option<String>,
    pub core: Option<String>,
    pub fav: Option<bool>,
    pub hidden: Option<bool>,
    pub sort: Option<String>,
}

pub async fn list_games(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<GamesQuery>,
) -> impl IntoResponse {
    let user = match require_user(&state.db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    let include_hidden = query.hidden.unwrap_or(false) && user.role == "admin";
    let sort_recent = query.sort.as_deref() == Some("recent");
    match state.db.list_games(
        user.id,
        &state.media_dir,
        query.q.as_deref(),
        query.genre.as_deref(),
        query.core.as_deref(),
        query.fav.unwrap_or(false),
        include_hidden,
        sort_recent,
    ) {
        Ok(games) => (StatusCode::OK, Json(json!({ "games": games }))).into_response(),
        Err(err) => db_err(err),
    }
}

pub async fn library_stats(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    let user = match require_user(&state.db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match state.db.get_stats(user.id) {
        Ok(stats) => (StatusCode::OK, Json(json!(stats))).into_response(),
        Err(err) => db_err(err),
    }
}

pub async fn toggle_favorite(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(id): AxumPath<i64>,
) -> impl IntoResponse {
    let user = match require_user(&state.db, &headers) {
        Ok(u) => u,
        Err(resp) => return resp,
    };
    match state.db.toggle_favorite(user.id, id) {
        Ok(is_favorite) => (StatusCode::OK, Json(json!({ "is_favorite": is_favorite }))).into_response(),
        Err(err) => db_err(err),
    }
}

pub async fn record_played(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(id): AxumPath<i64>,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&state.db, &headers) {
        return resp;
    }
    match state.db.record_play(id) {
        Ok(()) => (StatusCode::OK, Json(json!({ "ok": true }))).into_response(),
        Err(err) => db_err(err),
    }
}

async fn stream_rom_by_id(state: &AppState, headers: &HeaderMap, id: i64) -> Response {
    if let Err(resp) = require_user(&state.db, headers) {
        return resp;
    }
    let Some((rel_path, _)) = (match state.db.get_game_rel_path(id) {
        Ok(v) => v,
        Err(err) => return db_err(err),
    }) else {
        return (StatusCode::NOT_FOUND, Json(json!({ "error": "게임을 찾을 수 없습니다." }))).into_response();
    };

    let Some(full_path) = safe_resolve_under(&state.roms_dir, &rel_path) else {
        return (StatusCode::NOT_FOUND, Json(json!({ "error": "ROM 파일을 찾을 수 없습니다." }))).into_response();
    };

    let rom_filename = Path::new(&rel_path)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("game.zip")
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
        .collect::<String>();

    let file = match tokio::fs::File::open(&full_path).await {
        Ok(f) => f,
        Err(_) => {
            return (StatusCode::NOT_FOUND, Json(json!({ "error": "ROM 읽기 실패" })))
                .into_response()
        }
    };
    let file_len = match file.metadata().await {
        Ok(m) => m.len(),
        Err(_) => {
            return (StatusCode::NOT_FOUND, Json(json!({ "error": "ROM 읽기 실패" })))
                .into_response()
        }
    };

    let mut resp_headers = HeaderMap::new();
    resp_headers.insert(
        header::CONTENT_TYPE,
        header::HeaderValue::from_static("application/octet-stream"),
    );
    resp_headers.insert(
        header::CONTENT_LENGTH,
        header::HeaderValue::from(file_len),
    );
    resp_headers.insert(
        header::CACHE_CONTROL,
        header::HeaderValue::from_static("private, no-store"),
    );
    resp_headers.insert(
        header::X_CONTENT_TYPE_OPTIONS,
        header::HeaderValue::from_static("nosniff"),
    );
    if let Ok(val) = header::HeaderValue::from_str(&rom_filename) {
        resp_headers.insert(header::HeaderName::from_static("x-rom-filename"), val);
    }

    let stream = ReaderStream::with_capacity(file, 64 * 1024);
    let body = Body::from_stream(stream);
    (StatusCode::OK, resp_headers, body).into_response()
}

pub async fn stream_rom(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(id): AxumPath<i64>,
) -> impl IntoResponse {
    stream_rom_by_id(&state, &headers, id).await
}

pub async fn stream_rom_named(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath((id, _filename)): AxumPath<(i64, String)>,
) -> impl IntoResponse {
    stream_rom_by_id(&state, &headers, id).await
}

pub async fn stream_bios(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(name): AxumPath<String>,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&state.db, &headers) {
        return resp;
    }
    let normalized = name
        .strip_suffix(".zip")
        .or_else(|| name.strip_suffix(".ZIP"))
        .unwrap_or(&name);
    let Some(rel_path) = (match state.db.get_bios_rel_path(normalized) {
        Ok(v) => v,
        Err(err) => return db_err(err),
    }) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some(full_path) = safe_resolve_under(&state.roms_dir, &rel_path) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let file = match tokio::fs::File::open(&full_path).await {
        Ok(f) => f,
        Err(_) => return StatusCode::NOT_FOUND.into_response(),
    };
    let file_len = match file.metadata().await {
        Ok(m) => m.len(),
        Err(_) => return StatusCode::NOT_FOUND.into_response(),
    };

    let mut resp_headers = HeaderMap::new();
    resp_headers.insert(
        header::CONTENT_TYPE,
        header::HeaderValue::from_static("application/octet-stream"),
    );
    resp_headers.insert(
        header::CONTENT_LENGTH,
        header::HeaderValue::from(file_len),
    );
    resp_headers.insert(
        header::CACHE_CONTROL,
        header::HeaderValue::from_static("private, no-store"),
    );
    resp_headers.insert(
        header::X_CONTENT_TYPE_OPTIONS,
        header::HeaderValue::from_static("nosniff"),
    );

    let stream = ReaderStream::with_capacity(file, 64 * 1024);
    let body = Body::from_stream(stream);
    (StatusCode::OK, resp_headers, body).into_response()
}

pub async fn stream_media(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath((id, kind)): AxumPath<(i64, String)>,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&state.db, &headers) {
        return resp;
    }
    let folder = match kind.as_str() {
        "snap" => "snaps",
        "title" => "titles",
        _ => return StatusCode::BAD_REQUEST.into_response(),
    };
    let Some((rel_path, _)) = (match state.db.get_game_rel_path(id) {
        Ok(v) => v,
        Err(err) => return db_err(err),
    }) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let stem = Path::new(&rel_path)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("");

    for (ext, mime) in [("png", "image/png"), ("jpg", "image/jpeg"), ("webp", "image/webp")] {
        let candidate = format!("{}/{}.{}", folder, stem, ext);
        if let Some(full) = safe_resolve_under(&state.media_dir, &candidate) {
            if let Ok(bytes) = tokio::fs::read(&full).await {
                return (
                    StatusCode::OK,
                    [
                        (header::CONTENT_TYPE, mime),
                        (header::CACHE_CONTROL, "private, max-age=3600"),
                        (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
                    ],
                    bytes,
                )
                    .into_response();
            }
        }
    }
    StatusCode::NOT_FOUND.into_response()
}

pub async fn serve_emulatorjs(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(rel_path): AxumPath<String>,
) -> impl IntoResponse {
    if let Err(resp) = require_user(&state.db, &headers) {
        return resp;
    }
    let Some(full_path) = safe_resolve_under(&state.emulatorjs_dir, &rel_path) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let ext = full_path.extension().and_then(|e| e.to_str()).unwrap_or("");
    let mime = match ext {
        "js" => "application/javascript; charset=utf-8",
        "css" => "text/css; charset=utf-8",
        "json" => "application/json; charset=utf-8",
        "wasm" => "application/wasm",
        "data" | "7z" | "zip" => "application/octet-stream",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        _ => "application/octet-stream",
    };
    let cache_control = match ext {
        "js" | "css" => "private, no-cache",
        _ => "private, max-age=86400",
    };
    match tokio::fs::read(&full_path).await {
        Ok(bytes) => (
            StatusCode::OK,
            [
                (header::CONTENT_TYPE, mime),
                (header::CACHE_CONTROL, cache_control),
                (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
            ],
            bytes,
        )
            .into_response(),
        Err(_) => StatusCode::NOT_FOUND.into_response(),
    }
}

// ---- Admin Handlers ----

pub async fn admin_scan(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Err(resp) = require_admin(&state.db, &headers) {
        return resp;
    }
    let roms_dir = state.roms_dir.clone();
    let scanned = tokio::task::spawn_blocking(move || scan_roms_directory(&roms_dir))
        .await
        .unwrap_or_default();
    match state.db.sync_scanned_roms(&scanned) {
        Ok((visible, hidden, bios)) => (
            StatusCode::OK,
            Json(json!({
                "total": scanned.len(),
                "visible": visible,
                "hidden": hidden,
                "bios": bios
            })),
        )
            .into_response(),
        Err(err) => db_err(err),
    }
}

#[derive(Deserialize)]
pub struct UpdateGamePayload {
    pub title_ko: Option<String>,
    pub genre: Option<String>,
    pub core: Option<String>,
    pub is_hidden: Option<bool>,
}

pub async fn admin_update_game(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(id): AxumPath<i64>,
    Json(payload): Json<UpdateGamePayload>,
) -> impl IntoResponse {
    if let Err(resp) = require_admin(&state.db, &headers) {
        return resp;
    }
    match state.db.update_game_meta(
        id,
        payload.title_ko.as_deref(),
        payload.genre.as_deref(),
        payload.core.as_deref(),
        payload.is_hidden,
    ) {
        Ok(true) => (StatusCode::OK, Json(json!({ "updated": true }))).into_response(),
        Ok(false) => (StatusCode::NOT_FOUND, Json(json!({ "error": "게임을 찾을 수 없습니다." }))).into_response(),
        Err(err) => db_err(err),
    }
}

pub async fn admin_list_users(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Err(resp) = require_admin(&state.db, &headers) {
        return resp;
    }
    match state.db.list_users() {
        Ok(users) => (StatusCode::OK, Json(json!({ "users": users }))).into_response(),
        Err(err) => db_err(err),
    }
}

#[derive(Deserialize)]
pub struct UserStatusPayload {
    pub status: String,
}

pub async fn admin_set_user_status(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(id): AxumPath<i64>,
    Json(payload): Json<UserStatusPayload>,
) -> impl IntoResponse {
    let admin = match require_admin(&state.db, &headers) {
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
    if !matches!(payload.status.as_str(), "approved" | "rejected" | "pending") {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효하지 않은 상태값입니다." })),
        )
            .into_response();
    }
    match state.db.set_user_status(id, &payload.status) {
        Ok(true) => (StatusCode::OK, Json(json!({ "updated": true }))).into_response(),
        Ok(false) => (StatusCode::NOT_FOUND, Json(json!({ "error": "사용자를 찾을 수 없습니다." }))).into_response(),
        Err(err) => db_err(err),
    }
}
