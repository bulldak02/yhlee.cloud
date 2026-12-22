use std::time::Instant;

use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Path as AxumPath, State,
    },
    http::{header, HeaderMap, StatusCode},
    response::{Html, IntoResponse, Response},
    Json,
};
use futures_util::{SinkExt, StreamExt};
use serde::Deserialize;
use serde_json::json;

use crate::ai::Difficulty;
use crate::board_room::{BoardAiSession, BoardEngine, BoardGameKind};
use crate::chess::ChessState;
use crate::db::UserProfile;
use crate::handlers::{require_user, AppState};
use crate::janggi::{Formation, JanggiState};
use crate::security::{generate_token, is_valid_room_code, verify_same_origin};

const JANGGI_HTML: &str = include_str!("../static/janggi.html");
const CHESS_HTML: &str = include_str!("../static/chess.html");
const BOARD_CSS: &str = include_str!("../static/board.css");
const BOARD_JS: &str = include_str!("../static/board.js");

pub async fn serve_janggi() -> impl IntoResponse {
    (
        [(header::CACHE_CONTROL, "no-store, must-revalidate")],
        Html(JANGGI_HTML),
    )
}

pub async fn serve_chess() -> impl IntoResponse {
    (
        [(header::CACHE_CONTROL, "no-store, must-revalidate")],
        Html(CHESS_HTML),
    )
}

pub async fn serve_board_css() -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, "text/css; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store, must-revalidate"),
        ],
        BOARD_CSS,
    )
}

pub async fn serve_board_js() -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, "application/javascript; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store, must-revalidate"),
        ],
        BOARD_JS,
    )
}

fn parse_game(raw: &str) -> Result<BoardGameKind, Response> {
    BoardGameKind::from_str_param(raw).ok_or_else(|| {
        (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "지원하지 않는 게임입니다." })),
        )
            .into_response()
    })
}

fn ai_activity_for(game: BoardGameKind) -> &'static str {
    match game {
        BoardGameKind::Janggi => "janggi_ai",
        BoardGameKind::Chess => "chess_ai",
    }
}

pub async fn board_me(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    match require_user(&state, &headers) {
        Ok(user) => {
            let stats = state
                .db
                .get_game_stats(&user.username, game.as_str())
                .unwrap_or_default();
            (
                StatusCode::OK,
                Json(json!({
                    "authenticated": true,
                    "user": user,
                    "stats": stats
                })),
            )
                .into_response()
        }
        Err(_) => (
            StatusCode::OK,
            Json(json!({ "authenticated": false })),
        )
            .into_response(),
    }
}

