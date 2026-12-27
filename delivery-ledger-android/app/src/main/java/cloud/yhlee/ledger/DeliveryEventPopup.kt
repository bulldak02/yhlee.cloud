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
import java.text.NumberFormat
import java.util.Locale

/**
 * 배민·쿠팡 앱 위 상단에 5초간 띄웠다가 사라지는 픽업완료(조리대기시간) / 배달완료(가격) 팝업.
 * - AccessibilityService 연결 시 TYPE_ACCESSIBILITY_OVERLAY를 최우선 사용해
 *   Android 12+ HIDE_NON_SYSTEM_OVERLAY_WINDOWS(배달앱 오버레이 숨김)와 non-visual applicationContext 제약을 우회.
 * - 미연결 시 Android 11+ WindowContext + TYPE_APPLICATION_OVERLAY로 폴백.
 * - alpha=0f 애니메이션 스턱 방지를 위해 즉시 alpha=1f + Animation_Toast로 렌더링.
 */
object DeliveryEventPopup {
    private const val PREF_NAME = "delivery_popup_prefs"
    private const val KEY_DURATION_SEC = "popup_duration_sec"
    private const val KEY_ALPHA_PCT = "popup_alpha_pct"
    const val DEFAULT_DURATION_SEC = 5
    const val MIN_DURATION_SEC = 2
    const val MAX_DURATION_SEC = 10
    const val DEFAULT_ALPHA_PCT = 95
    const val MIN_ALPHA_PCT = 30
    const val MAX_ALPHA_PCT = 100

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var accessibilityHostRef: WeakReference<Context>? = null
    @Volatile
    private var activeView: View? = null
    @Volatile
    private var activeWm: WindowManager? = null
    @Volatile
    private var activeIsDelivery: Boolean = false
    @Volatile
    private var activeShownAtMs: Long = 0L
    @Volatile
    var lastShowDetail: String = ""
        private set
    private var dismissRunnable: Runnable? = null

