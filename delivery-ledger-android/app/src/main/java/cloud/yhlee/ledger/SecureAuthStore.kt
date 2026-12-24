package cloud.yhlee.ledger

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecureAuthStore(context: Context) {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun getServerUrl(): String =
        prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL

    fun getUsername(): String =
        prefs.getString(KEY_USERNAME, "").orEmpty()

    fun getSessionCookie(): String =
        prefs.getString(KEY_SESSION_COOKIE, "").orEmpty()

    fun getUpdateToken(): String =
        prefs.getString(KEY_UPDATE_TOKEN, "").orEmpty()

    fun saveUpdateToken(token: String) {
        prefs.edit().putString(KEY_UPDATE_TOKEN, token.trim()).apply()
    }

    fun getLastVerifiedAtMs(): Long =
        prefs.getLong(KEY_LAST_VERIFIED_MS, 0L)

    fun isLoggedIn(): Boolean =
        getUsername().isNotBlank() && getSessionCookie().isNotBlank()

    fun hasValidOfflineAccess(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isLoggedIn()) return false
        val verifiedAt = getLastVerifiedAtMs()
        if (verifiedAt <= 0L) return false
        return (nowMs - verifiedAt) in 0L..OFFLINE_GRACE_MS
    }

    fun remainingGraceDays(nowMs: Long = System.currentTimeMillis()): Int {
        val verifiedAt = getLastVerifiedAtMs()
        if (verifiedAt <= 0L) return 0
        val remainMs = (OFFLINE_GRACE_MS - (nowMs - verifiedAt)).coerceAtLeast(0L)
        return ((remainMs + DAY_MS - 1L) / DAY_MS).toInt()
    }

    fun needsOnlineReverify(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isLoggedIn()) return false
        return (nowMs - getLastVerifiedAtMs()) >= REVERIFY_INTERVAL_MS
    }

    fun saveAuth(serverUrl: String, username: String, sessionCookie: String) {
        prefs.edit()
            .putString(KEY_SERVER_URL, serverUrl.trim().trimEnd('/'))
            .putString(KEY_USERNAME, username.trim())
            .putString(KEY_SESSION_COOKIE, sessionCookie.trim())
            .putLong(KEY_LAST_VERIFIED_MS, System.currentTimeMillis())
            .apply()
    }

    fun markVerifiedNow() {
        prefs.edit()
            .putLong(KEY_LAST_VERIFIED_MS, System.currentTimeMillis())
            .apply()
    }

    fun clearAuthOnly() {
        // 인증 세션만 초기화하며, 폰 내부 SQLite 장부 데이터는 절대 삭제하지 않는다.
        prefs.edit()
            .remove(KEY_USERNAME)
            .remove(KEY_SESSION_COOKIE)
            .remove(KEY_UPDATE_TOKEN)
            .remove(KEY_LAST_VERIFIED_MS)
            .apply()
    }

    fun getVehicleType(): String =
        prefs.getString(KEY_VEHICLE_TYPE, "motorcycle") ?: "motorcycle"

    fun setVehicleType(type: String) {
        val clean = if (type == "car") "car" else "motorcycle"
        prefs.edit().putString(KEY_VEHICLE_TYPE, clean).apply()
    }

    fun getLastAutoBackupText(): String =
        prefs.getString(KEY_LAST_BACKUP_TEXT, "기록 없음").orEmpty()

    fun setLastAutoBackupText(ts: String) {
        prefs.edit().putString(KEY_LAST_BACKUP_TEXT, ts).apply()
    }

    fun getMonthlyGoal(): Long =
        prefs.getLong(KEY_MONTHLY_GOAL, 3_000_000L).coerceAtLeast(100_000L)

    fun setMonthlyGoal(goal: Long) {
        prefs.edit().putLong(KEY_MONTHLY_GOAL, goal.coerceAtLeast(100_000L)).apply()
    }

    fun isTaxEnabled(): Boolean = prefs.getBoolean(KEY_TAX_ENABLED, true)
    fun setTaxEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TAX_ENABLED, enabled).apply()
    }

    fun getIncomeTaxRate(): Float = prefs.getFloat(KEY_INCOME_TAX_RATE, 3.3f).coerceIn(0f, 30f)
    fun setIncomeTaxRate(rate: Float) {
        prefs.edit().putFloat(KEY_INCOME_TAX_RATE, rate.coerceIn(0f, 30f)).apply()
    }

    fun getEmpInsRate(): Float = prefs.getFloat(KEY_EMP_INS_RATE, 0.8f).coerceIn(0f, 10f)
    fun setEmpInsRate(rate: Float) {
        prefs.edit().putFloat(KEY_EMP_INS_RATE, rate.coerceIn(0f, 10f)).apply()
    }

    fun getIndInsRate(): Float = prefs.getFloat(KEY_IND_INS_RATE, 0.8f).coerceIn(0f, 10f)
    fun setIndInsRate(rate: Float) {
        prefs.edit().putFloat(KEY_IND_INS_RATE, rate.coerceIn(0f, 10f)).apply()
    }

    fun getTotalTaxRate(): Float =
        if (isTaxEnabled()) getIncomeTaxRate() + getEmpInsRate() + getIndInsRate() else 0f

    fun isCameraAlertEnabled(): Boolean = prefs.getBoolean(KEY_CAM_ALERT_ENABLED, true)
    fun setCameraAlertEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CAM_ALERT_ENABLED, enabled).apply()
    }

    fun getCameraAlertRadiusM(): Int = prefs.getInt(KEY_CAM_ALERT_RADIUS, 300).coerceIn(100, 800)
    fun setCameraAlertRadiusM(radiusM: Int) {
        prefs.edit().putInt(KEY_CAM_ALERT_RADIUS, radiusM.coerceIn(100, 800)).apply()
    }

    fun getHudPos(): Pair<Int, Int> =
        prefs.getInt(KEY_HUD_X, 24) to prefs.getInt(KEY_HUD_Y, 220)

    fun saveHudPos(x: Int, y: Int) {
        prefs.edit().putInt(KEY_HUD_X, x).putInt(KEY_HUD_Y, y).apply()
    }

    fun getHudAlphaPct(): Int = prefs.getInt(KEY_HUD_ALPHA_PCT, 90).coerceIn(25, 100)

    fun setHudAlphaPct(pct: Int) {
        prefs.edit().putInt(KEY_HUD_ALPHA_PCT, pct.coerceIn(25, 100)).apply()
    }

    companion object {
        private const val PREFS_FILE = "delivery_ledger_auth_v1"
        private const val DEFAULT_SERVER_URL = "https://delivery.yhlee.cloud"

        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_USERNAME = "username"
        private const val KEY_SESSION_COOKIE = "session_cookie"
        private const val KEY_UPDATE_TOKEN = "update_token"
        private const val KEY_LAST_VERIFIED_MS = "last_verified_ms"
        private const val KEY_VEHICLE_TYPE = "vehicle_type"
        private const val KEY_LAST_BACKUP_TEXT = "last_backup_text"
        private const val KEY_MONTHLY_GOAL = "monthly_goal"
        private const val KEY_TAX_ENABLED = "tax_enabled"
        private const val KEY_INCOME_TAX_RATE = "income_tax_rate"
        private const val KEY_EMP_INS_RATE = "emp_ins_rate"
        private const val KEY_IND_INS_RATE = "ind_ins_rate"
        private const val KEY_CAM_ALERT_ENABLED = "cam_alert_enabled"
        private const val KEY_CAM_ALERT_RADIUS = "cam_alert_radius_m"
        private const val KEY_HUD_X = "hud_x"
        private const val KEY_HUD_Y = "hud_y"
        private const val KEY_HUD_ALPHA_PCT = "hud_alpha_pct"

        private const val DAY_MS = 24L * 60L * 60L * 1000L
        const val OFFLINE_GRACE_MS = 7L * DAY_MS
        const val REVERIFY_INTERVAL_MS = 12L * 60L * 60L * 1000L
    }
}