pub async fn board_leaderboard(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    if let Err(r) = require_user(&state, &headers) {
        return r;
    }
    match state.db.get_game_leaderboard(game.as_str()) {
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
pub struct StartBoardAiPayload {
    pub difficulty: Difficulty,
    pub player_side: Option<u8>, // 1=Cho/White (first), 2=Han/Black (second)
    pub cho_formation: Option<String>,
    pub han_formation: Option<String>,
}

pub async fn board_ai_start(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
    Json(payload): Json<StartBoardAiPayload>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if !state
        .limiter
        .check_and_record(&format!("board_ai_start:{}", user.username), 30)
    {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "요청이 너무 빠릅니다." })),
        )
            .into_response();
    }

    let player_side = match payload.player_side {
        Some(2) => 2,
        _ => 1,
    };
    let mut engine = match game {
        BoardGameKind::Janggi => {
            let cf = Formation::parse_opt(payload.cho_formation.as_deref());
            let hf = Formation::parse_opt(payload.han_formation.as_deref());
            BoardEngine::Janggi(JanggiState::new(cf, hf))
        }
        BoardGameKind::Chess => BoardEngine::Chess(ChessState::new()),
    };

    let mut history = Vec::new();
    let mut moves = Vec::new();

    // If player chose second side (Han / Black), let AI play opening move immediately
    if player_side == 2 {
        let eng_clone = engine.clone();
        let diff = payload.difficulty;
        if let Some((fx, fy, tx, ty, promo, is_pass)) =
            tokio::task::spawn_blocking(move || eng_clone.choose_ai_move(diff))
                .await
                .ok()
                .flatten()
        {
            history.push(engine.clone());
            if let Ok((next_eng, mut rec)) =
                engine.apply_player_move(fx, fy, tx, ty, promo.as_deref(), is_pass)
            {
                rec.seq = 1;
                engine = next_eng;
                moves.push(rec);
            }
        }
    }

    let game_id = generate_token()[..24].to_string();
    let session = BoardAiSession {
        id: game_id.clone(),
        game,
        owner_username: user.username.clone(),
        difficulty: payload.difficulty,
        player_side,
        engine,
        history,
        moves,
        status: "playing".to_string(),
        winner: 0,
        win_reason: String::new(),
        updated_at: Instant::now(),
    };
    let snap = session.snapshot();
    {
        let mut map = state.board_hub.ai_games.lock().expect("board ai lock");
        let old_ids: Vec<String> = map
            .iter()
            .filter(|(_, g)| g.owner_username == user.username && g.game == game)
            .map(|(k, _)| k.clone())
            .collect();
        for old in old_ids {
            map.remove(&old);
        }
        map.insert(game_id, session);
    }

    if state.hub.user_room_info(&user.username).is_none()
        && state.board_hub.user_room_info(&user.username).is_none()
    {
        state
            .lobby
            .set_activity(&user.username, ai_activity_for(game), None, None, None);
    }

    (StatusCode::OK, Json(json!({ "game": snap }))).into_response()
}

#[derive(Deserialize)]
pub struct BoardAiMovePayload {
    pub game_id: String,
    #[serde(default)]
    pub fx: usize,
    #[serde(default)]
    pub fy: usize,
    #[serde(default)]
    pub tx: usize,
    #[serde(default)]
    pub ty: usize,
    pub promo: Option<String>,
    #[serde(default)]
    pub is_pass: bool,
}

