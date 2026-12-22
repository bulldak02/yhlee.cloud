use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde::Serialize;
use tokio::sync::broadcast;

use crate::ai::Difficulty;
use crate::db::Database;
use crate::lobby::{now_unix_secs, sanitize_chat_text, ChatMessage, MAX_CHAT_HISTORY};
use crate::rules::{
    all_forbidden_points, check_forbidden, check_win_at, opponent, Board, RuleSet, BLACK,
    BOARD_SIZE, EMPTY, WHITE,
};
use crate::security::generate_room_code;

pub const MAX_ROOMS: usize = 100;
pub const MAX_SPECTATORS_PER_ROOM: usize = 10;

pub const ALLOWED_EMOTES: &[(&str, &str)] = &[
    ("hi", "👋 안녕하세요!"),
    ("gl", "🤝 잘 부탁드립니다!"),
    ("nice", "👏 좋은 수네요!"),
    ("wait", "⏳ 잠시만 생각할게요"),
    ("again", "🔄 한 판 더 해요!"),
    ("gg", "🎉 수고하셨습니다!"),
];

#[derive(Debug, Clone, Serialize)]
pub struct MoveRecord {
    pub x: usize,
    pub y: usize,
    pub stone: u8,
    pub seq: usize,
}

// ---- AI Single-Player Session ----

#[derive(Debug, Clone)]
pub struct AiGame {
    pub id: String,
    pub owner_username: String,
    pub difficulty: Difficulty,
    pub rule: RuleSet,
    pub player_stone: u8,
    pub board: Board,
    pub moves: Vec<MoveRecord>,
    pub turn: u8,
    pub status: String, // "playing" | "finished"
    pub winner: u8,     // 0 none/draw, 1 black, 2 white
    pub win_reason: String,
    pub win_line: Vec<(usize, usize)>,
    pub updated_at: Instant,
}

#[derive(Debug, Clone, Serialize)]
pub struct AiGameSnapshot {
    pub game_id: String,
    pub difficulty: Difficulty,
    pub rule: RuleSet,
    pub player_stone: u8,
    pub grid: Vec<Vec<u8>>,
    pub moves: Vec<MoveRecord>,
    pub turn: u8,
    pub status: String,
    pub winner: u8,
    pub win_reason: String,
    pub win_line: Vec<(usize, usize)>,
    pub forbidden: Vec<(usize, usize)>,
    pub can_undo: bool,
}

impl AiGame {
    pub fn snapshot(&self) -> AiGameSnapshot {
        let forbidden = if self.status == "playing" && self.turn == self.player_stone {
            all_forbidden_points(&self.board, self.turn, self.rule)
        } else {
            Vec::new()
        };
        AiGameSnapshot {
            game_id: self.id.clone(),
            difficulty: self.difficulty,
            rule: self.rule,
            player_stone: self.player_stone,
            grid: self.board.to_grid(),
            moves: self.moves.clone(),
            turn: self.turn,
            status: self.status.clone(),
            winner: self.winner,
            win_reason: self.win_reason.clone(),
            win_line: self.win_line.clone(),
            forbidden,
            can_undo: self.status == "playing" && self.moves.len() >= 2,
        }
    }
}

// ---- Multiplayer Room ----

