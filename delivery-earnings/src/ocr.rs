use std::process::Command;

use chrono::{Datelike, Local};
use serde_json::{json, Value};

use crate::models::{FuelScanResponse, OcrEntryItem, OcrScanResponse, Platform};

pub async fn scan_image_with_optional_gemini(
    image_base64: &str,
    gemini_api_key: Option<&str>,
    pdf_password: Option<&str>,
) -> Result<OcrScanResponse, String> {
    let mut target_b64 = image_base64.to_string();
    let is_pdf = image_base64
        .split_once(',')
        .map(|(h, _)| h.to_lowercase().contains("application/pdf"))
        .unwrap_or(false);

    if is_pdf {
        let pdf_b64 = target_b64.clone();
        let pw_owned = pdf_password.map(str::trim).filter(|s| !s.is_empty()).map(ToString::to_string);
        match tokio::task::spawn_blocking(move || extract_pdf_text(&pdf_b64, pw_owned.as_deref()))
            .await
            .map_err(|e| format!("PDF 텍스트 추출 오류: {}", e))?
        {
            Ok(pdf_text) => {
                if let Some(parsed_stmt) = parse_baemin_statement_text(&pdf_text) {
                    return Ok(parsed_stmt);
                }
            }
            Err(err) if err.starts_with("PDF_PASSWORD_REQUIRED:") => {
                return Err(err);
            }
            Err(_) => {}
        }

        let pdf_b64_img = target_b64.clone();
        let pw_owned_img = pdf_password.map(str::trim).filter(|s| !s.is_empty()).map(ToString::to_string);
        let jpg_bytes = tokio::task::spawn_blocking(move || render_pdf_first_page_jpeg(&pdf_b64_img, pw_owned_img.as_deref()))
            .await
            .map_err(|e| format!("PDF 변환 작업 오류: {}", e))??;
        let encoded = encode_base64(&jpg_bytes);
        target_b64 = format!("data:image/jpeg;base64,{}", encoded);
    }

    let mut gemini_err: Option<String> = None;
    if let Some(key) = gemini_api_key.filter(|k| !k.trim().is_empty()) {
        match call_gemini_vision(&target_b64, key.trim()).await {
            Ok(res) => return Ok(res),
            Err(e) => {
                eprintln!("Gemini Vision fallback to Tesseract: {}", e);
                gemini_err = Some(e);
            }
        }
    }
    let mut res = tokio::task::spawn_blocking(move || scan_image_base64(&target_b64))
        .await
        .map_err(|e| format!("OCR task error: {}", e))??;
    if let Some(err) = gemini_err {
        let _ = err;
        res.raw_text = format!("[Gemini 일시 오류로 로컬 OCR 대체]\n{}", res.raw_text);
    }
    Ok(res)
}

fn extract_pdf_text(pdf_data_url: &str, pdf_password: Option<&str>) -> Result<String, String> {
    let raw_b64 = pdf_data_url
        .split_once(',')
        .map(|(_, data)| data)
        .unwrap_or(pdf_data_url)
        .trim();
    let pdf_bytes = decode_base64(raw_b64)?;
    if pdf_bytes.is_empty() || pdf_bytes.len() > 10 * 1024 * 1024 {
        return Err("PDF 파일 크기가 유효하지 않습니다 (최대 10MB).".to_string());
    }

    let stamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pdf_path = std::env::temp_dir().join(format!("stmt_txt_{}.pdf", stamp));
    std::fs::write(&pdf_path, &pdf_bytes)
        .map_err(|e| format!("임시 PDF 저장 실패: {}", e))?;

    let mut cmd = Command::new("pdftotext");
    cmd.arg("-layout");
    if let Some(pw) = pdf_password {
        cmd.arg("-upw").arg(pw);
    }
    let out = cmd.arg(&pdf_path).arg("-").output();
    let _ = std::fs::remove_file(&pdf_path);

    let out = out.map_err(|e| format!("pdftotext 실행 실패: {}", e))?;
    if !out.status.success() {
        let stderr = String::from_utf8_lossy(&out.stderr);
        if stderr.contains("Incorrect password") || out.status.code() == Some(3) {
            return Err("PDF_PASSWORD_REQUIRED:PDF 암호가 필요하거나 일치하지 않습니다.".to_string());
        }
        return Err("pdftotext 추출 실패".to_string());
    }
    Ok(String::from_utf8_lossy(&out.stdout).to_string())
}

fn is_iso_date_token(tok: &str) -> bool {
    let b = tok.as_bytes();
    b.len() == 10
        && b[0..4].iter().all(|c| c.is_ascii_digit())
        && b[4] == b'-'
        && b[5..7].iter().all(|c| c.is_ascii_digit())
        && b[7] == b'-'
        && b[8..10].iter().all(|c| c.is_ascii_digit())
}

