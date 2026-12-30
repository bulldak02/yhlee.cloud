use std::collections::{HashMap, VecDeque};
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::http::{header, HeaderMap, HeaderValue};
use pwhash::sha512_crypt;
use url::Url;

pub const SESSION_TTL_SECS: i64 = 7 * 24 * 3600; // 7 days
pub const AUTH_CODE_TTL_SECS: i64 = 60; // 60 seconds one-time code

pub struct SsoClient {
    pub id: &'static str,
    pub label: &'static str,
    pub redirect_uri: &'static str,
}

/// Strictly hardcoded whitelist of allowed SSO clients & exact redirect URIs (zero Open Redirect).
pub const ALLOWED_CLIENTS: &[SsoClient] = &[
    SsoClient {
        id: "omok",
        label: "한글 오목 (omok.yhlee.cloud)",
        redirect_uri: "https://omok.yhlee.cloud/api/auth/sso/callback",
    },
    SsoClient {
        id: "arcade",
        label: "한글 오락실 런처 (arcade.yhlee.cloud)",
        redirect_uri: "https://arcade.yhlee.cloud/api/auth/sso/callback",
    },
    SsoClient {
        id: "delivery",
        label: "배달대행 수입분석 (delivery.yhlee.cloud)",
        redirect_uri: "https://delivery.yhlee.cloud/api/auth/sso/callback",
    },
    SsoClient {
        id: "tube",
        label: "YhTube 앱 다운로드 (tube.yhlee.cloud)",
        redirect_uri: "https://tube.yhlee.cloud/api/auth/sso/callback",
    },
];

pub fn lookup_client(client_id: &str, redirect_uri: &str) -> Option<&'static SsoClient> {
    ALLOWED_CLIENTS
        .iter()
        .find(|c| c.id == client_id && c.redirect_uri == redirect_uri)
}

/// Generate a 256-bit cryptographically secure lowercase hex token using OS CSPRNG.
pub fn generate_token() -> String {
    let mut buf = [0u8; 32];
    getrandom::getrandom(&mut buf).expect("OS CSPRNG unavailable");
    let mut out = String::with_capacity(64);
    for b in buf {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

/// Constant-time byte comparison to prevent timing side-channels.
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

/// Pure-Rust FIPS 180-4 SHA-256 hex digest (zero external crates).
pub fn sha256_hex(data: &[u8]) -> String {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ];
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];
    let bit_len = (data.len() as u64) * 8;
    let mut padded = data.to_vec();
    padded.push(0x80);
    while (padded.len() % 64) != 56 {
        padded.push(0);
    }
    padded.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in padded.chunks_exact(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = hh.wrapping_add(s1).wrapping_add(ch).wrapping_add(K[i]).wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);

            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }

    let mut out = String::with_capacity(64);
    for word in h {
        out.push_str(&format!("{:08x}", word));
    }
    out
}

/// Returns a SHA-256 fingerprint of a user's current password hash in `/var/mail/dovecot-users`.
/// Returns `None` if the user was deleted (immediately invalidating SSO sessions).
pub fn get_dovecot_user_cred_fingerprint(users_path: &Path, username: &str) -> Option<String> {
    let uname = username.trim().to_ascii_lowercase();
    if !is_valid_username(&uname) {
        return None;
    }
    let file = File::open(users_path).ok()?;
    let reader = BufReader::new(file);
    for line in reader.lines().map_while(Result::ok) {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let mut parts = trimmed.split(':');
        let Some(entry_user) = parts.next() else {
            continue;
        };
        let Some(raw_hash) = parts.next() else {
            continue;
        };
        if entry_user.eq_ignore_ascii_case(&uname) {
            if raw_hash.is_empty() {
                return None;
            }
            return Some(sha256_hex(raw_hash.as_bytes()));
        }
    }
    None
}

pub fn is_valid_username(raw: &str) -> bool {
    let u = raw.trim();
    if u.len() < 2 || u.len() > 32 {
        return false;
    }
    u.bytes()
        .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'.' | b'_' | b'-'))
}

