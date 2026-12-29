package cloud.yhlee.ledger

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * 배민·쿠팡·내비 앱 위 상단에 2.2초간 띄웠다가 사라지는 후면단속카메라 경고 팝업.
 * - AccessibilityService 연결 시 TYPE_ACCESSIBILITY_OVERLAY 우선 사용(배달앱 오버레이 숨김 우회)
 * - 미연결 시 Android 11+ WindowContext + TYPE_APPLICATION_OVERLAY 폴백
 * - 즉시 alpha=1f + Animation_Toast로 렌더링해 투명 고착 방지
 */
object CameraAlertPopup {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var accessibilityHostRef: WeakReference<Context>? = null
    @Volatile
    private var activeView: View? = null
    @Volatile
    private var activeWm: WindowManager? = null
    @Volatile
    var lastShowDetail: String = ""
        private set
    private var dismissRunnable: Runnable? = null

    fun setAccessibilityHost(serviceContext: Context?) {
        accessibilityHostRef = if (serviceContext != null) WeakReference(serviceContext) else null
    }

    fun isShowing(): Boolean = activeView != null

    fun show(
        context: Context,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int = 0,
        urgent: Boolean = false,
        durationMs: Long = 2_400L
    ): Boolean {
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) {
            lastShowDetail = "skip:screen_off"
            return false
        }
        if (accessibilityHostRef?.get() == null && !Settings.canDrawOverlays(appCtx)) {
            lastShowDetail = "skip:no_overlay_perm"
            return false
        }