pub fn parse_baemin_statement_text(text: &str) -> Option<OcrScanResponse> {
    if !text.contains("수수료지급") && !text.contains("배달건수") {
        return None;
    }

    let mut records: Vec<Vec<String>> = Vec::new();
    let mut current: Option<Vec<String>> = None;
    let mut in_table = false;

    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        if !in_table {
            if line.contains("실지급액") {
                in_table = true;
            }
            continue;
        }
        if line.starts_with("합계") {
            if let Some(rec) = current.take() {
                records.push(rec);
            }
            break;
        }
        let tokens: Vec<String> = line.split_whitespace().map(ToString::to_string).collect();
        if tokens.is_empty() {
            continue;
        }
        if is_iso_date_token(&tokens[0]) {
            if let Some(rec) = current.take() {
                records.push(rec);
            }
            current = Some(tokens);
        } else if let Some(ref mut rec) = current {
            rec.extend(tokens);
        }
    }
    if let Some(rec) = current.take() {
        records.push(rec);
    }

    let mut entries = Vec::new();
    for rec in records {
        let occur_date = rec[0].clone();
        let mut pay_date: Option<String> = None;
        let mut period: Option<String> = None;
        let mut nums: Vec<i64> = Vec::new();

        for tok in &rec[1..] {
            if is_iso_date_token(tok) {
                if pay_date.is_none() {
                    pay_date = Some(tok.clone());
                }
                continue;
            }
            if tok.contains('~') {
                if period.is_none() {
                    period = Some(tok.clone());
                }
                continue;
            }
            if let Ok(val) = tok.replace(',', "").parse::<i64>() {
                nums.push(val);
            }
        }

        if nums.is_empty() {
            continue;
        }

        let (delivery_count, base_pay, mut promo_pay, mut deduction) = if nums.len() >= 12 && nums[0] < 0 {
            // Deduction-only continuation row (no delivery/base columns)
            let ded_sum = nums.get(8).copied().unwrap_or(0);
            (0, 0, 0, ded_sum)
        } else if nums.len() >= 6 {
            let count = nums[0].max(0);
            let base = nums[1];
            let promo = nums[2] + nums[3] + nums[4];
            let ded_sum = if nums.len() >= 18 { nums[14] } else { 0 };
            (count, base, promo, ded_sum)
        } else {
            continue;
        };

        // In Baemin statement, 공제합계 is negative (e.g. -4,129). Positive means insurance refund.
        if deduction < 0 {
            deduction = -deduction;
        } else if deduction > 0 {
            promo_pay += deduction;
            deduction = 0;
        }

        if delivery_count == 0 && base_pay == 0 && promo_pay == 0 && deduction == 0 {
            continue;
        }

        let memo = match (pay_date, period) {
            (Some(pd), Some(per)) => format!("명세서 정산 (지급 {}, {})", pd, per),
            (Some(pd), None) => format!("명세서 정산 (지급 {})", pd),
            _ => "명세서 정산".to_string(),
        };

        entries.push(OcrEntryItem {
            platform: Some(Platform::Baemin),
            work_date: occur_date,
            delivery_count,
            base_pay,
            promo_pay,
            deduction,
            work_minutes: 0,
            memo,
        });
    }

    if entries.is_empty() {
        return None;
    }

    Some(OcrScanResponse {
        engine: "pdf-text".to_string(),
        raw_text: format!("배민커넥트 수수료지급 명세서 PDF에서 총 {}건의 일별 내역을 추출했습니다.", entries.len()),
        entries,
    })
}

fn render_pdf_first_page_jpeg(
    pdf_data_url: &str,
    pdf_password: Option<&str>,
) -> Result<Vec<u8>, String> {
    let raw_b64 = pdf_data_url
        .split_once(',')
        .map(|(_, data)| data)
        .unwrap_or(pdf_data_url)
        .trim();
    let pdf_bytes = decode_base64(raw_b64)?;
    if pdf_bytes.is_empty() || pdf_bytes.len() > 10 * 1024 * 1024 {
        return Err("PDF 파일 크기가 유효하지 않습니다 (최대 10MB).".to_string());
    }

    let stamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pdf_path = std::env::temp_dir().join(format!("statement_{}.pdf", stamp));
    let out_prefix = std::env::temp_dir().join(format!("statement_page_{}", stamp));
    let out_jpg = std::env::temp_dir().join(format!("statement_page_{}.jpg", stamp));

    std::fs::write(&pdf_path, &pdf_bytes)
        .map_err(|e| format!("임시 PDF 저장 실패: {}", e))?;

    let mut cmd = Command::new("pdftoppm");
    if let Some(pw) = pdf_password {
        cmd.arg("-upw").arg(pw);
    }
    let status = cmd
        .arg("-jpeg")
        .arg("-r")
        .arg("200")
        .arg("-f")
        .arg("1")
        .arg("-l")
        .arg("1")
        .arg("-singlefile")
        .arg(&pdf_path)
        .arg(&out_prefix)
        .output();

    let _ = std::fs::remove_file(&pdf_path);

    let out = status.map_err(|e| format!("pdftoppm 실행 실패: {}", e))?;
    if !out.status.success() {
        let _ = std::fs::remove_file(&out_jpg);
        let stderr = String::from_utf8_lossy(&out.stderr);
        if stderr.contains("Incorrect password") || out.status.code() == Some(3) {
            return Err("PDF_PASSWORD_REQUIRED:PDF 암호가 필요하거나 일치하지 않습니다.".to_string());
        }
        eprintln!("pdftoppm render error: {}", stderr.trim());
        return Err("PDF 렌더링에 실패했습니다.".to_string());
    }

    let jpg = std::fs::read(&out_jpg)
        .map_err(|e| format!("렌더링된 이미지 읽기 실패: {}", e))?;
    let _ = std::fs::remove_file(&out_jpg);
    Ok(jpg)
}

