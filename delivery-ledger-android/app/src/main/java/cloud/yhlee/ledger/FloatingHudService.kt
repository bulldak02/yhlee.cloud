package cloud.yhlee.ledger

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/**
 * 배민·쿠팡 앱 위에 작고 드래그 가능한 반투명 미니 HUD를 띄우는 오버레이 서비스.
 * - 오늘 순수익 · 배달 건수 · 실시간 시급 · 운행/대기 타이머 · 후면단속 경고를 앱 전환 없이 확인
 * - 원터치로 [콜대기 / 조리대기 / 배달중 / 📷단속제보] 전환 및 접기/펼치기 지원
 */
class FloatingHudService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var store: SecureAuthStore
    private lateinit var db: LocalLedgerDb
    private val handler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var expanded = true

    private lateinit var tvHeader: TextView
    private lateinit var tvSub: TextView
    private lateinit var tvCamWarn: TextView
    private lateinit var expandedBox: LinearLayout
    private lateinit var btnToggle: TextView
    private lateinit var chipCall: TextView
    private lateinit var chipCook: TextView
    private lateinit var chipDeliver: TextView
    private lateinit var chipPause: TextView

    private var cachedTodaySummary: LedgerSummary? = null
    private var hudTickCount = 0
    private var screenInteractive = true
    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    handler.removeCallbacks(refresher)
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    hudTickCount = 0
                    handler.removeCallbacks(refresher)
                    handler.post(refresher)
                }
            }
        }
    }

    private val refresher = object : Runnable {
        override fun run() {
            if (!screenInteractive) return
            val running = RideStateBus.isRunning
            val reloadEvery = if (running) 15 else 6
            refreshHudContent(forceDbReload = (hudTickCount % reloadEvery == 0))
            hudTickCount++
            handler.postDelayed(this, if (running) 1_000L else 5_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        store = SecureAuthStore(applicationContext)
        db = LocalLedgerDb(applicationContext)
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        screenInteractive = pm?.isInteractive ?: true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        }
        isShowing = true
        createOverlayView()
        if (screenInteractive) handler.post(refresher)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_ALPHA -> {
                applySavedAlpha()
                return START_STICKY
            }
        }
        return START_STICKY
    }

    private fun applySavedAlpha() {
        val pct = store.getHudAlphaPct().coerceIn(25, 100)
        rootView?.alpha = pct / 100f
    }

    private fun createOverlayView() {
        val dp = resources.displayMetrics.density
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E60F172A"))
            cornerRadius = 14 * dp
            setStroke((1.2f * dp).toInt().coerceAtLeast(1), Color.parseColor("#38BDF8"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            alpha = store.getHudAlphaPct().coerceIn(25, 100) / 100f
            val hp = (10 * dp).toInt()
            val vp = (8 * dp).toInt()
            setPadding(hp, vp, hp, vp)
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        tvHeader = TextView(this).apply {
            text = "🛵 배달장부 HUD"
            setTextColor(Color.parseColor("#34D399"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        btnToggle = TextView(this).apply {
            text = "접기"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10.5f
            setPadding((8 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
            setOnClickListener {
                expanded = !expanded
                expandedBox.visibility = if (expanded) View.VISIBLE else View.GONE
                text = if (expanded) "접기" else "펼침"
                refreshHudContent()
            }
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#F87171"))
            textSize = 12f
            setPadding((6 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
            setOnClickListener {
                QuickOverlayService.clearHudPausedFlag()
                stopSelf()
            }
        }

        val btnAlpha = TextView(this).apply {
            text = "◐"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setPadding((6 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
            setOnClickListener {
                val cur = store.getHudAlphaPct()
                val next = when {
                    cur > 80 -> 70
                    cur > 58 -> 50
                    cur > 38 -> 30
                    cur < 100 -> 100
                    else -> 90
                }
                store.setHudAlphaPct(next)
                applySavedAlpha()
            }
        }

        topRow.addView(tvHeader)
        topRow.addView(btnAlpha)
        topRow.addView(btnToggle)
        topRow.addView(btnClose)
        container.addView(topRow)

        expandedBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        tvSub = TextView(this).apply {
            text = "오늘 0원 · 0건 · 시급 0원"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
            setPadding(0, (3 * dp).toInt(), 0, (5 * dp).toInt())
        }
        expandedBox.addView(tvSub)

        tvCamWarn = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#FCA5A5"))
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            visibility = View.GONE
            setPadding(0, 0, 0, (4 * dp).toInt())
        }
        expandedBox.addView(tvCamWarn)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipCall = makeChip("콜대기", "#0369A1") { sendRidePhase(RidePhase.WAIT_CALL) }
        chipCook = makeChip("조리", "#B45309") { sendRidePhase(RidePhase.WAIT_COOK) }
        chipDeliver = makeChip("배달", "#047857") { sendRidePhase(RidePhase.DELIVERING) }
        chipPause = makeChip("휴식", "#475569") { sendRidePhase(RidePhase.PAUSED) }
        btnRow.addView(chipCall)
        btnRow.addView(chipCook)
        btnRow.addView(chipDeliver)
        btnRow.addView(chipPause)
        val camChip = makeChip("📷", "#BE123C") {
            val i = Intent(this, RideTrackerService::class.java).apply {
                action = if (RideTrackerService.isReportingCamera30s) {
                    RideTrackerService.ACTION_CANCEL_CAMERA_REPORT
                } else {
                    RideTrackerService.ACTION_REPORT_CAMERA
                }
            }
            if (!RideStateBus.isRunning && !RideTrackerService.isReportingCamera30s && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i)
            } else {
                startService(i)
            }
        }
        camChip.setOnLongClickListener {
            startService(Intent(this, RideTrackerService::class.java).apply {
                action = RideTrackerService.ACTION_UNDO_LAST_CAMERA
            })
            true
        }
        btnRow.addView(camChip)
        expandedBox.addView(btnRow)

        container.addView(expandedBox)

        val (savedX, savedY) = store.getHudPos()
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        topRow.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    lp.x = startX + dx
                    lp.y = startY + dy
                    runCatching { wm.updateViewLayout(container, lp) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        store.saveHudPos(lp.x, lp.y)
                    } else {
                        val openApp = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        startActivity(openApp)
                    }
                    true
                }
                else -> false
            }
        }

        rootView = container
        params = lp
        runCatching { wm.addView(container, lp) }
    }

    private fun makeChip(label: String, bgHex: String, onClick: () -> Unit): TextView {
        val dp = resources.displayMetrics.density
        val chipBg = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = 8 * dp
        }
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            background = chipBg
            setPadding((7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                rightMargin = (4 * dp).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun sendRidePhase(phase: RidePhase) {
        if (!RideStateBus.isRunning) {
            val hasLoc = androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasLoc) {
                android.widget.Toast.makeText(this, "앱에서 '▶ 운행 시작'으로 위치 권한을 먼저 허용해 주세요.", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            val startIntent = Intent(this, RideTrackerService::class.java).apply {
                action = RideTrackerService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(startIntent)
            } else {
                startService(startIntent)
            }
        }
        val intent = Intent(this, RideTrackerService::class.java).apply {
            action = RideTrackerService.ACTION_SET_PHASE
            putExtra(RideTrackerService.EXTRA_PHASE, phase.name)
        }
        startService(intent)
        refreshHudContent()
    }

    private fun refreshHudContent(forceDbReload: Boolean = false) {
        val snap = RideStateBus.snapshot()
        val today = LocalDate.now().toString()
        val sum = if (forceDbReload || cachedTodaySummary == null) {
            db.getSummary(today, today).also {
                cachedTodaySummary = it
                RideStateBus.updateTodaySummary(today, it.totalNet, it.totalDeliveries)
            }
        } else {
            cachedTodaySummary!!
        }

        val liveTotalSec = sum.totalDurationSec + (if (snap.isRunning) snap.durationSec else 0L)
        val liveDist = sum.totalDistanceKm + (if (snap.isRunning) snap.distanceKm else 0.0)
        val liveHourly = if (liveTotalSec >= 60L) (sum.totalNet * 3600L) / liveTotalSec else 0L
        val fmtNet = String.format(Locale.KOREA, "%,d", sum.totalNet)
        val fmtHourly = String.format(Locale.KOREA, "%,d", liveHourly)

        if (!expanded) {
            tvHeader.text = if (snap.isRunning) {
                "🟢 ${fmtCompact(sum.totalNet)} · 시급 ${fmtCompact(liveHourly)}"
            } else {
                "🛵 ${fmtCompact(sum.totalNet)} (${sum.totalDeliveries}건)"
            }
            return
        }

        val pMin = snap.phaseElapsedSec / 60
        val pSec = snap.phaseElapsedSec % 60
        val phaseClock = String.format(Locale.US, "%02d:%02d", pMin, pSec)
        val phaseDot = when (snap.phase) {
            RidePhase.WAIT_CALL -> "🔵"
            RidePhase.WAIT_COOK -> "🟠"
            RidePhase.DELIVERING -> "🟢"
            RidePhase.PAUSED -> "⏸"
            RidePhase.IDLE -> "🛵"
        }
        tvHeader.text = if (snap.isRunning) {
            "$phaseDot ${snap.phase.label} $phaseClock · ${String.format(Locale.US, "%.1f", liveDist)}km"
        } else {
            "🛵 오늘 ${fmtNet}원 (${sum.totalDeliveries}건)"
        }
        tvSub.text = "오늘 ${fmtNet}원 (${sum.totalDeliveries}건) · 시급 ${fmtHourly}원"

        styleChip(chipCall, snap.isRunning && snap.phase == RidePhase.WAIT_CALL, "#0284C7")
        styleChip(chipCook, snap.isRunning && snap.phase == RidePhase.WAIT_COOK, "#D97706")
        styleChip(chipDeliver, snap.isRunning && snap.phase == RidePhase.DELIVERING, "#059669")
        styleChip(chipPause, snap.isRunning && snap.phase == RidePhase.PAUSED, "#64748B")

        if (snap.nearestCameraDistM in 1..350) {
            tvCamWarn.visibility = View.VISIBLE
            tvCamWarn.text = "⚠️ 후면단속 ${snap.nearestCameraDistM}m 앞 (제한 ${snap.nearestCameraSpeed}km/h)"
        } else {
            tvCamWarn.visibility = View.GONE
        }
    }

    private fun styleChip(chip: TextView, active: Boolean, activeHex: String) {
        val bg = chip.background as? GradientDrawable ?: return
        bg.setColor(Color.parseColor(if (active) activeHex else "#1E293B"))
        chip.setTextColor(Color.parseColor(if (active) "#FFFFFF" else "#94A3B8"))
    }

    private fun fmtCompact(v: Long): String =
        if (v >= 10_000L) String.format(Locale.KOREA, "%.1f만", v / 10_000.0) else "${v}원"

    override fun onDestroy() {
        isShowing = false
        handler.removeCallbacks(refresher)
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenReceiverRegistered = false
        }
        rootView?.let { runCatching { wm.removeView(it) } }
        rootView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW = "cloud.yhlee.ledger.HUD_SHOW"
        const val ACTION_HIDE = "cloud.yhlee.ledger.HUD_HIDE"
        const val ACTION_UPDATE_ALPHA = "cloud.yhlee.ledger.HUD_UPDATE_ALPHA"

        @Volatile
        var isShowing: Boolean = false
            private set
    }
}
