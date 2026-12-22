use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::http::{header, HeaderMap, HeaderValue};
use url::Url;

pub const SESSION_TTL_SECS: i64 = 7 * 24 * 3600;
pub const SSO_STATE_TTL_SECS: i64 = 300;

pub fn generate_token() -> String {
    let mut buf = [0u8; 32];
    getrandom::getrandom(&mut buf).expect("OS CSPRNG unavailable");
    let mut out = String::with_capacity(64);
    for b in buf {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

/// Generate a human-friendly 6-character uppercase room code (excluding ambiguous 0/O/1/I).
pub fn generate_room_code() -> String {
    const ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut buf = [0u8; 6];
    getrandom::getrandom(&mut buf).expect("OS CSPRNG unavailable");
    buf.iter()
        .map(|&b| ALPHABET[(b as usize) % ALPHABET.len()] as char)
        .collect()
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn sanitize_nickname(raw: &str) -> Result<String, &'static str> {
    if raw.chars().any(|c| c.is_control()) {
        return Err("닉네임에 제어 문자를 사용할 수 없습니다.");
    }
    let cleaned: String = raw
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    let len = cleaned.chars().count();
    if !(2..=16).contains(&len) {
        return Err("닉네임은 2~16자여야 합니다.");
    }
    if cleaned
        .chars()
        .any(|c| matches!(c, '<' | '>' | '"' | '\'' | '&' | '\\' | '/'))
    {
        return Err("닉네임에 특수 기호(< > \" ' & / \\)는 사용할 수 없습니다.");
    }
    Ok(cleaned)
}

pub fn is_valid_room_code(code: &str) -> bool {
    code.len() == 6 && code.bytes().all(|b| b.is_ascii_uppercase() || b.is_ascii_digit())
}

pub fn is_https_request(headers: &HeaderMap) -> bool {
    headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.eq_ignore_ascii_case("https"))
        .unwrap_or(false)
}

pub fn extract_cookie(headers: &HeaderMap, names: &[&str]) -> Option<String> {
    let cookie_header = headers.get(header::COOKIE)?.to_str().ok()?;
    for part in cookie_header.split(';') {
        let part = part.trim();
        if let Some((k, v)) = part.split_once('=') {
            let k = k.trim();
            if names.contains(&k) {
                let val = v.trim();
                if !val.is_empty() {
                    return Some(val.to_string());
                }
            }
        }
    }
    None
}

pub fn extract_session_token(headers: &HeaderMap) -> Option<String> {
    let name = if is_https_request(headers) {
        "__Host-omok_session"
    } else {
        "omok_session_dev"
    };
    let tok = extract_cookie(headers, &[name])?;
    if tok.len() == 64 && tok.bytes().all(|b| b.is_ascii_hexdigit()) {
        Some(tok)
    } else {
        None
    }
}

pub fn extract_sso_state_cookie(headers: &HeaderMap) -> Option<String> {
    let name = if is_https_request(headers) {
        "__Host-omok_sso_state"
    } else {
        "omok_sso_state_dev"
    };
    extract_cookie(headers, &[name])
}

pub fn build_cookie(
    headers: &HeaderMap,
    https_name: &str,
    dev_name: &str,
    value: &str,
    max_age: i64,
    same_site: &str,
) -> (header::HeaderName, HeaderValue) {
    let https = is_https_request(headers);
    let name = if https { https_name } else { dev_name };
    let secure_part = if https { "; Secure" } else { "" };
    let val = format!(
        "{}={}; Path=/; HttpOnly{}; SameSite={}; Max-Age={}",
        name, value, secure_part, same_site, max_age
    );
    (
        header::SET_COOKIE,
        HeaderValue::from_str(&val).expect("valid cookie"),
    )
}

pub fn session_cookie_header(
    headers: &HeaderMap,
    token: &str,
    max_age: i64,
) -> (header::HeaderName, HeaderValue) {
    build_cookie(
        headers,
        "__Host-omok_session",
        "omok_session_dev",
        token,
        max_age,
        "Lax",
    )
}

pub fn sso_state_cookie_header(
    headers: &HeaderMap,
    value: &str,
    max_age: i64,
) -> (header::HeaderName, HeaderValue) {
    build_cookie(
        headers,
        "__Host-omok_sso_state",
        "omok_sso_state_dev",
        value,
        max_age,
        "Lax",
    )
}

pub fn verify_same_origin(headers: &HeaderMap, require_xrw: bool) -> Result<(), &'static str> {
    if let Some(sfs) = headers.get("sec-fetch-site").and_then(|v| v.to_str().ok()) {
        if !matches!(sfs, "same-origin" | "none") {
            return Err("허용되지 않은 교차 사이트 요청입니다.");
        }
    }
    let host = headers
        .get(header::HOST)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().to_ascii_lowercase());

    if let Some(origin) = headers.get(header::ORIGIN).and_then(|v| v.to_str().ok()) {
        if let Ok(parsed) = Url::parse(origin) {
            let origin_host = match (parsed.host_str(), parsed.port()) {
                (Some(h), Some(p)) => format!("{}:{}", h.to_ascii_lowercase(), p),
                (Some(h), None) => h.to_ascii_lowercase(),
                _ => String::new(),
            };
            if let Some(ref expected) = host {
                if &origin_host != expected {
                    return Err("Origin 헤더가 서버 호스트와 일치하지 않습니다.");
                }
            }
        } else {
            return Err("유효하지 않은 Origin 헤더입니다.");
        }
    } else if !require_xrw {
        // WebSocket upgrade MUST include a valid same-origin Origin header (CSWSH protection)
        return Err("WebSocket Origin 헤더가 누락되었습니다.");
    }

    if require_xrw {
        let xrw = headers
            .get("x-requested-with")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("");
        if !xrw.eq_ignore_ascii_case("fetch") {
            return Err("필수 보안 헤더(X-Requested-With)가 누락되었습니다.");
        }
    }
    Ok(())
}

