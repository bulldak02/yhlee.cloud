use std::time::Instant;

use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Path as AxumPath, Query, State,
    },
    http::{header, HeaderMap, StatusCode},
    response::{AppendHeaders, Html, IntoResponse, Redirect, Response},
    Json,
};
use futures_util::{SinkExt, StreamExt};
use serde::Deserialize;
use serde_json::json;
use url::Url;

use crate::ai::{choose_move, Difficulty};
use crate::board_room::BoardGameHub;
use crate::db::{Database, UserProfile};
use crate::lobby::LobbyHub;
use crate::room::{AiGame, GameHub, MoveRecord};
use crate::rules::{
    check_forbidden, check_win_at, opponent, Board, RuleSet, BLACK, BOARD_SIZE, EMPTY, WHITE,
};
use crate::security::{
    constant_time_eq, extract_session_token, extract_sso_state_cookie, generate_token,
    is_valid_room_code, sanitize_nickname, session_cookie_header, sso_state_cookie_header,
    verify_same_origin, RateLimiter, SESSION_TTL_SECS, SSO_STATE_TTL_SECS,
};

const INDEX_HTML: &str = include_str!("../static/index.html");
const STYLES_CSS: &str = include_str!("../static/styles.css");
const OMOK_JS: &str = include_str!("../static/omok.js");
const PREVIEW_OMOK_PNG: &[u8] = include_bytes!("../static/previews/omok.png");
const PREVIEW_JANGGI_PNG: &[u8] = include_bytes!("../static/previews/janggi.png");
const PREVIEW_CHESS_PNG: &[u8] = include_bytes!("../static/previews/chess.png");

#[derive(Clone)]
pub struct AppState {
    pub db: Database,
    pub hub: GameHub,
    pub board_hub: BoardGameHub,
    pub lobby: LobbyHub,
    pub limiter: RateLimiter,
    pub http_client: reqwest::Client,
    pub sso_authorize_url: String,
    pub sso_exchange_url: String,
    pub sso_redirect_uri: String,
    pub sso_client_id: String,
    pub sso_internal_secret: String,
}

pub(crate) fn require_user(state: &AppState, headers: &HeaderMap) -> Result<UserProfile, Response> {
    let Some(tok) = extract_session_token(headers) else {
        return Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "로그인이 필요합니다." })),
        )
            .into_response());
    };
    match state.db.get_user_by_session(&tok) {
        Ok(Some(u)) => Ok(u),
        Ok(None) => Err((
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "세션이 만료되었습니다. 다시 로그인해 주세요." })),
        )
            .into_response()),
        Err(_) => Err((
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "세션 확인 중 오류가 발생했습니다." })),
        )
            .into_response()),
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
        OMOK_JS,
    )
}

pub async fn serve_preview_image(AxumPath(name): AxumPath<String>) -> Response {
    let bytes: &'static [u8] = match name.as_str() {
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

// ---- SSO Auth Handlers ----

#[derive(Deserialize)]
pub struct SsoStartQuery {
    pub room: Option<String>,
    pub game: Option<String>,
}

fn sanitize_sso_game(raw: Option<&str>) -> &'static str {
    match raw.map(|s| s.trim().to_ascii_lowercase()).as_deref() {
        Some("janggi") => "janggi",
        Some("chess") => "chess",
        _ => "omok",
    }
}

pub async fn auth_sso_start(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<SsoStartQuery>,
) -> Response {
    let csrf_state = generate_token();
    let game_tag = sanitize_sso_game(q.game.as_deref());
    // Preserve safe game & valid 6-char room invite code across SSO redirect
    let room_part = match q.room.as_deref().map(|s| s.trim().to_ascii_uppercase()) {
        Some(ref code) if is_valid_room_code(code) => code.clone(),
        _ => String::new(),
    };
    let cookie_val = format!("{}:{}:{}", csrf_state, game_tag, room_part);

    let mut target = Url::parse(&state.sso_authorize_url).expect("valid SSO_AUTHORIZE_URL");
    target
        .query_pairs_mut()
        .append_pair("client", &state.sso_client_id)
        .append_pair("redirect_uri", &state.sso_redirect_uri)
        .append_pair("state", &csrf_state);

    (
        [sso_state_cookie_header(&headers, &cookie_val, SSO_STATE_TTL_SECS)],
        Redirect::to(target.as_str()),
    )
        .into_response()
}

