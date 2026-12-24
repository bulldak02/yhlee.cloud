use std::path::Path;
use std::sync::{Arc, Mutex};

use rusqlite::{params, Connection, Result as SqlResult};
use serde::Serialize;

use crate::catalog::{extract_chosung, ScannedRom};
use crate::security::{generate_token, SESSION_TTL_SECS};

#[derive(Debug, Clone, Serialize)]
pub struct UserPublic {
    pub id: i64,
    pub username: String,
    pub full_name: String,
    pub phone: String,
    pub privacy_agreed_at: String,
    pub role: String,
    pub status: String,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct GameItem {
    pub id: i64,
    pub rom_key: String,
    pub stem: String,
    pub rom_filename: String,
    pub size_bytes: i64,
    pub core: String,
    pub bios_name: String,
    pub title_ko: String,
    pub title_en: String,
    pub genre: String,
    pub manufacturer: String,
    pub year: i32,
    pub is_bios: bool,
    pub is_hidden: bool,
    pub hidden_reason: String,
    pub play_count: i64,
    pub last_played_at: String,
    pub is_favorite: bool,
    pub has_snap: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct LibraryStats {
    pub visible_games: i64,
    pub hidden_games: i64,
    pub bios_files: i64,
    pub favorites: i64,
    pub genres: Vec<(String, i64)>,
}

#[derive(Clone)]
pub struct Database {
    conn: Arc<Mutex<Connection>>,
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
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT UNIQUE NOT NULL,
                full_name TEXT NOT NULL DEFAULT '',
                phone TEXT NOT NULL DEFAULT '',
                privacy_agreed_at TEXT NOT NULL DEFAULT '',
                password_hash TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'user' CHECK(role IN ('admin', 'user')),
                status TEXT NOT NULL DEFAULT 'pending' CHECK(status IN ('pending', 'approved', 'rejected')),
                created_at TEXT NOT NULL DEFAULT (datetime('now', '+9 hours'))
            );

            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                user_id INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS games (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                rom_key TEXT UNIQUE NOT NULL,
                rel_path TEXT NOT NULL,
                size_bytes INTEGER NOT NULL DEFAULT 0,
                core TEXT NOT NULL DEFAULT 'fbneo',
                bios_name TEXT NOT NULL DEFAULT '',
                title_ko TEXT NOT NULL,
                title_en TEXT NOT NULL DEFAULT '',
                chosung TEXT NOT NULL DEFAULT '',
                genre TEXT NOT NULL DEFAULT '아케이드',
                manufacturer TEXT NOT NULL DEFAULT '',
                year INTEGER NOT NULL DEFAULT 0,
                is_bios INTEGER NOT NULL DEFAULT 0,
                is_hidden INTEGER NOT NULL DEFAULT 0,
                hidden_reason TEXT NOT NULL DEFAULT '',
                custom_edited INTEGER NOT NULL DEFAULT 0,
                play_count INTEGER NOT NULL DEFAULT 0,
                last_played_at TEXT NOT NULL DEFAULT ''
            );
            CREATE INDEX IF NOT EXISTS idx_games_hidden_genre ON games(is_hidden, genre);

            CREATE TABLE IF NOT EXISTS favorites (
                user_id INTEGER NOT NULL,
                game_id INTEGER NOT NULL,
                created_at TEXT NOT NULL DEFAULT (datetime('now', '+9 hours')),
                PRIMARY KEY (user_id, game_id)
            );
            ",
        )?;
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN full_name TEXT NOT NULL DEFAULT ''",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN phone TEXT NOT NULL DEFAULT ''",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN privacy_agreed_at TEXT NOT NULL DEFAULT ''",
            [],
        );
        Ok(())
    }

    // ---- Users & Sessions ----

    pub fn count_users(&self) -> SqlResult<i64> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row("SELECT COUNT(*) FROM users", [], |r| r.get(0))
    }

    pub fn count_pending_users(&self) -> SqlResult<i64> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row(
            "SELECT COUNT(*) FROM users WHERE status = 'pending'",
            [],
            |r| r.get(0),
        )
    }

    /// Upserts an already admin-approved central SSO mail user into arcade.db.
    /// Explicitly rejected (banned) accounts remain blocked.
    pub fn upsert_sso_user(
        &self,
        username: &str,
        sso_role: &str,
    ) -> SqlResult<Result<UserPublic, &'static str>> {
        let uname = username.trim().to_ascii_lowercase();
        let is_sso_admin = sso_role == "admin";
        let conn = self.conn.lock().expect("db lock poisoned");
        let existing: Option<(i64, String, String)> = conn
            .query_row(
                "SELECT id, role, status FROM users WHERE username = ?1",
                params![uname],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .ok();

        if let Some((id, cur_role, cur_status)) = existing {
            if cur_status == "rejected" {
                return Ok(Err("사용이 중지된 계정입니다."));
            }
            let new_role = if is_sso_admin || cur_role == "admin" {
                "admin"
            } else {
                "user"
            };
            if cur_status != "approved" || new_role != cur_role {
                conn.execute(
                    "UPDATE users SET status = 'approved', role = ?1 WHERE id = ?2",
                    params![new_role, id],
                )?;
            }
            drop(conn);
            let user = self.get_user_by_id(id)?.expect("existing sso user");
            return Ok(Ok(user));
        }

        let role = if is_sso_admin { "admin" } else { "user" };
        conn.execute(
            "INSERT INTO users (username, password_hash, role, status) VALUES (?1, '!sso-only!', ?2, 'approved')",
            params![uname, role],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        let user = self.get_user_by_id(id)?.expect("inserted sso user");
        Ok(Ok(user))
    }

    pub fn create_user(
        &self,
        username: &str,
        full_name: &str,
        phone: &str,
        password_hash: &str,
        role: &str,
        status: &str,
    ) -> SqlResult<UserPublic> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO users (username, full_name, phone, privacy_agreed_at, password_hash, role, status)
             VALUES (?1, ?2, ?3, datetime('now', '+9 hours'), ?4, ?5, ?6)",
            params![username, full_name.trim(), phone.trim(), password_hash, role, status],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        self.get_user_by_id(id).map(|u| u.expect("inserted user"))
    }

    pub fn get_user_by_id(&self, id: i64) -> SqlResult<Option<UserPublic>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT id, username, full_name, phone, privacy_agreed_at, role, status, created_at FROM users WHERE id = ?1",
            params![id],
            |r| {
                Ok(UserPublic {
                    id: r.get(0)?,
                    username: r.get(1)?,
                    full_name: r.get(2)?,
                    phone: r.get(3)?,
                    privacy_agreed_at: r.get(4)?,
                    role: r.get(5)?,
                    status: r.get(6)?,
                    created_at: r.get(7)?,
                })
            },
        );
        match res {
            Ok(u) => Ok(Some(u)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn find_user_for_login(&self, username: &str) -> SqlResult<Option<(UserPublic, String)>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT id, username, full_name, phone, privacy_agreed_at, role, status, created_at, password_hash FROM users WHERE username = ?1",
            params![username.trim().to_ascii_lowercase()],
            |r| {
                Ok((
                    UserPublic {
                        id: r.get(0)?,
                        username: r.get(1)?,
                        full_name: r.get(2)?,
                        phone: r.get(3)?,
                        privacy_agreed_at: r.get(4)?,
                        role: r.get(5)?,
                        status: r.get(6)?,
                        created_at: r.get(7)?,
                    },
                    r.get::<_, String>(8)?,
                ))
            },
        );
        match res {
            Ok(p) => Ok(Some(p)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn create_session(&self, user_id: i64) -> SqlResult<String> {
        let token = generate_token();
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let expires_at = now + SESSION_TTL_SECS;
        let conn = self.conn.lock().expect("db lock poisoned");
        let _ = conn.execute("DELETE FROM sessions WHERE expires_at <= ?1", params![now]);
        conn.execute(
            "INSERT INTO sessions (token, user_id, expires_at) VALUES (?1, ?2, ?3)",
            params![token, user_id, expires_at],
        )?;
        Ok(token)
    }

    pub fn get_user_by_session(&self, token: &str) -> SqlResult<Option<UserPublic>> {
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT u.id, u.username, u.full_name, u.phone, u.privacy_agreed_at, u.role, u.status, u.created_at
             FROM sessions s JOIN users u ON u.id = s.user_id
             WHERE s.token = ?1 AND s.expires_at > ?2 AND u.status = 'approved'",
            params![token, now],
            |r| {
                Ok(UserPublic {
                    id: r.get(0)?,
                    username: r.get(1)?,
                    full_name: r.get(2)?,
                    phone: r.get(3)?,
                    privacy_agreed_at: r.get(4)?,
                    role: r.get(5)?,
                    status: r.get(6)?,
                    created_at: r.get(7)?,
                })
            },
        );
        match res {
            Ok(u) => Ok(Some(u)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn delete_session(&self, token: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute("DELETE FROM sessions WHERE token = ?1", params![token])?;
        Ok(())
    }

    pub fn list_users(&self) -> SqlResult<Vec<UserPublic>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut stmt = conn.prepare(
            "SELECT id, username, full_name, phone, privacy_agreed_at, role, status, created_at FROM users ORDER BY id DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(UserPublic {
                id: r.get(0)?,
                username: r.get(1)?,
                full_name: r.get(2)?,
                phone: r.get(3)?,
                privacy_agreed_at: r.get(4)?,
                role: r.get(5)?,
                status: r.get(6)?,
                created_at: r.get(7)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn set_user_status(&self, user_id: i64, status: &str) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "UPDATE users SET status = ?1 WHERE id = ?2",
            params![status, user_id],
        )?;
        if status != "approved" {
            let _ = conn.execute("DELETE FROM sessions WHERE user_id = ?1", params![user_id]);
        }
        Ok(changed > 0)
    }

    // ---- Games Catalog ----

    pub fn sync_scanned_roms(&self, scanned: &[ScannedRom]) -> SqlResult<(usize, usize, usize)> {
        let mut conn = self.conn.lock().expect("db lock poisoned");
        let tx = conn.transaction()?;

        // Track keys currently on disk so deleted files are cleaned up
        tx.execute("CREATE TEMP TABLE IF NOT EXISTS _present_keys (rom_key TEXT PRIMARY KEY)", [])?;
        tx.execute("DELETE FROM _present_keys", [])?;

        let mut visible = 0usize;
        let mut hidden = 0usize;
        let mut bios = 0usize;

        for r in scanned {
            tx.execute(
                "INSERT OR IGNORE INTO _present_keys (rom_key) VALUES (?1)",
                params![r.rom_key],
            )?;
            let exists: Option<(i64, i64)> = tx
                .query_row(
                    "SELECT id, custom_edited FROM games WHERE rom_key = ?1",
                    params![r.rom_key],
                    |row| Ok((row.get(0)?, row.get(1)?)),
                )
                .ok();

            if let Some((id, custom_edited)) = exists {
                if custom_edited != 0 {
                    // Preserve admin's custom Korean title / genre / hidden flag; refresh path, size, and missing BIOS
                    tx.execute(
                        "UPDATE games
                         SET rel_path = ?1, size_bytes = ?2, is_bios = ?3,
                             bios_name = CASE WHEN bios_name = '' THEN ?4 ELSE bios_name END
                         WHERE id = ?5",
                        params![r.rel_path, r.size_bytes, r.is_bios as i64, r.bios_name, id],
                    )?;
                } else {
                    tx.execute(
                        "UPDATE games
                         SET rel_path = ?1, size_bytes = ?2, core = ?3, bios_name = ?4,
                             title_ko = ?5, title_en = ?6, chosung = ?7, genre = ?8,
                             manufacturer = ?9, year = ?10, is_bios = ?11, is_hidden = ?12,
                             hidden_reason = ?13
                         WHERE id = ?14",
                        params![
                            r.rel_path,
                            r.size_bytes,
                            r.core,
                            r.bios_name,
                            r.title_ko,
                            r.title_en,
                            r.chosung,
                            r.genre,
                            r.manufacturer,
                            r.year,
                            r.is_bios as i64,
                            r.is_hidden as i64,
                            r.hidden_reason,
                            id,
                        ],
                    )?;
                }
            } else {
                tx.execute(
                    "INSERT INTO games
                     (rom_key, rel_path, size_bytes, core, bios_name, title_ko, title_en, chosung,
                      genre, manufacturer, year, is_bios, is_hidden, hidden_reason)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)",
                    params![
                        r.rom_key,
                        r.rel_path,
                        r.size_bytes,
                        r.core,
                        r.bios_name,
                        r.title_ko,
                        r.title_en,
                        r.chosung,
                        r.genre,
                        r.manufacturer,
                        r.year,
                        r.is_bios as i64,
                        r.is_hidden as i64,
                        r.hidden_reason,
                    ],
                )?;
            }

            if r.is_bios {
                bios += 1;
            } else if r.is_hidden {
                hidden += 1;
            } else {
                visible += 1;
            }
        }

        // Remove entries whose files were removed from disk
        tx.execute(
            "DELETE FROM games WHERE rom_key NOT IN (SELECT rom_key FROM _present_keys)",
            [],
        )?;
        tx.commit()?;
        Ok((visible, hidden, bios))
    }

    pub fn list_games(
        &self,
        user_id: i64,
        media_dir: &Path,
        search: Option<&str>,
        genre: Option<&str>,
        core: Option<&str>,
        fav_only: bool,
        include_hidden: bool,
        sort_recent: bool,
    ) -> SqlResult<Vec<GameItem>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut sql = String::from(
            "SELECT g.id, g.rom_key, g.rel_path, g.size_bytes, g.core, g.bios_name,
                    g.title_ko, g.title_en, g.genre, g.manufacturer, g.year,
                    g.is_bios, g.is_hidden, g.hidden_reason, g.play_count, g.last_played_at,
                    CASE WHEN f.game_id IS NOT NULL THEN 1 ELSE 0 END AS is_fav
             FROM games g
             LEFT JOIN favorites f ON f.game_id = g.id AND f.user_id = ?
             WHERE g.is_bios = 0",
        );
        let mut binds: Vec<String> = vec![user_id.to_string()];

        if !include_hidden {
            sql.push_str(" AND g.is_hidden = 0");
        }
        if fav_only {
            sql.push_str(" AND f.game_id IS NOT NULL");
        }
        if let Some(g) = genre.map(str::trim).filter(|s| !s.is_empty() && *s != "전체") {
            sql.push_str(" AND g.genre = ?");
            binds.push(g.to_string());
        }
        if let Some(c) = core.map(str::trim).filter(|s| !s.is_empty() && *s != "all") {
            sql.push_str(" AND g.core = ?");
            binds.push(c.to_string());
        }
        if let Some(q) = search.map(str::trim).filter(|s| !s.is_empty()) {
            let pat = format!("%{}%", q.to_lowercase());
            let cho_pat = format!("%{}%", extract_chosung(q));
            sql.push_str(
                " AND (LOWER(g.title_ko) LIKE ? OR LOWER(g.title_en) LIKE ? OR g.chosung LIKE ? OR LOWER(g.manufacturer) LIKE ?)",
            );
            binds.push(pat.clone());
            binds.push(pat.clone());
            binds.push(cho_pat);
            binds.push(pat);
        }

        if sort_recent {
            sql.push_str(" ORDER BY CASE WHEN g.last_played_at = '' THEN 1 ELSE 0 END, g.last_played_at DESC, g.title_ko ASC");
        } else {
            sql.push_str(" ORDER BY is_fav DESC, g.play_count DESC, g.title_ko ASC");
        }
        sql.push_str(" LIMIT 5000");

        let mut stmt = conn.prepare(&sql)?;
        let refs: Vec<&dyn rusqlite::ToSql> =
            binds.iter().map(|s| s as &dyn rusqlite::ToSql).collect();

        let rows = stmt.query_map(refs.as_slice(), |r| {
            let rel_path: String = r.get(2)?;
            let stem = Path::new(&rel_path)
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .to_string();
            let rom_filename = Path::new(&rel_path)
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .to_string();
            let has_snap = media_dir.join("snaps").join(format!("{}.png", stem)).is_file()
                || media_dir.join("snaps").join(format!("{}.jpg", stem)).is_file()
                || media_dir.join("titles").join(format!("{}.png", stem)).is_file();

            Ok(GameItem {
                id: r.get(0)?,
                rom_key: r.get(1)?,
                stem,
                rom_filename,
                size_bytes: r.get(3)?,
                core: r.get(4)?,
                bios_name: r.get(5)?,
                title_ko: r.get(6)?,
                title_en: r.get(7)?,
                genre: r.get(8)?,
                manufacturer: r.get(9)?,
                year: r.get(10)?,
                is_bios: r.get::<_, i64>(11)? != 0,
                is_hidden: r.get::<_, i64>(12)? != 0,
                hidden_reason: r.get(13)?,
                play_count: r.get(14)?,
                last_played_at: r.get(15)?,
                is_favorite: r.get::<_, i64>(16)? != 0,
                has_snap,
            })
        })?;

        let mut list = Vec::new();
        for row in rows {
            list.push(row?);
        }
        Ok(list)
    }

    pub fn get_stats(&self, user_id: i64) -> SqlResult<LibraryStats> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let visible_games: i64 = conn.query_row(
            "SELECT COUNT(*) FROM games WHERE is_bios = 0 AND is_hidden = 0",
            [],
            |r| r.get(0),
        )?;
        let hidden_games: i64 = conn.query_row(
            "SELECT COUNT(*) FROM games WHERE is_bios = 0 AND is_hidden = 1",
            [],
            |r| r.get(0),
        )?;
        let bios_files: i64 =
            conn.query_row("SELECT COUNT(*) FROM games WHERE is_bios = 1", [], |r| r.get(0))?;
        let favorites: i64 = conn.query_row(
            "SELECT COUNT(*) FROM favorites f JOIN games g ON g.id = f.game_id WHERE f.user_id = ?1 AND g.is_hidden = 0",
            params![user_id],
            |r| r.get(0),
        )?;

        let mut stmt = conn.prepare(
            "SELECT genre, COUNT(*) FROM games WHERE is_bios = 0 AND is_hidden = 0 GROUP BY genre ORDER BY COUNT(*) DESC, genre ASC",
        )?;
        let genre_rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)))?;
        let mut genres = Vec::new();
        for gr in genre_rows {
            genres.push(gr?);
        }

        Ok(LibraryStats {
            visible_games,
            hidden_games,
            bios_files,
            favorites,
            genres,
        })
    }

    pub fn get_game_rel_path(&self, id: i64) -> SqlResult<Option<(String, String)>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT rel_path, title_ko FROM games WHERE id = ?1 AND is_bios = 0",
            params![id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        );
        match res {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn get_bios_rel_path(&self, bios_stem: &str) -> SqlResult<Option<String>> {
        let clean = bios_stem.trim().to_ascii_lowercase();
        if clean.is_empty() || !clean.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') {
            return Ok(None);
        }
        let conn = self.conn.lock().expect("db lock poisoned");
        let pattern = format!("%:{}", clean);
        let res = conn.query_row(
            "SELECT rel_path FROM games WHERE rom_key LIKE ?1 ORDER BY is_bios DESC LIMIT 1",
            params![pattern],
            |r| r.get(0),
        );
        match res {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn toggle_favorite(&self, user_id: i64, game_id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let exists: bool = conn
            .query_row(
                "SELECT 1 FROM favorites WHERE user_id = ?1 AND game_id = ?2",
                params![user_id, game_id],
                |_| Ok(true),
            )
            .unwrap_or(false);
        if exists {
            conn.execute(
                "DELETE FROM favorites WHERE user_id = ?1 AND game_id = ?2",
                params![user_id, game_id],
            )?;
            Ok(false)
        } else {
            conn.execute(
                "INSERT OR IGNORE INTO favorites (user_id, game_id) VALUES (?1, ?2)",
                params![user_id, game_id],
            )?;
            Ok(true)
        }
    }

    pub fn record_play(&self, game_id: i64) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "UPDATE games SET play_count = play_count + 1, last_played_at = datetime('now', '+9 hours') WHERE id = ?1",
            params![game_id],
        )?;
        Ok(())
    }

    pub fn update_game_meta(
        &self,
        id: i64,
        title_ko: Option<&str>,
        genre: Option<&str>,
        core: Option<&str>,
        is_hidden: Option<bool>,
    ) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let current: Option<(String, String, String, i64, String)> = conn
            .query_row(
                "SELECT title_ko, genre, core, is_hidden, rom_key FROM games WHERE id = ?1",
                params![id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
            )
            .ok();
        let Some((cur_title, cur_genre, cur_core, cur_hidden, rom_key)) = current else {
            return Ok(false);
        };

        let new_title = title_ko
            .map(str::trim)
            .filter(|s| !s.is_empty() && s.chars().count() <= 80)
            .unwrap_or(&cur_title);
        let new_genre = genre
            .map(str::trim)
            .filter(|s| !s.is_empty() && s.chars().count() <= 30)
            .unwrap_or(&cur_genre);
        let new_core = core
            .filter(|c| matches!(*c, "fbneo" | "mame2003_plus" | "dos" | "snes" | "nes" | "gba" | "segaMD"))
            .unwrap_or(&cur_core);
        let new_hidden = is_hidden.map(|b| b as i64).unwrap_or(cur_hidden);
        let reason = if new_hidden != 0 {
            "관리자 수동 숨김"
        } else {
            ""
        };
        let stem = rom_key.split(':').nth(1).unwrap_or("");
        let new_chosung = format!("{} {}", extract_chosung(new_title), stem);

        conn.execute(
            "UPDATE games
             SET title_ko = ?1, genre = ?2, core = ?3, is_hidden = ?4, hidden_reason = ?5,
                 chosung = ?6, custom_edited = 1
             WHERE id = ?7",
            params![new_title, new_genre, new_core, new_hidden, reason, new_chosung, id],
        )?;
        Ok(true)
    }
}
