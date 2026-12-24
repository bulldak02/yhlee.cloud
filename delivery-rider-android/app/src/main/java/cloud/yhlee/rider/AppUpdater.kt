package cloud.yhlee.rider

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ReadyApkUpdate(
    val version: String,
    val versionCode: Long,
    val sha256: String,
    val notes: String,
    val apkFile: File
)

sealed class UpdateCheckOutcome {
    data class Ready(val update: ReadyApkUpdate, val freshlyDownloaded: Boolean) : UpdateCheckOutcome()
    data class UpToDate(val currentVersion: String, val currentCode: Long) : UpdateCheckOutcome()
    data class Skipped(val reason: String) : UpdateCheckOutcome()
    data class Error(val message: String) : UpdateCheckOutcome()
}

/**
 * GitHub Actions -> delivery.yhlee.cloud 자동 게시된 서명 APK를 백그라운드에서 감지·사전 다운로드하고
 * SHA-256 무결성 검증 후 원탭 시스템 업데이터로 연결하는 인앱 업데이터.
 */
object AppUpdater {
    const val EXTRA_TRIGGER_INSTALL = "extra_trigger_install_update"
    private const val PREF_NAME = "rider_app_updater_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_READY_VER = "ready_version"
    private const val KEY_READY_CODE = "ready_version_code"
    private const val KEY_READY_SHA = "ready_sha256"
    private const val KEY_READY_NOTES = "ready_notes"
    private const val KEY_NOTIFIED_CODE = "notified_version_code"