        val showAction = {
            showOnMain(context, appCtx, roadName, distanceM, speedLimit, currentSpeedKmh, urgent, durationMs)
        }
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            showAction()
        } else {
            mainHandler.post { showAction() }
            true
        }
    }

    fun dismiss(context: Context) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cancelTimers()
            removeActiveView()
        } else {
            mainHandler.post {
                cancelTimers()
                removeActiveView()
            }
        }
    }

    private fun showOnMain(
        callerCtx: Context,
        appCtx: Context,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int,
        urgent: Boolean,
        durationMs: Long
    ): Boolean {
        cancelTimers()
        removeActiveView()

        val errors = ArrayList<String>(3)
        val a11yCtx = accessibilityHostRef?.get()
        if (a11yCtx != null) {
            val res = tryAddOverlay(
                uiCtx = a11yCtx,
                overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                roadName = roadName,
                distanceM = distanceM,
                speedLimit = speedLimit,
                currentSpeedKmh = currentSpeedKmh,
                urgent = urgent,
                durationMs = durationMs,
                tag = "a11y"
            )
            if (res == null) return true
            errors.add(res)
        }

        if (Settings.canDrawOverlays(appCtx)) {
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val winCtx = createOverlayContext(appCtx, callerCtx, overlayType)
            val res = tryAddOverlay(
                uiCtx = winCtx,
                overlayType = overlayType,
                roadName = roadName,
                distanceM = distanceM,
                speedLimit = speedLimit,
                currentSpeedKmh = currentSpeedKmh,
                urgent = urgent,
                durationMs = durationMs,
                tag = "overlay"
            )
            if (res == null) return true
            errors.add(res)
        } else if (errors.isEmpty()) {
            errors.add("no_overlay_perm")
        }

        lastShowDetail = "fail:${errors.joinToString("|")}"
        return false
    }

    private fun createOverlayContext(appCtx: Context, callerCtx: Context, overlayType: Int): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val winCtx = runCatching {
                val dm = appCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                if (display != null) {
                    appCtx.createDisplayContext(display).createWindowContext(overlayType, null)
                } else {
                    null
                }
            }.getOrNull()
            if (winCtx != null) return winCtx
        }
        return callerCtx
    }

    private fun tryAddOverlay(
        uiCtx: Context,
        overlayType: Int,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int,
        urgent: Boolean,
        durationMs: Long,
        tag: String
    ): String? {
        val wm = uiCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return "$tag:no_wm"
        val card = buildPopupView(uiCtx, roadName, distanceM, speedLimit, currentSpeedKmh, urgent)
        val screenW = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { wm.currentWindowMetrics.bounds.width() }.getOrDefault(0)
        } else {
            0
        }.let { if (it > 0) it else uiCtx.resources.displayMetrics.widthPixels }
        val cardWidth = if (screenW > 0) {
            (screenW - dp(uiCtx, 20)).coerceAtLeast(dp(uiCtx, 240)).coerceAtMost(dp(uiCtx, 420))
        } else {
            WindowManager.LayoutParams.MATCH_PARENT
        }
        val lp = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(uiCtx, 88)
            windowAnimations = android.R.style.Animation_Toast
        }

        val err = runCatching {
            wm.addView(card, lp)
            null
        }.getOrElse { e ->
            "$tag:${e.javaClass.simpleName}:${e.message?.take(40).orEmpty()}"
        }
        if (err != null) return err

        activeView = card
        activeWm = wm
        lastShowDetail = "ok:$tag"

        val keepOpen = DeliveryEventPopup.isKeepOpen(uiCtx)
        if (!keepOpen) {
            val hideRun = Runnable { removeActiveView() }
            dismissRunnable = hideRun
            mainHandler.postDelayed(hideRun, durationMs.coerceIn(1_200L, 4_500L))
        }
        return null
    }

    private fun buildPopupView(
        ctx: Context,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int,
        urgent: Boolean
    ): LinearLayout {
        val popupAlpha = DeliveryEventPopup.getAlphaPct(ctx) / 100f
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            visibility = View.VISIBLE
            alpha = popupAlpha
            minimumHeight = dp(ctx, 72)
            setPadding(dp(ctx, 15), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 20).toFloat()
                setColor(Color.parseColor(if (urgent) "#F57F1D1D" else "#F20F172A"))
                setStroke(dp(ctx, 2), Color.parseColor(if (urgent) "#F87171" else "#F59E0B"))
            }
            elevation = dp(ctx, 12).toFloat()
        }

        val badgeSize = dp(ctx, 50)
        val signView = TextView(ctx).apply {
            text = "${speedLimit.coerceIn(20, 120)}"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(ctx, 4), Color.parseColor("#EF4444"))
            }
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(ctx, 12)
            }
        }
        root.addView(signView)

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        val distText = if (distanceM > 0) "전방 ${distanceM}m" else "단속 구간"
        val titleView = TextView(ctx).apply {
            text = if (urgent) "🚨 후면 단속 · 감속하세요! ($distText)" else "📷 $distText · 후면 단속카메라"
            setTextColor(Color.parseColor(if (urgent) "#FEF2F2" else "#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        textCol.addView(titleView)

        val cleanRoad = roadName.trim().ifBlank { "후면 단속 지점" }
        val speedSuffix = if (currentSpeedKmh >= 5) " · 현재 ${currentSpeedKmh}km/h" else ""
        val subView = TextView(ctx).apply {
            text = "$cleanRoad$speedSuffix"
            setTextColor(Color.parseColor(if (urgent) "#FECACA" else "#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(ctx, 3), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        textCol.addView(subView)

        root.addView(textCol)

        val confirmBtn = TextView(ctx).apply {
            text = "확인"
            setTextColor(Color.parseColor(if (urgent) "#FFFFFF" else "#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            minWidth = dp(ctx, 54)
            minHeight = dp(ctx, 34)
            setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 10).toFloat()
                setColor(Color.parseColor(if (urgent) "#EF4444" else "#F59E0B"))
            }
            isClickable = true
            setOnClickListener {
                cancelTimers()
                removeActiveView()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(ctx, 10)
            }
        }
        root.addView(confirmBtn)
        return root
    }

    private fun cancelTimers() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
    }

    private fun removeActiveView() {
        val v = activeView ?: return
        val wm = activeWm
        activeView = null
        activeWm = null
        if (wm != null) {
            runCatching {
                if (v.isAttachedToWindow) wm.removeViewImmediate(v)
                else wm.removeView(v)
            }
        }
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()
}