fn encode_base64(input: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((input.len() + 2) / 3 * 4);
    for chunk in input.chunks(3) {
        let b0 = chunk[0] as u32;
        let b1 = if chunk.len() > 1 { chunk[1] as u32 } else { 0 };
        let b2 = if chunk.len() > 2 { chunk[2] as u32 } else { 0 };
        let n = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[((n >> 18) & 63) as usize] as char);
        out.push(TABLE[((n >> 12) & 63) as usize] as char);
        out.push(if chunk.len() > 1 {
            TABLE[((n >> 6) & 63) as usize] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            TABLE[(n & 63) as usize] as char
        } else {
            '='
        });
    }
    out
}

async fn call_gemini_vision(image_base64: &str, api_key: &str) -> Result<OcrScanResponse, String> {
    let (mime_type, raw_b64) = if let Some((header, data)) = image_base64.split_once(',') {
        let mime = header
            .strip_prefix("data:")
            .and_then(|s| s.split(';').next())
            .filter(|s| s.starts_with("image/"))
            .unwrap_or("image/jpeg");
        (mime, data.trim())
    } else {
        ("image/jpeg", image_base64.trim())
    };

    if raw_b64.is_empty() {
        return Err("이미지 데이터가 비어 있습니다.".to_string());
    }

    let today = Local::now().format("%Y-%m-%d").to_string();
    let current_year = Local::now().year();
    let prompt = format!(
        "You are an expert OCR parser for Korean delivery rider earnings screens and official settlement PDFs:\n\
        1) Coupang Eats Delivery Partner (쿠팡이츠 배달파트너): '내 수입', '일별 배달 수수료', '그린 리워드', '배달 N건', rows like '11/25 수 배달 23건 99,463원'.\n\
        2) Baemin Connect (배민커넥트): '배달내역' ('오늘'/'어제' tabs, dark mode), summary card with '운행일 11월 28일', '배달건 2건', '배달료 합계 6,800원'.\n\
        3) Baemin Connect / Woowa Youths Official Settlement Statement PDF ('수수료지급 명세서', '주식회사 우아한청년들'):\n\
           - Table rows have: 구분(YYYY-MM-DD), 지급일자, 정산대상기간, 배달건수(건), 배달료, 배달미션, 프로모션 합계, 배민안전교육비, 지급합계, 공제내역(산재/고용/유상운송/소득세/주민세 -> 공제합계), 실지급액.\n\
           - Extract EVERY row (except the bottom '합계' total row!) into 'entries' with platform='baemin'.\n\
           - For each statement row: work_date = 구분(or 정산대상기간 end date), delivery_count = 배달건수, base_pay = 배달료, promo_pay = 배달미션 + 프로모션 합계 + 배민안전교육비, deduction = abs(공제합계) as POSITIVE integer, memo = '명세서 정산 (지급 ' + 지급일자 + ', ' + 정산대상기간 + ')'.\n\
        IMPORTANT RULES:\n\
        - The image may be rotated 90, 180, or 270 degrees and may have screen glare or dark mode. Read it accurately regardless of orientation.\n\
        - For Coupang Eats '일별 배달 수수료': extract EVERY daily row into 'entries', and DO NOT include the weekly summary total ('총 수입 344,292원') as an entry.\n\
        - For Baemin Connect '배달내역': if the top summary card ('운행일', '배달건', '배달료 합계') is visible, return ONLY 1 daily summary entry for that date.\n\
        - STRICTLY IGNORE promotional/referral ad banners ('추가 수입 최대 10,000원', '친구 초대 시 10,000원') and DO NOT include any '합계' summary row.\n\
        - Infer year {} when only MM/DD or 'MM월 DD일' is shown (e.g. '11/25' or '11월 28일' -> '{}-11-28'). Today is {}.\n\
        - Return ONLY valid JSON (no markdown) with this schema:\n\
        {{\n\
          \"raw_text\": \"short Korean summary of what was read\",\n\
          \"entries\": [\n\
            {{\n\
              \"platform\": \"coupang\" | \"baemin\" | null,\n\
              \"work_date\": \"YYYY-MM-DD\",\n\
              \"delivery_count\": integer,\n\
              \"base_pay\": integer,\n\
              \"promo_pay\": integer,\n\
              \"deduction\": integer,\n\
              \"work_minutes\": integer,\n\
              \"memo\": \"short note\"\n\
            }}\n\
          ]\n\
        }}",
        current_year, current_year, today
    );

    let body = json!({
        "contents": [{
            "parts": [
                { "text": prompt },
                { "inline_data": { "mime_type": mime_type, "data": raw_b64 } }
            ]
        }],
        "generationConfig": {
            "temperature": 0.1,
            "responseMimeType": "application/json"
        }
    });

    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .map_err(|e| format!("HTTP client error: {}", e))?;

    let models = ["gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-3.5-flash"];
    let mut last_err = String::from("Gemini API 요청 실패");
    let mut resp_opt = None;

    for model in models {
        let url = format!(
            "https://generativelanguage.googleapis.com/v1beta/models/{}:generateContent",
            model
        );
        match client
            .post(&url)
            .header("x-goog-api-key", api_key)
            .json(&body)
            .send()
            .await
        {
            Ok(resp) if resp.status().is_success() => {
                resp_opt = Some(resp);
                break;
            }
            Ok(resp) => {
                let status = resp.status();
                last_err = format!("{} HTTP {}", model, status);
            }
            Err(e) => {
                let kind = if e.is_timeout() {
                    "timeout"
                } else if e.is_connect() {
                    "connect"
                } else {
                    "request"
                };
                last_err = format!("{} 요청 오류 ({})", model, kind);
            }
        }
    }

    let resp = resp_opt.ok_or(last_err)?;

    let val: Value = resp
        .json()
        .await
        .map_err(|e| format!("Gemini 응답 파싱 실패: {}", e))?;

    let text = val["candidates"][0]["content"]["parts"][0]["text"]
        .as_str()
        .ok_or_else(|| "Gemini 응답 텍스트가 비어 있습니다.".to_string())?;

    let cleaned = text
        .trim()
        .trim_start_matches("```json")
        .trim_start_matches("```")
        .trim_end_matches("```")
        .trim();

    let parsed: Value = serde_json::from_str(cleaned)
        .map_err(|e| format!("Gemini JSON 파싱 실패: {} ({})", e, cleaned))?;

    let mut entries = Vec::new();
    if let Some(arr) = parsed["entries"].as_array() {
        for item in arr {
            let platform = item["platform"].as_str().and_then(Platform::from_str);
            let work_date = item["work_date"]
                .as_str()
                .map(str::trim)
                .filter(|s| chrono::NaiveDate::parse_from_str(s, "%Y-%m-%d").is_ok())
                .unwrap_or(&today)
                .to_string();
            entries.push(OcrEntryItem {
                platform,
                work_date,
                delivery_count: item["delivery_count"].as_i64().unwrap_or(0).max(0),
                base_pay: item["base_pay"].as_i64().unwrap_or(0),
                promo_pay: item["promo_pay"].as_i64().unwrap_or(0),
                deduction: item["deduction"].as_i64().unwrap_or(0).max(0),
                work_minutes: item["work_minutes"].as_i64().unwrap_or(0).max(0),
                memo: item["memo"]
                    .as_str()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .unwrap_or("[스캔]")
                    .to_string(),
            });
        }
    }

    Ok(OcrScanResponse {
        engine: "gemini".to_string(),
        raw_text: format!(
            "[Gemini Vision] {}",
            parsed["raw_text"].as_str().unwrap_or("")
        ),
        entries,
    })
}

