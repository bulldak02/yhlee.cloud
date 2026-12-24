use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;

fn sanitize_header_value(raw: &str) -> String {
    raw.chars()
        .filter(|c| !c.is_control() && *c != '\r' && *c != '\n')
        .collect()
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

pub async fn send_approval_email(
    username: &str,
    applicant_email: &str,
    full_name: &str,
    phone: &str,
    privacy_agreed_at: &str,
    approval_token: &str,
) -> Result<(), String> {
    let smtp_host = std::env::var("SMTP_HOST").unwrap_or_else(|_| "sendmail".to_string());
    let smtp_port: u16 = std::env::var("SMTP_PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(25);
    let approver = sanitize_header_value(
        &std::env::var("APPROVER_EMAIL").unwrap_or_else(|_| "yhlee@yhlee.cloud".to_string()),
    );
    let base_url = sanitize_header_value(
        &std::env::var("PUBLIC_BASE_URL")
            .unwrap_or_else(|_| "https://delivery.yhlee.cloud".to_string()),
    );

    let safe_user = sanitize_header_value(username);
    let safe_email = sanitize_header_value(applicant_email);
    let safe_name = sanitize_header_value(if full_name.is_empty() { "미입력" } else { full_name });
    let safe_phone = sanitize_header_value(if phone.is_empty() { "미입력" } else { phone });
    let safe_agreed = sanitize_header_value(privacy_agreed_at);
    let safe_token = sanitize_header_value(approval_token);

    let approve_url = format!("{}/api/auth/approve?token={}&action=approve", base_url, safe_token);
    let reject_url = format!("{}/api/auth/approve?token={}&action=reject", base_url, safe_token);

    let subject = format!("[배달수익 대시보드] 신규 가입 승인 요청 ({} / {})", safe_user, safe_name);
    let body = format!(
        "배달 수익 통합 대시보드에 새로운 회원가입 요청이 도착했습니다.\n\n\
         - 신청 아이디: {}\n\
         - 신청자 이름: {}\n\
         - 전화번호: {}\n\
         - 신청 이메일: {}\n\
         - 개인정보 동의: 동의함 ({})\n\n\
         [승인하기] 아래 링크를 열어 승인 버튼을 눌러 주세요:\n\
         {}\n\n\
         [거절하기] 승인하지 않으려면 아래 링크를 열어 거절 버튼을 눌러 주세요:\n\
         {}\n",
        safe_user, safe_name, safe_phone, safe_email, safe_agreed, approve_url, reject_url
    );
    let stuffed_body = smtp_dot_stuff(&body);

    let addr = format!("{}:{}", smtp_host, smtp_port);
    let stream = TcpStream::connect(&addr)
        .await
        .map_err(|e| format!("SMTP 연결 실패 ({}): {}", addr, e))?;

    let (reader, mut writer) = stream.into_split();
    let mut lines = BufReader::new(reader).lines();

    expect_code(&mut lines, "220").await?;
    send_cmd(&mut writer, "EHLO delivery-earnings.mailnet\r\n").await?;
    expect_code(&mut lines, "250").await?;
    send_cmd(&mut writer, "MAIL FROM:<noreply@yhlee.cloud>\r\n").await?;
    expect_code(&mut lines, "250").await?;
    send_cmd(&mut writer, &format!("RCPT TO:<{}>\r\n", approver)).await?;
    expect_code(&mut lines, "250").await?;
    send_cmd(&mut writer, "DATA\r\n").await?;
    expect_code(&mut lines, "354").await?;

    let msg = format!(
        "From: 배달수익 대시보드 <noreply@yhlee.cloud>\r\n\
         To: <{}>\r\n\
         Subject: {}\r\n\
         MIME-Version: 1.0\r\n\
         Content-Type: text/plain; charset=UTF-8\r\n\
         Content-Transfer-Encoding: 8bit\r\n\r\n\
         {}.\r\n",
        approver, subject, stuffed_body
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
                continue; // Multi-line SMTP response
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
    fn test_smtp_dot_stuffing_and_header_sanitization() {
        assert_eq!(sanitize_header_value("a@b.com\r\n.\r\nRCPT TO:<x>"), "a@b.com.RCPT TO:<x>");
        let stuffed = smtp_dot_stuff("hello\n.\n..world\r\n");
        assert!(stuffed.contains("\r\n..\r\n...world\r\n"));
        assert!(!stuffed.contains("\r\n.\r\n"));
    }
}
