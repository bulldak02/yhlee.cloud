use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, Result as SqlResult};
use serde::Serialize;

use crate::security::{generate_token, SESSION_TTL_SECS};

#[derive(Debug, Clone, Serialize)]
pub struct UserProfile {
    pub username: String,
    pub email: String,
    pub role: String,
    pub nickname: String,
    pub mp_wins: i64,
    pub mp_losses: i64,
    pub mp_streak: i64,
    pub ai_beg_wins: i64,
    pub ai_mid_wins: i64,
    pub ai_adv_wins: i64,
}

#[derive(Debug, Clone, Serialize)]
pub struct LeaderboardRow {
    pub username: String,
    pub nickname: String,
    pub mp_wins: i64,
    pub mp_losses: i64,
    pub mp_streak: i64,
    pub ai_adv_wins: i64,
    pub best_adv_moves: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Default)]
pub struct GameStats {
    pub mp_wins: i64,
    pub mp_losses: i64,
    pub mp_draws: i64,
    pub mp_streak: i64,
    pub ai_beg_wins: i64,
    pub ai_mid_wins: i64,
    pub ai_adv_wins: i64,
    pub best_adv_moves: Option<i64>,
}

#[derive(Debug, Clone, Serialize)]
pub struct GameLeaderboardRow {
    pub username: String,
    pub nickname: String,
    pub mp_wins: i64,
    pub mp_losses: i64,
    pub mp_draws: i64,
    pub mp_streak: i64,
    pub ai_adv_wins: i64,
    pub best_adv_moves: Option<i64>,
}

#[derive(Clone)]
pub struct Database {
    conn: Arc<Mutex<Connection>>,
}

fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64
}

impl Database {
    pub fn open<P: AsRef<Path>>(path: P) -> SqlResult<Self> {
        if let Some(parent) = path.as_ref().parent() {
            if !parent.as_os_str().is_empty() {
                let _ = std::fs::create_dir_all(parent);
            }
        }
        let conn = Connection::open(path)?;
        let db = Self {
            conn: Arc::new(Mutex::new(conn)),
        };
        db.init_schema()?;
        Ok(db)
    }

