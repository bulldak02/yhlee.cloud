use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, Result as SqlResult};
use serde::Serialize;

use crate::security::{generate_token, AUTH_CODE_TTL_SECS, SESSION_TTL_SECS};

#[derive(Debug, Clone, Serialize)]
pub struct SsoUser {
    pub username: String,
    pub email: String,
    pub role: String,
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
            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                username TEXT NOT NULL,
                email TEXT NOT NULL,
                role TEXT NOT NULL,
                expires_at INTEGER NOT NULL,
                cred_fp TEXT NOT NULL DEFAULT ''
            );
            CREATE TABLE IF NOT EXISTS auth_codes (
                code TEXT PRIMARY KEY,
                client_id TEXT NOT NULL,
                redirect_uri TEXT NOT NULL,
                username TEXT NOT NULL,
                email TEXT NOT NULL,
                role TEXT NOT NULL,
                expires_at INTEGER NOT NULL
            );
            ",
        )?;
        let _ = conn.execute(
            "ALTER TABLE sessions ADD COLUMN cred_fp TEXT NOT NULL DEFAULT ''",
            [],
        );
        Ok(())
    }

    pub fn create_session(&self, user: &SsoUser, cred_fp: &str) -> SqlResult<String> {
        let conn = self.conn.lock().expect("db lock");
        let now = now_unix();
        let _ = conn.execute("DELETE FROM sessions WHERE expires_at < ?1", params![now]);
        let token = generate_token();
        conn.execute(
            "INSERT INTO sessions (token, username, email, role, expires_at, cred_fp) VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![token, user.username, user.email, user.role, now + SESSION_TTL_SECS, cred_fp],
        )?;
        Ok(token)
    }

    pub fn get_session(&self, token: &str) -> SqlResult<Option<(SsoUser, String)>> {
        let conn = self.conn.lock().expect("db lock");
        let now = now_unix();
        let res = conn.query_row(
            "SELECT username, email, role, COALESCE(cred_fp, '') FROM sessions WHERE token = ?1 AND expires_at > ?2",
            params![token, now],
            |r| {
                Ok((
                    SsoUser {
                        username: r.get(0)?,
                        email: r.get(1)?,
                        role: r.get(2)?,
                    },
                    r.get::<_, String>(3)?,
                ))
            },
        );
        match res {
            Ok(pair) => Ok(Some(pair)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn delete_session(&self, token: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock");
        conn.execute("DELETE FROM sessions WHERE token = ?1", params![token])?;
        Ok(())
    }

    pub fn create_auth_code(
        &self,
        client_id: &str,
        redirect_uri: &str,
        user: &SsoUser,
    ) -> SqlResult<String> {
        let conn = self.conn.lock().expect("db lock");
        let now = now_unix();
        let _ = conn.execute("DELETE FROM auth_codes WHERE expires_at < ?1", params![now]);
        let code = generate_token();
        conn.execute(
            "INSERT INTO auth_codes (code, client_id, redirect_uri, username, email, role, expires_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                code,
                client_id,
                redirect_uri,
                user.username,
                user.email,
                user.role,
                now + AUTH_CODE_TTL_SECS
            ],
        )?;
        Ok(code)
    }

    /// Atomically consume a one-time authorization code (single-use, bound to client_id & redirect_uri).
    pub fn consume_auth_code(
        &self,
        code: &str,
        client_id: &str,
        redirect_uri: &str,
    ) -> SqlResult<Option<SsoUser>> {
        let conn = self.conn.lock().expect("db lock");
        let now = now_unix();
        let _ = conn.execute("DELETE FROM auth_codes WHERE expires_at < ?1", params![now]);
        let res = conn.query_row(
            "SELECT username, email, role FROM auth_codes
             WHERE code = ?1 AND client_id = ?2 AND redirect_uri = ?3 AND expires_at > ?4",
            params![code, client_id, redirect_uri, now],
            |r| {
                Ok(SsoUser {
                    username: r.get(0)?,
                    email: r.get(1)?,
                    role: r.get(2)?,
                })
            },
        );
        match res {
            Ok(user) => {
                let deleted = conn.execute("DELETE FROM auth_codes WHERE code = ?1", params![code])?;
                if deleted == 1 {
                    Ok(Some(user))
                } else {
                    Ok(None)
                }
            }
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }
}