#[derive(Clone)]
pub struct RateLimiter {
    window: Duration,
    buckets: Arc<Mutex<HashMap<String, VecDeque<Instant>>>>,
}

impl RateLimiter {
    pub fn new(window_secs: u64) -> Self {
        Self {
            window: Duration::from_secs(window_secs),
            buckets: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    pub fn check_and_record(&self, key: &str, max_attempts: usize) -> bool {
        let mut map = self.buckets.lock().expect("limiter lock");
        let now = Instant::now();
        if map.len() > 2048 {
            map.retain(|_, q| {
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
        let q = map.entry(key.to_string()).or_default();
        while let Some(&front) = q.front() {
            if now.duration_since(front) > self.window {
                q.pop_front();
            } else {
                break;
            }
        }
        if q.len() >= max_attempts {
            return false;
        }
        q.push_back(now);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_nickname_validation() {
        assert_eq!(sanitize_nickname("  이영희 ").unwrap(), "이영희");
        assert!(sanitize_nickname("<script>").is_err());
        assert!(sanitize_nickname("a\r\nb").is_err());
        assert!(sanitize_nickname("x").is_err());
    }

    #[test]
    fn test_https_strict_host_cookies() {
        let tok = "b".repeat(64);
        let mut h = HeaderMap::new();
        h.insert("x-forwarded-proto", HeaderValue::from_static("https"));
        h.insert(
            header::COOKIE,
            HeaderValue::from_str(&format!("omok_session_dev={}", tok)).unwrap(),
        );
        assert!(extract_session_token(&h).is_none());

        h.insert(
            header::COOKIE,
            HeaderValue::from_str(&format!("__Host-omok_session={}", tok)).unwrap(),
        );
        assert_eq!(extract_session_token(&h), Some(tok));
    }
}
