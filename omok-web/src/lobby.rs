use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::Serialize;
use tokio::sync::broadcast;

pub const MAX_CHAT_HISTORY: usize = 60;
pub const MAX_CHAT_LEN: usize = 200;

pub fn now_unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

/// Sanitize a chat message: replace line breaks/tabs with spaces, strip remaining control
/// characters, trim edges, and enforce 1..=MAX_CHAT_LEN characters.
pub fn sanitize_chat_text(raw: &str) -> Result<String, &'static str> {
    let mut cleaned = String::with_capacity(raw.len());
    for c in raw.chars() {
        if matches!(c, '\r' | '\n' | '\t') {
            cleaned.push(' ');
        } else if !c.is_control() {
            cleaned.push(c);
        }
    }
    let trimmed = cleaned.trim().to_string();
    let len = trimmed.chars().count();
    if len == 0 {
        return Err("메시지를 입력해 주세요.");
    }
    if len > MAX_CHAT_LEN {
        return Err("채팅 메시지는 최대 200자까지 입력할 수 있습니다.");
    }
    Ok(trimmed)
}

#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct OnlineUser {
    pub username: String,
    pub nickname: String,
    pub status: String, // "lobby" | "ai" | "janggi_ai" | "chess_ai" | "room"
    pub room_game: Option<String>, // "omok" | "janggi" | "chess" (only if public)
    pub room_code: Option<String>,
    pub room_title: Option<String>,
    pub connected_at: u64,
}

#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct ChatMessage {
    pub id: u64,
    pub channel: String, // "global" or room code
    pub from_username: String,
    pub from_nickname: String,
    pub text: String,
    pub ts: u64,
}

struct OnlineEntry {
    username: String,
    nickname: String,
    status: String,
    room_game: Option<String>,
    room_code: Option<String>,
    room_title: Option<String>,
    connected_at: u64,
    connections: HashSet<u64>,
}

impl OnlineEntry {
    fn to_public(&self) -> OnlineUser {
        OnlineUser {
            username: self.username.clone(),
            nickname: self.nickname.clone(),
            status: self.status.clone(),
            room_game: self.room_game.clone(),
            room_code: self.room_code.clone(),
            room_title: self.room_title.clone(),
            connected_at: self.connected_at,
        }
    }
}

struct LobbyInner {
    next_conn_id: u64,
    next_msg_id: u64,
    users: HashMap<String, OnlineEntry>,
    chat_history: VecDeque<ChatMessage>,
}

impl LobbyInner {
    fn sorted_users(&self) -> Vec<OnlineUser> {
        let mut list: Vec<OnlineUser> = self.users.values().map(OnlineEntry::to_public).collect();
        list.sort_by(|a, b| {
            a.username
                .to_ascii_lowercase()
                .cmp(&b.username.to_ascii_lowercase())
                .then(a.username.cmp(&b.username))
        });
        list
    }
}

#[derive(Clone)]
pub struct LobbyHub {
    inner: Arc<Mutex<LobbyInner>>,
    tx: broadcast::Sender<String>,
}

impl LobbyHub {
    pub fn new() -> Self {
        let (tx, _) = broadcast::channel(128);
        Self {
            inner: Arc::new(Mutex::new(LobbyInner {
                next_conn_id: 1,
                next_msg_id: 1,
                users: HashMap::new(),
                chat_history: VecDeque::with_capacity(MAX_CHAT_HISTORY),
            })),
            tx,
        }
    }

    fn broadcast_presence(&self, users: &[OnlineUser]) {
        let payload = serde_json::json!({
            "type": "presence",
            "users": users
        })
        .to_string();
        let _ = self.tx.send(payload);
    }