pub fn scan_image_base64(image_base64: &str) -> Result<OcrScanResponse, String> {
    let raw_b64 = image_base64
        .split_once(',')
        .map(|(_, data)| data)
        .unwrap_or(image_base64)
        .trim();

    if raw_b64.is_empty() {
        return Err("이미지 데이터가 비어 있습니다.".to_string());
    }

    let bytes = decode_base64(raw_b64)?;
    if bytes.len() > 5 * 1024 * 1024 {
        return Err("이미지 크기가 너무 큽니다 (최대 5MB).".to_string());
    }

    let tmp_path = std::env::temp_dir().join(format!(
        "ocr_scan_{}.jpg",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0)
    ));

    std::fs::write(&tmp_path, &bytes)
        .map_err(|e| format!("임시 이미지 저장 실패: {}", e))?;

    let output = Command::new("tesseract")
        .arg(&tmp_path)
        .arg("stdout")
        .arg("-l")
        .arg("kor+eng")
        .arg("--psm")
        .arg("6")
        .output();

    let _ = std::fs::remove_file(&tmp_path);

    let out = output.map_err(|e| format!("OCR 실행 실패 (tesseract 미설치 가능): {}", e))?;
    if !out.status.success() {
        let stderr = String::from_utf8_lossy(&out.stderr);
        return Err(format!("OCR 처리 오류: {}", stderr.trim()));
    }

    let text = String::from_utf8_lossy(&out.stdout).to_string();
    Ok(parse_ocr_text(&text))
}

