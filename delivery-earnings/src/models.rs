use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Platform {
    Baemin,
    Coupang,
}

impl Platform {
    pub fn as_str(&self) -> &'static str {
        match self {
            Platform::Baemin => "baemin",
            Platform::Coupang => "coupang",
        }
    }

    pub fn from_str(value: &str) -> Option<Self> {
        match value.trim().to_lowercase().as_str() {
            "baemin" | "배민" | "배민커넥트" | "baemin_connect" => Some(Platform::Baemin),
            "coupang" | "쿠팡" | "쿠팡이츠" | "coupang_eats" => Some(Platform::Coupang),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EarningEntry {
    pub id: i64,
    pub work_date: String,
    pub platform: Platform,
    pub delivery_count: i64,
    pub base_pay: i64,
    pub promo_pay: i64,
    pub deduction: i64,
    pub net_pay: i64,
    pub work_minutes: i64,
    pub memo: String,
    pub created_at: String,
}

#[derive(Debug, Deserialize)]
pub struct CreateEarningRequest {
    pub work_date: String,
    pub platform: Platform,
    pub delivery_count: i64,
    pub base_pay: i64,
    pub promo_pay: i64,
    pub deduction: i64,
    pub work_minutes: i64,
    #[serde(default)]
    pub memo: String,
    #[serde(default)]
    pub on_duplicate: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct BatchCreateEarningRequest {
    pub items: Vec<CreateEarningRequest>,
    #[serde(default)]
    pub on_duplicate: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct ListQuery {
    pub start_date: Option<String>,
    pub end_date: Option<String>,
    pub platform: Option<String>,
    pub search: Option<String>,
}

#[derive(Debug, Serialize, Default)]
pub struct PlatformStats {
    pub total_net: i64,
    pub total_base: i64,
    pub total_promo: i64,
    pub total_deduction: i64,
    pub delivery_count: i64,
    pub work_minutes: i64,
    pub avg_per_delivery: i64,
    pub hourly_rate: i64,
}

#[derive(Debug, Serialize)]
pub struct DailyBreakdown {
    pub work_date: String,
    pub baemin_net: i64,
    pub coupang_net: i64,
    pub total_net: i64,
    pub delivery_count: i64,
}

#[derive(Debug, Serialize)]
pub struct DashboardSummary {
    pub total_net: i64,
    pub total_deliveries: i64,
    pub total_work_minutes: i64,
    pub avg_per_delivery: i64,
    pub hourly_rate: i64,
    pub baemin: PlatformStats,
    pub coupang: PlatformStats,
    pub daily: Vec<DailyBreakdown>,
    pub monthly_goal: i64,
    pub current_month_net: i64,
}

#[derive(Debug, Serialize, Deserialize)]
pub struct GoalSettings {
    pub monthly_goal: i64,
}

#[derive(Debug, Serialize, Deserialize)]
pub struct FuelSettings {
    pub vehicle_type: String,
}

#[derive(Debug, Deserialize)]
pub struct CsvImportRequest {
    pub csv_text: String,
}

#[derive(Debug, Serialize)]
pub struct CsvImportResponse {
    pub imported: usize,
    pub skipped: usize,
    pub errors: Vec<String>,
}

#[derive(Debug, Deserialize)]
pub struct WebhookNotifyRequest {
    #[serde(default)]
    pub app_name: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub text: String,
    pub platform: Option<String>,
    pub work_date: Option<String>,
    pub amount: Option<i64>,
    pub promo_pay: Option<i64>,
    pub deduction: Option<i64>,
    pub delivery_count: Option<i64>,
    pub work_minutes: Option<i64>,
    pub memo: Option<String>,
    pub event_id: Option<String>,
    pub occurred_at: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct WebhookNotifyResponse {
    pub status: String,
    pub duplicate: bool,
    #[serde(default)]
    pub ignored: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    pub entry: Option<EarningEntry>,
}

#[derive(Debug, Serialize)]
pub struct WebhookTokenResponse {
    pub token: String,
    pub env_managed: bool,
}

#[derive(Debug, Deserialize)]
pub struct OcrScanRequest {
    pub image_base64: String,
    #[serde(default)]
    pub pdf_password: Option<String>,
}

#[derive(Debug, Serialize, Clone)]
pub struct OcrEntryItem {
    pub platform: Option<Platform>,
    pub work_date: String,
    pub delivery_count: i64,
    pub base_pay: i64,
    pub promo_pay: i64,
    pub deduction: i64,
    pub work_minutes: i64,
    pub memo: String,
}

#[derive(Debug, Serialize)]
pub struct OcrScanResponse {
    pub engine: String,
    pub raw_text: String,
    pub entries: Vec<OcrEntryItem>,
}

#[derive(Debug, Clone, Serialize)]
pub struct UserPublic {
    pub id: i64,
    pub username: String,
    pub email: String,
    pub full_name: String,
    pub phone: String,
    pub privacy_agreed_at: String,
    pub role: String,
    pub status: String,
    pub created_at: String,
}

#[derive(Debug, Deserialize)]
pub struct RegisterRequest {
    pub username: String,
    pub email: String,
    pub password: String,
    #[serde(default)]
    pub full_name: String,
    #[serde(default)]
    pub phone: String,
    #[serde(default)]
    pub privacy_agreed: bool,
}

#[derive(Debug, Deserialize)]
pub struct LoginRequest {
    pub username: String,
    pub password: String,
}

#[derive(Debug, Deserialize)]
pub struct ApproveQuery {
    pub token: String,
    pub action: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct FuelLog {
    pub id: i64,
    pub fuel_date: String,
    pub station_name: String,
    pub fuel_type: String,
    pub liters: f64,
    pub unit_price: i64,
    pub total_cost: i64,
    pub odometer: i64,
    pub memo: String,
    pub created_at: String,
}

#[derive(Debug, Deserialize)]
pub struct CreateFuelRequest {
    pub fuel_date: String,
    #[serde(default)]
    pub station_name: String,
    #[serde(default)]
    pub fuel_type: String,
    #[serde(default)]
    pub liters: f64,
    #[serde(default)]
    pub unit_price: i64,
    pub total_cost: i64,
    #[serde(default)]
    pub odometer: i64,
    #[serde(default)]
    pub memo: String,
    #[serde(default)]
    pub force: bool,
}

#[derive(Debug, Serialize)]
pub struct FuelSummary {
    pub total_cost: i64,
    pub total_liters: f64,
    pub avg_unit_price: i64,
    pub fill_count: usize,
}

#[derive(Debug, Serialize)]
pub struct FuelScanResponse {
    pub engine: String,
    pub raw_text: String,
    pub fuel_date: String,
    pub station_name: String,
    pub fuel_type: String,
    pub liters: f64,
    pub unit_price: i64,
    pub total_cost: i64,
    pub excluded_as_car: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub exclude_reason: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct FuelWebhookRequest {
    #[serde(default)]
    pub app_name: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub text: String,
    pub station_name: Option<String>,
    pub fuel_date: Option<String>,
    pub fuel_type: Option<String>,
    pub amount: Option<i64>,
    pub liters: Option<f64>,
    pub unit_price: Option<i64>,
    pub odometer: Option<i64>,
    pub memo: Option<String>,
    pub event_id: Option<String>,
    pub occurred_at: Option<String>,
    pub force: Option<bool>,
}

#[derive(Debug, Serialize)]
pub struct FuelWebhookResponse {
    pub status: String,
    pub duplicate: bool,
    #[serde(default)]
    pub ignored: bool,
    #[serde(default)]
    pub excluded_as_car: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    pub fuel_log: Option<FuelLog>,
}

#[derive(Debug, Deserialize)]
pub struct ScreenSyncItem {
    pub platform: String,
    pub work_date: String,
    pub delivery_count: i64,
    pub base_pay: i64,
    #[serde(default)]
    pub memo: String,
}

#[derive(Debug, Deserialize)]
pub struct ScreenSyncRequest {
    pub items: Vec<ScreenSyncItem>,
}

#[derive(Debug, Serialize)]
pub struct ScreenSyncResponse {
    pub status: String,
    pub duplicate: bool,
    pub created: usize,
    pub updated: usize,
    pub skipped: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct MissionWebhookItem {
    pub platform: String,
    pub work_date: String,
    pub amount: i64,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub claim_key: String,
    #[serde(default)]
    pub source: String,
}

#[derive(Debug, Deserialize)]
pub struct MissionWebhookRequest {
    pub items: Vec<MissionWebhookItem>,
}

#[derive(Debug, Deserialize)]
pub struct ManualMissionRequest {
    pub platform: String,
    pub work_date: String,
    pub amount: i64,
    #[serde(default)]
    pub title: String,
}

#[derive(Debug, Serialize)]
pub struct MissionWebhookResponse {
    pub status: String,
    pub duplicate: bool,
    pub added: usize,
    pub skipped: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MaintenanceLog {
    pub id: i64,
    pub service_date: String,
    pub odometer: i64,
    pub category: String,
    pub item_name: String,
    pub cost: i64,
    pub shop_name: String,
    pub next_due_km: i64,
    pub next_due_date: String,
    pub memo: String,
    pub created_at: String,
}

#[derive(Debug, Deserialize)]
pub struct CreateMaintenanceRequest {
    pub service_date: String,
    #[serde(default)]
    pub odometer: i64,
    #[serde(default)]
    pub category: String,
    pub item_name: String,
    pub cost: i64,
    #[serde(default)]
    pub shop_name: String,
    #[serde(default)]
    pub next_due_km: i64,
    #[serde(default)]
    pub next_due_date: String,
    #[serde(default)]
    pub memo: String,
}

#[derive(Debug, Serialize)]
pub struct MaintenanceSummary {
    pub total_cost: i64,
    pub service_count: usize,
    pub latest_odometer: i64,
    pub estimated_odometer: i64,
    pub gps_distance_since_latest_km: f64,
    pub next_due_label: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TaxSettings {
    pub enabled: bool,
    pub income_tax_rate: f64,
    pub emp_ins_rate: f64,
    pub ind_ins_rate: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RideSession {
    pub id: i64,
    pub work_date: String,
    pub started_at: String,
    pub ended_at: String,
    pub duration_sec: i64,
    pub wait_call_sec: i64,
    pub wait_cook_sec: i64,
    pub delivering_sec: i64,
    pub distance_km: f64,
    pub completed_orders: i64,
    pub track_json: String,
    pub events_json: String,
    pub memo: String,
    pub created_at: String,
}

#[derive(Debug, Deserialize)]
pub struct CreateRideRequest {
    pub work_date: String,
    #[serde(default)]
    pub started_at: String,
    #[serde(default)]
    pub ended_at: String,
    #[serde(default)]
    pub duration_sec: i64,
    #[serde(default)]
    pub wait_call_sec: i64,
    #[serde(default)]
    pub wait_cook_sec: i64,
    #[serde(default)]
    pub delivering_sec: i64,
    #[serde(default)]
    pub distance_km: f64,
    #[serde(default)]
    pub completed_orders: i64,
    #[serde(default)]
    pub track_json: String,
    #[serde(default)]
    pub events_json: String,
    #[serde(default)]
    pub memo: String,
}

#[derive(Debug, Serialize)]
pub struct RideSummary {
    pub session_count: usize,
    pub total_duration_sec: i64,
    pub total_wait_call_sec: i64,
    pub total_wait_cook_sec: i64,
    pub total_delivering_sec: i64,
    pub total_distance_km: f64,
    pub total_orders: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RearCamera {
    pub id: i64,
    pub user_id: i64,
    pub reporter_name: String,
    pub lat: f64,
    pub lng: f64,
    pub road_name: String,
    pub direction: String,
    pub speed_limit: i64,
    pub memo: String,
    pub created_at: String,
}

#[derive(Debug, Deserialize)]
pub struct CreateCameraRequest {
    pub lat: f64,
    pub lng: f64,
    #[serde(default)]
    pub road_name: String,
    #[serde(default)]
    pub direction: String,
    #[serde(default)]
    pub speed_limit: i64,
    #[serde(default)]
    pub memo: String,
}

#[derive(Debug, Deserialize)]
pub struct BatchCameraImportRequest {
    pub items: Vec<CreateCameraRequest>,
}

#[derive(Debug, Deserialize)]
pub struct CameraAutoSyncRequest {
    #[serde(default)]
    pub mode: String,
    #[serde(default)]
    pub region: String,
}

#[derive(Debug, Deserialize)]
pub struct CameraGeocodeQuery {
    #[serde(default)]
    pub q: String,
}

#[derive(Debug, Deserialize)]
pub struct DeleteCameraNearRequest {
    pub lat: f64,
    pub lng: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ActivityLog {
    pub id: i64,
    pub work_date: String,
    pub occurred_at: String,
    pub category: String,
    pub platform: String,
    pub status: String,
    pub message: String,
    pub cycle_seq: i64,
    pub cycle_orders: i64,
    pub cycle_distance_km: f64,
    pub cycle_duration_sec: i64,
    pub start_clock: String,
    pub end_clock: String,
    pub next_anchored: bool,
    pub fee_won: i64,
    pub expected_fee_won: i64,
    pub cook_wait_sec: i64,
    pub order_code: String,
    pub store_name: String,
    pub event_key: String,
    pub created_at: String,
}

#[derive(Debug, Default, Serialize)]
pub struct ActivityLogSummary {
    pub total_logs: usize,
    pub cycle_count: usize,
    pub cycle_total_orders: i64,
    pub cycle_total_km: f64,
    pub cycle_total_sec: i64,
    pub cycle_total_fee_won: i64,
    pub avg_cycle_km: f64,
    pub avg_cycle_sec: i64,
    pub avg_cycle_fee_won: i64,
    pub avg_orders_per_cycle: f64,
    pub avg_sec_per_order: i64,
    pub avg_fee_per_order: i64,
    pub won_per_km: i64,
    pub hourly_wage: i64,
    pub pickup_count: usize,
    pub deliver_count: usize,
    pub avg_cook_wait_sec: i64,
}

#[derive(Debug, Default, Deserialize)]
pub struct ActivityLogQuery {
    pub start_date: Option<String>,
    pub end_date: Option<String>,
    pub category: Option<String>,
    pub platform: Option<String>,
    pub search: Option<String>,
    pub limit: Option<usize>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ActivityLogItemInput {
    #[serde(default)]
    pub work_date: String,
    #[serde(default)]
    pub occurred_at: String,
    #[serde(default)]
    pub category: String,
    #[serde(default)]
    pub platform: String,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub message: String,
    #[serde(default)]
    pub cycle_seq: i64,
    #[serde(default)]
    pub cycle_orders: i64,
    #[serde(default)]
    pub cycle_distance_km: f64,
    #[serde(default)]
    pub cycle_duration_sec: i64,
    #[serde(default)]
    pub start_clock: String,
    #[serde(default)]
    pub end_clock: String,
    #[serde(default)]
    pub next_anchored: bool,
    #[serde(default)]
    pub fee_won: i64,
    #[serde(default)]
    pub expected_fee_won: i64,
    #[serde(default)]
    pub cook_wait_sec: i64,
    #[serde(default)]
    pub order_code: String,
    #[serde(default)]
    pub store_name: String,
    #[serde(default)]
    pub event_key: String,
}

#[derive(Debug, Deserialize)]
pub struct ActivityLogWebhookRequest {
    pub items: Vec<ActivityLogItemInput>,
}

#[derive(Debug, Serialize)]
pub struct ActivityLogWebhookResponse {
    pub status: String,
    pub duplicate: bool,
    pub added: usize,
    pub skipped: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}