pub async fn board_ai_move(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
    Json(payload): Json<BoardAiMovePayload>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };

    // 1. Apply player's move
    let ai_input = {
        let mut map = state.board_hub.ai_games.lock().expect("board ai lock");
        let Some(sess) = map.get_mut(&payload.game_id) else {
            return (
                StatusCode::NOT_FOUND,
                Json(json!({ "error": "진행 중인 AI 대국을 찾을 수 없습니다." })),
            )
                .into_response();
        };
        if sess.owner_username != user.username || sess.game != game {
            return (
                StatusCode::FORBIDDEN,
                Json(json!({ "error": "본인의 대국이 아닙니다." })),
            )
                .into_response();
        }
        if sess.status != "playing" {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "이미 종료된 대국입니다." })),
            )
                .into_response();
        }
        if sess.engine.turn() != sess.player_side {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "AI가 수읽기 중입니다." })),
            )
                .into_response();
        }

        let prev_engine = sess.engine.clone();
        let (next_eng, mut rec) = match sess.engine.apply_player_move(
            payload.fx,
            payload.fy,
            payload.tx,
            payload.ty,
            payload.promo.as_deref(),
            payload.is_pass,
        ) {
            Ok(v) => v,
            Err(msg) => {
                return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
            }
        };
        sess.history.push(prev_engine);
        if sess.history.len() > 240 {
            sess.history.remove(0);
        }
        rec.seq = sess.moves.len() + 1;
        sess.engine = next_eng;
        sess.moves.push(rec);
        sess.updated_at = Instant::now();

        if let Some((winner, reason)) = sess.engine.outcome() {
            sess.status = "finished".to_string();
            sess.winner = winner;
            sess.win_reason = reason;
            if winner == sess.player_side {
                let _ = state.db.record_game_ai_win(
                    &user.username,
                    game.as_str(),
                    sess.difficulty.as_str(),
                    sess.moves.len(),
                );
            }
            return (StatusCode::OK, Json(json!({ "game": sess.snapshot() }))).into_response();
        }

        (sess.engine.clone(), sess.difficulty)
    };

    // 2. Compute native Rust AI move on blocking pool
    let (eng_clone, diff) = ai_input;
    let ai_mv = tokio::task::spawn_blocking(move || eng_clone.choose_ai_move(diff))
        .await
        .ok()
        .flatten();

    // 3. Apply AI move
    let mut map = state.board_hub.ai_games.lock().expect("board ai lock");
    let Some(sess) = map.get_mut(&payload.game_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "대국 상태가 초기화되었습니다." })),
        )
            .into_response();
    };

    if let Some((fx, fy, tx, ty, promo, is_pass)) = ai_mv {
        let prev_engine = sess.engine.clone();
        if let Ok((next_eng, mut rec)) =
            sess.engine
                .apply_player_move(fx, fy, tx, ty, promo.as_deref(), is_pass)
        {
            sess.history.push(prev_engine);
            if sess.history.len() > 240 {
                sess.history.remove(0);
            }
            rec.seq = sess.moves.len() + 1;
            sess.engine = next_eng;
            sess.moves.push(rec);
            sess.updated_at = Instant::now();
            if let Some((winner, reason)) = sess.engine.outcome() {
                sess.status = "finished".to_string();
                sess.winner = winner;
                sess.win_reason = reason;
                if winner == sess.player_side {
                    let _ = state.db.record_game_ai_win(
                        &user.username,
                        game.as_str(),
                        sess.difficulty.as_str(),
                        sess.moves.len(),
                    );
                }
            }
        }
    } else if let Some((winner, reason)) = sess.engine.outcome() {
        sess.status = "finished".to_string();
        sess.winner = winner;
        sess.win_reason = reason;
        if winner == sess.player_side {
            let _ = state.db.record_game_ai_win(
                &user.username,
                game.as_str(),
                sess.difficulty.as_str(),
                sess.moves.len(),
            );
        }
    }

    (StatusCode::OK, Json(json!({ "game": sess.snapshot() }))).into_response()
}

#[derive(Deserialize)]
pub struct BoardAiIdPayload {
    pub game_id: String,
}

pub async fn board_ai_undo(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
    Json(payload): Json<BoardAiIdPayload>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    let mut map = state.board_hub.ai_games.lock().expect("board ai lock");
    let Some(sess) = map.get_mut(&payload.game_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": "대국을 찾을 수 없습니다." })),
        )
            .into_response();
    };
    if sess.owner_username != user.username
        || sess.game != game
        || sess.status != "playing"
        || sess.history.len() < 2
    {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "무를 수 없는 상태입니다." })),
        )
            .into_response();
    }
    // Undo AI reply + player move (2 plies)
    sess.history.pop();
    if let Some(prev) = sess.history.pop() {
        sess.engine = prev;
        let _ = sess.moves.pop();
        let _ = sess.moves.pop();
        sess.updated_at = Instant::now();
    }
    (StatusCode::OK, Json(json!({ "game": sess.snapshot() }))).into_response()
}

pub async fn board_ai_hint(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
    Json(payload): Json<BoardAiIdPayload>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if !state
        .limiter
        .check_and_record(&format!("board_ai_hint:{}", user.username), 30)
    {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "힌트 요청이 너무 빠릅니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }
    let eng = {
        let map = state.board_hub.ai_games.lock().expect("board ai lock");
        let Some(sess) = map.get(&payload.game_id) else {
            return (
                StatusCode::NOT_FOUND,
                Json(json!({ "error": "대국을 찾을 수 없습니다." })),
            )
                .into_response();
        };
        if sess.owner_username != user.username || sess.game != game || sess.status != "playing" {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "힌트를 볼 수 없는 상태입니다." })),
            )
                .into_response();
        }
        sess.engine.clone()
    };
    let hint = tokio::task::spawn_blocking(move || eng.choose_ai_move(Difficulty::Intermediate))
        .await
        .ok()
        .flatten()
        .map(|(fx, fy, tx, ty, promo, is_pass)| {
            json!({ "fx": fx, "fy": fy, "tx": tx, "ty": ty, "promo": promo, "is_pass": is_pass })
        });
    (StatusCode::OK, Json(json!({ "hint": hint }))).into_response()
}