#[derive(Deserialize)]
pub struct SsoCallbackQuery {
    pub code: String,
    pub state: String,
}

#[derive(Deserialize)]
struct ExchangeResp {
    user: ExchangeUser,
}

#[derive(Deserialize)]
struct ExchangeUser {
    username: String,
    email: String,
    role: String,
}

pub async fn auth_sso_callback(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(q): Query<SsoCallbackQuery>,
) -> Response {
    let Some(saved_raw) = extract_sso_state_cookie(&headers) else {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "SSO 상태 쿠키가 없거나 만료되었습니다. 다시 로그인해 주세요." })),
        )
            .into_response();
    };
    let parts: Vec<&str> = saved_raw.split(':').collect();
    let (expected_state, return_game, invite_room) = match parts.as_slice() {
        [st, game, room] => {
            let g = sanitize_sso_game(Some(game));
            let r = if is_valid_room_code(room) {
                Some((*room).to_string())
            } else {
                None
            };
            (*st, g, r)
        }
        [st, room] if is_valid_room_code(room) => (*st, "omok", Some((*room).to_string())),
        _ => (saved_raw.as_str(), "omok", None),
    };

    if !constant_time_eq(expected_state.as_bytes(), q.state.as_bytes()) {
        return (
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "SSO state 검증에 실패했습니다 (Login CSRF 차단)." })),
        )
            .into_response();
    }

    // Back-channel exchange over internal Docker `mailnet`
    let exchange_res = state
        .http_client
        .post(&state.sso_exchange_url)
        .header("X-SSO-Secret", &state.sso_internal_secret)
        .json(&json!({
            "code": q.code,
            "client": state.sso_client_id,
            "redirect_uri": state.sso_redirect_uri
        }))
        .send()
        .await;

    let Ok(resp) = exchange_res else {
        return (
            StatusCode::BAD_GATEWAY,
            Json(json!({ "error": "중앙 SSO 서버와 통신할 수 없습니다." })),
        )
            .into_response();
    };

    if !resp.status().is_success() {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "SSO 인가 코드가 만료되었거나 유효하지 않습니다." })),
        )
            .into_response();
    }

    let Ok(body) = resp.json::<ExchangeResp>().await else {
        return (
            StatusCode::BAD_GATEWAY,
            Json(json!({ "error": "SSO 응답 형식이 올바르지 않습니다." })),
        )
            .into_response();
    };

    let Ok(profile) =
        state
            .db
            .upsert_sso_user(&body.user.username, &body.user.email, &body.user.role)
    else {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "사용자 프로필 저장 실패" })),
        )
            .into_response();
    };

    let Ok(sess_tok) = state.db.create_session(&profile.username) else {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "세션 생성 실패" })),
        )
            .into_response();
    };

    let base_path = match return_game {
        "janggi" => "/janggi",
        "chess" => "/chess",
        _ => "/",
    };
    let dest = match invite_room {
        Some(code) => format!("{}?room={}", base_path, code),
        None => base_path.to_string(),
    };

    (
        AppendHeaders([
            session_cookie_header(&headers, &sess_tok, SESSION_TTL_SECS),
            sso_state_cookie_header(&headers, "", 0),
        ]),
        Redirect::to(&dest),
    )
        .into_response()
}

pub async fn auth_me(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    match require_user(&state, &headers) {
        Ok(user) => (
            StatusCode::OK,
            Json(json!({
                "authenticated": true,
                "user": user
            })),
        ),
        Err(_) => (
            StatusCode::OK,
            Json(json!({
                "authenticated": false
            })),
        ),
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

#[derive(Deserialize)]
pub struct NicknamePayload {
    pub nickname: String,
}

pub async fn update_nickname(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<NicknamePayload>,
) -> impl IntoResponse {
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    let nick = match sanitize_nickname(&payload.nickname) {
        Ok(n) => n,
        Err(msg) => return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
    };
    match state.db.update_nickname(&user.username, &nick) {
        Ok(()) => {
            state.lobby.update_nickname(&user.username, &nick);
            state.hub.update_nickname(&user.username, &nick);
            state.board_hub.update_nickname(&user.username, &nick);
            (StatusCode::OK, Json(json!({ "nickname": nick }))).into_response()
        }
        Err(_) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "닉네임 저장 실패" })),
        )
            .into_response(),
    }
}

