use std::collections::BTreeMap;
use std::path::Path;
use std::sync::{Arc, Mutex};

use chrono::{Datelike, Duration, Local};
use rusqlite::{params, Connection, Result as SqlResult};
use sha2::{Digest, Sha256};

use crate::models::{
    ActivityLog, ActivityLogItemInput, ActivityLogQuery, ActivityLogSummary, CreateCameraRequest,
    CreateEarningRequest, CreateFuelRequest, CreateMaintenanceRequest, CreateRideRequest,
    DailyBreakdown, DashboardSummary, EarningEntry, FuelLog, FuelSummary, ListQuery,
    MaintenanceLog, MaintenanceSummary, Platform, PlatformStats, RearCamera, RideSession,
    RideSummary, TaxSettings, UserPublic,
};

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

    pub fn open_in_memory() -> SqlResult<Self> {
        let conn = Connection::open_in_memory()?;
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
                email TEXT NOT NULL DEFAULT '',
                full_name TEXT NOT NULL DEFAULT '',
                phone TEXT NOT NULL DEFAULT '',
                privacy_agreed_at TEXT NOT NULL DEFAULT '',
                password_hash TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'user' CHECK(role IN ('admin', 'user')),
                status TEXT NOT NULL DEFAULT 'pending' CHECK(status IN ('pending', 'approved', 'rejected')),
                approval_token TEXT NOT NULL DEFAULT '',
                monthly_goal INTEGER NOT NULL DEFAULT 3000000,
                webhook_token TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );

            CREATE TABLE IF NOT EXISTS sessions (
                token TEXT PRIMARY KEY,
                user_id INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS earnings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                work_date TEXT NOT NULL,
                platform TEXT NOT NULL CHECK(platform IN ('baemin', 'coupang')),
                delivery_count INTEGER NOT NULL DEFAULT 0,
                base_pay INTEGER NOT NULL DEFAULT 0,
                promo_pay INTEGER NOT NULL DEFAULT 0,
                deduction INTEGER NOT NULL DEFAULT 0,
                work_minutes INTEGER NOT NULL DEFAULT 0,
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );
            CREATE INDEX IF NOT EXISTS idx_earnings_date ON earnings(work_date);
            CREATE INDEX IF NOT EXISTS idx_earnings_platform ON earnings(platform);

            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            INSERT OR IGNORE INTO settings (key, value) VALUES ('monthly_goal', '3000000');

            CREATE TABLE IF NOT EXISTS fuel_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                fuel_date TEXT NOT NULL,
                station_name TEXT NOT NULL DEFAULT '',
                fuel_type TEXT NOT NULL DEFAULT '휘발유',
                liters REAL NOT NULL DEFAULT 0,
                unit_price INTEGER NOT NULL DEFAULT 0,
                total_cost INTEGER NOT NULL DEFAULT 0,
                odometer INTEGER NOT NULL DEFAULT 0,
                memo TEXT NOT NULL DEFAULT '',
                source_hash TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );
            CREATE INDEX IF NOT EXISTS idx_fuel_user_date ON fuel_logs(user_id, fuel_date);

            CREATE TABLE IF NOT EXISTS mission_claims (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                claim_key TEXT NOT NULL,
                work_date TEXT NOT NULL,
                platform TEXT NOT NULL CHECK(platform IN ('baemin', 'coupang')),
                amount INTEGER NOT NULL DEFAULT 0,
                title TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'auto',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime')),
                UNIQUE(user_id, claim_key)
            );
            CREATE INDEX IF NOT EXISTS idx_mission_claims_user_date ON mission_claims(user_id, work_date);

            CREATE TABLE IF NOT EXISTS maintenance_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                service_date TEXT NOT NULL,
                odometer INTEGER NOT NULL DEFAULT 0,
                category TEXT NOT NULL DEFAULT '엔진오일',
                item_name TEXT NOT NULL DEFAULT '',
                cost INTEGER NOT NULL DEFAULT 0,
                shop_name TEXT NOT NULL DEFAULT '',
                next_due_km INTEGER NOT NULL DEFAULT 0,
                next_due_date TEXT NOT NULL DEFAULT '',
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );
            CREATE INDEX IF NOT EXISTS idx_maint_user_date ON maintenance_logs(user_id, service_date);

            CREATE TABLE IF NOT EXISTS ride_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                work_date TEXT NOT NULL,
                started_at TEXT NOT NULL DEFAULT '',
                ended_at TEXT NOT NULL DEFAULT '',
                duration_sec INTEGER NOT NULL DEFAULT 0,
                wait_call_sec INTEGER NOT NULL DEFAULT 0,
                wait_cook_sec INTEGER NOT NULL DEFAULT 0,
                delivering_sec INTEGER NOT NULL DEFAULT 0,
                distance_km REAL NOT NULL DEFAULT 0,
                completed_orders INTEGER NOT NULL DEFAULT 0,
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );
            CREATE INDEX IF NOT EXISTS idx_rides_user_date ON ride_sessions(user_id, work_date);

            CREATE TABLE IF NOT EXISTS rear_cameras (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                reporter_name TEXT NOT NULL DEFAULT '',
                lat REAL NOT NULL,
                lng REAL NOT NULL,
                road_name TEXT NOT NULL DEFAULT '',
                direction TEXT NOT NULL DEFAULT '',
                speed_limit INTEGER NOT NULL DEFAULT 50,
                memo TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );
            CREATE INDEX IF NOT EXISTS idx_cameras_lat_lng ON rear_cameras(lat, lng);

            CREATE TABLE IF NOT EXISTS activity_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL DEFAULT 1,
                work_date TEXT NOT NULL,
                occurred_at TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT '기타',
                platform TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT '',
                message TEXT NOT NULL DEFAULT '',
                cycle_seq INTEGER NOT NULL DEFAULT 0,
                cycle_orders INTEGER NOT NULL DEFAULT 0,
                cycle_distance_km REAL NOT NULL DEFAULT 0,
                cycle_duration_sec INTEGER NOT NULL DEFAULT 0,
                start_clock TEXT NOT NULL DEFAULT '',
                end_clock TEXT NOT NULL DEFAULT '',
                next_anchored INTEGER NOT NULL DEFAULT 0,
                fee_won INTEGER NOT NULL DEFAULT 0,
                expected_fee_won INTEGER NOT NULL DEFAULT 0,
                cook_wait_sec INTEGER NOT NULL DEFAULT 0,
                order_code TEXT NOT NULL DEFAULT '',
                store_name TEXT NOT NULL DEFAULT '',
                event_key TEXT NOT NULL DEFAULT '',
                source_hash TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime'))
            );
            CREATE INDEX IF NOT EXISTS idx_activity_user_date ON activity_logs(user_id, work_date, occurred_at);
            CREATE INDEX IF NOT EXISTS idx_activity_user_cat ON activity_logs(user_id, category);
            CREATE INDEX IF NOT EXISTS idx_activity_user_hash ON activity_logs(user_id, source_hash);
            ",
        )?;
        let _ = conn.execute("ALTER TABLE fuel_logs ADD COLUMN source_hash TEXT NOT NULL DEFAULT ''", []);
        let _ = conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_fuel_source_hash ON fuel_logs(user_id, source_hash)",
            [],
        );
        let _ = conn.execute("ALTER TABLE earnings ADD COLUMN source_hash TEXT", []);
        let _ = conn.execute(
            "ALTER TABLE earnings ADD COLUMN user_id INTEGER NOT NULL DEFAULT 1",
            [],
        );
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
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN vehicle_type TEXT NOT NULL DEFAULT 'motorcycle'",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN tax_enabled INTEGER NOT NULL DEFAULT 1",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN income_tax_rate REAL NOT NULL DEFAULT 3.3",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN emp_ins_rate REAL NOT NULL DEFAULT 0.8",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE users ADD COLUMN ind_ins_rate REAL NOT NULL DEFAULT 0.8",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE ride_sessions ADD COLUMN track_json TEXT NOT NULL DEFAULT '[]'",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE ride_sessions ADD COLUMN events_json TEXT NOT NULL DEFAULT '[]'",
            [],
        );
        let _ = conn.execute("ALTER TABLE activity_logs ADD COLUMN fee_won INTEGER NOT NULL DEFAULT 0", []);
        let _ = conn.execute("ALTER TABLE activity_logs ADD COLUMN expected_fee_won INTEGER NOT NULL DEFAULT 0", []);
        let _ = conn.execute("ALTER TABLE activity_logs ADD COLUMN cook_wait_sec INTEGER NOT NULL DEFAULT 0", []);
        let _ = conn.execute("ALTER TABLE activity_logs ADD COLUMN order_code TEXT NOT NULL DEFAULT ''", []);
        let _ = conn.execute("ALTER TABLE activity_logs ADD COLUMN store_name TEXT NOT NULL DEFAULT ''", []);
        let _ = conn.execute("ALTER TABLE activity_logs ADD COLUMN event_key TEXT NOT NULL DEFAULT ''", []);
        let _ = conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_activity_user_event_key ON activity_logs(user_id, event_key)",
            [],
        );
        // 분석용으로 불필요한 운행상태/화면수집 노이즈 행 정리 및 기존 사이클 행 금액 백필
        let _ = conn.execute(
            "DELETE FROM activity_logs WHERE category IN ('운행상태', '배달화면', '미션화면')",
            [],
        );
        {
            let mut stmt = conn.prepare(
                "SELECT id, message FROM activity_logs WHERE category = '사이클' AND fee_won = 0 AND message LIKE '%합계 %원%'",
            )?;
            let pairs: Vec<(i64, String)> = stmt
                .query_map([], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, String>(1)?)))?
                .filter_map(|x| x.ok())
                .collect();
            for (row_id, msg) in pairs {
                if let Some(fee) = extract_sum_fee_from_message(&msg) {
                    let _ = conn.execute(
                        "UPDATE activity_logs SET fee_won = ?1 WHERE id = ?2",
                        params![fee, row_id],
                    );
                }
            }
        }
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_earnings_source_hash ON earnings(source_hash)",
            [],
        )?;
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_earnings_user ON earnings(user_id)",
            [],
        )?;
        Ok(())
    }

    // ---- Users & Sessions ----

    pub fn count_users(&self) -> SqlResult<i64> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row("SELECT COUNT(*) FROM users", [], |row| row.get(0))
    }

    pub fn count_pending_users(&self) -> SqlResult<i64> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row(
            "SELECT COUNT(*) FROM users WHERE status = 'pending'",
            [],
            |row| row.get(0),
        )
    }

    pub fn create_user(
        &self,
        username: &str,
        email: &str,
        full_name: &str,
        phone: &str,
        password_hash: &str,
        role: &str,
        status: &str,
        approval_token: &str,
        webhook_token: &str,
    ) -> SqlResult<UserPublic> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO users (username, email, full_name, phone, privacy_agreed_at, password_hash, role, status, approval_token, webhook_token)
             VALUES (?1, ?2, ?3, ?4, datetime('now', 'localtime'), ?5, ?6, ?7, ?8, ?9)",
            params![
                username.trim().to_lowercase(),
                email.trim(),
                full_name.trim(),
                phone.trim(),
                password_hash,
                role,
                status,
                approval_token,
                webhook_token,
            ],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        self.get_user_by_id(id).map(|u| u.expect("inserted user"))
    }

    pub fn get_user_by_id(&self, id: i64) -> SqlResult<Option<UserPublic>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT id, username, email, full_name, phone, privacy_agreed_at, role, status, created_at FROM users WHERE id = ?1",
            params![id],
            |row| {
                Ok(UserPublic {
                    id: row.get(0)?,
                    username: row.get(1)?,
                    email: row.get(2)?,
                    full_name: row.get(3)?,
                    phone: row.get(4)?,
                    privacy_agreed_at: row.get(5)?,
                    role: row.get(6)?,
                    status: row.get(7)?,
                    created_at: row.get(8)?,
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
            "SELECT id, username, email, full_name, phone, privacy_agreed_at, role, status, created_at, password_hash
             FROM users WHERE username = ?1",
            params![username.trim().to_lowercase()],
            |row| {
                Ok((
                    UserPublic {
                        id: row.get(0)?,
                        username: row.get(1)?,
                        email: row.get(2)?,
                        full_name: row.get(3)?,
                        phone: row.get(4)?,
                        privacy_agreed_at: row.get(5)?,
                        role: row.get(6)?,
                        status: row.get(7)?,
                        created_at: row.get(8)?,
                    },
                    row.get::<_, String>(9)?,
                ))
            },
        );
        match res {
            Ok(pair) => Ok(Some(pair)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn create_session(&self, user_id: i64) -> SqlResult<String> {
        let token = crate::webhook::generate_token();
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let expires_at = now + crate::auth::session_ttl_seconds();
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
            "SELECT u.id, u.username, u.email, u.full_name, u.phone, u.privacy_agreed_at, u.role, u.status, u.created_at
             FROM sessions s
             JOIN users u ON u.id = s.user_id
             WHERE s.token = ?1 AND s.expires_at > ?2 AND u.status = 'approved'",
            params![token, now],
            |row| {
                Ok(UserPublic {
                    id: row.get(0)?,
                    username: row.get(1)?,
                    email: row.get(2)?,
                    full_name: row.get(3)?,
                    phone: row.get(4)?,
                    privacy_agreed_at: row.get(5)?,
                    role: row.get(6)?,
                    status: row.get(7)?,
                    created_at: row.get(8)?,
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

    pub fn find_pending_user_by_approval_token(
        &self,
        approval_token: &str,
    ) -> SqlResult<Option<UserPublic>> {
        let trimmed = approval_token.trim();
        if trimmed.is_empty() {
            return Ok(None);
        }
        let conn = self.conn.lock().expect("db lock poisoned");
        let user_id: Option<i64> = conn
            .query_row(
                "SELECT id FROM users WHERE approval_token = ?1 AND approval_token != ''",
                params![trimmed],
                |row| row.get(0),
            )
            .ok();
        drop(conn);
        match user_id {
            Some(uid) => self.get_user_by_id(uid),
            None => Ok(None),
        }
    }

    pub fn approve_by_token(&self, approval_token: &str, approve: bool) -> SqlResult<Option<UserPublic>> {
        let new_status = if approve { "approved" } else { "rejected" };
        let conn = self.conn.lock().expect("db lock poisoned");
        let user_id: Option<i64> = conn
            .query_row(
                "SELECT id FROM users WHERE approval_token = ?1 AND approval_token != ''",
                params![approval_token.trim()],
                |row| row.get(0),
            )
            .ok();
        let Some(uid) = user_id else {
            return Ok(None);
        };
        conn.execute(
            "UPDATE users SET status = ?1, approval_token = '' WHERE id = ?2",
            params![new_status, uid],
        )?;
        drop(conn);
        self.get_user_by_id(uid)
    }

    pub fn list_users(&self) -> SqlResult<Vec<UserPublic>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut stmt = conn.prepare(
            "SELECT id, username, email, full_name, phone, privacy_agreed_at, role, status, created_at FROM users ORDER BY id DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(UserPublic {
                id: row.get(0)?,
                username: row.get(1)?,
                email: row.get(2)?,
                full_name: row.get(3)?,
                phone: row.get(4)?,
                privacy_agreed_at: row.get(5)?,
                role: row.get(6)?,
                status: row.get(7)?,
                created_at: row.get(8)?,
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
            "UPDATE users SET status = ?1, approval_token = '' WHERE id = ?2",
            params![status, user_id],
        )?;
        Ok(changed > 0)
    }

    // ---- Earnings CRUD (scoped per user_id) ----

    pub fn list_earnings(&self, user_id: i64, query: &ListQuery) -> SqlResult<Vec<EarningEntry>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut sql = String::from(
            "SELECT id, work_date, platform, delivery_count, base_pay, promo_pay, deduction, work_minutes, memo, created_at
             FROM earnings WHERE user_id = ?",
        );
        let mut bind_values: Vec<String> = vec![user_id.to_string()];

        if let Some(start) = query.start_date.as_deref().filter(|s| !s.trim().is_empty()) {
            sql.push_str(" AND work_date >= ?");
            bind_values.push(start.trim().to_string());
        }
        if let Some(end) = query.end_date.as_deref().filter(|s| !s.trim().is_empty()) {
            sql.push_str(" AND work_date <= ?");
            bind_values.push(end.trim().to_string());
        }
        if let Some(plat) = query.platform.as_deref().and_then(Platform::from_str) {
            sql.push_str(" AND platform = ?");
            bind_values.push(plat.as_str().to_string());
        }
        if let Some(search) = query.search.as_deref().filter(|s| !s.trim().is_empty()) {
            sql.push_str(" AND (memo LIKE ? OR work_date LIKE ?)");
            let pattern = format!("%{}%", search.trim());
            bind_values.push(pattern.clone());
            bind_values.push(pattern);
        }

        sql.push_str(" ORDER BY work_date DESC, id DESC");

        let mut stmt = conn.prepare(&sql)?;
        let params_refs: Vec<&dyn rusqlite::ToSql> =
            bind_values.iter().map(|s| s as &dyn rusqlite::ToSql).collect();

        let rows = stmt.query_map(params_refs.as_slice(), |row| {
            let plat_str: String = row.get(2)?;
            let platform = Platform::from_str(&plat_str).unwrap_or(Platform::Baemin);
            let base_pay: i64 = row.get(4)?;
            let promo_pay: i64 = row.get(5)?;
            let deduction: i64 = row.get(6)?;
            Ok(EarningEntry {
                id: row.get(0)?,
                work_date: row.get(1)?,
                platform,
                delivery_count: row.get(3)?,
                base_pay,
                promo_pay,
                deduction,
                net_pay: base_pay + promo_pay - deduction,
                work_minutes: row.get(7)?,
                memo: row.get(8)?,
                created_at: row.get(9)?,
            })
        })?;

        let mut items = Vec::new();
        for item in rows {
            items.push(item?);
        }
        Ok(items)
    }

    pub fn create_earning(&self, user_id: i64, req: &CreateEarningRequest) -> SqlResult<EarningEntry> {
        let mode = req.on_duplicate.as_deref().unwrap_or("insert");
        if mode == "upsert" || mode == "skip" {
            let existing_id: Option<i64> = {
                let conn = self.conn.lock().expect("db lock poisoned");
                conn.query_row(
                    "SELECT id FROM earnings WHERE user_id = ?1 AND work_date = ?2 AND platform = ?3 ORDER BY id DESC LIMIT 1",
                    params![user_id, req.work_date.trim(), req.platform.as_str()],
                    |row| row.get(0),
                )
                .ok()
            };
            if let Some(id) = existing_id {
                if mode == "skip" {
                    return self.get_earning(user_id, id);
                }
                if let Some(updated) = self.update_earning(user_id, id, req)? {
                    return Ok(updated);
                }
            }
        }

        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO earnings (user_id, work_date, platform, delivery_count, base_pay, promo_pay, deduction, work_minutes, memo)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                user_id,
                req.work_date.trim(),
                req.platform.as_str(),
                req.delivery_count.max(0),
                req.base_pay,
                req.promo_pay,
                req.deduction.max(0),
                req.work_minutes.max(0),
                req.memo.trim(),
            ],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        self.get_earning(user_id, id)
    }

    pub fn get_earning(&self, user_id: i64, id: i64) -> SqlResult<EarningEntry> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row(
            "SELECT id, work_date, platform, delivery_count, base_pay, promo_pay, deduction, work_minutes, memo, created_at
             FROM earnings WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
            |row| {
                let plat_str: String = row.get(2)?;
                let platform = Platform::from_str(&plat_str).unwrap_or(Platform::Baemin);
                let base_pay: i64 = row.get(4)?;
                let promo_pay: i64 = row.get(5)?;
                let deduction: i64 = row.get(6)?;
                Ok(EarningEntry {
                    id: row.get(0)?,
                    work_date: row.get(1)?,
                    platform,
                    delivery_count: row.get(3)?,
                    base_pay,
                    promo_pay,
                    deduction,
                    net_pay: base_pay + promo_pay - deduction,
                    work_minutes: row.get(7)?,
                    memo: row.get(8)?,
                    created_at: row.get(9)?,
                })
            },
        )
    }

    pub fn update_earning(
        &self,
        user_id: i64,
        id: i64,
        req: &CreateEarningRequest,
    ) -> SqlResult<Option<EarningEntry>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "UPDATE earnings
             SET work_date = ?1, platform = ?2, delivery_count = ?3, base_pay = ?4, promo_pay = ?5, deduction = ?6, work_minutes = ?7, memo = ?8
             WHERE id = ?9 AND user_id = ?10",
            params![
                req.work_date.trim(),
                req.platform.as_str(),
                req.delivery_count.max(0),
                req.base_pay,
                req.promo_pay,
                req.deduction.max(0),
                req.work_minutes.max(0),
                req.memo.trim(),
                id,
                user_id,
            ],
        )?;
        drop(conn);
        if changed == 0 {
            Ok(None)
        } else {
            self.get_earning(user_id, id).map(Some)
        }
    }

    pub fn delete_earning(&self, user_id: i64, id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "DELETE FROM earnings WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
        )?;
        Ok(changed > 0)
    }

    pub fn upsert_screen_sync_item(
        &self,
        user_id: i64,
        platform: Platform,
        work_date: &str,
        delivery_count: i64,
        base_pay: i64,
        memo: &str,
    ) -> SqlResult<&'static str> {
        let date_trimmed = work_date.trim();
        let memo_trimmed = memo.trim();
        let existing: Option<(i64, i64, i64, i64, i64, String)> = {
            let conn = self.conn.lock().expect("db lock poisoned");
            conn.query_row(
                "SELECT id, delivery_count, base_pay, promo_pay, deduction, memo
                 FROM earnings
                 WHERE user_id = ?1 AND work_date = ?2 AND platform = ?3
                 ORDER BY id DESC LIMIT 1",
                params![user_id, date_trimmed, platform.as_str()],
                |row| {
                    Ok((
                        row.get(0)?,
                        row.get(1)?,
                        row.get(2)?,
                        row.get(3)?,
                        row.get(4)?,
                        row.get(5)?,
                    ))
                },
            )
            .ok()
        };

        if let Some((id, ex_count, ex_base, _ex_promo, ex_deduction, ex_memo)) = existing {
            // 주간 정산 확정 명세서('명세서' 메모 또는 공제액 존재)만 덮어쓰기 보호.
            // 미션보상금(promo_pay)이 먼저 적립된 날도 기본 배달료(base_pay) 화면 자동수집은 계속 갱신 허용.
            if ex_memo.contains("명세서") || ex_deduction > 0 {
                return Ok("skipped_reconciled");
            }
            if ex_count == delivery_count && ex_base == base_pay {
                return Ok("unchanged");
            }
            if delivery_count >= ex_count && base_pay >= ex_base {
                let conn = self.conn.lock().expect("db lock poisoned");
                conn.execute(
                    "UPDATE earnings
                     SET delivery_count = ?1, base_pay = ?2, memo = CASE WHEN memo = '' THEN ?3 ELSE memo END
                     WHERE id = ?4 AND user_id = ?5",
                    params![delivery_count, base_pay, memo_trimmed, id, user_id],
                )?;
                return Ok("updated");
            }
            return Ok("skipped_lower");
        }

        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO earnings (user_id, work_date, platform, delivery_count, base_pay, promo_pay, deduction, work_minutes, memo)
             VALUES (?1, ?2, ?3, ?4, ?5, 0, 0, 0, ?6)",
            params![
                user_id,
                date_trimmed,
                platform.as_str(),
                delivery_count,
                base_pay,
                memo_trimmed,
            ],
        )?;
        Ok("created")
    }

    pub fn add_mission_bonus(
        &self,
        user_id: i64,
        platform: Platform,
        work_date: &str,
        amount: i64,
        title: &str,
        claim_key: &str,
        source: &str,
    ) -> SqlResult<&'static str> {
        if amount <= 0 {
            return Ok("duplicate");
        }
        let date_trimmed = work_date.trim();
        let clean_title = if title.trim().is_empty() {
            "미션 보상"
        } else {
            title.trim()
        };
        let clean_source = if source.trim().is_empty() {
            "auto"
        } else {
            source.trim()
        };

        let mut conn = self.conn.lock().expect("db lock poisoned");
        let tx = conn.transaction()?;

        let inserted = tx.execute(
            "INSERT OR IGNORE INTO mission_claims (user_id, claim_key, work_date, platform, amount, title, source)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                user_id,
                claim_key,
                date_trimmed,
                platform.as_str(),
                amount,
                clean_title,
                clean_source,
            ],
        )?;
        if inserted == 0 {
            tx.commit()?;
            return Ok("duplicate");
        }

        let existing: Option<(i64, i64, String)> = tx
            .query_row(
                "SELECT id, promo_pay, memo
                 FROM earnings
                 WHERE user_id = ?1 AND work_date = ?2 AND platform = ?3
                 ORDER BY id DESC LIMIT 1",
                params![user_id, date_trimmed, platform.as_str()],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .ok();

        let tag = format!("미션({} +{}원)", clean_title, amount);
        if let Some((id, old_promo, old_memo)) = existing {
            let next_memo = if old_memo.trim().is_empty() {
                tag
            } else if old_memo.contains(&tag) {
                old_memo
            } else {
                let joined = format!("{} · {}", old_memo.trim(), tag);
                joined.chars().take(180).collect()
            };
            tx.execute(
                "UPDATE earnings SET promo_pay = ?1, memo = ?2 WHERE id = ?3 AND user_id = ?4",
                params![old_promo + amount, next_memo, id, user_id],
            )?;
        } else {
            tx.execute(
                "INSERT INTO earnings (user_id, work_date, platform, delivery_count, base_pay, promo_pay, deduction, work_minutes, memo)
                 VALUES (?1, ?2, ?3, 0, 0, ?4, 0, 0, ?5)",
                params![user_id, date_trimmed, platform.as_str(), amount, tag],
            )?;
        }

        tx.commit()?;
        Ok("added")
    }

    pub fn get_monthly_goal(&self, user_id: i64) -> SqlResult<i64> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let goal: i64 = conn
            .query_row(
                "SELECT monthly_goal FROM users WHERE id = ?1",
                params![user_id],
                |row| row.get(0),
            )
            .unwrap_or(3_000_000);
        Ok(goal)
    }

    pub fn set_monthly_goal(&self, user_id: i64, goal: i64) -> SqlResult<i64> {
        let sanitized = goal.max(0);
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "UPDATE users SET monthly_goal = ?1 WHERE id = ?2",
            params![sanitized, user_id],
        )?;
        Ok(sanitized)
    }

    pub fn get_vehicle_type(&self, user_id: i64) -> SqlResult<String> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let v: String = conn
            .query_row(
                "SELECT COALESCE(vehicle_type, 'motorcycle') FROM users WHERE id = ?1",
                params![user_id],
                |row| row.get(0),
            )
            .unwrap_or_else(|_| "motorcycle".to_string());
        Ok(if v == "car" { "car".to_string() } else { "motorcycle".to_string() })
    }

    pub fn set_vehicle_type(&self, user_id: i64, vehicle_type: &str) -> SqlResult<String> {
        let normalized = if vehicle_type.trim().eq_ignore_ascii_case("car") {
            "car"
        } else {
            "motorcycle"
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "UPDATE users SET vehicle_type = ?1 WHERE id = ?2",
            params![normalized, user_id],
        )?;
        Ok(normalized.to_string())
    }

    pub fn get_summary(&self, user_id: i64, query: &ListQuery) -> SqlResult<DashboardSummary> {
        let entries = self.list_earnings(user_id, query)?;
        let mut baemin = PlatformStats::default();
        let mut coupang = PlatformStats::default();
        let mut daily_map: BTreeMap<String, DailyBreakdown> = BTreeMap::new();

        for entry in &entries {
            let stats = match entry.platform {
                Platform::Baemin => &mut baemin,
                Platform::Coupang => &mut coupang,
            };
            stats.total_net += entry.net_pay;
            stats.total_base += entry.base_pay;
            stats.total_promo += entry.promo_pay;
            stats.total_deduction += entry.deduction;
            stats.delivery_count += entry.delivery_count;
            stats.work_minutes += entry.work_minutes;

            let day = daily_map
                .entry(entry.work_date.clone())
                .or_insert_with(|| DailyBreakdown {
                    work_date: entry.work_date.clone(),
                    baemin_net: 0,
                    coupang_net: 0,
                    total_net: 0,
                    delivery_count: 0,
                });
            match entry.platform {
                Platform::Baemin => day.baemin_net += entry.net_pay,
                Platform::Coupang => day.coupang_net += entry.net_pay,
            }
            day.total_net += entry.net_pay;
            day.delivery_count += entry.delivery_count;
        }

        finalize_stats(&mut baemin);
        finalize_stats(&mut coupang);

        let total_net = baemin.total_net + coupang.total_net;
        let total_deliveries = baemin.delivery_count + coupang.delivery_count;
        let total_work_minutes = baemin.work_minutes + coupang.work_minutes;
        let avg_per_delivery = if total_deliveries > 0 {
            total_net / total_deliveries
        } else {
            0
        };
        let hourly_rate = if total_work_minutes > 0 {
            (total_net * 60) / total_work_minutes
        } else {
            0
        };

        let monthly_goal = self.get_monthly_goal(user_id)?;
        let now = Local::now().date_naive();
        let month_prefix = format!("{:04}-{:02}-", now.year(), now.month());
        let current_month_net = self.sum_month_net(user_id, &month_prefix)?;

        Ok(DashboardSummary {
            total_net,
            total_deliveries,
            total_work_minutes,
            avg_per_delivery,
            hourly_rate,
            baemin,
            coupang,
            daily: daily_map.into_values().collect(),
            monthly_goal,
            current_month_net,
        })
    }

    fn sum_month_net(&self, user_id: i64, month_prefix: &str) -> SqlResult<i64> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let pattern = format!("{}%", month_prefix);
        conn.query_row(
            "SELECT COALESCE(SUM(base_pay + promo_pay - deduction), 0) FROM earnings WHERE user_id = ?1 AND work_date LIKE ?2",
            params![user_id, pattern],
            |row| row.get(0),
        )
    }

    pub fn seed_sample_data(&self, user_id: i64) -> SqlResult<usize> {
        let today = Local::now().date_naive();
        let samples = vec![
            (13, Platform::Baemin, 16, 54000, 12000, 3200, 220, "점심 피크 + 우천 할증"),
            (13, Platform::Coupang, 12, 43000, 9000, 2100, 170, "저녁 치킨집 집중 배차"),
            (12, Platform::Baemin, 14, 48000, 8000, 2800, 195, "오전/점심 운행"),
            (11, Platform::Coupang, 18, 63500, 15000, 3400, 240, "주간 미션 1단계 달성"),
            (10, Platform::Baemin, 19, 64000, 14000, 3600, 250, "B마트 다건 배차"),
            (10, Platform::Coupang, 9, 32500, 6000, 1600, 120, "심야 콜 위주"),
            (8, Platform::Baemin, 15, 51000, 10000, 2900, 200, "평일 저녁 피크"),
            (7, Platform::Coupang, 16, 56000, 12000, 3000, 210, "강남권 피크 단가"),
            (6, Platform::Baemin, 21, 71500, 22000, 4100, 285, "주말 피크 미션 달성"),
            (6, Platform::Coupang, 14, 49500, 11000, 2500, 185, "주말 오후 연속 배차"),
            (4, Platform::Baemin, 13, 44500, 7500, 2400, 175, "평일 점심 루트"),
            (3, Platform::Coupang, 15, 53000, 10500, 2800, 195, "저녁 피크타임"),
            (2, Platform::Baemin, 17, 58000, 13000, 3300, 225, "한집배달 위주 운행"),
            (1, Platform::Coupang, 13, 46500, 9500, 2300, 165, "오후 단거리 연속"),
            (0, Platform::Baemin, 11, 38500, 9000, 2100, 145, "오늘 점심 피크 운행"),
            (0, Platform::Coupang, 8, 29500, 7000, 1500, 110, "오늘 오후 운행"),
        ];

        let mut inserted = 0usize;
        for (days_ago, platform, count, base, promo, deduction, mins, memo) in samples {
            let date = (today - Duration::days(days_ago)).format("%Y-%m-%d").to_string();
            let req = CreateEarningRequest {
                work_date: date,
                platform,
                delivery_count: count,
                base_pay: base,
                promo_pay: promo,
                deduction,
                work_minutes: mins,
                memo: memo.to_string(),
                on_duplicate: None,
            };
            self.create_earning(user_id, &req)?;
            inserted += 1;
        }
        Ok(inserted)
    }

    pub fn clear_all(&self, user_id: i64) -> SqlResult<usize> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let count = conn.execute("DELETE FROM earnings WHERE user_id = ?1", params![user_id])?;
        Ok(count)
    }

    pub fn create_earning_if_unique(
        &self,
        user_id: i64,
        req: &CreateEarningRequest,
        source_hash: &str,
    ) -> SqlResult<(Option<EarningEntry>, bool)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let existing: Option<i64> = conn
            .query_row(
                "SELECT id FROM earnings WHERE user_id = ?1 AND source_hash = ?2 LIMIT 1",
                params![user_id, source_hash],
                |row| row.get(0),
            )
            .ok();
        if existing.is_some() {
            return Ok((None, true));
        }

        conn.execute(
            "INSERT INTO earnings (user_id, work_date, platform, delivery_count, base_pay, promo_pay, deduction, work_minutes, memo, source_hash)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
            params![
                user_id,
                req.work_date.trim(),
                req.platform.as_str(),
                req.delivery_count.max(0),
                req.base_pay,
                req.promo_pay,
                req.deduction.max(0),
                req.work_minutes.max(0),
                req.memo.trim(),
                source_hash,
            ],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        let entry = self.get_earning(user_id, id)?;
        Ok((Some(entry), false))
    }

    pub fn get_or_init_user_webhook_token(&self, user_id: i64) -> SqlResult<String> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let existing: Option<String> = conn
            .query_row(
                "SELECT webhook_token FROM users WHERE id = ?1",
                params![user_id],
                |row| row.get(0),
            )
            .ok();
        if let Some(tok) = existing.filter(|s| !s.trim().is_empty()) {
            return Ok(tok);
        }
        let new_tok = crate::webhook::generate_token();
        conn.execute(
            "UPDATE users SET webhook_token = ?1 WHERE id = ?2",
            params![new_tok, user_id],
        )?;
        Ok(new_tok)
    }

    pub fn rotate_user_webhook_token(&self, user_id: i64) -> SqlResult<String> {
        let new_tok = crate::webhook::generate_token();
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "UPDATE users SET webhook_token = ?1 WHERE id = ?2",
            params![new_tok, user_id],
        )?;
        Ok(new_tok)
    }

    pub fn find_user_id_by_webhook_token(&self, token: &str) -> SqlResult<Option<i64>> {
        if let Ok(env_token) = std::env::var("WEBHOOK_TOKEN") {
            let trimmed = env_token.trim();
            if !trimmed.is_empty() && crate::webhook::constant_time_eq(token, trimmed) {
                return Ok(Some(1));
            }
        }
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT id FROM users WHERE webhook_token = ?1 AND webhook_token != '' AND status = 'approved'",
            params![token],
            |row| row.get(0),
        );
        match res {
            Ok(id) => Ok(Some(id)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn get_gemini_api_key(&self) -> SqlResult<(Option<String>, bool)> {
        if let Ok(env_key) = std::env::var("GEMINI_API_KEY") {
            let trimmed = env_key.trim().to_string();
            if !trimmed.is_empty() {
                return Ok((Some(trimmed), true));
            }
        }
        let conn = self.conn.lock().expect("db lock poisoned");
        let existing: Option<String> = conn
            .query_row(
                "SELECT value FROM settings WHERE key = 'gemini_api_key'",
                [],
                |row| row.get(0),
            )
            .ok();
        Ok((existing.filter(|s| !s.trim().is_empty()), false))
    }

    pub fn get_setting(&self, key: &str) -> Option<String> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row(
            "SELECT value FROM settings WHERE key = ?1",
            params![key],
            |row| row.get::<_, String>(0),
        )
        .ok()
    }

    pub fn set_setting(&self, key: &str, value: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO settings (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn set_gemini_api_key(&self, api_key: &str) -> SqlResult<()> {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO settings (key, value) VALUES ('gemini_api_key', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![api_key.trim()],
        )?;
        Ok(())
    }

    // ---- Fuel Logs ----

    pub fn list_fuel_logs(
        &self,
        user_id: i64,
        start_date: Option<&str>,
        end_date: Option<&str>,
    ) -> SqlResult<(Vec<FuelLog>, FuelSummary)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut sql = String::from(
            "SELECT id, fuel_date, station_name, fuel_type, liters, unit_price, total_cost, odometer, memo, created_at
             FROM fuel_logs WHERE user_id = ?",
        );
        let mut bind_values: Vec<String> = vec![user_id.to_string()];

        if let Some(s) = start_date.filter(|v| !v.trim().is_empty()) {
            sql.push_str(" AND fuel_date >= ?");
            bind_values.push(s.trim().to_string());
        }
        if let Some(e) = end_date.filter(|v| !v.trim().is_empty()) {
            sql.push_str(" AND fuel_date <= ?");
            bind_values.push(e.trim().to_string());
        }
        sql.push_str(" ORDER BY fuel_date DESC, id DESC");

        let mut stmt = conn.prepare(&sql)?;
        let params_refs: Vec<&dyn rusqlite::ToSql> =
            bind_values.iter().map(|s| s as &dyn rusqlite::ToSql).collect();

        let rows = stmt.query_map(params_refs.as_slice(), |row| {
            Ok(FuelLog {
                id: row.get(0)?,
                fuel_date: row.get(1)?,
                station_name: row.get(2)?,
                fuel_type: row.get(3)?,
                liters: row.get(4)?,
                unit_price: row.get(5)?,
                total_cost: row.get(6)?,
                odometer: row.get(7)?,
                memo: row.get(8)?,
                created_at: row.get(9)?,
            })
        })?;

        let mut items = Vec::new();
        let mut total_cost = 0i64;
        let mut total_liters = 0.0f64;
        for row in rows {
            let item = row?;
            total_cost += item.total_cost;
            total_liters += item.liters;
            items.push(item);
        }
        let avg_unit_price = if total_liters > 0.0 {
            (total_cost as f64 / total_liters).round() as i64
        } else {
            0
        };
        let summary = FuelSummary {
            total_cost,
            total_liters: (total_liters * 100.0).round() / 100.0,
            avg_unit_price,
            fill_count: items.len(),
        };
        Ok((items, summary))
    }

    pub fn create_fuel_log(&self, user_id: i64, req: &CreateFuelRequest) -> SqlResult<FuelLog> {
        let fuel_type = if req.fuel_type.trim().is_empty() {
            "휘발유"
        } else {
            req.fuel_type.trim()
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO fuel_logs (user_id, fuel_date, station_name, fuel_type, liters, unit_price, total_cost, odometer, memo)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                user_id,
                req.fuel_date.trim(),
                req.station_name.trim(),
                fuel_type,
                req.liters.max(0.0),
                req.unit_price.max(0),
                req.total_cost.max(0),
                req.odometer.max(0),
                req.memo.trim(),
            ],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        self.get_fuel_log(user_id, id).map(|v| v.expect("inserted fuel"))
    }

    pub fn create_fuel_log_if_unique(
        &self,
        user_id: i64,
        req: &CreateFuelRequest,
        source_hash: &str,
    ) -> SqlResult<(Option<FuelLog>, bool)> {
        let fuel_type = if req.fuel_type.trim().is_empty() {
            "휘발유"
        } else {
            req.fuel_type.trim()
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        if !source_hash.is_empty() {
            let exists: Option<i64> = conn
                .query_row(
                    "SELECT id FROM fuel_logs WHERE user_id = ?1 AND source_hash = ?2 LIMIT 1",
                    params![user_id, source_hash],
                    |row| row.get(0),
                )
                .ok();
            if exists.is_some() {
                return Ok((None, true));
            }
        }
        // Cross-app semantic deduplication (e.g., SMS + NaverPay + Card app for the same payment)
        let norm_new = normalize_station_name(req.station_name.trim());
        let mut stmt = conn.prepare(
            "SELECT station_name,
                    (abs(strftime('%s', 'now', 'localtime') - strftime('%s', created_at)) <= 600) AS is_recent
             FROM fuel_logs
             WHERE user_id = ?1 AND fuel_date = ?2 AND total_cost = ?3",
        )?;
        let mut rows = stmt.query(params![user_id, req.fuel_date.trim(), req.total_cost.max(0)])?;
        while let Some(row) = rows.next()? {
            let existing_station: String = row.get(0)?;
            let is_recent: bool = row.get(1)?;
            let norm_existing = normalize_station_name(&existing_station);
            let station_matches = !norm_new.is_empty()
                && !norm_existing.is_empty()
                && (norm_existing == norm_new
                    || norm_existing.contains(&norm_new)
                    || norm_new.contains(&norm_existing));
            if is_recent || station_matches {
                return Ok((None, true));
            }
        }
        drop(rows);
        drop(stmt);
        conn.execute(
            "INSERT INTO fuel_logs (user_id, fuel_date, station_name, fuel_type, liters, unit_price, total_cost, odometer, memo, source_hash)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
            params![
                user_id,
                req.fuel_date.trim(),
                req.station_name.trim(),
                fuel_type,
                req.liters.max(0.0),
                req.unit_price.max(0),
                req.total_cost.max(0),
                req.odometer.max(0),
                req.memo.trim(),
                source_hash,
            ],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        let created = self.get_fuel_log(user_id, id)?;
        Ok((created, false))
    }

    pub fn get_fuel_log(&self, user_id: i64, id: i64) -> SqlResult<Option<FuelLog>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT id, fuel_date, station_name, fuel_type, liters, unit_price, total_cost, odometer, memo, created_at
             FROM fuel_logs WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
            |row| {
                Ok(FuelLog {
                    id: row.get(0)?,
                    fuel_date: row.get(1)?,
                    station_name: row.get(2)?,
                    fuel_type: row.get(3)?,
                    liters: row.get(4)?,
                    unit_price: row.get(5)?,
                    total_cost: row.get(6)?,
                    odometer: row.get(7)?,
                    memo: row.get(8)?,
                    created_at: row.get(9)?,
                })
            },
        );
        match res {
            Ok(item) => Ok(Some(item)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn update_fuel_log(
        &self,
        user_id: i64,
        id: i64,
        req: &CreateFuelRequest,
    ) -> SqlResult<Option<FuelLog>> {
        let fuel_type = if req.fuel_type.trim().is_empty() {
            "휘발유"
        } else {
            req.fuel_type.trim()
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "UPDATE fuel_logs
             SET fuel_date = ?1, station_name = ?2, fuel_type = ?3, liters = ?4, unit_price = ?5, total_cost = ?6, odometer = ?7, memo = ?8
             WHERE id = ?9 AND user_id = ?10",
            params![
                req.fuel_date.trim(),
                req.station_name.trim(),
                fuel_type,
                req.liters.max(0.0),
                req.unit_price.max(0),
                req.total_cost.max(0),
                req.odometer.max(0),
                req.memo.trim(),
                id,
                user_id,
            ],
        )?;
        drop(conn);
        if changed == 0 {
            Ok(None)
        } else {
            self.get_fuel_log(user_id, id)
        }
    }

    pub fn delete_fuel_log(&self, user_id: i64, id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "DELETE FROM fuel_logs WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
        )?;
        Ok(changed > 0)
    }

    pub fn list_maintenance_logs(
        &self,
        user_id: i64,
        start_date: Option<&str>,
        end_date: Option<&str>,
    ) -> SqlResult<(Vec<MaintenanceLog>, MaintenanceSummary)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut sql = String::from(
            "SELECT id, service_date, odometer, category, item_name, cost, shop_name, next_due_km, next_due_date, memo, created_at
             FROM maintenance_logs WHERE user_id = ?1",
        );
        let mut bind_vals: Vec<rusqlite::types::Value> = vec![user_id.into()];
        if let Some(s) = start_date.map(str::trim).filter(|s| !s.is_empty()) {
            sql.push_str(&format!(" AND service_date >= ?{}", bind_vals.len() + 1));
            bind_vals.push(s.to_string().into());
        }
        if let Some(e) = end_date.map(str::trim).filter(|s| !s.is_empty()) {
            sql.push_str(&format!(" AND service_date <= ?{}", bind_vals.len() + 1));
            bind_vals.push(e.to_string().into());
        }
        sql.push_str(" ORDER BY service_date DESC, id DESC");

        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(bind_vals.iter()), |row| {
            Ok(MaintenanceLog {
                id: row.get(0)?,
                service_date: row.get(1)?,
                odometer: row.get(2)?,
                category: row.get(3)?,
                item_name: row.get(4)?,
                cost: row.get(5)?,
                shop_name: row.get(6)?,
                next_due_km: row.get(7)?,
                next_due_date: row.get(8)?,
                memo: row.get(9)?,
                created_at: row.get(10)?,
            })
        })?;

        let mut logs = Vec::new();
        let mut total_cost = 0i64;
        for r in rows {
            let item = r?;
            total_cost += item.cost;
            logs.push(item);
        }

        let (latest_odometer, latest_maint_date): (i64, String) = conn
            .query_row(
                "SELECT odometer, service_date
                 FROM maintenance_logs
                 WHERE user_id = ?1 AND odometer > 0
                 ORDER BY odometer DESC, service_date DESC
                 LIMIT 1",
                params![user_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap_or((0, String::new()));

        let gps_distance_since_latest_km: f64 = if latest_odometer > 0 && !latest_maint_date.is_empty() {
            conn.query_row(
                "SELECT COALESCE(SUM(distance_km), 0.0)
                 FROM ride_sessions
                 WHERE user_id = ?1 AND work_date >= ?2",
                params![user_id, latest_maint_date],
                |row| row.get(0),
            )
            .unwrap_or(0.0)
        } else {
            0.0
        };
        let estimated_odometer = if latest_odometer > 0 {
            latest_odometer + gps_distance_since_latest_km.round() as i64
        } else {
            0
        };

        let next_due_label: String = conn
            .query_row(
                "SELECT category, item_name, next_due_km, next_due_date
                 FROM maintenance_logs
                 WHERE user_id = ?1 AND (next_due_km > 0 OR next_due_date != '')
                 ORDER BY CASE WHEN next_due_km > 0 THEN next_due_km ELSE 999999999 END ASC, service_date DESC
                 LIMIT 1",
                params![user_id],
                |row| {
                    let cat: String = row.get(0)?;
                    let item: String = row.get(1)?;
                    let km: i64 = row.get(2)?;
                    let dt: String = row.get(3)?;
                    let name = if cat.is_empty() { item } else { cat };
                    if km > 0 && !dt.is_empty() {
                        Ok(format!("{} ({}km · {})", name, km, dt))
                    } else if km > 0 {
                        Ok(format!("{} ({}km)", name, km))
                    } else {
                        Ok(format!("{} ({})", name, dt))
                    }
                },
            )
            .unwrap_or_else(|_| "미설정".to_string());

        let summary = MaintenanceSummary {
            total_cost,
            service_count: logs.len(),
            latest_odometer,
            estimated_odometer,
            gps_distance_since_latest_km: (gps_distance_since_latest_km * 10.0).round() / 10.0,
            next_due_label,
        };
        Ok((logs, summary))
    }

    pub fn get_maintenance_log(&self, user_id: i64, id: i64) -> SqlResult<Option<MaintenanceLog>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT id, service_date, odometer, category, item_name, cost, shop_name, next_due_km, next_due_date, memo, created_at
             FROM maintenance_logs WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
            |row| {
                Ok(MaintenanceLog {
                    id: row.get(0)?,
                    service_date: row.get(1)?,
                    odometer: row.get(2)?,
                    category: row.get(3)?,
                    item_name: row.get(4)?,
                    cost: row.get(5)?,
                    shop_name: row.get(6)?,
                    next_due_km: row.get(7)?,
                    next_due_date: row.get(8)?,
                    memo: row.get(9)?,
                    created_at: row.get(10)?,
                })
            },
        );
        match res {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn create_maintenance_log(
        &self,
        user_id: i64,
        req: &CreateMaintenanceRequest,
    ) -> SqlResult<MaintenanceLog> {
        let category = if req.category.trim().is_empty() {
            "엔진오일"
        } else {
            req.category.trim()
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "INSERT INTO maintenance_logs (user_id, service_date, odometer, category, item_name, cost, shop_name, next_due_km, next_due_date, memo)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
            params![
                user_id,
                req.service_date.trim(),
                req.odometer.max(0),
                category,
                req.item_name.trim(),
                req.cost.max(0),
                req.shop_name.trim(),
                req.next_due_km.max(0),
                req.next_due_date.trim(),
                req.memo.trim(),
            ],
        )?;
        let id = conn.last_insert_rowid();
        drop(conn);
        Ok(self.get_maintenance_log(user_id, id)?.expect("inserted maintenance log"))
    }

    pub fn update_maintenance_log(
        &self,
        user_id: i64,
        id: i64,
        req: &CreateMaintenanceRequest,
    ) -> SqlResult<Option<MaintenanceLog>> {
        let category = if req.category.trim().is_empty() {
            "엔진오일"
        } else {
            req.category.trim()
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "UPDATE maintenance_logs
             SET service_date = ?1, odometer = ?2, category = ?3, item_name = ?4, cost = ?5,
                 shop_name = ?6, next_due_km = ?7, next_due_date = ?8, memo = ?9
             WHERE id = ?10 AND user_id = ?11",
            params![
                req.service_date.trim(),
                req.odometer.max(0),
                category,
                req.item_name.trim(),
                req.cost.max(0),
                req.shop_name.trim(),
                req.next_due_km.max(0),
                req.next_due_date.trim(),
                req.memo.trim(),
                id,
                user_id,
            ],
        )?;
        drop(conn);
        if changed == 0 {
            Ok(None)
        } else {
            self.get_maintenance_log(user_id, id)
        }
    }

    pub fn delete_maintenance_log(&self, user_id: i64, id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "DELETE FROM maintenance_logs WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
        )?;
        Ok(changed > 0)
    }

    pub fn get_tax_settings(&self, user_id: i64) -> SqlResult<TaxSettings> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let res = conn.query_row(
            "SELECT tax_enabled, income_tax_rate, emp_ins_rate, ind_ins_rate FROM users WHERE id = ?1",
            params![user_id],
            |row| {
                let enabled: i64 = row.get(0)?;
                Ok(TaxSettings {
                    enabled: enabled != 0,
                    income_tax_rate: row.get(1)?,
                    emp_ins_rate: row.get(2)?,
                    ind_ins_rate: row.get(3)?,
                })
            },
        );
        match res {
            Ok(v) => Ok(v),
            Err(_) => Ok(TaxSettings {
                enabled: true,
                income_tax_rate: 3.3,
                emp_ins_rate: 0.8,
                ind_ins_rate: 0.8,
            }),
        }
    }

    pub fn set_tax_settings(&self, user_id: i64, cfg: &TaxSettings) -> SqlResult<TaxSettings> {
        let clean = TaxSettings {
            enabled: cfg.enabled,
            income_tax_rate: cfg.income_tax_rate.clamp(0.0, 30.0),
            emp_ins_rate: cfg.emp_ins_rate.clamp(0.0, 10.0),
            ind_ins_rate: cfg.ind_ins_rate.clamp(0.0, 10.0),
        };
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.execute(
            "UPDATE users SET tax_enabled = ?1, income_tax_rate = ?2, emp_ins_rate = ?3, ind_ins_rate = ?4 WHERE id = ?5",
            params![
                if clean.enabled { 1i64 } else { 0i64 },
                clean.income_tax_rate,
                clean.emp_ins_rate,
                clean.ind_ins_rate,
                user_id,
            ],
        )?;
        Ok(clean)
    }

    pub fn list_ride_sessions(
        &self,
        user_id: i64,
        start_date: Option<&str>,
        end_date: Option<&str>,
    ) -> SqlResult<(Vec<RideSession>, RideSummary)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut sql = String::from(
            "SELECT id, work_date, started_at, ended_at, duration_sec, wait_call_sec, wait_cook_sec,
                    delivering_sec, distance_km, completed_orders, track_json, events_json, memo, created_at
             FROM ride_sessions WHERE user_id = ?1",
        );
        let mut binds: Vec<rusqlite::types::Value> = vec![rusqlite::types::Value::Integer(user_id)];
        if let Some(s) = start_date {
            if !s.trim().is_empty() {
                sql.push_str(" AND work_date >= ?");
                binds.push(rusqlite::types::Value::Text(s.trim().to_string()));
            }
        }
        if let Some(e) = end_date {
            if !e.trim().is_empty() {
                sql.push_str(" AND work_date <= ?");
                binds.push(rusqlite::types::Value::Text(e.trim().to_string()));
            }
        }
        sql.push_str(" ORDER BY work_date DESC, id DESC LIMIT 300");

        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(binds.iter()), |row| {
            Ok(RideSession {
                id: row.get(0)?,
                work_date: row.get(1)?,
                started_at: row.get(2)?,
                ended_at: row.get(3)?,
                duration_sec: row.get(4)?,
                wait_call_sec: row.get(5)?,
                wait_cook_sec: row.get(6)?,
                delivering_sec: row.get(7)?,
                distance_km: row.get(8)?,
                completed_orders: row.get(9)?,
                track_json: row.get(10)?,
                events_json: row.get(11)?,
                memo: row.get(12)?,
                created_at: row.get(13)?,
            })
        })?;

        let mut sessions = Vec::new();
        let mut total_duration_sec = 0i64;
        let mut total_wait_call_sec = 0i64;
        let mut total_wait_cook_sec = 0i64;
        let mut total_delivering_sec = 0i64;
        let mut total_distance_km = 0.0f64;
        let mut total_orders = 0i64;

        for r in rows {
            let item = r?;
            total_duration_sec += item.duration_sec;
            total_wait_call_sec += item.wait_call_sec;
            total_wait_cook_sec += item.wait_cook_sec;
            total_delivering_sec += item.delivering_sec;
            total_distance_km += item.distance_km;
            total_orders += item.completed_orders;
            sessions.push(item);
        }

        let summary = RideSummary {
            session_count: sessions.len(),
            total_duration_sec,
            total_wait_call_sec,
            total_wait_cook_sec,
            total_delivering_sec,
            total_distance_km: (total_distance_km * 100.0).round() / 100.0,
            total_orders,
        };
        Ok((sessions, summary))
    }

    pub fn create_ride_session(
        &self,
        user_id: i64,
        req: &CreateRideRequest,
    ) -> SqlResult<RideSession> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let dist = ((req.distance_km.max(0.0).min(2000.0)) * 100.0).round() / 100.0;
        let work_date = req.work_date.trim();
        let started_at = req.started_at.trim();
        let ended_at = req.ended_at.trim();
        let duration_sec = req.duration_sec.max(0).min(86_400);
        let completed_orders = req.completed_orders.max(0).min(500);
        if !started_at.is_empty() && !ended_at.is_empty() {
            if let Ok(existing) = conn.query_row(
                "SELECT id, work_date, started_at, ended_at, duration_sec, wait_call_sec, wait_cook_sec,
                        delivering_sec, distance_km, completed_orders, track_json, events_json, memo, created_at
                 FROM ride_sessions
                 WHERE user_id = ?1 AND work_date = ?2 AND started_at = ?3 AND ended_at = ?4
                   AND duration_sec = ?5 AND completed_orders = ?6 AND ABS(distance_km - ?7) < 0.05
                 ORDER BY id DESC LIMIT 1",
                params![user_id, work_date, started_at, ended_at, duration_sec, completed_orders, dist],
                |row| {
                    Ok(RideSession {
                        id: row.get(0)?,
                        work_date: row.get(1)?,
                        started_at: row.get(2)?,
                        ended_at: row.get(3)?,
                        duration_sec: row.get(4)?,
                        wait_call_sec: row.get(5)?,
                        wait_cook_sec: row.get(6)?,
                        delivering_sec: row.get(7)?,
                        distance_km: row.get(8)?,
                        completed_orders: row.get(9)?,
                        track_json: row.get(10)?,
                        events_json: row.get(11)?,
                        memo: row.get(12)?,
                        created_at: row.get(13)?,
                    })
                },
            ) {
                return Ok(existing);
            }
        }
        let track_json = if req.track_json.trim().is_empty() || req.track_json.len() > 262_144 {
            "[]"
        } else {
            req.track_json.trim()
        };
        let events_json = if req.events_json.trim().is_empty() || req.events_json.len() > 65_536 {
            "[]"
        } else {
            req.events_json.trim()
        };
        conn.execute(
            "INSERT INTO ride_sessions
             (user_id, work_date, started_at, ended_at, duration_sec, wait_call_sec, wait_cook_sec, delivering_sec, distance_km, completed_orders, track_json, events_json, memo)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
            params![
                user_id,
                work_date,
                started_at,
                ended_at,
                duration_sec,
                req.wait_call_sec.max(0).min(86_400),
                req.wait_cook_sec.max(0).min(86_400),
                req.delivering_sec.max(0).min(86_400),
                dist,
                completed_orders,
                track_json,
                events_json,
                req.memo.trim(),
            ],
        )?;
        let id = conn.last_insert_rowid();
        conn.query_row(
            "SELECT id, work_date, started_at, ended_at, duration_sec, wait_call_sec, wait_cook_sec,
                    delivering_sec, distance_km, completed_orders, track_json, events_json, memo, created_at
             FROM ride_sessions WHERE id = ?1",
            params![id],
            |row| {
                Ok(RideSession {
                    id: row.get(0)?,
                    work_date: row.get(1)?,
                    started_at: row.get(2)?,
                    ended_at: row.get(3)?,
                    duration_sec: row.get(4)?,
                    wait_call_sec: row.get(5)?,
                    wait_cook_sec: row.get(6)?,
                    delivering_sec: row.get(7)?,
                    distance_km: row.get(8)?,
                    completed_orders: row.get(9)?,
                    track_json: row.get(10)?,
                    events_json: row.get(11)?,
                    memo: row.get(12)?,
                    created_at: row.get(13)?,
                })
            },
        )
    }

    pub fn get_username_by_id(&self, user_id: i64) -> String {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row(
            "SELECT username FROM users WHERE id = ?1",
            params![user_id],
            |row| row.get(0),
        )
        .unwrap_or_else(|_| "rider".to_string())
    }

    pub fn get_today_hud_summary(&self, user_id: i64) -> SqlResult<(i64, i64, i64, f64)> {
        let today = Local::now().format("%Y-%m-%d").to_string();
        let conn = self.conn.lock().expect("db lock poisoned");
        let (net, cnt): (i64, i64) = conn
            .query_row(
                "SELECT COALESCE(SUM(base_pay + promo_pay - deduction), 0), COALESCE(SUM(delivery_count), 0)
                 FROM earnings WHERE user_id = ?1 AND work_date = ?2",
                params![user_id, &today],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap_or((0, 0));
        let (dur, dist): (i64, f64) = conn
            .query_row(
                "SELECT COALESCE(SUM(duration_sec), 0), COALESCE(SUM(distance_km), 0.0)
                 FROM ride_sessions WHERE user_id = ?1 AND work_date = ?2",
                params![user_id, &today],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .unwrap_or((0, 0.0));
        Ok((net, cnt, dur, (dist * 100.0).round() / 100.0))
    }

    pub fn delete_ride_session(&self, user_id: i64, id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "DELETE FROM ride_sessions WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
        )?;
        Ok(changed > 0)
    }

    pub fn get_ride_session(&self, user_id: i64, id: i64) -> SqlResult<Option<RideSession>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut stmt = conn.prepare(
            "SELECT id, work_date, started_at, ended_at, duration_sec, wait_call_sec, wait_cook_sec,
                    delivering_sec, distance_km, completed_orders, track_json, events_json, memo, created_at
             FROM ride_sessions WHERE id = ?1 AND user_id = ?2 LIMIT 1",
        )?;
        let mut rows = stmt.query_map(params![id, user_id], |row| {
            Ok(RideSession {
                id: row.get(0)?,
                work_date: row.get(1)?,
                started_at: row.get(2)?,
                ended_at: row.get(3)?,
                duration_sec: row.get(4)?,
                wait_call_sec: row.get(5)?,
                wait_cook_sec: row.get(6)?,
                delivering_sec: row.get(7)?,
                distance_km: row.get(8)?,
                completed_orders: row.get(9)?,
                track_json: row.get(10)?,
                events_json: row.get(11)?,
                memo: row.get(12)?,
                created_at: row.get(13)?,
            })
        })?;
        match rows.next() {
            Some(Ok(item)) => Ok(Some(item)),
            Some(Err(e)) => Err(e),
            None => Ok(None),
        }
    }

    pub fn count_rear_cameras(&self) -> usize {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row("SELECT COUNT(*) FROM rear_cameras", [], |row| row.get::<_, i64>(0))
            .unwrap_or(0)
            .max(0) as usize
    }

    pub fn list_rear_cameras(&self) -> SqlResult<Vec<RearCamera>> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut stmt = conn.prepare(
            "SELECT id, user_id, reporter_name, lat, lng, road_name, direction, speed_limit, memo, created_at
             FROM rear_cameras ORDER BY id DESC LIMIT 2000",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(RearCamera {
                id: row.get(0)?,
                user_id: row.get(1)?,
                reporter_name: row.get(2)?,
                lat: row.get(3)?,
                lng: row.get(4)?,
                road_name: row.get(5)?,
                direction: row.get(6)?,
                speed_limit: row.get(7)?,
                memo: row.get(8)?,
                created_at: row.get(9)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn create_rear_camera(
        &self,
        user_id: i64,
        reporter_name: &str,
        req: &CreateCameraRequest,
    ) -> SqlResult<(RearCamera, bool)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        // 50m 이내 중복 좌표 체크
        let existing: Option<RearCamera> = conn
            .query_row(
                "SELECT id, user_id, reporter_name, lat, lng, road_name, direction, speed_limit, memo, created_at
                 FROM rear_cameras
                 WHERE ABS(lat - ?1) < 0.00045 AND ABS(lng - ?2) < 0.00055
                 LIMIT 1",
                params![req.lat, req.lng],
                |row| {
                    Ok(RearCamera {
                        id: row.get(0)?,
                        user_id: row.get(1)?,
                        reporter_name: row.get(2)?,
                        lat: row.get(3)?,
                        lng: row.get(4)?,
                        road_name: row.get(5)?,
                        direction: row.get(6)?,
                        speed_limit: row.get(7)?,
                        memo: row.get(8)?,
                        created_at: row.get(9)?,
                    })
                },
            )
            .ok();
        if let Some(cam) = existing {
            return Ok((cam, true));
        }

        let speed = if req.speed_limit <= 0 { 50 } else { req.speed_limit.clamp(20, 120) };
        let road: String = req.road_name.trim().chars().take(80).collect();
        let dir: String = req.direction.trim().chars().take(40).collect();
        let memo: String = req.memo.trim().chars().take(120).collect();
        conn.execute(
            "INSERT INTO rear_cameras (user_id, reporter_name, lat, lng, road_name, direction, speed_limit, memo)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![user_id, reporter_name, req.lat, req.lng, road, dir, speed, memo],
        )?;
        let id = conn.last_insert_rowid();
        let created = conn.query_row(
            "SELECT id, user_id, reporter_name, lat, lng, road_name, direction, speed_limit, memo, created_at
             FROM rear_cameras WHERE id = ?1",
            params![id],
            |row| {
                Ok(RearCamera {
                    id: row.get(0)?,
                    user_id: row.get(1)?,
                    reporter_name: row.get(2)?,
                    lat: row.get(3)?,
                    lng: row.get(4)?,
                    road_name: row.get(5)?,
                    direction: row.get(6)?,
                    speed_limit: row.get(7)?,
                    memo: row.get(8)?,
                    created_at: row.get(9)?,
                })
            },
        )?;
        Ok((created, false))
    }

    pub fn is_user_admin(&self, user_id: i64) -> bool {
        let conn = self.conn.lock().expect("db lock poisoned");
        conn.query_row(
            "SELECT role FROM users WHERE id = ?1",
            params![user_id],
            |row| row.get::<_, String>(0),
        )
        .map(|r| r == "admin")
        .unwrap_or(false)
    }

    pub fn delete_rear_camera_near(
        &self,
        user_id: i64,
        is_admin: bool,
        lat: f64,
        lng: f64,
    ) -> SqlResult<usize> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = if is_admin {
            conn.execute(
                "DELETE FROM rear_cameras WHERE ABS(lat - ?1) < 0.00050 AND ABS(lng - ?2) < 0.00060",
                params![lat, lng],
            )?
        } else {
            conn.execute(
                "DELETE FROM rear_cameras WHERE user_id = ?1 AND ABS(lat - ?2) < 0.00050 AND ABS(lng - ?3) < 0.00060",
                params![user_id, lat, lng],
            )?
        };
        Ok(changed)
    }

    pub fn delete_rear_camera(&self, user_id: i64, is_admin: bool, id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = if is_admin {
            conn.execute("DELETE FROM rear_cameras WHERE id = ?1", params![id])?
        } else {
            conn.execute(
                "DELETE FROM rear_cameras WHERE id = ?1 AND user_id = ?2",
                params![id, user_id],
            )?
        };
        Ok(changed > 0)
    }

    // ---- Activity Logs & Cycle Analytics ----

    pub fn insert_activity_log(
        &self,
        user_id: i64,
        item: &ActivityLogItemInput,
    ) -> SqlResult<(Option<ActivityLog>, bool)> {
        let now_dt = Local::now();
        let occurred_at = {
            let t = item.occurred_at.trim();
            if t.is_empty() {
                now_dt.format("%Y-%m-%d %H:%M:%S").to_string()
            } else {
                t.chars().take(32).collect()
            }
        };
        let work_date = {
            let d = item.work_date.trim();
            if d.len() == 10 && chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").is_ok() {
                d.to_string()
            } else if occurred_at.len() >= 10
                && chrono::NaiveDate::parse_from_str(&occurred_at[..10], "%Y-%m-%d").is_ok()
            {
                occurred_at[..10].to_string()
            } else {
                now_dt.format("%Y-%m-%d").to_string()
            }
        };
        let category: String = {
            let c = item.category.trim();
            if c.is_empty() {
                "기타".to_string()
            } else {
                c.chars().take(24).collect()
            }
        };
        // 운행상태/화면수집 전환 노이즈는 분석 DB에 저장하지 않음 (콜수락·픽업·완료·사이클·금액차이·메모만 기록)
        if matches!(category.as_str(), "운행상태" | "배달화면" | "미션화면") {
            return Ok((None, true));
        }
        let platform: String = item.platform.trim().chars().take(24).collect();
        let status: String = {
            let s = item.status.trim();
            if s.is_empty() {
                "ok".to_string()
            } else {
                s.chars().take(24).collect()
            }
        };
        let message: String = item.message.trim().chars().take(320).collect();

        let cycle_seq = item.cycle_seq.max(0);
        let cycle_orders = item.cycle_orders.max(0);
        let cycle_distance_km = if item.cycle_distance_km.is_finite() && item.cycle_distance_km >= 0.0 {
            (item.cycle_distance_km * 100.0).round() / 100.0
        } else {
            0.0
        };
        let cycle_duration_sec = item.cycle_duration_sec.max(0).min(86_400);
        let start_clock: String = item.start_clock.trim().chars().take(12).collect();
        let end_clock: String = item.end_clock.trim().chars().take(12).collect();
        let next_anchored_int: i64 = if item.next_anchored { 1 } else { 0 };
        let fee_won = if item.fee_won > 0 {
            item.fee_won
        } else if category == "사이클" {
            extract_sum_fee_from_message(&message).unwrap_or(0)
        } else {
            0
        };
        let expected_fee_won = item.expected_fee_won.max(0);
        let cook_wait_sec = item.cook_wait_sec.max(0).min(86_400);
        let order_code: String = item.order_code.trim().chars().take(24).collect();
        let store_name: String = item.store_name.trim().chars().take(80).collect();
        let event_key: String = item.event_key.trim().chars().take(100).collect();

        if message.is_empty() && fee_won == 0 && cycle_distance_km <= 0.0 && cycle_duration_sec == 0 {
            return Ok((None, true));
        }

        let mut hasher = Sha256::new();
        hasher.update(format!(
            "{}|{}|{}|{}|{}|{}|{}|{}",
            user_id, occurred_at, category, platform, cycle_seq, cycle_orders, order_code, message
        ));
        let source_hash = format!("{:x}", hasher.finalize());

        let conn = self.conn.lock().expect("db lock poisoned");
        // 동일 event_key(예: 지연 배달료 업그레이드)가 있으면 새 행 추가 대신 가격·메시지를 제자리 갱신
        if !event_key.is_empty() {
            let existing_id: Option<i64> = conn
                .query_row(
                    "SELECT id FROM activity_logs WHERE user_id = ?1 AND event_key = ?2 ORDER BY id DESC LIMIT 1",
                    params![user_id, &event_key],
                    |row| row.get(0),
                )
                .ok();
            if let Some(eid) = existing_id {
                conn.execute(
                    "UPDATE activity_logs
                     SET fee_won = CASE WHEN ?1 > 0 THEN ?1 ELSE fee_won END,
                         expected_fee_won = CASE WHEN ?2 > 0 THEN ?2 ELSE expected_fee_won END,
                         cook_wait_sec = CASE WHEN ?3 > 0 THEN ?3 ELSE cook_wait_sec END,
                         message = CASE WHEN ?4 != '' THEN ?4 ELSE message END,
                         store_name = CASE WHEN ?5 != '' THEN ?5 ELSE store_name END,
                         order_code = CASE WHEN ?6 != '' THEN ?6 ELSE order_code END
                     WHERE id = ?7 AND user_id = ?8",
                    params![fee_won, expected_fee_won, cook_wait_sec, &message, &store_name, &order_code, eid, user_id],
                )?;
                let updated = query_activity_log_by_id(&conn, eid)?;
                return Ok((Some(updated), false));
            }
        }

        let exists: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM activity_logs WHERE user_id = ?1 AND source_hash = ?2",
                params![user_id, &source_hash],
                |row| row.get(0),
            )
            .unwrap_or(0);
        if exists > 0 {
            return Ok((None, true));
        }

        conn.execute(
            "INSERT INTO activity_logs
                (user_id, work_date, occurred_at, category, platform, status, message,
                 cycle_seq, cycle_orders, cycle_distance_km, cycle_duration_sec,
                 start_clock, end_clock, next_anchored, fee_won, expected_fee_won,
                 cook_wait_sec, order_code, store_name, event_key, source_hash)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21)",
            params![
                user_id,
                work_date,
                occurred_at,
                category,
                platform,
                status,
                message,
                cycle_seq,
                cycle_orders,
                cycle_distance_km,
                cycle_duration_sec,
                start_clock,
                end_clock,
                next_anchored_int,
                fee_won,
                expected_fee_won,
                cook_wait_sec,
                order_code,
                store_name,
                event_key,
                source_hash,
            ],
        )?;
        let id = conn.last_insert_rowid();
        let row = query_activity_log_by_id(&conn, id)?;
        Ok((Some(row), false))
    }

    pub fn list_activity_logs(
        &self,
        user_id: i64,
        query: &ActivityLogQuery,
    ) -> SqlResult<(Vec<ActivityLog>, ActivityLogSummary)> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let mut sql = String::from(
            "SELECT id, work_date, occurred_at, category, platform, status, message,
                    cycle_seq, cycle_orders, cycle_distance_km, cycle_duration_sec,
                    start_clock, end_clock, next_anchored, fee_won, expected_fee_won,
                    cook_wait_sec, order_code, store_name, event_key, created_at
             FROM activity_logs WHERE user_id = ?1 AND category NOT IN ('운행상태', '배달화면', '미션화면')",
        );
        let mut bound: Vec<rusqlite::types::Value> = vec![user_id.into()];

        if let Some(ref s) = query.start_date {
            let st = s.trim();
            if !st.is_empty() {
                bound.push(st.to_string().into());
                sql.push_str(&format!(" AND work_date >= ?{}", bound.len()));
            }
        }
        if let Some(ref e) = query.end_date {
            let et = e.trim();
            if !et.is_empty() {
                bound.push(et.to_string().into());
                sql.push_str(&format!(" AND work_date <= ?{}", bound.len()));
            }
        }
        if let Some(ref cat) = query.category {
            let ct = cat.trim();
            if !ct.is_empty() && ct != "all" {
                bound.push(ct.to_string().into());
                sql.push_str(&format!(" AND category = ?{}", bound.len()));
            }
        }
        if let Some(ref plat) = query.platform {
            let pt = plat.trim();
            if !pt.is_empty() && pt != "all" {
                bound.push(format!("%{}%", pt).into());
                sql.push_str(&format!(
                    " AND (platform LIKE ?{idx} OR message LIKE ?{idx})",
                    idx = bound.len()
                ));
            }
        }
        if let Some(ref q) = query.search {
            let qt = q.trim();
            if !qt.is_empty() {
                bound.push(format!("%{}%", qt).into());
                sql.push_str(&format!(
                    " AND (message LIKE ?{idx} OR category LIKE ?{idx} OR platform LIKE ?{idx} OR order_code LIKE ?{idx} OR store_name LIKE ?{idx} OR work_date LIKE ?{idx})",
                    idx = bound.len()
                ));
            }
        }

        let limit = query.limit.unwrap_or(500).clamp(1, 3000) as i64;
        bound.push(limit.into());
        sql.push_str(&format!(
            " ORDER BY occurred_at DESC, id DESC LIMIT ?{}",
            bound.len()
        ));

        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(bound.iter()), map_activity_log_row)?;

        let mut items = Vec::new();
        let mut summary = ActivityLogSummary::default();
        let mut cook_total_sec: i64 = 0;
        let mut cook_samples: i64 = 0;
        for item in rows {
            let log = item?;
            match log.category.as_str() {
                "사이클" => {
                    summary.cycle_count += 1;
                    summary.cycle_total_orders += log.cycle_orders.max(0);
                    summary.cycle_total_km += log.cycle_distance_km.max(0.0);
                    summary.cycle_total_sec += log.cycle_duration_sec.max(0);
                    summary.cycle_total_fee_won += log.fee_won.max(0);
                }
                "픽업" => {
                    summary.pickup_count += 1;
                    if log.cook_wait_sec > 0 {
                        cook_total_sec += log.cook_wait_sec;
                        cook_samples += 1;
                    }
                }
                "완료" => {
                    summary.deliver_count += 1;
                }
                _ => {}
            }
            items.push(log);
        }
        summary.total_logs = items.len();
        summary.cycle_total_km = (summary.cycle_total_km * 100.0).round() / 100.0;
        if summary.cycle_count > 0 {
            let cc = summary.cycle_count as f64;
            summary.avg_cycle_km = ((summary.cycle_total_km / cc) * 100.0).round() / 100.0;
            summary.avg_cycle_sec = summary.cycle_total_sec / (summary.cycle_count as i64);
            summary.avg_cycle_fee_won = summary.cycle_total_fee_won / (summary.cycle_count as i64);
            summary.avg_orders_per_cycle =
                (((summary.cycle_total_orders as f64) / cc) * 100.0).round() / 100.0;
        }
        if summary.cycle_total_orders > 0 {
            summary.avg_sec_per_order = summary.cycle_total_sec / summary.cycle_total_orders;
            summary.avg_fee_per_order = summary.cycle_total_fee_won / summary.cycle_total_orders;
        }
        if summary.cycle_total_km >= 0.1 && summary.cycle_total_fee_won > 0 {
            summary.won_per_km = ((summary.cycle_total_fee_won as f64) / summary.cycle_total_km).round() as i64;
        }
        if summary.cycle_total_sec >= 60 && summary.cycle_total_fee_won > 0 {
            summary.hourly_wage = (summary.cycle_total_fee_won * 3600) / summary.cycle_total_sec;
        }
        if cook_samples > 0 {
            summary.avg_cook_wait_sec = cook_total_sec / cook_samples;
        }
        Ok((items, summary))
    }

    pub fn delete_activity_log(&self, user_id: i64, id: i64) -> SqlResult<bool> {
        let conn = self.conn.lock().expect("db lock poisoned");
        let changed = conn.execute(
            "DELETE FROM activity_logs WHERE id = ?1 AND user_id = ?2",
            params![id, user_id],
        )?;
        Ok(changed > 0)
    }
}

