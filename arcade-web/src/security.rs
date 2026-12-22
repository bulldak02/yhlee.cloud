use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use argon2::{
    password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString},
    Argon2,
};
use axum::http::{header, HeaderMap};

pub const SESSION_COOKIE_NAME: &str = "arcade_session";
pub const HOST_SESSION_COOKIE_NAME: &str = "__Host-arcade_session";
pub const SESSION_TTL_SECS: i64 = 12 * 3600; // 12 hours
pub const SSO_STATE_COOKIE_NAME: &str = "arcade_sso_state";
pub const HOST_SSO_STATE_COOKIE_NAME: &str = "__Host-arcade_sso_state";
pub const SSO_STATE_TTL_SECS: i64 = 600;

pub fn constant_time_eq(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn is_https_request(headers: &HeaderMap) -> bool {
    headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .map(|v| v.eq_ignore_ascii_case("https"))
        .unwrap_or(false)
}

pub fn extract_sso_state_cookie(headers: &HeaderMap) -> Option<String> {
    let expected_name = if is_https_request(headers) {
        HOST_SSO_STATE_COOKIE_NAME
    } else {
        SSO_STATE_COOKIE_NAME
    };
    let cookie_header = headers.get(header::COOKIE)?.to_str().ok()?;
    for part in cookie_header.split(';') {
        let trimmed = part.trim();
        if let Some(val) = trimmed.strip_prefix(&format!("{}=", expected_name)) {
            let tok = val.trim();
            if tok.len() == 64 && tok.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Some(tok.to_string());
            }
        }
    }
    None
}

pub fn sso_state_cookie_header(
    headers: &HeaderMap,
    val: &str,
    max_age: i64,
) -> (header::HeaderName, String) {
    if is_https_request(headers) {
        (
            header::SET_COOKIE,
            format!(
                "{}={}; HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age={}",
                HOST_SSO_STATE_COOKIE_NAME, val, max_age
            ),
        )
    } else {
        (
            header::SET_COOKIE,
            format!(
                "{}={}; HttpOnly; SameSite=Lax; Path=/; Max-Age={}",
                SSO_STATE_COOKIE_NAME, val, max_age
            ),
        )
    }
}

pub fn percent_encode_query(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 2);
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

pub fn generate_token() -> String {
    let mut bytes = [0u8; 32];
    getrandom::getrandom(&mut bytes).expect("OS CSPRNG unavailable");
    let mut out = String::with_capacity(64);
    for b in bytes {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

pub fn hash_password(password: &str) -> Result<String, String> {
    let mut salt_bytes = [0u8; 16];
    getrandom::getrandom(&mut salt_bytes).map_err(|e| format!("CSPRNG 오류: {}", e))?;
    let salt = SaltString::encode_b64(&salt_bytes)
        .map_err(|e| format!("Salt 생성 오류: {}", e))?;
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|h| h.to_string())
        .map_err(|e| format!("비밀번호 해시 오류: {}", e))
}

pub fn verify_password(password: &str, hash: &str) -> bool {
    let Ok(parsed) = PasswordHash::new(hash) else {
        return false;
    };
    Argon2::default()
        .verify_password(password.as_bytes(), &parsed)
        .is_ok()
}

pub fn validate_username(raw: &str) -> Result<String, &'static str> {
    let u = raw.trim().to_ascii_lowercase();
    if u.len() < 3
        || u.len() > 24
        || !u
            .chars()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '_' || c == '-')
    {
        return Err("아이디는 영문 소문자, 숫자, _, - 로 3~24자여야 합니다.");
    }
    Ok(u)
}

pub fn validate_password_policy(password: &str) -> Result<(), &'static str> {
    if password.len() < 8 || password.len() > 128 {
        return Err("비밀번호는 8~128자여야 합니다.");
    }
    let has_alpha = password.chars().any(|c| c.is_ascii_alphabetic());
    let has_digit = password.chars().any(|c| c.is_ascii_digit());
    if !has_alpha || !has_digit {
        return Err("비밀번호에는 영문과 숫자를 모두 포함해야 합니다.");
    }
    Ok(())
}