pub async fn leaderboard(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Err(r) = require_user(&state, &headers) {
        return r;
    }
    match state.db.get_leaderboard() {
        Ok(rows) => (StatusCode::OK, Json(json!({ "rankings": rows }))).into_response(),
        Err(_) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": "랭킹 조회 실패" })),
        )
            .into_response(),
    }
}

// ---- AI Single-Player Handlers ----

#[derive(Deserialize)]
pub struct StartAiPayload {
    pub difficulty: Difficulty,
    #[serde(default)]
    pub rule: RuleSet,
    pub player_stone: Option<u8>, // 1=BLACK (default), 2=WHITE
}

pub async fn ai_start(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<StartAiPayload>,
) -> impl IntoResponse {
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if !state.limiter.check_and_record(&format!("ai_start:{}", user.username), 30) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "요청이 너무 빠릅니다." })),
        )
            .into_response();
    }

    let player_stone = match payload.player_stone {
        Some(WHITE) => WHITE,
        _ => BLACK,
    };
    let game_id = generate_token()[..24].to_string();
    let mut game = AiGame {
        id: game_id.clone(),
        owner_username: user.username.clone(),
        difficulty: payload.difficulty,
        rule: payload.rule,
        player_stone,
        board: Board::new(),
        moves: Vec::new(),
        turn: BLACK,
        status: "playing".to_string(),
        winner: 0,
        win_reason: String::new(),
        win_line: Vec::new(),
        updated_at: Instant::now(),
    };

    // If player chose White, AI opens as Black at Tengen (7, 7)
    if player_stone == WHITE {
        game.board.set(7, 7, BLACK);
        game.moves.push(MoveRecord {
            x: 7,
            y: 7,
            stone: BLACK,
            seq: 1,
        });
        game.turn = WHITE;
    }

    let snap = game.snapshot();
    {
        let mut map = state.hub.ai_games.lock().expect("ai lock");
        // Keep at most 2 active AI games per user to bound memory
        let user_games: Vec<String> = map
            .iter()
            .filter(|(_, g)| g.owner_username == user.username)
            .map(|(k, _)| k.clone())
            .collect();
        for old in user_games {
            map.remove(&old);
        }
        map.insert(game_id, game);
    }
    if state.hub.user_room_info(&user.username).is_none()
        && state.board_hub.user_room_info(&user.username).is_none()
    {
        state
            .lobby
            .set_activity(&user.username, "ai", None, None, None);
    }
    (StatusCode::OK, Json(json!({ "game": snap }))).into_response()
}

#[derive(Deserialize)]
pub struct AiMovePayload {
    pub game_id: String,
    pub x: usize,
    pub y: usize,
}