fn map_activity_log_row(r: &rusqlite::Row<'_>) -> SqlResult<ActivityLog> {
    Ok(ActivityLog {
        id: r.get(0)?,
        work_date: r.get(1)?,
        occurred_at: r.get(2)?,
        category: r.get(3)?,
        platform: r.get(4)?,
        status: r.get(5)?,
        message: r.get(6)?,
        cycle_seq: r.get(7)?,
        cycle_orders: r.get(8)?,
        cycle_distance_km: r.get(9)?,
        cycle_duration_sec: r.get(10)?,
        start_clock: r.get(11)?,
        end_clock: r.get(12)?,
        next_anchored: r.get::<_, i64>(13)? != 0,
        fee_won: r.get(14)?,
        expected_fee_won: r.get(15)?,
        cook_wait_sec: r.get(16)?,
        order_code: r.get(17)?,
        store_name: r.get(18)?,
        event_key: r.get(19)?,
        created_at: r.get(20)?,
    })
}

fn query_activity_log_by_id(conn: &Connection, id: i64) -> SqlResult<ActivityLog> {
    conn.query_row(
        "SELECT id, work_date, occurred_at, category, platform, status, message,
                cycle_seq, cycle_orders, cycle_distance_km, cycle_duration_sec,
                start_clock, end_clock, next_anchored, fee_won, expected_fee_won,
                cook_wait_sec, order_code, store_name, event_key, created_at
         FROM activity_logs WHERE id = ?1",
        params![id],
        map_activity_log_row,
    )
}

