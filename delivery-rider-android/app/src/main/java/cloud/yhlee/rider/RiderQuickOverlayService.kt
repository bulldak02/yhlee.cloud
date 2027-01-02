package cloud.yhlee.rider

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot

/**
 * 쿠팡이츠 배달파트너 · 배민커넥트 원탭 전환 + 볼륨 조절(+/-) 플로팅 퀵 오버레이 서비스 (웹 연동 앱).
 * - 자유 배치(개별 드래그) / 묶음 바(일괄 드래그) 2가지 레이아웃 지원
 * - 운행 중 자동 표시 / 항상 표시(상시) 선택
 * - 버튼별 ON/OFF, 볼륨 스트림(미디어/벨소리/알림), 크기, 불투명도, 위치 잠금 지원
 */
class RiderQuickOverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var audioManager: AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeWindows = ArrayList<Pair<View, WindowManager.LayoutParams>>()

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        isShowing = true
        rebuildOverlays()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_ALPHA -> {
                val a = getAlphaPct(this) / 100f
                for ((v, _) in activeWindows) {
                    v.alpha = a
                }
                return START_STICKY
            }
            else -> {
                if (!shouldBeVisible(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                rebuildOverlays()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        isShowing = false
        mainHandler.removeCallbacksAndMessages(null)
        clearAllWindows()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun clearAllWindows() {
        for ((v, _) in activeWindows) {
            runCatching {
                if (v.isAttachedToWindow) wm.removeViewImmediate(v)
                else wm.removeView(v)
            }
        }
        activeWindows.clear()
    }

    private fun rebuildOverlays() {
        clearAllWindows()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val showCoupang = isShowCoupang(this)
        val showBaemin = isShowBaemin(this)
        val showCamera = isShowCamera(this)
        val showVolume = isShowVolume(this)
        val customApps = getCustomApps(this)
        if (!showCoupang && !showBaemin && !showCamera && !showVolume && customApps.isEmpty()) {
            stopSelf()
            return
        }

        val sizePx = dp(getSizeDp(this))
        val alphaF = getAlphaPct(this) / 100f
        val (screenW, screenH) = getScreenSizePx()

        if (getLayoutMode(this) == LAYOUT_DOCK) {
            buildDockOverlay(showCoupang, showBaemin, showCamera, showVolume, customApps, sizePx, alphaF, screenW, screenH)
        } else {
            if (showCoupang) {
                val defX = ((screenW * 0.28f).toInt()).coerceAtLeast(dp(12))
                val defY = ((screenH * 0.64f).toInt()).coerceAtLeast(dp(96))
                val btn = createAppBubble(
                    pkg = PKG_COUPANG,
                    fallbackText = "쿠팡",
                    fallbackBgHex = "#0EA5E9",
                    fallbackTextHex = "#FFFFFF",
                    ringHex = "#38BDF8",
                    sizePx = sizePx
                )
                addFloatingWindow(
                    root = btn,
                    posKey = KEY_POS_COUPANG,
                    defX = defX,
                    defY = defY,
                    estW = sizePx,
                    estH = sizePx,
                    alphaF = alphaF,
                    screenW = screenW,
                    screenH = screenH,
                    touchTargets = listOf(btn to { launchTargetApp(PKG_COUPANG, "쿠팡이츠 배달파트너") }),
                    exactWindowSize = true
                )
            }
            if (showBaemin) {
                val defX = ((screenW * 0.50f).toInt()).coerceAtLeast(dp(12))
                val defY = ((screenH * 0.64f).toInt()).coerceAtLeast(dp(96))
                val btn = createAppBubble(
                    pkg = PKG_BAEMIN,
                    fallbackText = "배민",
                    fallbackBgHex = "#2AC1BC",
                    fallbackTextHex = "#0F172A",
                    ringHex = "#5EEAD4",
                    sizePx = sizePx
                )
                addFloatingWindow(
                    root = btn,
                    posKey = KEY_POS_BAEMIN,
                    defX = defX,
                    defY = defY,
                    estW = sizePx,
                    estH = sizePx,
                    alphaF = alphaF,
                    screenW = screenW,
                    screenH = screenH,
                    touchTargets = listOf(btn to { launchTargetApp(PKG_BAEMIN, "배민커넥트") }),
                    exactWindowSize = true
                )
            }
            if (showCamera) {
                val defX = ((screenW * 0.72f).toInt()).coerceIn(dp(12), (screenW - sizePx - dp(12)).coerceAtLeast(dp(12)))
                val defY = ((screenH * 0.64f).toInt()).coerceAtLeast(dp(96))
                val btn = createCameraBubble(sizePx)
                addFloatingWindow(
                    root = btn,
                    posKey = KEY_POS_CAMERA,
                    defX = defX,
                    defY = defY,
                    estW = sizePx,
                    estH = sizePx,
                    alphaF = alphaF,
                    screenW = screenW,
                    screenH = screenH,
                    touchTargets = listOf(btn to { triggerCameraReport() }),
                    longPressTargets = mapOf(btn to { undoLastCameraReport() }),
                    exactWindowSize = true
                )
            }
            customApps.forEachIndexed { idx, pkg ->
                val appName = getAppDisplayName(this, pkg)
                val colIdx = idx % 3
                val rowIdx = idx / 3
                val defX = (dp(18) + colIdx * (sizePx + dp(14)))
                    .coerceIn(dp(12), (screenW - sizePx - dp(12)).coerceAtLeast(dp(12)))
                val defY = ((screenH * 0.48f).toInt() - rowIdx * (sizePx + dp(14)))
                    .coerceIn(dp(96), (screenH - sizePx - dp(48)).coerceAtLeast(dp(96)))
                val btn = createAppBubble(
                    pkg = pkg,
                    fallbackText = appName.take(2).ifBlank { "앱" },
                    fallbackBgHex = "#334155",
                    fallbackTextHex = "#F8FAFC",
                    ringHex = "#A78BFA",
                    sizePx = sizePx
                )
                addFloatingWindow(
                    root = btn,
                    posKey = "${KEY_POS_CUSTOM_PREFIX}$pkg",
                    defX = defX,
                    defY = defY,
                    estW = sizePx,
                    estH = sizePx,
                    alphaF = alphaF,
                    screenW = screenW,
                    screenH = screenH,
                    touchTargets = listOf(btn to { launchTargetApp(pkg, appName) }),
                    exactWindowSize = true
                )
            }
            if (showVolume) {
                val volSize = (sizePx * 0.88f).toInt().coerceAtLeast(dp(38))
                val gap = dp(8)
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                val btnPlus = createVolumeBubble("+", "#2563EB", volSize).apply {
                    layoutParams = LinearLayout.LayoutParams(volSize, volSize).apply {
                        bottomMargin = gap
                    }
                }
                val btnMinus = createVolumeBubble("−", "#1D4ED8", volSize).apply {
                    layoutParams = LinearLayout.LayoutParams(volSize, volSize)
                }
                col.addView(btnPlus)
                col.addView(btnMinus)
                val defX = (screenW - volSize - dp(12)).coerceAtLeast(dp(12))
                val defY = ((screenH * 0.30f).toInt()).coerceAtLeast(dp(96))
                addFloatingWindow(
                    root = col,
                    posKey = KEY_POS_VOLUME,
                    defX = defX,
                    defY = defY,
                    estW = volSize,
                    estH = volSize * 2 + gap,
                    alphaF = alphaF,
                    screenW = screenW,
                    screenH = screenH,
                    touchTargets = listOf(
                        btnPlus to { adjustVolume(+1) },
                        btnMinus to { adjustVolume(-1) }
                    )
                )
            }
        }
    }

    private fun buildDockOverlay(
        showCoupang: Boolean,
        showBaemin: Boolean,
        showCamera: Boolean,
        showVolume: Boolean,
        customApps: List<String>,
        sizePx: Int,
        alphaF: Float,
        screenW: Int,
        screenH: Int
    ) {
        val pad = dp(6)
        val gap = dp(6)
        val itemSize = (sizePx * 0.88f).toInt().coerceAtLeast(dp(38))
        val volSize = (itemSize * 0.88f).toInt().coerceAtLeast(dp(36))

        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, dp(8), pad, dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#DD0F172A"))
                setStroke(dp(1) + 1, Color.parseColor("#475569"))
            }
            elevation = dp(8).toFloat()
        }

        val handle = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(Color.parseColor("#94A3B8"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(4)).apply {
                bottomMargin = dp(7)
            }
        }
        dock.addView(handle)

        val targets = ArrayList<Pair<View, (() -> Unit)?>>()
        val longTargets = HashMap<View, () -> Unit>()
        targets.add(dock to null)
        targets.add(handle to null)

        val appViews = ArrayList<View>()
        if (showCoupang) {
            val btn = createAppBubble(
                pkg = PKG_COUPANG,
                fallbackText = "쿠팡",
                fallbackBgHex = "#0EA5E9",
                fallbackTextHex = "#FFFFFF",
                ringHex = "#38BDF8",
                sizePx = itemSize
            )
            appViews.add(btn)
            targets.add(btn to { launchTargetApp(PKG_COUPANG, "쿠팡이츠 배달파트너") })
        }
        if (showBaemin) {
            val btn = createAppBubble(
                pkg = PKG_BAEMIN,
                fallbackText = "배민",
                fallbackBgHex = "#2AC1BC",
                fallbackTextHex = "#0F172A",
                ringHex = "#5EEAD4",
                sizePx = itemSize
            )
            appViews.add(btn)
            targets.add(btn to { launchTargetApp(PKG_BAEMIN, "배민커넥트") })
        }
        if (showCamera) {
            val btn = createCameraBubble(itemSize)
            appViews.add(btn)
            targets.add(btn to { triggerCameraReport() })
            longTargets[btn] = { undoLastCameraReport() }
        }
        for (pkg in customApps) {
            val appName = getAppDisplayName(this, pkg)
            val btn = createAppBubble(
                pkg = pkg,
                fallbackText = appName.take(2).ifBlank { "앱" },
                fallbackBgHex = "#334155",
                fallbackTextHex = "#F8FAFC",
                ringHex = "#A78BFA",
                sizePx = itemSize
            )
            appViews.add(btn)
            targets.add(btn to { launchTargetApp(pkg, appName) })
        }

        val totalItemCount = appViews.size + (if (showVolume) 2 else 0)
        val useTwoCols = totalItemCount > 6
        var estHeight = dp(26)

        if (useTwoCols) {
            val rows = (appViews.size + 1) / 2
            for (r in 0 until rows) {
                val rowLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (r < rows - 1 || showVolume) gap else 0
                    }
                }
                val first = appViews[r * 2].apply {
                    layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
                        if (r * 2 + 1 < appViews.size) marginEnd = gap
                    }
                }
                rowLayout.addView(first)
                if (r * 2 + 1 < appViews.size) {
                    val second = appViews[r * 2 + 1].apply {
                        layoutParams = LinearLayout.LayoutParams(itemSize, itemSize)
                    }
                    rowLayout.addView(second)
                }
                dock.addView(rowLayout)
                estHeight += itemSize + gap
            }
            if (showVolume) {
                if (appViews.isNotEmpty()) {
                    val divider = View(this).apply {
                        setBackgroundColor(Color.parseColor("#334155"))
                        layoutParams = LinearLayout.LayoutParams(itemSize * 2, dp(1)).apply {
                            bottomMargin = gap
                        }
                    }
                    dock.addView(divider)
                    estHeight += gap + dp(1)
                }
                val volRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                val btnPlus = createVolumeBubble("+", "#2563EB", volSize).apply {
                    layoutParams = LinearLayout.LayoutParams(volSize, volSize).apply {
                        marginEnd = gap
                    }
                }
                val btnMinus = createVolumeBubble("−", "#1D4ED8", volSize).apply {
                    layoutParams = LinearLayout.LayoutParams(volSize, volSize)
                }
                volRow.addView(btnPlus)
                volRow.addView(btnMinus)
                dock.addView(volRow)
                targets.add(btnPlus to { adjustVolume(+1) })
                targets.add(btnMinus to { adjustVolume(-1) })
                estHeight += volSize
            }
        } else {
            appViews.forEachIndexed { idx, btn ->
                btn.layoutParams = LinearLayout.LayoutParams(itemSize, itemSize).apply {
                    bottomMargin = if (idx < appViews.lastIndex || showVolume) gap else 0
                }
                dock.addView(btn)
                estHeight += itemSize + gap
            }
            if (showVolume) {
                if (appViews.isNotEmpty()) {
                    val divider = View(this).apply {
                        setBackgroundColor(Color.parseColor("#334155"))
                        layoutParams = LinearLayout.LayoutParams(dp(26), dp(1)).apply {
                            bottomMargin = gap
                        }
                    }
                    dock.addView(divider)
                    estHeight += gap + dp(1)
                }
                val btnPlus = createVolumeBubble("+", "#2563EB", volSize).apply {
                    layoutParams = LinearLayout.LayoutParams(volSize, volSize).apply {
                        bottomMargin = gap
                    }
                }
                val btnMinus = createVolumeBubble("−", "#1D4ED8", volSize).apply {
                    layoutParams = LinearLayout.LayoutParams(volSize, volSize)
                }
                dock.addView(btnPlus)
                dock.addView(btnMinus)
                targets.add(btnPlus to { adjustVolume(+1) })
                targets.add(btnMinus to { adjustVolume(-1) })
                estHeight += volSize * 2 + gap
            }
        }

        val estW = if (useTwoCols) (itemSize * 2 + gap + pad * 2) else (itemSize + pad * 2)
        val defX = (screenW - estW - dp(10)).coerceAtLeast(dp(10))
        val defY = ((screenH * 0.28f).toInt()).coerceAtLeast(dp(96))
        addFloatingWindow(
            root = dock,
            posKey = KEY_POS_DOCK,
            defX = defX,
            defY = defY,
            estW = estW,
            estH = estHeight,
            alphaF = alphaF,
            screenW = screenW,
            screenH = screenH,
            touchTargets = targets,
            longPressTargets = longTargets
        )
    }

    private fun createCameraBubble(sizePx: Int): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            minimumWidth = sizePx
            minimumHeight = sizePx
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#BE123C"))
                setStroke(dp(2), Color.parseColor("#FDA4AF"))
            }
            elevation = dp(6).toFloat()
        }
        val iconScale = (sizePx / dp(52).coerceAtLeast(1).toFloat()).coerceIn(0.75f, 1.25f)
        val tvIcon = TextView(this).apply {
            text = "📷"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f * iconScale)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        val tvLabel = TextView(this).apply {
            text = "단속"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f * iconScale)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        box.addView(tvIcon)
        box.addView(tvLabel)
        return box
    }

    private fun triggerCameraReport() {
        val i = Intent(this, RiderRideService::class.java).apply {
            action = if (RiderRideService.isReportingCamera30s) {
                RiderRideService.ACTION_CANCEL_CAMERA_REPORT
            } else {
                RiderRideService.ACTION_REPORT_CAMERA
            }
        }
        runCatching {
            if (!RiderRideStateBus.isRunning && !RiderRideService.isReportingCamera30s && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i)
            } else {
                startService(i)
            }
        }.onFailure {
            Toast.makeText(applicationContext, "후면단속 제보 실행에 실패했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun undoLastCameraReport() {
        runCatching {
            startService(Intent(this, RiderRideService::class.java).apply {
                action = RiderRideService.ACTION_UNDO_LAST_CAMERA
            })
        }
    }

    private fun createAppBubble(
        pkg: String,
        fallbackText: String,
        fallbackBgHex: String,
        fallbackTextHex: String,
        ringHex: String,
        sizePx: Int
    ): View {
        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            minimumWidth = sizePx
            minimumHeight = sizePx
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(fallbackBgHex))
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = dp(6).toFloat()
        }

        val icon: Drawable? = runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
        if (icon != null) {
            val iv = ImageView(this).apply {
                setImageDrawable(icon)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            }
            container.addView(iv)
        } else {
            val tv = TextView(this).apply {
                text = fallbackText
                setTextColor(Color.parseColor(fallbackTextHex))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            }
            container.addView(tv)
        }

        val ringOverlay = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.parseColor(ringHex))
            }
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        }
        container.addView(ringOverlay)
        return container
    }

    private fun createVolumeBubble(symbol: String, bgHex: String, sizePx: Int): TextView {
        return TextView(this).apply {
            text = symbol
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(bgHex))
                setStroke(dp(1) + 1, Color.parseColor("#93C5FD"))
            }
            elevation = dp(6).toFloat()
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        }
    }

    private fun addFloatingWindow(
        root: View,
        posKey: String,
        defX: Int,
        defY: Int,
        estW: Int,
        estH: Int,
        alphaF: Float,
        screenW: Int,
        screenH: Int,
        touchTargets: List<Pair<View, (() -> Unit)?>>,
        longPressTargets: Map<View, () -> Unit> = emptyMap(),
        exactWindowSize: Boolean = false
    ) {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val (savedX, savedY) = loadPos(this, posKey, defX, defY)
        val clampedX = savedX.coerceIn(0, (screenW - estW).coerceAtLeast(0))
        val clampedY = savedY.coerceIn(dp(24), (screenH - estH).coerceAtLeast(dp(24)))

        val lp = WindowManager.LayoutParams(
            if (exactWindowSize) estW else WindowManager.LayoutParams.WRAP_CONTENT,
            if (exactWindowSize) estH else WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampedX
            y = clampedY
        }

        root.alpha = alphaF
        val dragSlopPx = dp(10).toFloat()

        for ((targetView, onTap) in touchTargets) {
            val onLongPress = longPressTargets[targetView]
            var startX = 0
            var startY = 0
            var downRawX = 0f
            var downRawY = 0f
            var dragging = false
            var longPressFired = false
            var longPressTask: Runnable? = null

            targetView.setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        downRawX = event.rawX
                        downRawY = event.rawY
                        dragging = false
                        longPressFired = false
                        longPressTask?.let { mainHandler.removeCallbacks(it) }
                        if (onTap != null) {
                            v.scaleX = 0.91f
                            v.scaleY = 0.91f
                        }
                        if (onLongPress != null) {
                            val r = Runnable {
                                if (!dragging) {
                                    longPressFired = true
                                    v.scaleX = 1f
                                    v.scaleY = 1f
                                    onLongPress.invoke()
                                }
                            }
                            longPressTask = r
                            mainHandler.postDelayed(r, 650L)
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!isLocked(this)) {
                            val dx = event.rawX - downRawX
                            val dy = event.rawY - downRawY
                            if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > dragSlopPx) {
                                dragging = true
                                longPressTask?.let { mainHandler.removeCallbacks(it) }
                                longPressTask = null
                                if (onTap != null) {
                                    v.scaleX = 1f
                                    v.scaleY = 1f
                                }
                            }
                            if (dragging) {
                                val vw = root.width.takeIf { it > 0 } ?: estW
                                val vh = root.height.takeIf { it > 0 } ?: estH
                                lp.x = (startX + dx.toInt()).coerceIn(0, (screenW - vw).coerceAtLeast(0))
                                lp.y = (startY + dy.toInt()).coerceIn(dp(24), (screenH - vh).coerceAtLeast(dp(24)))
                                runCatching { wm.updateViewLayout(root, lp) }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        longPressTask?.let { mainHandler.removeCallbacks(it) }
                        longPressTask = null
                        if (onTap != null) {
                            v.scaleX = 1f
                            v.scaleY = 1f
                        }
                        if (dragging) {
                            savePos(this, posKey, lp.x, lp.y)
                        } else if (!longPressFired) {
                            onTap?.invoke()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        longPressTask?.let { mainHandler.removeCallbacks(it) }
                        longPressTask = null
                        if (onTap != null) {
                            v.scaleX = 1f
                            v.scaleY = 1f
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        val added = runCatching {
            wm.addView(root, lp)
            true
        }.getOrDefault(false)
        if (added) {
            activeWindows.add(root to lp)
        }
    }

    private fun launchTargetApp(pkg: String, displayName: String) {
        val launchIntent = runCatching { packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        if (launchIntent == null) {
            Toast.makeText(applicationContext, "$displayName 앱이 설치되어 있지 않습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        runCatching { startActivity(launchIntent) }
            .onFailure {
                Toast.makeText(applicationContext, "$displayName 전환에 실패했습니다.", Toast.LENGTH_SHORT).show()
            }
    }

    private fun adjustVolume(delta: Int) {
        val stream = when (getVolumeStream(this)) {
            STREAM_RING -> AudioManager.STREAM_RING
            STREAM_NOTIF -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        val dir = if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching {
            audioManager.adjustStreamVolume(stream, dir, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun getScreenSizePx(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = runCatching { wm.currentWindowMetrics.bounds }.getOrNull()
            if (b != null && b.width() > 0 && b.height() > 0) {
                return b.width() to b.height()
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(dp(320)) to dm.heightPixels.coerceAtLeast(dp(560))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_REFRESH = "cloud.yhlee.rider.QUICK_OVERLAY_REFRESH"
        const val ACTION_HIDE = "cloud.yhlee.rider.QUICK_OVERLAY_HIDE"
        const val ACTION_UPDATE_ALPHA = "cloud.yhlee.rider.QUICK_OVERLAY_ALPHA"

        const val PKG_COUPANG = "com.coupang.mobile.eats.courier"
        const val PKG_BAEMIN = "com.woowahan.bros"

        const val MODE_RIDE_ONLY = "ride_only"
        const val MODE_ALWAYS = "always"

        const val LAYOUT_FREE = "free"
        const val LAYOUT_DOCK = "dock"

        const val STREAM_MUSIC = "music"
        const val STREAM_RING = "ring"
        const val STREAM_NOTIF = "notification"

        const val MIN_SIZE_DP = 40
        const val MAX_SIZE_DP = 68
        const val DEFAULT_SIZE_DP = 52

        const val MIN_ALPHA_PCT = 25
        const val MAX_ALPHA_PCT = 100
        const val DEFAULT_ALPHA_PCT = 85
        const val MAX_CUSTOM_APPS = 8

        private const val PREF_NAME = "rider_quick_overlay_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DISPLAY_MODE = "display_mode"
        private const val KEY_LAYOUT_MODE = "layout_mode"
        private const val KEY_SHOW_COUPANG = "show_coupang"
        private const val KEY_SHOW_BAEMIN = "show_baemin"
        private const val KEY_SHOW_CAMERA = "show_camera"
        private const val KEY_SHOW_VOLUME = "show_volume"
        private const val KEY_CUSTOM_APPS = "custom_apps_csv"
        private const val KEY_VOLUME_STREAM = "volume_stream"
        private const val KEY_SIZE_DP = "size_dp"
        private const val KEY_ALPHA_PCT = "alpha_pct"
        private const val KEY_LOCKED = "locked"
        private const val KEY_HIDE_ON_PAUSE = "hide_on_pause"
        private const val KEY_HIDE_HUD_ON_PAUSE = "hide_hud_on_pause"

        private const val KEY_POS_COUPANG = "pos_coupang"
        private const val KEY_POS_BAEMIN = "pos_baemin"
        private const val KEY_POS_CAMERA = "pos_camera"
        private const val KEY_POS_VOLUME = "pos_volume"
        private const val KEY_POS_DOCK = "pos_dock"
        private const val KEY_POS_CUSTOM_PREFIX = "pos_custom_"

        @Volatile
        var isShowing: Boolean = false
            private set

        @Volatile
        private var hudHiddenByPause: Boolean = false

        private fun prefs(ctx: Context) =
            ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

        fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, false)
        fun setEnabled(ctx: Context, enabled: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
        }

        fun getDisplayMode(ctx: Context): String =
            if (prefs(ctx).getString(KEY_DISPLAY_MODE, MODE_RIDE_ONLY) == MODE_ALWAYS) MODE_ALWAYS else MODE_RIDE_ONLY

        fun setDisplayMode(ctx: Context, mode: String) {
            val v = if (mode == MODE_ALWAYS) MODE_ALWAYS else MODE_RIDE_ONLY
            prefs(ctx).edit().putString(KEY_DISPLAY_MODE, v).apply()
        }

        fun getLayoutMode(ctx: Context): String =
            if (prefs(ctx).getString(KEY_LAYOUT_MODE, LAYOUT_FREE) == LAYOUT_DOCK) LAYOUT_DOCK else LAYOUT_FREE

        fun setLayoutMode(ctx: Context, mode: String) {
            val v = if (mode == LAYOUT_DOCK) LAYOUT_DOCK else LAYOUT_FREE
            prefs(ctx).edit().putString(KEY_LAYOUT_MODE, v).apply()
        }

        fun isShowCoupang(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SHOW_COUPANG, true)
        fun setShowCoupang(ctx: Context, show: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_SHOW_COUPANG, show).apply()
        }

        fun isShowBaemin(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SHOW_BAEMIN, true)
        fun setShowBaemin(ctx: Context, show: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_SHOW_BAEMIN, show).apply()
        }

        fun isShowCamera(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SHOW_CAMERA, true)
        fun setShowCamera(ctx: Context, show: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_SHOW_CAMERA, show).apply()
        }

        fun isShowVolume(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SHOW_VOLUME, true)
        fun setShowVolume(ctx: Context, show: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_SHOW_VOLUME, show).apply()
        }

        fun getCustomApps(ctx: Context): List<String> {
            val raw = prefs(ctx).getString(KEY_CUSTOM_APPS, "").orEmpty()
            if (raw.isBlank()) return emptyList()
            val out = LinkedHashSet<String>()
            for (part in raw.split(",")) {
                val pkg = part.trim()
                if (pkg.isNotEmpty() && pkg != PKG_COUPANG && pkg != PKG_BAEMIN) {
                    out.add(pkg)
                    if (out.size >= MAX_CUSTOM_APPS) break
                }
            }
            return out.toList()
        }

        fun setCustomApps(ctx: Context, pkgs: List<String>) {
            val cleaned = LinkedHashSet<String>()
            for (raw in pkgs) {
                val pkg = raw.trim()
                if (pkg.isNotEmpty() && pkg != PKG_COUPANG && pkg != PKG_BAEMIN) {
                    cleaned.add(pkg)
                    if (cleaned.size >= MAX_CUSTOM_APPS) break
                }
            }
            prefs(ctx).edit().putString(KEY_CUSTOM_APPS, cleaned.joinToString(",")).apply()
        }

        fun removeCustomApp(ctx: Context, pkg: String) {
            val next = getCustomApps(ctx).filterNot { it == pkg }
            setCustomApps(ctx, next)
        }

        fun getAppDisplayName(ctx: Context, pkg: String): String {
            return runCatching {
                val pm = ctx.applicationContext.packageManager
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString().trim()
            }.getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }
        }

        fun getVolumeStream(ctx: Context): String = when (prefs(ctx).getString(KEY_VOLUME_STREAM, STREAM_MUSIC)) {
            STREAM_RING -> STREAM_RING
            STREAM_NOTIF -> STREAM_NOTIF
            else -> STREAM_MUSIC
        }

        fun setVolumeStream(ctx: Context, stream: String) {
            val v = when (stream) {
                STREAM_RING -> STREAM_RING
                STREAM_NOTIF -> STREAM_NOTIF
                else -> STREAM_MUSIC
            }
            prefs(ctx).edit().putString(KEY_VOLUME_STREAM, v).apply()
        }

        fun getSizeDp(ctx: Context): Int =
            prefs(ctx).getInt(KEY_SIZE_DP, DEFAULT_SIZE_DP).coerceIn(MIN_SIZE_DP, MAX_SIZE_DP)

        fun setSizeDp(ctx: Context, dpVal: Int) {
            prefs(ctx).edit().putInt(KEY_SIZE_DP, dpVal.coerceIn(MIN_SIZE_DP, MAX_SIZE_DP)).apply()
        }

        fun getAlphaPct(ctx: Context): Int =
            prefs(ctx).getInt(KEY_ALPHA_PCT, DEFAULT_ALPHA_PCT).coerceIn(MIN_ALPHA_PCT, MAX_ALPHA_PCT)

        fun setAlphaPct(ctx: Context, pct: Int) {
            prefs(ctx).edit().putInt(KEY_ALPHA_PCT, pct.coerceIn(MIN_ALPHA_PCT, MAX_ALPHA_PCT)).apply()
        }

        fun isLocked(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_LOCKED, false)
        fun setLocked(ctx: Context, locked: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_LOCKED, locked).apply()
        }

        fun isHideOnPause(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_HIDE_ON_PAUSE, true)
        fun setHideOnPause(ctx: Context, hide: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_HIDE_ON_PAUSE, hide).apply()
        }

        fun isHideHudOnPause(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_HIDE_HUD_ON_PAUSE, false)
        fun setHideHudOnPause(ctx: Context, hide: Boolean) {
            prefs(ctx).edit().putBoolean(KEY_HIDE_HUD_ON_PAUSE, hide).apply()
        }

        fun clearHudPausedFlag() {
            hudHiddenByPause = false
        }

        fun resetPositions(ctx: Context) {
            val p = prefs(ctx)
            val ed = p.edit()
                .remove("${KEY_POS_COUPANG}_x").remove("${KEY_POS_COUPANG}_y")
                .remove("${KEY_POS_BAEMIN}_x").remove("${KEY_POS_BAEMIN}_y")
                .remove("${KEY_POS_CAMERA}_x").remove("${KEY_POS_CAMERA}_y")
                .remove("${KEY_POS_VOLUME}_x").remove("${KEY_POS_VOLUME}_y")
                .remove("${KEY_POS_DOCK}_x").remove("${KEY_POS_DOCK}_y")
            for (k in p.all.keys) {
                if (k.startsWith(KEY_POS_CUSTOM_PREFIX)) {
                    ed.remove(k)
                }
            }
            ed.apply()
        }

        private fun loadPos(ctx: Context, key: String, defX: Int, defY: Int): Pair<Int, Int> {
            val p = prefs(ctx)
            return p.getInt("${key}_x", defX) to p.getInt("${key}_y", defY)
        }

        private fun savePos(ctx: Context, key: String, x: Int, y: Int) {
            prefs(ctx).edit().putInt("${key}_x", x).putInt("${key}_y", y).apply()
        }

        fun statusSummary(ctx: Context): String {
            if (!isEnabled(ctx)) return "꺼짐"
            val lay = if (getLayoutMode(ctx) == LAYOUT_DOCK) "묶음바" else "자유배치"
            val disp = if (getDisplayMode(ctx) == MODE_ALWAYS) "상시" else "운행중"
            val pauseTag = if (isHideOnPause(ctx)) " · 휴식숨김" else ""
            val extra = getCustomApps(ctx).size
            val extraTag = if (extra > 0) " · +${extra}앱" else ""
            return "켜짐 · $lay · $disp$pauseTag$extraTag"
        }

        fun shouldBeVisible(ctx: Context): Boolean {
            if (!isEnabled(ctx)) return false
            if (!Settings.canDrawOverlays(ctx.applicationContext)) return false
            if (!isShowCoupang(ctx) && !isShowBaemin(ctx) && !isShowCamera(ctx) && !isShowVolume(ctx) && getCustomApps(ctx).isEmpty()) return false
            val snap = RiderRideStateBus.snapshot()
            if (isHideOnPause(ctx) && snap.isRunning && snap.phase == RiderPhase.PAUSED) return false
            return getDisplayMode(ctx) == MODE_ALWAYS || snap.isRunning
        }

        private fun syncHudForPause(appCtx: Context) {
            val snap = RiderRideStateBus.snapshot()
            if (!snap.isRunning) {
                hudHiddenByPause = false
                return
            }
            if (!isHideHudOnPause(appCtx)) {
                if (hudHiddenByPause && Settings.canDrawOverlays(appCtx)) {
                    hudHiddenByPause = false
                    runCatching {
                        appCtx.startService(Intent(appCtx, RiderFloatingHudService::class.java).apply {
                            action = RiderFloatingHudService.ACTION_SHOW
                        })
                    }
                }
                return
            }
            if (snap.phase == RiderPhase.PAUSED) {
                if (RiderFloatingHudService.isShowing) {
                    hudHiddenByPause = true
                    runCatching {
                        appCtx.startService(Intent(appCtx, RiderFloatingHudService::class.java).apply {
                            action = RiderFloatingHudService.ACTION_HIDE
                        })
                    }
                }
            } else if (hudHiddenByPause && Settings.canDrawOverlays(appCtx)) {
                hudHiddenByPause = false
                runCatching {
                    appCtx.startService(Intent(appCtx, RiderFloatingHudService::class.java).apply {
                        action = RiderFloatingHudService.ACTION_SHOW
                    })
                }
            }
        }

        fun syncState(ctx: Context) {
            val appCtx = ctx.applicationContext
            if (shouldBeVisible(appCtx)) {
                runCatching {
                    appCtx.startService(Intent(appCtx, RiderQuickOverlayService::class.java).apply {
                        action = ACTION_REFRESH
                    })
                }
            } else if (isShowing) {
                runCatching {
                    appCtx.startService(Intent(appCtx, RiderQuickOverlayService::class.java).apply {
                        action = ACTION_HIDE
                    })
                }
            }
            syncHudForPause(appCtx)
        }

        fun updateLiveAlpha(ctx: Context) {
            if (!isShowing) return
            val appCtx = ctx.applicationContext
            runCatching {
                appCtx.startService(Intent(appCtx, RiderQuickOverlayService::class.java).apply {
                    action = ACTION_UPDATE_ALPHA
                })
            }
        }
    }
}