    fn init_schema(&self) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            CREATE TABLE IF NOT EXISTS users (
                username TEXT PRIMARY KEY,
                email TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'user',
                nickname TEXT NOT NULL,
                mp_wins INTEGER NOT NULL DEFAULT 0,
                mp_losses INTEGER NOT NULL DEFAULT 0,
                mp_streak INTEGER NOT NULL DEFAULT 0,
                ai_beg_wins INTEGER NOT NULL DEFAULT 0,
                ai_mid_wins INTEGER NOT NULL DEFAULT 0,
                ai_adv_wins INTEGER NOT NULL DEFAULT 0,
                best_adv_moves INTEGER,
                created_at TEXT NOT NULL DEFAULT (datetime('now', '+9 hours'))
            );
            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                username TEXT NOT NULL,
                expires_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS game_stats (
                username TEXT NOT NULL,
                game TEXT NOT NULL,
                mp_wins INTEGER NOT NULL DEFAULT 0,
                mp_losses INTEGER NOT NULL DEFAULT 0,
                mp_draws INTEGER NOT NULL DEFAULT 0,
                mp_streak INTEGER NOT NULL DEFAULT 0,
                ai_beg_wins INTEGER NOT NULL DEFAULT 0,
                ai_mid_wins INTEGER NOT NULL DEFAULT 0,
                ai_adv_wins INTEGER NOT NULL DEFAULT 0,
                best_adv_moves INTEGER,
                PRIMARY KEY (username, game)
            );
            ",
        )?;
        Ok(())
    }

    pub fn upsert_sso_user(&self, username: &str, email: &str, role: &str) -> SqlResult<UserProfile> {
        let conn = self.conn.lock().expect("db lock");
        conn.execute(
            "INSERT INTO users (username, email, role, nickname)
             VALUES (?1, ?2, ?3, ?1)
             ON CONFLICT(username) DO UPDATE SET email = excluded.email, role = excluded.role",
            params![username, email, role],
        )?;
        Self::fetch_user_locked(&conn, username)?
            .ok_or(rusqlite::Error::QueryReturnedNoRows)
    }

    fn fetch_user_locked(conn: &Connection, username: &str) -> SqlResult<Option<UserProfile>> {
        let res = conn.query_row(
            "SELECT username, email, role, nickname, mp_wins, mp_losses, mp_streak,
                    ai_beg_wins, ai_mid_wins, ai_adv_wins
             FROM users WHERE username = ?1",
            params![username],
            |r| {
                Ok(UserProfile {
                    username: r.get(0)?,
                    email: r.get(1)?,
                    role: r.get(2)?,
                    nickname: r.get(3)?,
                    mp_wins: r.get(4)?,
                    mp_losses: r.get(5)?,
                    mp_streak: r.get(6)?,
                    ai_beg_wins: r.get(7)?,
                    ai_mid_wins: r.get(8)?,
                    ai_adv_wins: r.get(9)?,
                })
            },
        );
        match res {
            Ok(u) => Ok(Some(u)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn create_session(&self, username: &str) -> SqlResult<String> {
        let conn = self.conn.lock().expect("db lock");
        let now = now_unix();
        let _ = conn.execute("DELETE FROM sessions WHERE expires_at < ?1", params![now]);
        let tok = generate_token();
        conn.execute(
            "INSERT INTO sessions (token, username, expires_at) VALUES (?1, ?2, ?3)",
            params![tok, username, now + SESSION_TTL_SECS],
        )?;
        Ok(tok)
    }

    pub fn get_user_by_session(&self, token: &str) -> SqlResult<Option<UserProfile>> {
        let conn = self.conn.lock().expect("db lock");
        let now = now_unix();
        let uname: Result<String, _> = conn.query_row(
            "SELECT username FROM sessions WHERE token = ?1 AND expires_at > ?2",
            params![token, now],
            |r| r.get(0),
        );
        match uname {
            Ok(u) => Self::fetch_user_locked(&conn, &u),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn delete_session(&self, token: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        conn.execute("DELETE FROM sessions WHERE token = ?1", params![token])?;
        Ok(())
    }

    pub fn update_nickname(&self, username: &str, nickname: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        conn.execute(
            "UPDATE users SET nickname = ?1 WHERE username = ?2",
            params![nickname, username],
        )?;
        Ok(())
    }

    pub fn record_ai_win(&self, username: &str, difficulty: &str, move_count: usize) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        match difficulty {
            "beginner" => {
                conn.execute(
                    "UPDATE users SET ai_beg_wins = ai_beg_wins + 1 WHERE username = ?1",
                    params![username],
                )?;
            }
            "intermediate" => {
                conn.execute(
                    "UPDATE users SET ai_mid_wins = ai_mid_wins + 1 WHERE username = ?1",
                    params![username],
                )?;
            }
            "advanced" => {
                conn.execute(
                    "UPDATE users
                     SET ai_adv_wins = ai_adv_wins + 1,
                         best_adv_moves = CASE
                             WHEN best_adv_moves IS NULL OR ?2 < best_adv_moves THEN ?2
                             ELSE best_adv_moves
                         END
                     WHERE username = ?1",
                    params![username, move_count as i64],
                )?;
            }
            _ => {}
        }
        Ok(())
    }

    pub fn record_mp_result(&self, winner: &str, loser: &str) -> SqlResult<()> {
        if winner == loser {
            return Ok(());
        }
        let conn = self.conn.lock().expect("db lock");
        conn.execute(
            "UPDATE users SET mp_wins = mp_wins + 1, mp_streak = mp_streak + 1 WHERE username = ?1",
            params![winner],
        )?;
        conn.execute(
            "UPDATE users SET mp_losses = mp_losses + 1, mp_streak = 0 WHERE username = ?1",
            params![loser],
        )?;
        Ok(())
    }

    pub fn get_leaderboard(&self) -> SqlResult<Vec<LeaderboardRow>> {
        let conn = self.conn.lock().expect("db lock");
        let mut stmt = conn.prepare(
            "SELECT username, nickname, mp_wins, mp_losses, mp_streak, ai_adv_wins, best_adv_moves
             FROM users
             ORDER BY (mp_wins * 3 + ai_adv_wins * 2) DESC, mp_wins DESC, ai_adv_wins DESC, username ASC
             LIMIT 30",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(LeaderboardRow {
                username: r.get(0)?,
                nickname: r.get(1)?,
                mp_wins: r.get(2)?,
                mp_losses: r.get(3)?,
                mp_streak: r.get(4)?,
                ai_adv_wins: r.get(5)?,
                best_adv_moves: r.get(6)?,
            })
        })?;
        let mut list = Vec::new();
        for row in rows {
            list.push(row?);
        }
        Ok(list)
    }

    pub fn get_game_stats(&self, username: &str, game: &str) -> SqlResult<GameStats> {
        let conn = self.conn.lock().expect("db lock");
        let res = conn.query_row(
            "SELECT mp_wins, mp_losses, mp_draws, mp_streak,
                    ai_beg_wins, ai_mid_wins, ai_adv_wins, best_adv_moves
             FROM game_stats WHERE username = ?1 AND game = ?2",
            params![username, game],
            |r| {
                Ok(GameStats {
                    mp_wins: r.get(0)?,
                    mp_losses: r.get(1)?,
                    mp_draws: r.get(2)?,
                    mp_streak: r.get(3)?,
                    ai_beg_wins: r.get(4)?,
                    ai_mid_wins: r.get(5)?,
                    ai_adv_wins: r.get(6)?,
                    best_adv_moves: r.get(7)?,
                })
            },
        );
        match res {
            Ok(s) => Ok(s),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(GameStats::default()),
            Err(e) => Err(e),
        }
    }

    pub fn record_game_ai_win(
        &self,
        username: &str,
        game: &str,
        difficulty: &str,
        move_count: usize,
    ) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        conn.execute(
            "INSERT OR IGNORE INTO game_stats (username, game) VALUES (?1, ?2)",
            params![username, game],
        )?;
        match difficulty {
            "beginner" => {
                conn.execute(
                    "UPDATE game_stats SET ai_beg_wins = ai_beg_wins + 1
                     WHERE username = ?1 AND game = ?2",
                    params![username, game],
                )?;
            }
            "intermediate" => {
                conn.execute(
                    "UPDATE game_stats SET ai_mid_wins = ai_mid_wins + 1
                     WHERE username = ?1 AND game = ?2",
                    params![username, game],
                )?;
            }
            "advanced" => {
                conn.execute(
                    "UPDATE game_stats
                     SET ai_adv_wins = ai_adv_wins + 1,
                         best_adv_moves = CASE
                             WHEN best_adv_moves IS NULL OR ?3 < best_adv_moves THEN ?3
                             ELSE best_adv_moves
                         END
                     WHERE username = ?1 AND game = ?2",
                    params![username, game, move_count as i64],
                )?;
            }
            _ => {}
        }
        Ok(())
    }

    pub fn record_game_mp_result(&self, game: &str, winner: &str, loser: &str) -> SqlResult<()> {
        if winner == loser {
            return Ok(());
        }
        let conn = self.conn.lock().expect("db lock");
        conn.execute(
            "INSERT OR IGNORE INTO game_stats (username, game) VALUES (?1, ?2)",
            params![winner, game],
        )?;
        conn.execute(
            "INSERT OR IGNORE INTO game_stats (username, game) VALUES (?1, ?2)",
            params![loser, game],
        )?;
        conn.execute(
            "UPDATE game_stats SET mp_wins = mp_wins + 1, mp_streak = mp_streak + 1
             WHERE username = ?1 AND game = ?2",
            params![winner, game],
        )?;
        conn.execute(
            "UPDATE game_stats SET mp_losses = mp_losses + 1, mp_streak = 0
             WHERE username = ?1 AND game = ?2",
            params![loser, game],
        )?;
        Ok(())
    }

    pub fn record_game_mp_draw(&self, game: &str, u1: &str, u2: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        for u in [u1, u2] {
            conn.execute(
                "INSERT OR IGNORE INTO game_stats (username, game) VALUES (?1, ?2)",
                params![u, game],
            )?;
            conn.execute(
                "UPDATE game_stats SET mp_draws = mp_draws + 1, mp_streak = 0
                 WHERE username = ?1 AND game = ?2",
                params![u, game],
            )?;
        }
        Ok(())
    }

    pub fn get_game_leaderboard(&self, game: &str) -> SqlResult<Vec<GameLeaderboardRow>> {
        let conn = self.conn.lock().expect("db lock");
        let mut stmt = conn.prepare(
            "SELECT u.username, u.nickname,
                    COALESCE(g.mp_wins, 0), COALESCE(g.mp_losses, 0), COALESCE(g.mp_draws, 0),
                    COALESCE(g.mp_streak, 0), COALESCE(g.ai_adv_wins, 0), g.best_adv_moves
             FROM users u
             INNER JOIN game_stats g ON g.username = u.username AND g.game = ?1
             ORDER BY (g.mp_wins * 3 + g.ai_adv_wins * 2 + g.mp_draws) DESC,
                      g.mp_wins DESC, g.ai_adv_wins DESC, u.username ASC
             LIMIT 30",
        )?;
        let rows = stmt.query_map(params![game], |r| {
            Ok(GameLeaderboardRow {
                username: r.get(0)?,
                nickname: r.get(1)?,
                mp_wins: r.get(2)?,
                mp_losses: r.get(3)?,
                mp_draws: r.get(4)?,
                mp_streak: r.get(5)?,
                ai_adv_wins: r.get(6)?,
                best_adv_moves: r.get(7)?,
            })
        })?;
        let mut list = Vec::new();
        for row in rows {
            list.push(row?);
        }
        Ok(list)
    }
}