// ---- Multiplayer Lobby & WebSocket Handlers ----

pub async fn board_list_rooms(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    if let Err(r) = require_user(&state, &headers) {
        return r;
    }
    let rooms = state.board_hub.list_public_rooms(game);
    (StatusCode::OK, Json(json!({ "rooms": rooms }))).into_response()
}

#[derive(Deserialize)]
pub struct CreateBoardRoomPayload {
    pub title: Option<String>,
    pub is_public: Option<bool>,
    pub turn_secs: Option<u64>,
    pub cho_formation: Option<String>,
    pub han_formation: Option<String>,
}

pub async fn board_create_room(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(game_raw): AxumPath<String>,
    Json(payload): Json<CreateBoardRoomPayload>,
) -> Response {
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
    let user = match require_user(&state, &headers) {
        Ok(u) => u,
        Err(r) => return r,
    };
    if !state
        .limiter
        .check_and_record(&format!("board_room_create:{}", user.username), 15)
    {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            Json(json!({ "error": "방 생성이 너무 빠릅니다. 잠시 후 다시 시도하세요." })),
        )
            .into_response();
    }

    let default_title = match game {
        BoardGameKind::Janggi => format!("{}님의 장기 대국실", user.nickname),
        BoardGameKind::Chess => format!("{}님의 체스 대국실", user.nickname),
    };
    let raw_title = payload.title.unwrap_or_else(|| default_title.clone());
    let clean_title: String = raw_title
        .chars()
        .filter(|c| !c.is_control() && !matches!(c, '<' | '>' | '"' | '\''))
        .take(30)
        .collect::<String>()
        .trim()
        .to_string();
    let title = if clean_title.is_empty() {
        default_title
    } else {
        clean_title
    };

    let turn_secs = match payload.turn_secs.unwrap_or(60) {
        0 => 0,
        30 => 30,
        120 => 120,
        _ => 60,
    };
    let is_public = payload.is_public.unwrap_or(true);
    let cho_form = Formation::parse_opt(payload.cho_formation.as_deref());
    let han_form = Formation::parse_opt(payload.han_formation.as_deref());

    match state.board_hub.create_room(
        game,
        &user.username,
        &user.nickname,
        title,
        is_public,
        turn_secs,
        cho_form,
        han_form,
    ) {
        Ok(snap) => (StatusCode::CREATED, Json(json!({ "room": snap }))).into_response(),
        Err(msg) => (StatusCode::TOO_MANY_REQUESTS, Json(json!({ "error": msg }))).into_response(),
    }
}

