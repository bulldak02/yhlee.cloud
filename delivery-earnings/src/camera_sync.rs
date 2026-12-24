use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use chrono::Local;
use serde::{Deserialize, Serialize};

use crate::db::Database;
use crate::models::CreateCameraRequest;

const DATA_GO_KR_PK: &str = "15028200";
const DATA_GO_KR_REFERER: &str = "https://www.data.go.kr/data/15028200/standard.do";
const WEEKLY_INTERVAL_SECS: i64 = 7 * 86_400;

static SYNC_RUNNING: AtomicBool = AtomicBool::new(false);

struct SyncLockGuard;
impl Drop for SyncLockGuard {
    fn drop(&mut self) {
        SYNC_RUNNING.store(false, Ordering::SeqCst);
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct CameraSyncStats {
    pub mode: String,
    pub region: String,
    pub fetched_total: usize,
    pub matched: usize,
    pub added: usize,
    pub skipped: usize,
    pub total_in_db: usize,
    pub synced_at: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct GeocodeCandidate {
    pub title: String,
    pub address: String,
    pub lat: f64,
    pub lng: f64,
}

#[derive(Debug, Deserialize)]
struct ColumListResp {
    #[serde(rename = "totalCount", default)]
    total_count: usize,
    #[serde(rename = "tableVO", default)]
    table_vo: TableVo,
}

#[derive(Debug, Default, Deserialize)]
struct TableVo {
    #[serde(rename = "svcTableNm", default)]
    svc_table_nm: String,
    #[serde(rename = "colNmList", default)]
    col_nm_list: Vec<String>,
}

/// 경찰청·지자체 공개 보도자료 및 브이월드/표준데이터 좌표로 검증된 경기북부(파주·고양) 주요 후면단속 지점 보강 목록
/// (공공데이터포털 표준데이터 '설치장소'에 '후면' 표기가 누락된 신규 후면식 장비 보완용)
fn curated_gyeonggi_north_rear_cameras() -> Vec<(&'static str, CreateCameraRequest)> {
    vec![
        (
            "경기도 파주시 운정 한빛지하차도",
            CreateCameraRequest {
                lat: 37.715901,
                lng: 126.759605,
                road_name: "[파주시] 운정 한빛지하차도 후면단속 (일산방면)".to_string(),
                direction: "운정→일산 방면 (183°)".to_string(),
                speed_limit: 60,
                memo: "경기북부 후면단속 공개지점 (과속·이륜차)".to_string(),
            },
        ),
        (
            "경기도 파주시 운정 한빛지하차도",
            CreateCameraRequest {
                lat: 37.707745,
                lng: 126.759082,
                road_name: "[파주시] 운정 한빛지하차도 후면단속 (운정방면)".to_string(),
                direction: "일산→운정 방면 (3°)".to_string(),
                speed_limit: 60,
                memo: "경기북부 후면단속 공개지점 (과속·이륜차)".to_string(),
            },
        ),
        (
            "경기도 파주시 광탄면 신산2교",
            CreateCameraRequest {
                lat: 37.781170,
                lng: 126.847211,
                road_name: "[파주시] 광탄면 신산2교 후면단속".to_string(),
                direction: "광탄 신산리 구간".to_string(),
                speed_limit: 50,
                memo: "경기북부 후면단속 공개지점 (과속·신호·이륜차)".to_string(),
            },
        ),
        (
            "경기도 파주시 적성면 능어교차로",
            CreateCameraRequest {
                lat: 37.976616,
                lng: 126.920158,
                road_name: "[파주시] 적성면 능어교차로 후면단속 (설마천로)".to_string(),
                direction: "파주→양주 방면 (95°)".to_string(),
                speed_limit: 60,
                memo: "경기북부 후면단속 공개지점 (과속·신호·이륜차)".to_string(),
            },
        ),
        (
            "경기도 파주시 적성면 구읍리 적성삼거리",
            CreateCameraRequest {
                lat: 37.956799,
                lng: 126.926150,
                road_name: "[파주시] 적성면 구읍1리·적성삼거리 후면단속".to_string(),
                direction: "구읍리→설마리 방면 (105°)".to_string(),
                speed_limit: 60,
                memo: "경기북부 후면단속 공개지점 (과속·신호·이륜차)".to_string(),
            },
        ),
        (
            "경기도 파주시 목동동 남북로 심학산지하차도 책향기지하차도",
            CreateCameraRequest {
                lat: 37.721600,
                lng: 126.731700,
                road_name: "[파주시] 남북로 후면단속 (심학산→책향기)".to_string(),
                direction: "심학산지하차도→책향기지하차도 (348°)".to_string(),
                speed_limit: 60,
                memo: "파주 남북로 후면·과속 단속지점".to_string(),
            },
        ),
        (
            "경기도 파주시 목동동 남북로 책향기지하차도 심학산지하차도",
            CreateCameraRequest {
                lat: 37.722091,
                lng: 126.731224,
                road_name: "[파주시] 남북로 후면단속 (책향기→심학산)".to_string(),
                direction: "책향기지하차도→심학산지하차도 (168°)".to_string(),
                speed_limit: 60,
                memo: "파주 남북로 후면·과속 단속지점".to_string(),
            },
        ),
        (
            "경기도 파주시 다율동 다율교차로 파주로",
            CreateCameraRequest {
                lat: 37.734502,
                lng: 126.733948,
                road_name: "[파주시] 다율교차로 단속 (자유로→금촌)".to_string(),
                direction: "자유로→금촌 방면 (66°)".to_string(),
                speed_limit: 60,
                memo: "파주 다율교차로 신호·과속·후면 단속구간".to_string(),
            },
        ),
        (
            "경기도 파주시 와동동 와동교차로 파주로",
            CreateCameraRequest {
                lat: 37.738111,
                lng: 126.744806,
                road_name: "[파주시] 와동교차로 인근 단속 (문발IC→파주시청)".to_string(),
                direction: "문발IC→파주시청 방면 (67°)".to_string(),
                speed_limit: 60,
                memo: "파주 와동교차로 과속·후면 단속구간".to_string(),
            },
        ),
        (
            "경기도 고양시 덕양구 덕은동 덕은한강초등학교",
            CreateCameraRequest {
                lat: 37.581543,
                lng: 126.863811,
                road_name: "[고양시] 덕은한강초교 어린이보호구역 후면·양방향".to_string(),
                direction: "덕은동 어린이보호구역".to_string(),
                speed_limit: 30,
                memo: "경기북부 후면·양방향 단속 공개지점".to_string(),
            },
        ),
    ]
}

pub fn is_rear_or_bidirectional_camera(itlp: &str) -> bool {
    let t = itlp.trim();
    if t.is_empty() {
        return false;
    }
    const STRONG_TOKENS: &[&str] = &[
        "(후면)",
        "[후면]",
        "<후면>",
        "후면단속",
        "후면무인",
        "후면식",
        "후면카메라",
        "후면)",
        "양방향",
        "전후면",
        "전·후면",
        "이륜차",
        "↔",
    ];
    if STRONG_TOKENS.iter().any(|k| t.contains(k)) {
        return true;
    }
    if t.contains("후면") && !t.contains("후면도로") && !t.contains("후면주차") {
        return true;
    }
    false
}

pub fn extract_direction(itlp: &str, road_route_nm: &str) -> String {
    if let (Some(s), Some(e)) = (itlp.rfind('('), itlp.rfind(')')) {
        if e > s + 1 {
            let inside = itlp[s + 1..e].trim();
            if inside.contains('→') || inside.contains("->") || inside.contains('↔') {
                return inside.chars().take(40).collect();
            }
        }
    }
    road_route_nm.trim().chars().take(40).collect()
}

fn is_valid_kr(lat: f64, lng: f64) -> bool {
    lat.is_finite()
        && lng.is_finite()
        && (32.5..=39.2).contains(&lat)
        && (124.0..=132.5).contains(&lng)
}

fn json_str(obj: &serde_json::Value, key: &str) -> String {
    match obj.get(key) {
        Some(serde_json::Value::String(s)) => s.trim().to_string(),
        Some(serde_json::Value::Number(n)) => n.to_string(),
        _ => String::new(),
    }
}

/// 공공데이터포털(data.go.kr) 전국무인교통단속카메라표준데이터(pk=15028200)에서
/// 공식 단속카메라 좌표를 직접 받아 DB에 중복 없이 자동 등록한다.
/// - mode = "rear_nationwide": 전국 후면·양방향 명시 과속/신호 카메라 + 경기북부 공개 후면지점
/// - mode = "region_all": 선택한 region(예: 파주시, 고양시)의 과속·신호 카메라 전체(주정차 제외, 최대 600건)
pub async fn sync_public_cameras(
    db: &Database,
    user_id: i64,
    reporter_name: &str,
    mode: &str,
    region: &str,
) -> Result<CameraSyncStats, String> {
    if SYNC_RUNNING
        .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
        .is_err()
    {
        return Err("이미 공공데이터 동기화가 진행 중입니다. 잠시 후 다시 시도해 주세요.".to_string());
    }
    let _guard = SyncLockGuard;

    let norm_mode = if mode == "region_all" {
        "region_all"
    } else {
        "rear_nationwide"
    };
    let region_trim = region.trim();
    if norm_mode == "region_all" && region_trim.chars().count() < 2 {
        return Err("지역 전체 동기화 시 지역명(예: 파주시, 고양시)을 2글자 이상 입력하세요.".to_string());
    }

    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(12))
        .timeout(Duration::from_secs(40))
        .user_agent("Mozilla/5.0 (compatible; yhlee-delivery-camera-sync/1.0)")
        .build()
        .map_err(|e| format!("HTTP 클라이언트 생성 실패: {}", e))?;

    let hdr_url = format!(
        "https://www.data.go.kr/download/columList.json?pk={}&ext=JSON",
        DATA_GO_KR_PK
    );
    let hdr: ColumListResp = client
        .get(&hdr_url)
        .header("Referer", DATA_GO_KR_REFERER)
        .send()
        .await
        .map_err(|e| format!("공공데이터포털 메타 조회 실패: {}", e))?
        .error_for_status()
        .map_err(|e| format!("공공데이터포털 응답 오류: {}", e))?
        .json()
        .await
        .map_err(|e| format!("공공데이터포털 메타 파싱 실패: {}", e))?;

    if hdr.total_count == 0 || hdr.table_vo.svc_table_nm.is_empty() {
        return Err("공공데이터포털 데이터셋 메타 정보가 비어 있습니다.".to_string());
    }

    let per_page = 10_000usize;
    let total_pages = ((hdr.total_count + per_page - 1) / per_page).min(8);

    let mut fetched_total = 0usize;
    let mut matched_items: Vec<CreateCameraRequest> = Vec::new();
    let max_items = if norm_mode == "region_all" { 600 } else { 1200 };

    for page in 1..=total_pages {
        let mut query_pairs: Vec<(String, String)> = Vec::with_capacity(hdr.table_vo.col_nm_list.len() + 6);
        query_pairs.push(("publicDataPk".to_string(), DATA_GO_KR_PK.to_string()));
        query_pairs.push(("totalCount".to_string(), hdr.total_count.to_string()));
        query_pairs.push(("svcTableNm".to_string(), hdr.table_vo.svc_table_nm.clone()));
        query_pairs.push(("perPage".to_string(), per_page.to_string()));
        query_pairs.push(("page".to_string(), page.to_string()));
        for col in &hdr.table_vo.col_nm_list {
            query_pairs.push(("colNmList".to_string(), col.clone()));
        }

        let resp = client
            .get("https://www.data.go.kr/download/standard.json")
            .header("Referer", DATA_GO_KR_REFERER)
            .query(&query_pairs)
            .send()
            .await
            .map_err(|e| format!("공공데이터포털 {}페이지 수신 실패: {}", page, e))?
            .error_for_status()
            .map_err(|e| format!("공공데이터포털 {}페이지 응답 오류: {}", page, e))?;

        let rows: Vec<serde_json::Value> = resp
            .json()
            .await
            .map_err(|e| format!("공공데이터포털 {}페이지 JSON 파싱 실패: {}", page, e))?;

        fetched_total += rows.len();

        for row in rows {
            if matched_items.len() >= max_items {
                break;
            }
            // 주정차 CCTV(단속구분 4 / 04) 및 제한속도 0 제외 — 과속·신호·구간 단속만 수집
            let reglt_se = json_str(&row, "REGLT_SE");
            if reglt_se == "4" || reglt_se == "04" {
                continue;
            }
            let speed_limit = json_str(&row, "LMTT_VE").parse::<i64>().unwrap_or(0);
            if speed_limit <= 0 {
                continue;
            }
            let lat = match json_str(&row, "LATITUDE").parse::<f64>() {
                Ok(v) => v,
                Err(_) => continue,
            };
            let lng = match json_str(&row, "LONGITUDE").parse::<f64>() {
                Ok(v) => v,
                Err(_) => continue,
            };
            if !is_valid_kr(lat, lng) {
                continue;
            }

            let ctprvn = json_str(&row, "CTPRVN_NM");
            let signgu = json_str(&row, "SIGNGU_NM");
            let road_route = json_str(&row, "ROAD_ROUTE_NM");
            let itlp = json_str(&row, "ITLPC");
            let lnmadr = json_str(&row, "LNMADR");
            let rdnmadr = json_str(&row, "RDNMADR");
            let ref_date = json_str(&row, "REFERENCE_DATE");
            let inst_year = json_str(&row, "INSTALLATION_YEAR");

            if !region_trim.is_empty() {
                let hay = format!("{} {} {} {} {}", ctprvn, signgu, lnmadr, rdnmadr, itlp);
                if !hay.contains(region_trim) {
                    continue;
                }
            }

            let is_rear = is_rear_or_bidirectional_camera(&itlp);
            if norm_mode == "rear_nationwide" && !is_rear {
                continue;
            }

            let city_tag = if !signgu.is_empty() {
                format!("[{}] ", signgu)
            } else if !ctprvn.is_empty() {
                format!("[{}] ", ctprvn)
            } else {
                String::new()
            };
            let place_label = if !itlp.is_empty() {
                itlp.clone()
            } else if !road_route.is_empty() {
                road_route.clone()
            } else {
                "무인단속카메라".to_string()
            };
            let road_name: String = format!("{}{}", city_tag, place_label).chars().take(80).collect();
            let direction = extract_direction(&itlp, &road_route);
            let kind_label = if is_rear {
                "공공데이터 후면·양방향"
            } else if reglt_se == "2" || reglt_se == "02" || reglt_se.contains('2') {
                "공공데이터 신호·과속"
            } else {
                "공공데이터 과속단속"
            };
            let date_tag = if !ref_date.is_empty() {
                ref_date
            } else if !inst_year.is_empty() {
                format!("{}년", inst_year)
            } else {
                "최신".to_string()
            };
            let memo = format!("{} ({})", kind_label, date_tag);

            matched_items.push(CreateCameraRequest {
                lat,
                lng,
                road_name,
                direction,
                speed_limit,
                memo,
            });
        }
    }

    // 전국 후면 모드(또는 경기/파주/고양 포함 시) 공개 후면단속 보강 지점도 함께 반영
    if norm_mode == "rear_nationwide" {
        for (hay, item) in curated_gyeonggi_north_rear_cameras() {
            if region_trim.is_empty() || hay.contains(region_trim) {
                matched_items.push(item);
            }
        }
    }

    let matched = matched_items.len();
    let mut added = 0usize;
    let mut skipped = 0usize;
    for item in &matched_items {
        match db.create_rear_camera(user_id, reporter_name, item) {
            Ok((_, false)) => added += 1,
            Ok((_, true)) => skipped += 1,
            Err(_) => skipped += 1,
        }
    }

    let total_in_db = db.count_rear_cameras();
    let synced_at = Local::now().format("%Y-%m-%d %H:%M").to_string();
    let now_epoch = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let summary = format!(
        "{} · {} (신규 +{} / 중복 {} · 총 {}건)",
        if norm_mode == "region_all" {
            format!("{} 전체", region_trim)
        } else if region_trim.is_empty() {
            "전국 후면·양방향".to_string()
        } else {
            format!("{} 후면·양방향", region_trim)
        },
        synced_at,
        added,
        skipped,
        total_in_db
    );
    let _ = db.set_setting("camera_last_sync_at", &synced_at);
    let _ = db.set_setting("camera_last_sync_summary", &summary);
    if norm_mode == "rear_nationwide" && region_trim.is_empty() {
        let _ = db.set_setting("camera_last_auto_epoch", &now_epoch.to_string());
    }

    Ok(CameraSyncStats {
        mode: norm_mode.to_string(),
        region: region_trim.to_string(),
        fetched_total,
        matched,
        added,
        skipped,
        total_in_db,
        synced_at,
    })
}

/// 서버 기동 6초 후 초기 자동 등록(DB가 비어 있거나 마지막 자동 동기화 후 7일 경과 시) + 매주 자동 갱신
pub fn spawn_weekly_camera_sync(db: Database) {
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_secs(6)).await;
        loop {
            let now_epoch = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs() as i64)
                .unwrap_or(0);
            let last_epoch = db
                .get_setting("camera_last_auto_epoch")
                .and_then(|s| s.parse::<i64>().ok())
                .unwrap_or(0);
            let count = db.count_rear_cameras();
            if count == 0 || now_epoch - last_epoch >= WEEKLY_INTERVAL_SECS {
                match sync_public_cameras(&db, 1, "공공데이터 자동", "rear_nationwide", "").await {
                    Ok(stats) => {
                        println!(
                            "[camera_sync] Auto-sync complete: fetched={}, matched={}, added={}, skipped={}, total={}",
                            stats.fetched_total, stats.matched, stats.added, stats.skipped, stats.total_in_db
                        );
                    }
                    Err(err) => {
                        eprintln!("[camera_sync] Auto-sync skipped/failed: {}", err);
                    }
                }
            }
            tokio::time::sleep(Duration::from_secs(12 * 3600)).await;
        }
    });
}

