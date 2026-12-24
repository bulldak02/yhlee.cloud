use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;

fn sanitize_header_value(raw: &str) -> String {
    raw.chars()
        .filter(|c| !c.is_control() && *c != '\r' && *c != '\n')
        .collect()
}

fn base64_encode(bytes: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(((bytes.len() + 2) / 3) * 4);
    for chunk in bytes.chunks(3) {
        let b0 = chunk[0] as u32;
        let b1 = if chunk.len() > 1 { chunk[1] as u32 } else { 0 };
        let b2 = if chunk.len() > 2 { chunk[2] as u32 } else { 0 };
        let n = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push(if chunk.len() > 1 {
            TABLE[((n >> 6) & 0x3f) as usize] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            TABLE[(n & 0x3f) as usize] as char
        } else {
            '='
        });
    }
    out
}

fn rfc2047_utf8(raw: &str) -> String {
    let clean = sanitize_header_value(raw);
    format!("=?UTF-8?B?{}?=", base64_encode(clean.as_bytes()))
}

fn smtp_dot_stuff(body: &str) -> String {
    let normalized = body.replace("\r\n", "\n").replace('\r', "\n");
    let mut out = String::with_capacity(normalized.len() + 32);
    for line in normalized.split('\n') {
        if line.starts_with('.') {
            out.push('.');
        }
        out.push_str(line);
        out.push_str("\r\n");
    }
    out
}