    fun getDurationSec(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_DURATION_SEC, DEFAULT_DURATION_SEC)
            .coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)

    fun setDurationSec(context: Context, sec: Int) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DURATION_SEC, sec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC))
            .apply()
    }

    fun getDurationMs(context: Context): Long = getDurationSec(context) * 1_000L

    fun getAlphaPct(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_ALPHA_PCT, DEFAULT_ALPHA_PCT)
            .coerceIn(MIN_ALPHA_PCT, MAX_ALPHA_PCT)

    fun setAlphaPct(context: Context, pct: Int) {
        val clamped = pct.coerceIn(MIN_ALPHA_PCT, MAX_ALPHA_PCT)
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_ALPHA_PCT, clamped)
            .apply()
        val f = clamped / 100f
        if (Looper.myLooper() == Looper.getMainLooper()) {
            activeView?.alpha = f
        } else {
            mainHandler.post { activeView?.alpha = f }
        }
    }

    fun setAccessibilityHost(serviceContext: Context?) {
        accessibilityHostRef = if (serviceContext != null) WeakReference(serviceContext) else null
    }

    fun showPickupComplete(
        context: Context,
        platformLabel: String,
        cookWaitSec: Long,
        storeName: String = "",
        durationMs: Long = -1L,
        legDistanceKm: Double = -1.0,
        legLabel: String = "",
        batchTotalKm: Double = -1.0,
        legDurationSec: Long = -1L,
        batchDurationSec: Long = -1L
    ): Boolean {
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) {
            lastShowDetail = "skip:screen_off"
            return false
        }
        val effectiveDurationMs = if (durationMs > 0L) durationMs else getDurationMs(appCtx)
        val protectWindowMs = (effectiveDurationMs - 800L).coerceIn(1_200L, 6_000L)
        if (activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < protectWindowMs) {
            lastShowDetail = "skip:delivery_protected"
            return false
        }
        if (accessibilityHostRef?.get() == null && !Settings.canDrawOverlays(appCtx)) {
            lastShowDetail = "skip:no_overlay_perm"
            return false
        }

        val waitText = formatCookWait(cookWaitSec.coerceAtLeast(0L))
        val title = if (cookWaitSec > 0L) "픽업 완료 · 조리대기 $waitText" else "픽업 완료 · 바로 픽업"
        val cleanPlat = platformLabel.trim().ifBlank { "배달" }
        val cleanStore = storeName.trim()
        val hasDist = legDistanceKm >= 0.0
        val cleanLeg = legLabel.trim().ifBlank { "콜→픽업" }
        val legTimeText = formatMoveDuration(legDurationSec)
        val distAccent = when {
            hasDist && legTimeText.isNotEmpty() -> "📍 $cleanLeg ${formatDistanceKm(legDistanceKm)} · 이동 $legTimeText"
            hasDist -> "📍 $cleanLeg ${formatDistanceKm(legDistanceKm)}"
            legTimeText.isNotEmpty() -> "📍 $cleanLeg · 이동 $legTimeText"
            else -> ""
        }
        val showCumulative = hasDist && batchTotalKm >= 0.0 &&
            (cleanLeg == "픽업→픽업" || cleanLeg == "배달→픽업" || (batchTotalKm - legDistanceKm) >= 0.05)
        val summaryLine = if (showCumulative) {
            val totTimeText = formatMoveDuration(batchDurationSec)
            if (totTimeText.isNotEmpty()) {
                "⏱ 누적 ${formatDistanceKm(batchTotalKm)} · $totTimeText"
            } else {
                "⏱ 누적 ${formatDistanceKm(batchTotalKm)}"
            }
        } else {
            ""
        }
        val sub = if (cleanStore.isNotBlank()) {
            if (distAccent.isNotEmpty()) "[로컬] $cleanPlat · $cleanStore · 배달 시작" else "[로컬] $cleanPlat · $cleanStore · 배달을 시작합니다"
        } else {
            "[로컬] $cleanPlat · 배달중으로 전환되었습니다"
        }

        val showAction = {
            showOnMain(
                callerCtx = context,
                appCtx = appCtx,
                badgeText = "픽업",
                badgeBgHex = "#F59E0B",
                badgeTextHex = "#0F172A",
                cardBgHex = "#F51F1909",
                borderHex = "#FBBF24",
                titleColorHex = "#FDE68A",
                subColorHex = "#F8FAFC",
                title = title,
                subtitle = sub,
                durationMs = effectiveDurationMs,
                isDelivery = false,
                accentLine = distAccent,
                accentColorHex = "#7DD3FC",
                summaryLine = summaryLine,
                summaryColorHex = "#FCD34D"
            )
        }
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            showAction()
        } else {
            mainHandler.post { showAction() }
            true
        }
    }

    fun showDeliveryComplete(
        context: Context,
        platformLabel: String,
        feeWon: Int,
        completedOrders: Int,
        storeName: String = "",
        durationMs: Long = -1L,
        batchDistanceKm: Double = -1.0,
        batchOrders: Int = 0,
        legDistanceKm: Double = -1.0,
        legLabel: String = "",
        isBatchFinal: Boolean = true,
        legDurationSec: Long = -1L,
        batchDurationSec: Long = -1L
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
        val effectiveDurationMs = if (durationMs > 0L) durationMs else getDurationMs(appCtx)

        val wonFmt = NumberFormat.getNumberInstance(Locale.KOREA)
        val title = when {
            feeWon > 0 -> "배달 완료 · ${wonFmt.format(feeWon)}원"
            completedOrders > 0 -> "배달 완료 · 오늘 ${completedOrders}건째"
            else -> "배달 완료!"
        }
        val cleanPlat = platformLabel.trim().ifBlank { "배달" }
        val cleanStore = storeName.trim()
        val countPart = if (completedOrders > 0) "오늘 ${completedOrders}건 완료" else "수고하셨습니다"
        val hasLeg = legDistanceKm >= 0.0
        val hasTotal = batchDistanceKm >= 0.0
        val legTimeText = formatMoveDuration(legDurationSec)
        val totTimeText = formatMoveDuration(batchDurationSec)
        val cleanLeg = legLabel.trim().ifBlank { if (batchOrders >= 2 && isBatchFinal) "배달→배달" else "픽업→배달" }

        val distAccent = when {
            hasLeg && legTimeText.isNotEmpty() -> "📍 $cleanLeg ${formatDistanceKm(legDistanceKm)} · 이동 $legTimeText"
            hasLeg -> "📍 $cleanLeg ${formatDistanceKm(legDistanceKm)}"
            hasTotal && totTimeText.isNotEmpty() -> {
                val pfx = if (batchOrders >= 2) "${batchOrders}건 총" else "주행"
                "📍 $pfx ${formatDistanceKm(batchDistanceKm)} · $totTimeText"
            }
            hasTotal -> {
                val pfx = if (batchOrders >= 2) "${batchOrders}건 총" else "주행"
                "📍 $pfx ${formatDistanceKm(batchDistanceKm)}"
            }
            legTimeText.isNotEmpty() -> "📍 $cleanLeg · 이동 $legTimeText"
            else -> ""
        }

        val hasDistinctTotal = hasLeg && hasTotal && (
            (isBatchFinal && batchOrders >= 2) ||
                (!isBatchFinal && ((batchDistanceKm - legDistanceKm) >= 0.05 || (batchDurationSec - legDurationSec) >= 15L)) ||
                (isBatchFinal && ((batchDistanceKm - legDistanceKm) >= 0.05 || (batchDurationSec - legDurationSec) >= 15L))
            )
        val summaryLine = if (hasDistinctTotal) {
            val totDistStr = formatDistanceKm(batchDistanceKm)
            val timeSuffix = if (totTimeText.isNotEmpty()) " · 총 $totTimeText" else ""
            when {
                isBatchFinal && batchOrders >= 2 -> "🏁 ${batchOrders}건 총 $totDistStr$timeSuffix"
                !isBatchFinal -> {
                    val cumTimeSuffix = if (totTimeText.isNotEmpty()) " · $totTimeText" else ""
                    "⏱ 누적 $totDistStr$cumTimeSuffix"
                }
                else -> "🏁 총 $totDistStr$timeSuffix"
            }
        } else {
            ""
        }

        val hasDist = distAccent.isNotEmpty()
        val sub = if (hasDist) {
            if (cleanStore.isNotBlank()) "[로컬] $cleanPlat · $cleanStore · $countPart" else "[로컬] $cleanPlat · $countPart"
        } else {
            when {
                cleanStore.isNotBlank() && feeWon > 0 -> "[로컬] $cleanPlat · $cleanStore · $countPart"
                cleanStore.isNotBlank() -> "[로컬] $cleanPlat · $cleanStore"
                else -> "[로컬] $cleanPlat · $countPart"
            }
        }

        val showAction = {
            showOnMain(
                callerCtx = context,
                appCtx = appCtx,
                badgeText = "완료",
                badgeBgHex = "#10B981",
                badgeTextHex = "#FFFFFF",
                cardBgHex = "#F506281E",
                borderHex = "#34D399",
                titleColorHex = "#A7F3D0",
                subColorHex = "#E2E8F0",
                title = title,
                subtitle = sub,
                durationMs = effectiveDurationMs,
                isDelivery = true,
                accentLine = distAccent,
                accentColorHex = "#FDE68A",
                summaryLine = summaryLine,
                summaryColorHex = "#93C5FD"
            )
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
        isDelivery: Boolean,
        accentLine: String = "",
        accentColorHex: String = "#FDE68A",
        summaryLine: String = "",
        summaryColorHex: String = "#93C5FD"
    ): Boolean {
        val protectWindowMs = (durationMs - 800L).coerceIn(1_200L, 6_000L)
        if (!isDelivery && activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < protectWindowMs) {
            lastShowDetail = "skip:delivery_protected"
            return false
        }
        cancelTimers()
        removeActiveView()

        val topOffsetDp = if (CameraAlertPopup.isShowing()) 192 else 90
        val errors = ArrayList<String>(3)

        // 1순위: AccessibilityService 컨텍스트의 TYPE_ACCESSIBILITY_OVERLAY
        // (Android 12+ HIDE_NON_SYSTEM_OVERLAY_WINDOWS 및 백그라운드 오버레이 제한 완전 우회)
        val a11yCtx = accessibilityHostRef?.get()
        if (a11yCtx != null) {
            val res = tryAddOverlay(
                uiCtx = a11yCtx,
                overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                topOffsetDp = topOffsetDp,
                badgeText = badgeText,
                badgeBgHex = badgeBgHex,
                badgeTextHex = badgeTextHex,
                cardBgHex = cardBgHex,
                borderHex = borderHex,
                titleColorHex = titleColorHex,
                subColorHex = subColorHex,
                title = title,
                subtitle = subtitle,
                durationMs = durationMs,
                isDelivery = isDelivery,
                tag = "a11y",
                accentLine = accentLine,
                accentColorHex = accentColorHex,
                summaryLine = summaryLine,
                summaryColorHex = summaryColorHex
            )
            if (res == null) return true
            errors.add(res)
        }

        // 2순위: TYPE_APPLICATION_OVERLAY (Android 11+ Visual WindowContext 우선)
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
                topOffsetDp = topOffsetDp,
                badgeText = badgeText,
                badgeBgHex = badgeBgHex,
                badgeTextHex = badgeTextHex,
                cardBgHex = cardBgHex,
                borderHex = borderHex,
                titleColorHex = titleColorHex,
                subColorHex = subColorHex,
                title = title,
                subtitle = subtitle,
                durationMs = durationMs,
                isDelivery = isDelivery,
                tag = "overlay",
                accentLine = accentLine,
                accentColorHex = accentColorHex,
                summaryLine = summaryLine,
                summaryColorHex = summaryColorHex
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
        topOffsetDp: Int,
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
        isDelivery: Boolean,
        tag: String,
        accentLine: String = "",
        accentColorHex: String = "#FDE68A",
        summaryLine: String = "",
        summaryColorHex: String = "#93C5FD"
    ): String? {
        val wm = uiCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return "$tag:no_wm"
        val card = buildPopupView(
            ctx = uiCtx,
            badgeText = badgeText,
            badgeBgHex = badgeBgHex,
            badgeTextHex = badgeTextHex,
            cardBgHex = cardBgHex,
            borderHex = borderHex,
            titleColorHex = titleColorHex,
            subColorHex = subColorHex,
            title = title,
            subtitle = subtitle,
            accentLine = accentLine,
            accentColorHex = accentColorHex,
            summaryLine = summaryLine,
            summaryColorHex = summaryColorHex
        )
        val screenW = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { wm.currentWindowMetrics.bounds.width() }.getOrDefault(0)
        } else {
            0
        }.let { if (it > 0) it else uiCtx.resources.displayMetrics.widthPixels }
        val cardWidth = if (screenW > 0) {
            (screenW - dp(uiCtx, 16)).coerceAtLeast(dp(uiCtx, 260)).coerceAtMost(dp(uiCtx, 440))
        } else {
            WindowManager.LayoutParams.MATCH_PARENT
        }
        val lp = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(uiCtx, topOffsetDp)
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
        activeIsDelivery = isDelivery
        activeShownAtMs = System.currentTimeMillis()
        lastShowDetail = "ok:$tag"

        val hideRun = Runnable { removeActiveView() }
        dismissRunnable = hideRun
        mainHandler.postDelayed(hideRun, durationMs.coerceIn(1_500L, 12_000L))
        return null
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
        subtitle: String,
        accentLine: String = "",
        accentColorHex: String = "#FDE68A",
        summaryLine: String = "",
        summaryColorHex: String = "#93C5FD"
    ): LinearLayout {
        val minH = when {
            accentLine.isNotBlank() && summaryLine.isNotBlank() -> 112
            accentLine.isNotBlank() || summaryLine.isNotBlank() -> 94
            else -> 76
        }
        val popupAlpha = getAlphaPct(ctx) / 100f
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            visibility = View.VISIBLE
            alpha = popupAlpha
            minimumHeight = dp(ctx, minH)
            setPadding(dp(ctx, 16), dp(ctx, 15), dp(ctx, 16), dp(ctx, 15))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 20).toFloat()
                setColor(Color.parseColor(cardBgHex))
                setStroke(dp(ctx, 2), Color.parseColor(borderHex))
            }
            elevation = dp(ctx, 12).toFloat()
        }

        val badgeSize = dp(ctx, 52)
        val badgeView = TextView(ctx).apply {
            text = badgeText
            setTextColor(Color.parseColor(badgeTextHex))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(badgeBgHex))
            }
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(ctx, 13)
            }
        }
        root.addView(badgeView)

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        val titleView = TextView(ctx).apply {
            text = title
            setTextColor(Color.parseColor(titleColorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(ctx, 2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        textCol.addView(titleView)

        if (accentLine.isNotBlank()) {
            val accentView = TextView(ctx).apply {
                text = accentLine
                setTextColor(Color.parseColor(accentColorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(dp(ctx, 2).toFloat(), 1f)
                setPadding(0, dp(ctx, 4), 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            textCol.addView(accentView)
        }

        if (summaryLine.isNotBlank()) {
            val summaryView = TextView(ctx).apply {
                text = summaryLine
                setTextColor(Color.parseColor(summaryColorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(dp(ctx, 2).toFloat(), 1f)
                setPadding(0, dp(ctx, 3), 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            textCol.addView(summaryView)
        }

        val subView = TextView(ctx).apply {
            text = subtitle
            setTextColor(Color.parseColor(subColorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (summaryLine.isNotBlank()) 13f else if (accentLine.isNotBlank()) 13.5f else 14f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(ctx, 2).toFloat(), 1f)
            setPadding(0, dp(ctx, 3), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        textCol.addView(subView)

        root.addView(textCol)
        return root
    }

    private fun formatMoveDuration(sec: Long): String {
        if (sec <= 0L) return ""
        val h = sec / 3600L
        val m = (sec % 3600L) / 60L
        val s = sec % 60L
        return when {
            h > 0L && m > 0L -> "${h}시간 ${m}분"
            h > 0L -> "${h}시간"
            m > 0L && s > 0L -> "${m}분 ${s}초"
            m > 0L -> "${m}분"
            else -> "${s}초"
        }
    }

    private fun formatDistanceKm(km: Double): String {
        val safe = km.coerceAtLeast(0.0)
        return if (safe in 0.005..0.099) {
            "${(safe * 1000.0).toInt()}m"
        } else {
            String.format(Locale.US, "%.1fkm", safe)
        }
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
    }

    private fun removeActiveView() {
        val v = activeView ?: return
        val wm = activeWm
        activeView = null
        activeWm = null
        activeIsDelivery = false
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
