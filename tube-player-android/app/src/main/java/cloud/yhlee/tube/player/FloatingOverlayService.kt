package cloud.yhlee.tube.player

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import cloud.yhlee.tube.R
import cloud.yhlee.tube.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(UnstableApi::class)
class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var playerView: PlayerView? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var playerJob: Job? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controlsVisible = true
    private var sizeStep = 1 // 0=Small(220dp), 1=Medium(280dp), 2=Large(340dp)

    private val hideControlsRunnable = Runnable {
        setControlsVisible(false)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LayoutInflater.from(this).inflate(R.layout.layout_floating_player, null)
        overlayView = root

        val dm = resources.displayMetrics
        val initialWidth = dpToPx(280)
        val initialHeight = (initialWidth * 9) / 16

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            initialWidth,
            initialHeight,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - initialWidth) / 2
            y = dpToPx(96)
        }
        layoutParams = params

        val pv = root.findViewById<PlayerView>(R.id.floating_player_view)
        playerView = pv

        val titleView = root.findViewById<TextView>(R.id.floating_title)
        val progressBar = root.findViewById<ProgressBar>(R.id.floating_progress)
        val btnPlayPause = root.findViewById<ImageButton>(R.id.btn_floating_play_pause)
        val btnRew = root.findViewById<ImageButton>(R.id.btn_floating_rew)
        val btnFf = root.findViewById<ImageButton>(R.id.btn_floating_ff)
        val btnNext = root.findViewById<ImageButton>(R.id.btn_floating_next)
        val btnResize = root.findViewById<ImageButton>(R.id.btn_floating_resize)
        val btnExpand = root.findViewById<ImageButton>(R.id.btn_floating_expand)
        val btnClose = root.findViewById<ImageButton>(R.id.btn_floating_close)

        btnPlayPause.setOnClickListener {
            PlaybackController.togglePlayPause()
            scheduleHideControls()
        }
        btnRew.setOnClickListener {
            PlaybackController.seekBy(-10_000L)
            scheduleHideControls()
        }
        btnFf.setOnClickListener {
            PlaybackController.seekBy(10_000L)
            scheduleHideControls()
        }
        btnNext.setOnClickListener {
            PlaybackController.playNext()
            scheduleHideControls()
        }
        btnResize.setOnClickListener {
            cycleWindowSize()
            scheduleHideControls()
        }
        btnExpand.setOnClickListener {
            pv.player = null
            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_PLAYER, true)
            }
            startActivity(openIntent)
            PlaybackController.stopFloatingPopup(pausePlayback = false)
        }
        btnClose.setOnClickListener {
            pv.player = null
            PlaybackController.stopFloatingPopup(pausePlayback = true)
        }

        // Drag to move + tap to toggle controls
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val touchSlop = dpToPx(6)

        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        val metrics = resources.displayMetrics
                        params.x = (initialX + dx).coerceIn(0, (metrics.widthPixels - params.width).coerceAtLeast(0))
                        params.y = (initialY + dy).coerceIn(dpToPx(24), (metrics.heightPixels - params.height - dpToPx(24)).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        setControlsVisible(!controlsVisible)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching { windowManager.addView(root, params) }
            .onFailure {
                stopSelf()
                return
            }

        scheduleHideControls()

        playerJob = scope.launch {
            PlaybackController.playerInstance.collectLatest { player ->
                pv.player = player
            }
        }

        stateJob = scope.launch {
            PlaybackController.uiState.collectLatest { state ->
                titleView.text = state.currentVideo?.title.orEmpty()
                btnPlayPause.setImageResource(
                    if (state.isPlaying) android.R.drawable.ic_media_pause
                    else android.R.drawable.ic_media_play
                )
                val progress = if (state.durationMs > 0L) {
                    ((state.positionMs * 1000L) / state.durationMs).toInt().coerceIn(0, 1000)
                } else {
                    0
                }
                progressBar.progress = progress
            }
        }
    }

    private fun cycleWindowSize() {
        val root = overlayView ?: return
        val params = layoutParams ?: return
        sizeStep = (sizeStep + 1) % 3
        val widthDp = when (sizeStep) {
            0 -> 210
            1 -> 280
            else -> 340
        }
        val metrics = resources.displayMetrics
        val maxWidth = (metrics.widthPixels * 0.92f).toInt()
        val newW = dpToPx(widthDp).coerceAtMost(maxWidth)
        val newH = (newW * 9) / 16
        params.width = newW
        params.height = newH
        params.x = params.x.coerceIn(0, (metrics.widthPixels - newW).coerceAtLeast(0))
        params.y = params.y.coerceIn(dpToPx(24), (metrics.heightPixels - newH - dpToPx(24)).coerceAtLeast(0))
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        overlayView?.findViewById<View>(R.id.floating_controls)?.visibility =
            if (visible) View.VISIBLE else View.GONE
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (visible) {
            scheduleHideControls()
        }
    }

    private fun scheduleHideControls() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        mainHandler.postDelayed(hideControlsRunnable, 3_000L)
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stateJob?.cancel()
        playerJob?.cancel()
        scope.cancel()
        playerView?.player = null
        playerView = null
        overlayView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        overlayView = null
        PlaybackController.onFloatingPopupStopped()
        super.onDestroy()
    }
}