pub fn parse_ocr_text(text: &str) -> OcrScanResponse {
    let lower = text.to_lowercase();
    let platform = if lower.contains("배민")
        || lower.contains("배달의민족")
        || lower.contains("커넥트")
        || lower.contains("우아한청년들")
        || lower.contains("b마트")
        || lower.contains("배달내역")
        || lower.contains("운행일")
        || lower.contains("전달완료")
    {
        Some(Platform::Baemin)
    } else if lower.contains("쿠팡")
        || lower.contains("이츠")
        || lower.contains("배달파트너")
        || lower.contains("coupang")
        || lower.contains("그린 리워드")
        || lower.contains("일별 배달 수수료")
    {
        Some(Platform::Coupang)
    } else {
        None
    };

    let today = Local::now().format("%Y-%m-%d").to_string();
    let mut multi_entries = Vec::new();

    // First pass: check for Coupang Eats style multi-row daily list (e.g. "11/25 수 배달 23건 99,463원")
    // Skip if this is a Baemin per-order screen ("전달완료" / "배달내역" / "운행일")
    let is_baemin_order_list = text.contains("전달완료") || text.contains("운행일");
    if !is_baemin_order_list {
        for line in text.lines() {
            let l = line.trim();
            if l.is_empty()
                || l.contains("친구 초대")
                || l.contains("추가 수입")
                || l.contains("최대")
                || l.contains("총 수입")
            {
                continue;
            }
            if let (Some(date), Some(amt)) = (extract_date(l), extract_won(l)) {
                let count = extract_number_before(l, '건').unwrap_or(0);
                multi_entries.push(OcrEntryItem {
                    platform: platform.or(Some(Platform::Coupang)),
                    work_date: date,
                    delivery_count: count,
                    base_pay: amt,
                    promo_pay: 0,
                    deduction: 0,
                    work_minutes: 0,
                    memo: "[스캔] 일별 내역".to_string(),
                });
            }
        }
    }

    if !multi_entries.is_empty() {
        return OcrScanResponse {
            engine: "tesseract".to_string(),
            raw_text: text.trim().to_string(),
            entries: multi_entries,
        };
    }

    let work_date = extract_date(text).unwrap_or(today);

    let mut delivery_count = 0i64;
    let mut base_pay = 0i64;
    let mut promo_pay = 0i64;
    let mut deduction = 0i64;
    let mut total_pay = 0i64;
    let mut work_minutes = 0i64;
    let mut fallback_amounts = Vec::new();

    for line in text.lines() {
        let l = line.trim();
        if l.is_empty() || l.contains("친구 초대") || l.contains("추가 수입") || l.contains("최대") {
            continue;
        }

        if delivery_count == 0 {
            if let Some(c) = extract_number_before(l, '건') {
                delivery_count = c;
            }
        }

        if work_minutes == 0 && (l.contains("시간") || l.contains("운행")) {
            let h = extract_number_before_str(l, "시간").unwrap_or(0);
            let m = extract_number_before(l, '분').unwrap_or(0);
            if h > 0 || m > 0 {
                work_minutes = h * 60 + m;
            }
        }

        if let Some(amt) = extract_won(l) {
            fallback_amounts.push(amt);
            if l.contains("공제") || l.contains("보험") || l.contains("원천") || l.contains("세금") {
                deduction += amt;
            } else if l.contains("프로모션")
                || l.contains("미션")
                || l.contains("할증")
                || l.contains("추가")
                || l.contains("피크")
                || l.contains("수당")
                || l.contains("리워드")
            {
                promo_pay += amt;
            } else if l.contains("기본") || l.contains("배달료") || l.contains("배달비") {
                base_pay += amt;
            } else if l.contains("총") || l.contains("합계") || l.contains("정산") || l.contains("수익") {
                total_pay = total_pay.max(amt);
            }
        }
    }

    if base_pay == 0 {
        if total_pay > 0 {
            base_pay = (total_pay - promo_pay + deduction).max(0);
        } else if let Some(&max_amt) = fallback_amounts.iter().max() {
            base_pay = max_amt;
        }
    }

    OcrScanResponse {
        engine: "tesseract".to_string(),
        raw_text: text.trim().to_string(),
        entries: vec![OcrEntryItem {
            platform,
            work_date,
            delivery_count,
            base_pay,
            promo_pay,
            deduction,
            work_minutes,
            memo: "[스캔] 확인 후 저장".to_string(),
        }],
    }
}