pub fn extract_session_token(headers: &HeaderMap) -> Option<String> {
    let expected_name = if is_https_request(headers) {
        HOST_SESSION_COOKIE_NAME
    } else {
        SESSION_COOKIE_NAME
    };
    let cookie_header = headers.get(header::COOKIE)?.to_str().ok()?;
    for part in cookie_header.split(';') {
        let trimmed = part.trim();
        if let Some(val) = trimmed.strip_prefix(&format!("{}=", expected_name)) {
            let tok = val.trim();
            if tok.len() == 64 && tok.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Some(tok.to_string());
            }
        }
    }
    None
}

pub fn session_cookie_header(
    headers: &HeaderMap,
    token: &str,
    max_age: i64,
) -> (header::HeaderName, String) {
    if is_https_request(headers) {
        (
            header::SET_COOKIE,
            format!(
                "{}={}; HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age={}",
                HOST_SESSION_COOKIE_NAME, token, max_age
            ),
        )
    } else {
        (
            header::SET_COOKIE,
            format!(
                "{}={}; HttpOnly; SameSite=Lax; Path=/; Max-Age={}",
                SESSION_COOKIE_NAME, token, max_age
            ),
        )
    }
}

/// Strictly confines a relative path inside `root`, blocking `..`, symlinks escaping root, and control chars.
pub fn safe_resolve_under(root: &Path, rel: &str) -> Option<PathBuf> {
    if rel.is_empty() || rel.contains('\0') || rel.starts_with('/') || rel.contains('\\') {
        return None;
    }
    let mut joined = PathBuf::from(root);
    for comp in Path::new(rel).components() {
        match comp {
            std::path::Component::Normal(seg) => joined.push(seg),
            _ => return None,
        }
    }
    let canon_root = std::fs::canonicalize(root).ok()?;
    let canon_target = std::fs::canonicalize(&joined).ok()?;
    if canon_target.starts_with(&canon_root) && canon_target.is_file() {
        Some(canon_target)
    } else {
        None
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
        return Err("CSRF 보안 헤더가 누락되었습니다.");
    }
    Ok(())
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

    pub fn is_limited(&self, key: &str, max_requests: usize) -> bool {
        let now = Instant::now();
        let mut buckets = self.buckets.lock().expect("rate limiter lock poisoned");
        let Some(queue) = buckets.get_mut(key) else {
            return false;
        };
        while let Some(&front) = queue.front() {
            if now.duration_since(front) > self.window {
                queue.pop_front();
            } else {
                break;
            }
        }
        let limited = queue.len() >= max_requests;
        if queue.is_empty() {
            buckets.remove(key);
        }
        limited
    }

    pub fn record(&self, key: &str) {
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
        queue.push_back(now);
    }

    pub fn reset(&self, key: &str) {
        let mut buckets = self.buckets.lock().expect("rate limiter lock poisoned");
        buckets.remove(key);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::HeaderValue;

    #[test]
    fn test_password_hash_and_policy() {
        assert!(validate_password_policy("short1").is_err());
        assert!(validate_password_policy("onlyletters").is_err());
        assert!(validate_password_policy("Arcade26").is_ok());
        assert!(validate_password_policy("ArcadePass2026!").is_ok());
        let h = hash_password("ArcadePass2026!").unwrap();
        assert!(verify_password("ArcadePass2026!", &h));
        assert!(!verify_password("WrongPass2026!", &h));
    }

    #[test]
    fn test_path_traversal_blocked() {
        let tmp = std::env::temp_dir();
        assert!(safe_resolve_under(&tmp, "../etc/passwd").is_none());
        assert!(safe_resolve_under(&tmp, "/etc/passwd").is_none());
        assert!(safe_resolve_under(&tmp, "a\\..\\b").is_none());
    }

    #[test]
    fn test_csrf_verification() {
        let mut bad = HeaderMap::new();
        bad.insert(header::HOST, HeaderValue::from_static("arcade.yhlee.cloud"));
        bad.insert(header::ORIGIN, HeaderValue::from_static("https://evil.example"));
        bad.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&bad).is_err());

        let mut ok = HeaderMap::new();
        ok.insert(header::HOST, HeaderValue::from_static("arcade.yhlee.cloud"));
        ok.insert(header::ORIGIN, HeaderValue::from_static("https://arcade.yhlee.cloud"));
        ok.insert("sec-fetch-site", HeaderValue::from_static("same-origin"));
        ok.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&ok).is_ok());
    }
}
