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
import java.text.NumberFormat
import java.util.Locale

/**
 * 배민·쿠팡 앱 위 상단에 3초간 띄웠다가 부드럽게 사라지는 픽업완료(조리대기시간) / 배달완료(가격) 팝업.
 * - FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE: 배달 앱 터치·슬라이드를 전혀 방해하지 않음
 * - 후면카메라 경고 팝업이 표시 중이면 겹치지 않도록 아래로 자동 배치
 */
object DeliveryEventPopup {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var activeView: View? = null
    @Volatile
    private var activeIsDelivery: Boolean = false
    @Volatile
    private var activeShownAtMs: Long = 0L
    private var dismissRunnable: Runnable? = null
    private var forceRemoveRunnable: Runnable? = null

    fun showPickupComplete(
        context: Context,
        platformLabel: String,
        cookWaitSec: Long,
        storeName: String = "",
        durationMs: Long = 3_000L
    ): Boolean {
        val appCtx = context.applicationContext
        if (!Settings.canDrawOverlays(appCtx)) return false
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return false
        if (activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < 2_800L) {
            return false
        }

        val waitText = formatCookWait(cookWaitSec.coerceAtLeast(0L))
        val title = if (cookWaitSec > 0L) "픽업 완료 · 조리대기 $waitText" else "픽업 완료 · 바로 픽업"
        val cleanPlat = platformLabel.trim().ifBlank { "배달" }
        val cleanStore = storeName.trim()
        val sub = if (cleanStore.isNotBlank()) {
            "$cleanPlat · $cleanStore · 배달을 시작합니다"
        } else {
            "$cleanPlat · 배달중으로 전환되었습니다"
        }

        mainHandler.post {
            showOnMain(
                appCtx = appCtx,
                badgeText = "픽업",
                badgeBgHex = "#F59E0B",
                badgeTextHex = "#0F172A",
                cardBgHex = "#EE1F1909",
                borderHex = "#F59E0B",
                titleColorHex = "#FDE68A",
                subColorHex = "#F1F5F9",
                title = title,
                subtitle = sub,
                durationMs = durationMs,
                isDelivery = false
            )
        }
        return true
    }

    fun showDeliveryComplete(
        context: Context,
        platformLabel: String,
        feeWon: Int,
        completedOrders: Int,
        storeName: String = "",
        durationMs: Long = 3_000L
    ): Boolean {
        val appCtx = context.applicationContext
        if (!Settings.canDrawOverlays(appCtx)) return false
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return false

        val wonFmt = NumberFormat.getNumberInstance(Locale.KOREA)
        val title = when {
            feeWon > 0 -> "배달 완료 · ${wonFmt.format(feeWon)}원"
            completedOrders > 0 -> "배달 완료 · 오늘 ${completedOrders}건째"
            else -> "배달 완료!"
        }
        val cleanPlat = platformLabel.trim().ifBlank { "배달" }
        val cleanStore = storeName.trim()
        val countPart = if (completedOrders > 0) "오늘 ${completedOrders}건 완료" else "수고하셨습니다"
        val sub = when {
            cleanStore.isNotBlank() && feeWon > 0 -> "$cleanPlat · $cleanStore · $countPart"
            cleanStore.isNotBlank() -> "$cleanPlat · $cleanStore"
            else -> "$cleanPlat · $countPart"
        }

        mainHandler.post {
            showOnMain(
                appCtx = appCtx,
                badgeText = "완료",
                badgeBgHex = "#10B981",
                badgeTextHex = "#FFFFFF",
                cardBgHex = "#EE06281E",
                borderHex = "#34D399",
                titleColorHex = "#A7F3D0",
                subColorHex = "#E2E8F0",
                title = title,
                subtitle = sub,
                durationMs = durationMs,
                isDelivery = true
            )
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
        badgeText: String,
        badgeBgHex: String,
        badgeTextHex: String,
        cardBgHex: String,
        borderHex: String,
        titleColorHex: String,
        subColorHex: String,
        title: String,
        subtitle: String,
        durationMs: Long,
        isDelivery: Boolean
    ) {
        if (!isDelivery && activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < 2_800L) {
            return
        }
        cancelTimers()
        removeActiveView(appCtx)

        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val card = buildPopupView(
            ctx = appCtx,
            badgeText = badgeText,
            badgeBgHex = badgeBgHex,
            badgeTextHex = badgeTextHex,
            cardBgHex = cardBgHex,
            borderHex = borderHex,
            titleColorHex = titleColorHex,
            subColorHex = subColorHex,
            title = title,
            subtitle = subtitle
        )

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val topOffsetDp = if (CameraAlertPopup.isShowing()) 152 else 74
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
            y = dp(appCtx, topOffsetDp)
        }

        val added = runCatching {
            wm.addView(card, lp)
            true
        }.getOrDefault(false)
        if (!added) return

        activeView = card
        activeIsDelivery = isDelivery
        activeShownAtMs = System.currentTimeMillis()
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
        mainHandler.postDelayed(hideRun, durationMs.coerceIn(1_500L, 5_000L))
    }

    private fun buildPopupView(
        ctx: Context,
        badgeText: String,
        badgeBgHex: String,
        badgeTextHex: String,
        cardBgHex: String,
        borderHex: String,
        titleColorHex: String,
        subColorHex: String,
        title: String,
        subtitle: String
    ): LinearLayout {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 14), dp(ctx, 11), dp(ctx, 18), dp(ctx, 11))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 20).toFloat()
                setColor(Color.parseColor(cardBgHex))
                setStroke(dp(ctx, 2), Color.parseColor(borderHex))
            }
            elevation = dp(ctx, 10).toFloat()
        }

        val badgeSize = dp(ctx, 46)
        val badgeView = TextView(ctx).apply {
            text = badgeText
            setTextColor(Color.parseColor(badgeTextHex))
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(badgeBgHex))
            }
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(ctx, 12)
            }
        }
        root.addView(badgeView)

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val titleView = TextView(ctx).apply {
            text = title
            setTextColor(Color.parseColor(titleColorHex))
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(ctx, 255)
        }
        textCol.addView(titleView)

        val subView = TextView(ctx).apply {
            text = subtitle
            setTextColor(Color.parseColor(subColorHex))
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(ctx, 255)
            setPadding(0, dp(ctx, 2), 0, 0)
        }
        textCol.addView(subView)

        root.addView(textCol)
        return root
    }

    private fun formatCookWait(sec: Long): String {
        val m = sec / 60L
        val s = sec % 60L
        return when {
            m >= 60L -> "${m / 60L}시간 ${m % 60L}분"
            m > 0L && s > 0L -> "${m}분 ${s}초"
            m > 0L -> "${m}분"
            else -> "${s}초"
        }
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
        activeIsDelivery = false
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
