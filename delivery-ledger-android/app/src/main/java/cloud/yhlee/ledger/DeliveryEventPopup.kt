package cloud.yhlee.ledger

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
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
import kotlin.math.PI
import kotlin.math.sin

/**
 * 배민·쿠팡 앱 위 상단에 띄웠다가 사라지는 픽업완료 / 배달완료 팝업 (B안 · 주문번호 칩 + 좌우 2칸 비교형).
 * - 좌측 칸: 기존 구간별 GPS 주행거리·순수 이동시간 (콜→픽업, 픽업→픽업, 픽업→배달, 배달→배달)
 * - 우측 칸: 주문번호별 거리·소요시간 (픽업 시 접수→픽업, 배달완료 시 픽업→완료 실배달 거리·시간)
 * - AccessibilityService 연결 시 TYPE_ACCESSIBILITY_OVERLAY 최우선 사용 (Android 12+ 차단 우회).
 */
object DeliveryEventPopup {
    private const val PREF_NAME = "delivery_popup_prefs"
    private const val KEY_DURATION_SEC = "popup_duration_sec"
    private const val KEY_ALPHA_PCT = "popup_alpha_pct"
    private const val KEY_KEEP_OPEN = "popup_keep_open"
    private const val APP_TAG = "로컬"
    const val DEFAULT_DURATION_SEC = 5
    const val MIN_DURATION_SEC = 2
    const val MAX_DURATION_SEC = 10
    const val DEFAULT_ALPHA_PCT = 95
    const val MIN_ALPHA_PCT = 30
    const val MAX_ALPHA_PCT = 100

    private data class PopupSpec(
        val badgeText: String,
        val badgeBgHex: String,
        val badgeTextHex: String,
        val cardBgHex: String,
        val borderHex: String,
        val titleColorHex: String,
        val subColorHex: String,
        val title: String,
        val subtitle: String,
        val orderChip: String,
        val chipBgHex: String,
        val chipBorderHex: String,
        val chipTextHex: String,
        val leftLabel: String,
        val leftValue: String,
        val leftBorderHex: String,
        val leftLabelColorHex: String,
        val leftValueColorHex: String,
        val rightLabel: String,
        val rightValue: String,
        val rightBorderHex: String,
        val rightLabelColorHex: String,
        val rightValueColorHex: String,
        val cycleHeaderText: String = "",
        val cycleFeeText: String = "",
        val cycleDistText: String = "",
        val cycleTimeText: String = "",
        val cycleCookText: String = "",
        val cycleMoveText: String = "",
        val cycleHasCookWait: Boolean = false,
        val cycleNextTag: String = "",
        val cycleIsCompleted: Boolean = false,
        val cycleBannerBgHex: String = "#C7072736",
        val cycleBannerBorderHex: String = "#38BDF8",
        val cycleMismatchText: String = "",
        val cycleMismatchBgHex: String = "#4AEF4444",
        val cycleMismatchBorderHex: String = "#EF4444",
        val cycleMismatchTextHex: String = "#FCA5A5",
        val durationMs: Long,
        val keepOpen: Boolean,
        val isDelivery: Boolean
    )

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

    fun isKeepOpen(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_KEEP_OPEN, false)