    pub fn connect(
        &self,
        username: &str,
        nickname: &str,
        status: &str,
        room_game: Option<String>,
        room_code: Option<String>,
        room_title: Option<String>,
    ) -> (u64, broadcast::Receiver<String>, Vec<OnlineUser>, Vec<ChatMessage>) {
        let rx = self.tx.subscribe();
        let (conn_id, users, history, should_broadcast) = {
            let mut inner = self.inner.lock().expect("lobby lock");
            let conn_id = inner.next_conn_id;
            inner.next_conn_id = inner.next_conn_id.wrapping_add(1).max(1);

            let mut changed = false;
            if let Some(entry) = inner.users.get_mut(username) {
                entry.connections.insert(conn_id);
                if entry.nickname != nickname {
                    entry.nickname = nickname.to_string();
                    changed = true;
                }
                if status == "room"
                    && (entry.status != "room"
                        || entry.room_game != room_game
                        || entry.room_code != room_code
                        || entry.room_title != room_title)
                {
                    entry.status = status.to_string();
                    entry.room_game = room_game;
                    entry.room_code = room_code;
                    entry.room_title = room_title;
                    changed = true;
                }
            } else {
                let mut connections = HashSet::new();
                connections.insert(conn_id);
                inner.users.insert(
                    username.to_string(),
                    OnlineEntry {
                        username: username.to_string(),
                        nickname: nickname.to_string(),
                        status: status.to_string(),
                        room_game,
                        room_code,
                        room_title,
                        connected_at: now_unix_secs(),
                        connections,
                    },
                );
                changed = true;
            }

            let users = inner.sorted_users();
            let history: Vec<ChatMessage> = inner.chat_history.iter().cloned().collect();
            (conn_id, users, history, changed)
        };

        if should_broadcast {
            self.broadcast_presence(&users);
        }
        (conn_id, rx, users, history)
    }

    pub fn disconnect(&self, conn_id: u64, username: &str) {
        let updated_users = {
            let mut inner = self.inner.lock().expect("lobby lock");
            let mut removed_user = false;
            if let Some(entry) = inner.users.get_mut(username) {
                entry.connections.remove(&conn_id);
                if entry.connections.is_empty() {
                    removed_user = true;
                }
            }
            if removed_user {
                inner.users.remove(username);
                Some(inner.sorted_users())
            } else {
                None
            }
        };

        if let Some(users) = updated_users {
            self.broadcast_presence(&users);
        }
    }

    pub fn set_activity(
        &self,
        username: &str,
        status: &str,
        room_game: Option<String>,
        room_code: Option<String>,
        room_title: Option<String>,
    ) {
        let updated_users = {
            let mut inner = self.inner.lock().expect("lobby lock");
            if let Some(entry) = inner.users.get_mut(username) {
                if entry.status != status
                    || entry.room_game != room_game
                    || entry.room_code != room_code
                    || entry.room_title != room_title
                {
                    entry.status = status.to_string();
                    entry.room_game = room_game;
                    entry.room_code = room_code;
                    entry.room_title = room_title;
                    Some(inner.sorted_users())
                } else {
                    None
                }
            } else {
                None
            }
        };

        if let Some(users) = updated_users {
            self.broadcast_presence(&users);
        }
    }

    pub fn update_nickname(&self, username: &str, nickname: &str) {
        let updated_users = {
            let mut inner = self.inner.lock().expect("lobby lock");
            if let Some(entry) = inner.users.get_mut(username) {
                if entry.nickname != nickname {
                    entry.nickname = nickname.to_string();
                    Some(inner.sorted_users())
                } else {
                    None
                }
            } else {
                None
            }
        };

        if let Some(users) = updated_users {
            self.broadcast_presence(&users);
        }
    }

    pub fn post_chat(
        &self,
        username: &str,
        fallback_nickname: &str,
        raw_text: &str,
    ) -> Result<ChatMessage, &'static str> {
        let text = sanitize_chat_text(raw_text)?;
        let msg = {
            let mut inner = self.inner.lock().expect("lobby lock");
            let id = inner.next_msg_id;
            inner.next_msg_id = inner.next_msg_id.wrapping_add(1).max(1);

            let from_nickname = inner
                .users
                .get(username)
                .map(|u| u.nickname.clone())
                .unwrap_or_else(|| fallback_nickname.to_string());

            let msg = ChatMessage {
                id,
                channel: "global".to_string(),
                from_username: username.to_string(),
                from_nickname,
                text,
                ts: now_unix_secs(),
            };
            if inner.chat_history.len() >= MAX_CHAT_HISTORY {
                inner.chat_history.pop_front();
            }
            inner.chat_history.push_back(msg.clone());
            msg
        };

