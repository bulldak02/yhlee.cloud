use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::http::{header, HeaderMap};

/// Cryptographically secure 256-bit random token (64 lowercase hex chars).
pub fn generate_token() -> String {
    let mut bytes = [0u8; 32];
    getrandom::getrandom(&mut bytes).expect("OS CSPRNG unavailable");
    let mut out = String::with_capacity(64);
    for b in bytes {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

/// Cryptographically secure non-zero 32-bit PRNG seed.
pub fn generate_seed() -> u32 {
    let mut bytes = [0u8; 4];
    loop {
        getrandom::getrandom(&mut bytes).expect("OS CSPRNG unavailable");
        let val = u32::from_le_bytes(bytes);
        if val != 0 {
            return val;
        }
    }
}

/// Strict nickname validation: 2..=16 chars, Korean/ASCII alnum/`_`/`-`/single spaces, no control/HTML chars.
pub fn sanitize_and_validate_nickname(raw: &str) -> Result<String, &'static str> {
    if raw.chars().any(|c| c.is_control()) {
        return Err("닉네임에는 제어문자를 사용할 수 없습니다.");
    }
    let collapsed: String = raw
        .trim()
        .split(' ')
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    let char_count = collapsed.chars().count();
    if !(2..=16).contains(&char_count) {
        return Err("닉네임은 2~16자여야 합니다.");
    }
    for ch in collapsed.chars() {
        let allowed = ch.is_ascii_alphanumeric()
            || matches!(ch, '_' | '-' | ' ')
            || ('\u{AC00}'..='\u{D7A3}').contains(&ch) // Hangul syllables
            || ('\u{3131}'..='\u{3163}').contains(&ch); // Hangul jamo
        if !allowed || ch.is_control() {
            return Err("닉네임에는 한글, 영문, 숫자, _, -, 공백만 사용할 수 있습니다.");
        }
    }
    Ok(collapsed)
}

#[derive(Clone)]
pub struct GameSession {
    pub seed: u32,
    pub nickname: String,
    pub started_at: Instant,
}

#[derive(Clone)]
pub struct SessionStore {
    sessions: Arc<Mutex<HashMap<String, GameSession>>>,
    max_sessions: usize,
    ttl: Duration,
}

impl SessionStore {
    pub fn new(max_sessions: usize, ttl_secs: u64) -> Self {
        Self {
            sessions: Arc::new(Mutex::new(HashMap::new())),
            max_sessions,
            ttl: Duration::from_secs(ttl_secs),
        }
    }

    pub fn create(&self, nickname: String) -> (String, u32) {
        let token = generate_token();
        let seed = generate_seed();
        let now = Instant::now();
        let mut map = self.sessions.lock().expect("session store lock poisoned");

        // Evict expired sessions first
        map.retain(|_, s| now.duration_since(s.started_at) < self.ttl);

        // Hard memory cap: evict oldest entries if store is full
        if map.len() >= self.max_sessions {
            if let Some(oldest_key) = map
                .iter()
                .min_by_key(|(_, s)| s.started_at)
                .map(|(k, _)| k.clone())
            {
                map.remove(&oldest_key);
            }
        }

        map.insert(
            token.clone(),
            GameSession {
                seed,
                nickname,
                started_at: now,
            },
        );
        (token, seed)
    }

    /// Atomically consumes a single-use session token (prevents replay/double submission).
    pub fn take(&self, token: &str) -> Option<GameSession> {
        let trimmed = token.trim();
        if trimmed.len() != 64 || !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
            return None;
        }
        let now = Instant::now();
        let mut map = self.sessions.lock().expect("session store lock poisoned");
        let session = map.remove(trimmed)?;
        if now.duration_since(session.started_at) >= self.ttl {
            return None;
        }
        Some(session)
    }
}

#[derive(Clone)]
pub struct RateLimiter {
    buckets: Arc<Mutex<HashMap<String, VecDeque<Instant>>>>,
    window: Duration,
}

impl RateLimiter {
    pub fn new(window_secs: u64) -> Self {
        Self {
            buckets: Arc::new(Mutex::new(HashMap::new())),
            window: Duration::from_secs(window_secs),
        }
    }

    pub fn allow(&self, key: &str, max_requests: usize) -> bool {
        let now = Instant::now();
        let mut buckets = self.buckets.lock().expect("rate limiter lock poisoned");
        if buckets.len() > 2000 {
            buckets.retain(|_, q| {
                while let Some(&front) = q.front() {
                    if now.duration_since(front) > self.window {
                        q.pop_front();
                    } else {
                        break;
                    }
                }
                !q.is_empty()
            });
        }
        let queue = buckets.entry(key.to_string()).or_default();
        while let Some(&front) = queue.front() {
            if now.duration_since(front) > self.window {
                queue.pop_front();
            } else {
                break;
            }
        }
        if queue.len() >= max_requests {
            return false;
        }
        queue.push_back(now);
        true
    }
}

