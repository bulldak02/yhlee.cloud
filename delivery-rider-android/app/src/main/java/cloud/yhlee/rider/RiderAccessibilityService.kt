package cloud.yhlee.rider

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ParsedScreenEntry(
    val platform: String,
    val workDate: String,
    val deliveryCount: Int,
    val basePay: Int,
    val memo: String
)

data class ParsedMissionEntry(
    val platform: String,
    val workDate: String,
    val amount: Int,
    val title: String,
    val claimKey: String
)

/**
 * 순수 읽기 전용 접근성 자동 수집 서비스.
 * - canPerformGestures = false (터치/클릭/제스처 조작 불가)
 * - 배민커넥트 '배달내역'/'배달미션·정산내역' 및 쿠팡이츠 '내 수입'/'프로모션·미션' 화면에서
 *   일별 배달 건수·금액(/api/webhook/screen-sync)과 미션보상금(/api/webhook/mission)을 중복 없이 전송한다.
 */
class RiderAccessibilityService : AccessibilityService() {

    private data class SyncRecord(val sig: String, val atMs: Long)
    private enum class CtaKind { ARRIVE_STORE, PICKUP_COMPLETE, DELIVER_COMPLETE }
    private data class CtaCandidate(
        val kind: CtaKind,
        val label: String,
        val bottomY: Int,
        val topY: Int,
        val clickable: Boolean,
        val isPrimaryContainer: Boolean = false
    )