    fun setKeepOpen(context: Context, keepOpen: Boolean) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KEEP_OPEN, keepOpen)
            .apply()
    }

    fun durationSummaryLabel(context: Context): String =
        if (isKeepOpen(context)) "계속표시" else "${getDurationSec(context)}초"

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

    fun showCookWaitAlert(
        context: Context,
        platformLabel: String,
        cookWaitSec: Long,
        storeName: String = "",
        orderCode: String = "",
        durationMs: Long = 3_000L
    ): Boolean {
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) {
            lastShowDetail = "skip:screen_off"
            return false
        }
        val effectiveDurationMs = durationMs.coerceIn(1_500L, 10_000L)
        if (activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < 2_500L) {
            lastShowDetail = "skip:delivery_protected"
            return false
        }
        if (accessibilityHostRef?.get() == null && !Settings.canDrawOverlays(appCtx)) {
            lastShowDetail = "skip:no_overlay_perm"
            return false
        }

        val waitText = formatCookWait(cookWaitSec.coerceAtLeast(300L))
        val cleanPlat = platformLabel.trim().ifBlank { "조리대기" }
        val cleanStore = storeName.trim()
        val cleanOrder = formatShortOrderCode(orderCode)
        val title = "⏰ 조리대기 $waitText 경과"
        val sub = if (cleanStore.isNotBlank()) {
            "[$APP_TAG] $cleanPlat · $cleanStore · 조리 지연 확인"
        } else {
            "[$APP_TAG] $cleanPlat · 매장에 조리 지연·픽업 시간 확인"
        }

        val spec = PopupSpec(
            badgeText = "조리5분",
            badgeBgHex = "#EA580C",
            badgeTextHex = "#FFFFFF",
            cardBgHex = "#F5241106",
            borderHex = "#FB923C",
            titleColorHex = "#FED7AA",
            subColorHex = "#F8FAFC",
            title = title,
            subtitle = sub,
            orderChip = if (cleanOrder.isNotEmpty()) "#$cleanOrder" else "",
            chipBgHex = "#2EFB923C",
            chipBorderHex = "#FB923C",
            chipTextHex = "#FED7AA",
            leftLabel = "",
            leftValue = "",
            leftBorderHex = "#59FB923C",
            leftLabelColorHex = "#94A3B8",
            leftValueColorHex = "#FDBA74",
            rightLabel = "",
            rightValue = "",
            rightBorderHex = "#59FB923C",
            rightLabelColorHex = "#94A3B8",
            rightValueColorHex = "#FED7AA",
            durationMs = effectiveDurationMs,
            keepOpen = false,
            isDelivery = false
        )

        return if (Looper.myLooper() == Looper.getMainLooper()) {
            showOnMain(context, appCtx, spec)
        } else {
            mainHandler.post { showOnMain(context, appCtx, spec) }
            true
        }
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
        batchDurationSec: Long = -1L,
        orderCode: String = "",
        orderDistanceKm: Double = -1.0,
        orderDurationSec: Long = -1L
    ): Boolean {
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) {
            lastShowDetail = "skip:screen_off"
            return false
        }
        val keepOpen = (durationMs <= 0L) && isKeepOpen(appCtx)
        val effectiveDurationMs = if (durationMs > 0L) durationMs else getDurationMs(appCtx)
        val protectWindowMs = if (keepOpen) 3_500L else (effectiveDurationMs - 800L).coerceIn(1_200L, 6_000L)
        if (activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < protectWindowMs) {
            lastShowDetail = "skip:delivery_protected"
            return false
        }
        if (accessibilityHostRef?.get() == null && !Settings.canDrawOverlays(appCtx)) {
            lastShowDetail = "skip:no_overlay_perm"
            return false
        }

        val waitText = formatCookWait(cookWaitSec.coerceAtLeast(0L))
        val title = if (cookWaitSec > 0L) "조리대기 $waitText" else "바로 픽업"
        val cleanPlat = platformLabel.trim().ifBlank { "배달" }
        val cleanStore = storeName.trim()
        val cleanOrder = formatShortOrderCode(orderCode)
        val cleanLeg = legLabel.trim().ifBlank { "콜→픽업" }

        val leftValue = formatMetricPair(legDistanceKm, legDurationSec)
        val leftLabel = if (leftValue.isNotEmpty()) "구간 · $cleanLeg" else ""

        val hasOrderMetric = cleanOrder.isNotEmpty() && (orderDistanceKm >= 0.0 || orderDurationSec > 0L)
        val showFallbackCumulative = !hasOrderMetric && legDistanceKm >= 0.0 && batchTotalKm >= 0.0 &&
            (cleanLeg == "픽업→픽업" || cleanLeg == "배달→픽업" || (batchTotalKm - legDistanceKm) >= 0.05)

        val rightLabel: String
        val rightValue: String
        when {
            hasOrderMetric -> {
                rightLabel = "접수→픽업 #$cleanOrder"
                rightValue = formatMetricPair(orderDistanceKm, orderDurationSec)
            }
            showFallbackCumulative -> {
                rightLabel = "누적 주행"
                rightValue = formatMetricPair(batchTotalKm, batchDurationSec)
            }
            else -> {
                rightLabel = ""
                rightValue = ""
            }
        }

        val sub = if (cleanStore.isNotBlank()) {
            "[$APP_TAG] $cleanPlat · $cleanStore · 배달 시작"
        } else {
            "[$APP_TAG] $cleanPlat · 배달중으로 전환되었습니다"
        }

        val spec = PopupSpec(
            badgeText = "픽업",
            badgeBgHex = "#F59E0B",
            badgeTextHex = "#0F172A",
            cardBgHex = "#F51F1909",
            borderHex = "#FBBF24",
            titleColorHex = "#FDE68A",
            subColorHex = "#F8FAFC",
            title = title,
            subtitle = sub,
            orderChip = if (cleanOrder.isNotEmpty()) "#$cleanOrder" else "",
            chipBgHex = "#2EFBBF24",
            chipBorderHex = "#FBBF24",
            chipTextHex = "#FDE68A",
            leftLabel = leftLabel,
            leftValue = leftValue,
            leftBorderHex = "#597DD3FC",
            leftLabelColorHex = "#94A3B8",
            leftValueColorHex = "#7DD3FC",
            rightLabel = rightLabel,
            rightValue = rightValue,
            rightBorderHex = "#73FBBF24",
            rightLabelColorHex = "#FCD34D",
            rightValueColorHex = "#FEF3C7",
            durationMs = effectiveDurationMs,
            keepOpen = keepOpen,
            isDelivery = false
        )

        return if (Looper.myLooper() == Looper.getMainLooper()) {
            showOnMain(context, appCtx, spec)
        } else {
            mainHandler.post { showOnMain(context, appCtx, spec) }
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
        batchDurationSec: Long = -1L,
        orderCode: String = "",
        orderDistanceKm: Double = -1.0,
        orderDurationSec: Long = -1L,
        cycleCompleted: Boolean = false,
        cycleSeq: Int = 0,
        cycleOrders: Int = 0,
        cycleRemaining: Int = 0,
        cycleDistanceKm: Double = -1.0,
        cycleDurationSec: Long = -1L,
        cycleCookWaitSec: Long = -1L,
        cycleNextAnchored: Boolean = false,
        cycleFeeWon: Int = 0,
        cycleExpectedFeeWon: Int = 0,
        playMismatchSiren: Boolean = false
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
        val keepOpen = (durationMs <= 0L) && isKeepOpen(appCtx)
        val effectiveDurationMs = if (durationMs > 0L) durationMs else getDurationMs(appCtx)

        val wonFmt = NumberFormat.getNumberInstance(Locale.KOREA)
        val title = when {
            feeWon > 0 -> "${wonFmt.format(feeWon)}원"
            completedOrders > 0 -> "오늘 ${completedOrders}건째"
            else -> "배달 완료!"
        }
        val cleanPlat = platformLabel.trim().ifBlank { "배달" }
        val cleanStore = storeName.trim()
        val cleanOrder = formatShortOrderCode(orderCode)
        val countPart = if (completedOrders > 0) "오늘 ${completedOrders}건 완료" else "수고하셨습니다"
        val cleanLeg = legLabel.trim().ifBlank { if (batchOrders >= 2 && isBatchFinal) "배달→배달" else "픽업→배달" }

        val leftValue = formatMetricPair(legDistanceKm, legDurationSec)
        val leftLabel = if (leftValue.isNotEmpty()) "구간 · $cleanLeg" else ""

        val hasOrderMetric = cleanOrder.isNotEmpty() && (orderDistanceKm >= 0.0 || orderDurationSec > 0L)
        val hasFallbackTotal = !hasOrderMetric && batchDistanceKm >= 0.0 && (
            leftValue.isEmpty() ||
                (isBatchFinal && batchOrders >= 2) ||
                (batchDistanceKm - legDistanceKm) >= 0.05 ||
                (batchDurationSec - legDurationSec) >= 15L
            )

        val rightLabel: String
        val rightValue: String
        when {
            hasOrderMetric -> {
                rightLabel = "픽업→완료 #$cleanOrder"
                rightValue = formatMetricPair(orderDistanceKm, orderDurationSec)
            }
            hasFallbackTotal -> {
                rightLabel = when {
                    isBatchFinal && batchOrders >= 2 -> "${batchOrders}건 총합"
                    !isBatchFinal -> "누적 주행"
                    else -> "전체 주행"
                }
                rightValue = formatMetricPair(batchDistanceKm, batchDurationSec)
            }
            else -> {
                rightLabel = ""
                rightValue = ""
            }
        }

        val sub = if (cleanStore.isNotBlank()) {
            "[$APP_TAG] $cleanPlat · $cleanStore · $countPart"
        } else {
            "[$APP_TAG] $cleanPlat · $countPart"
        }

        val cycleDistText = if (cycleDistanceKm >= 0.0) formatDistanceKm(cycleDistanceKm) else ""
        val cycleTimeText = formatMoveDuration(cycleDurationSec)
        val hasCycleMetric = cycleDistText.isNotEmpty() || cycleTimeText.isNotEmpty()
        val cycleHeaderText: String
        val cycleFeeText: String
        val cycleNextTag: String
        val cycleIsCompleted: Boolean
        val cycleBannerBgHex: String
        val cycleBannerBorderHex: String
        var cycleMismatchText = ""
        var cycleMismatchBgHex = "#4AEF4444"
        var cycleMismatchBorderHex = "#EF4444"
        var cycleMismatchTextHex = "#FCA5A5"
        var hasMismatchAlert = false
        when {
            cycleCompleted && cycleOrders > 0 && hasCycleMetric -> {
                val seqLabel = if (cycleSeq > 0) "사이클 #$cycleSeq" else "사이클"
                cycleHeaderText = "🔄 $seqLabel 완료 (${cycleOrders}건)"
                val effectiveCycleFee = if (cycleFeeWon > 0) cycleFeeWon else if (cycleOrders == 1 && feeWon > 0) feeWon else 0
                cycleFeeText = if (effectiveCycleFee > 0) "합계 ${wonFmt.format(effectiveCycleFee)}원" else ""
                cycleNextTag = if (cycleNextAnchored) "다음 콜 ▶" else ""
                cycleIsCompleted = true
                if (cycleExpectedFeeWon > 0 && effectiveCycleFee > 0 && effectiveCycleFee != cycleExpectedFeeWon) {
                    val diff = effectiveCycleFee - cycleExpectedFeeWon
                    val sign = if (diff > 0) "+" else "-"
                    val absDiff = wonFmt.format(kotlin.math.abs(diff))
                    val expFmt = wonFmt.format(cycleExpectedFeeWon)
                    val actFmt = wonFmt.format(effectiveCycleFee)
                    cycleMismatchText = "🚨 금액 차이 ${sign}${absDiff}원 (제시 ${expFmt}원 → ${actFmt}원)"
                    hasMismatchAlert = true
                    if (diff < 0) {
                        cycleBannerBgHex = "#D92A0810"
                        cycleBannerBorderHex = "#EF4444"
                        cycleMismatchBgHex = "#59EF4444"
                        cycleMismatchBorderHex = "#F87171"
                        cycleMismatchTextHex = "#FECACA"
                    } else {
                        cycleBannerBgHex = "#D92A1B06"
                        cycleBannerBorderHex = "#F59E0B"
                        cycleMismatchBgHex = "#4DF59E0B"
                        cycleMismatchBorderHex = "#FBBF24"
                        cycleMismatchTextHex = "#FDE047"
                    }
                } else {
                    cycleBannerBgHex = "#C7072736"
                    cycleBannerBorderHex = "#38BDF8"
                }
            }
            !cycleCompleted && cycleOrders > 0 && cycleRemaining > 0 && hasCycleMetric -> {
                cycleHeaderText = "⏳ 사이클 진행중 · ${cycleOrders}건 완료 (${cycleRemaining}건 남음)"
                cycleFeeText = if (cycleFeeWon > 0) "누적 ${wonFmt.format(cycleFeeWon)}원" else ""
                cycleNextTag = ""
                cycleIsCompleted = false
                cycleBannerBgHex = "#A61E293B"
                cycleBannerBorderHex = "#64748B"
            }
            else -> {
                cycleHeaderText = ""
                cycleFeeText = ""
                cycleNextTag = ""
                cycleIsCompleted = false
                cycleBannerBgHex = "#C7072736"
                cycleBannerBorderHex = "#38BDF8"
            }
        }

        if (hasMismatchAlert && playMismatchSiren) {
            playFeeMismatchSiren()
        }

        val cycleCookText: String
        val cycleMoveText: String
        val cycleHasCookWait: Boolean
        when {
            cycleCompleted && cycleOrders > 0 && hasCycleMetric && cycleCookWaitSec >= 0L -> {
                if (cycleCookWaitSec > 0L) {
                    cycleCookText = "🍳 조리대기 ${formatCookWait(cycleCookWaitSec)}"
                    val moveSec = (cycleDurationSec - cycleCookWaitSec).coerceAtLeast(0L)
                    cycleMoveText = if (cycleDurationSec > 0L && moveSec > 0L) "운행 ${formatMoveDuration(moveSec)}" else ""
                    cycleHasCookWait = true
                } else {
                    cycleCookText = "🍳 조리대기 0초 (바로 픽업)"
                    cycleMoveText = ""
                    cycleHasCookWait = false
                }
            }
            !cycleCompleted && cycleOrders > 0 && cycleRemaining > 0 && hasCycleMetric && cycleCookWaitSec > 0L -> {
                cycleCookText = "🍳 누적 조리대기 ${formatCookWait(cycleCookWaitSec)}"
                cycleMoveText = ""
                cycleHasCookWait = true
            }
            else -> {
                cycleCookText = ""
                cycleMoveText = ""
                cycleHasCookWait = false
            }
        }

        val spec = PopupSpec(
            badgeText = if (hasMismatchAlert) "금액차이" else "완료",
            badgeBgHex = if (hasMismatchAlert) "#DC2626" else "#10B981",
            badgeTextHex = "#FFFFFF",
            cardBgHex = if (hasMismatchAlert) "#F726080E" else "#F506281E",
            borderHex = if (hasMismatchAlert) "#F87171" else "#34D399",
            titleColorHex = if (hasMismatchAlert) "#FECACA" else "#A7F3D0",
            subColorHex = "#E2E8F0",
            title = title,
            subtitle = sub,
            orderChip = if (cleanOrder.isNotEmpty()) "#$cleanOrder" else "",
            chipBgHex = "#2E34D399",
            chipBorderHex = "#34D399",
            chipTextHex = "#A7F3D0",
            leftLabel = leftLabel,
            leftValue = leftValue,
            leftBorderHex = "#61FDE68A",
            leftLabelColorHex = "#94A3B8",
            leftValueColorHex = "#FDE68A",
            rightLabel = rightLabel,
            rightValue = rightValue,
            rightBorderHex = "#7393C5FD",
            rightLabelColorHex = "#93C5FD",
            rightValueColorHex = "#E0F2FE",
            cycleHeaderText = cycleHeaderText,
            cycleFeeText = cycleFeeText,
            cycleDistText = if (cycleHeaderText.isNotEmpty()) cycleDistText else "",
            cycleTimeText = if (cycleHeaderText.isNotEmpty()) cycleTimeText else "",
            cycleCookText = cycleCookText,
            cycleMoveText = cycleMoveText,
            cycleHasCookWait = cycleHasCookWait,
            cycleNextTag = cycleNextTag,
            cycleIsCompleted = cycleIsCompleted,
            cycleBannerBgHex = cycleBannerBgHex,
            cycleBannerBorderHex = cycleBannerBorderHex,
            cycleMismatchText = cycleMismatchText,
            cycleMismatchBgHex = cycleMismatchBgHex,
            cycleMismatchBorderHex = cycleMismatchBorderHex,
            cycleMismatchTextHex = cycleMismatchTextHex,
            durationMs = effectiveDurationMs,
            keepOpen = keepOpen,
            isDelivery = true
        )

        return if (Looper.myLooper() == Looper.getMainLooper()) {
            showOnMain(context, appCtx, spec)
        } else {
            mainHandler.post { showOnMain(context, appCtx, spec) }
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

    private fun showOnMain(callerCtx: Context, appCtx: Context, spec: PopupSpec): Boolean {
        val protectWindowMs = if (spec.keepOpen) 3_500L else (spec.durationMs - 800L).coerceIn(1_200L, 6_000L)
        if (!spec.isDelivery && activeView != null && activeIsDelivery && System.currentTimeMillis() - activeShownAtMs < protectWindowMs) {
            lastShowDetail = "skip:delivery_protected"
            return false
        }
        cancelTimers()
        removeActiveView()

        val topOffsetDp = if (CameraAlertPopup.isShowing()) 192 else 90
        val errors = ArrayList<String>(3)

        // 1순위: AccessibilityService 컨텍스트의 TYPE_ACCESSIBILITY_OVERLAY
        val a11yCtx = accessibilityHostRef?.get()
        if (a11yCtx != null) {
            val res = tryAddOverlay(
                uiCtx = a11yCtx,
                overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                topOffsetDp = topOffsetDp,
                spec = spec,
                tag = "a11y"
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
                spec = spec,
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
        topOffsetDp: Int,
        spec: PopupSpec,
        tag: String
    ): String? {
        val wm = uiCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return "$tag:no_wm"
        val card = buildPopupView(uiCtx, spec)
        val screenW = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { wm.currentWindowMetrics.bounds.width() }.getOrDefault(0)
        } else {
            0
        }.let { if (it > 0) it else uiCtx.resources.displayMetrics.widthPixels }
        val cardWidth = if (screenW > 0) {
            (screenW - dp(uiCtx, 16)).coerceAtLeast(dp(uiCtx, 280)).coerceAtMost(dp(uiCtx, 440))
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
        activeIsDelivery = spec.isDelivery
        activeShownAtMs = System.currentTimeMillis()
        lastShowDetail = "ok:$tag"

        if (!spec.keepOpen) {
            val hideRun = Runnable { removeActiveView() }
            dismissRunnable = hideRun
            mainHandler.postDelayed(hideRun, spec.durationMs.coerceIn(1_500L, 12_000L))
        }
        return null
    }

    private fun buildPopupView(ctx: Context, spec: PopupSpec): LinearLayout {
        val popupAlpha = getAlphaPct(ctx) / 100f
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.VISIBLE
            alpha = popupAlpha
            setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 20).toFloat()
                setColor(Color.parseColor(spec.cardBgHex))
                setStroke(dp(ctx, 2), Color.parseColor(spec.borderHex))
            }
            elevation = dp(ctx, 12).toFloat()
        }

        // 1) 상단 헤더 행: [배지] [메인 제목(조리대기/금액)] ... [우측 주문번호 칩]
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val badgePill = TextView(ctx).apply {
            text = spec.badgeText
            setTextColor(Color.parseColor(spec.badgeTextHex))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 10), dp(ctx, 3), dp(ctx, 10), dp(ctx, 3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 999).toFloat()
                setColor(Color.parseColor(spec.badgeBgHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(ctx, 8)
            }
        }
        headerRow.addView(badgePill)

        val titleView = TextView(ctx).apply {
            text = spec.title
            setTextColor(Color.parseColor(spec.titleColorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        headerRow.addView(titleView)

        if (spec.orderChip.isNotBlank()) {
            val chipView = TextView(ctx).apply {
                text = spec.orderChip
                setTextColor(Color.parseColor(spec.chipTextHex))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(ctx, 8).toFloat()
                    setColor(Color.parseColor(spec.chipBgHex))
                    setStroke(dp(ctx, 1), Color.parseColor(spec.chipBorderHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(ctx, 8)
                }
            }
            headerRow.addView(chipView)
        }
        root.addView(headerRow)

        // 2) 중간 좌우 2칸 비교 박스 (좌: 직전 구간 거리·이동시간 / 우: 주문번호 기준 거리·소요시간)
        val hasLeft = spec.leftValue.isNotBlank()
        val hasRight = spec.rightValue.isNotBlank()
        if (hasLeft || hasRight) {
            val cardsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(ctx, 10)
                }
            }
            if (hasLeft) {
                val leftBox = buildMetricBox(
                    ctx = ctx,
                    label = spec.leftLabel,
                    value = spec.leftValue,
                    borderHex = spec.leftBorderHex,
                    labelColorHex = spec.leftLabelColorHex,
                    valueColorHex = spec.leftValueColorHex,
                    labelBold = false
                )
                leftBox.layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                ).apply {
                    if (hasRight) marginEnd = dp(ctx, 4)
                }
                cardsRow.addView(leftBox)
            }
            if (hasRight) {
                val rightBox = buildMetricBox(
                    ctx = ctx,
                    label = spec.rightLabel,
                    value = spec.rightValue,
                    borderHex = spec.rightBorderHex,
                    labelColorHex = spec.rightLabelColorHex,
                    valueColorHex = spec.rightValueColorHex,
                    labelBold = true
                )
                rightBox.layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                ).apply {
                    if (hasLeft) marginStart = dp(ctx, 4)
                }
                cardsRow.addView(rightBox)
            }
            root.addView(cardsRow)
        }

        // 2-b) 사이클 확대 요약 박스 (제목 + 합계 가격 배지 / 거리 하늘색·시간 주황색 강조)
        if (spec.cycleHeaderText.isNotBlank()) {
            val cycleBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(ctx, 14).toFloat()
                    setColor(Color.parseColor(spec.cycleBannerBgHex))
                    setStroke(dp(ctx, if (spec.cycleIsCompleted) 2 else 1), Color.parseColor(spec.cycleBannerBorderHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(ctx, 10)
                }
            }

            // 1행: 좌측 사이클 제목 / 우측 합계(또는 누적) 가격 강조 배지
            val cycTopRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val cycTitleView = TextView(ctx).apply {
                text = spec.cycleHeaderText
                setTextColor(Color.parseColor(if (spec.cycleIsCompleted) "#E0F2FE" else "#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
            cycTopRow.addView(cycTitleView)

            if (spec.cycleFeeText.isNotBlank()) {
                val feePill = TextView(ctx).apply {
                    text = spec.cycleFeeText
                    setTextColor(Color.parseColor(if (spec.cycleIsCompleted) "#FDE047" else "#FDE68A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (spec.cycleIsCompleted) 15f else 13f)
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    gravity = Gravity.CENTER
                    setPadding(dp(ctx, 9), dp(ctx, 3), dp(ctx, 9), dp(ctx, 3))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(ctx, 8).toFloat()
                        setColor(Color.parseColor(if (spec.cycleIsCompleted) "#38FACC15" else "#26FDE68A"))
                        setStroke(dp(ctx, 1), Color.parseColor(if (spec.cycleIsCompleted) "#FACC15" else "#94A3B8"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(ctx, 8)
                    }
                }
                cycTopRow.addView(feePill)
            }
            cycleBox.addView(cycTopRow)

            // 2행: 좌측 키로수(하늘색) · 시간(주황색) 크게 강조 / 우측 후속 콜 시작 태그
            val cycBottomRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(ctx, 7)
                }
            }
            val metricSpan = SpannableStringBuilder()
            if (spec.cycleDistText.isNotBlank()) {
                val start = metricSpan.length
                metricSpan.append(spec.cycleDistText)
                metricSpan.setSpan(
                    ForegroundColorSpan(Color.parseColor("#38BDF8")),
                    start,
                    metricSpan.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (spec.cycleDistText.isNotBlank() && spec.cycleTimeText.isNotBlank()) {
                val sepStart = metricSpan.length
                metricSpan.append("  ·  ")
                metricSpan.setSpan(
                    ForegroundColorSpan(Color.parseColor("#94A3B8")),
                    sepStart,
                    metricSpan.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (spec.cycleTimeText.isNotBlank()) {
                val start = metricSpan.length
                metricSpan.append(spec.cycleTimeText)
                metricSpan.setSpan(
                    ForegroundColorSpan(Color.parseColor("#FDBA74")),
                    start,
                    metricSpan.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val cycMetricView = TextView(ctx).apply {
                text = metricSpan
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
            cycBottomRow.addView(cycMetricView)

            if (spec.cycleNextTag.isNotBlank()) {
                val nextChip = TextView(ctx).apply {
                    text = spec.cycleNextTag
                    setTextColor(Color.parseColor("#67E8F9"))
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    setPadding(dp(ctx, 7), dp(ctx, 2), dp(ctx, 7), dp(ctx, 2))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(ctx, 7).toFloat()
                        setColor(Color.parseColor("#2E22D3EE"))
                        setStroke(dp(ctx, 1), Color.parseColor("#22D3EE"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(ctx, 8)
                    }
                }
                cycBottomRow.addView(nextChip)
            }
            cycleBox.addView(cycBottomRow)

            // 2-b행: 사이클 누적 조리대기 시간 (+ 순수 운행시간) 표시
            if (spec.cycleCookText.isNotBlank()) {
                val cookSpan = SpannableStringBuilder()
                val cStart = cookSpan.length
                cookSpan.append(spec.cycleCookText)
                cookSpan.setSpan(
                    ForegroundColorSpan(Color.parseColor(if (spec.cycleHasCookWait) "#FDE047" else "#94A3B8")),
                    cStart,
                    cookSpan.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                if (spec.cycleMoveText.isNotBlank()) {
                    val sStart = cookSpan.length
                    cookSpan.append("  ·  ")
                    cookSpan.setSpan(
                        ForegroundColorSpan(Color.parseColor("#64748B")),
                        sStart,
                        cookSpan.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    val mStart = cookSpan.length
                    cookSpan.append(spec.cycleMoveText)
                    cookSpan.setSpan(
                        ForegroundColorSpan(Color.parseColor("#CBD5E1")),
                        mStart,
                        cookSpan.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                val cycCookView = TextView(ctx).apply {
                    text = cookSpan
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (spec.cycleIsCompleted) 13f else 12f)
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 8), dp(ctx, 4))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(ctx, 7).toFloat()
                        setColor(Color.parseColor(if (spec.cycleHasCookWait) "#26F59E0B" else "#1F94A3B8"))
                        setStroke(dp(ctx, 1), Color.parseColor(if (spec.cycleHasCookWait) "#66FBBF24" else "#4064748B"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(ctx, 6)
                    }
                }
                cycleBox.addView(cycCookView)
            }

            // 3행: 처음 수락 합계 금액 vs 완료 합계 금액 불일치 시 강조 경고 스트립
            if (spec.cycleMismatchText.isNotBlank()) {
                val mismatchView = TextView(ctx).apply {
                    text = spec.cycleMismatchText
                    setTextColor(Color.parseColor(spec.cycleMismatchTextHex))
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(ctx, 9).toFloat()
                        setColor(Color.parseColor(spec.cycleMismatchBgHex))
                        setStroke(dp(ctx, 1), Color.parseColor(spec.cycleMismatchBorderHex))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(ctx, 8)
                    }
                }
                cycleBox.addView(mismatchView)
            }
            root.addView(cycleBox)
        }

        // 3) 하단 보조 정보 + 즉시 닫기 [확인] 버튼 행
        val footerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(ctx, 9)
            }
        }

        val subView = TextView(ctx).apply {
            text = spec.subtitle
            setTextColor(Color.parseColor(spec.subColorHex))
            alpha = 0.88f
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginEnd = dp(ctx, 10)
            }
        }
        footerRow.addView(subView)

        val confirmBtn = TextView(ctx).apply {
            text = "확인"
            setTextColor(Color.parseColor(spec.badgeTextHex))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            minWidth = dp(ctx, 60)
            minHeight = dp(ctx, 32)
            setPadding(dp(ctx, 15), dp(ctx, 5), dp(ctx, 15), dp(ctx, 5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 10).toFloat()
                setColor(Color.parseColor(spec.badgeBgHex))
            }
            isClickable = true
            setOnClickListener {
                cancelTimers()
                removeActiveView()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        footerRow.addView(confirmBtn)
        root.addView(footerRow)

        return root
    }

    private fun buildMetricBox(
        ctx: Context,
        label: String,
        value: String,
        borderHex: String,
        labelColorHex: String,
        valueColorHex: String,
        labelBold: Boolean
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 10), dp(ctx, 7), dp(ctx, 10), dp(ctx, 7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 12).toFloat()
                setColor(Color.parseColor("#8C0F172A"))
                setStroke(dp(ctx, 1), Color.parseColor(borderHex))
            }
            addView(TextView(ctx).apply {
                text = label
                setTextColor(Color.parseColor(labelColorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
                if (labelBold) setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = value
                setTextColor(Color.parseColor(valueColorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(ctx, 2), 0, 0)
            })
        }
    }

    private fun formatShortOrderCode(raw: String): String {
        val t = raw.trim()
        if (t.isBlank() || t.startsWith("store:", ignoreCase = true)) return ""
        val short = if (t.contains('-')) t.substringAfterLast('-').trim() else t
        return short.ifBlank { t }.take(12)
    }

    private fun formatMetricPair(km: Double, sec: Long): String {
        val hasKm = km >= 0.0
        val timeText = formatMoveDuration(sec)
        return when {
            hasKm && timeText.isNotEmpty() -> "${formatDistanceKm(km)} · $timeText"
            hasKm -> formatDistanceKm(km)
            timeText.isNotEmpty() -> timeText
            else -> ""
        }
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

    /**
     * 처음 콜 수락 합계 금액과 사이클 완료 합계 금액이 다를 때 '삐용삐용삐용' 3연속 사이렌 경고음을 재생한다.
     * - 별도 음원 파일 없이 AudioTrack PCM 주파수 스윕(900Hz→1520Hz→720Hz × 3회)으로 생성.
     */
    fun playFeeMismatchSiren() {
        Thread({
            val played = runCatching {
                val sampleRate = 22_050
                val bursts = 3
                val riseSamples = (sampleRate * 0.15).toInt()
                val fallSamples = (sampleRate * 0.21).toInt()
                val gapSamples = (sampleRate * 0.05).toInt()
                val burstSamples = riseSamples + fallSamples + gapSamples
                val totalSamples = burstSamples * bursts
                val pcm = ShortArray(totalSamples)
                var phase = 0.0
                val fadeSamples = (sampleRate * 0.012).toInt().coerceAtLeast(1)

                for (b in 0 until bursts) {
                    val baseIdx = b * burstSamples
                    val toneLen = riseSamples + fallSamples
                    for (i in 0 until toneLen) {
                        val freq = if (i < riseSamples) {
                            val t = i.toDouble() / riseSamples
                            900.0 + (1520.0 - 900.0) * t
                        } else {
                            val t = (i - riseSamples).toDouble() / fallSamples
                            1520.0 - (1520.0 - 720.0) * t
                        }
                        phase += 2.0 * PI * freq / sampleRate
                        val env = when {
                            i < fadeSamples -> i.toDouble() / fadeSamples
                            i > toneLen - fadeSamples -> (toneLen - i).toDouble() / fadeSamples
                            else -> 1.0
                        }
                        val raw = 0.78 * sin(phase) + 0.22 * sin(2.0 * phase)
                        pcm[baseIdx + i] = (raw * env * 27_000.0).toInt().coerceIn(-32767, 32767).toShort()
                    }
                }

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(1_350L)
                runCatching { track.stop() }
                runCatching { track.release() }
                true
            }.getOrDefault(false)

            if (!played) {
                runCatching {
                    val tg = ToneGenerator(AudioManager.STREAM_ALARM, 95)
                    repeat(3) {
                        tg.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 280)
                        Thread.sleep(360L)
                    }
                    tg.release()
                }
            }
        }, "fee-mismatch-siren").apply { isDaemon = true }.start()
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