fn extract_date(text: &str) -> Option<String> {
    let now = Local::now().date_naive();
    // Match YYYY-MM-DD or YYYY.MM.DD or YYYY/MM/DD
    let bytes = text.as_bytes();
    for i in 0..bytes.len().saturating_sub(9) {
        if bytes[i].is_ascii_digit()
            && bytes[i + 1].is_ascii_digit()
            && bytes[i + 2].is_ascii_digit()
            && bytes[i + 3].is_ascii_digit()
            && matches!(bytes[i + 4], b'-' | b'.' | b'/')
            && bytes[i + 5].is_ascii_digit()
            && bytes[i + 6].is_ascii_digit()
            && matches!(bytes[i + 7], b'-' | b'.' | b'/')
            && bytes[i + 8].is_ascii_digit()
            && bytes[i + 9].is_ascii_digit()
        {
            let y = &text[i..i + 4];
            let m = &text[i + 5..i + 7];
            let d = &text[i + 8..i + 10];
            return Some(format!("{}-{}-{}", y, m, d));
        }
    }
    // Match MM.DD or MM/DD
    for i in 0..bytes.len().saturating_sub(4) {
        if bytes[i].is_ascii_digit()
            && bytes[i + 1].is_ascii_digit()
            && matches!(bytes[i + 2], b'.' | b'/')
            && bytes[i + 3].is_ascii_digit()
            && bytes[i + 4].is_ascii_digit()
        {
            let m: u32 = text[i..i + 2].parse().ok()?;
            let d: u32 = text[i + 3..i + 5].parse().ok()?;
            if (1..=12).contains(&m) && (1..=31).contains(&d) {
                return Some(format!("{:04}-{:02}-{:02}", now.year(), m, d));
            }
        }
    }
    // Match "MM월 DD일" (e.g. "11월 28일")
    if let Some(m_pos) = text.find('월') {
        if let Some(d_pos) = text[m_pos..].find('일').map(|p| m_pos + p) {
            let m_str: String = text[..m_pos]
                .chars()
                .rev()
                .skip_while(|c| *c == ' ')
                .take_while(|c| c.is_ascii_digit())
                .collect::<String>()
                .chars()
                .rev()
                .collect();
            let d_str: String = text[m_pos + '월'.len_utf8()..d_pos]
                .chars()
                .filter(|c| c.is_ascii_digit())
                .collect();
            if let (Ok(m), Ok(d)) = (m_str.parse::<u32>(), d_str.parse::<u32>()) {
                if (1..=12).contains(&m) && (1..=31).contains(&d) {
                    return Some(format!("{:04}-{:02}-{:02}", now.year(), m, d));
                }
            }
        }
    }
    None
}

fn extract_won(line: &str) -> Option<i64> {
    extract_number_before(line, '원')
}

fn extract_number_before(line: &str, target: char) -> Option<i64> {
    let chars: Vec<char> = line.chars().collect();
    for (idx, &ch) in chars.iter().enumerate() {
        if ch == target && idx > 0 {
            let mut end = idx;
            while end > 0 && chars[end - 1] == ' ' {
                end -= 1;
            }
            let mut start = end;
            while start > 0 {
                let prev = chars[start - 1];
                if prev.is_ascii_digit() || prev == ',' {
                    start -= 1;
                } else {
                    break;
                }
            }
            let num_str: String = chars[start..end]
                .iter()
                .filter(|c| c.is_ascii_digit())
                .collect();
            if let Ok(val) = num_str.parse::<i64>() {
                return Some(val);
            }
        }
    }
    None
}

fn extract_number_before_str(line: &str, needle: &str) -> Option<i64> {
    let pos = line.find(needle)?;
    let prefix = &line[..pos];
    let digits: String = prefix
        .chars()
        .rev()
        .skip_while(|c| *c == ' ')
        .take_while(|c| c.is_ascii_digit())
        .collect::<String>()
        .chars()
        .rev()
        .collect();
    digits.parse::<i64>().ok()
}

