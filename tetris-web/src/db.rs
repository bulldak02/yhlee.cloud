use std::path::Path;
use std::sync::{Arc, Mutex};

use rusqlite::{params, Connection, Result as SqlResult};
use serde::Serialize;

#[derive(Debug, Clone, Serialize)]
pub struct ScoreEntry {
    pub id: i64,
    pub rank: usize,
    pub nickname: String,
    pub score: i64,
    pub lines: i64,
    pub level: i64,
    pub duration_ms: i64,
    pub created_at: String,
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
            CREATE TABLE IF NOT EXISTS scores (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                nickname TEXT NOT NULL,
                score INTEGER NOT NULL,
                lines INTEGER NOT NULL,
                level INTEGER NOT NULL,
                pieces INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL DEFAULT (datetime('now', '+9 hours'))
            );
            CREATE INDEX IF NOT EXISTS idx_scores_rank ON scores(score DESC, created_at ASC);
            ",
        )?;
        Ok(())
    }

    pub fn insert_score(
        &self,
        nickname: &str,
        score: i64,
        lines: i64,
        level: i64,
        pieces: i64,
        duration_ms: i64,
    ) -> SqlResult<(i64, usize)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO scores (nickname, score, lines, level, pieces, duration_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![nickname, score, lines, level, pieces, duration_ms],
        )?;
        let id = conn.last_insert_rowid();

        // Keep DB bounded to top 500 historical scores to prevent disk bloat
        let _ = conn.execute(
            "DELETE FROM scores WHERE id NOT IN (
                SELECT id FROM scores ORDER BY score DESC, created_at ASC LIMIT 500
             )",
            [],
        );

        let rank: i64 = conn.query_row(
            "SELECT COUNT(*) + 1 FROM scores WHERE score > ?1 OR (score = ?1 AND id < ?2)",
            params![score, id],
            |row| row.get(0),
        )?;

        Ok((id, rank as usize))
    }

    pub fn top_scores(&self, limit: usize) -> SqlResult<Vec<ScoreEntry>> {
        let safe_limit = limit.clamp(1, 50) as i64;
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut stmt = conn.prepare(
            "SELECT id, nickname, score, lines, level, duration_ms, created_at
             FROM scores
             ORDER BY score DESC, created_at ASC
             LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![safe_limit], |row| {
            Ok((
                row.get::<_, i64>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, i64>(2)?,
                row.get::<_, i64>(3)?,
                row.get::<_, i64>(4)?,
                row.get::<_, i64>(5)?,
                row.get::<_, String>(6)?,
            ))
        })?;

        let mut list = Vec::new();
        for (idx, r) in rows.enumerate() {
            let (id, nickname, score, lines, level, duration_ms, created_at) = r?;
            list.push(ScoreEntry {
                id,
                rank: idx + 1,
                nickname,
                score,
                lines,
                level,
                duration_ms,
                created_at,
            });
        }
        Ok(list)
    }
}
