use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use chrono::Local;

use crate::models::{
    CreateEarningRequest, CreateFuelRequest, FuelWebhookRequest, Platform, WebhookNotifyRequest,
};

#[derive(Clone)]
pub struct RateLimiter {
    buckets: Arc<Mutex<HashMap<String, VecDeque<Instant>>>>,
    max_requests: usize,
    window: Duration,
}

impl RateLimiter {
    pub fn new(max_requests: usize, window_secs: u64) -> Self {
        Self {
            buckets: Arc::new(Mutex::new(HashMap::new())),
            max_requests,
            window: Duration::from_secs(window_secs),
        }
    }

    pub fn allow(&self, key: &str) -> bool {
        self.allow_with_limit(key, self.max_requests)
    }

    pub fn allow_with_limit(&self, key: &str, max_requests: usize) -> bool {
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

pub fn constant_time_eq(a: &str, b: &str) -> bool {
    let a_bytes = a.as_bytes();
    let b_bytes = b.as_bytes();
    if a_bytes.len() != b_bytes.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a_bytes.iter().zip(b_bytes.iter()) {
        diff |= x ^ y;
    }
    diff == 0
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

pub fn compute_source_hash(work_date: &str, platform: Platform, raw: &str) -> String {
    // Deterministic FNV-1a 64-bit hash for idempotency / duplicate detection
    let mut hash: u64 = 0xcbf29ce484222325;
    for byte in work_date
        .as_bytes()
        .iter()
        .chain(b"|")
        .chain(platform.as_str().as_bytes())
        .chain(b"|")
        .chain(raw.trim().as_bytes())
    {
        hash ^= *byte as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", hash)
}

pub enum WebhookParseOutcome {
    Create(CreateEarningRequest, String),
    Ignore(String),
}

pub fn parse_webhook_payload(
    payload: &WebhookNotifyRequest,
) -> Result<WebhookParseOutcome, String> {
    let combined = format!(
        "{} {} {}",
        payload.app_name.trim(),
        payload.title.trim(),
        payload.text.trim()
    )
    .trim()
    .to_string();

    if combined.len() > 2000 {
        return Err("알림 텍스트가 너무 깁니다 (최대 2000자).".to_string());
    }

    // If the caller didn't explicitly supply a structured amount, enforce strict notification filtering
    if payload.amount.is_none() {
        if let Some(reason) = detect_bank_app_reason(&payload.app_name, &combined) {
            return Ok(WebhookParseOutcome::Ignore(reason));
        }
        if let Some(reason) = detect_non_settlement_reason(&combined) {
            return Ok(WebhookParseOutcome::Ignore(reason));
        }
    }

    let platform = payload
        .platform
        .as_deref()
        .and_then(Platform::from_str)
        .or_else(|| detect_platform(&combined))
        .ok_or_else(|| {
            "플랫폼(배민커넥트/쿠팡이츠)을 식별할 수 없습니다. 텍스트에 '배민'/'우아한청년들' 또는 '쿠팡이츠'가 포함되어야 합니다.".to_string()
        })?;

    let base_pay = payload
        .amount
        .or_else(|| extract_won_amount(&combined))
        .ok_or_else(|| "금액(원)을 추출할 수 없습니다.".to_string())?;

    if base_pay <= 0 {
        return Err("금액은 0원보다 커야 합니다.".to_string());
    }

    let delivery_count = payload
        .delivery_count
        .unwrap_or_else(|| extract_delivery_count(&combined));

    let work_date = payload
        .work_date
        .as_deref()
        .map(str::trim)
        .filter(|s| chrono::NaiveDate::parse_from_str(s, "%Y-%m-%d").is_ok())
        .map(ToString::to_string)
        .or_else(|| parse_occurred_date(payload.occurred_at.as_deref()))
        .unwrap_or_else(|| Local::now().format("%Y-%m-%d").to_string());

    let memo = payload
        .memo
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .unwrap_or_else(|| {
            let preview: String = combined.chars().take(80).collect();
            format!("[자동] {}", preview)
        });

    let hash_input = payload
        .event_id
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(&combined);
    let source_hash = compute_source_hash(&work_date, platform, hash_input);

    Ok(WebhookParseOutcome::Create(
        CreateEarningRequest {
            work_date,
            platform,
            delivery_count,
            base_pay,
            promo_pay: payload.promo_pay.unwrap_or(0),
            deduction: payload.deduction.unwrap_or(0).max(0),
            work_minutes: payload.work_minutes.unwrap_or(0).max(0),
            memo,
            on_duplicate: None,
        },
        source_hash,
    ))
}

fn detect_bank_app_reason(app_name: &str, combined: &str) -> Option<String> {
    let app_lower = app_name.to_lowercase();
    let text_lower = combined.to_lowercase();

    let bank_keywords = [
        "콕뱅크",
        "nh콕",
        "올원뱅크",
        "nh올원",
        "nh스마트",
        "농협",
        "카카오뱅크",
        "케이뱅크",
        "토스뱅크",
        "토스",
        "국민은행",
        "kb스타",
        "신한은행",
        "신한sol",
        "쏠뱅크",
        "sol뱅크",
        "우리은행",
        "우리won",
        "하나은행",
        "하나원큐",
        "기업은행",
        "ibk",
        "i-one",
        "새마을금고",
        "mg더뱅킹",
        "신협",
        "우체국",
        "수협",
        "부산은행",
        "경남은행",
        "대구은행",
        "im뱅크",
        "광주은행",
        "전북은행",
        "제주은행",
        "sc제일",
        "씨티은행",
        "뱅크",
        "은행",
        "bank",
        "입출금 알림",
        "입출금알림",
    ];

    for kw in bank_keywords {
        if app_lower.contains(kw) || text_lower.contains(kw) {
            return Some(format!(
                "은행 앱 입출금 알림('{}' 감지)은 화면 자동수집과 중복되므로 제외되었습니다.",
                kw
            ));
        }
    }

    None
}

fn detect_non_settlement_reason(text: &str) -> Option<String> {
    let blocked_keywords = [
        "요청",
        "신규 콜",
        "콜 도착",
        "배차",
        "수락",
        "거절",
        "예상",
        "최대",
        "이벤트",
        "광고",
        "공지",
        "안내",
        "추천",
        "미션 달성 시",
        "까지",
    ];
    for kw in blocked_keywords {
        if text.contains(kw) {
            return Some(format!(
                "미수락 콜 또는 안내성 알림('{}' 포함)이므로 저장하지 않았습니다.",
                kw
            ));
        }
    }

    let confirmed_keywords = [
        "입금",
        "이체",
        "정산 완료",
        "정산완료",
        "정산되었",
        "지급 완료",
        "지급완료",
        "배달 완료",
        "배달완료",
        "운행 완료",
        "수익 확정",
    ];
    if !confirmed_keywords.iter().any(|kw| text.contains(kw)) {
        return Some(
            "확정 수익 키워드(입금/정산 완료/배달 완료 등)가 없어 저장하지 않았습니다.".to_string(),
        );
    }

    None
}

fn detect_platform(text: &str) -> Option<Platform> {
    let lower = text.to_lowercase();
    if lower.contains("배민")
        || lower.contains("우아한청년들")
        || lower.contains("우아한형제들")
        || lower.contains("baemin")
    {
        return Some(Platform::Baemin);
    }
    if lower.contains("쿠팡이츠")
        || lower.contains("쿠팡")
        || lower.contains("coupang")
    {
        return Some(Platform::Coupang);
    }
    None
}

fn extract_won_amount(text: &str) -> Option<i64> {
    // Ignore balance / cumulative totals like "잔액 1,234,567원", "총누적2,034,099원"
    let mut target = text;
    for marker in ["잔액", "총누적", "누적금액", "누적"] {
        if let Some((head, _)) = target.split_once(marker) {
            if !head.trim().is_empty() {
                target = head;
            }
        }
    }
    let chars: Vec<char> = target.chars().collect();
    let mut candidates = Vec::new();

    for (idx, &ch) in chars.iter().enumerate() {
        if ch == '원' && idx > 0 {
            let mut start = idx;
            while start > 0 {
                let prev = chars[start - 1];
                if prev.is_ascii_digit() || prev == ',' || prev == ' ' {
                    start -= 1;
                } else {
                    break;
                }
            }
            let num_str: String = chars[start..idx]
                .iter()
                .filter(|c| c.is_ascii_digit())
                .collect();
            if let Ok(val) = num_str.parse::<i64>() {
                if val > 0 {
                    candidates.push(val);
                }
            }
        }
    }
    candidates.into_iter().next()
}

fn extract_delivery_count(text: &str) -> i64 {
    let chars: Vec<char> = text.chars().collect();
    for (idx, &ch) in chars.iter().enumerate() {
        if ch == '건' && idx > 0 {
            let mut start = idx;
            while start > 0 && (chars[start - 1].is_ascii_digit() || chars[start - 1] == ' ') {
                start -= 1;
            }
            let num_str: String = chars[start..idx]
                .iter()
                .filter(|c| c.is_ascii_digit())
                .collect();
            if let Ok(val) = num_str.parse::<i64>() {
                return val;
            }
        }
    }
    if text.contains("배달완료") || text.contains("배달 완료") {
        1
    } else {
        0
    }
}

pub enum FuelWebhookOutcome {
    Create(CreateFuelRequest, String),
    Ignore {
        status: &'static str,
        reason: String,
        excluded_as_car: bool,
    },
}

pub fn parse_fuel_webhook_payload(
    payload: &FuelWebhookRequest,
) -> Result<FuelWebhookOutcome, String> {
    let combined = format!(
        "{} {} {}",
        payload.app_name.trim(),
        payload.title.trim(),
        payload.text.trim()
    )
    .trim()
    .to_string();

    if combined.len() > 2000 {
        return Err("알림 텍스트가 너무 깁니다 (최대 2000자).".to_string());
    }

    if payload.amount.is_none() && combined.contains("취소") {
        return Ok(FuelWebhookOutcome::Ignore {
            status: "ignored_cancelled",
            reason: "결제 취소 알림이므로 저장하지 않았습니다.".to_string(),
            excluded_as_car: false,
        });
    }

    let has_explicit_station = payload
        .station_name
        .as_deref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);

    if payload.amount.is_none() && !has_explicit_station && !is_fuel_message(&combined) {
        return Ok(FuelWebhookOutcome::Ignore {
            status: "ignored_non_fuel",
            reason: "주유소 결제 알림이 아니므로 저장하지 않았습니다.".to_string(),
            excluded_as_car: false,
        });
    }

    let total_cost = payload
        .amount
        .or_else(|| extract_won_amount(&combined))
        .ok_or_else(|| "결제 금액(원)을 추출할 수 없습니다.".to_string())?;

    if total_cost <= 0 {
        return Err("결제 금액은 0원보다 커야 합니다.".to_string());
    }

    let force = payload.force.unwrap_or(false);
    if total_cost >= 20_000 && !force {
        return Ok(FuelWebhookOutcome::Ignore {
            status: "ignored_car_fuel",
            reason: format!(
                "20,000원 이상({}원)은 자동차 주유로 간주되어 자동 등록에서 제외되었습니다.",
                total_cost
            ),
            excluded_as_car: true,
        });
    }

    let fuel_date = payload
        .fuel_date
        .as_deref()
        .map(str::trim)
        .filter(|s| chrono::NaiveDate::parse_from_str(s, "%Y-%m-%d").is_ok())
        .map(ToString::to_string)
        .unwrap_or_else(|| extract_fuel_date(&combined, payload.occurred_at.as_deref()));

    let station_name = payload
        .station_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .unwrap_or_else(|| extract_station_name(&combined));

    let fuel_type = payload
        .fuel_type
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .unwrap_or_else(|| detect_fuel_type(&combined));

    let memo = payload
        .memo
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .unwrap_or_else(|| {
            let preview: String = combined.chars().take(80).collect();
            format!("[결제알림] {}", preview)
        });

    let hash_input = payload
        .event_id
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(&combined);
    let source_hash = compute_fuel_source_hash(&fuel_date, total_cost, hash_input);

    Ok(FuelWebhookOutcome::Create(
        CreateFuelRequest {
            fuel_date,
            station_name,
            fuel_type,
            liters: payload.liters.unwrap_or(0.0).max(0.0),
            unit_price: payload.unit_price.unwrap_or(0).max(0),
            total_cost,
            odometer: payload.odometer.unwrap_or(0).max(0),
            memo,
            force,
        },
        source_hash,
    ))
}

fn is_fuel_message(text: &str) -> bool {
    let lower = text.to_lowercase();
    let keywords = [
        "주유소",
        "주유",
        "셀프주유",
        "알뜰주유",
        "gs칼텍스",
        "칼텍스",
        "sk에너지",
        "sk주유",
        "s-oil",
        "에쓰오일",
        "에스오일",
        "에스지에너지",
        "주식회사 에스*",
        "주식회사에스*",
        "(주)에스*",
        "(주) 에스*",
        "오일뱅크",
        "현대오일",
        "충전소",
        "휘발유",
        "경유",
    ];
    keywords.iter().any(|kw| lower.contains(kw))
}

fn detect_fuel_type(text: &str) -> String {
    if text.contains("고급휘발유") || text.contains("고급유") {
        "고급휘발유".to_string()
    } else if text.contains("경유") || text.contains("디젤") {
        "경유".to_string()
    } else if text.to_uppercase().contains("LPG") {
        "LPG".to_string()
    } else {
        "휘발유".to_string()
    }
}

fn extract_station_name(text: &str) -> String {
    for token in text.split_whitespace() {
        let mut cleaned = token.trim_matches(|c: char| matches!(c, '(' | ')' | '[' | ']' | ',' | '.'));
        for suffix in ["에서", "으로", "로", "에", "의", "을", "를"] {
            if let Some(stripped) = cleaned.strip_suffix(suffix) {
                if stripped.contains("주유소") || stripped.contains("충전소") || stripped.contains("오일뱅크") {
                    cleaned = stripped;
                    break;
                }
            }
        }
        if cleaned.contains("주유소") || cleaned.contains("충전소") || cleaned.contains("오일뱅크") {
            return cleaned.chars().take(40).collect();
        }
    }
    let brands = [
        ("GS칼텍스", &["gs칼텍스", "칼텍스"][..]),
        ("SK에너지", &["sk에너지", "sk주유"][..]),
        ("S-OIL", &["s-oil", "에쓰오일", "에스오일"][..]),
        (
            "에스지에너지",
            &[
                "에스지에너지",
                "주식회사 에스*",
                "주식회사에스*",
                "(주)에스*",
                "(주) 에스*",
            ][..],
        ),
        ("현대오일뱅크", &["현대오일뱅크", "hd현대오일뱅크", "오일뱅크"][..]),
        ("알뜰주유소", &["알뜰주유"][..]),
        ("주유소", &["주유"][..]),
    ];
    let lower = text.to_lowercase();
    for (label, pats) in brands {
        if pats.iter().any(|p| lower.contains(p)) {
            return label.to_string();
        }
    }
    "주유소".to_string()
}

fn parse_occurred_date(occurred_at: Option<&str>) -> Option<String> {
    let s = occurred_at?.trim();
    if s.is_empty() {
        return None;
    }
    if s.len() >= 10
        && s.as_bytes()[4] == b'-'
        && s.as_bytes()[7] == b'-'
        && s[0..4].chars().all(|c| c.is_ascii_digit())
        && s[5..7].chars().all(|c| c.is_ascii_digit())
        && s[8..10].chars().all(|c| c.is_ascii_digit())
    {
        return Some(s[0..10].to_string());
    }
    if let Ok(num) = s.parse::<i64>() {
        let secs = if num > 1_000_000_000_000 {
            num / 1000
        } else {
            num
        };
        if let Some(dt) = chrono::DateTime::from_timestamp(secs, 0) {
            return Some(dt.with_timezone(&Local).format("%Y-%m-%d").to_string());
        }
    }
    None
}

fn extract_fuel_date(text: &str, occurred_at: Option<&str>) -> String {
    let fallback_date = parse_occurred_date(occurred_at);
    let now = Local::now();
    // Look for YYYY-MM-DD
    for token in text.split_whitespace() {
        let t = token.trim_matches(|c: char| !c.is_ascii_digit() && c != '-' && c != '/');
        if t.len() == 10 && t.chars().nth(4) == Some('-') && t.chars().nth(7) == Some('-') {
            if t[0..4].chars().all(|c| c.is_ascii_digit())
                && t[5..7].chars().all(|c| c.is_ascii_digit())
                && t[8..10].chars().all(|c| c.is_ascii_digit())
            {
                return t.to_string();
            }
        }
        // Look for MM/DD (e.g. 12/01 in Korean card SMS)
        if let Some((mm, dd)) = t.split_once('/') {
            if (1..=2).contains(&mm.len())
                && (1..=2).contains(&dd.len())
                && mm.chars().all(|c| c.is_ascii_digit())
                && dd.chars().all(|c| c.is_ascii_digit())
            {
                if let (Ok(m), Ok(d)) = (mm.parse::<u32>(), dd.parse::<u32>()) {
                    if (1..=12).contains(&m) && (1..=31).contains(&d) {
                        let year = fallback_date
                            .as_deref()
                            .and_then(|fd| fd.get(0..4))
                            .unwrap_or(&now.format("%Y").to_string())
                            .to_string();
                        return format!("{}-{:02}-{:02}", year, m, d);
                    }
                }
            }
        }
    }
    fallback_date.unwrap_or_else(|| now.format("%Y-%m-%d").to_string())
}

fn compute_fuel_source_hash(fuel_date: &str, total_cost: i64, raw: &str) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    let payload = format!("fuel|{}|{}|{}", fuel_date, total_cost, raw.trim());
    for byte in payload.as_bytes() {
        hash ^= *byte as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", hash)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_ignore_bank_app_deposits() {
        let cases = [
            ("NH콕뱅크", "입출금 알림", "농협 입금6,609원 12/08 우아한청년들"),
            ("카카오뱅크", "입금 48,500원", "(주)우아한청년들 정산 입금 잔액 1,250,000원"),
            ("토스", "입금 알림", "쿠팡이츠 32,000원 입금"),
        ];
        for (app, title, text) in cases {
            let req = WebhookNotifyRequest {
                app_name: app.to_string(),
                title: title.to_string(),
                text: text.to_string(),
                platform: None,
                work_date: Some("2026-12-08".to_string()),
                amount: None,
                promo_pay: None,
                deduction: None,
                delivery_count: None,
                work_minutes: None,
                memo: None,
                event_id: None,
                occurred_at: None,
            };
            let outcome = parse_webhook_payload(&req).expect("should evaluate");
            assert!(
                matches!(outcome, WebhookParseOutcome::Ignore(_)),
                "bank app {} should be ignored",
                app
            );
        }
    }

    #[test]
    fn test_parse_coupang_push() {
        let req = WebhookNotifyRequest {
            app_name: "쿠팡이츠 배달파트너".to_string(),
            title: "배달 완료".to_string(),
            text: "배달료 4,300원이 정산되었습니다.".to_string(),
            platform: None,
            work_date: Some("2026-11-27".to_string()),
            amount: None,
            promo_pay: None,
            deduction: None,
            delivery_count: None,
            work_minutes: None,
            memo: None,
            event_id: None,
            occurred_at: None,
        };
        let outcome = parse_webhook_payload(&req).expect("should parse");
        match outcome {
            WebhookParseOutcome::Create(parsed, _) => {
                assert_eq!(parsed.platform, Platform::Coupang);
                assert_eq!(parsed.base_pay, 4300);
                assert_eq!(parsed.delivery_count, 1);
            }
            WebhookParseOutcome::Ignore(r) => panic!("unexpected ignore: {}", r),
        }
    }

    #[test]
    fn test_ignore_unaccepted_call_offer() {
        let req = WebhookNotifyRequest {
            app_name: "배민커넥트".to_string(),
            title: "새로운 배달 요청".to_string(),
            text: "예상 배달료 4,500원 (1.2km)".to_string(),
            platform: None,
            work_date: Some("2026-11-27".to_string()),
            amount: None,
            promo_pay: None,
            deduction: None,
            delivery_count: None,
            work_minutes: None,
            memo: None,
            event_id: None,
            occurred_at: None,
        };
        let outcome = parse_webhook_payload(&req).expect("should evaluate");
        assert!(matches!(outcome, WebhookParseOutcome::Ignore(_)));
    }

    #[test]
    fn test_constant_time_eq() {
        assert!(constant_time_eq("abc123", "abc123"));
        assert!(!constant_time_eq("abc123", "abc124"));
        assert!(!constant_time_eq("abc", "abcd"));
    }

    #[test]
    fn test_parse_fuel_sms_bike_ok() {
        let req = FuelWebhookRequest {
            app_name: "신한카드".to_string(),
            title: "카드 승인".to_string(),
            text: "[Web발신] 신한카드(1234) 승인 11,500원 12/01 14:20 SK에너지 직영주유소".to_string(),
            station_name: None,
            fuel_date: None,
            fuel_type: None,
            amount: None,
            liters: None,
            unit_price: None,
            odometer: None,
            memo: None,
            event_id: None,
            occurred_at: None,
            force: None,
        };
        let outcome = parse_fuel_webhook_payload(&req).expect("should parse");
        match outcome {
            FuelWebhookOutcome::Create(parsed, hash) => {
                assert_eq!(parsed.total_cost, 11500);
                assert_eq!(parsed.station_name, "직영주유소");
                assert!(parsed.fuel_date.ends_with("-12-01"));
                assert!(!hash.is_empty());
            }
            FuelWebhookOutcome::Ignore { reason, .. } => panic!("unexpected ignore: {}", reason),
        }
    }

    #[test]
    fn test_parse_fuel_sms_car_excluded() {
        let req = FuelWebhookRequest {
            app_name: "KB국민카드".to_string(),
            title: "승인 알림".to_string(),
            text: "45,000원 일시불 GS칼텍스 행복주유소".to_string(),
            station_name: None,
            fuel_date: Some("2026-12-01".to_string()),
            fuel_type: None,
            amount: None,
            liters: None,
            unit_price: None,
            odometer: None,
            memo: None,
            event_id: None,
            occurred_at: None,
            force: None,
        };
        let outcome = parse_fuel_webhook_payload(&req).expect("should evaluate");
        match outcome {
            FuelWebhookOutcome::Ignore {
                status,
                excluded_as_car,
                ..
            } => {
                assert_eq!(status, "ignored_car_fuel");
                assert!(excluded_as_car);
            }
            FuelWebhookOutcome::Create(..) => panic!("car fuel >= 20000 should be excluded"),
        }
    }

    #[test]
    fn test_parse_fuel_sms_non_fuel_ignored() {
        let req = FuelWebhookRequest {
            app_name: "카카오페이".to_string(),
            title: "결제 완료".to_string(),
            text: "스타벅스 4,500원 결제".to_string(),
            station_name: None,
            fuel_date: None,
            fuel_type: None,
            amount: None,
            liters: None,
            unit_price: None,
            odometer: None,
            memo: None,
            event_id: None,
            occurred_at: None,
            force: None,
        };
        let outcome = parse_fuel_webhook_payload(&req).expect("should evaluate");
        assert!(matches!(
            outcome,
            FuelWebhookOutcome::Ignore {
                status: "ignored_non_fuel",
                excluded_as_car: false,
                ..
            }
        ));
    }

    #[test]
    fn test_parse_fuel_sms_preserves_occurred_at_on_retry() {
        let req = FuelWebhookRequest {
            app_name: "신한카드".to_string(),
            title: "카드 승인".to_string(),
            text: "10,000원 일시불 GS칼텍스 주유소".to_string(),
            station_name: None,
            fuel_date: None,
            fuel_type: None,
            amount: None,
            liters: None,
            unit_price: None,
            odometer: None,
            memo: None,
            event_id: None,
            occurred_at: Some("2026-11-30 22:15:00".to_string()),
            force: None,
        };
        let outcome = parse_fuel_webhook_payload(&req).expect("should parse");
        match outcome {
            FuelWebhookOutcome::Create(parsed, _) => {
                assert_eq!(parsed.fuel_date, "2026-11-30");
                assert_eq!(parsed.total_cost, 10000);
            }
            FuelWebhookOutcome::Ignore { reason, .. } => panic!("unexpected ignore: {}", reason),
        }
    }

    #[test]
    fn test_parse_fuel_woori_masked_s_corp() {
        let req = FuelWebhookRequest {
            app_name: "우리카드".to_string(),
            title: "우리카드 이용안내".to_string(),
            text: "우리카드(2453) 승인\n홍*동님\n10,914원 일시불\n12/16 15:33\n총누적2,034,099원\n주식회사 에스*".to_string(),
            station_name: None,
            fuel_date: None,
            fuel_type: None,
            amount: None,
            liters: None,
            unit_price: None,
            odometer: None,
            memo: None,
            event_id: None,
            occurred_at: Some("2026-12-16 15:33:00".to_string()),
            force: None,
        };
        let outcome = parse_fuel_webhook_payload(&req).expect("should parse");
        match outcome {
            FuelWebhookOutcome::Create(parsed, _) => {
                assert_eq!(parsed.total_cost, 10914);
                assert_eq!(parsed.station_name, "에스지에너지");
                assert_eq!(parsed.fuel_date, "2026-12-16");
            }
            FuelWebhookOutcome::Ignore { reason, .. } => panic!("unexpected ignore: {}", reason),
        }

        // Unmasked pay app notification (e.g. Samsung Pay / KakaoPay) resolves to the same station name
        let req2 = FuelWebhookRequest {
            app_name: "카카오페이".to_string(),
            title: "결제 완료".to_string(),
            text: "주식회사 에스지에너지 10,914원 우리 신용카드 결제".to_string(),
            station_name: None,
            fuel_date: None,
            fuel_type: None,
            amount: None,
            liters: None,
            unit_price: None,
            odometer: None,
            memo: None,
            event_id: None,
            occurred_at: Some("2026-12-16 15:33:05".to_string()),
            force: None,
        };
        let outcome2 = parse_fuel_webhook_payload(&req2).expect("should parse unmasked");
        match outcome2 {
            FuelWebhookOutcome::Create(parsed, _) => {
                assert_eq!(parsed.total_cost, 10914);
                assert_eq!(parsed.station_name, "에스지에너지");
                assert_eq!(parsed.fuel_date, "2026-12-16");
            }
            FuelWebhookOutcome::Ignore { reason, .. } => panic!("unexpected ignore: {}", reason),
        }
    }
}