pub(crate) fn decode_base64(input: &str) -> Result<Vec<u8>, String> {
    let mut out = Vec::with_capacity(input.len() * 3 / 4);
    let mut buf = 0u32;
    let mut bits = 0u8;

    for b in input.bytes() {
        if b.is_ascii_whitespace() {
            continue;
        }
        if b == b'=' {
            break;
        }
        let val = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return Err("유효하지 않은 Base64 이미지 데이터입니다.".to_string()),
        };
        buf = (buf << 6) | (val as u32);
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((buf >> bits) & 0xFF) as u8);
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_ocr_baemin_summary() {
        let sample = "배민커넥트 정산 내역\n2026.11.27\n배달 14건\n기본 배달료 48,000원\n프로모션 12,000원\n보험료 공제 3,100원\n운행 3시간 20분";
        let res = parse_ocr_text(sample);
        assert_eq!(res.entries.len(), 1);
        let e = &res.entries[0];
        assert_eq!(e.platform, Some(Platform::Baemin));
        assert_eq!(e.work_date, "2026-11-27");
        assert_eq!(e.delivery_count, 14);
        assert_eq!(e.base_pay, 48000);
        assert_eq!(e.promo_pay, 12000);
        assert_eq!(e.deduction, 3100);
        assert_eq!(e.work_minutes, 200);
    }

    #[test]
    fn test_parse_ocr_coupang_daily_list() {
        let sample = "내 수입\n총 수입 344,292원\n일별 배달 수수료\n11/25 수 배달 23건 99,463원\n11/26 목 배달 18건 75,290원\n11/27 금 배달 30건 119,307원\n11/28 토 배달 12건 50,232원\n추가 수입 최대 10,000원 더 받기\n친구 초대 시 10,000원";
        let res = parse_ocr_text(sample);
        assert_eq!(res.entries.len(), 4);
        assert_eq!(res.entries[0].delivery_count, 23);
        assert_eq!(res.entries[0].base_pay, 99463);
        assert_eq!(res.entries[3].delivery_count, 12);
        assert_eq!(res.entries[3].base_pay, 50232);
    }

    #[test]
    fn test_parse_ocr_baemin_order_list_summary() {
        let sample = "배달내역\n오늘 어제\n운행일 11월 28일\n배달건 2건\n배달료 합계 6,800원\n맥도날드 전달완료 2,370원\n블랑제리 탄 전달완료 4,430원";
        let res = parse_ocr_text(sample);
        assert_eq!(res.entries.len(), 1);
        assert_eq!(res.entries[0].platform, Some(Platform::Baemin));
        assert_eq!(res.entries[0].delivery_count, 2);
        assert_eq!(res.entries[0].base_pay, 6800);
        assert!(res.entries[0].work_date.ends_with("-11-28"));
    }
}

pub async fn scan_fuel_receipt(
    image_base64: &str,
    gemini_api_key: Option<&str>,
) -> Result<FuelScanResponse, String> {
    if let Some(key) = gemini_api_key.filter(|k| !k.trim().is_empty()) {
        if let Ok(res) = call_gemini_fuel_receipt(image_base64, key.trim()).await {
            return Ok(res);
        }
    }
    let img = image_base64.to_string();
    let text = tokio::task::spawn_blocking(move || run_tesseract_raw(&img))
        .await
        .map_err(|e| format!("OCR task error: {}", e))??;
    Ok(parse_fuel_receipt_text(&text))
}

fn run_tesseract_raw(image_base64: &str) -> Result<String, String> {
    let raw_b64 = image_base64
        .split_once(',')
        .map(|(_, data)| data)
        .unwrap_or(image_base64)
        .trim();
    let bytes = decode_base64(raw_b64)?;
    if bytes.is_empty() || bytes.len() > 8 * 1024 * 1024 {
        return Err("이미지 크기가 유효하지 않습니다 (최대 8MB).".to_string());
    }
    let stamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let tmp_path = std::env::temp_dir().join(format!("fuel_ocr_{}.jpg", stamp));
    std::fs::write(&tmp_path, &bytes).map_err(|e| format!("임시 이미지 저장 실패: {}", e))?;
    let output = Command::new("tesseract")
        .arg(&tmp_path)
        .arg("stdout")
        .arg("-l")
        .arg("kor+eng")
        .arg("--psm")
        .arg("6")
        .output();
    let _ = std::fs::remove_file(&tmp_path);
    let out = output.map_err(|e| format!("OCR 실행 실패: {}", e))?;
    if !out.status.success() {
        return Err("OCR 처리 오류".to_string());
    }
    Ok(String::from_utf8_lossy(&out.stdout).to_string())
}