pub async fn ai_move(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<AiMovePayload>,
) -> impl IntoResponse {
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if payload.x >= BOARD_SIZE || payload.y >= BOARD_SIZE {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효하지 않은 좌표입니다." })),
        )
            .into_response();
    }

    // 1. Validate & apply player's move
    let ai_task_input = {
        let mut map = state.hub.ai_games.lock().expect("ai lock");
        let Some(game) = map.get_mut(&payload.game_id) else {
            return (
                StatusCode::NOT_FOUND,
                Json(json!({ "error": "진행 중인 AI 대국을 찾을 수 없습니다." })),
            )
                .into_response();
        };
        if game.owner_username != user.username {
            return (
                StatusCode::FORBIDDEN,
                Json(json!({ "error": "본인의 대국이 아닙니다." })),
            )
                .into_response();
        }
        if game.status != "playing" {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "이미 종료된 대국입니다." })),
            )
                .into_response();
        }
        if game.turn != game.player_stone {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "AI가 수읽기 중입니다." })),
            )
                .into_response();
        }
        if game.board.get(payload.x, payload.y) != EMPTY {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "이미 돌이 놓인 자리입니다." })),
            )
                .into_response();
        }
        if let Some(reason) =
            check_forbidden(&mut game.board, payload.x, payload.y, game.player_stone, game.rule)
        {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": format!("금수 위치입니다 ({})", reason.label_ko()) })),
            )
                .into_response();
        }

        game.board.set(payload.x, payload.y, game.player_stone);
        let seq = game.moves.len() + 1;
        game.moves.push(MoveRecord {
            x: payload.x,
            y: payload.y,
            stone: game.player_stone,
            seq,
        });
        game.updated_at = Instant::now();

        if let Some(win_line) =
            check_win_at(&game.board, payload.x, payload.y, game.player_stone, game.rule)
        {
            game.status = "finished".to_string();
            game.winner = game.player_stone;
            game.win_reason = "축하합니다! 5목 완성 승리!".to_string();
            game.win_line = win_line;
            let _ = state
                .db
                .record_ai_win(&user.username, game.difficulty.as_str(), game.moves.len());
            return (StatusCode::OK, Json(json!({ "game": game.snapshot() }))).into_response();
        }
        if game.board.is_full() {
            game.status = "finished".to_string();
            game.winner = 0;
            game.win_reason = "무승부".to_string();
            return (StatusCode::OK, Json(json!({ "game": game.snapshot() }))).into_response();
        }

        let ai_stone = opponent(game.player_stone);
        game.turn = ai_stone;
        (game.board.clone(), ai_stone, game.difficulty, game.rule)
    };

    // 2. Run native Rust AI on blocking thread pool so WebSockets never stall
    let (board_clone, ai_stone, diff, rule) = ai_task_input;
    let ai_choice =
        tokio::task::spawn_blocking(move || choose_move(&board_clone, ai_stone, diff, rule))
            .await
            .ok()
            .flatten();

    // 3. Apply AI move
    let mut map = state.hub.ai_games.lock().expect("ai lock");
    let Some(game) = map.get_mut(&payload.game_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "대국 상태가 초기화되었습니다." })),
        )
            .into_response();
    };

    if let Some((ax, ay)) = ai_choice {
        game.board.set(ax, ay, ai_stone);
        let seq = game.moves.len() + 1;
        game.moves.push(MoveRecord {
            x: ax,
            y: ay,
            stone: ai_stone,
            seq,
        });
        game.updated_at = Instant::now();
        if let Some(win_line) = check_win_at(&game.board, ax, ay, ai_stone, game.rule) {
            game.status = "finished".to_string();
            game.winner = ai_stone;
            game.win_reason = "AI 5목 승리".to_string();
            game.win_line = win_line;
        } else if game.board.is_full() {
            game.status = "finished".to_string();
            game.winner = 0;
            game.win_reason = "무승부".to_string();
        } else {
            game.turn = game.player_stone;
        }
    } else {
        game.status = "finished".to_string();
        game.winner = game.player_stone;
        game.win_reason = "AI가 둘 수 있는 합법 수가 없어 승리!".to_string();
        let _ = state
            .db
            .record_ai_win(&user.username, game.difficulty.as_str(), game.moves.len());
    }

    (StatusCode::OK, Json(json!({ "game": game.snapshot() }))).into_response()
}

#[derive(Deserialize)]
pub struct AiGameIdPayload {
    pub game_id: String,
}

pub async fn ai_undo(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<AiGameIdPayload>,
) -> impl IntoResponse {
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    let mut map = state.hub.ai_games.lock().expect("ai lock");
    let Some(game) = map.get_mut(&payload.game_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "대국을 찾을 수 없습니다." })),
        )
            .into_response();
    };
    if game.owner_username != user.username || game.status != "playing" || game.moves.len() < 2 {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "무를 수 없는 상태입니다." })),
        )
            .into_response();
    }
    for _ in 0..2 {
        if let Some(last) = game.moves.pop() {
            game.board.set(last.x, last.y, EMPTY);
        }
    }
    game.turn = game.player_stone;
    game.updated_at = Instant::now();
    (StatusCode::OK, Json(json!({ "game": game.snapshot() }))).into_response()
}

