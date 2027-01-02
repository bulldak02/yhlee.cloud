package cloud.yhlee.ledger

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

enum class RidePhase(val label: String, val colorHex: String) {
    IDLE("운행 대기", "#64748B"),
    WAIT_CALL("콜대기", "#38BDF8"),
    WAIT_COOK("조리대기", "#F59E0B"),
    DELIVERING("배달중", "#34D399"),
    PAUSED("휴식", "#94A3B8")
}

data class RideMarker(
    val type: String, // "pickup", "deliver", "camera"
    val lat: Double,
    val lng: Double,
    val label: String,
    val tsMs: Long,
    val platform: String = "",
    val seq: Int = 0,
    val cookSec: Long = 0L,
    val trackIdx: Int = -1
)

data class PickupLegDistance(
    val legKm: Double = -1.0,
    val totalKm: Double = -1.0,
    val legLabel: String = "",
    val pickupCount: Int = 0,
    val legDurationSec: Long = -1L,
    val totalDurationSec: Long = -1L,
    val orderCode: String = "",
    val orderDistanceKm: Double = -1.0,
    val orderDurationSec: Long = -1L
)

data class PhaseHintOutcome(
    val changed: Boolean,
    val pickedUp: Boolean = false,
    val cookWaitSec: Long = 0L,
    val delivered: Boolean = false,
    val completedOrders: Int = 0,
    val batchDistanceKm: Double = -1.0,
    val batchOrders: Int = 0,
    val legDistanceKm: Double = -1.0,
    val legLabel: String = "",
    val isBatchFinal: Boolean = true,
    val legDurationSec: Long = -1L,
    val batchDurationSec: Long = -1L,
    val orderCode: String = "",
    val orderDistanceKm: Double = -1.0,
    val orderDurationSec: Long = -1L,
    val cycleCompleted: Boolean = false,
    val cycleSeq: Int = 0,
    val cycleOrders: Int = 0,
    val cycleRemaining: Int = 0,
    val cycleDistanceKm: Double = -1.0,
    val cycleDurationSec: Long = -1L,
    val cycleCookWaitSec: Long = 0L,
    val cycleNextAnchored: Boolean = false,
    val cycleStartClock: String = ""
)

data class CycleFeeStatus(
    val actualFeeWon: Int = 0,
    val expectedFeeWon: Int = 0,
    val diffWon: Int = 0,
    val isMismatch: Boolean = false,
    val shouldPlaySiren: Boolean = false
)

data class LiveRideSnapshot(
    val isRunning: Boolean,
    val phase: RidePhase,
    val phaseElapsedSec: Long,
    val lastSwitchSource: String,
    val startedAtText: String,
    val durationSec: Long,
    val waitCallSec: Long,
    val waitCookSec: Long,
    val deliveringSec: Long,
    val distanceKm: Double,
    val completedOrders: Int,
    val currentSpeedKmh: Int,
    val lastLat: Double?,
    val lastLng: Double?,
    val nearestCameraLabel: String,
    val nearestCameraDistM: Int,
    val nearestCameraSpeed: Int,
    val todayTotalWon: Long = 0L,
    val todayDeliveries: Int = 0
)

/**
 * 운행 타이머·GPS·접근성 상태감지·플로팅 HUD·메인 화면 간 실시간 공유 상태 버스.
 */
object RideStateBus {
    private const val MAX_IN_MEMORY_TRACK_POINTS = 10_000
    private const val MAX_EXPORT_TRACK_POINTS = 2_400
    private const val MAX_MARKERS = 800

    private val lock = Any()

    @Volatile
    var isRunning: Boolean = false
        private set

    private var phase: RidePhase = RidePhase.IDLE
    private var phaseElapsedSec: Long = 0L
    private var lastSwitchSource: String = "시작"
    private var startedWorkDate: String = ""
    private var startedAtText: String = ""
    private var durationSec: Long = 0L
    private var waitCallSec: Long = 0L
    private var waitCookSec: Long = 0L
    private var currentCookOrderElapsedSec: Long = 0L
    private var cookWaitFiveMinAlerted: Boolean = false
    private var todaySummaryDate: String = ""
    private var syncedTodayWon: Long = 0L
    private var syncedTodayDeliveries: Int = 0
    private var localDeltaSinceSyncWon: Long = 0L
    private var lastLocalFeeAddedAtMs: Long = 0L
    private var deliveringSec: Long = 0L
    private var distanceKm: Double = 0.0
    private var completedOrders: Int = 0
    private var currentSpeedKmh: Int = 0
    private var lastLat: Double? = null
    private var lastLng: Double? = null
    private var nearestCameraLabel: String = ""
    private var nearestCameraDistM: Int = -1
    private var nearestCameraSpeed: Int = 50
    private var lastOrderIncrementMs: Long = 0L
    private var lastPickupEventMs: Long = 0L
    private var lastPhaseSwitchMs: Long = 0L
    private var lastManualSwitchMs: Long = 0L
    private var lastButtonClickMs: Long = 0L
    private var lastButtonClickFromPhase: RidePhase? = null
    private enum class BatchMilestone { NONE, CALL, PICKUP, DELIVER }
    private data class TrackedOrder(
        val orderKey: String,
        val platform: String,
        val displayCode: String,
        val firstSeenKm: Double,
        val firstSeenDurationSec: Long,
        var pickedUp: Boolean = false,
        var pickedUpKm: Double = -1.0,
        var pickedUpDurationSec: Long = -1L,
        var storeName: String = ""
    )

    private var pickedUpCurrentOrder: Boolean = false
    private var activeOrderPlatform: String = ""
    private var batchActive: Boolean = false
    private var batchStartDistanceKm: Double = 0.0
    private var batchLegStartDistanceKm: Double = 0.0
    private var batchElapsedSec: Long = 0L
    private var batchLegMoveSec: Long = 0L
    private var batchLegElapsedSec: Long = 0L
    private var batchLastMilestone: BatchMilestone = BatchMilestone.NONE
    private var batchPickupCount: Int = 0
    private var batchCompletedOrders: Int = 0
    private var batchAcceptedAtMs: Long = 0L
    private var pickupSeq: Int = 0
    private var deliverSeq: Int = 0
    private val recordedCompletionKeys = LinkedHashSet<String>()
    private val trackedOrders = LinkedHashMap<String, TrackedOrder>()

    // 콜 수락 → 픽업(중간 추가 픽업 합류) → 전체 완료 사이클 추적
    // - 중간 픽업 합류 시: 앞에 먼저 시작한 콜 시작점(cycleStartKm/Sec) 유지 + 건수 합산
    // - 후속 콜(앞 건 모두 완료 후 진행): 앞 건을 다 완료한 지점/시각을 다음 사이클 시작점으로 자동 앵커링
    private var cycleActive: Boolean = false
    private var cycleSeq: Int = 0
    private var cycleStartKm: Double = 0.0
    private var cycleStartDurationSec: Long = 0L
    private var cycleStartWaitCookSec: Long = 0L
    private var cycleLoggedCookWaitSec: Long = 0L
    private var cycleStartClockText: String = ""
    private data class AcceptedOfferFee(
        val platform: String,
        val feeWon: Int,
        val totalOrders: Int,
        var remainingPickups: Int,
        val acceptedAtMs: Long
    )

    private var cycleInBagCount: Int = 0
    private var cycleDeliveredCount: Int = 0
    private var cyclePendingNextStart: Boolean = false
    private var cycleFeeWon: Int = 0
    private var cycleExpectedFeeWon: Int = 0
    private var cycleExpectedOrders: Int = 0
    private var cycleFeeKnownCount: Int = 0
    private var cycleExpectedInvalidated: Boolean = false
    private var lastCompletedCycleSeq: Int = 0
    private var lastCompletedCycleFeeWon: Int = 0
    private var lastCompletedCycleExpectedFeeWon: Int = 0
    private var lastCompletedCycleExpectedOrders: Int = 0
    private var lastCompletedCycleOrders: Int = 0
    private var lastCompletedCycleFeeKnownCount: Int = 0
    private var lastCompletedCycleInvalidated: Boolean = false
    private var lastAlertedMismatchCycleSeq: Int = 0
    private val deferredOfferFees = ArrayDeque<AcceptedOfferFee>()

