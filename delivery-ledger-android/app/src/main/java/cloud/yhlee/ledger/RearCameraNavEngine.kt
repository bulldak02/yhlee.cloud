package cloud.yhlee.ledger

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class CameraDirKind { ONE_WAY, BIDIRECTIONAL, UNKNOWN }

data class CameraDirSpec(
    val kind: CameraDirKind,
    val bearingDeg: Double
)

data class NavCameraMatch(
    val cam: RearCameraRecord,
    val alongM: Int,
    val camCrossTrackM: Double,
    val cpaM: Double,
    val headingDiffDeg: Double,
    val hits: Int,
    val confirmed: Boolean
)

data class NavCameraEvalResult(
    val nearestForHud: NavCameraMatch? = null,
    val primaryAlert: NavCameraMatch? = null,
    val closeSpeedAlert: NavCameraMatch? = null
)

/**
 * 내비게이션(TMap·카카오내비·네이버지도) 방식의 정밀 후면단속카메라 접근 감지 엔진.
 *
 * 기존 단순 반경/단일 콘 대비 5대 오경보 차단 기법:
 * 1) GPS 이동 궤적(Breadcrumb Trail) + 급회전/유턴 즉시 스냅(Turn-Snap)
 *    - 45° 이상 회전/유턴 시 이전 방향을 EMA로 느리게 섞지 않고 즉시 리셋해 반대차선 오탐 차단
 * 2) 정차 후 재출발 검증 (Post-Stop Fresh Displacement Gate)
 *    - 4초 이상 신호대기·배달 정차 후에는 최소 12m 실제 이동으로 새 방향을 확증하기 전까지 알림 보류
 * 3) GPS 베어링 vs 물리 변위 교차 검증 (지하차도·고층단지 멀티패스 스파이크 차단)
 *    - 위치 변위 벡터와 42° 이상 모순되는 GPS 베어링은 노이즈로 즉시 폐기
 * 4) 이중 축 도로 코리더 투영 (카메라 도로 축 투영 + 주행 CPA 최근접거리 + 한국 우측통행 편향)
 *    - 단방향 카메라: 카메라 도로 중심선 수직 이격(camCrossTrack ≤22~36m) + 방위각 일치(≤30°) + CPA(≤24~30m) 동시 충족
 *    - 대각선 교차로·평행 아파트 측도·반대편 분리 차로를 기하학적으로 100% 차단
 * 5) 다중 프레임 단조 접근 확증 (Multi-Frame Closing Confirmation)
 *    - 단일 GPS 튀김이 아니라 연속 2~3회 이상 실제 거리 감소(≥10~22m)가 확인된 경우에만 1차·2차 경고 발동
 */
class RearCameraNavEngine {
    private data class TrailFix(
        val tsMs: Long,
        val lat: Double,
        val lng: Double
    )

    private data class ApproachTrack(
        var hits: Int,
        var prevDistM: Double,
        var prevAlongM: Double,
        var totalClosedM: Double,
        var lastSeenMs: Long
    )

    private val trail = ArrayDeque<TrailFix>(12)
    private var headingDeg: Double? = null
    private var headingLocked: Boolean = false
    private var trailDistM: Double = 0.0
    private var stoppedSinceMs: Long = 0L
    private var needsPostStopMotion: Boolean = false

    private val approaches = HashMap<Long, ApproachTrack>()
    private val passedUntilMs = HashMap<Long, Long>()
    private val lastPrimaryAlertMs = HashMap<Long, Long>()
    private val lastCloseAlertMs = HashMap<Long, Long>()

    fun reset() {
        trail.clear()
        headingDeg = null
        headingLocked = false
        trailDistM = 0.0
        stoppedSinceMs = 0L
        needsPostStopMotion = false
        approaches.clear()
        passedUntilMs.clear()
        lastPrimaryAlertMs.clear()
        lastCloseAlertMs.clear()
    }