async fn call_gemini_fuel_receipt(
    image_base64: &str,
    api_key: &str,
) -> Result<FuelScanResponse, String> {
    let (mime_type, raw_b64) = if let Some((header, data)) = image_base64.split_once(',') {
        let mime = header
            .strip_prefix("data:")
            .and_then(|s| s.split(';').next())
            .filter(|s| s.starts_with("image/"))
            .unwrap_or("image/jpeg");
        (mime, data.trim())
    } else {
        ("image/jpeg", image_base64.trim())
    };
    if raw_b64.is_empty() {
        return Err("이미지 데이터가 비어 있습니다.".to_string());
    }

    let today = Local::now().format("%Y-%m-%d").to_string();
    let prompt = format!(
        "You are an expert OCR parser for Korean gas station receipts (주유 영수증).\n\
        Extract the refueling details from the receipt photo (even if tilted or wrinkled).\n\
        Today is {}. Return ONLY valid JSON (no markdown) with these keys:\n\
        - \"fuel_date\": \"YYYY-MM-DD\" (default \"{}\" if not visible)\n\
        - \"station_name\": string (gas station name, e.g. \"GS칼텍스 행복주유소\", \"SK에너지\", \"\")\n\
        - \"fuel_type\": string (\"휘발유\", \"경유\", \"고급휘발유\", \"LPG\", default \"휘발유\")\n\
        - \"liters\": number (e.g. 6.45, 0 if unknown)\n\
        - \"unit_price\": integer (KRW per liter, e.g. 1650, 0 if unknown)\n\
        - \"total_cost\": integer (total paid KRW, e.g. 10640)\n\
        - \"raw_text\": short Korean summary of the receipt",
        today, today
    );

    let body = json!({
        "contents": [{
            "parts": [
                { "text": prompt },
                { "inline_data": { "mime_type": mime_type, "data": raw_b64 } }
            ]
        }],
        "generationConfig": {
            "temperature": 0.1,
            "responseMimeType": "application/json"
        }
    });

    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(20))
        .build()
        .map_err(|e| format!("HTTP client error: {}", e))?;

    let models = ["gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-3.5-flash"];
    let mut resp_opt = None;
    for model in models {
        let url = format!(
            "https://generativelanguage.googleapis.com/v1beta/models/{}:generateContent",
            model
        );
        if let Ok(resp) = client
            .post(&url)
            .header("x-goog-api-key", api_key)
            .json(&body)
            .send()
            .await
        {
            if resp.status().is_success() {
                resp_opt = Some(resp);
                break;
            }
        }
    }
    let resp = resp_opt.ok_or_else(|| "Gemini API 요청 실패".to_string())?;
    let val: Value = resp
        .json()
        .await
        .map_err(|e| format!("Gemini 응답 파싱 실패: {}", e))?;
    let text = val["candidates"][0]["content"]["parts"][0]["text"]
        .as_str()
        .ok_or_else(|| "Gemini 응답이 비어 있습니다.".to_string())?;
    let cleaned = text
        .trim()
        .trim_start_matches("```json")
        .trim_start_matches("```")
        .trim_end_matches("```")
        .trim();
    let parsed: Value = serde_json::from_str(cleaned)
        .map_err(|e| format!("Gemini JSON 파싱 실패: {}", e))?;

    let total_cost = parsed["total_cost"].as_i64().unwrap_or(0).max(0);
    let excluded_as_car = total_cost >= 20_000;
    let exclude_reason = if excluded_as_car {
        Some(format!(
            "총 주유 금액({}원)이 20,000원 이상이므로 자동차 주유로 간주되어 자동 등록에서 제외됩니다.",
            total_cost
        ))
    } else {
        None
    };

    Ok(FuelScanResponse {
        engine: "gemini".to_string(),
        raw_text: format!("[Gemini Vision] {}", parsed["raw_text"].as_str().unwrap_or("")),
        fuel_date: parsed["fuel_date"]
            .as_str()
            .map(str::trim)
            .filter(|s| chrono::NaiveDate::parse_from_str(s, "%Y-%m-%d").is_ok())
            .unwrap_or(&today)
            .to_string(),
        station_name: parsed["station_name"].as_str().unwrap_or("").trim().to_string(),
        fuel_type: parsed["fuel_type"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("휘발유")
            .to_string(),
        liters: parsed["liters"].as_f64().unwrap_or(0.0).max(0.0),
        unit_price: parsed["unit_price"].as_i64().unwrap_or(0).max(0),
        total_cost,
        excluded_as_car,
        exclude_reason,
    })
}

fn parse_fuel_receipt_text(text: &str) -> FuelScanResponse {
    let today = Local::now().format("%Y-%m-%d").to_string();
    let fuel_date = extract_date(text).unwrap_or(today);
    let fuel_type = if text.contains("경유") {
        "경유"
    } else if text.contains("고급") {
        "고급휘발유"
    } else if text.contains("LPG") {
        "LPG"
    } else {
        "휘발유"
    }
    .to_string();

    let mut station_name = String::new();
    for line in text.lines() {
        let l = line.trim();
        if l.contains("주유소") || l.contains("SK") || l.contains("GS") || l.contains("S-OIL") || l.contains("현대오일") {
            station_name = l.chars().take(30).collect();
            break;
        }
    }

    let mut amounts = Vec::new();
    for line in text.lines() {
        if let Some(a) = extract_won(line) {
            amounts.push(a);
        }
    }
    let total_cost = amounts.into_iter().max().unwrap_or(0);
    let excluded_as_car = total_cost >= 20_000;
    let exclude_reason = if excluded_as_car {
        Some(format!(
            "총 주유 금액({}원)이 20,000원 이상이므로 자동차 주유로 간주되어 자동 등록에서 제외됩니다.",
            total_cost
        ))
    } else {
        None
    };

    FuelScanResponse {
        engine: "tesseract".to_string(),
        raw_text: text.trim().to_string(),
        fuel_date,
        station_name,
        fuel_type,
        liters: 0.0,
        unit_price: 0,
        total_cost,
        excluded_as_car,
        exclude_reason,
    }
}
