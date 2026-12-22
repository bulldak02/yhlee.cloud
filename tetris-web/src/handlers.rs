use axum::{
    extract::{Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{Html, IntoResponse},
    Json,
};
use serde::Deserialize;
use serde_json::json;

use crate::db::Database;
use crate::engine::{replay_and_verify, Placement};
use crate::security::{sanitize_and_validate_nickname, RateLimiter, SessionStore};

const INDEX_HTML: &str = include_str!("../static/index.html");
const STYLES_CSS: &str = include_str!("../static/styles.css");
const GAME_JS: &str = include_str!("../static/game.js");

#[derive(Clone)]
pub struct AppState {
    pub db: Database,
    pub sessions: SessionStore,
    pub limiter: RateLimiter,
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
        GAME_JS,
    )
}

pub async fn health() -> impl IntoResponse {
    (StatusCode::OK, Json(json!({ "status": "ok" })))
}

fn client_key(headers: &HeaderMap) -> String {
    headers
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.split(',').next().unwrap_or(s).trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "local".to_string())
}

#[derive(Deserialize)]
pub struct StartGameRequest {
    pub nickname: String,
}

pub async fn start_game(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<StartGameRequest>,
) -> impl IntoResponse {
    let key = format!("start:{}", client_key(&headers));
    if !state.limiter.allow(&key, 60) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "게임 시작 요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }
    let nickname = match sanitize_and_validate_nickname(&payload.nickname) {
        Ok(n) => n,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };
    let (session_token, seed) = state.sessions.create(nickname.clone());
    (
        StatusCode::OK,
        Json(json!({
            "session_token": session_token,
            "seed": seed,
            "nickname": nickname
        })),
    )
        .into_response()
}

#[derive(Deserialize)]
pub struct TopQuery {
    pub limit: Option<usize>,
}

pub async fn list_scores(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<TopQuery>,
) -> impl IntoResponse {
    let key = format!("list:{}", client_key(&headers));
    if !state.limiter.allow(&key, 120) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "조회가 너무 빠릅니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }
    match state.db.top_scores(q.limit.unwrap_or(20)) {
        Ok(scores) => (StatusCode::OK, Json(json!({ "scores": scores }))).into_response(),
        Err(err) => {
            eprintln!("DB list_scores error: {}", err);
            (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "리더보드 조회 중 오류가 발생했습니다." })),
            )
                .into_response()
        }
    }
}

#[derive(Deserialize)]
pub struct SubmitScoreRequest {
    pub session_token: String,
    #[serde(default)]
    pub nickname: Option<String>,
    pub placements: Vec<Placement>,
}

pub async fn submit_score(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<SubmitScoreRequest>,
) -> impl IntoResponse {
    let key = format!("submit:{}", client_key(&headers));
    if !state.limiter.allow(&key, 20) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "점수 등록 요청이 너무 많습니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }

    let Some(session) = state.sessions.take(&payload.session_token) else {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "유효하지 않거나 이미 사용된 게임 세션입니다. 새 게임을 시작해 주세요." })),
        )
            .into_response();
    };

    // Always trust the nickname bound at game start (prevents post-game identity tampering)
    let _ = &payload.nickname;
    let nickname = session.nickname;

    let real_elapsed_ms = session.started_at.elapsed().as_millis() as u64;
    let verified = match replay_and_verify(session.seed, &payload.placements, real_elapsed_ms) {
        Ok(v) => v,
        Err(msg) => {
            eprintln!("Anti-cheat rejection (nick={}): {}", nickname, msg);
            return (StatusCode::UNPROCESSABLE_ENTITY, Json(json!({ "error": msg }))).into_response();
        }
    };

    if verified.score <= 0 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "0점 기록은 리더보드에 등록할 수 없습니다." })),
        )
            .into_response();
    }

    match state.db.insert_score(
        &nickname,
        verified.score,
        verified.lines,
        verified.level,
        verified.pieces,
        real_elapsed_ms as i64,
    ) {
        Ok((id, rank)) => (
            StatusCode::CREATED,
            Json(json!({
                "id": id,
                "rank": rank,
                "nickname": nickname,
                "verified_score": verified.score,
                "verified_lines": verified.lines,
                "verified_level": verified.level
            })),
        )
            .into_response(),
        Err(err) => {
            eprintln!("DB insert_score error: {}", err);
            (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "기록 저장 중 서버 오류가 발생했습니다." })),
            )
                .into_response()
        }
    }
}