fn extract_host_from_url(url: &str) -> Option<&str> {
    let rest = url
        .strip_prefix("https://")
        .or_else(|| url.strip_prefix("http://"))?;
    let authority = rest.split('/').next()?;
    let host = authority.split('@').next_back()?;
    if host.is_empty() {
        None
    } else {
        Some(host)
    }
}

pub fn verify_same_origin(headers: &HeaderMap) -> Result<(), &'static str> {
    if let Some(sfs) = headers.get("sec-fetch-site").and_then(|v| v.to_str().ok()) {
        let sfs = sfs.trim().to_ascii_lowercase();
        if sfs != "same-origin" && sfs != "none" {
            return Err("허용되지 않은 교차 출처 요청입니다.");
        }
    }

    let expected_host = headers
        .get("x-forwarded-host")
        .or_else(|| headers.get(header::HOST))
        .and_then(|v| v.to_str().ok())
        .map(|s| s.split(',').next().unwrap_or(s).trim());

    if let Some(origin) = headers.get(header::ORIGIN).and_then(|v| v.to_str().ok()) {
        let Some(origin_host) = extract_host_from_url(origin.trim()) else {
            return Err("유효하지 않은 Origin 헤더입니다.");
        };
        let Some(host) = expected_host else {
            return Err("Host 헤더가 누락되었습니다.");
        };
        if !origin_host.eq_ignore_ascii_case(host) {
            return Err("Origin과 Host가 일치하지 않습니다.");
        }
    } else if let Some(referer) = headers.get(header::REFERER).and_then(|v| v.to_str().ok()) {
        let Some(ref_host) = extract_host_from_url(referer.trim()) else {
            return Err("유효하지 않은 Referer 헤더입니다.");
        };
        let Some(host) = expected_host else {
            return Err("Host 헤더가 누락되었습니다.");
        };
        if !ref_host.eq_ignore_ascii_case(host) {
            return Err("Referer와 Host가 일치하지 않습니다.");
        }
    }

    let has_xrw = headers
        .get("x-requested-with")
        .and_then(|v| v.to_str().ok())
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);
    let is_json = headers
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(|v| v.to_ascii_lowercase().starts_with("application/json"))
        .unwrap_or(false);
    if !has_xrw && !is_json {
        return Err("보안 검증 헤더가 누락되었습니다.");
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::HeaderValue;

    #[test]
    fn test_nickname_validation() {
        assert_eq!(sanitize_and_validate_nickname("  테트리스_왕  ").unwrap(), "테트리스_왕");
        assert_eq!(sanitize_and_validate_nickname("Player 01").unwrap(), "Player 01");
        assert!(sanitize_and_validate_nickname("a").is_err());
        assert!(sanitize_and_validate_nickname("<script>alert(1)</script>").is_err());
        assert!(sanitize_and_validate_nickname("user\r\nname").is_err());
        assert!(sanitize_and_validate_nickname("aaaaaaaaaaaaaaaaa").is_err());
    }

    #[test]
    fn test_session_single_use() {
        let store = SessionStore::new(10, 3600);
        let (tok, seed) = store.create("테트리스왕".to_string());
        assert_eq!(tok.len(), 64);
        assert_ne!(seed, 0);
        let first = store.take(&tok);
        assert!(first.is_some());
        let sess = first.unwrap();
        assert_eq!(sess.seed, seed);
        assert_eq!(sess.nickname, "테트리스왕");
        // Replay must fail
        assert!(store.take(&tok).is_none());
    }

    #[test]
    fn test_same_origin_csrf() {
        let mut bad = HeaderMap::new();
        bad.insert(header::HOST, HeaderValue::from_static("tetris.yhlee.cloud"));
        bad.insert(header::ORIGIN, HeaderValue::from_static("https://evil.example"));
        bad.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&bad).is_err());

        let mut good = HeaderMap::new();
        good.insert(header::HOST, HeaderValue::from_static("tetris.yhlee.cloud"));
        good.insert(header::ORIGIN, HeaderValue::from_static("https://tetris.yhlee.cloud"));
        good.insert("sec-fetch-site", HeaderValue::from_static("same-origin"));
        good.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&good).is_ok());
    }
}
