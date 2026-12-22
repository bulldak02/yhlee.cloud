use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde::Serialize;
use tokio::sync::broadcast;

use crate::ai::Difficulty;
use crate::chess::{self, ChessKind, ChessState};
use crate::db::Database;
use crate::janggi::{self, Formation, JanggiKind, JanggiState};
use crate::lobby::{now_unix_secs, sanitize_chat_text, ChatMessage, MAX_CHAT_HISTORY};
use crate::room::{SeatInfo, ALLOWED_EMOTES, MAX_ROOMS, MAX_SPECTATORS_PER_ROOM};
use crate::security::generate_room_code;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum BoardGameKind {
    Janggi,
    Chess,
}

impl BoardGameKind {
    pub fn from_str_param(s: &str) -> Option<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "janggi" => Some(BoardGameKind::Janggi),
            "chess" => Some(BoardGameKind::Chess),
            _ => None,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            BoardGameKind::Janggi => "janggi",
            BoardGameKind::Chess => "chess",
        }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct PieceCell {
    pub side: u8,
    pub kind: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct LegalMoveDto {
    pub fx: usize,
    pub fy: usize,
    pub tx: usize,
    pub ty: usize,
    pub promo: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct MoveLogItem {
    pub fx: usize,
    pub fy: usize,
    pub tx: usize,
    pub ty: usize,
    pub is_pass: bool,
    pub side: u8,
    pub label: String,
    pub seq: usize,
}

#[derive(Debug, Clone)]
pub enum BoardEngine {
    Janggi(JanggiState),
    Chess(ChessState),
}

impl BoardEngine {
    pub fn kind(&self) -> BoardGameKind {
        match self {
            BoardEngine::Janggi(_) => BoardGameKind::Janggi,
            BoardEngine::Chess(_) => BoardGameKind::Chess,
        }
    }

    pub fn turn(&self) -> u8 {
        match self {
            BoardEngine::Janggi(s) => s.turn,
            BoardEngine::Chess(s) => s.turn,
        }
    }

    pub fn in_check_side(&self) -> u8 {
        match self {
            BoardEngine::Janggi(s) => {
                if s.in_check(s.turn) {
                    s.turn
                } else {
                    0
                }
            }
            BoardEngine::Chess(s) => {
                if s.in_check(s.turn) {
                    s.turn
                } else {
                    0
                }
            }
        }
    }

    pub fn can_pass(&self) -> bool {
        match self {
            BoardEngine::Janggi(s) => s.can_pass(),
            BoardEngine::Chess(_) => false,
        }
    }

    pub fn kings_facing(&self) -> bool {
        match self {
            BoardEngine::Janggi(s) => s.kings_facing(),
            BoardEngine::Chess(_) => false,
        }
    }

    pub fn grid_dto(&self) -> Vec<Vec<Option<PieceCell>>> {
        match self {
            BoardEngine::Janggi(s) => s
                .to_grid()
                .into_iter()
                .map(|row| {
                    row.into_iter()
                        .map(|opt| {
                            opt.map(|p| PieceCell {
                                side: p.side,
                                kind: format!("{:?}", p.kind).to_ascii_lowercase(),
                            })
                        })
                        .collect()
                })
                .collect(),
            BoardEngine::Chess(s) => s
                .to_grid()
                .into_iter()
                .map(|row| {
                    row.into_iter()
                        .map(|opt| {
                            opt.map(|p| PieceCell {
                                side: p.side,
                                kind: format!("{:?}", p.kind).to_ascii_lowercase(),
                            })
                        })
                        .collect()
                })
                .collect(),
        }
    }

    pub fn legal_moves_dto(&self) -> Vec<LegalMoveDto> {
        match self {
            BoardEngine::Janggi(s) => s
                .legal_moves()
                .into_iter()
                .map(|m| LegalMoveDto {
                    fx: m.fx,
                    fy: m.fy,
                    tx: m.tx,
                    ty: m.ty,
                    promo: false,
                })
                .collect(),
            BoardEngine::Chess(s) => {
                // Deduplicate promotion targets so UI sees one destination square with `promo: true`
                let mut seen = HashSet::new();
                let mut out = Vec::new();
                for m in s.legal_moves() {
                    if seen.insert((m.fx, m.fy, m.tx, m.ty)) {
                        out.push(LegalMoveDto {
                            fx: m.fx,
                            fy: m.fy,
                            tx: m.tx,
                            ty: m.ty,
                            promo: m.promo.is_some(),
                        });
                    }
                }
                out
            }
        }
    }

    pub fn scores(&self) -> (f32, f32) {
        match self {
            BoardEngine::Janggi(s) => s.material_scores(),
            BoardEngine::Chess(s) => {
                let mut w = 0i32;
                let mut b = 0i32;
                for p in s.board.iter().flatten() {
                    let v = match p.kind {
                        ChessKind::Pawn => 1,
                        ChessKind::Knight | ChessKind::Bishop => 3,
                        ChessKind::Rook => 5,
                        ChessKind::Queen => 9,
                        ChessKind::King => 0,
                    };
                    if p.side == chess::WHITE {
                        w += v;
                    } else {
                        b += v;
                    }
                }
                (w as f32, b as f32)
            }
        }
    }

    pub fn captured_lists(&self) -> (Vec<String>, Vec<String>) {
        match self {
            BoardEngine::Janggi(s) => (
                s.captured_by_cho
                    .iter()
                    .map(|k| format!("{:?}", k).to_ascii_lowercase())
                    .collect(),
                s.captured_by_han
                    .iter()
                    .map(|k| format!("{:?}", k).to_ascii_lowercase())
                    .collect(),
            ),
            BoardEngine::Chess(s) => (
                s.captured_by_white
                    .iter()
                    .map(|k| format!("{:?}", k).to_ascii_lowercase())
                    .collect(),
                s.captured_by_black
                    .iter()
                    .map(|k| format!("{:?}", k).to_ascii_lowercase())
                    .collect(),
            ),
        }
    }

    pub fn formations(&self) -> (Option<String>, Option<String>) {
        match self {
            BoardEngine::Janggi(s) => (
                Some(s.cho_formation.label_ko().to_string()),
                Some(s.han_formation.label_ko().to_string()),
            ),
            BoardEngine::Chess(_) => (None, None),
        }
    }

    pub fn apply_player_move(
        &self,
        fx: usize,
        fy: usize,
        tx: usize,
        ty: usize,
        promo: Option<&str>,
        is_pass: bool,
    ) -> Result<(Self, MoveLogItem), &'static str> {
        let side = self.turn();
        match self {
            BoardEngine::Janggi(s) => {
                let (next, mv, _, _, label) = s.try_apply_move(fx, fy, tx, ty, is_pass)?;
                Ok((
                    BoardEngine::Janggi(next),
                    MoveLogItem {
                        fx: mv.fx,
                        fy: mv.fy,
                        tx: mv.tx,
                        ty: mv.ty,
                        is_pass: mv.is_pass,
                        side,
                        label,
                        seq: 0,
                    },
                ))
            }
            BoardEngine::Chess(s) => {
                if is_pass {
                    return Err("체스에서는 한수 쉼을 할 수 없습니다.");
                }
                let pk = promo.map(|p| ChessKind::from_promo(Some(p)));
                let (next, mv, _, label) = s.try_apply_move(fx, fy, tx, ty, pk)?;
                Ok((
                    BoardEngine::Chess(next),
                    MoveLogItem {
                        fx: mv.fx,
                        fy: mv.fy,
                        tx: mv.tx,
                        ty: mv.ty,
                        is_pass: false,
                        side,
                        label,
                        seq: 0,
                    },
                ))
            }
        }
    }

    pub fn outcome(&self) -> Option<(u8, String)> {
        match self {
            BoardEngine::Janggi(s) => s.game_outcome(),
            BoardEngine::Chess(s) => s.game_outcome(),
        }
    }

    pub fn choose_ai_move(&self, diff: Difficulty) -> Option<(usize, usize, usize, usize, Option<String>, bool)> {
        match self {
            BoardEngine::Janggi(s) => janggi::choose_janggi_move(s, diff)
                .map(|m| (m.fx, m.fy, m.tx, m.ty, None, m.is_pass)),
            BoardEngine::Chess(s) => chess::choose_chess_move(s, diff)
                .map(|m| (m.fx, m.fy, m.tx, m.ty, m.promo.map(|p| p.code().to_string()), false)),
        }
    }
}

// ---- AI Game Session ----

#[derive(Debug, Clone)]
pub struct BoardAiSession {
    pub id: String,
    pub game: BoardGameKind,
    pub owner_username: String,
    pub difficulty: Difficulty,
    pub player_side: u8, // 1 = First (Cho/White), 2 = Second (Han/Black)
    pub engine: BoardEngine,
    pub history: Vec<BoardEngine>,
    pub moves: Vec<MoveLogItem>,
    pub status: String, // "playing" | "finished"
    pub winner: u8,
    pub win_reason: String,
    pub updated_at: Instant,
}

#[derive(Debug, Clone, Serialize)]
pub struct BoardAiSnapshot {
    pub game_id: String,
    pub game: BoardGameKind,
    pub difficulty: Difficulty,
    pub player_side: u8,
    pub grid: Vec<Vec<Option<PieceCell>>>,
    pub turn: u8,
    pub in_check_side: u8,
    pub can_pass: bool,
    pub kings_facing: bool,
    pub legal_moves: Vec<LegalMoveDto>,
    pub moves: Vec<MoveLogItem>,
    pub score_side1: f32,
    pub score_side2: f32,
    pub captured_by_side1: Vec<String>,
    pub captured_by_side2: Vec<String>,
    pub formation_side1: Option<String>,
    pub formation_side2: Option<String>,
    pub status: String,
    pub winner: u8,
    pub win_reason: String,
    pub can_undo: bool,
}

impl BoardAiSession {
    pub fn snapshot(&self) -> BoardAiSnapshot {
        let (s1, s2) = self.engine.scores();
        let (c1, c2) = self.engine.captured_lists();
        let (f1, f2) = self.engine.formations();
        let legal_moves = if self.status == "playing" && self.engine.turn() == self.player_side {
            self.engine.legal_moves_dto()
        } else {
            Vec::new()
        };
        BoardAiSnapshot {
            game_id: self.id.clone(),
            game: self.game,
            difficulty: self.difficulty,
            player_side: self.player_side,
            grid: self.engine.grid_dto(),
            turn: self.engine.turn(),
            in_check_side: self.engine.in_check_side(),
            can_pass: self.status == "playing"
                && self.engine.turn() == self.player_side
                && self.engine.can_pass(),
            kings_facing: self.engine.kings_facing(),
            legal_moves,
            moves: self.moves.clone(),
            score_side1: s1,
            score_side2: s2,
            captured_by_side1: c1,
            captured_by_side2: c2,
            formation_side1: f1,
            formation_side2: f2,
            status: self.status.clone(),
            winner: self.winner,
            win_reason: self.win_reason.clone(),
            can_undo: self.status == "playing" && self.history.len() >= 2,
        }
    }
}

// ---- Multiplayer Room ----

#[derive(Debug, Clone, Serialize)]
pub struct BoardRoomSummary {
    pub code: String,
    pub game: BoardGameKind,
    pub title: String,
    pub turn_secs: u64,
    pub status: String,
    pub side1_name: Option<String>,
    pub side2_name: Option<String>,
    pub spectators: usize,
}

#[derive(Debug, Clone, Serialize)]
pub struct BoardRoomSnapshot {
    pub code: String,
    pub game: BoardGameKind,
    pub title: String,
    pub is_public: bool,
    pub turn_secs: u64,
    pub status: String,
    pub side1: Option<SeatInfo>, // Cho / White
    pub side2: Option<SeatInfo>, // Han / Black
    pub spectators: usize,
    pub grid: Vec<Vec<Option<PieceCell>>>,
    pub turn: u8,
    pub in_check_side: u8,
    pub can_pass: bool,
    pub kings_facing: bool,
    pub legal_moves: Vec<LegalMoveDto>,
    pub moves: Vec<MoveLogItem>,
    pub score_side1: f32,
    pub score_side2: f32,
    pub captured_by_side1: Vec<String>,
    pub captured_by_side2: Vec<String>,
    pub formation_side1: Option<String>,
    pub formation_side2: Option<String>,
    pub turn_remaining_secs: Option<u64>,
    pub winner: u8,
    pub win_reason: String,
    pub rematch_votes: Vec<String>,
}

pub struct BoardMpRoom {
    pub code: String,
    pub game: BoardGameKind,
    pub title: String,
    pub is_public: bool,
    pub turn_secs: u64,
    pub cho_form: Formation,
    pub han_form: Formation,
    pub status: String,
    pub side1: Option<SeatInfo>,
    pub side2: Option<SeatInfo>,
    pub spectator_users: HashSet<String>,
    pub engine: BoardEngine,
    pub moves: Vec<MoveLogItem>,
    pub turn_started_at: Option<Instant>,
    pub winner: u8,
    pub win_reason: String,
    pub rematch_votes: HashSet<String>,
    pub chat_history: VecDeque<ChatMessage>,
    pub next_chat_id: u64,
    pub updated_at: Instant,
    pub tx: broadcast::Sender<String>,
}

impl BoardMpRoom {
    pub fn snapshot(&self) -> BoardRoomSnapshot {
        let turn_remaining_secs = if self.status == "playing" && self.turn_secs > 0 {
            self.turn_started_at
                .map(|st| self.turn_secs.saturating_sub(st.elapsed().as_secs()))
        } else {
            None
        };
        let (s1, s2) = self.engine.scores();
        let (c1, c2) = self.engine.captured_lists();
        let (f1, f2) = self.engine.formations();
        let legal_moves = if self.status == "playing" {
            self.engine.legal_moves_dto()
        } else {
            Vec::new()
        };
        BoardRoomSnapshot {
            code: self.code.clone(),
            game: self.game,
            title: self.title.clone(),
            is_public: self.is_public,
            turn_secs: self.turn_secs,
            status: self.status.clone(),
            side1: self.side1.clone(),
            side2: self.side2.clone(),
            spectators: self.spectator_users.len(),
            grid: self.engine.grid_dto(),
            turn: self.engine.turn(),
            in_check_side: self.engine.in_check_side(),
            can_pass: self.status == "playing" && self.engine.can_pass(),
            kings_facing: self.engine.kings_facing(),
            legal_moves,
            moves: self.moves.clone(),
            score_side1: s1,
            score_side2: s2,
            captured_by_side1: c1,
            captured_by_side2: c2,
            formation_side1: f1,
            formation_side2: f2,
            turn_remaining_secs,
            winner: self.winner,
            win_reason: self.win_reason.clone(),
            rematch_votes: self.rematch_votes.iter().cloned().collect(),
        }
    }

    pub fn summary(&self) -> BoardRoomSummary {
        BoardRoomSummary {
            code: self.code.clone(),
            game: self.game,
            title: self.title.clone(),
            turn_secs: self.turn_secs,
            status: self.status.clone(),
            side1_name: self.side1.as_ref().map(|s| s.nickname.clone()),
            side2_name: self.side2.as_ref().map(|s| s.nickname.clone()),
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

    pub fn player_side(&self, username: &str) -> u8 {
        if self.side1.as_ref().map(|s| s.username.as_str()) == Some(username) {
            1
        } else if self.side2.as_ref().map(|s| s.username.as_str()) == Some(username) {
            2
        } else {
            0
        }
    }

    pub fn finish_game(&mut self, winner: u8, reason: &str, db: &Database) {
        self.status = "finished".to_string();
        self.winner = winner;
        self.win_reason = reason.to_string();
        self.turn_started_at = None;
        self.rematch_votes.clear();
        self.updated_at = Instant::now();

        if let (Some(s1), Some(s2)) = (&self.side1, &self.side2) {
            if winner == 1 {
                let _ = db.record_game_mp_result(self.game.as_str(), &s1.username, &s2.username);
            } else if winner == 2 {
                let _ = db.record_game_mp_result(self.game.as_str(), &s2.username, &s1.username);
            } else {
                let _ = db.record_game_mp_draw(self.game.as_str(), &s1.username, &s2.username);
            }
        }
    }

    pub fn reset_for_rematch(&mut self) {
        std::mem::swap(&mut self.side1, &mut self.side2);
        self.engine = match self.game {
            BoardGameKind::Janggi => BoardEngine::Janggi(JanggiState::new(self.cho_form, self.han_form)),
            BoardGameKind::Chess => BoardEngine::Chess(ChessState::new()),
        };
        self.moves.clear();
        self.winner = 0;
        self.win_reason.clear();
        self.rematch_votes.clear();
        self.status = "playing".to_string();
        self.turn_started_at = Some(Instant::now());
        self.updated_at = Instant::now();
    }
}

#[derive(Clone)]
pub struct BoardGameHub {
    pub ai_games: Arc<Mutex<HashMap<String, BoardAiSession>>>,
    pub rooms: Arc<Mutex<HashMap<String, BoardMpRoom>>>,
}

impl BoardGameHub {
    pub fn new() -> Self {
        Self {
            ai_games: Arc::new(Mutex::new(HashMap::new())),
            rooms: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    pub fn create_room(
        &self,
        game: BoardGameKind,
        creator_user: &str,
        creator_nick: &str,
        title: String,
        is_public: bool,
        turn_secs: u64,
        cho_form: Formation,
        han_form: Formation,
    ) -> Result<BoardRoomSnapshot, &'static str> {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        if rooms.len() >= MAX_ROOMS {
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
        let engine = match game {
            BoardGameKind::Janggi => BoardEngine::Janggi(JanggiState::new(cho_form, han_form)),
            BoardGameKind::Chess => BoardEngine::Chess(ChessState::new()),
        };
        let room = BoardMpRoom {
            code: code.clone(),
            game,
            title,
            is_public,
            turn_secs,
            cho_form,
            han_form,
            status: "waiting".to_string(),
            side1: Some(SeatInfo {
                username: creator_user.to_string(),
                nickname: creator_nick.to_string(),
                connected: false,
            }),
            side2: None,
            spectator_users: HashSet::new(),
            engine,
            moves: Vec::new(),
            turn_started_at: None,
            winner: 0,
            win_reason: String::new(),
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

    pub fn list_public_rooms(&self, game: BoardGameKind) -> Vec<BoardRoomSummary> {
        let rooms = self.rooms.lock().expect("board rooms lock");
        let mut list: Vec<BoardRoomSummary> = rooms
            .values()
            .filter(|r| r.is_public && r.game == game)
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
        game: BoardGameKind,
        code: &str,
        username: &str,
        nickname: &str,
    ) -> Result<(broadcast::Receiver<String>, BoardRoomSnapshot, String, Vec<ChatMessage>), &'static str> {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        let Some(room) = rooms.get_mut(code) else {
            return Err("존재하지 않거나 종료된 방입니다.");
        };
        if room.game != game {
            return Err("다른 게임의 방 코드입니다.");
        }

        let role: String;
        if let Some(ref mut s1) = room.side1 {
            if s1.username == username {
                s1.nickname = nickname.to_string();
                s1.connected = true;
                role = "side1".to_string();
            } else if let Some(ref mut s2) = room.side2 {
                if s2.username == username {
                    s2.nickname = nickname.to_string();
                    s2.connected = true;
                    role = "side2".to_string();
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
                room.side2 = Some(SeatInfo {
                    username: username.to_string(),
                    nickname: nickname.to_string(),
                    connected: true,
                });
                if room.status == "waiting" {
                    room.status = "playing".to_string();
                    room.turn_started_at = Some(Instant::now());
                }
                role = "side2".to_string();
            }
        } else {
            room.side1 = Some(SeatInfo {
                username: username.to_string(),
                nickname: nickname.to_string(),
                connected: true,
            });
            role = "side1".to_string();
        }

        room.updated_at = Instant::now();
        let rx = room.tx.subscribe();
        let snap = room.snapshot();
        let chat_history: Vec<ChatMessage> = room.chat_history.iter().cloned().collect();
        room.broadcast_state();
        Ok((rx, snap, role, chat_history))
    }

    pub fn leave_ws(&self, code: &str, username: &str) {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        let mut remove_room = false;
        if let Some(room) = rooms.get_mut(code) {
            if let Some(ref mut s1) = room.side1 {
                if s1.username == username {
                    s1.connected = false;
                }
            }
            if let Some(ref mut s2) = room.side2 {
                if s2.username == username {
                    s2.connected = false;
                }
            }
            room.spectator_users.remove(username);
            room.updated_at = Instant::now();

            let s1_conn = room.side1.as_ref().map(|s| s.connected).unwrap_or(false);
            let s2_conn = room.side2.as_ref().map(|s| s.connected).unwrap_or(false);
            if !s1_conn && !s2_conn && room.spectator_users.is_empty() && room.status != "playing" {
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
        fx: usize,
        fy: usize,
        tx: usize,
        ty: usize,
        promo: Option<&str>,
        is_pass: bool,
        db: &Database,
    ) -> Result<(), String> {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        let Some(room) = rooms.get_mut(code) else {
            return Err("방을 찾을 수 없습니다.".to_string());
        };
        if room.status != "playing" {
            return Err("현재 대국 중이 아닙니다.".to_string());
        }
        let side = room.player_side(username);
        if side == 0 {
            return Err("관전자는 둘 수 없습니다.".to_string());
        }
        if side != room.engine.turn() {
            return Err("상대방 차례입니다.".to_string());
        }

        let (next_engine, mut rec) = room
            .engine
            .apply_player_move(fx, fy, tx, ty, promo, is_pass)
            .map_err(|e| e.to_string())?;
        rec.seq = room.moves.len() + 1;
        room.engine = next_engine;
        room.moves.push(rec);
        room.updated_at = Instant::now();

        if let Some((winner, reason)) = room.engine.outcome() {
            room.finish_game(winner, &reason, db);
        } else {
            room.turn_started_at = Some(Instant::now());
        }
        room.broadcast_state();
        Ok(())
    }

    pub fn resign_mp(&self, code: &str, username: &str, db: &Database) {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        if let Some(room) = rooms.get_mut(code) {
            if room.status != "playing" {
                return;
            }
            let side = room.player_side(username);
            if side == 1 || side == 2 {
                let winner = if side == 1 { 2 } else { 1 };
                room.finish_game(winner, "상대방 기권 승리", db);
                room.broadcast_state();
            }
        }
    }

    pub fn vote_rematch(&self, code: &str, username: &str) {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        if let Some(room) = rooms.get_mut(code) {
            if room.status != "finished" {
                return;
            }
            let side = room.player_side(username);
            if side == 1 || side == 2 {
                room.rematch_votes.insert(username.to_string());
                if let (Some(s1), Some(s2)) = (&room.side1, &room.side2) {
                    if room.rematch_votes.contains(&s1.username)
                        && room.rematch_votes.contains(&s2.username)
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
        let rooms = self.rooms.lock().expect("board rooms lock");
        if let Some(room) = rooms.get(code) {
            let nick = if room.side1.as_ref().map(|s| s.username.as_str()) == Some(username) {
                room.side1.as_ref().map(|s| s.nickname.as_str()).unwrap_or(username)
            } else if room.side2.as_ref().map(|s| s.username.as_str()) == Some(username) {
                room.side2.as_ref().map(|s| s.nickname.as_str()).unwrap_or(username)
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
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        let Some(room) = rooms.get_mut(code) else {
            return Err("방을 찾을 수 없습니다.");
        };
        let from_nickname = if room.side1.as_ref().map(|s| s.username.as_str()) == Some(username) {
            room.side1
                .as_ref()
                .map(|s| s.nickname.clone())
                .unwrap_or_else(|| fallback_nick.to_string())
        } else if room.side2.as_ref().map(|s| s.username.as_str()) == Some(username) {
            room.side2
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

    /// Returns `Some((game_str, public_code, public_title))` if user is actively in a Janggi/Chess room.
    pub fn user_room_info(
        &self,
        username: &str,
    ) -> Option<(Option<String>, Option<String>, Option<String>)> {
        let rooms = self.rooms.lock().expect("board rooms lock");
        for room in rooms.values() {
            let is_s1 = room
                .side1
                .as_ref()
                .map(|s| s.connected && s.username == username)
                .unwrap_or(false);
            let is_s2 = room
                .side2
                .as_ref()
                .map(|s| s.connected && s.username == username)
                .unwrap_or(false);
            let is_spec = room.spectator_users.contains(username);
            if is_s1 || is_s2 || is_spec {
                if room.is_public {
                    return Some((
                        Some(room.game.as_str().to_string()),
                        Some(room.code.clone()),
                        Some(room.title.clone()),
                    ));
                }
                return Some((None, None, None));
            }
        }
        None
    }

    pub fn update_nickname(&self, username: &str, nickname: &str) {
        let mut rooms = self.rooms.lock().expect("board rooms lock");
        for room in rooms.values_mut() {
            let mut changed = false;
            if let Some(ref mut s1) = room.side1 {
                if s1.username == username && s1.nickname != nickname {
                    s1.nickname = nickname.to_string();
                    changed = true;
                }
            }
            if let Some(ref mut s2) = room.side2 {
                if s2.username == username && s2.nickname != nickname {
                    s2.nickname = nickname.to_string();
                    changed = true;
                }
            }
            if changed {
                room.broadcast_state();
            }
        }
    }

    pub fn tick(&self, db: &Database) {
        let now = Instant::now();
        {
            let mut rooms = self.rooms.lock().expect("board rooms lock");
            for room in rooms.values_mut() {
                if room.status == "playing" && room.turn_secs > 0 {
                    if let Some(started) = room.turn_started_at {
                        if started.elapsed().as_secs() >= room.turn_secs {
                            let winner = if room.engine.turn() == 1 { 2 } else { 1 };
                            room.finish_game(winner, "시간 초과 승리", db);
                            room.broadcast_state();
                        }
                    }
                }
            }
            rooms.retain(|_, r| {
                let any_conn = r.side1.as_ref().map(|s| s.connected).unwrap_or(false)
                    || r.side2.as_ref().map(|s| s.connected).unwrap_or(false)
                    || !r.spectator_users.is_empty();
                if any_conn {
                    now.duration_since(r.updated_at) < Duration::from_secs(3600)
                } else {
                    now.duration_since(r.updated_at) < Duration::from_secs(900)
                }
            });
        }
        {
            let mut ai = self.ai_games.lock().expect("board ai lock");
            ai.retain(|_, g| now.duration_since(g.updated_at) < Duration::from_secs(3600));
        }
    }
}