/// 국토교통부 브이월드 Search API로 장소명/도로명/지번 주소를 위도·경도 좌표로 검색
pub async fn geocode_vworld(query: &str) -> Result<Vec<GeocodeCandidate>, String> {
    let q = query.trim();
    if q.chars().count() < 2 || q.chars().count() > 80 {
        return Err("검색어는 2~80자로 입력하세요.".to_string());
    }
    let api_key = std::env::var("VWORLD_API_KEY")
        .unwrap_or_default()
        .trim()
        .to_string();
    if api_key.is_empty() {
        return Err("서버에 브이월드 API 키가 설정되어 있지 않습니다.".to_string());
    }

    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(6))
        .timeout(Duration::from_secs(10))
        .build()
        .map_err(|e| format!("HTTP 클라이언트 오류: {}", e))?;

    let mut results: Vec<GeocodeCandidate> = Vec::new();
    let searches: &[(&str, Option<&str>)] = &[
        ("place", None),
        ("address", Some("ROAD")),
        ("address", Some("PARCEL")),
    ];

    for (search_type, category) in searches {
        if results.len() >= 5 {
            break;
        }
        let mut params = vec![
            ("service", "search"),
            ("request", "search"),
            ("version", "2.0"),
            ("crs", "EPSG:4326"),
            ("size", "5"),
            ("format", "json"),
            ("type", *search_type),
            ("query", q),
            ("key", api_key.as_str()),
        ];
        if let Some(cat) = category {
            params.push(("category", *cat));
        }

        let resp = match client
            .get("https://api.vworld.kr/req/search")
            .header("Referer", "https://delivery.yhlee.cloud/")
            .query(&params)
            .send()
            .await
        {
            Ok(r) if r.status().is_success() => r,
            _ => continue,
        };

        let val: serde_json::Value = match resp.json().await {
            Ok(v) => v,
            Err(_) => continue,
        };
        let status = val
            .pointer("/response/status")
            .and_then(|v| v.as_str())
            .unwrap_or("");
        if status != "OK" {
            continue;
        }
        let items = match val.pointer("/response/result/items").and_then(|v| v.as_array()) {
            Some(arr) => arr,
            None => continue,
        };

        for item in items {
            if results.len() >= 5 {
                break;
            }
            let lng = item
                .pointer("/point/x")
                .and_then(|v| v.as_str())
                .and_then(|s| s.parse::<f64>().ok())
                .unwrap_or(0.0);
            let lat = item
                .pointer("/point/y")
                .and_then(|v| v.as_str())
                .and_then(|s| s.parse::<f64>().ok())
                .unwrap_or(0.0);
            if !is_valid_kr(lat, lng) {
                continue;
            }
            let title = item
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let road_addr = item
                .pointer("/address/road")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let parcel_addr = item
                .pointer("/address/parcel")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let address = if !road_addr.is_empty() {
                road_addr
            } else {
                parcel_addr
            };
            let display_title = if !title.is_empty() {
                title
            } else if !address.is_empty() {
                address.clone()
            } else {
                q.to_string()
            };
            let dup = results
                .iter()
                .any(|r| (r.lat - lat).abs() < 0.0002 && (r.lng - lng).abs() < 0.0002);
            if !dup {
                results.push(GeocodeCandidate {
                    title: display_title,
                    address,
                    lat,
                    lng,
                });
            }
        }
    }

    Ok(results)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_rear_and_bidirectional_detection() {
        assert!(is_rear_or_bidirectional_camera("내서119안전센터 후면(삼계사거리→중리역)"));
        assert!(is_rear_or_bidirectional_camera("갈운4리마을 입구(횡성↔용두리)<양방향>"));
        assert!(is_rear_or_bidirectional_camera("문산우체국(문산초교↔임진초교)"));
        assert!(is_rear_or_bidirectional_camera("운정 한빛지하차도 이륜차 단속"));
        assert!(!is_rear_or_bidirectional_camera("칠원동 동광아파트후면도로 부근"));
        assert!(!is_rear_or_bidirectional_camera("다율교차로(자유로 → 금촌)"));
        assert!(!is_rear_or_bidirectional_camera("개산초교 입구(미양면 → 개산보건진료소)"));
    }

    #[test]
    fn test_extract_direction() {
        assert_eq!(
            extract_direction("문산우체국(문산초교↔임진초교)", "문향로"),
            "문산초교↔임진초교"
        );
        assert_eq!(
            extract_direction("다율초교 어린이보호구역", "다율로"),
            "다율로"
        );
    }
}