#[derive(Debug, Clone, Serialize)]
pub struct SeatInfo {
    pub username: String,
    pub nickname: String,
    pub connected: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct RoomSummary {
    pub code: String,
    pub title: String,
    pub rule: RuleSet,
    pub turn_secs: u64,
    pub status: String,
    pub black_name: Option<String>,
    pub white_name: Option<String>,
    pub spectators: usize,
}

#[derive(Debug, Clone, Serialize)]
pub struct RoomSnapshot {
    pub code: String,
    pub title: String,
    pub is_public: bool,
    pub rule: RuleSet,
    pub turn_secs: u64,
    pub status: String, // "waiting" | "playing" | "finished"
    pub black: Option<SeatInfo>,
    pub white: Option<SeatInfo>,
    pub spectators: usize,
    pub grid: Vec<Vec<u8>>,
    pub moves: Vec<MoveRecord>,
    pub turn: u8,
    pub turn_remaining_secs: Option<u64>,
    pub winner: u8,
    pub win_reason: String,
    pub win_line: Vec<(usize, usize)>,
    pub forbidden: Vec<(usize, usize)>,
    pub rematch_votes: Vec<String>,
}

pub struct MpRoom {
    pub code: String,
    pub title: String,
    pub is_public: bool,
    pub rule: RuleSet,
    pub turn_secs: u64, // 0 = unlimited
    pub status: String,
    pub black: Option<SeatInfo>,
    pub white: Option<SeatInfo>,
    pub spectator_users: HashSet<String>,
    pub board: Board,
    pub moves: Vec<MoveRecord>,
    pub turn: u8,
    pub turn_started_at: Option<Instant>,
    pub winner: u8,
    pub win_reason: String,
    pub win_line: Vec<(usize, usize)>,
    pub rematch_votes: HashSet<String>,
    pub chat_history: VecDeque<ChatMessage>,
    pub next_chat_id: u64,
    pub updated_at: Instant,
    pub tx: broadcast::Sender<String>,
}

impl MpRoom {
    pub fn snapshot(&self) -> RoomSnapshot {
        let turn_remaining_secs = if self.status == "playing" && self.turn_secs > 0 {
            self.turn_started_at.map(|st| {
                let elapsed = st.elapsed().as_secs();
                self.turn_secs.saturating_sub(elapsed)
            })
        } else {
            None
        };
        let forbidden = if self.status == "playing" {
            all_forbidden_points(&self.board, self.turn, self.rule)
        } else {
            Vec::new()
        };
        RoomSnapshot {
            code: self.code.clone(),
            title: self.title.clone(),
            is_public: self.is_public,
            rule: self.rule,
            turn_secs: self.turn_secs,
            status: self.status.clone(),
            black: self.black.clone(),
            white: self.white.clone(),
            spectators: self.spectator_users.len(),
            grid: self.board.to_grid(),
            moves: self.moves.clone(),
            turn: self.turn,
            turn_remaining_secs,
            winner: self.winner,
            win_reason: self.win_reason.clone(),
            win_line: self.win_line.clone(),
            forbidden,
            rematch_votes: self.rematch_votes.iter().cloned().collect(),
        }
    }

    pub fn summary(&self) -> RoomSummary {
        RoomSummary {
            code: self.code.clone(),
            title: self.title.clone(),
            rule: self.rule,
            turn_secs: self.turn_secs,
            status: self.status.clone(),
            black_name: self.black.as_ref().map(|s| s.nickname.clone()),
            white_name: self.white.as_ref().map(|s| s.nickname.clone()),
            spectators: self.spectator_users.len(),
        }
    }

    pub fn broadcast_state(&self) {
        let payload = serde_json::json!({
            "type": "state",
            "room": self.snapshot()
        })
        .to_string();
        let _ = self.tx.send(payload);
    }

    pub fn broadcast_emote(&self, from_nick: &str, text: &str) {
        let payload = serde_json::json!({
            "type": "emote",
            "from": from_nick,
            "text": text
        })
        .to_string();
        let _ = self.tx.send(payload);
    }

    pub fn broadcast_chat(&self, msg: &ChatMessage) {
        let payload = serde_json::json!({
            "type": "chat",
            "message": msg
        })
        .to_string();
        let _ = self.tx.send(payload);
    }

    pub fn player_stone(&self, username: &str) -> u8 {
        if self.black.as_ref().map(|s| s.username.as_str()) == Some(username) {
            BLACK
        } else if self.white.as_ref().map(|s| s.username.as_str()) == Some(username) {
            WHITE
        } else {
            0
        }
    }

    pub fn finish_game(&mut self, winner: u8, reason: &str, win_line: Vec<(usize, usize)>, db: &Database) {
        self.status = "finished".to_string();
        self.winner = winner;
        self.win_reason = reason.to_string();
        self.win_line = win_line;
        self.turn_started_at = None;
        self.rematch_votes.clear();
        self.updated_at = Instant::now();

        if winner == BLACK || winner == WHITE {
            if let (Some(b), Some(w)) = (&self.black, &self.white) {
                let (win_u, lose_u) = if winner == BLACK {
                    (&b.username, &w.username)
                } else {
                    (&w.username, &b.username)
                };
                let _ = db.record_mp_result(win_u, lose_u);
            }
        }
    }

