package cloud.yhlee.rider

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecureStore(context: Context) {
    private val prefs: SharedPreferences

    init {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        prefs = EncryptedSharedPreferences.create(
            context.applicationContext,
            "rider_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun saveSession(serverUrl: String, username: String, sessionCookie: String, webhookToken: String) {
        prefs.edit()
            .putString(KEY_SERVER_URL, serverUrl.trimEnd('/'))
            .putString(KEY_USERNAME, username)
            .putString(KEY_SESSION_COOKIE, sessionCookie)
            .putString(KEY_WEBHOOK_TOKEN, webhookToken)
            .apply()
    }

    fun isLoggedIn(): Boolean {
        return !getServerUrl().isBlank() && !getWebhookToken().isBlank() && !getUsername().isBlank()
    }

    fun getServerUrl(): String = prefs.getString(KEY_SERVER_URL, "https://delivery.yhlee.cloud") ?: "https://delivery.yhlee.cloud"
    fun getUsername(): String = prefs.getString(KEY_USERNAME, "") ?: ""
    fun getSessionCookie(): String = prefs.getString(KEY_SESSION_COOKIE, "") ?: ""
    fun getWebhookToken(): String = prefs.getString(KEY_WEBHOOK_TOKEN, "") ?: ""

    fun getVehicleType(): String {
        val v = prefs.getString(KEY_VEHICLE_TYPE, "motorcycle")
        return if (v == "car") "car" else "motorcycle"
    }

    fun setVehicleType(vehicleType: String) {
        val normalized = if (vehicleType == "car") "car" else "motorcycle"
        prefs.edit().putString(KEY_VEHICLE_TYPE, normalized).apply()
    }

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

    fun clearAll() {
        val savedVehicle = getVehicleType()
        val mailServer = getMailServerUrl()
        val mailUser = getMailUsername()
        val mailEmail = getMailEmail()
        val mailToken = getMailPushToken()
        val mailCursor = getMailCursor()
        val mailMode = getMailAlertMode()

        prefs.edit()
            .clear()
            .putString(KEY_VEHICLE_TYPE, savedVehicle)
            .putString(KEY_MAIL_SERVER_URL, mailServer)
            .putString(KEY_MAIL_USERNAME, mailUser)
            .putString(KEY_MAIL_EMAIL, mailEmail)
            .putString(KEY_MAIL_PUSH_TOKEN, mailToken)
            .putString(KEY_MAIL_CURSOR, mailCursor)
            .putString(KEY_MAIL_ALERT_MODE, mailMode)
            .apply()
    }

    // ── yhlee.cloud 웹메일 푸시 알림 (전용 토큰, 비밀번호 미저장) ──

    fun saveMailPush(serverUrl: String, username: String, email: String, pushToken: String, cursor: String) {
        val editor = prefs.edit()
            .putString(KEY_MAIL_SERVER_URL, serverUrl.trim().trimEnd('/'))
            .putString(KEY_MAIL_USERNAME, username)
            .putString(KEY_MAIL_EMAIL, email)
            .putString(KEY_MAIL_PUSH_TOKEN, pushToken)
            .putString(KEY_MAIL_CURSOR, cursor)
        if (!prefs.contains(KEY_MAIL_ALERT_MODE)) {
            editor.putString(KEY_MAIL_ALERT_MODE, MAIL_MODE_REALTIME)
        }
        editor.apply()
    }

    fun isMailConnected(): Boolean {
        return getMailServerUrl().startsWith("https://") &&
            getMailPushToken().isNotBlank() &&
            getMailUsername().isNotBlank()
    }

    fun getMailServerUrl(): String =
        prefs.getString(KEY_MAIL_SERVER_URL, DEFAULT_MAIL_SERVER) ?: DEFAULT_MAIL_SERVER

    fun getMailUsername(): String = prefs.getString(KEY_MAIL_USERNAME, "") ?: ""

    fun getMailEmail(): String = prefs.getString(KEY_MAIL_EMAIL, "") ?: ""

    fun getMailPushToken(): String = prefs.getString(KEY_MAIL_PUSH_TOKEN, "") ?: ""

    fun getMailCursor(): String = prefs.getString(KEY_MAIL_CURSOR, "") ?: ""

    fun setMailCursor(cursor: String) {
        prefs.edit().putString(KEY_MAIL_CURSOR, cursor).apply()
    }

    fun getMailAlertMode(): String {
        val m = prefs.getString(KEY_MAIL_ALERT_MODE, MAIL_MODE_REALTIME)
        return when (m) {
            MAIL_MODE_REALTIME, MAIL_MODE_POWERSAVE, MAIL_MODE_OFF -> m
            else -> MAIL_MODE_REALTIME
        }
    }

    fun setMailAlertMode(mode: String) {
        val normalized = when (mode) {
            MAIL_MODE_POWERSAVE -> MAIL_MODE_POWERSAVE
            MAIL_MODE_OFF -> MAIL_MODE_OFF
            else -> MAIL_MODE_REALTIME
        }
        prefs.edit().putString(KEY_MAIL_ALERT_MODE, normalized).apply()
    }

    fun clearMailPush() {
        prefs.edit()
            .remove(KEY_MAIL_USERNAME)
            .remove(KEY_MAIL_EMAIL)
            .remove(KEY_MAIL_PUSH_TOKEN)
            .remove(KEY_MAIL_CURSOR)
            .apply()
    }

    companion object {
        const val DEFAULT_MAIL_SERVER = "https://mail.yhlee.cloud"
        const val MAIL_MODE_REALTIME = "realtime"
        const val MAIL_MODE_POWERSAVE = "powersave"
        const val MAIL_MODE_OFF = "off"

        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_USERNAME = "username"
        private const val KEY_SESSION_COOKIE = "session_cookie"
        private const val KEY_WEBHOOK_TOKEN = "webhook_token"
        private const val KEY_VEHICLE_TYPE = "vehicle_type"
        private const val KEY_CAM_ALERT_ENABLED = "cam_alert_enabled"
        private const val KEY_CAM_ALERT_RADIUS = "cam_alert_radius_m"
        private const val KEY_HUD_X = "hud_x"
        private const val KEY_HUD_Y = "hud_y"
        private const val KEY_HUD_ALPHA_PCT = "hud_alpha_pct"

        private const val KEY_MAIL_SERVER_URL = "mail_server_url"
        private const val KEY_MAIL_USERNAME = "mail_username"
        private const val KEY_MAIL_EMAIL = "mail_email"
        private const val KEY_MAIL_PUSH_TOKEN = "mail_push_token"
        private const val KEY_MAIL_CURSOR = "mail_cursor"
        private const val KEY_MAIL_ALERT_MODE = "mail_alert_mode"
    }
}