pub async fn ws_board_room(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath((game_raw, code)): AxumPath<(String, String)>,
    ws: WebSocketUpgrade,
) -> Response {
    if let Err(msg) = verify_same_origin(&headers, false) {
        return (StatusCode::FORBIDDEN, Json(json!({ "error": msg }))).into_response();
    }
    let game = match parse_game(&game_raw) {
        Ok(g) => g,
        Err(r) => return r,
    };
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
        .on_upgrade(move |socket| handle_board_ws(socket, state, game, code_upper, user))
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum ClientBoardWsMsg {
    Move {
        fx: usize,
        fy: usize,
        tx: usize,
        ty: usize,
        promo: Option<String>,
    },
    Pass,
    Resign,
    Rematch,
    Emote { id: String },
    Chat { text: String },
    Ping,
}

async fn handle_board_ws(
    socket: WebSocket,
    state: AppState,
    game: BoardGameKind,
    code: String,
    user: UserProfile,
) {
    let (mut sender, mut receiver) = socket.split();

    let (mut rx, initial_snap, role, chat_history) =
        match state
            .board_hub
            .join_ws(game, &code, &user.username, &user.nickname)
        {
            Ok(v) => v,
            Err(msg) => {
                let err_json = json!({ "type": "error", "error": msg }).to_string();
                let _ = sender.send(Message::Text(err_json)).await;
                return;
            }
        };

    let (pub_game, pub_code, pub_title) = if initial_snap.is_public {
        (
            Some(game.as_str().to_string()),
            Some(initial_snap.code.clone()),
            Some(initial_snap.title.clone()),
        )
    } else {
        (None, None, None)
    };
    state
        .lobby
        .set_activity(&user.username, "room", pub_game, pub_code, pub_title);

    let init_msg = json!({
        "type": "joined",
        "role": role,
        "me": user.username,
        "room": initial_snap,
        "chat_history": chat_history
    })
    .to_string();
    if sender.send(Message::Text(init_msg)).await.is_err() {
        state.board_hub.leave_ws(&code, &user.username);
        sync_user_lobby_after_leave(&state, &user.username);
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
                if let Ok(parsed) = serde_json::from_str::<ClientBoardWsMsg>(&txt) {
                    match parsed {
                        ClientBoardWsMsg::Move {
                            fx,
                            fy,
                            tx,
                            ty,
                            promo,
                        } => {
                            if let Err(e) = state.board_hub.place_mp_move(
                                &code,
                                &user.username,
                                fx,
                                fy,
                                tx,
                                ty,
                                promo.as_deref(),
                                false,
                                &state.db,
                            ) {
                                let _ = err_tx
                                    .try_send(json!({ "type": "error", "error": e }).to_string());
                            }
                        }
                        ClientBoardWsMsg::Pass => {
                            if let Err(e) = state.board_hub.place_mp_move(
                                &code,
                                &user.username,
                                0,
                                0,
                                0,
                                0,
                                None,
                                true,
                                &state.db,
                            ) {
                                let _ = err_tx
                                    .try_send(json!({ "type": "error", "error": e }).to_string());
                            }
                        }
                        ClientBoardWsMsg::Resign => {
                            state.board_hub.resign_mp(&code, &user.username, &state.db);
                        }
                        ClientBoardWsMsg::Rematch => {
                            state.board_hub.vote_rematch(&code, &user.username);
                        }
                        ClientBoardWsMsg::Emote { id } => {
                            if state
                                .limiter
                                .check_and_record(&format!("emote:{}", user.username), 12)
                            {
                                state.board_hub.send_emote(&code, &user.username, &id);
                            }
                        }
                        ClientBoardWsMsg::Chat { text } => {
                            if !state
                                .limiter
                                .check_and_record(&format!("room_chat:{}", user.username), 20)
                            {
                                let _ = err_tx.try_send(
                                    json!({ "type": "error", "error": "채팅 전송이 너무 빠릅니다. 잠시 후 다시 시도해 주세요." })
                                        .to_string(),
                                );
                            } else if let Err(e) = state.board_hub.post_room_chat(
                                &code,
                                &user.username,
                                &user.nickname,
                                &text,
                            ) {
                                let _ = err_tx
                                    .try_send(json!({ "type": "error", "error": e }).to_string());
                            }
                        }
                        ClientBoardWsMsg::Ping => {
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
    state.board_hub.leave_ws(&code, &user.username);
    sync_user_lobby_after_leave(&state, &user.username);
}

fn sync_user_lobby_after_leave(state: &AppState, username: &str) {
    if let Some((rg, rc, rt)) = state.board_hub.user_room_info(username) {
        state.lobby.set_activity(username, "room", rg, rc, rt);
    } else if let Some((rc, rt)) = state.hub.user_room_info(username) {
        let rg = rc.as_ref().map(|_| "omok".to_string());
        state.lobby.set_activity(username, "room", rg, rc, rt);
    } else {
        state.lobby.set_activity(username, "lobby", None, None, None);
    }
}
