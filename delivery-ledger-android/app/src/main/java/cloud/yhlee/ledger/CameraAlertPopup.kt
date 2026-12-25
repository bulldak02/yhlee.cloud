package cloud.yhlee.ledger

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 배민·쿠팡·내비 앱 위 상단에 2초간 띄웠다가 부드럽게 사라지는 후면단속카메라 경고 팝업.
 * - FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE: 배달 콜 수락·지도 터치를 전혀 방해하지 않음
 * - 미니 HUD가 꺼져 있어도 '다른 앱 위에 표시' 권한만 있으면 독립 동작
 */
object CameraAlertPopup {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var activeView: View? = null
    private var dismissRunnable: Runnable? = null
    private var forceRemoveRunnable: Runnable? = null

    fun isShowing(): Boolean = activeView != null

    fun show(
        context: Context,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int = 0,
        urgent: Boolean = false,
        durationMs: Long = 2_200L
    ): Boolean {
        val appCtx = context.applicationContext
        if (!Settings.canDrawOverlays(appCtx)) return false
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return false

        mainHandler.post {
            showOnMain(appCtx, roadName, distanceM, speedLimit, currentSpeedKmh, urgent, durationMs)
        }
        return true
    }

    fun dismiss(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            cancelTimers()
            removeActiveView(appCtx)
        }
    }

    private fun showOnMain(
        appCtx: Context,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int,
        urgent: Boolean,
        durationMs: Long
    ) {
        cancelTimers()
        removeActiveView(appCtx)

        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val card = buildPopupView(appCtx, roadName, distanceM, speedLimit, currentSpeedKmh, urgent)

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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(appCtx, 74)
        }

        val added = runCatching {
            wm.addView(card, lp)
            true
        }.getOrDefault(false)
        if (!added) return

        activeView = card
        val slideOffset = -dp(appCtx, 18).toFloat()
        card.alpha = 0f
        card.translationY = slideOffset
        card.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(160L)
            .start()

        val hideRun = Runnable {
            val target = activeView ?: return@Runnable
            target.animate()
                .alpha(0f)
                .translationY(slideOffset)
                .setDuration(220L)
                .withEndAction { removeActiveView(appCtx) }
                .start()
            val fallback = Runnable { removeActiveView(appCtx) }
            forceRemoveRunnable = fallback
            mainHandler.postDelayed(fallback, 320L)
        }
        dismissRunnable = hideRun
        mainHandler.postDelayed(hideRun, durationMs.coerceIn(1_200L, 4_500L))
    }

    private fun buildPopupView(
        ctx: Context,
        roadName: String,
        distanceM: Int,
        speedLimit: Int,
        currentSpeedKmh: Int,
        urgent: Boolean
    ): LinearLayout {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 18), dp(ctx, 10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 20).toFloat()
                setColor(Color.parseColor(if (urgent) "#EE7F1D1D" else "#EC0F172A"))
                setStroke(dp(ctx, 2), Color.parseColor(if (urgent) "#F87171" else "#F59E0B"))
            }
            elevation = dp(ctx, 10).toFloat()
        }

        // 좌측: 한국 도로 제한속도 표지판 스타일 원형 배지
        val badgeSize = dp(ctx, 48)
        val signView = TextView(ctx).apply {
            text = "${speedLimit.coerceIn(20, 120)}"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(ctx, 5), Color.parseColor("#EF4444"))
            }
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(ctx, 12)
            }
        }
        root.addView(signView)

        // 우측: 거리·경고 타이틀 + 도로명/현재속도
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val distText = if (distanceM > 0) "전방 ${distanceM}m" else "단속 구간"
        val titleView = TextView(ctx).apply {
            text = if (urgent) "🚨 후면 단속 · 감속하세요! ($distText)" else "📷 $distText · 후면 단속카메라"
            setTextColor(Color.parseColor(if (urgent) "#FEF2F2" else "#FDE68A"))
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(ctx, 245)
        }
        textCol.addView(titleView)

        val cleanRoad = roadName.trim().ifBlank { "후면 단속 지점" }
        val speedSuffix = if (currentSpeedKmh >= 5) " · 현재 ${currentSpeedKmh}km/h" else ""
        val subView = TextView(ctx).apply {
            text = "$cleanRoad$speedSuffix"
            setTextColor(Color.parseColor(if (urgent) "#FECACA" else "#E2E8F0"))
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(ctx, 245)
            setPadding(0, dp(ctx, 2), 0, 0)
        }
        textCol.addView(subView)

        root.addView(textCol)
        return root
    }

    private fun cancelTimers() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        forceRemoveRunnable?.let { mainHandler.removeCallbacks(it) }
        forceRemoveRunnable = null
    }

    private fun removeActiveView(appCtx: Context) {
        val v = activeView ?: return
        activeView = null
        runCatching { v.animate().cancel() }
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching {
            if (v.isAttachedToWindow) wm.removeViewImmediate(v)
            else wm.removeView(v)
        }
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()
}
