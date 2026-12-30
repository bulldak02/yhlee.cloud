package cloud.yhlee.tube.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import cloud.yhlee.tube.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ReleaseUpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val tagName: String,
    val downloadUrl: String,
    val apkFileName: String,
    val expectedSha256: String,
    val notes: String,
    val htmlUrl: String
)

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String) : UpdateUiState
    data class Available(val info: ReleaseUpdateInfo, val dismissedBanner: Boolean = false) : UpdateUiState
    data class Downloading(val info: ReleaseUpdateInfo, val progress: Float) : UpdateUiState
    data class ReadyToInstall(val info: ReleaseUpdateInfo, val apkFile: File) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

/**
 * In-app updater that checks GitHub Releases (`yhtube-v*` tags) for signed Release APKs,
 * verifies SHA-256 checksums from the release notes, and launches Android's package installer.
 */
object AppUpdater {

    private const val RELEASES_API_URL =
        "https://api.github.com/repos/bulldak02/yhlee.cloud/releases?per_page=25"
    private const val TAG_PREFIX = "yhtube-v"
    private const val PREFS_NAME = "yhtube_updater_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val AUTO_CHECK_INTERVAL_MS = 30 * 60 * 1000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    fun currentVersion(context: Context): Pair<String, Long> = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        (info.versionName ?: BuildConfig.VERSION_NAME) to PackageInfoCompat.getLongVersionCode(info)
    }.getOrDefault(BuildConfig.VERSION_NAME to BuildConfig.VERSION_CODE.toLong())

    fun dismissBanner() {
        val current = _state.value
        if (current is UpdateUiState.Available) {
            _state.value = current.copy(dismissedBanner = true)
        }
    }

    suspend fun checkForUpdate(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force) {
            val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
            if (now - lastCheck < AUTO_CHECK_INTERVAL_MS) return
            if (_state.value is UpdateUiState.Downloading || _state.value is UpdateUiState.ReadyToInstall) {
                return
            }
        }

        if (force) {
            _state.value = UpdateUiState.Checking
        }

        val (curVer, curCode) = currentVersion(appContext)
        val result = withContext(Dispatchers.IO) {
            runCatching { fetchLatestRelease() }
        }

        result.onFailure { err ->
            if (force) {
                _state.value = UpdateUiState.Error("업데이트 확인 실패: ${err.localizedMessage ?: "네트워크 오류"}")
            }
            return
        }

        prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()
        val latest = result.getOrNull()
        if (latest == null) {
            if (force) {
                _state.value = UpdateUiState.UpToDate(curVer)
            }
            return
        }

        val isNewer = when {
            latest.versionCode > 0L -> latest.versionCode > curCode
            else -> compareSemVer(latest.versionName, curVer) > 0
        }

        if (!isNewer) {
            if (force) {
                _state.value = UpdateUiState.UpToDate(curVer)
            }
            return
        }

        // Reuse already downloaded and verified APK if present
        val cachedApk = getUpdateFile(appContext, latest)
        if (cachedApk.exists() && cachedApk.length() > 100_000L) {
            val verified = withContext(Dispatchers.IO) {
                latest.expectedSha256.isBlank() || sha256OfFile(cachedApk).equals(latest.expectedSha256, ignoreCase = true)
            }
            if (verified) {
                _state.value = UpdateUiState.ReadyToInstall(latest, cachedApk)
                return
            } else {
                cachedApk.delete()
            }
        }

        _state.value = UpdateUiState.Available(latest, dismissedBanner = false)
    }

    suspend fun downloadUpdate(context: Context, info: ReleaseUpdateInfo): File? {
        val appContext = context.applicationContext
        _state.value = UpdateUiState.Downloading(info, 0f)

        val result = withContext(Dispatchers.IO) {
            runCatching {
                val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                // Clean old cached APKs
                updatesDir.listFiles()?.forEach { old ->
                    if (old.name != info.apkFileName) old.delete()
                }
                val tempFile = File(updatesDir, "${info.apkFileName}.part")
                val targetFile = File(updatesDir, info.apkFileName)

                val req = Request.Builder()
                    .url(info.downloadUrl)
                    .header("User-Agent", "YhTube-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("다운로드 HTTP ${resp.code}")
                    }
                    val body = resp.body ?: error("응답 본문이 비어 있습니다.")
                    val total = body.contentLength()
                    val digest = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var lastEmit = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                digest.update(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (total > 0L && now - lastEmit >= 120L) {
                                    lastEmit = now
                                    _state.value = UpdateUiState.Downloading(
                                        info,
                                        (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    )
                                }
                            }
                        }
                    }

                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (info.expectedSha256.isNotBlank() &&
                        !actualSha.equals(info.expectedSha256, ignoreCase = true)
                    ) {
                        tempFile.delete()
                        error("APK SHA-256 무결성 검증 실패")
                    }

                    if (targetFile.exists()) targetFile.delete()
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.copyTo(targetFile, overwrite = true)
                        tempFile.delete()
                    }
                    targetFile
                }
            }
        }

        return result.fold(
            onSuccess = { apkFile ->
                _state.value = UpdateUiState.ReadyToInstall(info, apkFile)
                apkFile
            },
            onFailure = { err ->
                _state.value = UpdateUiState.Error("다운로드 실패: ${err.localizedMessage ?: "오류"}")
                null
            }
        )
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun buildInstallPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )

    fun launchInstaller(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists()) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun fetchLatestRelease(): ReleaseUpdateInfo? {
        val req = Request.Builder()
            .url(RELEASES_API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "YhTube-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("GitHub API HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val arr = JSONArray(body)

            var best: ReleaseUpdateInfo? = null
            for (i in 0 until arr.length()) {
                val rel = arr.optJSONObject(i) ?: continue
                if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue
                val tag = rel.optString("tag_name")
                if (!tag.startsWith(TAG_PREFIX)) continue

                val assets = rel.optJSONArray("assets") ?: continue
                var apkUrl = ""
                var apkName = ""
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url")
                        apkName = name
                        break
                    }
                }
                if (apkUrl.isBlank()) continue

                val ver = tag.removePrefix(TAG_PREFIX).trim()
                val notes = rel.optString("body")
                val codeMatch = Regex("\\(code\\s+(\\d+)\\)").find(notes)
                val vcode = codeMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val shaMatch = Regex("SHA-256:\\s*`?([0-9a-fA-F]{64})`?").find(notes)
                val sha = shaMatch?.groupValues?.getOrNull(1).orEmpty()

                val candidate = ReleaseUpdateInfo(
                    versionName = ver,
                    versionCode = vcode,
                    tagName = tag,
                    downloadUrl = apkUrl,
                    apkFileName = apkName.ifBlank { "yhtube-v$ver.apk" },
                    expectedSha256 = sha,
                    notes = notes,
                    htmlUrl = rel.optString("html_url")
                )

                if (best == null || isCandidateNewer(candidate, best)) {
                    best = candidate
                }
            }
            return best
        }
    }

    private fun isCandidateNewer(a: ReleaseUpdateInfo, b: ReleaseUpdateInfo): Boolean =
        when {
            a.versionCode > 0L && b.versionCode > 0L -> a.versionCode > b.versionCode
            else -> compareSemVer(a.versionName, b.versionName) > 0
        }

    private fun compareSemVer(a: String, b: String): Int {
        val pa = a.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun getUpdateFile(context: Context, info: ReleaseUpdateInfo): File =
        File(File(context.cacheDir, "updates"), info.apkFileName)

    private fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