/// Format current KST (UTC+9) timestamp as YYYY-MM-DD HH:MM:SS without external date crates.
fn format_kst_datetime(unix_secs: u64) -> String {
    let kst_secs = unix_secs + 9 * 3600;
    let days = (kst_secs / 86400) as i64;
    let rem = kst_secs % 86400;
    let hour = rem / 3600;
    let min = (rem % 3600) / 60;
    let sec = rem % 60;

    // Howard Hinnant's civil_from_days algorithm (days since 1970-01-01)
    let z = days + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = (z - era * 146097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!(
        "{:04}-{:02}-{:02} {:02}:{:02}:{:02} (KST)",
        year, m, d, hour, min, sec
    )
}

fn format_rfc2822_kst(unix_secs: u64) -> String {
    const WDAYS: [&str; 7] = ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"];
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    let kst_secs = unix_secs + 9 * 3600;
    let days = (kst_secs / 86400) as i64;
    let wday = WDAYS[(days.rem_euclid(7)) as usize];
    let rem = kst_secs % 86400;
    let hour = rem / 3600;
    let min = (rem % 3600) / 60;
    let sec = rem % 60;

    let z = days + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = (z - era * 146097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };
    let mon = MONTHS[(m - 1) as usize];

    format!(
        "{}, {:02} {} {:04} {:02}:{:02}:{:02} +0900",
        wday, d, mon, year, hour, min, sec
    )
}

fn random_hex(len_bytes: usize) -> String {
    let mut buf = vec![0u8; len_bytes];
    let _ = getrandom::getrandom(&mut buf);
    let mut out = String::with_capacity(len_bytes * 2);
    for b in buf {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

pub async fn send_signup_notification(
    username: &str,
    full_name: &str,
    phone: &str,
    privacy_agreed_at: &str,
    client_ip: &str,
) -> Result<(), String> {
    tokio::time::timeout(
        Duration::from_secs(5),
        send_signup_notification_inner(username, full_name, phone, privacy_agreed_at, client_ip),
    )
    .await
    .map_err(|_| "SMTP 전송 시간 초과(5s)".to_string())?
}

async fn send_signup_notification_inner(
    username: &str,
    full_name: &str,
    phone: &str,
    privacy_agreed_at: &str,
    client_ip: &str,
) -> Result<(), String> {
    let smtp_host = std::env::var("SMTP_HOST").unwrap_or_else(|_| "sendmail".to_string());
    let smtp_port: u16 = std::env::var("SMTP_PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(25);
    let admin_email = sanitize_header_value(
        &std::env::var("ADMIN_NOTIFY_EMAIL").unwrap_or_else(|_| "yhlee@yhlee.cloud".to_string()),
    );
    let base_url = sanitize_header_value(
        &std::env::var("PUBLIC_BASE_URL")
            .unwrap_or_else(|_| "https://arcade.yhlee.cloud".to_string()),
    );

    let safe_user = sanitize_header_value(username);
    let safe_name = sanitize_header_value(if full_name.is_empty() { "미입력" } else { full_name });
    let safe_phone = sanitize_header_value(if phone.is_empty() { "미입력" } else { phone });
    let safe_agreed = sanitize_header_value(privacy_agreed_at);
    let safe_ip = sanitize_header_value(client_ip);
    let now_secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let kst_now = format_kst_datetime(now_secs);
    let rfc_date = format_rfc2822_kst(now_secs);
    let msg_id = format!("<arcade-signup-{}-{}@yhlee.cloud>", now_secs, random_hex(6));

    let subject_plain = format!("[오락실 가입신청] '{}' ({}) 승인 대기", safe_user, safe_name);
    let body = format!(
        "한글 오락실(arcade.yhlee.cloud)에 새로운 회원가입 신청이 접수되었습니다.\n\n\
         - 신청 서비스: 한글 오락실 런처\n\
         - 신청 아이디: {}\n\
         - 신청자 이름: {}\n\
         - 전화번호: {}\n\
         - 개인정보 동의: 동의함 ({})\n\
         - 신청 시각: {}\n\
         - 신청 IP: {}\n\n\
         관리자 페이지에서 승인 또는 거절할 수 있습니다:\n\
         {}\n",
        safe_user, safe_name, safe_phone, safe_agreed, kst_now, safe_ip, base_url
    );
    let stuffed_body = smtp_dot_stuff(&body);

    let addr = format!("{}:{}", smtp_host, smtp_port);
    let stream = TcpStream::connect(&addr)
        .await
        .map_err(|e| format!("SMTP 연결 실패 ({}): {}", addr, e))?;

    let (reader, mut writer) = stream.into_split();
    let mut lines = BufReader::new(reader).lines();

    expect_code(&mut lines, "220").await?;
    send_cmd(&mut writer, "EHLO arcade-web.mailnet\r\n").await?;
    expect_code(&mut lines, "250").await?;
    send_cmd(&mut writer, "MAIL FROM:<noreply@yhlee.cloud>\r\n").await?;
    expect_code(&mut lines, "250").await?;
    send_cmd(&mut writer, &format!("RCPT TO:<{}>\r\n", admin_email)).await?;
    expect_code(&mut lines, "250").await?;
    send_cmd(&mut writer, "DATA\r\n").await?;
    expect_code(&mut lines, "354").await?;

    let msg = format!(
        "From: {} <noreply@yhlee.cloud>\r\n\
         To: <{}>\r\n\
         Subject: {}\r\n\
         Date: {}\r\n\
         Message-ID: {}\r\n\
         MIME-Version: 1.0\r\n\
         Content-Type: text/plain; charset=UTF-8\r\n\
         Content-Transfer-Encoding: 8bit\r\n\r\n\
         {}.\r\n",
        rfc2047_utf8("yhlee.cloud 오락실 알림"),
        admin_email,
        rfc2047_utf8(&subject_plain),
        rfc_date,
        msg_id,
        stuffed_body
    );
    send_cmd(&mut writer, &msg).await?;
    expect_code(&mut lines, "250").await?;
    let _ = send_cmd(&mut writer, "QUIT\r\n").await;

    Ok(())
}

async fn send_cmd(
    writer: &mut tokio::net::tcp::OwnedWriteHalf,
    cmd: &str,
) -> Result<(), String> {
    writer
        .write_all(cmd.as_bytes())
        .await
        .map_err(|e| format!("SMTP 전송 오류: {}", e))
}

async fn expect_code(
    lines: &mut tokio::io::Lines<BufReader<tokio::net::tcp::OwnedReadHalf>>,
    expected: &str,
) -> Result<(), String> {
    while let Some(line) = lines
        .next_line()
        .await
        .map_err(|e| format!("SMTP 응답 읽기 오류: {}", e))?
    {
        if line.len() >= 3 && line.starts_with(expected) {
            if line.as_bytes().get(3) == Some(&b'-') {
                continue;
            }
            return Ok(());
        }
        if line.len() >= 4 && line.as_bytes()[3] == b' ' {
            return Err(format!("SMTP 오류 응답: {} (기대: {})", line, expected));
        }
    }
    Err("SMTP 연결이 예기치 않게 종료되었습니다.".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_base64_and_rfc2047() {
        assert_eq!(base64_encode(b""), "");
        assert_eq!(base64_encode(b"f"), "Zg==");
        assert_eq!(base64_encode(b"fo"), "Zm8=");
        assert_eq!(base64_encode(b"foo"), "Zm9v");
        let enc = rfc2047_utf8("오락실\r\n알림");
        assert!(enc.starts_with("=?UTF-8?B?"));
        assert!(enc.ends_with("?="));
        assert!(!enc.contains('\r') && !enc.contains('\n'));
    }

    #[test]
    fn test_dot_stuff_and_kst_format() {
        let stuffed = smtp_dot_stuff("line1\n.\n..line3\r\n");
        assert!(stuffed.contains("\r\n..\r\n...line3\r\n"));
        assert!(!stuffed.contains("\r\n.\r\n"));
        // 1970-01-01 00:00:00 UTC == 1970-01-01 09:00:00 KST
        assert_eq!(format_kst_datetime(0), "1970-01-01 09:00:00 (KST)");
        assert_eq!(format_rfc2822_kst(0), "Thu, 01 Jan 1970 09:00:00 +0900");
    }
}
