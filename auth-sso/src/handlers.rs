use std::path::PathBuf;

use axum::{
    extract::{Path as AxumPath, Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{Html, IntoResponse, Redirect, Response},
    Json,
};
use serde::Deserialize;
use serde_json::json;
use url::Url;

use crate::db::{Database, SsoUser};
use crate::security::{
    constant_time_eq, extract_session_token, get_dovecot_user_cred_fingerprint, is_valid_state,
    lookup_client, sanitize_next_path, session_cookie_header, verify_dovecot_credentials,
    RateLimiter, SESSION_TTL_SECS,
};

const INDEX_HTML: &str = include_str!("../static/index.html");
const STYLES_CSS: &str = include_str!("../static/styles.css");
const APP_JS: &str = include_str!("../static/app.js");
const PREVIEW_DELIVERY_PNG: &[u8] = include_bytes!("../static/previews/delivery.png");
const PREVIEW_WEBMAIL_PNG: &[u8] = include_bytes!("../static/previews/webmail.png");
const PREVIEW_OMOK_PNG: &[u8] = include_bytes!("../static/previews/omok.png");
const PREVIEW_JANGGI_PNG: &[u8] = include_bytes!("../static/previews/janggi.png");
const PREVIEW_CHESS_PNG: &[u8] = include_bytes!("../static/previews/chess.png");

#[derive(Clone)]
pub struct AppState {
    pub db: Database,
    pub limiter: RateLimiter,
    pub dovecot_users_path: PathBuf,
    pub mail_domain: String,
    pub admin_users: Vec<String>,
    pub internal_secret: String,
}

fn client_ip(headers: &HeaderMap) -> String {
    headers
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.split(',').next().unwrap_or(s).trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "local".to_string())
}

fn current_user(state: &AppState, headers: &HeaderMap) -> Option<SsoUser> {
    let tok = extract_session_token(headers)?;
    let (mut user, stored_fp) = state.db.get_session(&tok).ok().flatten()?;
    // Verify live account existence & password hash fingerprint in /var/mail/dovecot-users
    // so deleted accounts or password changes immediately revoke all SSO sessions.
    let live_fp = get_dovecot_user_cred_fingerprint(&state.dovecot_users_path, &user.username);
    match live_fp {
        Some(ref fp) if !stored_fp.is_empty() && constant_time_eq(stored_fp.as_bytes(), fp.as_bytes()) => {
            user.role = if state.admin_users.iter().any(|a| a == &user.username) {
                "admin".to_string()
            } else {
                "user".to_string()
            };
            Some(user)
        }
        _ => {
            let _ = state.db.delete_session(&tok);
            None
        }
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

pub async fn serve_preview_image(AxumPath(name): AxumPath<String>) -> Response {
    let bytes: &'static [u8] = match name.as_str() {
        "delivery.png" => PREVIEW_DELIVERY_PNG,
        "webmail.png" => PREVIEW_WEBMAIL_PNG,
        "omok.png" => PREVIEW_OMOK_PNG,
        "janggi.png" => PREVIEW_JANGGI_PNG,
        "chess.png" => PREVIEW_CHESS_PNG,
        _ => return StatusCode::NOT_FOUND.into_response(),
    };
    (
        [
            (header::CONTENT_TYPE, "image/png"),
            (header::CACHE_CONTROL, "public, max-age=3600"),
        ],
        bytes,
    )
        .into_response()
}

pub async fn health() -> impl IntoResponse {
    (StatusCode::OK, Json(json!({ "status": "ok" })))
}

pub async fn api_me(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Some(user) = current_user(&state, &headers) {
        (
            StatusCode::OK,
            Json(json!({
                "authenticated": true,
                "user": user
            })),
        )
    } else {
        (
            StatusCode::OK,
            Json(json!({
                "authenticated": false
            })),
        )
    }
}

#[derive(Deserialize)]
pub struct LoginPayload {
    pub username: String,
    pub password: String,
    pub next: Option<String>,
}

pub async fn api_login(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<LoginPayload>,
) -> impl IntoResponse {
    let raw_user = payload.username.trim().to_ascii_lowercase();
    let user_key = format!("sso_u:{}", raw_user);
    let ip_key = format!("sso_ip:{}", client_ip(&headers));

    if state.limiter.is_limited(&user_key, 10) || state.limiter.is_limited(&ip_key, 60) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "로그인 시도가 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }

    let users_path = state.dovecot_users_path.clone();
    let domain = state.mail_domain.clone();
    let uname_in = payload.username.clone();
    let pass_in = payload.password.clone();

    let verified = tokio::task::spawn_blocking(move || {
        let uname = verify_dovecot_credentials(&users_path, &uname_in, &pass_in, &domain)?;
        let cred_fp = get_dovecot_user_cred_fingerprint(&users_path, &uname)?;
        Some((uname, cred_fp))
    })
    .await
    .ok()
    .flatten();

    let Some((username, cred_fp)) = verified else {
        state.limiter.record(&ip_key);
        if !raw_user.is_empty() {
            state.limiter.record(&user_key);
        }
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "메일 아이디 또는 비밀번호가 올바르지 않습니다." })),
        )
            .into_response();
    };

    state.limiter.reset(&user_key);
    let role = if state.admin_users.iter().any(|a| a == &username) {
        "admin".to_string()
    } else {
        "user".to_string()
    };
    let user = SsoUser {
        email: format!("{}@{}", username, state.mail_domain),
        username,
        role,
    };

    let Ok(token) = state.db.create_session(&user, &cred_fp) else {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "세션 생성에 실패했습니다." })),
        )
            .into_response();
    };

    let next_url = sanitize_next_path(payload.next.as_deref());
    (
        StatusCode::OK,
        [session_cookie_header(&headers, &token, SESSION_TTL_SECS)],
        Json(json!({
            "authenticated": true,
            "user": user,
            "next": next_url
        })),
    )
        .into_response()
}