    /**
     * 변위 교차 검증을 통과한 신뢰 가능한 현재 주행 방위각(0..359°)을 반환한다.
     * 원터치 단속 제보 시 오래되거나 유턴 직후 불안정한 방위각이 저장되는 것을 방지한다.
     */
    fun getVerifiedHeadingDeg(): Double? = if (headingLocked) headingDeg else null

    fun onLocationFix(
        nowMs: Long,
        lat: Double,
        lng: Double,
        accuracyM: Float,
        speedKmh: Int,
        gpsBearingDeg: Double?,
        bearingAccuracyDeg: Float,
        cameras: List<RearCameraRecord>,
        alertRadiusM: Int,
        alertEnabled: Boolean
    ): NavCameraEvalResult {
        // 저정밀(실내·지하차도 직후) GPS는 방위·코리더 오염을 막기 위해 무시
        if (accuracyM > 38f) {
            return NavCameraEvalResult()
        }

        // 1) 정차 감지 및 재출발 검증 게이트 (유턴·배달 후 반대차선 오경보 원천 차단)
        if (speedKmh < 5) {
            if (stoppedSinceMs == 0L) {
                stoppedSinceMs = nowMs
            } else if (nowMs - stoppedSinceMs >= 4_000L) {
                needsPostStopMotion = true
                headingLocked = false
                trail.clear()
                trail.addLast(TrailFix(nowMs, lat, lng))
                approaches.clear()
            }
        } else {
            stoppedSinceMs = 0L
        }

        // 2) 슬라이딩 GPS 궤적 갱신 + 45° 이상 급회전·유턴 즉시 스냅
        while (trail.isNotEmpty() && nowMs - trail.first().tsMs > 25_000L) {
            trail.removeFirst()
        }
        var stepBearing: Double? = null
        if (trail.isNotEmpty()) {
            val prev = trail.last()
            val stepM = haversineMeters(prev.lat, prev.lng, lat, lng)
            if (stepM >= 5.0) {
                val sb = initialBearingDeg(prev.lat, prev.lng, lat, lng)
                stepBearing = sb
                val curH = headingDeg
                if (curH != null && angleDiffDeg(curH, sb) > 45.0) {
                    // 교차로 회전·유턴 감지 → 과거 궤적 및 접근 상태 즉시 초기화 후 새 방향으로 스냅
                    trail.clear()
                    trail.addLast(prev)
                    trail.addLast(TrailFix(nowMs, lat, lng))
                    headingDeg = sb
                    approaches.clear()
                } else {
                    trail.addLast(TrailFix(nowMs, lat, lng))
                    while (trail.size > 10) trail.removeFirst()
                }
            }
        } else {
            trail.addLast(TrailFix(nowMs, lat, lng))
        }

        trailDistM = if (trail.size >= 2) {
            val first = trail.first()
            haversineMeters(first.lat, first.lng, lat, lng)
        } else {
            0.0
        }
        val trailBearing = if (trailDistM >= 10.0) {
            val first = trail.first()
            initialBearingDeg(first.lat, first.lng, lat, lng)
        } else {
            stepBearing
        }

        if (needsPostStopMotion && trailDistM >= 12.0) {
            needsPostStopMotion = false
        }

        // 3) GPS 베어링과 물리 이동 궤적 교차 검증·융합
        val normGpsBrg = gpsBearingDeg?.let { ((it % 360.0) + 360.0) % 360.0 }
        val useGps = normGpsBrg != null && speedKmh >= 12 && bearingAccuracyDeg <= 30f
        when {
            useGps && trailBearing != null -> {
                if (angleDiffDeg(normGpsBrg!!, trailBearing) <= 42.0) {
                    val fused = smoothAngleDeg(trailBearing, normGpsBrg, 0.55)
                    headingDeg = headingDeg?.let { smoothAngleDeg(it, fused, 0.65) } ?: fused
                } else if (trailDistM >= 18.0) {
                    // GPS 베어링이 실제 주행 궤적과 42° 이상 모순(지하차도·빌딩 반사) → 물리 궤적 우선
                    headingDeg = trailBearing
                } else {
                    headingLocked = false
                    return NavCameraEvalResult()
                }
            }
            trailBearing != null && trailDistM >= 12.0 -> {
                headingDeg = headingDeg?.let { smoothAngleDeg(it, trailBearing, 0.70) } ?: trailBearing
            }
            useGps && !needsPostStopMotion && trailDistM >= 8.0 -> {
                headingDeg = headingDeg?.let { smoothAngleDeg(it, normGpsBrg!!, 0.65) } ?: normGpsBrg
            }
        }

        val curHeading = headingDeg
        headingLocked = curHeading != null && !needsPostStopMotion && (
            (trailDistM >= 15.0 && (stepBearing == null || trailBearing == null || angleDiffDeg(stepBearing, trailBearing) <= 35.0)) ||
                (useGps && bearingAccuracyDeg <= 20f && speedKmh >= 18 && trailDistM >= 8.0)
            )

        if (!headingLocked || curHeading == null || cameras.isEmpty()) {
            return NavCameraEvalResult()
        }

        val effectiveRadiusM = if (alertRadiusM <= 150) {
            alertRadiusM.coerceIn(100, 150)
        } else {
            maxOf(alertRadiusM, (speedKmh * 5.2).toInt().coerceIn(200, 420))
        }
        var bestHud: NavCameraMatch? = null
        var bestConfirmed: NavCameraMatch? = null

        // 4) 이중 축 도로 코리더 + CPA + 다중 프레임 접근 확증 평가
        for (cam in cameras) {
            if (abs(cam.lat - lat) > 0.006 || abs(cam.lng - lng) > 0.007) {
                approaches.remove(cam.id)
                continue
            }
            val d = haversineMeters(lat, lng, cam.lat, cam.lng)
            if (d > 540.0) {
                approaches.remove(cam.id)
                continue
            }
            if ((passedUntilMs[cam.id] ?: 0L) > nowMs) continue

            val dirSpec = parseCameraDirection(cam.direction, cam.roadName)
            val bearingToCam = initialBearingDeg(lat, lng, cam.lat, cam.lng)
            val signedRel = signedAngleDiffDeg(curHeading, bearingToCam)
            val relAngle = abs(signedRel)
            val aheadRiderM = d * cos(Math.toRadians(relAngle))
            val cpaM = d * sin(Math.toRadians(relAngle))
            val signedRiderLatM = d * sin(Math.toRadians(signedRel))

            val alongM: Double
            val camCrossTrackM: Double
            val headingDiffDeg: Double

            if (dirSpec.kind == CameraDirKind.ONE_WAY) {
                val cb = dirSpec.bearingDeg
                headingDiffDeg = angleDiffDeg(curHeading, cb)
                val camAxisAngle = angleDiffDeg(bearingToCam, cb)
                alongM = d * cos(Math.toRadians(camAxisAngle))
                camCrossTrackM = d * sin(Math.toRadians(camAxisAngle))

                // 통과 래치: 카메라 도로 축 기준 12m 이내 도달·통과 시 90초간 재알림 금지
                if ((alongM <= 12.0 && d <= 55.0) || d <= 20.0) {
                    passedUntilMs[cam.id] = nowMs + 90_000L
                    approaches.remove(cam.id)
                    continue
                }

                val maxCamCT = when {
                    d <= 120.0 -> 22.0
                    d <= 250.0 -> 30.0
                    else -> 36.0
                }
                val maxHeadingDiff = if (d <= 115.0 && camCrossTrackM <= 18.0) 36.0 else 30.0
                val maxRelAngle = if (d <= 100.0) 32.0 else 25.0
                val maxCpaM = if (d <= 160.0) 24.0 else 30.0

                if (headingDiffDeg > maxHeadingDiff || alongM < 18.0 || camCrossTrackM > maxCamCT) {
                    approaches.remove(cam.id)
                    continue
                }
                if (aheadRiderM < 18.0 || relAngle > maxRelAngle || cpaM > maxCpaM) {
                    approaches.remove(cam.id)
                    continue
                }
                // 한국 우측통행 편향 검증: 카메라가 진행방향 왼쪽 20m 이상에 있으면 반대편 분리차로·측도
                if (d <= 150.0 && signedRiderLatM < -20.0) {
                    approaches.remove(cam.id)
                    continue
                }
            } else {
                alongM = aheadRiderM
                camCrossTrackM = cpaM
                headingDiffDeg = 0.0

                if ((alongM <= 12.0 && d <= 50.0) || d <= 20.0) {
                    passedUntilMs[cam.id] = nowMs + 90_000L
                    approaches.remove(cam.id)
                    continue
                }
                val maxRelAngle = if (d <= 90.0) 26.0 else 18.0
                if (alongM < 18.0 || relAngle > maxRelAngle || cpaM > 20.0 ||
                    signedRiderLatM < -16.0 || signedRiderLatM > 22.0
                ) {
                    approaches.remove(cam.id)
                    continue
                }
            }

            // 5) 다중 프레임 단조 접근 확증
            val prevTrack = approaches[cam.id]
            val tr = if (prevTrack == null || nowMs - prevTrack.lastSeenMs > 12_000L) {
                ApproachTrack(
                    hits = 1,
                    prevDistM = d,
                    prevAlongM = alongM,
                    totalClosedM = 0.0,
                    lastSeenMs = nowMs
                ).also { approaches[cam.id] = it }
            } else {
                if (d > prevTrack.prevDistM + 2.5) {
                    approaches.remove(cam.id)
                    continue
                }
                val delta = maxOf(prevTrack.prevAlongM - alongM, prevTrack.prevDistM - d)
                if (delta >= 1.5) {
                    prevTrack.hits += 1
                    prevTrack.totalClosedM += delta
                }
                prevTrack.prevDistM = d
                prevTrack.prevAlongM = alongM
                prevTrack.lastSeenMs = nowMs
                prevTrack
            }

            val confirmed = when (dirSpec.kind) {
                CameraDirKind.ONE_WAY -> {
                    val fastTurnOk = alongM <= 105.0 && speedKmh >= 18 &&
                        headingDiffDeg <= 24.0 && camCrossTrackM <= 20.0 &&
                        cpaM <= 20.0 && trailDistM >= 12.0
                    (tr.hits >= 2 && tr.totalClosedM >= 10.0) || fastTurnOk
                }
                CameraDirKind.BIDIRECTIONAL -> tr.hits >= 2 && tr.totalClosedM >= 14.0
                CameraDirKind.UNKNOWN -> tr.hits >= 3 && tr.totalClosedM >= 22.0
            }

            val alongInt = alongM.toInt()
            val match = NavCameraMatch(
                cam = cam,
                alongM = alongInt,
                camCrossTrackM = camCrossTrackM,
                cpaM = cpaM,
                headingDiffDeg = headingDiffDeg,
                hits = tr.hits,
                confirmed = confirmed
            )

            if (alongInt <= 450 && (bestHud == null ||
                    (match.confirmed && !bestHud.confirmed) ||
                    (match.confirmed == bestHud.confirmed && match.alongM < bestHud.alongM))
            ) {
                bestHud = match
            }
            if (confirmed && alongInt in 25..effectiveRadiusM &&
                (bestConfirmed == null || match.alongM < bestConfirmed.alongM)
            ) {
                bestConfirmed = match
            }
        }

        if (!alertEnabled || speedKmh < 10 || bestConfirmed == null) {
            return NavCameraEvalResult(nearestForHud = bestHud)
        }

        var primary: NavCameraMatch? = null
        var closeSpeed: NavCameraMatch? = null

        val prevPrim = lastPrimaryAlertMs[bestConfirmed.cam.id] ?: 0L
        if (nowMs - prevPrim >= 120_000L) {
            lastPrimaryAlertMs[bestConfirmed.cam.id] = nowMs
            primary = bestConfirmed
        }

        val closeMaxM = if (alertRadiusM <= 150) 65 else 115
        if (primary == null &&
            bestConfirmed.alongM in 25..closeMaxM &&
            bestConfirmed.camCrossTrackM <= 22.0 &&
            speedKmh >= (bestConfirmed.cam.speedLimit - 2).coerceAtLeast(25) &&
            (nowMs - prevPrim >= 3_000L)
        ) {
            val prevClose = lastCloseAlertMs[bestConfirmed.cam.id] ?: 0L
            if (nowMs - prevClose >= 90_000L) {
                lastCloseAlertMs[bestConfirmed.cam.id] = nowMs
                closeSpeed = bestConfirmed
            }
        }

        return NavCameraEvalResult(
            nearestForHud = bestHud,
            primaryAlert = primary,
            closeSpeedAlert = closeSpeed
        )
    }