    private fun currentClockHHmm(): String =
        SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())

    private fun pruneStaleDeferredOffersLocked(nowMs: Long = System.currentTimeMillis()) {
        while (deferredOfferFees.isNotEmpty() && nowMs - deferredOfferFees.first().acceptedAtMs > 45 * 60_000L) {
            deferredOfferFees.removeFirst()
        }
    }

    private fun absorbOneDeferredOfferIntoCycleLocked() {
        pruneStaleDeferredOffersLocked()
        val head = deferredOfferFees.firstOrNull() ?: return
        if (head.totalOrders > 0) {
            val baseCommitted = maxOf(cycleExpectedOrders, cycleDeliveredCount + cycleInBagCount)
            cycleExpectedOrders = baseCommitted + head.totalOrders
            if (head.feeWon > 0) {
                if (cycleExpectedFeeWon > 0) {
                    cycleExpectedFeeWon += head.feeWon
                } else {
                    cycleExpectedInvalidated = true
                }
            } else if (cycleExpectedFeeWon > 0) {
                cycleExpectedInvalidated = true
            }
        }
        if (head.remainingPickups > 1) {
            deferredOfferFees.removeFirst()
            deferredOfferFees.addFirst(AcceptedOfferFee(head.platform, 0, 0, head.remainingPickups - 1, head.acceptedAtMs))
        } else {
            deferredOfferFees.removeFirst()
        }
    }

    private fun drainDeferredOffersIntoNewCycleLocked() {
        pruneStaleDeferredOffersLocked()
        var sumFee = 0
        var sumOrders = 0
        var missingFee = false
        while (deferredOfferFees.isNotEmpty()) {
            val item = deferredOfferFees.removeFirst()
            if (item.totalOrders > 0) {
                sumOrders += item.totalOrders
                if (item.feeWon > 0) {
                    sumFee += item.feeWon
                } else {
                    missingFee = true
                }
            }
        }
        cycleExpectedFeeWon = if (missingFee) 0 else sumFee
        cycleExpectedOrders = sumOrders
        cycleExpectedInvalidated = missingFee
    }

    private fun ensureCycleStartedLocked() {
        if (!cycleActive) {
            cycleActive = true
            cycleStartKm = distanceKm
            cycleStartDurationSec = durationSec
            cycleStartWaitCookSec = waitCookSec
            cycleLoggedCookWaitSec = 0L
            cycleStartClockText = currentClockHHmm()
            cycleInBagCount = 0
            cycleDeliveredCount = 0
            cyclePendingNextStart = false
            cycleFeeWon = 0
            cycleExpectedFeeWon = 0
            cycleExpectedOrders = 0
            cycleFeeKnownCount = 0
            cycleExpectedInvalidated = false
        }
    }

    private fun anchorNextFollowUpCycleLocked() {
        cycleActive = true
        cycleStartKm = distanceKm
        cycleStartDurationSec = durationSec
        cycleStartWaitCookSec = waitCookSec
        cycleLoggedCookWaitSec = 0L
        cycleStartClockText = currentClockHHmm()
        cycleInBagCount = 0
        cycleDeliveredCount = 0
        cyclePendingNextStart = true
        cycleFeeWon = 0
        cycleExpectedOrders = 0
        cycleFeeKnownCount = 0
        cycleExpectedInvalidated = false
        drainDeferredOffersIntoNewCycleLocked()
    }

    private fun resetCycleLocked() {
        cycleActive = false
        cycleStartKm = 0.0
        cycleStartDurationSec = 0L
        cycleStartWaitCookSec = 0L
        cycleLoggedCookWaitSec = 0L
        cycleStartClockText = ""
        cycleInBagCount = 0
        cycleDeliveredCount = 0
        cyclePendingNextStart = false
        cycleFeeWon = 0
        cycleExpectedFeeWon = 0
        cycleExpectedOrders = 0
        cycleFeeKnownCount = 0
        cycleExpectedInvalidated = false
        deferredOfferFees.clear()
    }

    fun recordPickupCookWaitForCycle(cookWaitSec: Long) = synchronized(lock) {
        if (!isRunning || cookWaitSec <= 0L) return@synchronized
        ensureCycleStartedLocked()
        cycleLoggedCookWaitSec += cookWaitSec.coerceAtMost(3_600L)
    }

    private fun ensureTodaySummaryDateLocked(today: String) {
        if (todaySummaryDate != today) {
            todaySummaryDate = today
            syncedTodayWon = 0L
            syncedTodayDeliveries = 0
            localDeltaSinceSyncWon = 0L
            lastLocalFeeAddedAtMs = 0L
        }
    }

    fun updateTodaySummary(
        dateStr: String,
        netWon: Long,
        deliveries: Int,
        fetchStartedAtMs: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        val today = dateStr.ifBlank { LocalDate.now().toString() }
        ensureTodaySummaryDateLocked(today)
        val safeNet = netWon.coerceAtLeast(0L)
        val safeDel = deliveries.coerceAtLeast(0)
        val prevEffective = syncedTodayWon + localDeltaSinceSyncWon
        syncedTodayWon = safeNet
        syncedTodayDeliveries = safeDel
        if (fetchStartedAtMs >= lastLocalFeeAddedAtMs || safeNet >= prevEffective) {
            localDeltaSinceSyncWon = 0L
        }
    }

    private fun addLiveDeliveryFeeLocked(feeWon: Int) {
        if (feeWon <= 0) return
        val today = LocalDate.now().toString()
        ensureTodaySummaryDateLocked(today)
        localDeltaSinceSyncWon += feeWon.toLong()
        lastLocalFeeAddedAtMs = System.currentTimeMillis()
    }

    fun recordDeliveryFeeForCycle(feeWon: Int, isCompletedCycle: Boolean, completedCycleSeq: Int): CycleFeeStatus = synchronized(lock) {
        val add = feeWon.coerceAtLeast(0)
        if (add > 0) addLiveDeliveryFeeLocked(add)
        if (isCompletedCycle) {
            if (completedCycleSeq > 0 && completedCycleSeq == lastCompletedCycleSeq) {
                if (add > 0) {
                    lastCompletedCycleFeeWon += add
                    lastCompletedCycleFeeKnownCount += 1
                }
                val actual = lastCompletedCycleFeeWon
                val ordersMatched = lastCompletedCycleExpectedOrders > 0 &&
                    lastCompletedCycleExpectedOrders == lastCompletedCycleOrders
                val expected = if (lastCompletedCycleInvalidated || !ordersMatched) 0 else lastCompletedCycleExpectedFeeWon
                val allKnown = lastCompletedCycleOrders > 0 &&
                    lastCompletedCycleFeeKnownCount >= lastCompletedCycleOrders &&
                    ordersMatched
                val mismatch = allKnown && expected > 0 && actual > 0 && actual != expected
                val shouldSiren = mismatch && lastAlertedMismatchCycleSeq != completedCycleSeq
                if (shouldSiren) {
                    lastAlertedMismatchCycleSeq = completedCycleSeq
                }
                return@synchronized CycleFeeStatus(
                    actualFeeWon = actual,
                    expectedFeeWon = expected,
                    diffWon = if (mismatch) actual - expected else 0,
                    isMismatch = mismatch,
                    shouldPlaySiren = shouldSiren
                )
            }
            return@synchronized CycleFeeStatus(actualFeeWon = add)
        }
        if (add > 0) {
            cycleFeeWon += add
            cycleFeeKnownCount += 1
        }
        CycleFeeStatus(
            actualFeeWon = cycleFeeWon,
            expectedFeeWon = if (cycleExpectedInvalidated) 0 else cycleExpectedFeeWon
        )
    }

    fun getCycleFeeStatus(isCompletedCycle: Boolean, completedCycleSeq: Int): CycleFeeStatus = synchronized(lock) {
        if (isCompletedCycle) {
            if (completedCycleSeq > 0 && completedCycleSeq == lastCompletedCycleSeq) {
                val actual = lastCompletedCycleFeeWon
                val ordersMatched = lastCompletedCycleExpectedOrders > 0 &&
                    lastCompletedCycleExpectedOrders == lastCompletedCycleOrders
                val expected = if (lastCompletedCycleInvalidated || !ordersMatched) 0 else lastCompletedCycleExpectedFeeWon
                val allKnown = lastCompletedCycleOrders > 0 &&
                    lastCompletedCycleFeeKnownCount >= lastCompletedCycleOrders &&
                    ordersMatched
                val mismatch = allKnown && expected > 0 && actual > 0 && actual != expected
                return@synchronized CycleFeeStatus(
                    actualFeeWon = actual,
                    expectedFeeWon = expected,
                    diffWon = if (mismatch) actual - expected else 0,
                    isMismatch = mismatch,
                    shouldPlaySiren = false
                )
            }
            return@synchronized CycleFeeStatus()
        }
        CycleFeeStatus(
            actualFeeWon = cycleFeeWon,
            expectedFeeWon = if (cycleExpectedInvalidated) 0 else cycleExpectedFeeWon
        )
    }

    private fun formatDisplayOrderCode(rawOrderCode: String): String {
        val t = rawOrderCode.trim()
        if (t.isBlank() || t.startsWith("store:", ignoreCase = true)) return ""
        val short = if (t.contains('-')) t.substringAfterLast('-').trim() else t
        return short.ifBlank { t }.take(12)
    }

    private fun makeOrderKey(platformLabel: String, rawOrderCode: String): String {
        val t = rawOrderCode.trim()
        if (t.isBlank() || t.startsWith("store:", ignoreCase = true)) return ""
        return "${platformLabel.trim()}|$t"
    }

    fun noteOrderSeen(platformLabel: String, rawOrderCode: String, storeName: String = "") = synchronized(lock) {
        if (!isRunning) return@synchronized
        val key = makeOrderKey(platformLabel, rawOrderCode)
        if (key.isEmpty()) return@synchronized
        val disp = formatDisplayOrderCode(rawOrderCode)
        if (disp.isEmpty()) return@synchronized
        val cleanStore = storeName.trim()
        val existing = trackedOrders[key]
        if (existing != null) {
            if (cleanStore.isNotBlank() && existing.storeName.isBlank()) {
                existing.storeName = cleanStore
            }
            return@synchronized
        }
        val useBatchOrigin = batchActive && batchPickupCount == 0 && trackedOrders.isEmpty()
        val startKm = if (useBatchOrigin) batchStartDistanceKm else distanceKm
        val startDur = if (useBatchOrigin) (durationSec - batchElapsedSec).coerceAtLeast(0L) else durationSec
        if (trackedOrders.size >= 30) {
            val it = trackedOrders.entries.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
        trackedOrders[key] = TrackedOrder(
            orderKey = key,
            platform = platformLabel.trim(),
            displayCode = disp,
            firstSeenKm = startKm,
            firstSeenDurationSec = startDur,
            storeName = cleanStore
        )
    }

    fun removeTrackedOrder(platformLabel: String, rawOrderCode: String) = synchronized(lock) {
        val key = makeOrderKey(platformLabel, rawOrderCode)
        if (key.isNotEmpty()) trackedOrders.remove(key)
        cycleExpectedInvalidated = true
        cycleExpectedFeeWon = 0
        cycleExpectedOrders = 0
    }

    private fun beginBatchLocked(fromCallAccept: Boolean) {
        batchActive = true
        batchStartDistanceKm = distanceKm
        batchLegStartDistanceKm = distanceKm
        batchElapsedSec = 0L
        batchLegMoveSec = 0L
        batchLegElapsedSec = 0L
        batchLastMilestone = BatchMilestone.CALL
        batchPickupCount = 0
        batchCompletedOrders = 0
        batchAcceptedAtMs = if (fromCallAccept) System.currentTimeMillis() else 0L
        ensureCycleStartedLocked()
    }

    private fun resetBatchLocked() {
        batchActive = false
        batchStartDistanceKm = 0.0
        batchLegStartDistanceKm = 0.0
        batchElapsedSec = 0L
        batchLegMoveSec = 0L
        batchLegElapsedSec = 0L
        batchLastMilestone = BatchMilestone.NONE
        batchPickupCount = 0
        batchCompletedOrders = 0
        batchAcceptedAtMs = 0L
        trackedOrders.clear()
        resetCycleLocked()
    }

    private fun recordPickupMilestoneLocked(
        platformLabel: String = "",
        rawOrderCode: String = "",
        storeName: String = ""
    ): PickupLegDistance {
        if (!batchActive) {
            beginBatchLocked(fromCallAccept = false)
        }
        val legKm = (distanceKm - batchLegStartDistanceKm).coerceAtLeast(0.0)
        val totalKm = (distanceKm - batchStartDistanceKm).coerceAtLeast(0.0)
        val legDurSec = when {
            batchLegMoveSec > 0L -> batchLegMoveSec
            legKm >= 0.05 && batchLegElapsedSec > 0L -> batchLegElapsedSec
            else -> 0L
        }
        val totalDurSec = batchElapsedSec.coerceAtLeast(legDurSec)
        val label = when (batchLastMilestone) {
            BatchMilestone.PICKUP -> "픽업→픽업"
            BatchMilestone.DELIVER -> "배달→픽업"
            BatchMilestone.CALL, BatchMilestone.NONE -> "콜→픽업"
        }

        // 주문번호별 픽업 기준점 스탬프(배달 완료 시 '픽업→완료' 계산용) + 접수→픽업 집계
        var outOrderCode = formatDisplayOrderCode(rawOrderCode)
        var outOrderKm = -1.0
        var outOrderDurSec = -1L
        val key = makeOrderKey(platformLabel, rawOrderCode)
        val cleanStore = storeName.trim()
        if (key.isNotEmpty() && outOrderCode.isNotEmpty()) {
            val existing = trackedOrders[key]
            val entry = if (existing != null) {
                if (cleanStore.isNotBlank() && existing.storeName.isBlank()) existing.storeName = cleanStore
                existing
            } else {
                val initKm = if (batchPickupCount == 0) batchStartDistanceKm else batchLegStartDistanceKm
                val initDur = if (batchPickupCount == 0) {
                    (durationSec - batchElapsedSec).coerceAtLeast(0L)
                } else {
                    (durationSec - batchLegElapsedSec).coerceAtLeast(0L)
                }
                if (trackedOrders.size >= 30) {
                    val it = trackedOrders.entries.iterator()
                    if (it.hasNext()) { it.next(); it.remove() }
                }
                TrackedOrder(
                    orderKey = key,
                    platform = platformLabel.trim(),
                    displayCode = outOrderCode,
                    firstSeenKm = initKm,
                    firstSeenDurationSec = initDur,
                    storeName = cleanStore
                ).also { trackedOrders[key] = it }
            }
            val rawDist = (distanceKm - entry.firstSeenKm).coerceAtLeast(0.0)
            val rawDur = (durationSec - entry.firstSeenDurationSec).coerceAtLeast(0L)
            outOrderKm = if (rawDist < 0.01 && legKm >= 0.05) legKm else rawDist
            outOrderDurSec = rawDur.coerceAtLeast(legDurSec)
            entry.pickedUp = true
            entry.pickedUpKm = distanceKm
            entry.pickedUpDurationSec = durationSec
        } else {
            outOrderCode = ""
        }

        ensureCycleStartedLocked()
        if (cycleInBagCount > 0 || cycleDeliveredCount > 0) {
            absorbOneDeferredOfferIntoCycleLocked()
        }
        cycleInBagCount += 1
        cyclePendingNextStart = false
        val trackedPickedCount = trackedOrders.values.count { it.pickedUp }
        if (trackedPickedCount > cycleInBagCount) {
            cycleInBagCount = trackedPickedCount
        }

        batchPickupCount += 1
        batchLegStartDistanceKm = distanceKm
        batchLegMoveSec = 0L
        batchLegElapsedSec = 0L
        batchLastMilestone = BatchMilestone.PICKUP
        batchAcceptedAtMs = 0L
        return PickupLegDistance(
            legKm = legKm,
            totalKm = totalKm,
            legLabel = label,
            pickupCount = batchPickupCount,
            legDurationSec = legDurSec,
            totalDurationSec = totalDurSec,
            orderCode = outOrderCode,
            orderDistanceKm = outOrderKm,
            orderDurationSec = outOrderDurSec
        )
    }

    /**
     * 배달 완료 시 해당 주문번호의 '픽업 완료 → 배달 완료' 거리·소요시간을 계산하고 추적 목록에서 제거.
     */
    private fun consumeOrderDeliveryMetricsLocked(
        platformLabel: String,
        rawOrderCode: String,
        storeName: String,
        fallbackLegKm: Double,
        fallbackLegDurSec: Long
    ): Triple<String, Double, Long> {
        val plat = platformLabel.trim()
        val cleanStore = storeName.trim()
        val directKey = makeOrderKey(plat, rawOrderCode)
        val directEntry = if (directKey.isNotEmpty()) trackedOrders[directKey] else null

        // 다건 완료 배너 직전에 다음 주문 화면이 스쳤을 때 매장명이 일치하는 픽업 완료 주문을 우선 매칭
        val matchedEntry: TrackedOrder? = when {
            directEntry != null && (cleanStore.isBlank() || directEntry.storeName.isBlank() || directEntry.storeName == cleanStore) -> directEntry
            cleanStore.isNotBlank() -> {
                trackedOrders.values.firstOrNull {
                    it.platform == plat && it.pickedUp && it.storeName == cleanStore
                } ?: directEntry ?: trackedOrders.values.firstOrNull {
                    it.platform == plat && it.storeName == cleanStore
                }
            }
            directEntry != null -> directEntry
            else -> trackedOrders.values.firstOrNull { it.platform == plat && it.pickedUp }
        }

        if (matchedEntry != null) {
            trackedOrders.remove(matchedEntry.orderKey)
            val ordKm: Double
            val ordDur: Long
            if (matchedEntry.pickedUp && matchedEntry.pickedUpKm >= 0.0) {
                ordKm = (distanceKm - matchedEntry.pickedUpKm).coerceAtLeast(0.0)
                ordDur = (durationSec - matchedEntry.pickedUpDurationSec).coerceAtLeast(0L)
            } else {
                val rawKm = (distanceKm - matchedEntry.firstSeenKm).coerceAtLeast(0.0)
                val rawDur = (durationSec - matchedEntry.firstSeenDurationSec).coerceAtLeast(0L)
                ordKm = if (rawKm < 0.01 && fallbackLegKm >= 0.05) fallbackLegKm else rawKm
                ordDur = rawDur.coerceAtLeast(fallbackLegDurSec.coerceAtLeast(0L))
            }
            return Triple(matchedEntry.displayCode, ordKm, ordDur)
        }

        val disp = formatDisplayOrderCode(rawOrderCode)
        if (disp.isNotEmpty()) {
            return Triple(disp, fallbackLegKm.coerceAtLeast(0.0), fallbackLegDurSec.coerceAtLeast(0L))
        }
        return Triple("", -1.0, -1L)
    }

    private val trackPoints = ArrayList<DoubleArray>() // [lat, lng]
    private val markers = ArrayList<RideMarker>()

    fun startSession(startedAt: String, workDate: String = LocalDate.now().toString()) = synchronized(lock) {
        isRunning = true
        phase = RidePhase.WAIT_CALL
        phaseElapsedSec = 0L
        lastSwitchSource = "운행시작"
        startedWorkDate = workDate
        startedAtText = startedAt
        durationSec = 0L
        waitCallSec = 0L
        waitCookSec = 0L
        currentCookOrderElapsedSec = 0L
        cookWaitFiveMinAlerted = false
        deliveringSec = 0L
        distanceKm = 0.0
        completedOrders = 0
        currentSpeedKmh = 0
        nearestCameraLabel = ""
        nearestCameraDistM = -1
        trackPoints.clear()
        markers.clear()
        lastOrderIncrementMs = 0L
        lastPickupEventMs = 0L
        lastPhaseSwitchMs = 0L
        lastManualSwitchMs = 0L
        lastButtonClickMs = 0L
        lastButtonClickFromPhase = null
        pickedUpCurrentOrder = false
        activeOrderPlatform = ""
        resetBatchLocked()
        cycleSeq = 0
        lastCompletedCycleSeq = 0
        lastCompletedCycleFeeWon = 0
        lastCompletedCycleExpectedFeeWon = 0
        lastCompletedCycleExpectedOrders = 0
        lastCompletedCycleOrders = 0
        lastCompletedCycleFeeKnownCount = 0
        lastCompletedCycleInvalidated = false
        lastAlertedMismatchCycleSeq = 0
        pickupSeq = 0
        deliverSeq = 0
        recordedCompletionKeys.clear()
    }

    fun tickOneSecond() = synchronized(lock) {
        if (!isRunning) return
        if (phase == RidePhase.PAUSED || phase == RidePhase.IDLE) {
            phaseElapsedSec += 1L
            return
        }
        durationSec += 1L
        phaseElapsedSec += 1L
        when (phase) {
            RidePhase.WAIT_CALL -> waitCallSec += 1L
            RidePhase.WAIT_COOK -> {
                waitCookSec += 1L
                currentCookOrderElapsedSec += 1L
            }
            RidePhase.DELIVERING -> deliveringSec += 1L
            else -> Unit
        }
        if (batchActive) {
            batchElapsedSec += 1L
            batchLegElapsedSec += 1L
            if (phase != RidePhase.WAIT_COOK || currentSpeedKmh >= 6) {
                batchLegMoveSec += 1L
            }
        }
    }

    fun setPhase(newPhase: RidePhase, recordMarkerType: String? = null, label: String = ""): PhaseHintOutcome = synchronized(lock) {
        if (!isRunning) return PhaseHintOutcome(false)
        val prevPhase = phase
        val waitedCook = if (prevPhase == RidePhase.WAIT_COOK && newPhase == RidePhase.DELIVERING) phaseElapsedSec else 0L
        val phaseChanged = phase != newPhase
        if (phaseChanged) {
            phase = newPhase
            phaseElapsedSec = 0L
            currentCookOrderElapsedSec = 0L
            cookWaitFiveMinAlerted = false
        }
        lastSwitchSource = "수동"
        val now = System.currentTimeMillis()
        lastPhaseSwitchMs = now
        lastManualSwitchMs = now
        lastButtonClickMs = 0L
        lastButtonClickFromPhase = null
        val pickedUpManual = prevPhase == RidePhase.WAIT_COOK && newPhase == RidePhase.DELIVERING
        var pickupLeg = PickupLegDistance()
        if (pickedUpManual) {
            lastPickupEventMs = now
            pickupLeg = recordPickupMilestoneLocked()
        }
        if (newPhase == RidePhase.DELIVERING) {
            pickedUpCurrentOrder = true
            if (!batchActive) {
                beginBatchLocked(fromCallAccept = false)
            }
        }
        if (newPhase == RidePhase.WAIT_COOK) {
            pickedUpCurrentOrder = false
            if (!batchActive) {
                beginBatchLocked(fromCallAccept = false)
            }
        }
        if (newPhase == RidePhase.WAIT_CALL) {
            pickedUpCurrentOrder = false
            resetBatchLocked()
        }
        activeOrderPlatform = ""
        if (recordMarkerType != null && lastLat != null && lastLng != null) {
            if (markers.size < MAX_MARKERS) {
                val seq = when (recordMarkerType) {
                    "pickup" -> { pickupSeq += 1; pickupSeq }
                    "deliver" -> { deliverSeq += 1; deliverSeq }
                    else -> 0
                }
                val idx = (trackPoints.size - 1).coerceAtLeast(0)
                markers.add(RideMarker(recordMarkerType, lastLat!!, lastLng!!, label, now, "", seq, waitedCook, idx))
            }
        }
        PhaseHintOutcome(
            changed = phaseChanged,
            pickedUp = pickedUpManual,
            cookWaitSec = waitedCook,
            delivered = false,
            completedOrders = completedOrders,
            batchDistanceKm = pickupLeg.totalKm,
            legDistanceKm = pickupLeg.legKm,
            legLabel = pickupLeg.legLabel,
            legDurationSec = pickupLeg.legDurationSec,
            batchDurationSec = pickupLeg.totalDurationSec
        )
    }

    /**
     * LocalAccessibilityService가 배민·쿠팡 버튼 클릭/하단 활성 CTA 버튼에서 상태를 감지했을 때 호출.
     * - 수동 전환 직후 25초간은 화면 자동감지가 수동 선택을 덮어쓰지 않음(실제 버튼 클릭은 즉시 반영).
     * - 버튼 클릭 직후 10초간은 닫히는 직전 화면이 이전 단계로 되돌리지 못하도록 역전환 방지.
     * - 휴식(PAUSED) 상태에서는 화면 자동감지를 무시하고 실제 버튼 클릭 시에만 자동 재개.
     */
    fun hasPickedUpCurrentOrder(): Boolean = synchronized(lock) { pickedUpCurrentOrder }

    fun getActiveOrderPlatform(): String = synchronized(lock) { activeOrderPlatform }

    fun hasRemainingSamePlatformOrder(platformLabel: String): Boolean = synchronized(lock) {
        if (!isRunning) return@synchronized false
        pruneStaleDeferredOffersLocked()
        val plat = platformLabel.trim()
        val pickedOnPlat = trackedOrders.values.count { it.platform == plat && it.pickedUp }
        val pendingOnPlat = trackedOrders.values.count { it.platform == plat && !it.pickedUp }
        val unfulfilledBundle = if (cycleActive && !cycleExpectedInvalidated && cycleExpectedOrders > 0) {
            (cycleExpectedOrders - cycleDeliveredCount).coerceAtLeast(0)
        } else {
            0
        }
        val hasDeferredOnPlat = deferredOfferFees.any { it.platform.isEmpty() || it.platform == plat }
        cycleInBagCount > 1 || pickedOnPlat > 1 || pendingOnPlat > 0 || unfulfilledBundle > 1 || hasDeferredOnPlat
    }

    fun markHeadingToStore(platformLabel: String) = synchronized(lock) {
        if (!isRunning) return@synchronized
        if (phase == RidePhase.DELIVERING && pickedUpCurrentOrder) {
            pickedUpCurrentOrder = false
            activeOrderPlatform = platformLabel
        }
    }

    fun markCallAccepted(platformLabel: String, offerFeeWon: Int = 0, offerOrders: Int = 1) = synchronized(lock) {
        if (!isRunning) return@synchronized
        if (!batchActive) {
            beginBatchLocked(fromCallAccept = true)
            if (activeOrderPlatform.isEmpty()) activeOrderPlatform = platformLabel
        } else {
            ensureCycleStartedLocked()
        }
        val orders = offerOrders.coerceIn(1, 6)
        val hasFee = offerFeeWon in 1_000..150_000
        if (hasFee || orders > 1) {
            if (cycleInBagCount > 0 || cycleDeliveredCount > 0) {
                // 이미 가방에 주문이 있거나 사이클 진행 중 수락한 콜:
                // - 중간 픽업으로 합류하면 픽업 시점에 현재 사이클 예상 합계·건수에 자동 합산
                // - 앞 건 모두 완료 후 후속 콜이면 다음 사이클 예상 합계·건수로 자동 이관
                pruneStaleDeferredOffersLocked()
                if (deferredOfferFees.size >= 8) deferredOfferFees.removeFirst()
                deferredOfferFees.addLast(
                    AcceptedOfferFee(
                        platform = platformLabel.trim(),
                        feeWon = if (hasFee) offerFeeWon else 0,
                        totalOrders = orders,
                        remainingPickups = orders,
                        acceptedAtMs = System.currentTimeMillis()
                    )
                )
            } else {
                if (hasFee) {
                    cycleExpectedFeeWon += offerFeeWon
                } else if (cycleExpectedFeeWon > 0) {
                    cycleExpectedInvalidated = true
                }
                cycleExpectedOrders += orders
            }
        }
    }

    private fun recordSilentPickupStateLocked(
        platformLabel: String,
        orderCode: String,
        storeName: String
    ) {
        val key = makeOrderKey(platformLabel, orderCode)
        val disp = formatDisplayOrderCode(orderCode)
        if (key.isEmpty() || disp.isEmpty()) return
        val cleanStore = storeName.trim()
        val existing = trackedOrders[key]
        if (existing != null && existing.pickedUp) return
        val entry = if (existing != null) {
            if (cleanStore.isNotBlank() && existing.storeName.isBlank()) existing.storeName = cleanStore
            existing
        } else {
            val initKm = if (batchPickupCount == 0) batchStartDistanceKm else batchLegStartDistanceKm
            val initDur = if (batchPickupCount == 0) {
                (durationSec - batchElapsedSec).coerceAtLeast(0L)
            } else {
                (durationSec - batchLegElapsedSec).coerceAtLeast(0L)
            }
            if (trackedOrders.size >= 30) {
                val it = trackedOrders.entries.iterator()
                if (it.hasNext()) { it.next(); it.remove() }
            }
            TrackedOrder(
                orderKey = key,
                platform = platformLabel.trim(),
                displayCode = disp,
                firstSeenKm = initKm,
                firstSeenDurationSec = initDur,
                storeName = cleanStore
            ).also { trackedOrders[key] = it }
        }
        entry.pickedUp = true
        entry.pickedUpKm = distanceKm
        entry.pickedUpDurationSec = durationSec
        if (!batchActive) {
            beginBatchLocked(fromCallAccept = false)
        }
        ensureCycleStartedLocked()
        if (cycleInBagCount > 0 || cycleDeliveredCount > 0) {
            absorbOneDeferredOfferIntoCycleLocked()
        }
        cycleInBagCount = maxOf(cycleInBagCount + 1, trackedOrders.values.count { it.pickedUp })
        cyclePendingNextStart = false
        batchPickupCount += 1
        batchLegStartDistanceKm = distanceKm
        batchLegMoveSec = 0L
        batchLegElapsedSec = 0L
        batchLastMilestone = BatchMilestone.PICKUP
        batchAcceptedAtMs = 0L
    }

    fun checkCookWaitFiveMinAlert(): Pair<String, Long>? = synchronized(lock) {
        if (!isRunning || phase != RidePhase.WAIT_COOK || cookWaitFiveMinAlerted) return@synchronized null
        if (currentCookOrderElapsedSec < 300L) return@synchronized null
        activeOrderPlatform to currentCookOrderElapsedSec
    }

    fun markCookWaitFiveMinAlerted() = synchronized(lock) {
        cookWaitFiveMinAlerted = true
    }

    fun recordDirectPickupMilestone(
        platformLabel: String,
        cookWaitSec: Long = 0L,
        orderCode: String = "",
        storeName: String = ""
    ): PickupLegDistance = synchronized(lock) {
        if (!isRunning) return@synchronized PickupLegDistance()
        val now = System.currentTimeMillis()
        lastPickupEventMs = now
        currentCookOrderElapsedSec = 0L
        cookWaitFiveMinAlerted = false
        val leg = recordPickupMilestoneLocked(platformLabel, orderCode, storeName)
        if (lastLat != null && lastLng != null && markers.size < MAX_MARKERS) {
            pickupSeq += 1
            val idx = (trackPoints.size - 1).coerceAtLeast(0)
            markers.add(RideMarker("pickup", lastLat!!, lastLng!!, "$platformLabel 픽업완료", now, platformLabel, pickupSeq, cookWaitSec.coerceAtLeast(0L), idx))
        }
        leg
    }

    fun clearStaleUnstartedBatch() = synchronized(lock) {
        if (!isRunning) return@synchronized
        if (phase == RidePhase.WAIT_CALL && batchActive && batchCompletedOrders == 0 && batchPickupCount == 0 &&
            batchAcceptedAtMs > 0L && (System.currentTimeMillis() - batchAcceptedAtMs) > 12_000L
        ) {
            resetBatchLocked()
        }
    }

    fun onAccessibilityPhaseHint(
        hintPhase: RidePhase,
        orderCompleted: Boolean,
        platformLabel: String,
        fromButtonClick: Boolean = false,
        markPickedUp: Boolean = (hintPhase == RidePhase.DELIVERING),
        completionKey: String = "",
        bypassClickHold: Boolean = false,
        allowPickupPopup: Boolean = false,
        orderCode: String = "",
        storeName: String = ""
    ): Boolean = onAccessibilityPhaseHintDetailed(
        hintPhase = hintPhase,
        orderCompleted = orderCompleted,
        platformLabel = platformLabel,
        fromButtonClick = fromButtonClick,
        markPickedUp = markPickedUp,
        completionKey = completionKey,
        bypassClickHold = bypassClickHold,
        allowPickupPopup = allowPickupPopup,
        orderCode = orderCode,
        storeName = storeName
    ).changed

    fun onAccessibilityPhaseHintDetailed(
        hintPhase: RidePhase,
        orderCompleted: Boolean,
        platformLabel: String,
        fromButtonClick: Boolean = false,
        markPickedUp: Boolean = (hintPhase == RidePhase.DELIVERING),
        completionKey: String = "",
        bypassClickHold: Boolean = false,
        allowPickupPopup: Boolean = false,
        orderCode: String = "",
        storeName: String = ""
    ): PhaseHintOutcome = synchronized(lock) {
        if (!isRunning) return PhaseHintOutcome(false)
        val now = System.currentTimeMillis()
        if (phase == RidePhase.PAUSED && !fromButtonClick) return PhaseHintOutcome(false)
        if (!fromButtonClick && now - lastManualSwitchMs < 25_000L) {
            if (hintPhase == phase && phase != RidePhase.WAIT_CALL) {
                lastManualSwitchMs = 0L
                if (activeOrderPlatform.isEmpty()) activeOrderPlatform = platformLabel
            } else if (!(orderCompleted && bypassClickHold)) {
                return PhaseHintOutcome(false)
            }
        }
        if (!fromButtonClick && !bypassClickHold && now - lastButtonClickMs < 10_000L && hintPhase == lastButtonClickFromPhase) {
            return PhaseHintOutcome(false)
        }
        // 배달 완료 직후 25초간은 닫히는 배달 화면 잔상으로 WAIT_CALL -> DELIVERING(유령 픽업·중복 완료) 역전환 차단
        if (!fromButtonClick && !orderCompleted && phase == RidePhase.WAIT_CALL &&
            hintPhase == RidePhase.DELIVERING && now - lastOrderIncrementMs < 25_000L
        ) {
            return PhaseHintOutcome(false)
        }

        var changed = false
        var deliveredNow = false
        var pickedUpNow = false
        var cookWaitSecOut = 0L
        var batchDistanceKmOut = -1.0
        var batchOrdersOut = 0
        var legDistanceKmOut = -1.0
        var legLabelOut = ""
        var isBatchFinalOut = true
        var legDurationSecOut = -1L
        var batchDurationSecOut = -1L
        var orderCodeOut = ""
        var orderDistanceKmOut = -1.0
        var orderDurationSecOut = -1L
        var cycleCompletedOut = false
        var cycleSeqOut = 0
        var cycleOrdersOut = 0
        var cycleRemainingOut = 0
        var cycleDistanceKmOut = -1.0
        var cycleDurationSecOut = -1L
        var cycleCookWaitSecOut = 0L
        var cycleNextAnchoredOut = false
        var cycleStartClockOut = ""
        var effectiveHintPhase = hintPhase
        if (orderCompleted) {
            val canCount = if (completionKey.isNotBlank()) {
                completionKey !in recordedCompletionKeys
            } else {
                now - lastOrderIncrementMs >= 25_000L
            }
            if (canCount) {
                if (completionKey.isNotBlank()) {
                    if (recordedCompletionKeys.size >= 100) {
                        val it = recordedCompletionKeys.iterator()
                        if (it.hasNext()) { it.next(); it.remove() }
                    }
                    recordedCompletionKeys.add(completionKey)
                }
                completedOrders += 1
                lastOrderIncrementMs = now
                deliveredNow = true
                if (!batchActive) {
                    beginBatchLocked(fromCallAccept = false)
                }
                ensureCycleStartedLocked()
                batchCompletedOrders += 1
                legDistanceKmOut = (distanceKm - batchLegStartDistanceKm).coerceAtLeast(0.0)
                batchDistanceKmOut = (distanceKm - batchStartDistanceKm).coerceAtLeast(0.0)
                legDurationSecOut = if (batchLegMoveSec > 0L) batchLegMoveSec else batchLegElapsedSec
                batchDurationSecOut = batchElapsedSec.coerceAtLeast(legDurationSecOut)
                legLabelOut = when (batchLastMilestone) {
                    BatchMilestone.DELIVER -> "배달→배달"
                    BatchMilestone.PICKUP -> "픽업→배달"
                    BatchMilestone.CALL, BatchMilestone.NONE -> "배달 이동"
                }
                batchOrdersOut = batchCompletedOrders.coerceAtLeast(1)
                isBatchFinalOut = (hintPhase == RidePhase.WAIT_CALL)
                val (ordCode, ordKm, ordDur) = consumeOrderDeliveryMetricsLocked(
                    platformLabel = platformLabel,
                    rawOrderCode = orderCode,
                    storeName = storeName,
                    fallbackLegKm = legDistanceKmOut,
                    fallbackLegDurSec = legDurationSecOut
                )
                orderCodeOut = ordCode
                orderDistanceKmOut = ordKm
                orderDurationSecOut = ordDur

                // 사이클 완료/진행 판정 (단일앱 묶음·후속콜 + 배민/쿠팡 동시운행 교차 합류까지 모두 지원):
                // - 가방에 남은 미완료 픽업 건이 0이 되는 순간 현재 사이클 완료
                // - 중간 픽업으로 합류한 건(같은 앱 또는 타 앱)이 아직 남아 있으면 시작점 유지한 채 사이클 진행중 유지
                // - 앞 건을 모두 완료했을 때 후속 콜이 대기 중이면 방금 완료한 지점/시각을 다음 사이클 시작점으로 앵커링
                val samePlatformPrefix = "$platformLabel|"
                if (hintPhase == RidePhase.WAIT_CALL) {
                    trackedOrders.entries.removeAll { it.key.startsWith(samePlatformPrefix) }
                }
                val otherPlatformPicked = trackedOrders.values.count {
                    it.pickedUp && it.platform != platformLabel && (durationSec - it.firstSeenDurationSec) <= 90 * 60L
                }
                val otherPlatformPendingEntry = trackedOrders.values.firstOrNull {
                    !it.pickedUp && it.platform != platformLabel && (durationSec - it.firstSeenDurationSec) <= 45 * 60L
                }
                val otherPlatformActive = otherPlatformPicked > 0 || otherPlatformPendingEntry != null
                val remainingTrackedPicked = trackedOrders.values.count { it.pickedUp }

                cycleDeliveredCount += 1
                cycleInBagCount = (cycleInBagCount - 1).coerceAtLeast(0)
                val bagRemaining = when {
                    hintPhase == RidePhase.WAIT_CALL && !otherPlatformActive -> 0
                    hintPhase == RidePhase.WAIT_CALL -> otherPlatformPicked
                    else -> maxOf(cycleInBagCount, remainingTrackedPicked)
                }
                cycleInBagCount = bagRemaining
                val unfulfilledBundleOrders = when {
                    hintPhase == RidePhase.WAIT_CALL && !otherPlatformActive -> 0
                    !cycleExpectedInvalidated && cycleExpectedOrders > 0 ->
                        (cycleExpectedOrders - cycleDeliveredCount).coerceAtLeast(0)
                    else -> 0
                }
                val effectiveRemaining = when {
                    hintPhase == RidePhase.WAIT_CALL && !otherPlatformActive -> 0
                    hintPhase == RidePhase.WAIT_CALL -> otherPlatformPicked
                    else -> maxOf(bagRemaining, unfulfilledBundleOrders)
                }
                val curCycleDistKm = (distanceKm - cycleStartKm).coerceAtLeast(0.0)
                val curCycleDurSec = (durationSec - cycleStartDurationSec).coerceAtLeast(0L)
                val phaseCookDelta = (waitCookSec - cycleStartWaitCookSec).coerceAtLeast(0L)
                val rawCycleCook = maxOf(phaseCookDelta, cycleLoggedCookWaitSec)
                val curCycleCookWaitSec = if (curCycleDurSec > 0L) rawCycleCook.coerceAtMost(curCycleDurSec) else rawCycleCook
                cycleStartClockOut = cycleStartClockText
                cycleDistanceKmOut = curCycleDistKm
                cycleDurationSecOut = curCycleDurSec
                cycleCookWaitSecOut = curCycleCookWaitSec
                cycleOrdersOut = cycleDeliveredCount
                cycleRemainingOut = effectiveRemaining

                val hasFollowUpWaiting = (hintPhase != RidePhase.WAIT_CALL) || (otherPlatformPendingEntry != null)
                if (effectiveRemaining == 0) {
                    cycleSeq += 1
                    cycleSeqOut = cycleSeq
                    cycleCompletedOut = true
                    lastCompletedCycleSeq = cycleSeq
                    lastCompletedCycleFeeWon = cycleFeeWon
                    lastCompletedCycleExpectedFeeWon = cycleExpectedFeeWon
                    lastCompletedCycleExpectedOrders = cycleExpectedOrders
                    lastCompletedCycleOrders = cycleDeliveredCount
                    lastCompletedCycleFeeKnownCount = cycleFeeKnownCount
                    lastCompletedCycleInvalidated = cycleExpectedInvalidated
                    cycleFeeWon = 0
                    cycleExpectedFeeWon = 0
                    cycleExpectedOrders = 0
                    cycleFeeKnownCount = 0
                    cycleExpectedInvalidated = false
                    if (hasFollowUpWaiting) {
                        cycleNextAnchoredOut = true
                        anchorNextFollowUpCycleLocked()
                    } else {
                        cycleNextAnchoredOut = false
                    }
                } else {
                    cycleCompletedOut = false
                }

                val stayDeliveringForOtherApp = (hintPhase == RidePhase.WAIT_CALL && otherPlatformActive)
                if (stayDeliveringForOtherApp) {
                    effectiveHintPhase = RidePhase.DELIVERING
                    isBatchFinalOut = false
                }
                if (effectiveHintPhase == RidePhase.WAIT_CALL) {
                    pickedUpCurrentOrder = false
                    resetBatchLocked()
                } else {
                    if (stayDeliveringForOtherApp) {
                        val otherPlat = trackedOrders.values.firstOrNull { it.platform != platformLabel }?.platform.orEmpty()
                        if (otherPlat.isNotEmpty()) activeOrderPlatform = otherPlat
                        pickedUpCurrentOrder = otherPlatformPicked > 0
                    }
                    batchLegStartDistanceKm = distanceKm
                    batchLegMoveSec = 0L
                    batchLegElapsedSec = 0L
                    batchLastMilestone = BatchMilestone.DELIVER
                    batchAcceptedAtMs = 0L
                }
                changed = true
                if (lastLat != null && lastLng != null && markers.size < MAX_MARKERS) {
                    deliverSeq += 1
                    val idx = (trackPoints.size - 1).coerceAtLeast(0)
                    markers.add(RideMarker("deliver", lastLat!!, lastLng!!, "$platformLabel 전달완료", now, platformLabel, deliverSeq, 0L, idx))
                }
            }
        }
        val minInterval = if (fromButtonClick || bypassClickHold) 1_000L else 2_000L
        if (effectiveHintPhase != phase && now - lastPhaseSwitchMs >= minInterval) {
            val prevPhase = phase
            val waitedCook = if (prevPhase == RidePhase.WAIT_COOK && effectiveHintPhase == RidePhase.DELIVERING) phaseElapsedSec else 0L
            phase = effectiveHintPhase
            phaseElapsedSec = 0L
            currentCookOrderElapsedSec = 0L
            cookWaitFiveMinAlerted = false
            lastSwitchSource = if (fromButtonClick) "$platformLabel 버튼감지" else "$platformLabel 자동감지"
            lastPhaseSwitchMs = now
            if (effectiveHintPhase == RidePhase.DELIVERING) {
                if (!batchActive) {
                    beginBatchLocked(fromCallAccept = false)
                }
                batchAcceptedAtMs = 0L
                if (!deliveredNow) {
                    pickedUpCurrentOrder = markPickedUp
                    activeOrderPlatform = platformLabel
                }
            } else if (effectiveHintPhase == RidePhase.WAIT_COOK) {
                if (!batchActive) {
                    beginBatchLocked(fromCallAccept = false)
                }
                batchAcceptedAtMs = 0L
                pickedUpCurrentOrder = false
                activeOrderPlatform = platformLabel
            } else if (effectiveHintPhase == RidePhase.WAIT_CALL) {
                pickedUpCurrentOrder = false
                activeOrderPlatform = ""
                if (!orderCompleted) {
                    resetBatchLocked()
                }
            }
            if (fromButtonClick) {
                lastButtonClickMs = now
                lastButtonClickFromPhase = prevPhase
            }
            changed = true
            if (effectiveHintPhase == RidePhase.DELIVERING && markPickedUp) {
                // 픽업 팝업은 실제 조리대기(WAIT_COOK)에서 전환되거나 명시적 픽업 완료 클릭일 때만 발동
                // (배달 완료 배너·사진 촬영·2번째 배달 화면 전환에서는 절대 픽업 팝업을 띄우지 않음)
                val genuinePickup = !orderCompleted && !deliveredNow &&
                    (prevPhase == RidePhase.WAIT_COOK || allowPickupPopup) &&
                    (now - lastOrderIncrementMs >= 15_000L) &&
                    (now - lastPickupEventMs >= 4_000L)
                if (genuinePickup) {
                    val leg = recordPickupMilestoneLocked(platformLabel, orderCode, storeName)
                    pickedUpNow = true
                    cookWaitSecOut = waitedCook
                    legDistanceKmOut = leg.legKm
                    legLabelOut = leg.legLabel
                    batchDistanceKmOut = leg.totalKm
                    legDurationSecOut = leg.legDurationSec
                    batchDurationSecOut = leg.totalDurationSec
                    orderCodeOut = leg.orderCode
                    orderDistanceKmOut = leg.orderDistanceKm
                    orderDurationSecOut = leg.orderDurationSec
                    lastPickupEventMs = now
                } else if (!orderCompleted && !deliveredNow && orderCode.isNotBlank()) {
                    // 같은 매장 4초 이내 연속 픽업 시 팝업 쿨다운에 걸려도 가방 카운트·픽업 기준점·구간 마일스톤을 누락 없이 반영
                    recordSilentPickupStateLocked(platformLabel, orderCode, storeName)
                }
                if (lastLat != null && lastLng != null && markers.size < MAX_MARKERS) {
                    pickupSeq += 1
                    val idx = (trackPoints.size - 1).coerceAtLeast(0)
                    markers.add(RideMarker("pickup", lastLat!!, lastLng!!, "$platformLabel 픽업완료", now, platformLabel, pickupSeq, waitedCook, idx))
                }
            }
        } else if (effectiveHintPhase == RidePhase.DELIVERING && markPickedUp && !pickedUpCurrentOrder) {
            pickedUpCurrentOrder = true
            activeOrderPlatform = platformLabel
            val genuinePickup = !orderCompleted && !deliveredNow &&
                allowPickupPopup &&
                (now - lastOrderIncrementMs >= 15_000L) &&
                (now - lastPickupEventMs >= 4_000L)
            if (genuinePickup) {
                val leg = recordPickupMilestoneLocked(platformLabel, orderCode, storeName)
                pickedUpNow = true
                cookWaitSecOut = 0L
                legDistanceKmOut = leg.legKm
                legLabelOut = leg.legLabel
                batchDistanceKmOut = leg.totalKm
                legDurationSecOut = leg.legDurationSec
                batchDurationSecOut = leg.totalDurationSec
                orderCodeOut = leg.orderCode
                orderDistanceKmOut = leg.orderDistanceKm
                orderDurationSecOut = leg.orderDurationSec
                lastPickupEventMs = now
            } else if (!orderCompleted && !deliveredNow && orderCode.isNotBlank()) {
                recordSilentPickupStateLocked(platformLabel, orderCode, storeName)
            }
            if (lastLat != null && lastLng != null && markers.size < MAX_MARKERS) {
                pickupSeq += 1
                val idx = (trackPoints.size - 1).coerceAtLeast(0)
                markers.add(RideMarker("pickup", lastLat!!, lastLng!!, "$platformLabel 픽업완료", now, platformLabel, pickupSeq, 0L, idx))
            }
        } else if (effectiveHintPhase == RidePhase.DELIVERING && markPickedUp && pickedUpCurrentOrder && !orderCompleted && !deliveredNow && (fromButtonClick || allowPickupPopup) && orderCode.isNotBlank()) {
            // 이미 배달중(가방에 1건 이상 보유) 상태에서 같은 매장·연속 2번째 주문을 픽업한 경우 누락 방지
            val key = makeOrderKey(platformLabel, orderCode)
            val alreadyPicked = key.isNotEmpty() && trackedOrders[key]?.pickedUp == true
            if (key.isNotEmpty() && !alreadyPicked) {
                if (now - lastOrderIncrementMs >= 15_000L && now - lastPickupEventMs >= 4_000L) {
                    val leg = recordPickupMilestoneLocked(platformLabel, orderCode, storeName)
                    pickedUpNow = true
                    cookWaitSecOut = 0L
                    legDistanceKmOut = leg.legKm
                    legLabelOut = leg.legLabel
                    batchDistanceKmOut = leg.totalKm
                    legDurationSecOut = leg.legDurationSec
                    batchDurationSecOut = leg.totalDurationSec
                    orderCodeOut = leg.orderCode
                    orderDistanceKmOut = leg.orderDistanceKm
                    orderDurationSecOut = leg.orderDurationSec
                    lastPickupEventMs = now
                } else {
                    recordSilentPickupStateLocked(platformLabel, orderCode, storeName)
                }
                if (lastLat != null && lastLng != null && markers.size < MAX_MARKERS) {
                    pickupSeq += 1
                    val idx = (trackPoints.size - 1).coerceAtLeast(0)
                    markers.add(RideMarker("pickup", lastLat!!, lastLng!!, "$platformLabel 픽업완료", now, platformLabel, pickupSeq, 0L, idx))
                }
            }
            if (activeOrderPlatform.isEmpty()) activeOrderPlatform = platformLabel
            if (fromButtonClick) lastButtonClickMs = now
        } else if (effectiveHintPhase == RidePhase.WAIT_COOK || effectiveHintPhase == RidePhase.DELIVERING) {
            if (activeOrderPlatform.isEmpty()) activeOrderPlatform = platformLabel
            if (fromButtonClick) lastButtonClickMs = now
        } else if (fromButtonClick && effectiveHintPhase == phase) {
            lastButtonClickMs = now
        }
        PhaseHintOutcome(
            changed = changed,
            pickedUp = pickedUpNow,
            cookWaitSec = cookWaitSecOut,
            delivered = deliveredNow,
            completedOrders = completedOrders,
            batchDistanceKm = batchDistanceKmOut,
            batchOrders = batchOrdersOut,
            legDistanceKm = legDistanceKmOut,
            legLabel = legLabelOut,
            isBatchFinal = isBatchFinalOut,
            legDurationSec = legDurationSecOut,
            batchDurationSec = batchDurationSecOut,
            orderCode = orderCodeOut,
            orderDistanceKm = orderDistanceKmOut,
            orderDurationSec = orderDurationSecOut,
            cycleCompleted = cycleCompletedOut,
            cycleSeq = cycleSeqOut,
            cycleOrders = cycleOrdersOut,
            cycleRemaining = cycleRemainingOut,
            cycleDistanceKm = cycleDistanceKmOut,
            cycleDurationSec = cycleDurationSecOut,
            cycleCookWaitSec = cycleCookWaitSecOut,
            cycleNextAnchored = cycleNextAnchoredOut,
            cycleStartClock = cycleStartClockOut
        )
    }

    fun updateLocation(lat: Double, lng: Double, addedKm: Double, speedKmh: Int, recordTrackPoint: Boolean) = synchronized(lock) {
        lastLat = lat
        lastLng = lng
        currentSpeedKmh = speedKmh.coerceIn(0, 180)
        if (isRunning && addedKm > 0.0) {
            distanceKm += addedKm
        }
        if (isRunning && recordTrackPoint) {
            if (trackPoints.size >= MAX_IN_MEMORY_TRACK_POINTS) {
                decimateTrackInPlace()
            }
            trackPoints.add(doubleArrayOf(lat, lng))
        }
    }

    private fun decimateTrackInPlace() {
        val n = trackPoints.size
        if (n < 4) return
        val kept = ArrayList<DoubleArray>((n / 2) + 2)
        val oldToNew = IntArray(n)
        for (i in 0 until n) {
            if (i == 0 || i == n - 1 || i % 2 == 0) {
                oldToNew[i] = kept.size
                kept.add(trackPoints[i])
            } else {
                oldToNew[i] = (kept.size - 1).coerceAtLeast(0)
            }
        }
        trackPoints.clear()
        trackPoints.addAll(kept)
        for (i in markers.indices) {
            val m = markers[i]
            if (m.trackIdx in 0 until n) {
                markers[i] = m.copy(trackIdx = oldToNew[m.trackIdx])
            }
        }
    }

    fun updateNearestCamera(label: String, distM: Int, speedLimit: Int) = synchronized(lock) {
        nearestCameraLabel = label
        nearestCameraDistM = distM
        nearestCameraSpeed = speedLimit
    }

    fun addCameraMarker(lat: Double, lng: Double, label: String) = synchronized(lock) {
        if (markers.size < MAX_MARKERS) {
            val idx = (trackPoints.size - 1).coerceAtLeast(0)
            markers.add(RideMarker("camera", lat, lng, label, System.currentTimeMillis(), trackIdx = idx))
        }
    }

    fun snapshot(): LiveRideSnapshot = synchronized(lock) {
        LiveRideSnapshot(
            isRunning = isRunning,
            phase = phase,
            phaseElapsedSec = phaseElapsedSec,
            lastSwitchSource = lastSwitchSource,
            startedAtText = startedAtText,
            durationSec = durationSec,
            waitCallSec = waitCallSec,
            waitCookSec = waitCookSec,
            deliveringSec = deliveringSec,
            distanceKm = distanceKm,
            completedOrders = completedOrders,
            currentSpeedKmh = currentSpeedKmh,
            lastLat = lastLat,
            lastLng = lastLng,
            nearestCameraLabel = nearestCameraLabel,
            nearestCameraDistM = nearestCameraDistM,
            nearestCameraSpeed = nearestCameraSpeed,
            todayTotalWon = if (todaySummaryDate == LocalDate.now().toString()) {
                (syncedTodayWon + localDeltaSinceSyncWon).coerceAtLeast(0L)
            } else {
                0L
            },
            todayDeliveries = if (todaySummaryDate == LocalDate.now().toString()) {
                syncedTodayDeliveries
            } else {
                0
            }
        )
    }

    fun getStartedWorkDate(): String = synchronized(lock) {
        startedWorkDate.ifBlank { LocalDate.now().toString() }
    }

    fun exportCurrentForCheckpoint(): Pair<LiveRideSnapshot, Pair<String, String>>? = synchronized(lock) {
        if (!isRunning) return null
        val snap = snapshot()

        val rawN = trackPoints.size
        val exportPts = ArrayList<DoubleArray>()
        val oldToNew = IntArray(rawN)
        if (rawN <= MAX_EXPORT_TRACK_POINTS) {
            for (i in 0 until rawN) {
                oldToNew[i] = i
                exportPts.add(trackPoints[i])
            }
        } else {
            val pinned = BooleanArray(rawN)
            pinned[0] = true
            pinned[rawN - 1] = true
            for (m in markers) {
                if (m.trackIdx in 0 until rawN) pinned[m.trackIdx] = true
            }
            val budget = (MAX_EXPORT_TRACK_POINTS - pinned.count { it }).coerceAtLeast(100)
            val stride = (rawN.toDouble() / budget.toDouble()).coerceAtLeast(1.0)
            var nextPick = 0.0
            for (i in 0 until rawN) {
                val take = pinned[i] || i >= nextPick.toInt()
                if (take) {
                    oldToNew[i] = exportPts.size
                    exportPts.add(trackPoints[i])
                    if (i >= nextPick.toInt()) nextPick += stride
                } else {
                    oldToNew[i] = (exportPts.size - 1).coerceAtLeast(0)
                }
            }
        }

        val trackArr = JSONArray()
        for (pt in exportPts) {
            trackArr.put(JSONArray().put(Math.round(pt[0] * 1_000_000.0) / 1_000_000.0).put(Math.round(pt[1] * 1_000_000.0) / 1_000_000.0))
        }
        val tmFmt = SimpleDateFormat("HH:mm", Locale.KOREA)
        val evArr = JSONArray()
        for (m in markers) {
            val mappedIdx = if (m.trackIdx in 0 until rawN) oldToNew[m.trackIdx] else m.trackIdx
            evArr.put(
                JSONObject().apply {
                    put("t", m.type)
                    put("lat", Math.round(m.lat * 1_000_000.0) / 1_000_000.0)
                    put("lng", Math.round(m.lng * 1_000_000.0) / 1_000_000.0)
                    put("l", m.label)
                    if (m.platform.isNotBlank()) put("plat", m.platform)
                    if (m.seq > 0) put("seq", m.seq)
                    if (m.cookSec > 0L) put("cook", m.cookSec)
                    if (mappedIdx >= 0) put("idx", mappedIdx)
                    put("tm", tmFmt.format(Date(m.tsMs)))
                }
            )
        }
        snap to (trackArr.toString() to evArr.toString())
    }

    fun finishAndExport(): Pair<LiveRideSnapshot, Pair<String, String>>? = synchronized(lock) {
        val exported = exportCurrentForCheckpoint() ?: return null
        isRunning = false
        phase = RidePhase.IDLE
        activeOrderPlatform = ""
        nearestCameraLabel = ""
        nearestCameraDistM = -1
        exported
    }
}