        let payload = serde_json::json!({
            "type": "chat",
            "message": msg
        })
        .to_string();
        let _ = self.tx.send(payload);
        Ok(msg)
    }

    pub fn snapshot(&self) -> (Vec<OnlineUser>, Vec<ChatMessage>) {
        let inner = self.inner.lock().expect("lobby lock");
        (
            inner.sorted_users(),
            inner.chat_history.iter().cloned().collect(),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_multi_tab_presence_lifecycle() {
        let hub = LobbyHub::new();

        let (c1, mut rx1, users1, _) = hub.connect("yhlee", "영희", "lobby", None, None, None);
        assert_eq!(users1.len(), 1);
        assert_eq!(users1[0].username, "yhlee");

        // Second tab for same user should not duplicate user
        let (c2, _rx2, users2, _) = hub.connect("yhlee", "영희", "lobby", None, None, None);
        assert_eq!(users2.len(), 1);

        // Second distinct user connects -> rx1 receives presence broadcast
        let (c3, _rx3, users3, _) = hub.connect("alpha", "알파", "ai", None, None, None);
        assert_eq!(users3.len(), 2);
        assert_eq!(users3[0].username, "alpha");
        assert_eq!(users3[1].username, "yhlee");

        // Drain initial presence and check alpha broadcast arrived
        let mut saw_two = false;
        while let Ok(raw) = rx1.try_recv() {
            if raw.contains("\"alpha\"") && raw.contains("\"yhlee\"") {
                saw_two = true;
            }
        }
        assert!(saw_two);

        // Closing 1st tab keeps yhlee online
        hub.disconnect(c1, "yhlee");
        let (snap_mid, _) = hub.snapshot();
        assert_eq!(snap_mid.len(), 2);

        // Closing 2nd tab removes yhlee
        hub.disconnect(c2, "yhlee");
        let (snap_after, _) = hub.snapshot();
        assert_eq!(snap_after.len(), 1);
        assert_eq!(snap_after[0].username, "alpha");

        hub.disconnect(c3, "alpha");
        assert!(hub.snapshot().0.is_empty());
    }

    #[test]
    fn test_activity_and_nickname_updates() {
        let hub = LobbyHub::new();
        let (c1, mut rx, _, _) = hub.connect("yhlee", "영희", "lobby", None, None, None);

        hub.set_activity("yhlee", "room", Some("omok".to_string()), Some("ABC123".to_string()), Some("친선방".to_string()));
        hub.update_nickname("yhlee", "오목고수");

        let (users, _) = hub.snapshot();
        assert_eq!(users[0].status, "room");
        assert_eq!(users[0].room_code.as_deref(), Some("ABC123"));
        assert_eq!(users[0].room_title.as_deref(), Some("친선방"));
        assert_eq!(users[0].nickname, "오목고수");

        let mut saw_nick = false;
        while let Ok(raw) = rx.try_recv() {
            if raw.contains("오목고수") {
                saw_nick = true;
            }
        }
        assert!(saw_nick);
        hub.disconnect(c1, "yhlee");
    }

    #[test]
    fn test_chat_sanitization_and_ring_buffer() {
        assert!(sanitize_chat_text("   \r\n\t  ").is_err());
        assert!(sanitize_chat_text(&"가".repeat(MAX_CHAT_LEN + 1)).is_err());
        assert_eq!(
            sanitize_chat_text("  안녕\n하세요\x07!  ").unwrap(),
            "안녕 하세요!"
        );

        let hub = LobbyHub::new();
        let (c1, _rx, _, _) = hub.connect("yhlee", "영희", "lobby", None, None, None);
        for i in 1..=(MAX_CHAT_HISTORY + 15) {
            let msg = hub
                .post_chat("yhlee", "영희", &format!("메시지 {}", i))
                .expect("valid chat");
            assert_eq!(msg.from_username, "yhlee");
            assert_eq!(msg.channel, "global");
        }
        let (_, history) = hub.snapshot();
        assert_eq!(history.len(), MAX_CHAT_HISTORY);
        assert_eq!(history.first().unwrap().text, "메시지 16");
        assert_eq!(history.last().unwrap().text, format!("메시지 {}", MAX_CHAT_HISTORY + 15));
        hub.disconnect(c1, "yhlee");
    }
}