pub fn is_valid_state(state: &str) -> bool {
    let len = state.len();
    (16..=128).contains(&len)
        && state
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
}

/// Verify credentials against Dovecot passwd-file (`/var/mail/dovecot-users`).
/// Supports `{SHA512-CRYPT}$6$...` hashes used by `webmail` / `dovecot`.
pub fn verify_dovecot_credentials(
    users_path: &Path,
    username_input: &str,
    password: &str,
    mail_domain: &str,
) -> Option<String> {
    if password.is_empty() || password.len() > 256 {
        return None;
    }
    let mut uname = username_input.trim().to_ascii_lowercase();
    let suffix = format!("@{}", mail_domain.to_ascii_lowercase());
    if let Some(stripped) = uname.strip_suffix(&suffix) {
        uname = stripped.to_string();
    }
    if !is_valid_username(&uname) {
        return None;
    }

    let file = File::open(users_path).ok()?;
    let reader = BufReader::new(file);

    for line in reader.lines().map_while(Result::ok) {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let mut parts = trimmed.split(':');
        let Some(entry_user) = parts.next() else {
            continue;
        };
        let Some(raw_hash) = parts.next() else {
            continue;
        };
        if entry_user.eq_ignore_ascii_case(&uname) {
            let hash = raw_hash
                .strip_prefix("{SHA512-CRYPT}")
                .or_else(|| raw_hash.strip_prefix("{sha512-crypt}"))
                .unwrap_or(raw_hash);
            if hash.starts_with("$6$") && sha512_crypt::verify(password, hash) {
                return Some(entry_user.to_ascii_lowercase());
            }
            return None;
        }
    }
    None
}

/// Validate safe internal `next` return URL (only `/sso/authorize?...` or `/`).
pub fn sanitize_next_path(raw: Option<&str>) -> String {
    let Some(s) = raw else {
        return "/".to_string();
    };
    let s = s.trim();
    if s.is_empty() || !s.starts_with('/') || s.starts_with("//") || s.contains('\\') {
        return "/".to_string();
    }
    if s.chars().any(|c| c.is_control()) {
        return "/".to_string();
    }
    if s == "/" || s == "/monitor" || s == "/monitor/" || s.starts_with("/sso/authorize?") {
        s.to_string()
    } else {
        "/".to_string()
    }
}

pub fn is_https_request(headers: &HeaderMap) -> bool {
    headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.eq_ignore_ascii_case("https"))
        .unwrap_or(false)
}

pub fn cookie_name(headers: &HeaderMap) -> &'static str {
    if is_https_request(headers) {
        "__Host-yhlee_sso"
    } else {
        "yhlee_sso_dev"
    }
}

pub fn extract_session_token(headers: &HeaderMap) -> Option<String> {
    let expected_name = cookie_name(headers);
    let cookie_header = headers.get(header::COOKIE)?.to_str().ok()?;
    for part in cookie_header.split(';') {
        let part = part.trim();
        if let Some((k, v)) = part.split_once('=') {
            let k = k.trim();
            if k == expected_name {
                let tok = v.trim();
                if tok.len() == 64 && tok.bytes().all(|b| b.is_ascii_hexdigit()) {
                    return Some(tok.to_string());
                }
            }
        }
    }
    None
}

pub fn session_cookie_header(
    headers: &HeaderMap,
    token: &str,
    max_age: i64,
) -> (header::HeaderName, HeaderValue) {
    let name = cookie_name(headers);
    let secure_part = if is_https_request(headers) {
        "; Secure"
    } else {
        ""
    };
    // SameSite=Lax is required so top-level GET redirects from omok.yhlee.cloud -> auth.yhlee.cloud/sso/authorize attach the SSO cookie
    let val = format!(
        "{}={}; Path=/; HttpOnly{}; SameSite=Lax; Max-Age={}",
        name, token, secure_part, max_age
    );
    (
        header::SET_COOKIE,
        HeaderValue::from_str(&val).expect("valid cookie header"),
    )
}