    pub fn reset_for_rematch(&mut self) {
        // Swap Black and White fairly on rematch
        std::mem::swap(&mut self.black, &mut self.white);
        self.board = Board::new();
        self.moves.clear();
        self.turn = BLACK;
        self.winner = 0;
        self.win_reason.clear();
        self.win_line.clear();
        self.rematch_votes.clear();
        self.status = "playing".to_string();
        self.turn_started_at = Some(Instant::now());
        self.updated_at = Instant::now();
    }
}

#[derive(Clone)]
pub struct GameHub {
    pub ai_games: Arc<Mutex<HashMap<String, AiGame>>>,
    pub rooms: Arc<Mutex<HashMap<String, MpRoom>>>,
}

impl GameHub {
    pub fn new() -> Self {
        Self {
            ai_games: Arc::new(Mutex::new(HashMap::new())),
            rooms: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    pub fn create_room(
        &self,
        creator_user: &str,
        creator_nick: &str,
        title: String,
        is_public: bool,
        rule: RuleSet,
        turn_secs: u64,
    ) -> Result<RoomSnapshot, &'static str> {
        let mut rooms = self.rooms.lock().expect("rooms lock");
        if rooms.len() >= MAX_ROOMS {
            // Reclaim stale rooms first
            let now = Instant::now();
            rooms.retain(|_, r| now.duration_since(r.updated_at) < Duration::from_secs(600));
            if rooms.len() >= MAX_ROOMS {
                return Err("현재 활성 방이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        let mut code = generate_room_code();
        while rooms.contains_key(&code) {
            code = generate_room_code();
        }
        let (tx, _) = broadcast::channel(64);
        let room = MpRoom {
            code: code.clone(),
            title,
            is_public,
            rule,
            turn_secs,
            status: "waiting".to_string(),
            black: Some(SeatInfo {
                username: creator_user.to_string(),
                nickname: creator_nick.to_string(),
                connected: false,
            }),
            white: None,
            spectator_users: HashSet::new(),
            board: Board::new(),
            moves: Vec::new(),
            turn: BLACK,
            turn_started_at: None,
            winner: 0,
            win_reason: String::new(),
            win_line: Vec::new(),
            rematch_votes: HashSet::new(),
            chat_history: VecDeque::with_capacity(MAX_CHAT_HISTORY),
            next_chat_id: 1,
            updated_at: Instant::now(),
            tx,
        };
        let snap = room.snapshot();
        rooms.insert(code, room);
        Ok(snap)
    }

    pub fn list_public_rooms(&self) -> Vec<RoomSummary> {
        let rooms = self.rooms.lock().expect("rooms lock");
        let mut list: Vec<RoomSummary> = rooms
            .values()
            .filter(|r| r.is_public)
            .map(|r| r.summary())
            .collect();
        list.sort_by(|a, b| {
            let ord = |s: &str| match s {
                "waiting" => 0,
                "playing" => 1,
                _ => 2,
            };
            ord(&a.status).cmp(&ord(&b.status)).then(a.code.cmp(&b.code))
        });
        list
    }

    pub fn join_ws(
        &self,
        code: &str,
        username: &str,
        nickname: &str,
    ) -> Result<(broadcast::Receiver<String>, RoomSnapshot, String, Vec<ChatMessage>), &'static str> {
        let mut rooms = self.rooms.lock().expect("rooms lock");
        let Some(room) = rooms.get_mut(code) else {
            return Err("존재하지 않거나 종료된 방입니다.");
        };

        let role: String;
        if let Some(ref mut b) = room.black {
            if b.username == username {
                b.nickname = nickname.to_string();
                b.connected = true;
                role = "black".to_string();
            } else if let Some(ref mut w) = room.white {
                if w.username == username {
                    w.nickname = nickname.to_string();
                    w.connected = true;
                    role = "white".to_string();
                } else {
                    if room.spectator_users.len() >= MAX_SPECTATORS_PER_ROOM
                        && !room.spectator_users.contains(username)
                    {
                        return Err("관전자 정원이 가득 찼습니다.");
                    }
                    room.spectator_users.insert(username.to_string());
                    role = "spectator".to_string();
                }
            } else {
                // Take White seat and start match!
                room.white = Some(SeatInfo {
                    username: username.to_string(),
                    nickname: nickname.to_string(),
                    connected: true,
                });
                if room.status == "waiting" {
                    room.status = "playing".to_string();
                    room.turn = BLACK;
                    room.turn_started_at = Some(Instant::now());
                }
                role = "white".to_string();
            }
        } else {
            room.black = Some(SeatInfo {
                username: username.to_string(),
                nickname: nickname.to_string(),
                connected: true,
            });
            role = "black".to_string();
        }

        room.updated_at = Instant::now();
        let rx = room.tx.subscribe();
        let snap = room.snapshot();
        let chat_history: Vec<ChatMessage> = room.chat_history.iter().cloned().collect();
        room.broadcast_state();
        Ok((rx, snap, role, chat_history))
    }

    pub fn leave_ws(&self, code: &str, username: &str) {
        let mut rooms = self.rooms.lock().expect("rooms lock");
        let mut remove_room = false;
        if let Some(room) = rooms.get_mut(code) {
            if let Some(ref mut b) = room.black {
                if b.username == username {
                    b.connected = false;
                }
            }
            if let Some(ref mut w) = room.white {
                if w.username == username {
                    w.connected = false;
                }
            }
            room.spectator_users.remove(username);
            room.updated_at = Instant::now();

            let b_conn = room.black.as_ref().map(|s| s.connected).unwrap_or(false);
            let w_conn = room.white.as_ref().map(|s| s.connected).unwrap_or(false);
            if !b_conn && !w_conn && room.spectator_users.is_empty() && room.status != "playing" {
                remove_room = true;
            } else {
                room.broadcast_state();
            }
        }
        if remove_room {
            rooms.remove(code);
        }
    }

    pub fn place_mp_move(
        &self,
        code: &str,
        username: &str,
        x: usize,
        y: usize,
        db: &Database,
    ) -> Result<(), String> {
        if x >= BOARD_SIZE || y >= BOARD_SIZE {
            return Err("유효하지 않은 좌표입니다.".to_string());
        }
        let mut rooms = self.rooms.lock().expect("rooms lock");
        let Some(room) = rooms.get_mut(code) else {
            return Err("방을 찾을 수 없습니다.".to_string());
        };
        if room.status != "playing" {
            return Err("현재 대국 중이 아닙니다.".to_string());
        }
        let stone = room.player_stone(username);
        if stone == 0 {
            return Err("관전자는 착수할 수 없습니다.".to_string());
        }
        if stone != room.turn {
            return Err("상대방 차례입니다.".to_string());
        }
        if room.board.get(x, y) != EMPTY {
            return Err("이미 돌이 놓인 자리입니다.".to_string());
        }
        if let Some(reason) = check_forbidden(&mut room.board, x, y, stone, room.rule) {
            return Err(format!("금수 위치입니다 ({})", reason.label_ko()));
        }

        room.board.set(x, y, stone);
        let seq = room.moves.len() + 1;
        room.moves.push(MoveRecord { x, y, stone, seq });
        room.updated_at = Instant::now();

        if let Some(win_line) = check_win_at(&room.board, x, y, stone, room.rule) {
            room.finish_game(stone, "5목 완성 승리!", win_line, db);
        } else if room.board.is_full() {
            room.finish_game(0, "무승부 (바둑판 가득 참)", Vec::new(), db);
        } else {
            room.turn = opponent(stone);
            room.turn_started_at = Some(Instant::now());
        }
        room.broadcast_state();
        Ok(())
    }

    pub fn resign_mp(&self, code: &str, username: &str, db: &Database) {
        let mut rooms = self.rooms.lock().expect("rooms lock");
        if let Some(room) = rooms.get_mut(code) {
            if room.status != "playing" {
                return;
            }
            let stone = room.player_stone(username);
            if stone == BLACK || stone == WHITE {
                let winner = opponent(stone);
                room.finish_game(winner, "상대방 기권 승리", Vec::new(), db);
                room.broadcast_state();
            }
        }
    }

    pub fn vote_rematch(&self, code: &str, username: &str) {
        let mut rooms = self.rooms.lock().expect("rooms lock");
        if let Some(room) = rooms.get_mut(code) {
            if room.status != "finished" {
                return;
            }
            let stone = room.player_stone(username);
            if stone == BLACK || stone == WHITE {
                room.rematch_votes.insert(username.to_string());
                if let (Some(b), Some(w)) = (&room.black, &room.white) {
                    if room.rematch_votes.contains(&b.username)
                        && room.rematch_votes.contains(&w.username)
                    {
                        room.reset_for_rematch();
                    }
                }
                room.broadcast_state();
            }
        }
    }

    pub fn send_emote(&self, code: &str, username: &str, emote_id: &str) {
        let Some((_, text)) = ALLOWED_EMOTES.iter().find(|&&(id, _)| id == emote_id) else {
            return;
        };
        let rooms = self.rooms.lock().expect("rooms lock");
        if let Some(room) = rooms.get(code) {
            let nick = if room.black.as_ref().map(|s| s.username.as_str()) == Some(username) {
                room.black.as_ref().map(|s| s.nickname.as_str()).unwrap_or(username)
            } else if room.white.as_ref().map(|s| s.username.as_str()) == Some(username) {
                room.white.as_ref().map(|s| s.nickname.as_str()).unwrap_or(username)
            } else {
                username
            };
            room.broadcast_emote(nick, text);
        }
    }

    pub fn post_room_chat(
        &self,
        code: &str,
        username: &str,
        fallback_nick: &str,
        raw_text: &str,
    ) -> Result<ChatMessage, &'static str> {
        let text = sanitize_chat_text(raw_text)?;
        let mut rooms = self.rooms.lock().expect("rooms lock");
        let Some(room) = rooms.get_mut(code) else {
            return Err("방을 찾을 수 없습니다.");
        };
        let from_nickname = if room.black.as_ref().map(|s| s.username.as_str()) == Some(username) {
            room.black
                .as_ref()
                .map(|s| s.nickname.clone())
                .unwrap_or_else(|| fallback_nick.to_string())
        } else if room.white.as_ref().map(|s| s.username.as_str()) == Some(username) {
            room.white
                .as_ref()
                .map(|s| s.nickname.clone())
                .unwrap_or_else(|| fallback_nick.to_string())
        } else {
            fallback_nick.to_string()
        };
        let id = room.next_chat_id;
        room.next_chat_id = room.next_chat_id.wrapping_add(1).max(1);
        let msg = ChatMessage {
            id,
            channel: room.code.clone(),
            from_username: username.to_string(),
            from_nickname,
            text,
            ts: now_unix_secs(),
        };
        if room.chat_history.len() >= MAX_CHAT_HISTORY {
            room.chat_history.pop_front();
        }
        room.chat_history.push_back(msg.clone());
        room.updated_at = Instant::now();
        room.broadcast_chat(&msg);
        Ok(msg)
    }

    /// Returns `Some((public_code, public_title))` if the user is actively connected in any MP room.
    /// Private rooms return `Some((None, None))` so secret invite codes are never leaked to the lobby.
    pub fn user_room_info(&self, username: &str) -> Option<(Option<String>, Option<String>)> {
        let rooms = self.rooms.lock().expect("rooms lock");
        for room in rooms.values() {
            let is_black = room
                .black
                .as_ref()
                .map(|s| s.connected && s.username == username)
                .unwrap_or(false);
            let is_white = room
                .white
                .as_ref()
                .map(|s| s.connected && s.username == username)
                .unwrap_or(false);
            let is_spec = room.spectator_users.contains(username);
            if is_black || is_white || is_spec {
                if room.is_public {
                    return Some((Some(room.code.clone()), Some(room.title.clone())));
                }
                return Some((None, None));
            }
        }
        None
    }

    pub fn update_nickname(&self, username: &str, nickname: &str) {
        let mut rooms = self.rooms.lock().expect("rooms lock");
        for room in rooms.values_mut() {
            let mut changed = false;
            if let Some(ref mut b) = room.black {
                if b.username == username && b.nickname != nickname {
                    b.nickname = nickname.to_string();
                    changed = true;
                }
            }
            if let Some(ref mut w) = room.white {
                if w.username == username && w.nickname != nickname {
                    w.nickname = nickname.to_string();
                    changed = true;
                }
            }
            if changed {
                room.broadcast_state();
            }
        }
    }

    /// Periodic 1s tick: enforce turn timeouts and prune stale rooms / AI sessions.
    pub fn tick(&self, db: &Database) {
        let now = Instant::now();
        {
            let mut rooms = self.rooms.lock().expect("rooms lock");
            for room in rooms.values_mut() {
                if room.status == "playing" && room.turn_secs > 0 {
                    if let Some(started) = room.turn_started_at {
                        if started.elapsed().as_secs() >= room.turn_secs {
                            let winner = opponent(room.turn);
                            room.finish_game(winner, "시간 초과 승리", Vec::new(), db);
                            room.broadcast_state();
                        }
                    }
                }
            }
            rooms.retain(|_, r| {
                let any_conn = r.black.as_ref().map(|s| s.connected).unwrap_or(false)
                    || r.white.as_ref().map(|s| s.connected).unwrap_or(false)
                    || !r.spectator_users.is_empty();
                if any_conn {
                    now.duration_since(r.updated_at) < Duration::from_secs(3600)
                } else {
                    now.duration_since(r.updated_at) < Duration::from_secs(900)
                }
            });
        }
        {
            let mut ai = self.ai_games.lock().expect("ai lock");
            ai.retain(|_, g| now.duration_since(g.updated_at) < Duration::from_secs(3600));
        }
    }
}