pub async fn api_logout(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Some(tok) = extract_session_token(&headers) {
        let _ = state.db.delete_session(&tok);
    }
    (
        StatusCode::OK,
        [session_cookie_header(&headers, "", 0)],
        Json(json!({ "logged_out": true })),
    )
}

#[derive(Deserialize)]
pub struct AuthorizeQuery {
    pub client: String,
    pub redirect_uri: String,
    pub state: String,
}

pub async fn sso_authorize(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<AuthorizeQuery>,
) -> Response {
    let Some(client) = lookup_client(&q.client, &q.redirect_uri) else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "허용되지 않은 SSO 클라이언트 또는 리다이렉트 주소입니다." })),
        )
            .into_response();
    };

    if !is_valid_state(&q.state) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효하지 않은 SSO state 값입니다." })),
        )
            .into_response();
    }

    if let Some(user) = current_user(&state, &headers) {
        let Ok(code) = state
            .db
            .create_auth_code(client.id, client.redirect_uri, &user)
        else {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "SSO 인가 코드 발급 실패" })),
            )
                .into_response();
        };

        let mut target = Url::parse(client.redirect_uri).expect("whitelisted redirect uri");
        target
            .query_pairs_mut()
            .append_pair("code", &code)
            .append_pair("state", &q.state);
        return Redirect::to(target.as_str()).into_response();
    }

    // Not logged in yet: redirect to unified login page with safe internal `next` return URL
    let mut authorize_back = Url::parse("https://auth.yhlee.cloud/sso/authorize").unwrap();
    authorize_back
        .query_pairs_mut()
        .append_pair("client", client.id)
        .append_pair("redirect_uri", client.redirect_uri)
        .append_pair("state", &q.state);
    let next_rel = format!(
        "/sso/authorize?{}",
        authorize_back.query().unwrap_or_default()
    );

    let mut login_url = Url::parse("https://auth.yhlee.cloud/").unwrap();
    login_url
        .query_pairs_mut()
        .append_pair("next", &next_rel)
        .append_pair("client", client.label);
    let login_rel = format!("/?{}", login_url.query().unwrap_or_default());
    Redirect::to(&login_rel).into_response()
}

#[derive(Deserialize)]
pub struct ExchangePayload {
    pub code: String,
    pub client: String,
    pub redirect_uri: String,
}

/// Internal back-channel only (`http://auth-sso:8088/internal/sso/exchange` over `mailnet`).
pub async fn internal_sso_exchange(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ExchangePayload>,
) -> impl IntoResponse {
    // Defense-in-depth: Caddy also blocks /internal/* externally, AND reject any proxied request here.
    if headers.contains_key("x-forwarded-for") || headers.contains_key("x-forwarded-host") {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "외부 프록시를 통한 내부 교환 호출은 금지됩니다." })),
        )
            .into_response();
    }

    let provided = headers
        .get("x-sso-secret")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    if !constant_time_eq(provided.as_bytes(), state.internal_secret.as_bytes()) {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "내부 SSO 인증 시크릿이 일치하지 않습니다." })),
        )
            .into_response();
    }

    let Some(client) = lookup_client(&payload.client, &payload.redirect_uri) else {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효하지 않은 클라이언트입니다." })),
        )
            .into_response();
    };

    match state
        .db
        .consume_auth_code(&payload.code, client.id, client.redirect_uri)
    {
        Ok(Some(user)) => (StatusCode::OK, Json(json!({ "user": user }))).into_response(),
        Ok(None) => (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "만료되었거나 이미 사용된 인가 코드입니다." })),
        )
            .into_response(),
        Err(_) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "인가 코드 검증 실패" })),
        )
            .into_response(),
    }
}
