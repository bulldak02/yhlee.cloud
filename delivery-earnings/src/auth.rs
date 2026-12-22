use argon2::{
    password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString},
    Argon2,
};
use axum::http::{header, HeaderMap};

pub const SESSION_COOKIE_NAME: &str = "de_session";
pub const HOST_SESSION_COOKIE_NAME: &str = "__Host-de_session";
pub const SSO_STATE_COOKIE_NAME: &str = "de_sso_state";
pub const HOST_SSO_STATE_COOKIE_NAME: &str = "__Host-de_sso_state";
pub const SSO_STATE_TTL_SECS: i64 = 600;

pub fn is_https_request(headers: &HeaderMap) -> bool {
    headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .map(|v| v.eq_ignore_ascii_case("https"))
        .unwrap_or(false)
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

pub fn session_ttl_seconds() -> i64 {
    std::env::var("SESSION_TTL_SECONDS")
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(24 * 3600) // 기본 24시간 (1일)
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

pub fn is_valid_email(email: &str) -> bool {
    let trimmed = email.trim();
    if trimmed.len() < 5 || trimmed.len() > 254 {
        return false;
    }
    if trimmed.chars().any(|c| {
        c.is_control()
            || c.is_whitespace()
            || matches!(c, '<' | '>' | '"' | '\'' | '\\' | ';' | ',')
    }) {
        return false;
    }
    let mut parts = trimmed.split('@');
    let (Some(local), Some(domain), None) = (parts.next(), parts.next(), parts.next()) else {
        return false;
    };
    if local.is_empty()
        || local.len() > 64
        || local.starts_with('.')
        || local.ends_with('.')
        || local.contains("..")
        || domain.len() < 3
        || !domain.contains('.')
    {
        return false;
    }
    if domain.starts_with('.') || domain.ends_with('.') || domain.contains("..") {
        return false;
    }
    true
}

pub fn escape_html(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(ch),
        }
    }
    out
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

pub fn verify_same_origin(headers: &HeaderMap, require_ajax_or_json: bool) -> Result<(), &'static str> {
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

    if require_ajax_or_json {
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
            return Err("CSRF 검증 헤더가 누락되었습니다.");
        }
    }

    Ok(())
}

pub fn verify_password(password: &str, hash: &str) -> bool {
    let parsed = match PasswordHash::new(hash) {
        Ok(p) => p,
        Err(_) => return false,
    };
    Argon2::default()
        .verify_password(password.as_bytes(), &parsed)
        .is_ok()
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
            let token = val.trim();
            if token.len() == 64 && token.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Some(token.to_string());
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::HeaderValue;

    #[test]
    fn test_is_valid_email_rejects_injection_and_html() {
        assert!(is_valid_email("rider@yhlee.cloud"));
        assert!(!is_valid_email("a@b.com\r\n.\r\nMAIL FROM:<x@y.com>"));
        assert!(!is_valid_email("user<script>@yhlee.cloud"));
        assert!(!is_valid_email("no-domain@localhost"));
        assert!(!is_valid_email("bad..dot@example.com"));
        assert!(!is_valid_email("a@b@c.com"));
    }

    #[test]
    fn test_escape_html() {
        assert_eq!(
            escape_html("<img src=x onerror=\"alert('1')\">"),
            "&lt;img src=x onerror=&quot;alert(&#39;1&#39;)&quot;&gt;"
        );
    }

    #[test]
    fn test_verify_same_origin_csrf() {
        let mut h = HeaderMap::new();
        h.insert(header::HOST, HeaderValue::from_static("delivery.yhlee.cloud"));
        h.insert(header::ORIGIN, HeaderValue::from_static("https://evil.example"));
        h.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&h, true).is_err());

        let mut h_ok = HeaderMap::new();
        h_ok.insert(header::HOST, HeaderValue::from_static("delivery.yhlee.cloud"));
        h_ok.insert(header::ORIGIN, HeaderValue::from_static("https://delivery.yhlee.cloud"));
        h_ok.insert("sec-fetch-site", HeaderValue::from_static("same-origin"));
        h_ok.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&h_ok, true).is_ok());

        // Android OkHttp JSON login/logout (no Origin, no Sec-Fetch-Site)
        let mut h_android = HeaderMap::new();
        h_android.insert(header::HOST, HeaderValue::from_static("delivery.yhlee.cloud"));
        h_android.insert(header::CONTENT_TYPE, HeaderValue::from_static("application/json; charset=utf-8"));
        assert!(verify_same_origin(&h_android, true).is_ok());

        // Cross-site subdomain blocked
        let mut h_sub = HeaderMap::new();
        h_sub.insert(header::HOST, HeaderValue::from_static("delivery.yhlee.cloud"));
        h_sub.insert(header::ORIGIN, HeaderValue::from_static("https://mail.yhlee.cloud"));
        h_sub.insert("sec-fetch-site", HeaderValue::from_static("same-site"));
        h_sub.insert("x-requested-with", HeaderValue::from_static("fetch"));
        assert!(verify_same_origin(&h_sub, true).is_err());
    }
}