    private const val WORK_NAME = "rider_apk_auto_update_4h"
    private const val CHANNEL_ID = "rider_app_update_channel"
    private const val NOTIF_ID = 49101
    private const val FOREGROUND_THROTTLE_MS = 30 * 60 * 1000L

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun currentVersion(context: Context): Pair<String, Long> {
        return runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            (info.versionName ?: "0.0.0") to PackageInfoCompat.getLongVersionCode(info)
        }.getOrDefault("0.0.0" to 0L)
    }

    fun scheduleBackgroundChecks(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<AppUpdateWorker>(4, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            req
        )
    }

    fun getReadyUpdate(context: Context): ReadyApkUpdate? {
        val (_, curCode) = currentVersion(context)
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val code = prefs.getLong(KEY_READY_CODE, 0L)
        val ver = prefs.getString(KEY_READY_VER, "").orEmpty()
        val sha = prefs.getString(KEY_READY_SHA, "").orEmpty()
        val notes = prefs.getString(KEY_READY_NOTES, "").orEmpty()
        if (code <= 0L || code <= curCode || ver.isBlank()) {
            if (code > 0L && code <= curCode) {
                clearReadyCache(context)
            }
            return null
        }
        val file = apkFileFor(context, code)
        if (!file.exists() || file.length() < 500_000L) {
            return null
        }
        return ReadyApkUpdate(ver, code, sha, notes, file)
    }

    @Synchronized
    fun checkAndDownload(context: Context, force: Boolean = false): UpdateCheckOutcome {
        val appCtx = context.applicationContext
        val store = SecureStore(appCtx)
        if (!store.isLoggedIn()) {
            return UpdateCheckOutcome.Skipped("로그인 후 자동 업데이트를 확인할 수 있습니다.")
        }
        val serverUrl = store.getServerUrl().trim().trimEnd('/')
        val token = store.getWebhookToken().trim()
        if (!serverUrl.startsWith("https://") || token.isBlank()) {
            return UpdateCheckOutcome.Skipped("서버 인증 정보가 없습니다.")
        }

        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && (now - prefs.getLong(KEY_LAST_CHECK_MS, 0L)) < FOREGROUND_THROTTLE_MS) {
            val cached = getReadyUpdate(appCtx)
            return if (cached != null) UpdateCheckOutcome.Ready(cached, false)
            else UpdateCheckOutcome.Skipped("최근 확인 완료")
        }

        val (curVer, curCode) = currentVersion(appCtx)

        return try {
            val infoReq = Request.Builder()
                .url("$serverUrl/api/webhook/app/info")
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            val remote = client.newCall(infoReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return UpdateCheckOutcome.Error("업데이트 확인 실패 (HTTP ${resp.code})")
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val obj = root.optJSONObject("web") ?: root
                if (!obj.optBoolean("available", false)) {
                    return UpdateCheckOutcome.UpToDate(curVer, curCode)
                }
                Triple(
                    obj.optString("version", "").trim(),
                    obj.optLong("version_code", 0L),
                    Triple(
                        obj.optString("sha256", "").trim().lowercase(Locale.ROOT),
                        obj.optLong("size_bytes", 0L),
                        obj.optString("notes", "").trim()
                    )
                )
            }

            prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()

            val rVer = remote.first
            val rCode = remote.second
            val rSha = remote.third.first
            val rNotes = remote.third.third

            if (rCode <= curCode || rVer.isBlank()) {
                clearReadyCache(appCtx)
                return UpdateCheckOutcome.UpToDate(curVer, curCode)
            }

            val destFile = apkFileFor(appCtx, rCode)
            if (destFile.exists() && destFile.length() >= 500_000L) {
                val existingSha = computeSha256(destFile)
                if (rSha.length != 64 || existingSha.equals(rSha, ignoreCase = true)) {
                    saveReadyMeta(prefs, rVer, rCode, existingSha, rNotes)
                    val ready = ReadyApkUpdate(rVer, rCode, existingSha, rNotes, destFile)
                    if (prefs.getLong(KEY_NOTIFIED_CODE, 0L) < rCode) {
                        postUpdateNotification(appCtx, ready)
                        prefs.edit().putLong(KEY_NOTIFIED_CODE, rCode).apply()
                    }
                    return UpdateCheckOutcome.Ready(ready, freshlyDownloaded = false)
                }
            }

            // 백그라운드 APK 사전 다운로드 + 스트리밍 SHA-256 검증
            val dir = updatesDir(appCtx)
            dir.mkdirs()
            val tmpFile = File(dir, "update_${rCode}.apk.tmp")
            if (tmpFile.exists()) tmpFile.delete()

            val dlReq = Request.Builder()
                .url("$serverUrl/api/webhook/app/download/web")
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            var serverHeaderSha = ""
            val actualSha = client.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return UpdateCheckOutcome.Error("APK 다운로드 실패 (HTTP ${resp.code})")
                }
                serverHeaderSha = resp.header("X-Apk-Sha256").orEmpty().trim().lowercase(Locale.ROOT)
                val bodyStream = resp.body?.byteStream()
                    ?: return UpdateCheckOutcome.Error("APK 응답 본문이 비어 있습니다.")

                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(32 * 1024)
                var totalBytes = 0L
                var headerOk = false

                FileOutputStream(tmpFile).use { fos ->
                    while (true) {
                        val n = bodyStream.read(buf)
                        if (n <= 0) break
                        if (totalBytes == 0L && n >= 4) {
                            headerOk = (buf[0] == 0x50.toByte() && buf[1] == 0x4B.toByte() &&
                                buf[2] == 0x03.toByte() && buf[3] == 0x04.toByte())
                        }
                        digest.update(buf, 0, n)
                        fos.write(buf, 0, n)
                        totalBytes += n
                    }
                    fos.fd.sync()
                }
                if (!headerOk || totalBytes < 500_000L) {
                    tmpFile.delete()
                    return UpdateCheckOutcome.Error("다운로드된 APK 파일이 손상되었습니다.")
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }

            val expectedSha = if (rSha.length == 64) rSha else serverHeaderSha
            if (expectedSha.length == 64 && !actualSha.equals(expectedSha, ignoreCase = true)) {
                tmpFile.delete()
                return UpdateCheckOutcome.Error("APK SHA-256 무결성 검증 실패")
            }

            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            cleanupOldApks(dir, keepName = destFile.name)
            saveReadyMeta(prefs, rVer, rCode, actualSha, rNotes)

            val ready = ReadyApkUpdate(rVer, rCode, actualSha, rNotes, destFile)
            postUpdateNotification(appCtx, ready)
            prefs.edit().putLong(KEY_NOTIFIED_CODE, rCode).apply()
            UpdateCheckOutcome.Ready(ready, freshlyDownloaded = true)
        } catch (e: Exception) {
            UpdateCheckOutcome.Error(e.message ?: "업데이트 확인 중 네트워크 오류")
        }
    }

    fun launchInstall(activity: Activity, update: ReadyApkUpdate): Boolean {
        if (!update.apkFile.exists()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
            return false
        }
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            update.apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(installIntent)
        return true
    }

    private fun postUpdateNotification(context: Context, update: ReadyApkUpdate) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "앱 자동 업데이트",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "새 버전 APK가 백그라운드 다운로드되면 원탭 설치 알림을 표시합니다."
            }
            nm.createNotificationChannel(ch)
        }
        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_TRIGGER_INSTALL, true)
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_ID,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val summary = update.notes.ifBlank { "터치 한 번으로 바로 업데이트할 수 있습니다." }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scooter)
            .setContentTitle("📦 배달장부 웹 연동 v${update.version} 준비됨")
            .setContentText("다운로드 완료 · 탭하여 바로 업데이트")
            .setStyle(NotificationCompat.BigTextStyle().bigText("다운로드 완료 · 탭하여 바로 업데이트\n$summary"))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(NOTIF_ID, notif)
    }

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun apkFileFor(context: Context, versionCode: Long): File =
        File(updatesDir(context), "update_${versionCode}.apk")

    private fun cleanupOldApks(dir: File, keepName: String) {
        dir.listFiles()?.forEach { f ->
            if (f.name != keepName) runCatching { f.delete() }
        }
    }

    private fun clearReadyCache(context: Context) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_READY_VER)
            .remove(KEY_READY_CODE)
            .remove(KEY_READY_SHA)
            .remove(KEY_READY_NOTES)
            .apply()
        updatesDir(context).listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun saveReadyMeta(
        prefs: android.content.SharedPreferences,
        ver: String,
        code: Long,
        sha: String,
        notes: String
    ) {
        prefs.edit()
            .putString(KEY_READY_VER, ver)
            .putLong(KEY_READY_CODE, code)
            .putString(KEY_READY_SHA, sha)
            .putString(KEY_READY_NOTES, notes)
            .apply()
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(32 * 1024)
        file.inputStream().use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