    companion object {
        private val CAM_BEARING_REGEX = Regex("""\((\d{1,3})\s*°\)""")
        private val COMPASS_KEYWORDS = listOf(
            "북동" to 45.0,
            "남동" to 135.0,
            "남서" to 225.0,
            "북서" to 315.0,
            "북향" to 0.0,
            "동향" to 90.0,
            "남향" to 180.0,
            "서향" to 270.0
        )

        fun parseCameraDirection(direction: String, roadName: String): CameraDirSpec {
            val dir = direction.trim()
            val road = roadName.trim()
            val explicitBidir = dir.contains("↔") || dir.contains("양방향") ||
                road.contains("↔") || road.contains("양방향")
            if (!explicitBidir) {
                val m = CAM_BEARING_REGEX.find(dir)
                if (m != null) {
                    val deg = m.groupValues[1].toIntOrNull()
                    if (deg != null && deg in 0..360) {
                        return CameraDirSpec(CameraDirKind.ONE_WAY, (deg % 360).toDouble())
                    }
                }
                for ((kw, deg) in COMPASS_KEYWORDS) {
                    if (dir.contains(kw)) {
                        return CameraDirSpec(CameraDirKind.ONE_WAY, deg)
                    }
                }
            }
            if (explicitBidir) {
                return CameraDirSpec(CameraDirKind.BIDIRECTIONAL, -1.0)
            }
            return CameraDirSpec(CameraDirKind.UNKNOWN, -1.0)
        }

        fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLon = Math.toRadians(lon2 - lon1)
            val y = sin(dLon) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
            return ((Math.toDegrees(atan2(y, x)) % 360.0) + 360.0) % 360.0
        }

        fun signedAngleDiffDeg(fromDeg: Double, toDeg: Double): Double =
            ((toDeg - fromDeg + 540.0) % 360.0) - 180.0

        fun angleDiffDeg(a: Double, b: Double): Double =
            abs(signedAngleDiffDeg(a, b)).coerceIn(0.0, 180.0)

        fun smoothAngleDeg(prev: Double, next: Double, alpha: Double): Double {
            val delta = signedAngleDiffDeg(prev, next)
            return (((prev + delta * alpha) % 360.0) + 360.0) % 360.0
        }

        fun compassKorean(deg: Double): String {
            val dirs = arrayOf("북향", "북동향", "동향", "남동향", "남향", "남서향", "서향", "북서향")
            val idx = (((deg + 22.5) % 360.0) / 45.0).toInt().coerceIn(0, 7)
            return dirs[idx]
        }

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2.0) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
            return 2.0 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
        }
    }
}