pub async fn ai_hint(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<AiGameIdPayload>,
) -> impl IntoResponse {
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if !state
        .limiter
        .check_and_record(&format!("ai_hint:{}", user.username), 30)
    {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "힌트 요청이 너무 빠릅니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }
    let task = {
        let map = state.hub.ai_games.lock().expect("ai lock");
        let Some(game) = map.get(&payload.game_id) else {
            return (
                StatusCode::NOT_FOUND,
                Json(json!({ "error": "대국을 찾을 수 없습니다." })),
            )
                .into_response();
        };
        if game.owner_username != user.username || game.status != "playing" {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "힌트를 볼 수 없는 상태입니다." })),
            )
                .into_response();
        }
        (game.board.clone(), game.player_stone, game.rule)
    };
    let hint = tokio::task::spawn_blocking(move || {
        choose_move(&task.0, task.1, Difficulty::Intermediate, task.2)
    })
    .await
    .ok()
    .flatten();
    (StatusCode::OK, Json(json!({ "hint": hint }))).into_response()
}

// ---- Multiplayer Lobby & WebSocket Handlers ----

pub async fn list_rooms(State(state): State<AppState>, headers: HeaderMap) -> impl IntoResponse {
    if let Err(r) = require_user(&state, &headers) {
        return r;
    }
    let rooms = state.hub.list_public_rooms();
    (StatusCode::OK, Json(json!({ "rooms": rooms }))).into_response()
}

#[derive(Deserialize)]
pub struct CreateRoomPayload {
    pub title: Option<String>,
    pub is_public: Option<bool>,
    #[serde(default)]
    pub rule: RuleSet,
    pub turn_secs: Option<u64>,
}

pub async fn create_room(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<CreateRoomPayload>,
) -> impl IntoResponse {
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if !state.limiter.check_and_record(&format!("room_create:{}", user.username), 15) {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "방 생성이 너무 빠릅니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }

    let raw_title = payload
        .title
        .unwrap_or_else(|| format!("{}님의 대국실", user.nickname));
    let clean_title: String = raw_title
        .chars()
        .filter(|c| !c.is_control() && !matches!(c, '<' | '>' | '"' | '\''))
        .take(30)
        .collect::<String>()
        .trim()
        .to_string();
    let title = if clean_title.is_empty() {
        format!("{}님의 대국실", user.nickname)
    } else {
        clean_title
    };

    let turn_secs = match payload.turn_secs.unwrap_or(60) {
        0 => 0,
        30 => 30,
        _ => 60,
    };
    let is_public = payload.is_public.unwrap_or(true);

    match state
        .hub
        .create_room(&user.username, &user.nickname, title, is_public, payload.rule, turn_secs)
    {
        Ok(snap) => (StatusCode::CREATED, Json(json!({ "room": snap }))).into_response(),
        Err(msg) => (StatusCode::TOO_MANY_REQUESTS, Json(json!({ "error": msg }))).into_response(),
    }
}

pub async fn ws_room(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(code): AxumPath<String>,
    ws: WebSocketUpgrade,
) -> Response {
    // CSWSH protection: verify same-origin Origin header on WS upgrade
    if let Err(msg) = verify_same_origin(&headers, false) {
        return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
    }
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    let code_upper = code.trim().to_ascii_uppercase();
    if !is_valid_room_code(&code_upper) {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "유효하지 않은 방 코드입니다." })),
        )
            .into_response();
    }

    ws.max_message_size(4096)
        .on_upgrade(move |socket| handle_ws_connection(socket, state, code_upper, user))
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ClientWsMsg {
    Move { x: usize, y: usize },
    Resign,
    Rematch,
    Emote { id: String },
    Chat { text: String },
    Ping,
}