fn extract_sum_fee_from_message(msg: &str) -> Option<i64> {
    for marker in ["합계 ", "실제 "] {
        if let Some(pos) = msg.find(marker) {
            let tail = &msg[pos + marker.len()..];
            let mut digits = String::new();
            let mut consumed = 0usize;
            for ch in tail.chars() {
                if ch.is_ascii_digit() {
                    digits.push(ch);
                    consumed += ch.len_utf8();
                } else if ch == ',' {
                    consumed += 1;
                } else {
                    break;
                }
            }
            if !digits.is_empty() && tail[consumed..].starts_with('원') {
                if let Ok(val) = digits.parse::<i64>() {
                    if (500..=500_000).contains(&val) {
                        return Some(val);
                    }
                }
            }
        }
    }
    None
}

fn normalize_station_name(raw: &str) -> String {
    let mut s = raw
        .trim()
        .to_lowercase()
        .replace("(주)", "")
        .replace("주식회사", "")
        .replace(' ', "");
    for suffix in ["에서", "으로", "로", "에"] {
        if let Some(stripped) = s.strip_suffix(suffix) {
            if stripped.contains("주유") || stripped.contains("충전") || stripped.contains("오일") {
                s = stripped.to_string();
                break;
            }
        }
    }
    s
}

fn finalize_stats(stats: &mut PlatformStats) {
    stats.avg_per_delivery = if stats.delivery_count > 0 {
        stats.total_net / stats.delivery_count
    } else {
        0
    };
    stats.hourly_rate = if stats.work_minutes > 0 {
        (stats.total_net * 60) / stats.work_minutes
    } else {
        0
    };
}