    private val executor = Executors.newSingleThreadExecutor()
    private var lastCapturedAtMs: Long = 0L
    private var lastPhaseScanAtMs: Long = 0L
    private var lastMissionDumpAtMs: Long = 0L
    private var lastSignature: String = ""
    private var lastSeenOrderCode: String = ""
    private var cookWaitOrderCode: String = ""
    private var cookWaitStoreName: String = ""
    private var cookWaitEnteredAtMs: Long = 0L
    private var lastSeenStoreName: String = ""
    private var lastCompletedOrderCode: String = ""
    private var lastDeliveryPopupAtMs: Long = 0L
    private var lastDeliveryPopupHadFee: Boolean = false
    private var lastDeliveryPopupPlatform: String = ""
    private var lastDeliveryPopupOrders: Int = 0
    private var lastDeliveryPopupStore: String = ""
    private var lastDeliveryPopupFeeSig: String = ""
    private var lastDeliveryPopupBatchDistKm: Double = -1.0
    private var lastDeliveryPopupBatchOrders: Int = 0
    private var lastDeliveryPopupLegDistKm: Double = -1.0
    private var lastDeliveryPopupLegLabel: String = ""
    private var lastDeliveryPopupIsFinal: Boolean = true
    private var lastDeliveryPopupLegDurSec: Long = -1L
    private var lastDeliveryPopupBatchDurSec: Long = -1L
    private var lastDeliveryPopupOrderCode: String = ""
    private var lastDeliveryPopupOrderDistKm: Double = -1.0
    private var lastDeliveryPopupOrderDurSec: Long = -1L
    private var lastDeliveryPopupCycleCompleted: Boolean = false
    private var lastDeliveryPopupCycleSeq: Int = 0
    private var lastDeliveryPopupCycleOrders: Int = 0
    private var lastDeliveryPopupCycleRemaining: Int = 0
    private var lastDeliveryPopupCycleDistKm: Double = -1.0
    private var lastDeliveryPopupCycleDurSec: Long = -1L
    private var lastDeliveryPopupCycleCookWaitSec: Long = -1L
    private var lastDeliveryPopupCycleNextAnchored: Boolean = false
    private var lastDeliveryPopupCycleFeeWon: Int = 0
    private var lastDeliveryPopupCycleExpectedFeeWon: Int = 0
    private var lastDeliveryPopupDeliverEventKey: String = ""
    private var lastDeliveryPopupDeliverDistKm: Double = 0.0
    private var lastDeliveryPopupDeliverDurSec: Long = 0L
    private var lastDeliveryPopupCycleEventKey: String = ""
    private var lastDeliveryPopupCycleStartClock: String = ""
    private var cachedOfferPlatform: String = ""
    private var cachedOfferFeeWon: Int = 0
    private var cachedOfferOrders: Int = 1
    private var cachedOfferSeenAtMs: Long = 0L
    private var cachedOfferPrevOrderCode: String = ""
    private var lastCoupangTodayMapDate: String = ""
    private var lastCoupangTodayMapPay: Int = 0
    private var coupangKnownFeeSumSinceMap: Int = 0
    private var coupangUnpricedSinceMap: Int = 0
    private var lastWaitingDiagDumpAtMs: Long = 0L
    private var lastParsedDiagDumpSig: String = ""
    private var lastParsedDiagDumpAtMs: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingEarningsRetryRunnable: Runnable? = null
    private var fastEarningsRetryUntilMs: Long = 0L
    private var lastBaeminTodayMapDate: String = ""
    private var lastBaeminTodayMapPay: Int = 0
    private var lastBaeminPrevDayMapPay: Int = 0
    private var baeminMapZeroSeenDate: String = ""
    private var baeminMapCandidateDate: String = ""
    private var baeminMapCandidatePay: Int = 0
    private var baeminMapCandidateFirstSeenAtMs: Long = 0L
    private var baeminMapBaselineFresh: Boolean = false
    private var baeminKnownFeeSumSinceMap: Int = 0
    private var baeminUnpricedSinceMap: Int = 0
    private var lastBaeminLiveDate: String = ""
    private var lastBaeminLiveCount: Int = 0
    private var lastBaeminLivePay: Int = 0
    private var lastBaeminHistoryDate: String = ""
    private var lastBaeminHistoryCount: Int = 0
    private var lastBaeminHistoryPay: Int = 0
    private var lastBaeminMyPageTodayCount: Int = 0
    private var lastBaeminMyPageTodayPay: Int = 0
    private var lastBaeminMapSeenAtMs: Long = 0L
    private var lastBaeminTabClickLabel: String = ""
    private var lastBaeminTabClickAtMs: Long = 0L
    private var baeminMyPageEverTappedYesterday: Boolean = false
    private var baeminTabGraceUntilMs: Long = 0L
    private var lastBaeminDeliveryEventAtMs: Long = 0L
    private var pendingBaeminDeliverFallbackRunnable: Runnable? = null
    private var lastClickOrderCode: String = ""
    private val pickedUpOrderKeys = LinkedHashSet<String>()
    private var lastTransientResumeAtMs: Long = 0L
    private var waitingScreenFirstSeenAtMs: Long = 0L
    private var waitingScreenPlatform: String = ""
    private var lastDeliverySubmitEvidenceAtMs: Long = 0L
    private var lastDeliverySubmitPlatform: String = ""
    private var lastMapPayDeltaWon: Int = 0
    private var lastMapPayDeltaAtMs: Long = 0L
    private var lastMapPayDeltaPlatform: String = ""
    private val lastSyncedMap = ConcurrentHashMap<String, SyncRecord>()
    private val lastMissionSentAt = ConcurrentHashMap<String, Long>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = WeakReference(this)
        DeliveryEventPopup.setAccessibilityHost(this)
        CameraAlertPopup.setAccessibilityHost(this)
        RiderQuickOverlayService.syncState(applicationContext)
        val prefs = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        lastBaeminTodayMapDate = prefs.getString(KEY_BAEMIN_MAP_DATE, "").orEmpty()
        lastBaeminTodayMapPay = prefs.getInt(KEY_BAEMIN_MAP_PAY, 0)
        lastBaeminLiveDate = prefs.getString(KEY_BAEMIN_LIVE_DATE, "").orEmpty()
        lastBaeminLiveCount = prefs.getInt(KEY_BAEMIN_LIVE_COUNT, 0)
        lastBaeminLivePay = prefs.getInt(KEY_BAEMIN_LIVE_PAY, 0)
    }

    override fun onDestroy() {
        pendingEarningsRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingEarningsRetryRunnable = null
        cancelBaeminDeliverConfirmFallback()
        DeliveryEventPopup.setAccessibilityHost(null)
        CameraAlertPopup.setAccessibilityHost(null)
        activeInstance = null
        super.onDestroy()
    }

    private fun scanCurrentWindowForPhase() {
        if (!RiderRideStateBus.isRunning) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return
        val root = rootInActiveWindow ?: return
        val rootPkg = root.packageName?.toString()?.trim().orEmpty()
        if (rootPkg != PKG_BAEMIN && rootPkg != PKG_COUPANG) {
            root.recycle()
            return
        }
        val rootRect = Rect()
        val rawLines = ArrayList<String>(120)
        val ctaCandidates = ArrayList<CtaCandidate>(10)
        val walkStats = IntArray(3)
        val mainWindowId = root.windowId
        try {
            root.getBoundsInScreen(rootRect)
            val screenH = rootRect.bottom.takeIf { it > 0 } ?: 2400
            collectVisibleTextAndCtas(root, rawLines, ctaCandidates, 0, screenH, true, false, false, false, walkStats)
            runCatching {
                for (win in windows) {
                    if (win.id == mainWindowId) continue
                    val wRoot = win.root ?: continue
                    try {
                        if (wRoot.packageName?.toString()?.trim() == rootPkg) {
                            collectVisibleTextAndCtas(wRoot, rawLines, ctaCandidates, 0, screenH, true, false, false, false, walkStats)
                        }
                    } finally {
                        wRoot.recycle()
                    }
                }
            }
        } finally {
            root.recycle()
        }
        if (rawLines.isEmpty()) return
        val normalizedLines = rawLines.map { it.removePrefix("[desc] ").trim() }
        if (rootPkg == PKG_BAEMIN) cacheBaeminMapTodayIncome(normalizedLines, System.currentTimeMillis())
        val cleanLines = normalizedLines.filter { it.isNotEmpty() && !it.contains("_") }
        val screenH = rootRect.bottom.takeIf { it > 0 } ?: 2400
        lastPhaseScanAtMs = System.currentTimeMillis()
        detectLiveRidePhase(rootPkg, cleanLines, ctaCandidates, screenH)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val eventPkg = event.packageName?.toString()?.trim().orEmpty()
        if (eventPkg != PKG_BAEMIN && eventPkg != PKG_COUPANG) return

        // 화면 꺼짐(대기) 중에는 접근성 IPC 탐색을 즉시 중단해 배터리 보호
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return

        val now = System.currentTimeMillis()
        val rideRunning = RiderRideStateBus.isRunning

        val isClickEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        val isWinState = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isFreshStart = if (rideRunning) {
            val snap = RiderRideStateBus.snapshot()
            snap.phase == RiderPhase.WAIT_CALL && snap.durationSec <= 15L
        } else {
            false
        }
        val phaseIntervalMs = when {
            isWinState -> 180L
            isFreshStart -> 250L
            else -> 380L
        }
        val earningsIntervalMs = when {
            now < fastEarningsRetryUntilMs -> 700L
            isWinState -> 700L
            else -> 2_500L
        }
        val needEarningsScan = (now - lastCapturedAtMs >= earningsIntervalMs)
        val needFastPhaseScan = rideRunning && (now - lastPhaseScanAtMs >= phaseIntervalMs)
        if (!isClickEvent && !needEarningsScan && !needFastPhaseScan) {
            return
        }

        // 활성 창이 실제 배민·쿠팡인지 먼저 검증 (홈 화면·타 앱 위 플로팅 아이콘 이벤트 오인식 원천 차단)
        val root = rootInActiveWindow ?: return
        val rootPkg = root.packageName?.toString()?.trim().orEmpty()
        if (rootPkg != PKG_BAEMIN && rootPkg != PKG_COUPANG) {
            root.recycle()
            return
        }
        val pkg = rootPkg

        if (isClickEvent && pkg == PKG_BAEMIN) {
            trackBaeminNavClick(event, root, now)
        }

        if (isClickEvent && rideRunning) {
            if (handleRideButtonClick(pkg, event, root)) {
                root.recycle()
                return
            }
        }

        if (!needEarningsScan && !needFastPhaseScan) {
            root.recycle()
            return
        }

        val rootRect = Rect()
        val rawLines = ArrayList<String>(120)
        val ctaCandidates = ArrayList<CtaCandidate>(10)
        val walkStats = IntArray(3) // [0]=visitedNodes, [1]=maxDepth, [2]=baeminTabSelectMask
        val mainWindowId = root.windowId
        try {
            root.getBoundsInScreen(rootRect)
            val screenH = rootRect.bottom.takeIf { it > 0 } ?: 2400
            collectVisibleTextAndCtas(
                node = root,
                outLines = rawLines,
                outCtas = ctaCandidates,
                depth = 0,
                screenH = screenH,
                ancestorEnabled = true,
                ancestorClickable = false,
                ancestorInBaeminCta = false,
                ancestorSelected = false,
                stats = walkStats
            )
            runCatching {
                for (win in windows) {
                    if (win.id == mainWindowId) continue
                    val wRoot = win.root ?: continue
                    try {
                        if (wRoot.packageName?.toString()?.trim() == pkg) {
                            collectVisibleTextAndCtas(
                                node = wRoot,
                                outLines = rawLines,
                                outCtas = ctaCandidates,
                                depth = 0,
                                screenH = screenH,
                                ancestorEnabled = true,
                                ancestorClickable = false,
                                ancestorInBaeminCta = false,
                                ancestorSelected = false,
                                stats = walkStats
                            )
                        }
                    } finally {
                        wRoot.recycle()
                    }
                }
            }
        } finally {
            root.recycle()
        }

        if (rawLines.isEmpty()) return

        val normalizedLines = rawLines.map { it.removePrefix("[desc] ").trim() }
        if (pkg == PKG_BAEMIN) cacheBaeminMapTodayIncome(normalizedLines, now)
        if (pkg == PKG_COUPANG) cacheCoupangMapTodayIncome(normalizedLines, now)
        val cleanLines = normalizedLines.filter { it.isNotEmpty() && !it.contains("_") }
        val screenH = rootRect.bottom.takeIf { it > 0 } ?: 2400

        if (needFastPhaseScan) {
            lastPhaseScanAtMs = now
            detectLiveRidePhase(pkg, cleanLines, ctaCandidates, screenH)
        }

        if (!needEarningsScan) return
        processEarningsScreen(pkg, rawLines, normalizedLines, cleanLines, ctaCandidates, walkStats, now)
    }

    private fun processEarningsScreen(
        pkg: String,
        rawLines: List<String>,
        normalizedLines: List<String>,
        cleanLines: List<String>,
        ctaCandidates: List<CtaCandidate>,
        walkStats: IntArray,
        now: Long,
        allowRetrySchedule: Boolean = true
    ) {
        val signature = "$pkg|$lastBaeminTabClickLabel|$baeminMyPageEverTappedYesterday|${rawLines.joinToString("|")}"
        val inBaeminTabGrace = pkg == PKG_BAEMIN && now < baeminTabGraceUntilMs
        if (!inBaeminTabGrace && signature == lastSignature && now - lastCapturedAtMs < 20_000L) return

        lastCapturedAtMs = now
        if (!inBaeminTabGrace) {
            lastSignature = signature
        }

        val tabMask = if (walkStats.size >= 3) walkStats[2] else 0
        val parsed = when (pkg) {
            PKG_BAEMIN -> parseBaeminDaily(normalizedLines, tabMask, now)
            PKG_COUPANG -> parseCoupangDaily(normalizedLines)
            else -> emptyList()
        }
        val parsedMissions = when (pkg) {
            PKG_BAEMIN -> parseBaeminMissions(normalizedLines)
            PKG_COUPANG -> parseCoupangMissions(normalizedLines)
            else -> emptyList()
        }

        if (parsed.isNotEmpty()) {
            fastEarningsRetryUntilMs = 0L
            pendingEarningsRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingEarningsRetryRunnable = null
        } else if (allowRetrySchedule && (inBaeminTabGrace || isEarningsScreenCandidate(normalizedLines))) {
            // 배달내역/마이페이지/내 수입 화면이 로딩 중이거나 탭 전환 직후일 때 0.65초 후 재스캔
            fastEarningsRetryUntilMs = now + 4_000L
            scheduleEarningsRescan()
        }

        val isMissionScreen = looksLikeMissionScreen(normalizedLines)
        val diagOn = isDiagModeEnabled(applicationContext)
        val shouldAutoDumpMission = isMissionScreen && parsedMissions.isEmpty() && (now - lastMissionDumpAtMs > 60_000L)
        if (shouldAutoDumpMission) lastMissionDumpAtMs = now

        val isIdleWaitingDump = parsed.isEmpty() && parsedMissions.isEmpty() &&
            RiderRideStateBus.snapshot().phase == RiderPhase.WAIT_CALL &&
            (cleanLines.contains("온라인 상태입니다") ||
                cleanLines.contains("가까운 주문을 찾는 중") ||
                cleanLines.contains("더 넓은 지역에서 찾는 중") ||
                cleanLines.any {
                    it.contains("바쁨 지역으로 이동해 배차를 받아보세요") ||
                        it.contains("새로운 대기배달을") ||
                        it.contains("신규배차를 켜고 배달을 시작하세요") ||
                        it.contains("현재 위치와 가까운 배차를 찾고")
                })
        val skipRedundantIdleDump = isIdleWaitingDump && (now - lastWaitingDiagDumpAtMs < 60_000L)
        if (diagOn && isIdleWaitingDump && !skipRedundantIdleDump) {
            lastWaitingDiagDumpAtMs = now
        }

        val parsedDiagSig = if (parsed.isNotEmpty() && parsedMissions.isEmpty()) {
            parsed.joinToString(",") { "${it.platform}|${it.workDate}|${it.deliveryCount}|${it.basePay}" }
        } else {
            ""
        }
        val skipRedundantParsedDump = parsedDiagSig.isNotEmpty() &&
            parsedDiagSig == lastParsedDiagDumpSig &&
            (now - lastParsedDiagDumpAtMs < 60_000L)
        if (parsedDiagSig.isNotEmpty() && !skipRedundantParsedDump) {
            lastParsedDiagDumpSig = parsedDiagSig
            lastParsedDiagDumpAtMs = now
        }

        if ((diagOn && !skipRedundantIdleDump && !skipRedundantParsedDump) ||
            (parsed.isNotEmpty() && !skipRedundantParsedDump) ||
            parsedMissions.isNotEmpty() ||
            shouldAutoDumpMission
        ) {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date(now))
            val snap = RiderRideStateBus.snapshot()
            val diagOrd = extractOrderCode(cleanLines)
            val tabSuffix = if (tabMask != 0) " · tab=$tabMask" else ""
            val block = buildString {
                append("=== [$ts] [웹] $pkg (배달 ${parsed.size}건 · 미션 ${parsedMissions.size}건 · 상태 ${snap.phase.label} · d=${walkStats[1]}/n=${walkStats[0]}$tabSuffix${if (diagOrd.isNotBlank()) " · ord=$diagOrd" else ""}) ===\n")
                for (item in parsed) {
                    append("  [배달] ${item.workDate} | ${item.platform} | ${item.deliveryCount}건 | ${item.basePay}원\n")
                }
                for (m in parsedMissions) {
                    append("  [미션] ${m.workDate} | ${m.platform} | +${m.amount}원 | ${m.title}\n")
                }
                if (diagOn && ctaCandidates.isNotEmpty()) {
                    for (c in ctaCandidates.take(6)) {
                        append("  [CTA] ${c.kind} | \"${c.label}\" | y=${c.topY}..${c.bottomY} | click=${c.clickable} | pri=${c.isPrimaryContainer}\n")
                    }
                }
                if (parsed.isEmpty() && parsedMissions.isEmpty()) {
                    for (line in rawLines.take(100)) {
                        append(line).append('\n')
                    }
                }
            }
            appendDump(applicationContext, block)
        }

        if (parsed.isNotEmpty()) dispatchSync(pkg, parsed, now)
        if (parsedMissions.isNotEmpty()) dispatchMissionSync(pkg, parsedMissions, now)
    }

    private fun scheduleEarningsRescan() {
        pendingEarningsRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingEarningsRetryRunnable = null
            runCatching { rescanCurrentWindowForEarnings() }
        }
        pendingEarningsRetryRunnable = r
        mainHandler.postDelayed(r, 650L)
    }

    private fun rescanCurrentWindowForEarnings() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString()?.trim().orEmpty()
        if (pkg != PKG_BAEMIN && pkg != PKG_COUPANG) {
            root.recycle()
            return
        }
        val rootRect = Rect()
        val rawLines = ArrayList<String>(120)
        val ctaCandidates = ArrayList<CtaCandidate>(10)
        val walkStats = IntArray(3)
        val mainWindowId = root.windowId
        try {
            root.getBoundsInScreen(rootRect)
            val screenH = rootRect.bottom.takeIf { it > 0 } ?: 2400
            collectVisibleTextAndCtas(root, rawLines, ctaCandidates, 0, screenH, true, false, false, false, walkStats)
            runCatching {
                for (win in windows) {
                    if (win.id == mainWindowId) continue
                    val wRoot = win.root ?: continue
                    try {
                        if (wRoot.packageName?.toString()?.trim() == pkg) {
                            collectVisibleTextAndCtas(wRoot, rawLines, ctaCandidates, 0, screenH, true, false, false, false, walkStats)
                        }
                    } finally {
                        wRoot.recycle()
                    }
                }
            }
        } finally {
            root.recycle()
        }
        if (rawLines.isEmpty()) return
        val normalizedLines = rawLines.map { it.removePrefix("[desc] ").trim() }
        val nowMs = System.currentTimeMillis()
        if (pkg == PKG_BAEMIN) cacheBaeminMapTodayIncome(normalizedLines, nowMs)
        val cleanLines = normalizedLines.filter { it.isNotEmpty() && !it.contains("_") }
        processEarningsScreen(
            pkg = pkg,
            rawLines = rawLines,
            normalizedLines = normalizedLines,
            cleanLines = cleanLines,
            ctaCandidates = ctaCandidates,
            walkStats = walkStats,
            now = nowMs,
            allowRetrySchedule = false
        )
    }

    override fun onInterrupt() {
        // 읽기 전용 서비스
    }

    private fun extractClickedText(event: AccessibilityEvent): String {
        val parts = ArrayList<String>(10)
        for (t in event.text) {
            val s = t?.toString()?.trim().orEmpty()
            if (s.isNotBlank() && parts.lastOrNull() != s) parts.add(s)
        }

        val source = event.source
        if (source != null) {
            try {
                collectShortNodeText(source, parts, 0)
                if (parts.none { hasKorean(it) }) {
                    val parent = source.parent
                    if (parent != null) {
                        try {
                            collectShortNodeText(parent, parts, 0)
                        } finally {
                            parent.recycle()
                        }
                    }
                }
            } finally {
                source.recycle()
            }
        }

        val koreanParts = parts.filter { hasKorean(it) }
        if (koreanParts.isNotEmpty()) {
            return koreanParts.joinToString(" ").trim()
        }
        val desc = event.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotBlank() && parts.isEmpty()) return desc
        return parts.joinToString(" ").trim()
    }

    private fun hasKorean(s: String): Boolean = s.any { it in '\uAC00'..'\uD7A3' }

    private fun collectShortNodeText(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 10 || out.size >= 12) return
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (t.isNotBlank()) {
            val cleaned = t.replace("\n", " ").replace(Regex("\\s+"), " ").take(40)
            if (out.lastOrNull() != cleaned) out.add(cleaned)
        } else if (d.isNotBlank() && hasKorean(d) && !d.contains("_")) {
            val cleaned = d.replace("\n", " ").replace(Regex("\\s+"), " ").take(40)
            if (out.lastOrNull() != cleaned) out.add(cleaned)
        }
        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            try {
                collectShortNodeText(child, out, depth + 1)
            } finally {
                child.recycle()
            }
        }
    }

    private fun extractTopHeaderLines(root: AccessibilityNodeInfo): List<String> {
        val out = ArrayList<String>(16)
        val visited = IntArray(1)
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || visited[0] >= 48 || out.size >= 16) return
            visited[0] += 1
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val v = if (t.isNotBlank()) t else d
            if (v.isNotBlank() && !v.contains("_")) {
                val cleaned = v.replace("\n", " ").replace(Regex("\\s+"), " ").take(60)
                if (out.lastOrNull() != cleaned) out.add(cleaned)
            }
            val count = node.childCount
            for (i in 0 until count) {
                if (visited[0] >= 48 || out.size >= 16) break
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    child.recycle()
                }
            }
        }
        walk(root, 0)
        return out
    }

    private fun isStrictNonRideScreen(lines: List<String>): Boolean {
        if (isForegroundMapScreen(lines)) return false
        val top = lines.take(8)
        if (top.any { it in STRICT_NON_RIDE_HEADERS }) return true
        if (lines.any { it.contains("운행일") } &&
            lines.any { it.contains("배달건") || it.contains("배달료 합계") || it.contains("배달료합계") }
        ) return true
        if (lines.any { it.contains("일별 배달 수수료") }) return true
        return false
    }

    private fun cancelBaeminDeliverConfirmFallback() {
        pendingBaeminDeliverFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingBaeminDeliverFallbackRunnable = null
    }

    private fun scheduleBaeminDeliverConfirmFallback(clickKey: String, storeName: String, orderCode: String = "") {
        cancelBaeminDeliverConfirmFallback()
        val r = Runnable {
            pendingBaeminDeliverFallbackRunnable = null
            if (!RiderRideStateBus.isRunning) return@Runnable
            val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                hintPhase = RiderPhase.WAIT_CALL,
                orderCompleted = true,
                platformLabel = "배민",
                fromButtonClick = true,
                completionKey = clickKey,
                bypassClickHold = true,
                allowPickupPopup = false,
                orderCode = orderCode.ifBlank { lastSeenOrderCode },
                storeName = storeName
            )
            if (outcome.delivered) {
                lastBaeminDeliveryEventAtMs = System.currentTimeMillis()
                if (lastSeenOrderCode.isNotBlank()) lastCompletedOrderCode = lastSeenOrderCode
            }
            handleEventPopupForOutcome(
                outcome = outcome,
                platformLabel = "배민",
                feeWon = 0,
                storeName = storeName,
                completionKey = clickKey
            )
            if (outcome.changed) logPhaseChange("배민", "전달 완료 확인(폴백) → 콜대기(완료+1)")
        }
        pendingBaeminDeliverFallbackRunnable = r
        mainHandler.postDelayed(r, 1_800L)
    }

    private fun handleRideButtonClick(pkg: String, event: AccessibilityEvent, root: AccessibilityNodeInfo): Boolean {
        val label = if (pkg == PKG_COUPANG) "쿠팡" else "배민"
        val raw = extractClickedText(event)
        if (raw.isBlank() || raw.length > 36) return false
        val compact = raw.replace(Regex("\\s+"), "")

        if (compact.contains("예정") || compact.contains("내역") || compact.contains("완료됨") ||
            compact.contains("되었") || compact.contains("이력") || compact.contains("안내") ||
            compact.contains("취소")
        ) return false

        val topLines = extractTopHeaderLines(root)
        if (isStrictNonRideScreen(topLines)) return false

        val isPhotoStep = compact.contains("사진") || compact.contains("촬영")
        val isQrStep = isQrPickupActionText(compact)

        if (compact in setOf("거절", "거절하기", "모두거절", "배차거절", "콜거절")) {
            cachedOfferFeeWon = 0
            cachedOfferSeenAtMs = 0L
            cachedOfferPrevOrderCode = ""
        }
        val nowClickMs = System.currentTimeMillis()
        // 쿠팡 배달중 상단 미니 배너("17,268원 | 6.9km ...") 클릭은 상세 열기이므로 캐시만 보강하고 수락으로 오판하지 않음
        if (pkg == PKG_COUPANG && COUPANG_INLINE_OFFER_REGEX.containsMatchIn(raw.trim())) {
            val (bannerFee, bannerOrd) = extractOfferFeeAndOrders(pkg, listOf(raw.trim()))
            if (bannerFee > 0) {
                if (cachedOfferFeeWon == 0 || (nowClickMs - cachedOfferSeenAtMs) > 25_000L) {
                    cachedOfferPrevOrderCode = lastSeenOrderCode
                }
                cachedOfferPlatform = label
                cachedOfferFeeWon = bannerFee
                cachedOfferOrders = bannerOrd.coerceAtLeast(1)
                cachedOfferSeenAtMs = nowClickMs
            }
        }
        val hasRecentOfferCache = cachedOfferPlatform == label &&
            cachedOfferFeeWon > 0 &&
            (nowClickMs - cachedOfferSeenAtMs) <= 60_000L
        val isOfferAcceptClick = compact in setOf(
            "주문수락", "배차수락", "모두수락", "콜수락", "수락하기", "수락후경로변경",
            "배달수락", "추가수락", "추가배달수락", "즉시배정"
        ) ||
            compact.endsWith("모두수락") ||
            compact.endsWith("건수락") ||
            (compact.length <= 12 && (compact.contains("배차수락") || compact.contains("추가수락"))) ||
            (hasRecentOfferCache && compact in setOf("수락", "추가하기", "배달추가", "주문추가", "경로에추가"))
        if (isOfferAcceptClick) {
            val offerFee = if (hasRecentOfferCache) cachedOfferFeeWon else 0
            val offerOrd = if (hasRecentOfferCache) cachedOfferOrders else 1
            cachedOfferFeeWon = 0
            cachedOfferSeenAtMs = 0L
            cachedOfferPrevOrderCode = ""
            RiderRideStateBus.markCallAccepted(label, offerFee, offerOrd)
            if (offerFee > 0) {
                logCallAccepted(label, offerFee, offerOrd)
            }
            if (offerFee > 0 && isDiagModeEnabled(applicationContext)) {
                val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                appendDump(applicationContext, "[$ts] [OFFER_ACCEPT][웹] $label | fee=${offerFee}원 | orders=$offerOrd\n")
            }
        }
        if (compact == "촬영" ||
            (isPhotoStep && (compact.contains("전달") || compact.contains("배달"))) ||
            (!isPhotoStep && isDeliverCompleteActionText(compact))
        ) {
            lastDeliverySubmitEvidenceAtMs = System.currentTimeMillis()
            lastDeliverySubmitPlatform = label
        }

        val handled = when {
            !isPhotoStep && isDeliverCompleteActionText(compact) -> {
                val clickKey = if (lastSeenOrderCode.isNotBlank()) "$label|$lastSeenOrderCode" else ""
                if (pkg == PKG_BAEMIN) {
                    val isLiveMap = isForegroundMapScreen(topLines)
                    val isConfirmModal = topLines.any {
                        it.contains("직접 전달했나요") || it.contains("전달 사진을 촬영해주세요")
                    } || !isLiveMap
                    if (!isConfirmModal) {
                        RiderRideStateBus.onAccessibilityPhaseHint(
                            hintPhase = RiderPhase.DELIVERING,
                            orderCompleted = false,
                            platformLabel = label,
                            fromButtonClick = true,
                            allowPickupPopup = false
                        )
                        "→ 전달확인 대기"
                    } else {
                        scheduleBaeminDeliverConfirmFallback(clickKey, lastSeenStoreName, lastSeenOrderCode)
                        "→ 전달확인(배너대기)"
                    }
                } else {
                    val hasRemainingOnPlatform = topLines.any {
                        it.contains("다음 배달") || it.contains("남은 배달") || it.contains("배달 이어서")
                    } || RiderRideStateBus.hasRemainingSamePlatformOrder(label)
                    val targetPhase = if (hasRemainingOnPlatform) RiderPhase.DELIVERING else RiderPhase.WAIT_CALL
                    val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                        hintPhase = targetPhase,
                        orderCompleted = true,
                        platformLabel = label,
                        fromButtonClick = true,
                        markPickedUp = hasRemainingOnPlatform,
                        completionKey = clickKey,
                        orderCode = lastSeenOrderCode,
                        storeName = lastSeenStoreName
                    )
                    handleEventPopupForOutcome(outcome, label, feeWon = 0, storeName = lastSeenStoreName, completionKey = clickKey)
                    if (outcome.changed) {
                        logPhaseChange(label, if (hasRemainingOnPlatform) "클릭감지[$raw] → 배달중 유지(완료+1)" else "클릭감지[$raw] → 콜대기(완료+1)")
                    }
                    if (hasRemainingOnPlatform) "→ 배달중(완료+1)" else "→ 콜대기(완료+1)"
                }
            }
            isPhotoStep && (compact.contains("전달") || compact.contains("배달")) -> {
                if (RiderRideStateBus.onAccessibilityPhaseHint(
                        hintPhase = RiderPhase.DELIVERING,
                        orderCompleted = false,
                        platformLabel = label,
                        fromButtonClick = true,
                        allowPickupPopup = false
                    )
                ) {
                    logPhaseChange(label, "클릭감지[$raw] → 배달중")
                }
                "→ 배달중"
            }
            isQrStep -> {
                if (lastSeenOrderCode.isNotBlank()) cookWaitOrderCode = lastSeenOrderCode
                cookWaitStoreName = lastSeenStoreName
                cookWaitEnteredAtMs = System.currentTimeMillis()
                if (RiderRideStateBus.onAccessibilityPhaseHint(RiderPhase.WAIT_COOK, false, label, true)) {
                    logPhaseChange(label, "클릭감지[$raw] → 조리대기(QR스캔)")
                }
                "→ 조리대기(QR스캔)"
            }
            !isPhotoStep && isPickupCompleteActionText(compact) -> {
                val popupStore = cookWaitStoreName.ifBlank { lastSeenStoreName }
                val individualCookSec = if (cookWaitEnteredAtMs > 0L) {
                    ((System.currentTimeMillis() - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
                } else {
                    -1L
                }
                val prevCookOrd = cookWaitOrderCode
                val pickedOrderCode = prevCookOrd.ifBlank { lastSeenOrderCode }
                val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                    hintPhase = RiderPhase.DELIVERING,
                    orderCompleted = false,
                    platformLabel = label,
                    fromButtonClick = true,
                    allowPickupPopup = true,
                    orderCode = pickedOrderCode,
                    storeName = popupStore
                )
                markOrderPickedUp(label, pickedOrderCode)
                cookWaitOrderCode = ""
                cookWaitStoreName = ""
                cookWaitEnteredAtMs = 0L
                handleEventPopupForOutcome(outcome, label, storeName = popupStore, cookWaitOverrideSec = individualCookSec)
                if (outcome.changed) {
                    logPhaseChange(label, "클릭감지[$raw] → 배달중")
                }
                "→ 배달중"
            }
            isArriveStoreActionText(compact) -> {
                if (lastSeenOrderCode.isNotBlank()) cookWaitOrderCode = lastSeenOrderCode
                cookWaitStoreName = lastSeenStoreName
                cookWaitEnteredAtMs = System.currentTimeMillis()
                if (RiderRideStateBus.onAccessibilityPhaseHint(RiderPhase.WAIT_COOK, false, label, true)) {
                    logPhaseChange(label, "클릭감지[$raw] → 조리대기")
                }
                "→ 조리대기"
            }
            else -> null
        }
        if (handled != null && lastSeenOrderCode.isNotBlank()) {
            lastClickOrderCode = lastSeenOrderCode
        }
        if (isDiagModeEnabled(applicationContext)) {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
            appendDump(applicationContext, "[$ts] [CLICK] $pkg | \"$raw\" ${handled ?: "(미매칭)"}\n")
        }
        return handled != null
    }

    private fun extractOrderCode(cleanLines: List<String>): String {
        val orderInfoIdx = cleanLines.indexOf("주문정보")
        if (orderInfoIdx >= 0) {
            val part1 = cleanLines.getOrNull(orderInfoIdx + 1)?.trim().orEmpty()
            val part2 = cleanLines.getOrNull(orderInfoIdx + 2)?.trim().orEmpty()
            if (ORDER_CODE_REGEX.matches(part1) && part1.any { it.isDigit() }) {
                if (SHORT_ORDER_SUFFIX_REGEX.matches(part2)) {
                    return "$part1-$part2"
                }
                return part1
            }
        }
        for (line in cleanLines) {
            val t = line.trim()
            if (ORDER_CODE_REGEX.matches(t) && t.any { it.isDigit() }) return t
        }
        val storeIdx = cleanLines.indexOf("가게명")
        if (storeIdx >= 0) {
            val storeName = cleanLines.getOrNull(storeIdx + 1)?.trim().orEmpty()
            if (storeName.length in 2..32) return "store:$storeName"
        }
        return ""
    }

    private fun detectLiveRidePhase(
        pkg: String,
        cleanLines: List<String>,
        ctas: List<CtaCandidate>,
        screenH: Int
    ) {
        val label = if (pkg == PKG_COUPANG) "쿠팡" else "배민"
        val cleanJoined = cleanLines.joinToString(" ")
        // 과거 이력/정산/설정/미션/상세수입 화면에서는 운행 상태를 건드리지 않음.
        // 특히 배민 '배달내역'은 과거 주문 행마다 클릭 가능한 '전달완료' 배지가 있어 ctas가 비지 않으므로,
        // 상단 헤더가 명확한 비운행 화면은 ctas 유무와 무관하게 최우선 차단한다.
        if (isStrictNonRideScreen(cleanLines)) return
        val isLiveMapScreen = cleanLines.contains("지도") && cleanLines.contains("NAVER")
        val isNonRideScreen = !isLiveMapScreen && ctas.isEmpty() && cleanLines.any { line ->
            NON_RIDE_SCREEN_MARKERS.any { marker -> line == marker || line.startsWith("$marker ") || line.contains("일별 배달 수수료") }
        }
        if (isNonRideScreen) return

        // 배민 과거 배달내역 상세 영수증 화면(지도+NAVER+구간배달료/배달료기준거리/상세 확인)에서는 운행 상태를 건드리지 않음
        val isReceiptDetail = cleanLines.any { line ->
            line == "상세 확인" || line == "구간배달료" || line.startsWith("배달료기준거리") || line == "상세 수입 내역"
        }
        if (isReceiptDetail) return

        // 앱 전환 복귀 직후 쿠팡이 잠깐 그리는 빈 지도/오프라인 스켈레톤 및 네트워크 일시 오류 팝업은 상태를 건드리지 않음
        val isTransientResumeMap = isLiveMapScreen && cleanLines.size <= 4 &&
            cleanLines.all { it in setOf("지도", "NAVER", "오프라인", "나침반") }
        if (isTransientResumeMap) {
            lastTransientResumeAtMs = System.currentTimeMillis()
            waitingScreenFirstSeenAtMs = 0L
            return
        }
        if (cleanJoined.contains("네트워크 연결이 불안정합니다")) return

        val isDeliveryPhotoOrSubmitScreen =
            cleanJoined.contains("배달 완료 사진") ||
                cleanJoined.contains("밀어서 배달 완료") ||
                cleanJoined.contains("음식과 주변을 함께 촬영") ||
                cleanJoined.contains("직접 전달했나요")
        if (isDeliveryPhotoOrSubmitScreen) {
            lastDeliverySubmitEvidenceAtMs = System.currentTimeMillis()
            lastDeliverySubmitPlatform = label
            waitingScreenFirstSeenAtMs = 0L
        }

        val currentOrderCode = extractOrderCode(cleanLines)
        if (currentOrderCode.isNotBlank()) lastSeenOrderCode = currentOrderCode
        val detectedStore = extractStoreName(cleanLines)
        if (detectedStore.isNotBlank()) lastSeenStoreName = detectedStore

        // 주문/배정 취소 안내 팝업은 픽업·배달완료로 오인하지 않도록 선제 차단
        val isCancelNotice = cleanJoined.contains("현재 주문이 취소되었습니다") ||
            cleanJoined.contains("주문이 취소되었습니다") ||
            cleanJoined.contains("배정이 취소되었습니다") ||
            cleanJoined.contains("배차 취소되었습니다") ||
            cleanJoined.contains("이 배정을 취소하시겠어요") ||
            cleanJoined.contains("앱에서 직접 배정 취소") ||
            cleanJoined.contains("주문을 취소했습니다")
        if (isCancelNotice) {
            cachedOfferFeeWon = 0
            cachedOfferSeenAtMs = 0L
            cachedOfferPrevOrderCode = ""
            if (currentOrderCode.isNotBlank()) {
                RiderRideStateBus.removeTrackedOrder(label, currentOrderCode)
            }
            if (currentOrderCode.isNotBlank() && currentOrderCode == cookWaitOrderCode) {
                cookWaitOrderCode = ""
                cookWaitStoreName = ""
                cookWaitEnteredAtMs = 0L
            }
            val singleOrderCanceled = cleanJoined.contains("주문을 취소했습니다") &&
                !cleanJoined.contains("남은 배달")
            if (singleOrderCanceled) {
                cookWaitOrderCode = ""
                cookWaitStoreName = ""
                cookWaitEnteredAtMs = 0L
                val activePlatform = RiderRideStateBus.getActiveOrderPlatform()
                if (activePlatform.isEmpty() || activePlatform == label) {
                    RiderRideStateBus.onAccessibilityPhaseHint(
                        hintPhase = RiderPhase.WAIT_CALL,
                        orderCompleted = false,
                        platformLabel = label,
                        fromButtonClick = false,
                        bypassClickHold = true
                    )
                    logPhaseChange(label, "주문 취소 감지 → 콜대기")
                }
            }
            return
        }

        // 수락 전 신규 콜 제안 팝업 및 '배달리스트' 대기 탭(미배정 목록)은 배차 확정 전이므로 현재 상태 유지.
        // 주의: 배민 진행 중 화면 하단 고정 안내문("배차 수락시점부터 배달 완료 시까지...")이 오탐되지 않도록
        // 반드시 단독 줄(정확 일치) 또는 짧은 수락·거절 버튼 조합만 판별한다.
        val isOfferPopup = cleanLines.any { line ->
            line in OFFER_BUTTON_EXACT_LINES ||
                line == "주문 수락" ||
                line == "추가 배달 수락" ||
                line == "추가 수락" ||
                line == "수락 후 경로 변경" ||
                line.endsWith("모두 수락") ||
                line.startsWith("배차 수락,") ||
                line.startsWith("배차수락,")
        } || (
            cleanLines.any { it == "거절" || it == "거절하기" } &&
                cleanLines.any { it.length <= 16 && (it.contains("수락") || it.contains("배정") || it.contains("추가")) }
        )
        if (isOfferPopup) {
            val (offerFee, offerOrd) = extractOfferFeeAndOrders(pkg, cleanLines)
            if (offerFee < 0) {
                cachedOfferFeeWon = 0
                cachedOfferSeenAtMs = 0L
                cachedOfferPrevOrderCode = ""
            } else if (offerFee > 0) {
                val nowMs = System.currentTimeMillis()
                if (cachedOfferFeeWon == 0 || (nowMs - cachedOfferSeenAtMs) > 25_000L) {
                    cachedOfferPrevOrderCode = lastSeenOrderCode
                }
                cachedOfferPlatform = label
                cachedOfferFeeWon = offerFee
                cachedOfferOrders = offerOrd.coerceAtLeast(1)
                cachedOfferSeenAtMs = nowMs
            }
            return
        }

        // 쿠팡 배달중 상단 미니 콜 배너("6,591원 | 2.8km 주문 2건" 등)는 활성 배달 화면을 막지 않고 금액·건수만 캐싱
        if (pkg == PKG_COUPANG) {
            val miniBannerLine = cleanLines.firstOrNull { line ->
                val l = line.trim()
                !l.contains("부스터") && !l.contains("최대") && !l.contains("미션") &&
                    !l.contains("프로모션") && !l.contains("완료") && !l.contains("원/건") &&
                    COUPANG_INLINE_OFFER_REGEX.containsMatchIn(l)
            }
            if (miniBannerLine != null) {
                val (offerFee, offerOrd) = extractOfferFeeAndOrders(pkg, listOf(miniBannerLine))
                if (offerFee > 0) {
                    val nowMs = System.currentTimeMillis()
                    if (cachedOfferFeeWon == 0 || (nowMs - cachedOfferSeenAtMs) > 25_000L) {
                        cachedOfferPrevOrderCode = lastSeenOrderCode
                    }
                    cachedOfferPlatform = label
                    cachedOfferFeeWon = offerFee
                    cachedOfferOrders = offerOrd.coerceAtLeast(1)
                    cachedOfferSeenAtMs = nowMs
                }
            }
        }

        // 수락 버튼 클릭 이벤트가 누락된 경우(슬라이드/커스텀 뷰) 새 주문 화면 진입·배달 추가 알림 시 최근 제안 금액 자동 확정
        if (cachedOfferFeeWon > 0 && cachedOfferPlatform == label) {
            val nowMs = System.currentTimeMillis()
            val ageMs = nowMs - cachedOfferSeenAtMs
            if (ageMs > 45_000L) {
                cachedOfferFeeWon = 0
                cachedOfferSeenAtMs = 0L
                cachedOfferPrevOrderCode = ""
            } else {
                val curPhaseNow = RiderRideStateBus.snapshot().phase
                val newOrderEntered = currentOrderCode.isNotBlank() &&
                    currentOrderCode != cachedOfferPrevOrderCode &&
                    currentOrderCode != lastCompletedOrderCode &&
                    !isOrderAlreadyPickedUp(label, currentOrderCode)
                val firstCallEntered = curPhaseNow == RiderPhase.WAIT_CALL &&
                    (ctas.any { it.kind == CtaKind.ARRIVE_STORE || it.kind == CtaKind.PICKUP_COMPLETE } ||
                        cleanLines.any { it in ACTIVE_ORDER_EXACT_LINES })
                val midDeliveryAddedNotice = ageMs <= 20_000L && (
                    cleanJoined.contains("주문이 추가") ||
                        cleanJoined.contains("배달이 추가") ||
                        cleanJoined.contains("배차가 추가") ||
                        cleanJoined.contains("추가 배정") ||
                        cleanJoined.contains("배정되었습니다")
                    )
                if (newOrderEntered || firstCallEntered || midDeliveryAddedNotice) {
                    val offerFee = cachedOfferFeeWon
                    val offerOrd = cachedOfferOrders
                    cachedOfferFeeWon = 0
                    cachedOfferSeenAtMs = 0L
                    cachedOfferPrevOrderCode = ""
                    RiderRideStateBus.markCallAccepted(label, offerFee, offerOrd)
                    logCallAccepted(label, offerFee, offerOrd, if (newOrderEntered) currentOrderCode else "")
                    if (isDiagModeEnabled(applicationContext)) {
                        val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                        appendDump(applicationContext, "[$ts] [OFFER_ACCEPT_AUTO][웹] $label | fee=${offerFee}원 | orders=$offerOrd | ord=$currentOrderCode\n")
                    }
                }
            }
        }

        // 수락 확정 이후 활성 주문 화면에 등장한 주문번호는 주문별 추적 맵에 즉시 등록
        if (currentOrderCode.isNotBlank()) {
            RiderRideStateBus.noteOrderSeen(label, currentOrderCode, detectedStore.ifBlank { lastSeenStoreName })
        }

        // 1) 명시적 배달/전달 완료 팝업 (사진 촬영 안내·배달 완료 사진 업로드 화면 제외 + 다건 '다음 배달 시작하기'/'배달 이어서 하기' 시 배달중 유지)
        val isPhotoGuidePopup =
            cleanJoined.contains("사진 촬영") || cleanJoined.contains("인증 사진") || cleanJoined.contains("도착하셨나요") ||
                cleanJoined.contains("배달 완료 사진") || cleanJoined.contains("밀어서 배달 완료")
        val hasCoupangDoneWithWon =
            pkg == PKG_COUPANG && cleanLines.any { it.contains("배달 완료") && WON_REGEX.containsMatchIn(it) }
        val isCoupangCompletePopup = hasCoupangDoneWithWon ||
            (cleanJoined.contains("배달 완료") && (
                cleanJoined.contains("기본 수수료") ||
                    cleanJoined.contains("추가수수료") ||
                    cleanJoined.contains("진행한 미션") ||
                    cleanJoined.contains("다음 배달 시작")
                ))
        val isBaeminCompletePopup =
            cleanLines.any { it == "배달완료" || it == "배달 완료" || it == "전달완료" || it == "전달 완료" } &&
                cleanLines.any { it == "배달료" || it.startsWith("배달료 ") }
        if (!isPhotoGuidePopup && (isCoupangCompletePopup || isBaeminCompletePopup || DELIVER_DONE_BANNERS.any { cleanJoined.contains(it) })) {
            val hasNextDelivery =
                cleanJoined.contains("다음 배달 시작") || cleanJoined.contains("다음 배달") ||
                    cleanJoined.contains("배달 이어서") ||
                    cleanJoined.contains("다음 픽업") || cleanJoined.contains("남은 배달")
            val doneLine = cleanLines.firstOrNull { it.contains("배달 완료") && it.contains("원") }.orEmpty()
            val feeLine = cleanLines.firstOrNull { WON_REGEX.containsMatchIn(it) }.orEmpty()
            val (parsedFeeWon, parsedStore) = extractCompletionFeeAndStore(pkg, cleanLines)
            val popupStore = parsedStore.ifBlank { lastSeenStoreName }
            val completionKey = when {
                doneLine.isNotBlank() -> "$label|$doneLine"
                lastSeenOrderCode.isNotBlank() -> "$label|$lastSeenOrderCode"
                isBaeminCompletePopup && feeLine.isNotBlank() -> "$label|done|$feeLine"
                else -> ""
            }
            val targetPhase = if (hasNextDelivery) RiderPhase.DELIVERING else RiderPhase.WAIT_CALL
            if (!hasNextDelivery) {
                cookWaitOrderCode = ""
                cookWaitStoreName = ""
                cookWaitEnteredAtMs = 0L
            }
            if (pkg == PKG_BAEMIN) cancelBaeminDeliverConfirmFallback()
            val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                hintPhase = targetPhase,
                orderCompleted = true,
                platformLabel = label,
                fromButtonClick = false,
                markPickedUp = hasNextDelivery,
                completionKey = completionKey,
                bypassClickHold = true,
                allowPickupPopup = false,
                orderCode = lastSeenOrderCode,
                storeName = popupStore
            )
            if (outcome.delivered) {
                if (lastSeenOrderCode.isNotBlank()) lastCompletedOrderCode = lastSeenOrderCode
                lastDeliverySubmitEvidenceAtMs = 0L
                lastMapPayDeltaWon = 0
                waitingScreenFirstSeenAtMs = 0L
                if (pkg == PKG_BAEMIN) {
                    val nowMs = System.currentTimeMillis()
                    if (parsedFeeWon in 500..200_000) {
                        lastBaeminDeliveryEventAtMs = 0L
                        recordBaeminLiveCompletion(parsedFeeWon, nowMs)
                    } else {
                        lastBaeminDeliveryEventAtMs = nowMs
                    }
                }
            }
            handleEventPopupForOutcome(
                outcome = outcome,
                platformLabel = label,
                feeWon = parsedFeeWon,
                storeName = popupStore,
                completionKey = completionKey,
                isCompletionBanner = true
            )
            if (!hasNextDelivery) lastSeenStoreName = ""
            if (outcome.changed) {
                val feeTag = if (parsedFeeWon > 0) " · ${parsedFeeWon}원" else ""
                logPhaseChange(
                    label,
                    if (hasNextDelivery) "다건 배달 완료 팝업(다음 배달 있음$feeTag) → 배달중 유지(완료+1)" else "배달 완료 팝업 감지($feeTag) → 콜대기(완료+1)"
                )
            }
            return
        }

        if (ctas.isNotEmpty()) {
            waitingScreenFirstSeenAtMs = 0L
            val primaryContainerCtas = ctas.filter { it.isPrimaryContainer }
            val bottomThreshold = (screenH * 0.45).toInt()
            val bottomCtas = ctas.filter { it.topY >= bottomThreshold || it.label.contains("밀어서") }
            val pool = when {
                primaryContainerCtas.isNotEmpty() -> primaryContainerCtas
                bottomCtas.isNotEmpty() -> bottomCtas
                else -> ctas
            }
            val primary = pool.maxWithOrNull(
                compareBy<CtaCandidate>({ it.bottomY }, { if (it.clickable) 1 else 0 })
            )
            if (primary != null) {
                when (primary.kind) {
                    CtaKind.DELIVER_COMPLETE -> {
                        val isCoupangPickupScreen = pkg == PKG_COUPANG &&
                            cleanLines.contains("픽업") &&
                            !cleanJoined.contains("고객님께 배달중") &&
                            !cleanJoined.contains("배달 완료 사진") &&
                            !cleanJoined.contains("밀어서 배달 완료")
                        if (isCoupangPickupScreen) return
                        val isDeliverySubmitScreen =
                            cleanJoined.contains("배달 완료 사진") || cleanJoined.contains("밀어서 배달 완료") ||
                                cleanJoined.contains("직접 전달했나요")
                        val curSnap = RiderRideStateBus.snapshot()
                        val wasCookWait = curSnap.phase == RiderPhase.WAIT_COOK
                        val wasHeadingToStore = curSnap.phase == RiderPhase.DELIVERING && !RiderRideStateBus.hasPickedUpCurrentOrder()
                        val individualCookSec = if (wasCookWait && cookWaitEnteredAtMs > 0L) {
                            ((System.currentTimeMillis() - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
                        } else {
                            -1L
                        }
                        val popupStore = cookWaitStoreName.ifBlank { lastSeenStoreName }
                        val prevCookOrd = cookWaitOrderCode
                        cookWaitOrderCode = ""
                        cookWaitStoreName = ""
                        cookWaitEnteredAtMs = 0L
                        val alreadyPickedUp = isOrderAlreadyPickedUp(label, currentOrderCode)
                        val orderChanged =
                            currentOrderCode.isNotBlank() && lastClickOrderCode.isNotBlank() && currentOrderCode != lastClickOrderCode
                        val pickedOrderCode = prevCookOrd.ifBlank { currentOrderCode }
                        val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                            hintPhase = RiderPhase.DELIVERING,
                            orderCompleted = false,
                            platformLabel = label,
                            fromButtonClick = false,
                            markPickedUp = true,
                            bypassClickHold = wasCookWait || orderChanged,
                            allowPickupPopup = !isDeliverySubmitScreen && !alreadyPickedUp && (wasCookWait || wasHeadingToStore),
                            orderCode = pickedOrderCode,
                            storeName = popupStore
                        )
                        if (outcome.pickedUp) {
                            markOrderPickedUp(label, pickedOrderCode)
                        }
                        if (!isDeliverySubmitScreen) {
                            markOrderPickedUp(label, currentOrderCode)
                            handleEventPopupForOutcome(outcome, label, storeName = popupStore, cookWaitOverrideSec = individualCookSec)
                        }
                        if (outcome.changed) {
                            logPhaseChange(label, "하단버튼[${primary.label}] 감지 → 배달중")
                        }
                    }
                    CtaKind.PICKUP_COMPLETE -> {
                        val nowMs = System.currentTimeMillis()
                        val prevPhase = RiderRideStateBus.snapshot().phase
                        if (prevPhase == RiderPhase.WAIT_COOK &&
                            currentOrderCode.isNotBlank() &&
                            cookWaitOrderCode.isNotBlank() &&
                            currentOrderCode != cookWaitOrderCode
                        ) {
                            val waitedSec = if (cookWaitEnteredAtMs > 0L) {
                                ((nowMs - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
                            } else {
                                RiderRideStateBus.snapshot().phaseElapsedSec
                            }
                            markOrderPickedUp(label, cookWaitOrderCode)
                            val prevPickupStore = cookWaitStoreName.ifBlank { lastSeenStoreName }
                            val pickupLeg = RiderRideStateBus.recordDirectPickupMilestone(
                                platformLabel = label,
                                cookWaitSec = waitedSec,
                                orderCode = cookWaitOrderCode,
                                storeName = prevPickupStore
                            )
                            triggerPickupPopupDirect(
                                platformLabel = label,
                                cookWaitSec = waitedSec,
                                storeName = prevPickupStore,
                                legDistanceKm = pickupLeg.legKm,
                                legLabel = pickupLeg.legLabel,
                                batchTotalKm = pickupLeg.totalKm,
                                legDurationSec = pickupLeg.legDurationSec,
                                batchDurationSec = pickupLeg.totalDurationSec,
                                orderCode = pickupLeg.orderCode,
                                orderDistanceKm = pickupLeg.orderDistanceKm,
                                orderDurationSec = pickupLeg.orderDurationSec
                            )
                            cookWaitOrderCode = currentOrderCode
                            cookWaitStoreName = detectedStore
                            cookWaitEnteredAtMs = nowMs
                        } else if (currentOrderCode.isNotBlank() && cookWaitOrderCode != currentOrderCode) {
                            cookWaitOrderCode = currentOrderCode
                            cookWaitStoreName = detectedStore.ifBlank { lastSeenStoreName }
                            if (cookWaitEnteredAtMs == 0L || prevPhase != RiderPhase.WAIT_COOK) {
                                cookWaitEnteredAtMs = nowMs
                            }
                        } else if (prevPhase != RiderPhase.WAIT_COOK) {
                            cookWaitStoreName = detectedStore.ifBlank { lastSeenStoreName }
                            cookWaitEnteredAtMs = nowMs
                        }
                        if (RiderRideStateBus.onAccessibilityPhaseHint(RiderPhase.WAIT_COOK, false, label, false)) {
                            logPhaseChange(label, "하단버튼[${primary.label}] 감지 → 조리대기")
                        }
                        lastDeliverySubmitEvidenceAtMs = 0L
                        lastMapPayDeltaWon = 0
                    }
                    CtaKind.ARRIVE_STORE -> {
                        val curPhase = RiderRideStateBus.snapshot().phase
                        if (curPhase == RiderPhase.WAIT_CALL) {
                            val orderChanged =
                                currentOrderCode.isNotBlank() && lastClickOrderCode.isNotBlank() && currentOrderCode != lastClickOrderCode
                            if (RiderRideStateBus.onAccessibilityPhaseHint(
                                    hintPhase = RiderPhase.DELIVERING,
                                    orderCompleted = false,
                                    platformLabel = label,
                                    fromButtonClick = false,
                                    markPickedUp = false,
                                    bypassClickHold = orderChanged
                                )
                            ) {
                                logPhaseChange(label, "매장 이동 감지[${primary.label}] → 배달중(픽업이동)")
                            }
                        } else if (curPhase == RiderPhase.DELIVERING) {
                            if (!isOrderAlreadyPickedUp(label, currentOrderCode)) {
                                RiderRideStateBus.markHeadingToStore(label)
                            }
                        } else if (curPhase == RiderPhase.WAIT_COOK) {
                            val sameOrder =
                                currentOrderCode.isNotBlank() && cookWaitOrderCode.isNotBlank() && currentOrderCode == cookWaitOrderCode
                            val orderChanged =
                                currentOrderCode.isNotBlank() && cookWaitOrderCode.isNotBlank() && currentOrderCode != cookWaitOrderCode
                            if (!sameOrder && (orderChanged || RiderRideStateBus.snapshot().phaseElapsedSec >= 8L)) {
                                val prevStore = cookWaitStoreName
                                val prevCookOrd = cookWaitOrderCode
                                val individualCookSec = if (cookWaitEnteredAtMs > 0L) {
                                    ((System.currentTimeMillis() - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
                                } else {
                                    -1L
                                }
                                val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                                    hintPhase = RiderPhase.DELIVERING,
                                    orderCompleted = false,
                                    platformLabel = label,
                                    fromButtonClick = false,
                                    markPickedUp = true,
                                    bypassClickHold = orderChanged,
                                    orderCode = prevCookOrd,
                                    storeName = prevStore
                                )
                                if (outcome.pickedUp) markOrderPickedUp(label, prevCookOrd)
                                handleEventPopupForOutcome(outcome, label, storeName = prevStore, cookWaitOverrideSec = individualCookSec)
                                if (outcome.changed) {
                                    cookWaitOrderCode = ""
                                    cookWaitStoreName = ""
                                    cookWaitEnteredAtMs = 0L
                                    logPhaseChange(label, "다음 매장 이동 감지[${primary.label}] → 배달중(이전 매장 픽업완료)")
                                }
                            }
                        }
                    }
                }
                return
            }
        }

        // 2-b) 슬라이드·QR 픽업 직후 '전달지로 이동해주세요' / '고객님께 배달중' 상태 헤더가 뜨는 경우 → 즉시 배달중(DELIVERING)
        if (DELIVERING_STATUS_MARKERS.any { cleanJoined.contains(it) }) {
            waitingScreenFirstSeenAtMs = 0L
            val curSnap = RiderRideStateBus.snapshot()
            val wasCookWait = curSnap.phase == RiderPhase.WAIT_COOK
            val wasHeadingToStore = curSnap.phase == RiderPhase.DELIVERING && !RiderRideStateBus.hasPickedUpCurrentOrder()
            val alreadyPickedUp = isOrderAlreadyPickedUp(label, currentOrderCode)
            val individualCookSec = if (wasCookWait && cookWaitEnteredAtMs > 0L) {
                ((System.currentTimeMillis() - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
            } else {
                -1L
            }
            val orderChanged =
                currentOrderCode.isNotBlank() && cookWaitOrderCode.isNotBlank() && currentOrderCode != cookWaitOrderCode
            val popupStore = cookWaitStoreName.ifBlank { lastSeenStoreName }
            val prevCookOrd = cookWaitOrderCode
            val pickedOrderCode = prevCookOrd.ifBlank { currentOrderCode }
            val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                hintPhase = RiderPhase.DELIVERING,
                orderCompleted = false,
                platformLabel = label,
                fromButtonClick = false,
                markPickedUp = true,
                bypassClickHold = wasCookWait || orderChanged,
                allowPickupPopup = !alreadyPickedUp && (wasCookWait || wasHeadingToStore),
                orderCode = pickedOrderCode,
                storeName = popupStore
            )
            if (outcome.pickedUp) {
                markOrderPickedUp(label, pickedOrderCode)
            }
            markOrderPickedUp(label, currentOrderCode)
            handleEventPopupForOutcome(outcome, label, storeName = popupStore, cookWaitOverrideSec = individualCookSec)
            if (outcome.changed) {
                cookWaitOrderCode = ""
                cookWaitStoreName = ""
                cookWaitEnteredAtMs = 0L
                logPhaseChange(label, "배달중 상태 헤더 감지 → 배달중")
            }
            return
        }

        // 2-b-2) 조리대기 상태 배지/문구 + 쿠팡 접힌 매장 픽업 시트 감지
        val isCoupangAtStorePickupSheet = pkg == PKG_COUPANG &&
            cleanLines.contains("픽업") &&
            !cleanJoined.contains("매장 도착") &&
            !cleanJoined.contains("매장에 도착") &&
            !cleanJoined.contains("고객님께 배달중") &&
            (cleanLines.any { it.startsWith("x ") && it.endsWith("개") } ||
                cleanLines.contains("주문금액") ||
                cleanLines.contains("배정 취소하기"))
        if (COOK_WAIT_STATUS_MARKERS.any { cleanJoined.contains(it) } || isCoupangAtStorePickupSheet) {
            waitingScreenFirstSeenAtMs = 0L
            lastDeliverySubmitEvidenceAtMs = 0L
            lastMapPayDeltaWon = 0
            val nowMs = System.currentTimeMillis()
            val prevPhase = RiderRideStateBus.snapshot().phase
            if (prevPhase == RiderPhase.WAIT_COOK &&
                currentOrderCode.isNotBlank() &&
                cookWaitOrderCode.isNotBlank() &&
                currentOrderCode != cookWaitOrderCode
            ) {
                val waitedSec = if (cookWaitEnteredAtMs > 0L) {
                    ((nowMs - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
                } else {
                    RiderRideStateBus.snapshot().phaseElapsedSec
                }
                markOrderPickedUp(label, cookWaitOrderCode)
                val prevPickupStore = cookWaitStoreName.ifBlank { lastSeenStoreName }
                val pickupLeg = RiderRideStateBus.recordDirectPickupMilestone(
                    platformLabel = label,
                    cookWaitSec = waitedSec,
                    orderCode = cookWaitOrderCode,
                    storeName = prevPickupStore
                )
                triggerPickupPopupDirect(
                    platformLabel = label,
                    cookWaitSec = waitedSec,
                    storeName = prevPickupStore,
                    legDistanceKm = pickupLeg.legKm,
                    legLabel = pickupLeg.legLabel,
                    batchTotalKm = pickupLeg.totalKm,
                    legDurationSec = pickupLeg.legDurationSec,
                    batchDurationSec = pickupLeg.totalDurationSec,
                    orderCode = pickupLeg.orderCode,
                    orderDistanceKm = pickupLeg.orderDistanceKm,
                    orderDurationSec = pickupLeg.orderDurationSec
                )
                cookWaitOrderCode = currentOrderCode
                cookWaitStoreName = detectedStore
                cookWaitEnteredAtMs = nowMs
            } else if (currentOrderCode.isNotBlank() && cookWaitOrderCode != currentOrderCode) {
                cookWaitOrderCode = currentOrderCode
                cookWaitStoreName = detectedStore.ifBlank { lastSeenStoreName }
                if (cookWaitEnteredAtMs == 0L || prevPhase != RiderPhase.WAIT_COOK) {
                    cookWaitEnteredAtMs = nowMs
                }
            } else if (prevPhase != RiderPhase.WAIT_COOK) {
                cookWaitStoreName = detectedStore.ifBlank { lastSeenStoreName }
                cookWaitEnteredAtMs = nowMs
            }
            if (RiderRideStateBus.onAccessibilityPhaseHint(RiderPhase.WAIT_COOK, false, label, false)) {
                logPhaseChange(label, if (isCoupangAtStorePickupSheet) "쿠팡 매장 픽업 화면 감지 → 조리대기" else "조리대기 상태 문구 감지 → 조리대기")
            }
            return
        }

        // 2-c) 2콜 이상 묶음배달에서 다음 매장 이동 중 하단 시트가 접힌 상태
        if (RiderRideStateBus.snapshot().phase == RiderPhase.WAIT_COOK) {
            val orderChanged =
                currentOrderCode.isNotBlank() && cookWaitOrderCode.isNotBlank() && currentOrderCode != cookWaitOrderCode
            val isCollapsedHeadingToStore =
                cleanLines.contains("픽업지로 이동해주세요") ||
                    (cleanLines.contains("픽업") && cleanLines.contains("주문 번호") &&
                        !cleanJoined.contains("픽업 완료") && !cleanJoined.contains("주문금액")) ||
                    (pkg == PKG_BAEMIN && orderChanged && (cleanLines.contains("주문정보") || cleanLines.contains("가게명")))
            if (isCollapsedHeadingToStore) {
                val sameOrder =
                    currentOrderCode.isNotBlank() && cookWaitOrderCode.isNotBlank() && currentOrderCode == cookWaitOrderCode
                if (!sameOrder && (orderChanged || RiderRideStateBus.snapshot().phaseElapsedSec >= 8L)) {
                    val prevStore = cookWaitStoreName
                    val prevCookOrd = cookWaitOrderCode
                    val individualCookSec = if (cookWaitEnteredAtMs > 0L) {
                        ((System.currentTimeMillis() - cookWaitEnteredAtMs) / 1000L).coerceAtLeast(0L)
                    } else {
                        -1L
                    }
                    val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                        hintPhase = RiderPhase.DELIVERING,
                        orderCompleted = false,
                        platformLabel = label,
                        fromButtonClick = false,
                        markPickedUp = true,
                        bypassClickHold = orderChanged,
                        orderCode = prevCookOrd,
                        storeName = prevStore
                    )
                    if (outcome.pickedUp) markOrderPickedUp(label, prevCookOrd)
                    handleEventPopupForOutcome(outcome, label, storeName = prevStore, cookWaitOverrideSec = individualCookSec)
                    if (outcome.changed) {
                        cookWaitOrderCode = ""
                        cookWaitStoreName = ""
                        cookWaitEnteredAtMs = 0L
                        logPhaseChange(label, "다음 매장 이동 감지(시트접힘) → 배달중(이전 매장 픽업완료)")
                    }
                }
                return
            }
        }

        val hasActiveOrderInfo = cleanLines.any { it in ACTIVE_ORDER_EXACT_LINES }
        if (hasActiveOrderInfo) {
            waitingScreenFirstSeenAtMs = 0L
            val curPhase = RiderRideStateBus.snapshot().phase
            if (curPhase == RiderPhase.WAIT_CALL) {
                if (RiderRideStateBus.onAccessibilityPhaseHint(RiderPhase.DELIVERING, false, label, false, false)) {
                    logPhaseChange(label, "콜 수락·매장 이동 감지 → 배달중(픽업이동)")
                }
            } else if (curPhase == RiderPhase.DELIVERING) {
                val isCollapsedPickupMove = cleanLines.contains("픽업지로 이동해주세요") ||
                    (pkg == PKG_COUPANG && cleanLines.contains("픽업") && cleanLines.contains("주문 번호") &&
                        !cleanLines.contains("주문금액") && !cleanJoined.contains("고객님께 배달중"))
                if (isCollapsedPickupMove && !isOrderAlreadyPickedUp(label, currentOrderCode)) {
                    RiderRideStateBus.markHeadingToStore(label)
                }
            }
            return
        }

        // 주의: 쿠팡 앱 복귀 시 잠깐 뜨는 '지도/NAVER/오프라인' 스켈레톤 및 직후 기본 대기 지도는 실제 완료가 아니므로
        // 연속 유지시간(8초) + 실제 촬영/제출 또는 지도 수입 증가 근거가 있을 때만 완료 처리한다.
        val isWaitingScreen = WAITING_SCREEN_MARKERS.any { cleanJoined.contains(it) }
        if (isWaitingScreen) {
            // 배민·쿠팡 동시 사용 시 진행 중인 타 앱이 있으면 대기 중인 다른 앱 화면을 잠시 봐도 운행 상태를 리셋하지 않음
            val activePlatform = RiderRideStateBus.getActiveOrderPlatform()
            if (activePlatform.isNotEmpty() && activePlatform != label) {
                return
            }
            val curPhase = RiderRideStateBus.snapshot().phase
            if (curPhase == RiderPhase.WAIT_CALL) {
                waitingScreenFirstSeenAtMs = 0L
                RiderRideStateBus.clearStaleUnstartedBatch()
                return
            }
            val nowMs = System.currentTimeMillis()
            val hasSubmitEvidence =
                lastDeliverySubmitPlatform == label && (nowMs - lastDeliverySubmitEvidenceAtMs) <= 120_000L
            val mapFeeDelta =
                if (lastMapPayDeltaPlatform == label && (nowMs - lastMapPayDeltaAtMs) <= 15_000L) lastMapPayDeltaWon else 0
            val hasRealCompletionEvidence = hasSubmitEvidence || mapFeeDelta > 0

            if (!hasRealCompletionEvidence && (nowMs - lastTransientResumeAtMs) < 4_500L) {
                waitingScreenFirstSeenAtMs = 0L
                return
            }
            if (waitingScreenPlatform != label || waitingScreenFirstSeenAtMs == 0L) {
                waitingScreenPlatform = label
                waitingScreenFirstSeenAtMs = nowMs
            }
            val requiredHoldMs = when {
                mapFeeDelta > 0 -> 0L
                hasSubmitEvidence -> 1_500L
                else -> 8_000L
            }
            if (nowMs - waitingScreenFirstSeenAtMs < requiredHoldMs) {
                return
            }
            waitingScreenFirstSeenAtMs = 0L
            cookWaitOrderCode = ""
            cookWaitStoreName = ""
            cookWaitEnteredAtMs = 0L
            val wasDeliveringPickedUp =
                curPhase == RiderPhase.DELIVERING && RiderRideStateBus.hasPickedUpCurrentOrder()
            val shouldCountDelivered = wasDeliveringPickedUp && hasRealCompletionEvidence
            val fallbackKey = if (shouldCountDelivered && lastSeenOrderCode.isNotBlank() && lastSeenOrderCode != lastCompletedOrderCode) {
                "$label|ord|$lastSeenOrderCode"
            } else {
                ""
            }
            if (pkg == PKG_BAEMIN) cancelBaeminDeliverConfirmFallback()
            val outcome = RiderRideStateBus.onAccessibilityPhaseHintDetailed(
                hintPhase = RiderPhase.WAIT_CALL,
                orderCompleted = shouldCountDelivered,
                platformLabel = label,
                fromButtonClick = false,
                completionKey = fallbackKey,
                orderCode = if (shouldCountDelivered) lastSeenOrderCode else "",
                storeName = lastSeenStoreName
            )
            if (outcome.delivered) {
                if (lastSeenOrderCode.isNotBlank()) lastCompletedOrderCode = lastSeenOrderCode
                if (pkg == PKG_BAEMIN) lastBaeminDeliveryEventAtMs = nowMs
                lastDeliverySubmitEvidenceAtMs = 0L
                lastMapPayDeltaWon = 0
            }
            handleEventPopupForOutcome(
                outcome = outcome,
                platformLabel = label,
                feeWon = if (shouldCountDelivered) mapFeeDelta else 0,
                storeName = lastSeenStoreName,
                completionKey = fallbackKey,
                feeFromMapDelta = shouldCountDelivered && mapFeeDelta > 0
            )
            if (outcome.changed) {
                lastSeenStoreName = ""
                logPhaseChange(label, if (shouldCountDelivered) "대기 복귀 감지(완료+1) → 콜대기" else "대기 화면 감지 → 콜대기")
            }
        }
    }

    private fun extractStoreName(cleanLines: List<String>): String {
        val storeIdx = cleanLines.indexOf("가게명")
        if (storeIdx >= 0) {
            val s = cleanLines.getOrNull(storeIdx + 1)?.trim().orEmpty()
            if (s.length in 2..30 && !WON_REGEX.containsMatchIn(s) && !s.startsWith("문 앞")) return s
        }
        val pickupIdx = cleanLines.indexOf("픽업지")
        if (pickupIdx >= 0) {
            val s = cleanLines.getOrNull(pickupIdx + 1)?.trim().orEmpty()
            if (s.length in 2..30 && !WON_REGEX.containsMatchIn(s) && !s.contains("이동")) return s
        }
        val orderListIdx = cleanLines.indexOf("주문 내역")
        if (orderListIdx >= 0) {
            val s = cleanLines.getOrNull(orderListIdx + 1)?.trim().orEmpty()
            if (s.length in 2..32 && !WON_REGEX.containsMatchIn(s) && !s.startsWith("x ")) return s
        }
        val cpPickupIdx = cleanLines.indexOf("픽업")
        if (cpPickupIdx >= 0) {
            val skipTokens = setOf(
                "배달목록", "신규 주문", "복사", "지도", "NAVER",
                "주문 번호", "주문번호", "매장찾기 팁", "매장 픽업",
                "문제 해결", "배정 취소하기", "도착시간 임박 주문으로 순서변경불가"
            )
            for (i in (cpPickupIdx + 1)..minOf(cleanLines.lastIndex, cpPickupIdx + 6)) {
                val cand = cleanLines[i].trim()
                if (cand.length !in 2..32) continue
                if (cand in skipTokens) continue
                if (ORDER_CODE_REGEX.matches(cand) && cand.any { it.isDigit() }) continue
                if (WON_REGEX.containsMatchIn(cand) || cand.startsWith("경기") || cand.startsWith("서울") || cand.startsWith("인천")) continue
                return cand
            }
        }
        return ""
    }

    private fun extractCompletionFeeAndStore(pkg: String, cleanLines: List<String>): Pair<Int, String> {
        var store = ""
        val coupangDone = cleanLines.firstOrNull { it.contains("배달 완료") && WON_REGEX.containsMatchIn(it) }
        if (coupangDone != null) {
            val fee = WON_REGEX.find(coupangDone)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: 0
            val idx = coupangDone.indexOf("배달 완료")
            if (idx > 1) {
                val cand = coupangDone.substring(0, idx).trim()
                if (cand.length in 2..32) store = cand
            }
            if (fee in 500..200_000) return fee to store
        }
        val feeLabelIdx = cleanLines.indexOfFirst {
            it == "배달료" || it == "총 배달료" || it == "배달 수수료" ||
                it.startsWith("배달료 ") || it.startsWith("총 배달료") || it == "합계"
        }
        if (feeLabelIdx >= 0) {
            for (i in feeLabelIdx..minOf(cleanLines.lastIndex, feeLabelIdx + 2)) {
                val m = WON_REGEX.find(cleanLines[i]) ?: continue
                val fee = m.groupValues[1].replace(",", "").toIntOrNull() ?: 0
                if (fee in 500..200_000) return fee to store
            }
        }
        if (pkg == PKG_COUPANG) {
            val detailLine = cleanLines.firstOrNull { it.contains("기본 수수료") && WON_REGEX.containsMatchIn(it) }
            if (detailLine != null) {
                val sum = WON_REGEX.findAll(detailLine)
                    .mapNotNull { it.groupValues[1].replace(",", "").toIntOrNull() }
                    .filter { it in 10..150_000 }
                    .sum()
                if (sum in 500..200_000) return sum to store
            }
        }
        for (i in cleanLines.indices) {
            val line = cleanLines[i]
            val prev = cleanLines.getOrNull(i - 1).orEmpty()
            if (line.contains("메뉴금액") || line.contains("주문금액") || line.contains("결제") ||
                prev.contains("메뉴금액") || prev.contains("주문금액") || line.contains("미션")
            ) continue
            val fee = WON_REGEX.find(line)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: 0
            if (fee in 1_000..100_000) return fee to store
        }
        return 0 to store
    }

    private fun markOrderPickedUp(platformLabel: String, orderCode: String) {
        if (orderCode.isBlank()) return
        val key = "$platformLabel|$orderCode"
        if (pickedUpOrderKeys.size >= 40) {
            val it = pickedUpOrderKeys.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
        pickedUpOrderKeys.add(key)
    }

    private fun isOrderAlreadyPickedUp(platformLabel: String, orderCode: String): Boolean {
        return orderCode.isNotBlank() && "$platformLabel|$orderCode" in pickedUpOrderKeys
    }

    private fun triggerPickupPopupDirect(
        platformLabel: String,
        cookWaitSec: Long,
        storeName: String,
        legDistanceKm: Double = -1.0,
        legLabel: String = "",
        batchTotalKm: Double = -1.0,
        legDurationSec: Long = -1L,
        batchDurationSec: Long = -1L,
        orderCode: String = "",
        orderDistanceKm: Double = -1.0,
        orderDurationSec: Long = -1L
    ) {
        if (cookWaitSec > 0L) {
            RiderRideStateBus.recordPickupCookWaitForCycle(cookWaitSec)
        }
        val shown = DeliveryEventPopup.showPickupComplete(
            context = this,
            platformLabel = platformLabel,
            cookWaitSec = cookWaitSec,
            storeName = storeName,
            durationMs = -1L,
            legDistanceKm = legDistanceKm,
            legLabel = legLabel,
            batchTotalKm = batchTotalKm,
            legDurationSec = legDurationSec,
            batchDurationSec = batchDurationSec,
            orderCode = orderCode,
            orderDistanceKm = orderDistanceKm,
            orderDurationSec = orderDurationSec
        )
        val pickDistKm = if (legDistanceKm >= 0.0) legDistanceKm else orderDistanceKm.coerceAtLeast(0.0)
        val pickDurSec = if (legDurationSec > 0L) legDurationSec else orderDurationSec.coerceAtLeast(0L)
        logPickupCompleted(
            platformLabel = platformLabel,
            cookWaitSec = cookWaitSec.coerceAtLeast(0L),
            storeName = storeName,
            distKm = pickDistKm,
            durSec = pickDurSec,
            orderCode = orderCode
        )
        if (isDiagModeEnabled(applicationContext)) {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
            val distTag = buildString {
                if (legDistanceKm >= 0.0 || legDurationSec > 0L) {
                    append(" | leg=${legLabel.ifBlank { "콜→픽업" }}:${String.format(Locale.US, "%.2f", legDistanceKm.coerceAtLeast(0.0))}km/${legDurationSec}s")
                }
                if (orderCode.isNotBlank() && orderDistanceKm >= 0.0) {
                    append(" | ord=#$orderCode:${String.format(Locale.US, "%.2f", orderDistanceKm)}km/${orderDurationSec}s")
                }
            }
            appendDump(applicationContext, "[$ts] [POPUP][웹] PICKUP $platformLabel | cook=${cookWaitSec}s$distTag | store=$storeName | shown=$shown (${DeliveryEventPopup.lastShowDetail})\n")
        }
    }

    private fun recordDeliveryForMapBaseline(
        platformLabel: String,
        feeWon: Int,
        isUpgrade: Boolean,
        feeFromMapDelta: Boolean
    ) {
        if (feeFromMapDelta) return
        val addFee = feeWon.coerceAtLeast(0)
        when (platformLabel) {
            "쿠팡" -> {
                if (isUpgrade) {
                    if (addFee > 0) {
                        coupangKnownFeeSumSinceMap += addFee
                        coupangUnpricedSinceMap = (coupangUnpricedSinceMap - 1).coerceAtLeast(0)
                    }
                } else {
                    if (addFee > 0) {
                        coupangKnownFeeSumSinceMap += addFee
                    } else {
                        coupangUnpricedSinceMap += 1
                    }
                }
            }
            "배민" -> {
                if (isUpgrade) {
                    if (addFee > 0) {
                        baeminKnownFeeSumSinceMap += addFee
                        baeminUnpricedSinceMap = (baeminUnpricedSinceMap - 1).coerceAtLeast(0)
                    }
                } else {
                    if (addFee > 0) {
                        baeminKnownFeeSumSinceMap += addFee
                    } else {
                        baeminUnpricedSinceMap += 1
                    }
                }
            }
        }
    }

    private fun handleEventPopupForOutcome(
        outcome: RiderPhaseOutcome,
        platformLabel: String,
        feeWon: Int = 0,
        storeName: String = "",
        completionKey: String = "",
        isCompletionBanner: Boolean = false,
        cookWaitOverrideSec: Long = -1L,
        feeFromMapDelta: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        if (outcome.delivered) {
            recordDeliveryForMapBaseline(platformLabel, feeWon, isUpgrade = false, feeFromMapDelta = feeFromMapDelta)
            lastDeliveryPopupAtMs = now
            lastDeliveryPopupHadFee = feeWon > 0
            lastDeliveryPopupPlatform = platformLabel
            lastDeliveryPopupOrders = outcome.completedOrders
            lastDeliveryPopupStore = storeName
            lastDeliveryPopupFeeSig = if (feeWon > 0) "$platformLabel|$completionKey|$feeWon" else ""
            lastDeliveryPopupBatchDistKm = outcome.batchDistanceKm
            lastDeliveryPopupBatchOrders = outcome.batchOrders
            lastDeliveryPopupLegDistKm = outcome.legDistanceKm
            lastDeliveryPopupLegLabel = outcome.legLabel
            lastDeliveryPopupIsFinal = outcome.isBatchFinal
            lastDeliveryPopupLegDurSec = outcome.legDurationSec
            lastDeliveryPopupBatchDurSec = outcome.batchDurationSec
            lastDeliveryPopupOrderCode = outcome.orderCode
            lastDeliveryPopupOrderDistKm = outcome.orderDistanceKm
            lastDeliveryPopupOrderDurSec = outcome.orderDurationSec
            lastDeliveryPopupCycleCompleted = outcome.cycleCompleted
            lastDeliveryPopupCycleSeq = outcome.cycleSeq
            lastDeliveryPopupCycleOrders = outcome.cycleOrders
            lastDeliveryPopupCycleRemaining = outcome.cycleRemaining
            lastDeliveryPopupCycleDistKm = outcome.cycleDistanceKm
            lastDeliveryPopupCycleDurSec = outcome.cycleDurationSec
            lastDeliveryPopupCycleCookWaitSec = outcome.cycleCookWaitSec
            lastDeliveryPopupCycleNextAnchored = outcome.cycleNextAnchored
            val feeStatus = if (feeWon > 0) {
                RiderRideStateBus.recordDeliveryFeeForCycle(feeWon, outcome.cycleCompleted, outcome.cycleSeq).also {
                    RiderRideService.refreshSummaryIfRunning(applicationContext, fetchServer = false)
                }
            } else {
                RiderRideStateBus.getCycleFeeStatus(outcome.cycleCompleted, outcome.cycleSeq)
            }
            lastDeliveryPopupCycleFeeWon = feeStatus.actualFeeWon
            lastDeliveryPopupCycleExpectedFeeWon = feeStatus.expectedFeeWon
            val shown = DeliveryEventPopup.showDeliveryComplete(
                context = this,
                platformLabel = platformLabel,
                feeWon = feeWon,
                completedOrders = outcome.completedOrders,
                storeName = storeName,
                durationMs = -1L,
                batchDistanceKm = outcome.batchDistanceKm,
                batchOrders = outcome.batchOrders,
                legDistanceKm = outcome.legDistanceKm,
                legLabel = outcome.legLabel,
                isBatchFinal = outcome.isBatchFinal,
                legDurationSec = outcome.legDurationSec,
                batchDurationSec = outcome.batchDurationSec,
                orderCode = outcome.orderCode,
                orderDistanceKm = outcome.orderDistanceKm,
                orderDurationSec = outcome.orderDurationSec,
                cycleCompleted = outcome.cycleCompleted,
                cycleSeq = outcome.cycleSeq,
                cycleOrders = outcome.cycleOrders,
                cycleRemaining = outcome.cycleRemaining,
                cycleDistanceKm = outcome.cycleDistanceKm,
                cycleDurationSec = outcome.cycleDurationSec,
                cycleCookWaitSec = outcome.cycleCookWaitSec,
                cycleNextAnchored = outcome.cycleNextAnchored,
                cycleFeeWon = feeStatus.actualFeeWon,
                cycleExpectedFeeWon = if (feeStatus.isMismatch) feeStatus.expectedFeeWon else 0,
                playMismatchSiren = feeStatus.shouldPlaySiren
            )
            if (feeStatus.shouldPlaySiren) {
                logCycleFeeMismatch(platformLabel, outcome.cycleSeq, outcome.cycleOrders, feeStatus.expectedFeeWon, feeStatus.actualFeeWon)
            }
            val todayIso = LocalDate.now().toString()
            val sessionTag = RiderRideStateBus.snapshot().startedAtText.ifBlank { outcome.cycleStartClock.ifBlank { "s" } }
            val deliverDistKm = if (outcome.orderCode.isNotBlank() && outcome.orderDistanceKm >= 0.0) {
                outcome.orderDistanceKm
            } else {
                outcome.legDistanceKm.coerceAtLeast(0.0)
            }
            val deliverDurSec = if (outcome.orderCode.isNotBlank() && outcome.orderDurationSec > 0L) {
                outcome.orderDurationSec
            } else {
                outcome.legDurationSec.coerceAtLeast(0L)
            }
            val deliverKey = "deliver|$todayIso|$platformLabel|${outcome.orderCode.ifBlank { "${sessionTag}_ord${outcome.completedOrders}" }}"
            lastDeliveryPopupDeliverEventKey = deliverKey
            lastDeliveryPopupDeliverDistKm = deliverDistKm
            lastDeliveryPopupDeliverDurSec = deliverDurSec
            lastDeliveryPopupCycleStartClock = outcome.cycleStartClock
            logDeliveryCompleted(
                platformLabel = platformLabel,
                feeWon = feeWon,
                storeName = storeName,
                distKm = deliverDistKm,
                durSec = deliverDurSec,
                orderCode = outcome.orderCode,
                eventKey = deliverKey
            )
            if (outcome.cycleCompleted && outcome.cycleOrders > 0) {
                val cycKey = "cycle|$todayIso|$sessionTag|${outcome.cycleSeq}"
                lastDeliveryPopupCycleEventKey = cycKey
                logCycleCompleted(
                    platformLabel = platformLabel,
                    cycleSeq = outcome.cycleSeq,
                    cycleOrders = outcome.cycleOrders,
                    cycleDistanceKm = outcome.cycleDistanceKm,
                    cycleDurationSec = outcome.cycleDurationSec,
                    cycleCookWaitSec = outcome.cycleCookWaitSec,
                    startClock = outcome.cycleStartClock,
                    nextAnchored = outcome.cycleNextAnchored,
                    cycleFeeWon = feeStatus.actualFeeWon,
                    expectedFeeWon = feeStatus.expectedFeeWon,
                    eventKey = cycKey
                )
            } else {
                lastDeliveryPopupCycleEventKey = ""
            }
            if (isDiagModeEnabled(applicationContext)) {
                val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                val distTag = buildString {
                    if (outcome.legDistanceKm >= 0.0 || outcome.legDurationSec > 0L) {
                        append(" | leg=${outcome.legLabel.ifBlank { "픽업→배달" }}:${String.format(Locale.US, "%.2f", outcome.legDistanceKm.coerceAtLeast(0.0))}km/${outcome.legDurationSec}s")
                    }
                    if (outcome.orderCode.isNotBlank() && outcome.orderDistanceKm >= 0.0) {
                        append(" | ord=#${outcome.orderCode}:${String.format(Locale.US, "%.2f", outcome.orderDistanceKm)}km/${outcome.orderDurationSec}s")
                    } else if (outcome.batchDistanceKm >= 0.0) {
                        append(" | tot=${String.format(Locale.US, "%.2f", outcome.batchDistanceKm)}km/${outcome.batchDurationSec}s(${outcome.batchOrders}건,final=${outcome.isBatchFinal})")
                    }
                    if (outcome.cycleCompleted && outcome.cycleOrders > 0) {
                        append(" | cyc=#${outcome.cycleSeq}(${outcome.cycleOrders}건,${String.format(Locale.US, "%.2f", outcome.cycleDistanceKm.coerceAtLeast(0.0))}km/${outcome.cycleDurationSec}s,cook=${outcome.cycleCookWaitSec}s,next=${outcome.cycleNextAnchored})")
                    } else if (outcome.cycleOrders > 0 && outcome.cycleRemaining > 0) {
                        append(" | cyc=prog(${outcome.cycleOrders}/${outcome.cycleOrders + outcome.cycleRemaining},${String.format(Locale.US, "%.2f", outcome.cycleDistanceKm.coerceAtLeast(0.0))}km/${outcome.cycleDurationSec}s,cook=${outcome.cycleCookWaitSec}s)")
                    }
                }
                appendDump(applicationContext, "[$ts] [POPUP][웹] DELIVER $platformLabel | fee=${feeWon}원 | orders=${outcome.completedOrders}$distTag | store=$storeName | shown=$shown (${DeliveryEventPopup.lastShowDetail})\n")
            }
            return
        }
        if (isCompletionBanner && feeWon > 0 && RiderRideStateBus.isRunning) {
            val feeSig = "$platformLabel|$completionKey|$feeWon"
            val canUpgrade = !lastDeliveryPopupHadFee &&
                lastDeliveryPopupPlatform == platformLabel &&
                (now - lastDeliveryPopupAtMs) <= 20_000L &&
                feeSig != lastDeliveryPopupFeeSig
            if (canUpgrade) {
                lastDeliveryPopupHadFee = true
                lastDeliveryPopupFeeSig = feeSig
                recordDeliveryForMapBaseline(platformLabel, feeWon, isUpgrade = true, feeFromMapDelta = false)
                val feeStatus = RiderRideStateBus.recordDeliveryFeeForCycle(
                    feeWon = feeWon,
                    isCompletedCycle = lastDeliveryPopupCycleCompleted,
                    completedCycleSeq = lastDeliveryPopupCycleSeq
                )
                RiderRideService.refreshSummaryIfRunning(applicationContext, fetchServer = false)
                lastDeliveryPopupCycleFeeWon = feeStatus.actualFeeWon
                lastDeliveryPopupCycleExpectedFeeWon = feeStatus.expectedFeeWon
                val orders = lastDeliveryPopupOrders.coerceAtLeast(RiderRideStateBus.snapshot().completedOrders)
                val shown = DeliveryEventPopup.showDeliveryComplete(
                    context = this,
                    platformLabel = platformLabel,
                    feeWon = feeWon,
                    completedOrders = orders,
                    storeName = storeName.ifBlank { lastDeliveryPopupStore },
                    durationMs = -1L,
                    batchDistanceKm = lastDeliveryPopupBatchDistKm,
                    batchOrders = lastDeliveryPopupBatchOrders,
                    legDistanceKm = lastDeliveryPopupLegDistKm,
                    legLabel = lastDeliveryPopupLegLabel,
                    isBatchFinal = lastDeliveryPopupIsFinal,
                    legDurationSec = lastDeliveryPopupLegDurSec,
                    batchDurationSec = lastDeliveryPopupBatchDurSec,
                    orderCode = lastDeliveryPopupOrderCode,
                    orderDistanceKm = lastDeliveryPopupOrderDistKm,
                    orderDurationSec = lastDeliveryPopupOrderDurSec,
                    cycleCompleted = lastDeliveryPopupCycleCompleted,
                    cycleSeq = lastDeliveryPopupCycleSeq,
                    cycleOrders = lastDeliveryPopupCycleOrders,
                    cycleRemaining = lastDeliveryPopupCycleRemaining,
                    cycleDistanceKm = lastDeliveryPopupCycleDistKm,
                    cycleDurationSec = lastDeliveryPopupCycleDurSec,
                    cycleCookWaitSec = lastDeliveryPopupCycleCookWaitSec,
                    cycleNextAnchored = lastDeliveryPopupCycleNextAnchored,
                    cycleFeeWon = feeStatus.actualFeeWon,
                    cycleExpectedFeeWon = if (feeStatus.isMismatch) feeStatus.expectedFeeWon else 0,
                    playMismatchSiren = feeStatus.shouldPlaySiren
                )
                if (feeStatus.shouldPlaySiren) {
                    logCycleFeeMismatch(platformLabel, lastDeliveryPopupCycleSeq, lastDeliveryPopupCycleOrders, feeStatus.expectedFeeWon, feeStatus.actualFeeWon)
                }
                if (lastDeliveryPopupDeliverEventKey.isNotBlank()) {
                    logDeliveryCompleted(
                        platformLabel = platformLabel,
                        feeWon = feeWon,
                        storeName = storeName.ifBlank { lastDeliveryPopupStore },
                        distKm = lastDeliveryPopupDeliverDistKm,
                        durSec = lastDeliveryPopupDeliverDurSec,
                        orderCode = lastDeliveryPopupOrderCode,
                        eventKey = lastDeliveryPopupDeliverEventKey
                    )
                }
                if (lastDeliveryPopupCycleCompleted && lastDeliveryPopupCycleOrders > 0 && lastDeliveryPopupCycleEventKey.isNotBlank()) {
                    logCycleCompleted(
                        platformLabel = platformLabel,
                        cycleSeq = lastDeliveryPopupCycleSeq,
                        cycleOrders = lastDeliveryPopupCycleOrders,
                        cycleDistanceKm = lastDeliveryPopupCycleDistKm,
                        cycleDurationSec = lastDeliveryPopupCycleDurSec,
                        cycleCookWaitSec = lastDeliveryPopupCycleCookWaitSec.coerceAtLeast(0L),
                        startClock = lastDeliveryPopupCycleStartClock,
                        nextAnchored = lastDeliveryPopupCycleNextAnchored,
                        cycleFeeWon = feeStatus.actualFeeWon,
                        expectedFeeWon = feeStatus.expectedFeeWon,
                        eventKey = lastDeliveryPopupCycleEventKey
                    )
                }
                if (isDiagModeEnabled(applicationContext)) {
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                    appendDump(applicationContext, "[$ts] [POPUP][웹] DELIVER_UPGRADE $platformLabel | fee=${feeWon}원 | orders=$orders | shown=$shown (${DeliveryEventPopup.lastShowDetail})\n")
                }
            }
            return
        }
        if (outcome.pickedUp) {
            val cookSec = if (cookWaitOverrideSec >= 0L) cookWaitOverrideSec else outcome.cookWaitSec
            triggerPickupPopupDirect(
                platformLabel = platformLabel,
                cookWaitSec = cookSec,
                storeName = storeName,
                legDistanceKm = outcome.legDistanceKm,
                legLabel = outcome.legLabel,
                batchTotalKm = outcome.batchDistanceKm,
                legDurationSec = outcome.legDurationSec,
                batchDurationSec = outcome.batchDurationSec,
                orderCode = outcome.orderCode,
                orderDistanceKm = outcome.orderDistanceKm,
                orderDurationSec = outcome.orderDurationSec
            )
        }
    }

    private fun cacheCoupangMapTodayIncome(lines: List<String>, nowMs: Long) {
        if (!lines.contains("지도") || !lines.contains("NAVER")) return
        val isMapStatus = lines.any {
            it.contains("온라인 상태") || it.contains("가까운 주문을 찾는 중") ||
                it.contains("더 넓은 지역에서 찾는 중") || it.contains("배달을 시작해보세요") ||
                it.contains("대기 주문 탭")
        }
        if (!isMapStatus) return
        val payLine = lines.firstOrNull { COUPANG_MAP_WON_REGEX.containsMatchIn(it) } ?: return
        val pay = COUPANG_MAP_WON_REGEX.find(payLine)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: return
        if (pay <= 0) return
        val todayStr = LocalDate.now().toString()
        val sameDay = lastCoupangTodayMapDate == todayStr
        val prevSameDayPay = if (sameDay) lastCoupangTodayMapPay else 0
        val knownSinceMap = if (sameDay) coupangKnownFeeSumSinceMap else 0
        val unpricedSinceMap = if (sameDay) coupangUnpricedSinceMap else 0
        if (!sameDay || lastCoupangTodayMapPay != pay) {
            lastCoupangTodayMapDate = todayStr
            lastCoupangTodayMapPay = pay
            if (!sameDay) {
                coupangKnownFeeSumSinceMap = 0
                coupangUnpricedSinceMap = 0
                return
            }
            // 이전 지도 확인 이후 완료 배너로 이미 집계된 금액(knownSinceMap)을 차감해야
            // 연속 후속콜 뒤에 지도로 복귀했을 때 이전 건들 합계가 마지막 1건 금액으로 잘못 합산되지 않는다.
            val adjustedBaseline = prevSameDayPay + knownSinceMap
            val delta = pay - adjustedBaseline
            if (delta < 0) {
                coupangKnownFeeSumSinceMap = (-delta).coerceAtMost(knownSinceMap)
                return
            }
            coupangKnownFeeSumSinceMap = 0
            coupangUnpricedSinceMap = 0
            val canUseAsSingleFee = prevSameDayPay > 0 &&
                unpricedSinceMap <= 1 &&
                delta in 1_000..25_000
            if (canUseAsSingleFee) {
                lastMapPayDeltaWon = delta
                lastMapPayDeltaAtMs = nowMs
                lastMapPayDeltaPlatform = "쿠팡"
            }
            if (RiderRideStateBus.isRunning &&
                !lastDeliveryPopupHadFee &&
                lastDeliveryPopupPlatform == "쿠팡" &&
                (nowMs - lastDeliveryPopupAtMs) <= 15_000L &&
                canUseAsSingleFee
            ) {
                lastDeliveryPopupHadFee = true
                val feeStatus = RiderRideStateBus.recordDeliveryFeeForCycle(
                    feeWon = delta,
                    isCompletedCycle = lastDeliveryPopupCycleCompleted,
                    completedCycleSeq = lastDeliveryPopupCycleSeq
                )
                RiderRideService.refreshSummaryIfRunning(applicationContext, fetchServer = false)
                lastDeliveryPopupCycleFeeWon = feeStatus.actualFeeWon
                lastDeliveryPopupCycleExpectedFeeWon = feeStatus.expectedFeeWon
                val orders = lastDeliveryPopupOrders.coerceAtLeast(RiderRideStateBus.snapshot().completedOrders)
                DeliveryEventPopup.showDeliveryComplete(
                    context = this,
                    platformLabel = "쿠팡",
                    feeWon = delta,
                    completedOrders = orders,
                    storeName = lastDeliveryPopupStore,
                    durationMs = -1L,
                    batchDistanceKm = lastDeliveryPopupBatchDistKm,
                    batchOrders = lastDeliveryPopupBatchOrders,
                    legDistanceKm = lastDeliveryPopupLegDistKm,
                    legLabel = lastDeliveryPopupLegLabel,
                    isBatchFinal = lastDeliveryPopupIsFinal,
                    legDurationSec = lastDeliveryPopupLegDurSec,
                    batchDurationSec = lastDeliveryPopupBatchDurSec,
                    orderCode = lastDeliveryPopupOrderCode,
                    orderDistanceKm = lastDeliveryPopupOrderDistKm,
                    orderDurationSec = lastDeliveryPopupOrderDurSec,
                    cycleCompleted = lastDeliveryPopupCycleCompleted,
                    cycleSeq = lastDeliveryPopupCycleSeq,
                    cycleOrders = lastDeliveryPopupCycleOrders,
                    cycleRemaining = lastDeliveryPopupCycleRemaining,
                    cycleDistanceKm = lastDeliveryPopupCycleDistKm,
                    cycleDurationSec = lastDeliveryPopupCycleDurSec,
                    cycleCookWaitSec = lastDeliveryPopupCycleCookWaitSec,
                    cycleNextAnchored = lastDeliveryPopupCycleNextAnchored,
                    cycleFeeWon = feeStatus.actualFeeWon,
                    cycleExpectedFeeWon = if (feeStatus.isMismatch) feeStatus.expectedFeeWon else 0,
                    playMismatchSiren = feeStatus.shouldPlaySiren
                )
                if (feeStatus.shouldPlaySiren) {
                    logCycleFeeMismatch("쿠팡", lastDeliveryPopupCycleSeq, lastDeliveryPopupCycleOrders, feeStatus.expectedFeeWon, feeStatus.actualFeeWon)
                }
                if (lastDeliveryPopupDeliverEventKey.isNotBlank()) {
                    logDeliveryCompleted(
                        platformLabel = "쿠팡",
                        feeWon = delta,
                        storeName = lastDeliveryPopupStore,
                        distKm = lastDeliveryPopupDeliverDistKm,
                        durSec = lastDeliveryPopupDeliverDurSec,
                        orderCode = lastDeliveryPopupOrderCode,
                        eventKey = lastDeliveryPopupDeliverEventKey
                    )
                }
                if (lastDeliveryPopupCycleCompleted && lastDeliveryPopupCycleOrders > 0 && lastDeliveryPopupCycleEventKey.isNotBlank()) {
                    logCycleCompleted(
                        platformLabel = "쿠팡",
                        cycleSeq = lastDeliveryPopupCycleSeq,
                        cycleOrders = lastDeliveryPopupCycleOrders,
                        cycleDistanceKm = lastDeliveryPopupCycleDistKm,
                        cycleDurationSec = lastDeliveryPopupCycleDurSec,
                        cycleCookWaitSec = lastDeliveryPopupCycleCookWaitSec.coerceAtLeast(0L),
                        startClock = lastDeliveryPopupCycleStartClock,
                        nextAnchored = lastDeliveryPopupCycleNextAnchored,
                        cycleFeeWon = feeStatus.actualFeeWon,
                        expectedFeeWon = feeStatus.expectedFeeWon,
                        eventKey = lastDeliveryPopupCycleEventKey
                    )
                }
            }
        }
    }

    private fun classifyCtaText(raw: String): CtaKind? {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.length > 28) return null
        val compact = trimmed.replace(Regex("\\s+"), "")
        if (compact.length > 22) return null

        if (compact.contains("예정") || compact.contains("내역") || compact.contains("완료됨") ||
            compact.contains("되었") || compact.contains("완료했") ||
            compact.contains("이력") || compact.contains("안내") || compact.contains("시간") ||
            compact.contains("건") || compact.contains("원") || compact.contains("까지") ||
            compact.contains("픽업전") || compact.contains("배달전") || compact.contains("도착전") ||
            compact.contains("분전") || compact.contains("픽업후") || compact.contains("도착후") ||
            compact.contains("남은배달") || compact.contains("운행") || compact.contains("종료") ||
            compact.contains("합니다") || compact.contains("습니다") || compact.contains("그만") ||
            compact.contains("완료율") || compact.contains("보상금") || compact.contains("영향") ||
            compact.contains("취소") || compact.contains("인증사진") || compact.contains("찍어주세요") ||
            compact.contains("꼭찍")
        ) return null

        return when {
            isDeliverCompleteActionText(compact) ||
                compact.contains("전달사진") || compact.contains("배달사진") ||
                compact.contains("사진찍고배달") || compact.contains("사진촬영후전달") ||
                compact.contains("사진촬영후배달") || compact.contains("비대면전달") -> CtaKind.DELIVER_COMPLETE
            isPickupCompleteActionText(compact) || isQrPickupActionText(compact) -> CtaKind.PICKUP_COMPLETE
            isArriveStoreActionText(compact) -> CtaKind.ARRIVE_STORE
            else -> null
        }
    }

    private fun isQrPickupActionText(compact: String): Boolean {
        val lower = compact.lowercase(Locale.ROOT)
        if (lower.contains("전달") || lower.contains("배달") || lower.contains("고객")) return false
        return lower.contains("qr") ||
            lower.contains("큐알") ||
            lower.contains("바코드") ||
            (lower.contains("픽업") && lower.contains("스캔")) ||
            (lower.contains("상품") && lower.contains("스캔")) ||
            (lower.contains("주문") && lower.contains("스캔"))
    }

    private fun isArriveStoreActionText(compact: String): Boolean {
        if (compact.contains("전달지") || compact.contains("배달지") || compact.contains("고객")) return false
        return compact.contains("매장도착") ||
            compact.contains("매장에도착") ||
            compact.contains("가게도착") ||
            compact.contains("가게에도착") ||
            compact.contains("픽업지도착") ||
            compact.contains("픽업지에도착") ||
            compact.contains("상점도착")
    }

    private fun isPickupCompleteActionText(compact: String): Boolean {
        return compact.contains("픽업완료") ||
            compact.contains("픽업확인") ||
            compact.contains("픽업하기") ||
            compact.contains("픽업체크") ||
            compact.contains("조리완료확인") ||
            compact.contains("음식픽업") ||
            compact.contains("상품픽업") ||
            compact == "밀어서픽업"
    }

    private fun isDeliverCompleteActionText(compact: String): Boolean {
        return compact.contains("전달완료") ||
            compact.contains("배달완료") ||
            compact.contains("전달하기") ||
            compact.contains("배달하기") ||
            compact.contains("전달확인") ||
            compact == "밀어서전달" ||
            compact == "밀어서배달"
    }

    /**
     * 배민커넥트·쿠팡이츠 콜 제안 팝업에서 제시된 합계 배달료와 주문 건수를 추출한다.
     * - 반환 feeWon < 0: 취소/거절 화면(캐시 초기화), 0: 상세화면 등 금액 미표시(기존 캐시 유지), > 0: 제안 합계 금액.
     */
    private fun extractOfferFeeAndOrders(pkg: String, cleanLines: List<String>): Pair<Int, Int> {
        if (pkg == PKG_BAEMIN) {
            if (cleanLines.any { it.contains("배차 취소되었습니다") || it == "거절됨" }) {
                return -1 to 0
            }
            val orders = cleanLines.firstNotNullOfOrNull { line ->
                Regex("""(\d+)\s*건\s*(?:모두\s*)?수락""").find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""(?:주문|배달|총)\s*(\d+)\s*건""").find(line)?.groupValues?.get(1)?.toIntOrNull()
            } ?: 1
            val totIdx = cleanLines.indexOfFirst { it == "총 합계" || it == "총합계" || it.startsWith("총 합계 ") }
            if (totIdx >= 0) {
                for (j in totIdx..minOf(cleanLines.lastIndex, totIdx + 2)) {
                    val v = WON_REGEX.find(cleanLines[j])?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
                    if (v != null && v in 1_000..150_000) return v to orders
                }
            }
            var sum = 0
            var foundCnt = 0
            for (i in cleanLines.indices) {
                val l = cleanLines[i]
                if ((l == "배달료" || l.startsWith("배달료 ")) &&
                    !l.contains("산정") && !l.contains("기준") && !l.contains("합계") && !l.contains("취소")
                ) {
                    val sameWon = WON_REGEX.find(l)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
                    val nextLine = cleanLines.getOrNull(i + 1).orEmpty()
                    val nextWon = if (nextLine.contains("취소")) null else {
                        WON_REGEX.find(nextLine)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
                    }
                    val fee = sameWon ?: nextWon
                    if (fee != null && fee in 1_000..150_000) {
                        sum += fee
                        foundCnt++
                    }
                }
            }
            if (sum in 1_000..150_000) return sum to maxOf(orders, foundCnt)
            return 0 to 0
        }

        if (cleanLines.contains("주문 상세") && !cleanLines.any { it.contains("배달거리") || it == "즉시배정" }) {
            return 0 to 0
        }
        val explicitOrders = cleanLines.firstNotNullOfOrNull { line ->
            val trimmed = line.trim()
            if (trimmed.contains("미션") || trimmed.contains("완료") || trimmed.contains("오늘") || trimmed.contains("누적")) {
                null
            } else {
                Regex("""(?:주문|배달|총|묶음|멀티)\s*(\d+)\s*건""").find(trimmed)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""(\d+)\s*건\s*(?:묶음|동시|모두\s*수락|수락|배달)""").find(trimmed)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""^([2-6])\s*건$""").find(trimmed)?.groupValues?.get(1)?.toIntOrNull()
            }
        }
        val numberedStopMax = cleanLines.mapNotNull { line ->
            Regex("""^(?:픽업지?|배달지?)\s*([2-6])$""").find(line.trim())?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull()
        val orders = maxOf(explicitOrders ?: 1, numberedStopMax ?: 1).coerceIn(1, 6)
        // 쿠팡 배달중 미니 배너 / 한 줄 제안 포맷("6,591원 | 2.8km 주문 2건", "17,268원 | 6.9km") 우선 추출
        for (rawLine in cleanLines) {
            val l = rawLine.trim()
            if (l.contains("주문금액") || l.contains("메뉴금액") || l.contains("결제금액") ||
                l.contains("부스터") || l.contains("최대") || l.contains("미션") || l.contains("프로모션") ||
                l.contains("원/건") || l.contains("완료")
            ) continue
            val im = COUPANG_INLINE_OFFER_REGEX.find(l) ?: continue
            val v = im.groupValues[1].replace(",", "").toIntOrNull() ?: continue
            if (v in 1_000..150_000) {
                val inlineOrd = Regex("""(?:주문|배달|총|묶음|멀티)\s*(\d+)\s*건""").find(l)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""(\d+)\s*건""").find(l)?.groupValues?.get(1)?.toIntOrNull()
                    ?: orders
                return v to inlineOrd.coerceIn(1, 6)
            }
        }
        val stopIdx = cleanLines.indexOfFirst { it.contains("배달거리") || Regex("""(?:주문|배달|총|묶음|멀티)\s*\d+\s*건""").containsMatchIn(it) }
        val limitIdx = if (stopIdx >= 0) minOf(cleanLines.size, stopIdx + 1) else cleanLines.size
        for (i in 0 until limitIdx) {
            val l = cleanLines[i].trim()
            if (l.contains("주문금액") || l.contains("메뉴금액") || l.contains("결제금액") ||
                l.contains("부스터") || l.contains("최대") || l.contains("미션") || l.contains("프로모션") ||
                l.contains("+") || l.contains("~") || l.contains("원/건")
            ) continue
            val prev = cleanLines.getOrNull(i - 1).orEmpty()
            if (prev.contains("주문금액") || prev.contains("메뉴금액") || prev.contains("결제금액")) continue
            val m = Regex("""^(\d{1,3}(?:,\d{3})+|\d{4,6})\s*원(?:\s*$|\s*[|·•/])""").find(l) ?: continue
            val v = m.groupValues[1].replace(",", "").toIntOrNull() ?: continue
            if (v in 1_000..150_000) return v to orders
        }
        return 0 to 0
    }

    private fun logCycleFeeMismatch(
        platformLabel: String,
        cycleSeq: Int,
        cycleOrders: Int,
        expectedWon: Int,
        actualWon: Int
    ) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        val diff = actualWon - expectedWon
        val sign = if (diff > 0) "+" else "-"
        val diffStr = String.format(Locale.KOREA, "%,d", kotlin.math.abs(diff))
        val expStr = String.format(Locale.KOREA, "%,d", expectedWon)
        val actStr = String.format(Locale.KOREA, "%,d", actualWon)
        val msg = "$platformLabel: 🚨 사이클 #$cycleSeq (${cycleOrders}건) 금액 차이 ${sign}${diffStr}원 (제시 ${expStr}원 → 실정산 ${actStr}원)"
        val sessionTag = RiderRideStateBus.snapshot().startedAtText.ifBlank { "s" }
        val mismatchKey = "mismatch|${LocalDate.now()}|$sessionTag|$cycleSeq"
        executor.execute {
            runCatching {
                QueueDbHelper(applicationContext).addLog(
                    category = "금액차이",
                    status = "warn",
                    message = msg,
                    createdAt = ts,
                    platform = platformLabel,
                    cycleSeq = cycleSeq,
                    cycleOrders = cycleOrders,
                    feeWon = actualWon,
                    expectedFeeWon = expectedWon,
                    eventKey = mismatchKey
                )
                dispatchActivityLogToWeb(
                    category = "금액차이",
                    platform = platformLabel,
                    status = "warn",
                    message = msg,
                    occurredAt = ts,
                    cycleSeq = cycleSeq,
                    cycleOrders = cycleOrders,
                    feeWon = actualWon,
                    expectedFeeWon = expectedWon,
                    eventKey = mismatchKey
                )
            }
        }
    }

    private fun logPhaseChange(platformLabel: String, message: String) {
        RiderQuickOverlayService.syncState(applicationContext)
        if (isDiagModeEnabled(applicationContext)) {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
            appendDump(applicationContext, "[$ts] [PHASE][웹] $platformLabel: $message\n")
        }
    }

    private fun formatDurCompact(sec: Long): String {
        val s = sec.coerceAtLeast(0L)
        if (s <= 0L) return "0초"
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val rem = s % 60L
        return when {
            h > 0L && m > 0L -> "${h}시간 ${m}분"
            h > 0L -> "${h}시간"
            m > 0L && rem > 0L -> "${m}분 ${rem}초"
            m > 0L -> "${m}분"
            else -> "${rem}초"
        }
    }

    private fun logCallAccepted(
        platformLabel: String,
        offerFeeWon: Int,
        offerOrders: Int,
        orderCode: String = ""
    ) {
        if (offerFeeWon <= 0) return
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        val feeStr = String.format(Locale.KOREA, "%,d원", offerFeeWon)
        val ordTag = if (orderCode.isNotBlank()) " · #$orderCode" else ""
        val msg = "$platformLabel 콜 수락 (${offerOrders}건) · 제시 $feeStr$ordTag"
        executor.execute {
            runCatching {
                QueueDbHelper(applicationContext).addLog(
                    category = "콜수락",
                    status = "",
                    message = msg,
                    createdAt = ts,
                    platform = platformLabel,
                    cycleOrders = offerOrders.coerceAtLeast(1),
                    expectedFeeWon = offerFeeWon,
                    orderCode = orderCode
                )
                dispatchActivityLogToWeb(
                    category = "콜수락",
                    platform = platformLabel,
                    status = "",
                    message = msg,
                    occurredAt = ts,
                    cycleOrders = offerOrders.coerceAtLeast(1),
                    expectedFeeWon = offerFeeWon,
                    orderCode = orderCode
                )
            }
        }
    }

    private fun logPickupCompleted(
        platformLabel: String,
        cookWaitSec: Long,
        storeName: String,
        distKm: Double,
        durSec: Long,
        orderCode: String
    ) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        val kmSafe = distKm.coerceAtLeast(0.0)
        val parts = mutableListOf<String>()
        if (storeName.isNotBlank()) parts.add(storeName)
        if (orderCode.isNotBlank()) parts.add("#$orderCode")
        if (kmSafe > 0.01) parts.add(String.format(Locale.US, "%.1fkm", kmSafe))
        if (durSec > 0L) parts.add("이동 ${formatDurCompact(durSec)}")
        if (cookWaitSec > 0L) parts.add("조리 ${formatDurCompact(cookWaitSec)}")
        val msg = "$platformLabel 픽업 완료" + if (parts.isNotEmpty()) " · ${parts.joinToString(" · ")}" else ""
        val key = "pickup|${LocalDate.now()}|$platformLabel|${orderCode.ifBlank { System.currentTimeMillis().toString() }}"
        executor.execute {
            runCatching {
                QueueDbHelper(applicationContext).addLog(
                    category = "픽업",
                    status = "",
                    message = msg,
                    createdAt = ts,
                    platform = platformLabel,
                    cycleOrders = 1,
                    cycleDistanceKm = kmSafe,
                    cycleDurationSec = durSec.coerceAtLeast(0L),
                    cookWaitSec = cookWaitSec.coerceAtLeast(0L),
                    orderCode = orderCode,
                    storeName = storeName,
                    eventKey = key
                )
                dispatchActivityLogToWeb(
                    category = "픽업",
                    platform = platformLabel,
                    status = "",
                    message = msg,
                    occurredAt = ts,
                    cycleOrders = 1,
                    cycleDistanceKm = kmSafe,
                    cycleDurationSec = durSec.coerceAtLeast(0L),
                    cookWaitSec = cookWaitSec.coerceAtLeast(0L),
                    orderCode = orderCode,
                    storeName = storeName,
                    eventKey = key
                )
            }
        }
    }

    private fun logDeliveryCompleted(
        platformLabel: String,
        feeWon: Int,
        storeName: String,
        distKm: Double,
        durSec: Long,
        orderCode: String,
        eventKey: String
    ) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        val kmSafe = distKm.coerceAtLeast(0.0)
        val parts = mutableListOf<String>()
        if (storeName.isNotBlank()) parts.add(storeName)
        if (orderCode.isNotBlank()) parts.add("#$orderCode")
        if (feeWon > 0) parts.add(String.format(Locale.KOREA, "%,d원", feeWon))
        if (kmSafe > 0.01) parts.add(String.format(Locale.US, "%.1fkm", kmSafe))
        if (durSec > 0L) parts.add(formatDurCompact(durSec))
        val msg = "$platformLabel 배달 완료" + if (parts.isNotEmpty()) " · ${parts.joinToString(" · ")}" else ""
        executor.execute {
            runCatching {
                QueueDbHelper(applicationContext).addLog(
                    category = "완료",
                    status = "",
                    message = msg,
                    createdAt = ts,
                    platform = platformLabel,
                    cycleOrders = 1,
                    cycleDistanceKm = kmSafe,
                    cycleDurationSec = durSec.coerceAtLeast(0L),
                    feeWon = feeWon.coerceAtLeast(0),
                    orderCode = orderCode,
                    storeName = storeName,
                    eventKey = eventKey
                )
                dispatchActivityLogToWeb(
                    category = "완료",
                    platform = platformLabel,
                    status = "",
                    message = msg,
                    occurredAt = ts,
                    cycleOrders = 1,
                    cycleDistanceKm = kmSafe,
                    cycleDurationSec = durSec.coerceAtLeast(0L),
                    feeWon = feeWon.coerceAtLeast(0),
                    orderCode = orderCode,
                    storeName = storeName,
                    eventKey = eventKey
                )
            }
        }
    }

    private fun logCycleCompleted(
        platformLabel: String,
        cycleSeq: Int,
        cycleOrders: Int,
        cycleDistanceKm: Double,
        cycleDurationSec: Long,
        cycleCookWaitSec: Long = 0L,
        startClock: String,
        nextAnchored: Boolean,
        cycleFeeWon: Int = 0,
        expectedFeeWon: Int = 0,
        eventKey: String = ""
    ) {
        val nowDate = Date()
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(nowDate)
        val endClock = SimpleDateFormat("HH:mm", Locale.KOREA).format(nowDate)
        val fromClock = startClock.ifBlank { endClock }
        val kmSafe = cycleDistanceKm.coerceAtLeast(0.0)
        val kmText = String.format(Locale.US, "%.1fkm", kmSafe)
        val durSec = cycleDurationSec.coerceAtLeast(0L)
        val durText = formatDurCompact(durSec)
        val cookSec = cycleCookWaitSec.coerceAtLeast(0L)
        val cookTag = if (cookSec > 0L) " · 조리 ${formatDurCompact(cookSec)}" else ""
        val feeTag = if (cycleFeeWon > 0) " · 합계 ${String.format(Locale.KOREA, "%,d", cycleFeeWon)}원" else ""
        val nextTag = if (nextAnchored) " · 후속 콜 시작" else ""
        val msg = "$platformLabel: 사이클 #$cycleSeq 완료 (${cycleOrders}건)$feeTag · $fromClock~$endClock · $kmText · $durText$cookTag$nextTag"
        val cycKey = eventKey.ifBlank { "cycle|${LocalDate.now()}|$fromClock|$cycleSeq" }
        executor.execute {
            runCatching {
                QueueDbHelper(applicationContext).addLog(
                    category = "사이클",
                    status = "",
                    message = msg,
                    createdAt = ts,
                    platform = platformLabel,
                    cycleSeq = cycleSeq,
                    cycleOrders = cycleOrders,
                    cycleDistanceKm = kmSafe,
                    cycleDurationSec = durSec,
                    startClock = fromClock,
                    endClock = endClock,
                    nextAnchored = nextAnchored,
                    feeWon = cycleFeeWon.coerceAtLeast(0),
                    expectedFeeWon = expectedFeeWon.coerceAtLeast(0),
                    cookWaitSec = cookSec,
                    eventKey = cycKey
                )
                dispatchActivityLogToWeb(
                    category = "사이클",
                    platform = platformLabel,
                    status = "",
                    message = msg,
                    occurredAt = ts,
                    cycleSeq = cycleSeq,
                    cycleOrders = cycleOrders,
                    cycleDistanceKm = kmSafe,
                    cycleDurationSec = durSec,
                    startClock = fromClock,
                    endClock = endClock,
                    nextAnchored = nextAnchored,
                    feeWon = cycleFeeWon.coerceAtLeast(0),
                    expectedFeeWon = expectedFeeWon.coerceAtLeast(0),
                    cookWaitSec = cookSec,
                    eventKey = cycKey
                )
            }
        }
    }

    private fun dispatchActivityLogToWeb(
        category: String,
        platform: String,
        status: String,
        message: String,
        occurredAt: String,
        cycleSeq: Int = 0,
        cycleOrders: Int = 0,
        cycleDistanceKm: Double = 0.0,
        cycleDurationSec: Long = 0L,
        startClock: String = "",
        endClock: String = "",
        nextAnchored: Boolean = false,
        feeWon: Int = 0,
        expectedFeeWon: Int = 0,
        cookWaitSec: Long = 0L,
        orderCode: String = "",
        storeName: String = "",
        eventKey: String = ""
    ) {
        if (category in setOf("운행상태", "배달화면", "미션화면")) return
        val store = SecureStore(applicationContext)
        if (!store.isLoggedIn()) return
        val workDate = if (occurredAt.length >= 10) occurredAt.substring(0, 10) else LocalDate.now().toString()
        val itemObj = JSONObject().apply {
            put("work_date", workDate)
            put("occurred_at", occurredAt)
            put("category", category)
            put("platform", platform)
            put("status", status)
            put("message", message)
            put("cycle_seq", cycleSeq)
            put("cycle_orders", cycleOrders)
            put("cycle_distance_km", cycleDistanceKm)
            put("cycle_duration_sec", cycleDurationSec)
            put("start_clock", startClock)
            put("end_clock", endClock)
            put("next_anchored", nextAnchored)
            put("fee_won", feeWon)
            put("expected_fee_won", expectedFeeWon)
            put("cook_wait_sec", cookWaitSec)
            put("order_code", orderCode)
            put("store_name", storeName)
            put("event_key", eventKey)
        }
        val payloadJson = JSONObject().put("items", JSONArray().put(itemObj)).toString()
        val res = ApiClient.sendWebhook(
            store.getServerUrl(),
            ENDPOINT_ACTIVITY_LOGS,
            store.getWebhookToken(),
            payloadJson
        )
        if (res is WebhookSendResult.RetryableFailure) {
            QueueDbHelper(applicationContext).enqueue(ENDPOINT_ACTIVITY_LOGS, payloadJson, occurredAt, res.message)
            RetryWorker.schedulePeriodic(applicationContext)
        }
    }

    private fun dispatchSync(pkg: String, entries: List<ParsedScreenEntry>, nowMs: Long) {
        val store = SecureStore(applicationContext)
        if (!store.isLoggedIn()) return

        val toSend = entries.filter { item ->
            val key = "${item.platform}|${item.workDate}"
            val valSig = "${item.deliveryCount}|${item.basePay}"
            val prev = lastSyncedMap[key]
            prev == null || prev.sig != valSig || (nowMs - prev.atMs) > 30_000L
        }
        if (toSend.isEmpty()) return

        val itemsArray = JSONArray()
        for (item in toSend) {
            itemsArray.put(
                JSONObject().apply {
                    put("platform", item.platform)
                    put("work_date", item.workDate)
                    put("delivery_count", item.deliveryCount)
                    put("base_pay", item.basePay)
                    put("memo", item.memo)
                }
            )
        }
        val payloadJson = JSONObject().put("items", itemsArray).toString()

        val occurredAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(nowMs))
        val appLabel = if (pkg == PKG_BAEMIN) "배민커넥트" else "쿠팡이츠"
        val summary = toSend.joinToString(", ") { "${it.workDate.substring(5)} ${it.deliveryCount}건" }

        executor.execute {
            val db = QueueDbHelper(applicationContext)
            when (
                val res = ApiClient.sendWebhook(
                    store.getServerUrl(),
                    ENDPOINT_SCREEN_SYNC,
                    store.getWebhookToken(),
                    payloadJson
                )
            ) {
                is WebhookSendResult.Sent -> {
                    val syncedAt = System.currentTimeMillis()
                    for (item in toSend) {
                        lastSyncedMap["${item.platform}|${item.workDate}"] =
                            SyncRecord("${item.deliveryCount}|${item.basePay}", syncedAt)
                    }
                    if (!res.duplicate) {
                        val detail = res.reason ?: "동기화 완료"
                        db.addLog("배달화면", res.status, "$appLabel: $detail ($summary)", occurredAt)
                        notifyServerSynced()
                        RiderRideService.refreshSummaryIfRunning(applicationContext, fetchServer = true)
                    }
                }
                is WebhookSendResult.RetryableFailure -> {
                    db.enqueue(ENDPOINT_SCREEN_SYNC, payloadJson, occurredAt, res.message)
                    db.addLog("배달화면", "queued", "$appLabel 서버 미응답 → 재전송 대기열 저장 ($summary)", occurredAt)
                    RetryWorker.schedulePeriodic(applicationContext)
                }
                is WebhookSendResult.AuthFailed -> {
                    db.addLog("배달화면", "auth_error", "$appLabel: ${res.message}", occurredAt)
                }
                is WebhookSendResult.BadPayload -> {
                    db.addLog("배달화면", "ignored", "$appLabel: ${res.message}", occurredAt)
                }
            }
        }
    }

    private fun dispatchMissionSync(pkg: String, missions: List<ParsedMissionEntry>, nowMs: Long) {
        val store = SecureStore(applicationContext)
        if (!store.isLoggedIn()) return

        val toSend = missions.filter { m ->
            val prevAt = lastMissionSentAt[m.claimKey]
            prevAt == null || (nowMs - prevAt) > 120_000L
        }
        if (toSend.isEmpty()) return

        val itemsArray = JSONArray()
        for (m in toSend) {
            itemsArray.put(
                JSONObject().apply {
                    put("platform", m.platform)
                    put("work_date", m.workDate)
                    put("amount", m.amount)
                    put("title", m.title)
                    put("claim_key", m.claimKey)
                    put("source", "mission_screen")
                }
            )
        }
        val payloadJson = JSONObject().put("items", itemsArray).toString()
        val occurredAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(nowMs))
        val appLabel = if (pkg == PKG_BAEMIN) "배민커넥트" else "쿠팡이츠"
        val summary = toSend.joinToString(", ") { "${it.workDate.substring(5)} +${String.format(Locale.KOREA, "%,d", it.amount)}원" }

        executor.execute {
            val db = QueueDbHelper(applicationContext)
            when (
                val res = ApiClient.sendWebhook(
                    store.getServerUrl(),
                    ENDPOINT_MISSION,
                    store.getWebhookToken(),
                    payloadJson
                )
            ) {
                is WebhookSendResult.Sent -> {
                    val syncedAt = System.currentTimeMillis()
                    for (m in toSend) lastMissionSentAt[m.claimKey] = syncedAt
                    if (!res.duplicate) {
                        val detail = res.reason ?: "미션 적립 완료"
                        db.addLog("미션화면", res.status, "$appLabel: $detail ($summary)", occurredAt)
                        notifyServerSynced()
                        RiderRideService.refreshSummaryIfRunning(applicationContext, fetchServer = true)
                    }
                }
                is WebhookSendResult.RetryableFailure -> {
                    db.enqueue(ENDPOINT_MISSION, payloadJson, occurredAt, res.message)
                    db.addLog("미션화면", "queued", "$appLabel 서버 미응답 → 재전송 대기열 저장 ($summary)", occurredAt)
                    RetryWorker.schedulePeriodic(applicationContext)
                }
                is WebhookSendResult.AuthFailed -> {
                    db.addLog("미션화면", "auth_error", "$appLabel: ${res.message}", occurredAt)
                }
                is WebhookSendResult.BadPayload -> {
                    db.addLog("미션화면", "ignored", "$appLabel: ${res.message}", occurredAt)
                }
            }
        }
    }

    private fun baeminBusinessDate(): LocalDate {
        val today = LocalDate.now()
        // 배민커넥트 운행일('오늘'/'어제') 기준선은 새벽 06:00 (00:00~05:59는 전날 운행일로 집계)
        return if (LocalTime.now().hour < 6) today.minusDays(1) else today
    }

    private fun persistBaeminLiveState(workDate: String, count: Int, pay: Int) {
        lastBaeminLiveDate = workDate
        lastBaeminLiveCount = count
        lastBaeminLivePay = pay
        getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BAEMIN_LIVE_DATE, workDate)
            .putInt(KEY_BAEMIN_LIVE_COUNT, count)
            .putInt(KEY_BAEMIN_LIVE_PAY, pay)
            .apply()
    }

    private fun recordBaeminOfficialDaily(workDate: String, count: Int, pay: Int) {
        val bizTodayStr = baeminBusinessDate().toString()
        if (workDate == bizTodayStr && count > 0 && pay > 0) {
            val nextCount = if (lastBaeminLiveDate == workDate) maxOf(lastBaeminLiveCount, count) else count
            val nextPay = if (lastBaeminLiveDate == workDate) maxOf(lastBaeminLivePay, pay) else pay
            persistBaeminLiveState(workDate, nextCount, nextPay)
        }
    }

    private fun recordBaeminLiveCompletion(feeWon: Int, nowMs: Long) {
        val workDate = baeminBusinessDate().toString()
        val prevCount = if (lastBaeminLiveDate == workDate) lastBaeminLiveCount else 0
        val prevPay = if (lastBaeminLiveDate == workDate) lastBaeminLivePay else 0
        val mapPay = if (lastBaeminTodayMapDate == workDate) lastBaeminTodayMapPay else 0
        val nextCount = prevCount + 1
        val nextPay = maxOf(prevPay + feeWon, mapPay)
        persistBaeminLiveState(workDate, nextCount, nextPay)
        dispatchSync(
            PKG_BAEMIN,
            listOf(
                ParsedScreenEntry(
                    platform = "baemin",
                    workDate = workDate,
                    deliveryCount = nextCount,
                    basePay = nextPay,
                    memo = "배민커넥트 실시간 완료 (자동수집)"
                )
            ),
            nowMs
        )
    }

    private fun syncBaeminFromMapTodayIncome(todayStr: String, mapPay: Int, nowMs: Long) {
        if (mapPay < 1_000) return
        val prevSameDay = lastBaeminLiveDate == todayStr
        val prevCount = if (prevSameDay) lastBaeminLiveCount else 0
        val prevPay = if (prevSameDay) lastBaeminLivePay else 0
        if (prevSameDay && mapPay <= prevPay) return
        val safeCount = when {
            !prevSameDay || prevCount <= 0 -> 1
            (nowMs - lastBaeminDeliveryEventAtMs) <= 30_000L && (mapPay - prevPay) >= 1_000 -> {
                lastBaeminDeliveryEventAtMs = 0L
                prevCount + 1
            }
            else -> prevCount
        }
        persistBaeminLiveState(todayStr, safeCount, mapPay)
        dispatchSync(
            PKG_BAEMIN,
            listOf(
                ParsedScreenEntry(
                    platform = "baemin",
                    workDate = todayStr,
                    deliveryCount = safeCount,
                    basePay = mapPay,
                    memo = "배민커넥트 오늘수입 (자동수집)"
                )
            ),
            nowMs
        )
    }

    private fun trackBaeminNavClick(event: AccessibilityEvent, root: AccessibilityNodeInfo, nowMs: Long) {
        val clicked = extractClickedText(event).trim()
        val topLines = extractTopHeaderLines(root)
        val onMyPage = !isForegroundMapScreen(topLines) &&
            topLines.any { it == "마이페이지" } &&
            !topLines.any { it == "배달내역" }
        when (clicked) {
            "오늘", "어제" -> {
                if (onMyPage) {
                    lastBaeminTabClickLabel = clicked
                    lastBaeminTabClickAtMs = nowMs
                    baeminMyPageEverTappedYesterday = (clicked == "어제")
                    baeminTabGraceUntilMs = nowMs + 550L
                }
                fastEarningsRetryUntilMs = nowMs + 3_000L
                scheduleEarningsRescan()
            }
            "마이페이지" -> {
                lastBaeminTabClickLabel = ""
                lastBaeminTabClickAtMs = 0L
                baeminMyPageEverTappedYesterday = false
                lastBaeminMapSeenAtMs = nowMs
                fastEarningsRetryUntilMs = nowMs + 3_500L
                scheduleEarningsRescan()
            }
            "배달내역" -> {
                fastEarningsRetryUntilMs = nowMs + 3_500L
                scheduleEarningsRescan()
            }
        }
    }

    private fun isForegroundMapScreen(lines: List<String>): Boolean {
        val mapIdx = lines.indexOfFirst { it == "지도" }
        val naverIdx = lines.indexOfFirst { it == "NAVER" }
        return mapIdx in 0..5 && naverIdx in 0..5
    }

    private fun cacheBaeminMapTodayIncome(lines: List<String>, nowMs: Long) {
        if (isForegroundMapScreen(lines)) {
            lastBaeminMapSeenAtMs = nowMs
            lastBaeminTabClickLabel = ""
            lastBaeminTabClickAtMs = 0L
            baeminMyPageEverTappedYesterday = false
        }
        if (!lines.contains("지도") || !lines.contains("NAVER")) return
        val idx = lines.indexOfFirst { it == "오늘 수입" || it.startsWith("오늘 수입 ") }
        if (idx < 0) return
        val window = lines.subList(idx, minOf(lines.size, idx + 5))
        for (line in window) {
            if (line.contains("최대") || line.contains("+") || line.contains("프로모션") || line.contains("미션") ||
                line.contains("추가") || line.contains("골드") || line.contains("실버") || line.contains("브론즈") ||
                line.contains("이번 주기") || line.contains("내 소식받기") || line.contains("/건")
            ) {
                break
            }
            val pay = WON_REGEX.find(line)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
            if (pay != null) {
                val todayStr = baeminBusinessDate().toString()
                if (pay == 0) {
                    if (lastBaeminTodayMapDate.isNotBlank() && lastBaeminTodayMapDate != todayStr && lastBaeminTodayMapPay > 0) {
                        lastBaeminPrevDayMapPay = lastBaeminTodayMapPay
                    }
                    baeminMapZeroSeenDate = todayStr
                    baeminMapCandidateDate = ""
                    baeminMapCandidatePay = 0
                    baeminMapCandidateFirstSeenAtMs = 0L
                    baeminMapBaselineFresh = true
                    if (lastBaeminTodayMapDate != todayStr || lastBaeminTodayMapPay != 0) {
                        lastBaeminTodayMapDate = todayStr
                        lastBaeminTodayMapPay = 0
                        baeminKnownFeeSumSinceMap = 0
                        baeminUnpricedSinceMap = 0
                        getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putString(KEY_BAEMIN_MAP_DATE, todayStr)
                            .putInt(KEY_BAEMIN_MAP_PAY, 0)
                            .apply()
                    }
                    return
                }
                val sameDay = lastBaeminTodayMapDate == todayStr
                if (!sameDay && lastBaeminTodayMapDate.isNotBlank() && lastBaeminTodayMapPay > 0) {
                    lastBaeminPrevDayMapPay = lastBaeminTodayMapPay
                }
                // 새 날 배민 앱 첫 실행 시 어제 캐시 금액이 0.5~1초 깜빡일 때 가짜 1건 기록 차단
                val yesterdayKnownPay = when {
                    lastBaeminPrevDayMapPay > 0 -> lastBaeminPrevDayMapPay
                    lastBaeminLiveDate.isNotBlank() && lastBaeminLiveDate != todayStr && lastBaeminLivePay > 0 -> lastBaeminLivePay
                    else -> 0
                }
                val hasTodayLive = lastBaeminLiveDate == todayStr && lastBaeminLiveCount > 0
                val hadRecentBaeminDeliver =
                    lastBaeminDeliveryEventAtMs > 0L && (nowMs - lastBaeminDeliveryEventAtMs) in 0..300_000L
                if (!hasTodayLive && !hadRecentBaeminDeliver && baeminMapZeroSeenDate != todayStr) {
                    if (yesterdayKnownPay > 0 && pay == yesterdayKnownPay) {
                        return
                    }
                    if (baeminMapCandidateDate != todayStr || baeminMapCandidatePay != pay) {
                        baeminMapCandidateDate = todayStr
                        baeminMapCandidatePay = pay
                        baeminMapCandidateFirstSeenAtMs = nowMs
                        return
                    }
                    if (nowMs - baeminMapCandidateFirstSeenAtMs < 3_000L) {
                        return
                    }
                }
                baeminMapCandidateDate = ""
                baeminMapCandidatePay = 0
                baeminMapCandidateFirstSeenAtMs = 0L
                val wasBaselineFresh = baeminMapBaselineFresh && sameDay
                val prevSameDayPay = if (wasBaselineFresh) lastBaeminTodayMapPay else 0
                val knownSinceMap = if (wasBaselineFresh) baeminKnownFeeSumSinceMap else 0
                val unpricedSinceMap = if (wasBaselineFresh) baeminUnpricedSinceMap else 0
                baeminMapBaselineFresh = true
                if (!sameDay || lastBaeminTodayMapPay != pay) {
                    lastBaeminTodayMapDate = todayStr
                    lastBaeminTodayMapPay = pay
                    getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_BAEMIN_MAP_DATE, todayStr)
                        .putInt(KEY_BAEMIN_MAP_PAY, pay)
                        .apply()
                    // 배달 완료 직후 배민 완료 배너를 못 읽고 지도로 복귀한 경우, 이미 배너로 집계된 금액을 차감한 순수 증가분만 보강
                    val adjustedBaseline = prevSameDayPay + knownSinceMap
                    val delta = if (wasBaselineFresh) pay - adjustedBaseline else 0
                    val canUseAsSingleFee: Boolean
                    if (!wasBaselineFresh) {
                        baeminKnownFeeSumSinceMap = 0
                        baeminUnpricedSinceMap = 0
                        canUseAsSingleFee = false
                    } else if (delta < 0) {
                        baeminKnownFeeSumSinceMap = (-delta).coerceAtMost(knownSinceMap)
                        canUseAsSingleFee = false
                    } else {
                        baeminKnownFeeSumSinceMap = 0
                        baeminUnpricedSinceMap = 0
                        canUseAsSingleFee = prevSameDayPay > 0 &&
                            unpricedSinceMap <= 1 &&
                            delta in 1_000..25_000
                    }
                    if (canUseAsSingleFee) {
                        lastMapPayDeltaWon = delta
                        lastMapPayDeltaAtMs = nowMs
                        lastMapPayDeltaPlatform = "배민"
                    }
                    if (RiderRideStateBus.isRunning &&
                        !lastDeliveryPopupHadFee &&
                        lastDeliveryPopupPlatform == "배민" &&
                        (nowMs - lastDeliveryPopupAtMs) <= 15_000L &&
                        canUseAsSingleFee
                    ) {
                        lastDeliveryPopupHadFee = true
                        val feeStatus = RiderRideStateBus.recordDeliveryFeeForCycle(
                            feeWon = delta,
                            isCompletedCycle = lastDeliveryPopupCycleCompleted,
                            completedCycleSeq = lastDeliveryPopupCycleSeq
                        )
                        RiderRideService.refreshSummaryIfRunning(applicationContext, fetchServer = false)
                        lastDeliveryPopupCycleFeeWon = feeStatus.actualFeeWon
                        lastDeliveryPopupCycleExpectedFeeWon = feeStatus.expectedFeeWon
                        val orders = lastDeliveryPopupOrders.coerceAtLeast(RiderRideStateBus.snapshot().completedOrders)
                        DeliveryEventPopup.showDeliveryComplete(
                            context = this,
                            platformLabel = "배민",
                            feeWon = delta,
                            completedOrders = orders,
                            storeName = lastDeliveryPopupStore,
                            durationMs = -1L,
                            batchDistanceKm = lastDeliveryPopupBatchDistKm,
                            batchOrders = lastDeliveryPopupBatchOrders,
                            legDistanceKm = lastDeliveryPopupLegDistKm,
                            legLabel = lastDeliveryPopupLegLabel,
                            isBatchFinal = lastDeliveryPopupIsFinal,
                            legDurationSec = lastDeliveryPopupLegDurSec,
                            batchDurationSec = lastDeliveryPopupBatchDurSec,
                            orderCode = lastDeliveryPopupOrderCode,
                            orderDistanceKm = lastDeliveryPopupOrderDistKm,
                            orderDurationSec = lastDeliveryPopupOrderDurSec,
                            cycleCompleted = lastDeliveryPopupCycleCompleted,
                            cycleSeq = lastDeliveryPopupCycleSeq,
                            cycleOrders = lastDeliveryPopupCycleOrders,
                            cycleRemaining = lastDeliveryPopupCycleRemaining,
                            cycleDistanceKm = lastDeliveryPopupCycleDistKm,
                            cycleDurationSec = lastDeliveryPopupCycleDurSec,
                            cycleCookWaitSec = lastDeliveryPopupCycleCookWaitSec,
                            cycleNextAnchored = lastDeliveryPopupCycleNextAnchored,
                            cycleFeeWon = feeStatus.actualFeeWon,
                            cycleExpectedFeeWon = if (feeStatus.isMismatch) feeStatus.expectedFeeWon else 0,
                            playMismatchSiren = feeStatus.shouldPlaySiren
                        )
                        if (feeStatus.shouldPlaySiren) {
                            logCycleFeeMismatch("배민", lastDeliveryPopupCycleSeq, lastDeliveryPopupCycleOrders, feeStatus.expectedFeeWon, feeStatus.actualFeeWon)
                        }
                        if (lastDeliveryPopupDeliverEventKey.isNotBlank()) {
                            logDeliveryCompleted(
                                platformLabel = "배민",
                                feeWon = delta,
                                storeName = lastDeliveryPopupStore,
                                distKm = lastDeliveryPopupDeliverDistKm,
                                durSec = lastDeliveryPopupDeliverDurSec,
                                orderCode = lastDeliveryPopupOrderCode,
                                eventKey = lastDeliveryPopupDeliverEventKey
                            )
                        }
                        if (lastDeliveryPopupCycleCompleted && lastDeliveryPopupCycleOrders > 0 && lastDeliveryPopupCycleEventKey.isNotBlank()) {
                            logCycleCompleted(
                                platformLabel = "배민",
                                cycleSeq = lastDeliveryPopupCycleSeq,
                                cycleOrders = lastDeliveryPopupCycleOrders,
                                cycleDistanceKm = lastDeliveryPopupCycleDistKm,
                                cycleDurationSec = lastDeliveryPopupCycleDurSec,
                                cycleCookWaitSec = lastDeliveryPopupCycleCookWaitSec.coerceAtLeast(0L),
                                startClock = lastDeliveryPopupCycleStartClock,
                                nextAnchored = lastDeliveryPopupCycleNextAnchored,
                                cycleFeeWon = feeStatus.actualFeeWon,
                                expectedFeeWon = feeStatus.expectedFeeWon,
                                eventKey = lastDeliveryPopupCycleEventKey
                            )
                        }
                    }
                }
                syncBaeminFromMapTodayIncome(todayStr, pay, nowMs)
                return
            }
        }
    }

    private fun isEarningsScreenCandidate(lines: List<String>): Boolean {
        if (isForegroundMapScreen(lines)) return false
        return lines.any {
            it == "배달내역" || it == "마이페이지" || it.contains("내 수입") || it.contains("일별 배달 수수료")
        }
    }

    private fun isStrictSettlementDetailScreen(lines: List<String>): Boolean {
        if (lines.take(5).any { it == "정산내역" || it == "정산 내역" }) return true
        return lines.any { l -> STRICT_SETTLEMENT_TOKENS.any { tok -> l.contains(tok) } }
    }

    private fun parseBaeminDaily(lines: List<String>, tabSelectMask: Int, nowMs: Long): List<ParsedScreenEntry> {
        val fromHistory = parseBaeminHistoryScreen(lines)
        if (fromHistory.isNotEmpty()) return fromHistory
        return parseBaeminMyPage(lines, tabSelectMask, nowMs)
    }

    private fun parseBaeminHistoryScreen(lines: List<String>): List<ParsedScreenEntry> {
        if (!lines.any { it.contains("배달내역") }) return emptyList()
        val dateIdx = lines.indexOfFirst { it.contains("운행일") }
        val countIdx = lines.indexOfFirst { it.contains("배달건") }
        val payIdx = lines.indexOfFirst { it.contains("배달료 합계") || it.contains("배달료합계") }
        if (dateIdx < 0 || countIdx < 0 || payIdx < 0) return emptyList()

        val dm = BAEMIN_DATE_REGEX.find(lines[dateIdx])
            ?: BAEMIN_DATE_REGEX.find(lines.getOrNull(dateIdx + 1).orEmpty())
            ?: lines.drop(dateIdx + 1).take(8).firstNotNullOfOrNull { BAEMIN_DATE_REGEX.find(it) }
            ?: return emptyList()
        val cm = COUNT_REGEX.find(lines[countIdx])
            ?: COUNT_REGEX.find(lines.getOrNull(countIdx + 1).orEmpty())
            ?: lines.drop(countIdx + 1).take(8).firstNotNullOfOrNull { COUNT_REGEX.find(it) }
            ?: return emptyList()
        val pm = WON_REGEX.find(lines[payIdx])
            ?: WON_REGEX.find(lines.getOrNull(payIdx + 1).orEmpty())
            ?: lines.drop(payIdx + 1).take(8).firstNotNullOfOrNull { WON_REGEX.find(it) }
            ?: return emptyList()

        val month = dm.groupValues[1].toIntOrNull() ?: return emptyList()
        val day = dm.groupValues[2].toIntOrNull() ?: return emptyList()
        val count = cm.groupValues[1].toIntOrNull() ?: return emptyList()
        val pay = pm.groupValues[1].replace(",", "").toIntOrNull() ?: return emptyList()
        if (month !in 1..12 || day !in 1..31 || count <= 0 || pay <= 0) return emptyList()

        val detectedYear = lines.asSequence()
            .mapNotNull { BAEMIN_ITEM_YEAR_REGEX.find(it) }
            .firstOrNull { m ->
                m.groupValues[2].toIntOrNull() == month && m.groupValues[3].toIntOrNull() == day
            }
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: inferYear(month, day)

        val workDate = String.format(Locale.US, "%04d-%02d-%02d", detectedYear, month, day)
        val bizTodayStr = baeminBusinessDate().toString()
        lastBaeminHistoryDate = workDate
        lastBaeminHistoryCount = count
        lastBaeminHistoryPay = pay
        baeminMyPageEverTappedYesterday = (workDate != bizTodayStr)
        recordBaeminOfficialDaily(workDate, count, pay)
        return listOf(
            ParsedScreenEntry(
                platform = "baemin",
                workDate = workDate,
                deliveryCount = count,
                basePay = pay,
                memo = "배민커넥트 일일 배달내역 (자동수집)"
            )
        )
    }

    /**
     * 배민커넥트 '마이페이지'의 오늘/어제 요약 카드(완료건수 · 수입)를 날짜 혼동 없이 안전하게 수집한다.
     * - 06:00 배민 운행일 경계(baeminBusinessDate) 적용
     * - 탭 클릭 직후 550ms 레이스 가드 + 직전 배달내역/지도 오늘수입 교차검증 + 기본 오늘 탭 안전 처리
     */
    private fun parseBaeminMyPage(lines: List<String>, tabSelectMask: Int, nowMs: Long): List<ParsedScreenEntry> {
        if (isForegroundMapScreen(lines)) return emptyList()
        if (isStrictSettlementDetailScreen(lines)) return emptyList()
        if (nowMs < baeminTabGraceUntilMs) return emptyList()
        val myPageIdx = lines.indexOfFirst { it == "마이페이지" }
        if (myPageIdx < 0 || myPageIdx > 6) return emptyList()
        if (lines.any { it.contains("운행일") } && lines.any { it.contains("배달료 합계") || it.contains("배달료합계") }) {
            return emptyList()
        }

        val countIdx = lines.indexOfFirst { it == "완료건수" || it == "완료 건수" }
        if (countIdx < 0) return emptyList()
        val payIdx = lines.indexOfFirst { it == "수입" || it == "오늘 수입" }
        if (payIdx < 0 || kotlin.math.abs(payIdx - countIdx) > 4) return emptyList()

        val startIdx = minOf(countIdx, payIdx)
        val windowEnd = minOf(lines.size, maxOf(countIdx, payIdx) + 6)
        val summaryLines = ArrayList<String>(6)
        for (i in startIdx until windowEnd) {
            val l = lines[i]
            if (l == "배달내역" || l == "친구초대" || l.contains("혜택")) break
            summaryLines.add(l)
        }

        val count = summaryLines.firstNotNullOfOrNull { COUNT_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: return emptyList()
        val pay = summaryLines.firstNotNullOfOrNull { WON_REGEX.find(it)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() }
            ?: return emptyList()
        if (count <= 0 || pay <= 0) return emptyList()

        val headerLines = lines.subList(0, startIdx)
        val today = baeminBusinessDate()
        val todayStr = today.toString()
        val yesterdayStr = today.minusDays(1).toString()
        val hasTodayLabel = headerLines.any { it == "오늘" }
        val hasYesterdayLabel = headerLines.any { it == "어제" }
        val recentMyPageTabClick = if (nowMs - lastBaeminTabClickAtMs in 0..120_000L) lastBaeminTabClickLabel else ""
        val matchesMapToday = lastBaeminTodayMapDate == todayStr && lastBaeminTodayMapPay == pay
        val matchesHistoryExact = lastBaeminHistoryDate.isNotBlank() &&
            lastBaeminHistoryCount == count &&
            lastBaeminHistoryPay == pay &&
            (lastBaeminHistoryDate == todayStr || lastBaeminHistoryDate == yesterdayStr)
        val isStaleTodaySnapshotOnYesterday =
            (lastBaeminMyPageTodayCount == count && lastBaeminMyPageTodayPay == pay) &&
                (nowMs - lastBaeminTabClickAtMs) < 1_500L

        val workDate = when {
            hasTodayLabel && !hasYesterdayLabel -> todayStr
            tabSelectMask == 1 -> todayStr
            tabSelectMask == 2 -> yesterdayStr
            matchesHistoryExact -> lastBaeminHistoryDate
            recentMyPageTabClick == "어제" -> {
                if (isStaleTodaySnapshotOnYesterday || (matchesMapToday && (nowMs - lastBaeminTabClickAtMs) < 1_500L)) {
                    return emptyList()
                }
                yesterdayStr
            }
            recentMyPageTabClick == "오늘" -> todayStr
            hasTodayLabel && matchesMapToday -> todayStr
            hasTodayLabel && !baeminMyPageEverTappedYesterday -> todayStr
            else -> return emptyList()
        }

        if (workDate == todayStr) {
            lastBaeminMyPageTodayCount = count
            lastBaeminMyPageTodayPay = pay
        }
        recordBaeminOfficialDaily(workDate, count, pay)

        return listOf(
            ParsedScreenEntry(
                platform = "baemin",
                workDate = workDate,
                deliveryCount = count,
                basePay = pay,
                memo = "배민커넥트 마이페이지 요약 (자동수집)"
            )
        )
    }

    private fun parseCoupangDaily(lines: List<String>): List<ParsedScreenEntry> {
        if (!lines.any { it.contains("내 수입") } || !lines.any { it.contains("일별 배달 수수료") }) {
            return emptyList()
        }

        val results = LinkedHashMap<String, ParsedScreenEntry>()
        for (line in lines) {
            val m = COUPANG_DAILY_REGEX.find(line) ?: continue
            val month = m.groupValues[1].toIntOrNull() ?: continue
            val day = m.groupValues[2].toIntOrNull() ?: continue
            val count = m.groupValues[3].toIntOrNull() ?: continue
            val pay = m.groupValues[4].replace(",", "").toIntOrNull() ?: continue
            if (month !in 1..12 || day !in 1..31 || count <= 0 || pay <= 0) continue

            val year = inferYear(month, day)
            val workDate = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
            results[workDate] = ParsedScreenEntry(
                platform = "coupang",
                workDate = workDate,
                deliveryCount = count,
                basePay = pay,
                memo = "쿠팡이츠 일별 배달 수수료 (자동수집)"
            )
        }
        return results.values.toList()
    }

    private fun parseBaeminMissions(lines: List<String>): List<ParsedMissionEntry> {
        if (lines.any { it.contains("마이페이지") } || isSettlementScreen(lines)) return emptyList()
        if (!looksLikeMissionScreen(lines)) return emptyList()
        return parseMissionsByAmountAnchors(lines, "baemin", "배민 미션보상")
    }

    private fun parseCoupangMissions(lines: List<String>): List<ParsedMissionEntry> {
        if (isSettlementScreen(lines)) return emptyList()
        if (!looksLikeMissionScreen(lines) && !lines.any { it.contains("내 수입") }) return emptyList()
        return parseMissionsByAmountAnchors(lines, "coupang", "쿠팡 프로모션")
    }

    private fun parseMissionsByAmountAnchors(
        lines: List<String>,
        platform: String,
        defaultTitle: String
    ): List<ParsedMissionEntry> {
        val amountIndices = lines.indices.filter { idx ->
            val line = lines[idx]
            if (COUPANG_DAILY_REGEX.containsMatchIn(line)) return@filter false
            if (line.contains("배달료 합계") || line.contains("배달료합계") || line.contains("총 수입")) return@filter false
            val amt = WON_REGEX.find(line)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: return@filter false
            amt in 1_000..500_000 && amt % 100 == 0
        }
        if (amountIndices.isEmpty()) return emptyList()

        val screenHasTodayHint = lines.take(15).any { it.contains("오늘") || it.contains("금일") }
        val ordinalCounter = HashMap<String, Int>()
        val results = ArrayList<ParsedMissionEntry>()

        for (pos in amountIndices.indices) {
            val amtIdx = amountIndices[pos]
            val prevAmtIdx = if (pos > 0) amountIndices[pos - 1] else -1
            val nextAmtIdx = if (pos + 1 < amountIndices.size) amountIndices[pos + 1] else lines.size

            val startIdx = maxOf(amtIdx - 4, prevAmtIdx + 1, 0)
            val endIdx = minOf(amtIdx + 3, nextAmtIdx - 1, lines.size - 1)
            val cardLines = lines.subList(startIdx, endIdx + 1)

            if (cardLines.any { w -> MISSION_REJECT_WORDS.any { w.lowercase(Locale.ROOT).contains(it) } }) {
                continue
            }

            val hasAchieved = cardLines.any { w ->
                MISSION_ACHIEVED_TOKENS.any { tok -> w.contains(tok) }
            }
            val hasMissionType = cardLines.any { w ->
                w.contains("미션") || w.contains("프로모션") || w.contains("추가배달료") ||
                    w.contains("추가 배달료") || w.contains("보상") || w.contains("피크") || w.contains("우천")
            }
            if (!hasAchieved) continue
            if (platform == "coupang" && !hasMissionType) continue

            val amount = WON_REGEX.find(lines[amtIdx])?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
                ?: continue

            val workDate = extractDateFromWindow(cardLines)
                ?: if (screenHasTodayHint) LocalDate.now().toString() else extractDateFromWindow(lines.take(10))
                ?: continue

            val title = cardLines.firstOrNull { w ->
                val trimmed = w.trim()
                trimmed.length in 2..32 &&
                    !WON_REGEX.containsMatchIn(trimmed) &&
                    !BOILERPLATE_PHRASES.any { trimmed.contains(it) } &&
                    !MISSION_PURE_STATUS.contains(trimmed) &&
                    (trimmed.contains("미션") || trimmed.contains("프로모션") || trimmed.contains("피크") ||
                        trimmed.contains("추가") || trimmed.contains("우천") || trimmed.contains("보상"))
            } ?: defaultTitle

            val baseKey = "mission|$platform|$workDate|$amount"
            val ordinal = (ordinalCounter[baseKey] ?: 0) + 1
            ordinalCounter[baseKey] = ordinal
            val claimKey = "$baseKey|#$ordinal"

            results.add(ParsedMissionEntry(platform, workDate, amount, title, claimKey))
        }
        return results
    }

    private fun isSettlementScreen(lines: List<String>): Boolean {
        return lines.any { l ->
            SETTLEMENT_SCREEN_TOKENS.any { tok -> l.contains(tok) }
        }
    }

    private fun looksLikeMissionScreen(lines: List<String>): Boolean {
        if (isSettlementScreen(lines)) return false
        if (lines.contains("지도") && lines.contains("NAVER")) return false
        return lines.any { l ->
            l.contains("배달미션") || l.contains("오늘미션") || l.contains("오늘 미션") ||
                l.contains("미션 내역") || l.contains("완료된 미션") || l.contains("지난 미션") ||
                l.contains("종료된 미션") || l.contains("프로모션 내역") ||
                l.contains("미션 보상") || l.contains("2주 이내 미션")
        }
    }

    private fun extractDateFromWindow(lines: List<String>): String? {
        val today = LocalDate.now()
        for (line in lines) {
            BAEMIN_ITEM_YEAR_REGEX.find(line)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val d = m.groupValues[3].toIntOrNull()
                if (y != null && mo in 1..12 && d in 1..31) {
                    val parsed = runCatching { LocalDate.of(y, mo!!, d!!) }.getOrNull()
                    if (parsed != null && !parsed.isAfter(today)) return parsed.toString()
                }
            }
            BAEMIN_DATE_REGEX.find(line)?.let { m ->
                val mo = m.groupValues[1].toIntOrNull()
                val d = m.groupValues[2].toIntOrNull()
                if (mo in 1..12 && d in 1..31) {
                    val y = inferYear(mo!!, d!!)
                    val parsed = runCatching { LocalDate.of(y, mo, d) }.getOrNull()
                    if (parsed != null && !parsed.isAfter(today)) return parsed.toString()
                }
            }
            SLASH_DATE_REGEX.find(line)?.let { m ->
                val mo = m.groupValues[1].toIntOrNull()
                val d = m.groupValues[2].toIntOrNull()
                if (mo in 1..12 && d in 1..31) {
                    val y = inferYear(mo!!, d!!)
                    val parsed = runCatching { LocalDate.of(y, mo, d) }.getOrNull()
                    if (parsed != null && !parsed.isAfter(today)) return parsed.toString()
                }
            }
            DOT_DATE_REGEX.find(line)?.let { m ->
                val mo = m.groupValues[1].toIntOrNull()
                val d = m.groupValues[2].toIntOrNull()
                if (mo in 1..12 && d in 1..31) {
                    val y = inferYear(mo!!, d!!)
                    val parsed = runCatching { LocalDate.of(y, mo, d) }.getOrNull()
                    if (parsed != null && !parsed.isAfter(today)) return parsed.toString()
                }
            }
        }
        if (lines.any { it.contains("오늘") || it.contains("금일") }) {
            return today.toString()
        }
        if (lines.any { it.contains("어제") }) {
            return today.minusDays(1).toString()
        }
        return null
    }

    private fun inferYear(month: Int, day: Int): Int {
        val today = LocalDate.now()
        val candidate = runCatching { LocalDate.of(today.year, month, day) }.getOrNull()
            ?: return today.year
        return if (candidate.isAfter(today)) today.year - 1 else today.year
    }

    private fun collectVisibleTextAndCtas(
        node: AccessibilityNodeInfo?,
        outLines: MutableList<String>,
        outCtas: MutableList<CtaCandidate>,
        depth: Int,
        screenH: Int,
        ancestorEnabled: Boolean,
        ancestorClickable: Boolean,
        ancestorInBaeminCta: Boolean,
        ancestorSelected: Boolean,
        stats: IntArray
    ) {
        if (node == null || depth > 64 || stats[0] >= 2500 || outLines.size >= 240) return
        stats[0] += 1
        if (depth > stats[1]) stats[1] = depth
        val enabled = ancestorEnabled && node.isEnabled
        val clickable = ancestorClickable || node.isClickable
        val selected = ancestorSelected || node.isSelected || node.isChecked

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val display = if (text.isNotBlank()) text else desc
        val inBaeminCta = ancestorInBaeminCta ||
            desc == "ai-mode-delivery-status-cta-button" ||
            desc.contains("delivery-status-cta", ignoreCase = true) ||
            desc.contains("delivery_status_cta", ignoreCase = true)

        if (stats.size >= 3 && selected) {
            when (display) {
                "오늘" -> stats[2] = stats[2] or 1
                "어제" -> stats[2] = stats[2] or 2
            }
        }

        if (text.isNotBlank()) {
            val cleaned = text.replace("\n", " ").replace(Regex("\\s+"), " ").take(120)
            if (outLines.lastOrNull() != cleaned) outLines.add(cleaned)
        } else if (desc.isNotBlank()) {
            val cleaned = desc.replace("\n", " ").replace(Regex("\\s+"), " ").take(120)
            if (outLines.lastOrNull() != cleaned) outLines.add("[desc] $cleaned")
        }

        if (display.isNotBlank() && outCtas.size < 16) {
            val kind = classifyCtaText(display)
            if (kind != null) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (inBaeminCta) {
                    outCtas.add(
                        CtaCandidate(
                            kind = kind,
                            label = display.replace("\n", " ").take(24),
                            bottomY = rect.bottom.takeIf { it > 0 } ?: screenH,
                            topY = rect.top,
                            clickable = true,
                            isPrimaryContainer = true
                        )
                    )
                } else if (node.isVisibleToUser && (enabled || kind == CtaKind.PICKUP_COMPLETE)) {
                    val isVisibleArea = rect.bottom <= 0 || rect.bottom > (screenH * 0.15).toInt()
                    val isBottomZone = rect.bottom > 0 && rect.top >= (screenH * 0.35).toInt()
                    val isSlideText = display.replace(Regex("\\s+"), "").contains("밀어서")
                    if (isVisibleArea && (isBottomZone || clickable || isSlideText)) {
                        outCtas.add(
                            CtaCandidate(
                                kind = kind,
                                label = display.replace("\n", " ").take(24),
                                bottomY = rect.bottom,
                                topY = rect.top,
                                clickable = clickable,
                                isPrimaryContainer = false
                            )
                        )
                    }
                }
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            try {
                collectVisibleTextAndCtas(child, outLines, outCtas, depth + 1, screenH, enabled, clickable, inBaeminCta, selected, stats)
            } finally {
                child.recycle()
            }
        }
    }

    companion object {
        private const val PKG_BAEMIN = "com.woowahan.bros"
        private const val PKG_COUPANG = "com.coupang.mobile.eats.courier"
        private const val ENDPOINT_SCREEN_SYNC = "/api/webhook/screen-sync"
        private const val ENDPOINT_MISSION = "/api/webhook/mission"
        private const val ENDPOINT_ACTIVITY_LOGS = "/api/webhook/activity-logs"

        private val BAEMIN_DATE_REGEX = Regex("""(\d{1,2})\s*월\s*(\d{1,2})\s*일""")
        private val BAEMIN_ITEM_YEAR_REGEX = Regex("""(20\d{2})[.\-/]\s*(\d{1,2})[.\-/]\s*(\d{1,2})""")
        private val SLASH_DATE_REGEX = Regex("""(?<!\d)(\d{1,2})/(\d{1,2})(?!\d)""")
        private val DOT_DATE_REGEX = Regex("""(?<!\d)(\d{1,2})\.\s*(\d{1,2})(?!\d)""")
        private val COUNT_REGEX = Regex("""(\d+)\s*건""")
        private val WON_REGEX = Regex("""([\d,]+)\s*원""")
        private val COUPANG_DAILY_REGEX =
            Regex("""(\d{1,2})/(\d{1,2})\s+[월화수목금토일]\s+배달\s+(\d+)\s*건\s+([\d,]+)\s*원""")
        private val COUPANG_MAP_WON_REGEX = Regex("""([\d,]+)\s*[￦₩]""")
        private val COUPANG_INLINE_OFFER_REGEX = Regex("""^(\d{1,3}(?:,\d{3})+|\d{4,6})\s*원\s*[|·•/]\s*\d+(?:\.\d+)?\s*k?m""")
        private val ORDER_CODE_REGEX = Regex("""^[A-Z0-9]{5,8}$""")
        private val SHORT_ORDER_SUFFIX_REGEX = Regex("""^[A-Z0-9]{3,6}$""")

        private val STRICT_NON_RIDE_HEADERS = setOf(
            "배달내역", "마이페이지", "정산내역", "정산 내역", "배달미션",
            "내 수입", "일별 배달 수수료", "상세 수입 내역", "배달기록",
            "운행시간", "명세서 발급", "공지", "이벤트 및 공지사항",
            "친구초대", "보험관리", "문의내역", "약관 및 정책", "설정"
        )
        private val NON_RIDE_SCREEN_MARKERS = listOf(
            "배달내역", "마이페이지", "내 수입", "일별 배달 수수료", "상세 수입 내역", "완료 시간",
            "정산내역", "정산 내역",
            "배달미션", "오늘미션", "오늘 미션", "미션 내역", "프로모션", "공지사항", "친구초대"
        )
        private val DELIVER_DONE_BANNERS = listOf(
            "전달 완료 되었", "전달완료 되었", "전달 완료되었", "전달완료되었",
            "배달 완료 되었", "배달완료 되었", "배달 완료되었", "배달완료되었",
            "전달이 완료", "배달이 완료",
            "전달을 완료했", "배달을 완료했", "전달을 완료하였", "배달을 완료하였",
            "전달 완료했", "배달 완료했", "수고하셨습니다"
        )
        private val DELIVERING_STATUS_MARKERS = listOf(
            "고객님께 배달중", "고객님께 배달 중", "고객에게 배달중", "고객에게 배달 중",
            "고객님께 이동중", "고객님께 이동 중", "전달지로 이동", "배달지로 이동",
            "고객님께 전달해주", "음식을 전달해주", "상품을 전달해주"
        )
        private val COOK_WAIT_STATUS_MARKERS = listOf(
            "조리중", "조리 중", "조리대기", "조리 대기", "픽업 대기", "픽업대기",
            "음식 준비중", "음식 준비 중", "매장 도착 완료", "가게 도착 완료", "픽업지 도착 완료",
            "조리 완료 예정", "조리완료 예정",
            "음식을 픽업해주세요", "상품을 픽업해주세요", "가게에서 픽업해주세요", "매장에서 픽업해주세요",
            "QR코드를 스캔", "QR 코드를 스캔", "QR코드 스캔", "QR 스캔", "바코드를 스캔", "바코드 스캔"
        )
        private val OFFER_BUTTON_EXACT_LINES = setOf(
            "모두 거절", "모두 수락", "배차 거절", "배차거절", "배차 수락", "배차수락",
            "콜 거절", "콜거절", "콜 수락", "콜수락", "거절하기", "수락하기",
            "즉시배정", "신규배달",
            "배정받은 배달이 없습니다.", "배정받은 배달이 없습니다",
            "현재 대기 중인 배달이 없어요.", "현재 대기 중인 배달이 없어요"
        )
        private val ACTIVE_ORDER_EXACT_LINES = setOf(
            "주문정보", "주문번호", "주문 번호", "주문금액", "가게명", "메뉴금액",
            "고객 요청사항", "고객요청사항", "픽업지", "전달지", "픽업지로 이동해주세요",
            "배달 사진 촬영", "전달 사진 촬영", "배달목록", "배달 방법",
            "고객님께 배달중", "고객님께 배달 중"
        )
        private val WAITING_SCREEN_MARKERS = listOf(
            "배차를 받아보세요", "바쁨 지역으로 이동", "새로운 대기배달", "가까운 배차를 찾고", "배차를 찾고 있",
            "신규배차를 켜고", "온라인 상태입니다", "가까운 주문을 찾는 중", "더 넓은 지역에서 찾는 중", "대기 주문 탭", "배달을 시작해보세요",
            "대기 주문은 온라인 상태에서만", "운행종료됨", "안전모를 착용해주세요",
            "배차 대기", "배차대기", "배달 대기", "배달대기", "콜 대기", "콜대기",
            "배차를 기다리", "배달을 기다리", "새로운 배달을 찾", "신규 배차 대기", "배달 수락 대기"
        )

        private val SETTLEMENT_SCREEN_TOKENS = listOf(
            "정산내역", "정산 내역", "정산상세", "정산 상세", "정산명세", "정산 명세", "정산서",
            "지급내역", "지급 내역", "원천징수", "고용보험", "산재보험", "공제합계", "실지급액",
            "지급계좌", "입금계좌"
        )
        private val STRICT_SETTLEMENT_TOKENS = listOf(
            "정산상세", "정산 상세", "정산명세", "정산 명세", "정산서",
            "지급내역", "지급 내역", "원천징수", "고용보험", "산재보험", "공제합계", "실지급액",
            "지급계좌", "입금계좌"
        )
        private val MISSION_ACHIEVED_TOKENS = listOf(
            "달성 완료", "달성완료", "지급 완료", "지급완료", "미션 달성", "미션 성공",
            "보상 지급", "지급됨", "획득 완료", "달성", "성공"
        )
        private val MISSION_REJECT_WORDS = listOf(
            "최대", "친구초대", "친구랑", "초대", "진행중", "진행 중",
            "남았", "남음", "도전", "미달성", "실패", "만료", "더 배달", "취소", "받는 법", "예정", "달성 시",
            "정산", "실지급", "지급액", "공제", "원천징수", "보험료", "입금", "계좌", "배달료", "배달비", "수수료"
        )
        private val BOILERPLATE_PHRASES = listOf(
            "조회할 수 있습니다", "이내", "기준", "안내", "확인하세요", "유의사항", "자세히", "더보기"
        )
        private val MISSION_PURE_STATUS = setOf(
            "달성", "달성 완료", "달성완료", "성공", "미션 성공", "미션 달성", "지급", "지급 완료", "지급완료", "완료"
        )

        private const val DUMP_FILE_NAME = "accessibility_diag_dumps.txt"
        private const val MAX_FILE_BYTES = 48 * 1024
        private const val PREF_NAME = "rider_diag_prefs"
        private const val KEY_DIAG_ENABLED = "diag_dump_enabled"
        private const val KEY_BAEMIN_MAP_DATE = "baemin_map_today_date"
        private const val KEY_BAEMIN_MAP_PAY = "baemin_map_today_pay"
        private const val KEY_BAEMIN_LIVE_DATE = "baemin_live_today_date"
        private const val KEY_BAEMIN_LIVE_COUNT = "baemin_live_today_count"
        private const val KEY_BAEMIN_LIVE_PAY = "baemin_live_today_pay"

        @Volatile
        private var activeInstance: WeakReference<RiderAccessibilityService>? = null

        @Volatile
        var lastServerSyncAtMs: Long = 0L
            private set

        fun notifyServerSynced() {
            lastServerSyncAtMs = System.currentTimeMillis()
        }

        fun requestImmediatePhaseScan() {
            Handler(Looper.getMainLooper()).post {
                runCatching { activeInstance?.get()?.scanCurrentWindowForPhase() }
            }
        }

        fun currentCookWaitInfo(): Pair<String, String> {
            val inst = activeInstance?.get() ?: return "" to ""
            return inst.cookWaitStoreName to inst.cookWaitOrderCode
        }

        fun isDiagModeEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_DIAG_ENABLED, false)
        }

        fun setDiagModeEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DIAG_ENABLED, enabled)
                .apply()
        }

        @Synchronized
        fun appendDump(context: Context, block: String) {
            val file = File(context.filesDir, DUMP_FILE_NAME)
            val existing = if (file.exists()) runCatching { file.readText() }.getOrDefault("") else ""
            val combined = block + "\n" + existing
            val trimmed = if (combined.length > MAX_FILE_BYTES) {
                combined.substring(0, MAX_FILE_BYTES)
            } else {
                combined
            }
            runCatching { file.writeText(trimmed) }
        }

        @Synchronized
        fun readDumps(context: Context): String {
            val file = File(context.filesDir, DUMP_FILE_NAME)
            if (!file.exists()) return ""
            return runCatching { file.readText() }.getOrDefault("")
        }

        @Synchronized
        fun clearDumps(context: Context) {
            val file = File(context.filesDir, DUMP_FILE_NAME)
            if (file.exists()) runCatching { file.delete() }
        }
    }
}