async fn handle_ws_connection(
    socket: WebSocket,
    state: AppState,
    code: String,
    user: UserProfile,
) {
    let (mut sender, mut receiver) = socket.split();

    let (mut rx, initial_snap, role, chat_history) =
        match state.hub.join_ws(&code, &user.username, &user.nickname) {
            Ok(v) => v,
            Err(msg) => {
                let err_json = json!({ "type": "error", "error": msg }).to_string();
                let _ = sender.send(Message::Text(err_json)).await;
                return;
            }
        };

    // Reflect live room status in global online users list (never leak private room codes)
    let (pub_game, pub_code, pub_title) = if initial_snap.is_public {
        (
            Some("omok".to_string()),
            Some(initial_snap.code.clone()),
            Some(initial_snap.title.clone()),
        )
    } else {
        (None, None, None)
    };
    state
        .lobby
        .set_activity(&user.username, "room", pub_game, pub_code, pub_title);

    // Send initial role + full room snapshot + room chat history to the joining client
    let init_msg = json!({
        "type": "joined",
        "role": role,
        "me": user.username,
        "room": initial_snap,
        "chat_history": chat_history
    })
    .to_string();
    if sender.send(Message::Text(init_msg)).await.is_err() {
        state.hub.leave_ws(&code, &user.username);
        if let Some((rc, rt)) = state.hub.user_room_info(&user.username) {
            let rg = rc.as_ref().map(|_| "omok".to_string());
            state.lobby.set_activity(&user.username, "room", rg, rc, rt);
        } else if let Some((rg, rc, rt)) = state.board_hub.user_room_info(&user.username) {
            state.lobby.set_activity(&user.username, "room", rg, rc, rt);
        } else {
            state.lobby.set_activity(&user.username, "lobby", None, None, None);
        }
        return;
    }

    // Channel for unicast errors back to this client
    let (err_tx, mut err_rx) = tokio::sync::mpsc::channel::<String>(16);

    let send_task = tokio::spawn(async move {
        loop {
            tokio::select! {
                msg = rx.recv() => {
                    match msg {
                        Ok(txt) => {
                            if sender.send(Message::Text(txt)).await.is_err() {
                                break;
                            }
                        }
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                        Err(_) => break,
                    }
                }
                Some(txt) = err_rx.recv() => {
                    if sender.send(Message::Text(txt)).await.is_err() {
                        break;
                    }
                }
            }
        }
    });

    while let Some(Ok(msg)) = receiver.next().await {
        match msg {
            Message::Text(txt) => {
                if txt.len() > 2048 {
                    continue;
                }
                if let Ok(parsed) = serde_json::from_str::<ClientWsMsg>(&txt) {
                    match parsed {
                        ClientWsMsg::Move { x, y } => {
                            if let Err(e) =
                                state.hub.place_mp_move(&code, &user.username, x, y, &state.db)
                            {
                                let _ = err_tx
                                    .try_send(json!({ "type": "error", "error": e }).to_string());
                            }
                        }
                        ClientWsMsg::Resign => {
                            state.hub.resign_mp(&code, &user.username, &state.db);
                        }
                        ClientWsMsg::Rematch => {
                            state.hub.vote_rematch(&code, &user.username);
                        }
                        ClientWsMsg::Emote { id } => {
                            if state
                                .limiter
                                .check_and_record(&format!("emote:{}", user.username), 12)
                            {
                                state.hub.send_emote(&code, &user.username, &id);
                            }
                        }
                        ClientWsMsg::Chat { text } => {
                            if !state
                                .limiter
                                .check_and_record(&format!("room_chat:{}", user.username), 20)
                            {
                                let _ = err_tx.try_send(
                                    json!({ "type": "error", "error": "채팅 전송이 너무 빠릅니다. 잠시 후 다시 시도해 주세요." })
                                        .to_string(),
                                );
                            } else if let Err(e) = state.hub.post_room_chat(
                                &code,
                                &user.username,
                                &user.nickname,
                                &text,
                            ) {
                                let _ = err_tx
                                    .try_send(json!({ "type": "error", "error": e }).to_string());
                            }
                        }
                        ClientWsMsg::Ping => {
                            let _ = err_tx.try_send(json!({ "type": "pong" }).to_string());
                        }
                    }
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    send_task.abort();
    state.hub.leave_ws(&code, &user.username);
    if let Some((rc, rt)) = state.hub.user_room_info(&user.username) {
        let rg = rc.as_ref().map(|_| "omok".to_string());
        state.lobby.set_activity(&user.username, "room", rg, rc, rt);
    } else if let Some((rg, rc, rt)) = state.board_hub.user_room_info(&user.username) {
        state.lobby.set_activity(&user.username, "room", rg, rc, rt);
    } else {
        state.lobby.set_activity(&user.username, "lobby", None, None, None);
    }
}

// ---- Global Presence & Real-Time Lobby Chat Handlers ----

pub async fn lobby_snapshot(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if let Err(r) = require_user(&state, &headers) {
        return r;
    }
    let (users, messages) = state.lobby.snapshot();
    (
        StatusCode::OK,
        Json(json!({ "users": users, "messages": messages })),
    )
        .into_response()
}

pub async fn ws_lobby(
    State(state): State<AppState>,
    headers: HeaderMap,
    ws: WebSocketUpgrade,
) -> Response {
    // CSWSH protection: verify same-origin Origin header on WS upgrade
    if let Err(msg) = verify_same_origin(&headers, false) {
        return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
    }
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    ws.max_message_size(4096)
        .on_upgrade(move |socket| handle_lobby_ws(socket, state, user))
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ClientLobbyMsg {
    Chat { text: String },
    Activity { mode: String },
    Ping,
}

async fn handle_lobby_ws(socket: WebSocket, state: AppState, user: UserProfile) {
    let (mut sender, mut receiver) = socket.split();

    let (init_status, pub_game, pub_code, pub_title) =
        if let Some((rc, rt)) = state.hub.user_room_info(&user.username) {
            let rg = rc.as_ref().map(|_| "omok".to_string());
            ("room", rg, rc, rt)
        } else if let Some((rg, rc, rt)) = state.board_hub.user_room_info(&user.username) {
            ("room", rg, rc, rt)
        } else {
            ("lobby", None, None, None)
        };

    let (conn_id, mut rx, users, messages) = state.lobby.connect(
        &user.username,
        &user.nickname,
        init_status,
        pub_game,
        pub_code,
        pub_title,
    );

    let init_msg = json!({
        "type": "init",
        "me": user.username,
        "users": users,
        "messages": messages
    })
    .to_string();
    if sender.send(Message::Text(init_msg)).await.is_err() {
        state.lobby.disconnect(conn_id, &user.username);
        return;
    }

    let (err_tx, mut err_rx) = tokio::sync::mpsc::channel::<String>(16);

    let send_task = tokio::spawn(async move {
        loop {
            tokio::select! {
                msg = rx.recv() => {
                    match msg {
                        Ok(txt) => {
                            if sender.send(Message::Text(txt)).await.is_err() {
                                break;
                            }
                        }
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                        Err(_) => break,
                    }
                }
                Some(txt) = err_rx.recv() => {
                    if sender.send(Message::Text(txt)).await.is_err() {
                        break;
                    }
                }
            }
        }
    });

    while let Some(Ok(msg)) = receiver.next().await {
        match msg {
            Message::Text(txt) => {
                if txt.len() > 2048 {
                    continue;
                }
                if let Ok(parsed) = serde_json::from_str::<ClientLobbyMsg>(&txt) {
                    match parsed {
                        ClientLobbyMsg::Chat { text } => {
                            if !state
                                .limiter
                                .check_and_record(&format!("lobby_chat:{}", user.username), 20)
                            {
                                let _ = err_tx.try_send(
                                    json!({ "type": "error", "error": "채팅 전송이 너무 빠릅니다. 잠시 후 다시 시도해 주세요." })
                                        .to_string(),
                                );
                            } else if let Err(e) =
                                state
                                    .lobby
                                    .post_chat(&user.username, &user.nickname, &text)
                            {
                                let _ = err_tx
                                    .try_send(json!({ "type": "error", "error": e }).to_string());
                            }
                        }
                        ClientLobbyMsg::Activity { mode } => {
                            if state.hub.user_room_info(&user.username).is_none()
                                && state.board_hub.user_room_info(&user.username).is_none()
                            {
                                let safe_mode = match mode.as_str() {
                                    "ai" => "ai",
                                    "janggi_ai" => "janggi_ai",
                                    "chess_ai" => "chess_ai",
                                    _ => "lobby",
                                };
                                state.lobby.set_activity(
                                    &user.username,
                                    safe_mode,
                                    None,
                                    None,
                                    None,
                                );
                            }
                        }
                        ClientLobbyMsg::Ping => {
                            let _ = err_tx.try_send(json!({ "type": "pong" }).to_string());
                        }
                    }
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    send_task.abort();
    state.lobby.disconnect(conn_id, &user.username);
}