pub fn verify_same_origin(headers: &HeaderMap) -> Result<(), &'static str> {
    if let Some(sfs) = headers.get("sec-fetch-site").and_then(|v| v.to_str().ok()) {
        if !matches!(sfs, "same-origin" | "same-site" | "none") {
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
    }

    let xrw = headers
        .get("x-requested-with")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    if !xrw.eq_ignore_ascii_case("fetch") {
        return Err("필수 보안 헤더(X-Requested-With)가 누락되었습니다.");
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

    pub fn is_limited(&self, key: &str, max_attempts: usize) -> bool {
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
        q.len() >= max_attempts
    }

    pub fn record(&self, key: &str) {
        let mut map = self.buckets.lock().expect("limiter lock");
        map.entry(key.to_string())
            .or_default()
            .push_back(Instant::now());
    }

    pub fn reset(&self, key: &str) {
        let mut map = self.buckets.lock().expect("limiter lock");
        map.remove(key);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn test_whitelist_blocks_open_redirect() {
        assert!(lookup_client("omok", "https://omok.yhlee.cloud/api/auth/sso/callback").is_some());
        assert!(lookup_client("tube", "https://tube.yhlee.cloud/api/auth/sso/callback").is_some());
        assert!(lookup_client("omok", "https://evil.example.com/callback").is_none());
        assert!(lookup_client("tube", "https://evil.example.com/callback").is_none());
        assert!(lookup_client("unknown", "https://omok.yhlee.cloud/api/auth/sso/callback").is_none());
    }

    #[test]
    fn test_sanitize_next_path() {
        assert_eq!(sanitize_next_path(Some("/sso/authorize?client=omok")), "/sso/authorize?client=omok");
        assert_eq!(sanitize_next_path(Some("https://evil.com")), "/");
        assert_eq!(sanitize_next_path(Some("//evil.com/sso/authorize?x=1")), "/");
        assert_eq!(sanitize_next_path(Some("/sso/authorize?a=1\r\nSet-Cookie:x=1")), "/");
    }

    #[test]
    fn test_dovecot_sha512_crypt_verify() {
        let hash = sha512_crypt::hash("TestPass!2026").unwrap();
        let tmp = std::env::temp_dir().join(format!("dovecot_test_{}.txt", generate_token()));
        {
            let mut f = File::create(&tmp).unwrap();
            writeln!(f, "yhlee:{{SHA512-CRYPT}}{}:1000:1000::/var/mail/homes/yhlee::", hash).unwrap();
        }
        assert_eq!(
            verify_dovecot_credentials(&tmp, "yhlee", "TestPass!2026", "yhlee.cloud"),
            Some("yhlee".to_string())
        );
        assert_eq!(
            verify_dovecot_credentials(&tmp, "yhlee@yhlee.cloud", "TestPass!2026", "yhlee.cloud"),
            Some("yhlee".to_string())
        );
        assert_eq!(
            verify_dovecot_credentials(&tmp, "yhlee", "WrongPassword", "yhlee.cloud"),
            None
        );
        let fp1 = get_dovecot_user_cred_fingerprint(&tmp, "yhlee");
        assert!(fp1.is_some());
        assert!(get_dovecot_user_cred_fingerprint(&tmp, "deleted_user").is_none());
        let _ = std::fs::remove_file(&tmp);
    }

    #[test]
    fn test_sha256_and_https_strict_host_cookie() {
        assert_eq!(
            sha256_hex(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        let tok = "a".repeat(64);
        let mut https_hdrs = HeaderMap::new();
        https_hdrs.insert("x-forwarded-proto", HeaderValue::from_static("https"));
        https_hdrs.insert(
            header::COOKIE,
            HeaderValue::from_str(&format!("yhlee_sso_dev={}", tok)).unwrap(),
        );
        // Must reject non-__Host- dev cookie on HTTPS
        assert!(extract_session_token(&https_hdrs).is_none());

        https_hdrs.insert(
            header::COOKIE,
            HeaderValue::from_str(&format!("__Host-yhlee_sso={}", tok)).unwrap(),
        );
        assert_eq!(extract_session_token(&https_hdrs), Some(tok));
    }
}
