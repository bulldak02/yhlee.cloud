package cloud.yhlee.tube.ui

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import cloud.yhlee.tube.TubeApplication
import cloud.yhlee.tube.data.AppUpdater
import cloud.yhlee.tube.data.ParsedYouTubeLink
import cloud.yhlee.tube.data.ReleaseUpdateInfo
import cloud.yhlee.tube.data.YouTubeRepository
import cloud.yhlee.tube.player.PlaybackController
import cloud.yhlee.tube.ui.screens.MainApp
import cloud.yhlee.tube.ui.theme.YhTubeTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var isInPipModeState by mutableStateOf(false)
    private var pendingChannelUrl by mutableStateOf<String?>(null)
    private var pendingStartFloatingAfterPerm = false
    private var pendingApkToInstall: File? = null

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional permission for media notification on Android 13+ */ }

    private val installPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingApkToInstall
        pendingApkToInstall = null
        if (apk != null && AppUpdater.canRequestPackageInstalls(this)) {
            AppUpdater.launchInstaller(this, apk)
        }
    }

    private val overlayPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (PlaybackController.canDrawOverlays() && pendingStartFloatingAfterPerm) {
            pendingStartFloatingAfterPerm = false
            launchFloatingPopupNow()
        } else {
            pendingStartFloatingAfterPerm = false
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val json = TubeApplication.instance.database.exportBackupJson()
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "로컬 백업을 저장했습니다.", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "백업 저장 실패: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("파일을 읽을 수 없습니다.")
            val count = TubeApplication.instance.database.importBackupJson(raw)
            Toast.makeText(this, "${count}건의 데이터를 복원했습니다.", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "백업 복원 실패: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> PlaybackController.togglePlayPause()
                ACTION_PIP_REWIND -> PlaybackController.seekBy(-10_000L)
                ACTION_PIP_NEXT -> PlaybackController.playNext()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()
        registerPipReceiver()

        // Keep Android 12+ auto-PiP params synchronized with playback state
        lifecycleScope.launch {
            PlaybackController.uiState.collectLatest { state ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isDestroyed && !isFinishing) {
                    runCatching { setPictureInPictureParams(buildPipParams(state.isPlaying)) }
                }
            }
        }

        // Background check for new GitHub Release updates (throttled to 30m)
        lifecycleScope.launch {
            AppUpdater.checkForUpdate(this@MainActivity, force = false)
        }

        handleIncomingIntent(intent)

        setContent {
            YhTubeTheme {
                MainApp(
                    isInPipMode = isInPipModeState,
                    externalChannelToOpen = pendingChannelUrl,
                    onExternalChannelConsumed = { pendingChannelUrl = null },
                    onToggleFullscreen = { toggleFullscreen() },
                    onEnterPip = { enterPipIfPossible() },
                    onStartFloatingPopup = { startFloatingPopupOrAskPermission() },
                    onRequestOverlayPermission = { openOverlayPermissionSettings(startAfter = false) },
                    onHandleLinkInput = { handleRawLinkText(it) },
                    onExportBackup = {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                        exportBackupLauncher.launch("yhtube_backup_$stamp.json")
                    },
                    onImportBackup = {
                        importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    onCheckUpdate = {
                        lifecycleScope.launch {
                            AppUpdater.checkForUpdate(this@MainActivity, force = true)
                        }
                    },
                    onDownloadAndInstallUpdate = { info ->
                        downloadAndInstallUpdate(info)
                    },
                    onInstallReadyApk = { file ->
                        installApkOrAskPermission(file)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        PlaybackController.ensureServiceConnected()
        // If user returned to app while floating popup was open, hand video surface back smoothly
        if (PlaybackController.uiState.value.isFloatingPopupActive) {
            PlaybackController.stopFloatingPopup(pausePlayback = false)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Fallback for Android 8-11 where setAutoEnterEnabled is not available
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && shouldAutoEnterPip()) {
            enterPipIfPossible()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            PlaybackController.setExpanded(true)
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipActionReceiver) }
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) {
            PlaybackController.stopFloatingPopup(pausePlayback = false)
            PlaybackController.setExpanded(true)
            return
        }

        val rawText = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }
        if (!rawText.isNullOrBlank()) {
            handleRawLinkText(rawText)
        }
    }

    private fun handleRawLinkText(rawText: String) {
        when (val parsed = YouTubeRepository.parseLink(rawText)) {
            is ParsedYouTubeLink.Video -> {
                PlaybackController.playUrl(parsed.url, expandPlayer = true)
            }
            is ParsedYouTubeLink.Channel -> {
                pendingChannelUrl = parsed.url
            }
            is ParsedYouTubeLink.Playlist -> {
                Toast.makeText(this, "재생목록을 불러오는 중...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    runCatching { TubeApplication.instance.repository.getPlaylistVideos(parsed.url) }
                        .onSuccess { (_, items) ->
                            if (items.isNotEmpty()) {
                                PlaybackController.playVideo(items.first(), queue = items, expandPlayer = true)
                            } else {
                                Toast.makeText(this@MainActivity, "재생목록에 영상이 없습니다.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .onFailure {
                            Toast.makeText(this@MainActivity, "재생목록을 불러오지 못했습니다.", Toast.LENGTH_SHORT).show()
                        }
                }
            }
            null -> {
                Toast.makeText(this, "지원하는 YouTube 링크가 아닙니다.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleFullscreen() {
        val next = !PlaybackController.uiState.value.isFullscreen
        PlaybackController.setFullscreen(next)
        requestedOrientation = if (next) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        applySystemBarsVisibility(!next)
    }

    private fun applySystemBarsVisibility(visible: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, visible)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun shouldAutoEnterPip(): Boolean {
        val settings = TubeApplication.instance.settingsStore.current
        val state = PlaybackController.uiState.value
        return settings.autoPip &&
            state.currentVideo != null &&
            state.isPlaying &&
            !state.audioOnly &&
            !state.isFloatingPopupActive
    }

    private fun enterPipIfPossible() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "Android 8.0 이상에서 PiP를 지원합니다.", Toast.LENGTH_SHORT).show()
            return
        }
        val state = PlaybackController.uiState.value
        if (state.currentVideo == null) return
        if (state.audioOnly) {
            PlaybackController.setAudioOnly(false)
        }
        PlaybackController.setExpanded(true)
        runCatching {
            enterPictureInPictureMode(buildPipParams(state.isPlaying))
        }.onFailure {
            Toast.makeText(this, "PiP 모드를 시작할 수 없습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildPipParams(isPlaying: Boolean): PictureInPictureParams {
        val actions = listOf(
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_rew),
                "10초 뒤로",
                "10초 뒤로",
                PendingIntent.getBroadcast(
                    this,
                    201,
                    Intent(ACTION_PIP_REWIND).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            ),
            RemoteAction(
                Icon.createWithResource(
                    this,
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                ),
                if (isPlaying) "일시정지" else "재생",
                if (isPlaying) "일시정지" else "재생",
                PendingIntent.getBroadcast(
                    this,
                    202,
                    Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            ),
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_next),
                "다음 영상",
                "다음 영상",
                PendingIntent.getBroadcast(
                    this,
                    203,
                    Intent(ACTION_PIP_NEXT).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(actions)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(shouldAutoEnterPip())
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun startFloatingPopupOrAskPermission() {
        if (PlaybackController.uiState.value.currentVideo == null) return
        if (PlaybackController.canDrawOverlays()) {
            launchFloatingPopupNow()
        } else {
            Toast.makeText(this, "'다른 앱 위에 표시' 권한을 허용하면 팝업 창을 띄울 수 있습니다.", Toast.LENGTH_LONG).show()
            openOverlayPermissionSettings(startAfter = true)
        }
    }

    private fun launchFloatingPopupNow() {
        if (PlaybackController.uiState.value.audioOnly) {
            PlaybackController.setAudioOnly(false)
        }
        if (PlaybackController.startFloatingPopup()) {
            moveTaskToBack(true)
        }
    }

    private fun openOverlayPermissionSettings(startAfter: Boolean) {
        pendingStartFloatingAfterPerm = startAfter
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        overlayPermLauncher.launch(intent)
    }

    private fun downloadAndInstallUpdate(info: ReleaseUpdateInfo) {
        lifecycleScope.launch {
            val file = AppUpdater.downloadUpdate(this@MainActivity, info)
            if (file != null) {
                installApkOrAskPermission(file)
            }
        }
    }

    private fun installApkOrAskPermission(apkFile: File) {
        if (AppUpdater.canRequestPackageInstalls(this)) {
            val ok = AppUpdater.launchInstaller(this, apkFile)
            if (!ok) {
                Toast.makeText(this, "설치 화면을 열지 못했습니다.", Toast.LENGTH_SHORT).show()
            }
        } else {
            pendingApkToInstall = apkFile
            Toast.makeText(
                this,
                "'이 출처 허용'을 켜시면 바로 새 버전을 설치할 수 있습니다.",
                Toast.LENGTH_LONG
            ).show()
            installPermLauncher.launch(AppUpdater.buildInstallPermissionIntent(this))
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun registerPipReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_REWIND)
            addAction(ACTION_PIP_NEXT)
        }
        ContextCompat.registerReceiver(
            this,
            pipActionReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "extra_open_player"
        private const val ACTION_PIP_PLAY_PAUSE = "cloud.yhlee.tube.PIP_PLAY_PAUSE"
        private const val ACTION_PIP_REWIND = "cloud.yhlee.tube.PIP_REWIND"
        private const val ACTION_PIP_NEXT = "cloud.yhlee.tube.PIP_NEXT"
    }
}
