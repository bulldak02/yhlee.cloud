package cloud.yhlee.ledger

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 운행 시작~종료 동안만 동작하는 Foreground 위치·타이머·후면단속 TTS 경고 서비스.
 * - 운행시간 + 콜대기/조리대기/배달중 상태별 시간 1초 단위 측정
 * - GPS 기반 주행거리(km) 누적 및 경로 폴리라인 저장
 * - 로컬 DB + 서버 공유 후면단속카메라 접근 시 전방 300m / 120m 한국어 TTS 음성 경고
 * - 원터치 현재 위치 후면단속 제보 및 서버 공유 업로드
 */
class RideTrackerService : Service(), LocationListener, TextToSpeech.OnInitListener {

    private val handler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private lateinit var store: SecureAuthStore
    private lateinit var db: LocalLedgerDb

    private var locationManager: LocationManager? = null
    private var lastValidLocation: Location? = null
    private var lastTrackPointLoc: Location? = null
    private var headingAnchorLoc: Location? = null
    private var smoothedHeadingDeg: Double? = null
    private var lastHeadingUpdateMs: Long = 0L

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var cachedCameras: List<RearCameraRecord> = emptyList()
    private val lastAlertMsByCam = HashMap<Long, Long>()
    private val lastCloseAlertMsByCam = HashMap<Long, Long>()
    private val prevDistByCam = HashMap<Long, Double>()
    private val passedUntilMsByCam = HashMap<Long, Long>()
    private var tickCount = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!RideStateBus.isRunning) return
            RideStateBus.tickOneSecond()
            tickCount++
            if (tickCount % 15 == 0) {
                updateNotification()
                bgExecutor.execute { saveLiveDraftSync(applicationContext) }
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = SecureAuthStore(applicationContext)
        db = LocalLedgerDb(applicationContext)
        ensureChannel()
        tts = runCatching { TextToSpeech(applicationContext, this) }.getOrNull()
        reloadCamerasAsync()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.KOREA
            ttsReady = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSessionAndSave()
                return START_NOT_STICKY
            }
            ACTION_SET_PHASE -> {
                val name = intent.getStringExtra(EXTRA_PHASE) ?: return START_STICKY
                val phase = runCatching { RidePhase.valueOf(name) }.getOrNull() ?: return START_STICKY
                val marker = when (phase) {
                    RidePhase.DELIVERING -> "pickup"
                    RidePhase.WAIT_CALL -> "deliver"
                    else -> null
                }
                val outcome = RideStateBus.setPhase(phase, marker, phase.label)
                if (outcome.pickedUp) {
                    DeliveryEventPopup.showPickupComplete(
                        context = applicationContext,
                        platformLabel = "수동 전환",
                        cookWaitSec = outcome.cookWaitSec,
                        durationMs = -1L,
                        legDistanceKm = outcome.legDistanceKm,
                        legLabel = outcome.legLabel,
                        batchTotalKm = outcome.batchDistanceKm,
                        legDurationSec = outcome.legDurationSec,
                        batchDurationSec = outcome.batchDurationSec
                    )
                }
                updateNotification()
                bgExecutor.execute { saveLiveDraftSync(applicationContext) }
                return START_STICKY
            }
            ACTION_REPORT_CAMERA -> {
                reportCurrentCamera()
                return START_STICKY
            }
            ACTION_UNDO_LAST_CAMERA -> {
                undoLastCamera()
                return START_STICKY
            }
            ACTION_RELOAD_CAMERAS -> {
                reloadCamerasAsync(syncServer = false)
                return START_STICKY
            }
            else -> {
                if (!RideStateBus.isRunning) {
                    bgExecutor.execute { recoverInterruptedDraftIfAny(applicationContext) }
                    val startText = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
                    RideStateBus.startSession(startText, LocalDate.now().toString())
                    lastValidLocation = null
                    lastTrackPointLoc = null
                    headingAnchorLoc = null
                    smoothedHeadingDeg = null
                    lastHeadingUpdateMs = 0L
                    lastAlertMsByCam.clear()
                    lastCloseAlertMsByCam.clear()
                    prevDistByCam.clear()
                    passedUntilMsByCam.clear()
                    tickCount = 0
                    startForeground(NOTIF_ID, buildNotification())
                    startLocationUpdates()
                    reloadCamerasAsync(syncServer = true)
                    handler.removeCallbacks(ticker)
                    handler.postDelayed(ticker, 1000L)
                    LocalAccessibilityService.requestImmediatePhaseScan()
                    handler.postDelayed({ LocalAccessibilityService.requestImmediatePhaseScan() }, 800L)
                    QuickOverlayService.syncState(applicationContext)
                    speak("배달 운행을 시작합니다. 안전 운행하세요.")
                }
                return START_STICKY
            }
        }
    }

    private fun startLocationUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = lm
        runCatching {
            var gpsRegistered = false
            if (hasFine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2_000L, 8f, this, Looper.getMainLooper())
                gpsRegistered = true
            }
            // GPS 사용 가능 시 NETWORK_PROVIDER 동시 요청을 생략해 Google Play 서비스 Wi-Fi/셀 스캔 배터리 소모 방지
            if (!gpsRegistered && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 12_000L, 25f, this, Looper.getMainLooper())
            }
            val seed = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (seed != null) {
                RideStateBus.updateLocation(seed.latitude, seed.longitude, 0.0, 0, true)
                lastValidLocation = seed
                lastTrackPointLoc = seed
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!RideStateBus.isRunning) return
        val acc = if (location.hasAccuracy()) location.accuracy else 15f
        if (acc > 75f) return

        var addedKm = 0.0
        var impliedKmh = 0.0
        val prev = lastValidLocation
        if (prev != null && acc <= 45f) {
            val stepM = prev.distanceTo(location)
            val dtSec = ((location.time - prev.time).coerceAtLeast(1000L)) / 1000.0
            impliedKmh = (stepM / dtSec) * 3.6
            if (stepM in 4.0f..550.0f && impliedKmh <= 150.0) {
                addedKm = stepM / 1000.0
            }
        }
        if (acc <= 45f) lastValidLocation = location

        val speedKmh = when {
            location.hasSpeed() && location.speed >= 0f -> (location.speed * 3.6f).toInt()
            impliedKmh in 2.0..150.0 -> impliedKmh.toInt()
            else -> 0
        }
        updateTravelHeading(location, speedKmh)
        val recordTrack = acc <= 45f && (lastTrackPointLoc == null || lastTrackPointLoc!!.distanceTo(location) >= 35f)
        if (recordTrack) lastTrackPointLoc = location

        RideStateBus.updateLocation(location.latitude, location.longitude, addedKm, speedKmh, recordTrack)
        checkRearCameras(location.latitude, location.longitude, speedKmh)
    }

    private fun updateTravelHeading(location: Location, speedKmh: Int) {
        val nowMs = System.currentTimeMillis()
        val hasGoodBearing = location.hasBearing() && speedKmh >= 8 &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                !location.hasBearingAccuracy() ||
                location.bearingAccuracyDegrees <= 50f)
        if (hasGoodBearing) {
            val b = ((location.bearing.toDouble() % 360.0) + 360.0) % 360.0
            smoothedHeadingDeg = smoothedHeadingDeg?.let { smoothAngleDeg(it, b, 0.7) } ?: b
            lastHeadingUpdateMs = nowMs
            headingAnchorLoc = location
            return
        }
        val anchor = headingAnchorLoc
        if (anchor == null) {
            headingAnchorLoc = location
            return
        }
        if (anchor.distanceTo(location) >= 8f) {
            val b = initialBearingDeg(anchor.latitude, anchor.longitude, location.latitude, location.longitude)
            smoothedHeadingDeg = smoothedHeadingDeg?.let { smoothAngleDeg(it, b, 0.7) } ?: b
            lastHeadingUpdateMs = nowMs
            headingAnchorLoc = location
        }
    }

    @Deprecated("Deprecated in API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    /**
     * 내비게이션 방식의 전방 예측 후면단속 경고:
     * 1) 진행 방위각 기준 전방 코리더(각도 ≤38°, 도로 측면 이격 ≤50~70m, 전방거리 ≥15m)만 인정 → 옆 골목·단지·지나친 지점 차단
     * 2) 카메라 단속 방향 방위각이 있으면 진행 방향과 ≤55° 일치할 때만 알림 → 반대 차선 오작동 차단
     * 3) 실제 접근(거리 감소) 및 주행 속도 ≥10km/h 확인 → 신호 대기·정차 중 반복 알림 차단
     * 4) 1단계 전방 예고(1회) + 2단계 근접 과속 시에만 감속 경고
     */
    private fun checkRearCameras(lat: Double, lng: Double, speedKmh: Int) {
        val cams = cachedCameras
        val nowMs = System.currentTimeMillis()
        // 신호대기(60~120초) 후에도 직전 주행 방위각을 3분간 유지해 교차로 직후 카메라 누락 방지
        val heading = smoothedHeadingDeg?.takeIf { nowMs - lastHeadingUpdateMs <= 180_000L }
        if (cams.isEmpty() || heading == null) {
            RideStateBus.updateNearestCamera("", -1, 50)
            return
        }
        val alertRadiusM = store.getCameraAlertRadiusM()
        val effectiveRadiusM = maxOf(alertRadiusM, (speedKmh * 5).coerceIn(220, 420))

        var bestCam: RearCameraRecord? = null
        var bestAheadM = Double.MAX_VALUE

        for (cam in cams) {
            if (abs(cam.lat - lat) > 0.006 || abs(cam.lng - lng) > 0.007) {
                prevDistByCam.remove(cam.id)
                continue
            }
            val d = haversineMeters(lat, lng, cam.lat, cam.lng)
            val prevD = prevDistByCam[cam.id]
            prevDistByCam[cam.id] = d
            if (d > 540.0) continue

            val camBearing = parseCameraBearingDeg(cam.direction, cam.roadName)
            if (camBearing >= 0.0 && angleDiffDeg(heading, camBearing) > 65.0) continue

            val bearingToCam = initialBearingDeg(lat, lng, cam.lat, cam.lng)
            val relAngle = angleDiffDeg(heading, bearingToCam)
            val aheadM = d * cos(Math.toRadians(relAngle))
            val lateralM = d * sin(Math.toRadians(relAngle))

            if ((prevD != null && prevD < 65.0 && aheadM < 10.0) || d < 25.0) {
                passedUntilMsByCam[cam.id] = nowMs + 60_000L
            }
            if ((passedUntilMsByCam[cam.id] ?: 0L) > nowMs) continue

            if (aheadM < 15.0) continue
            val maxLateralM = if (d > 150.0) 85.0 else 65.0
            if (relAngle > 48.0 || lateralM > maxLateralM) continue

            if (prevD != null && d > prevD + 8.0) continue

            if (aheadM < bestAheadM) {
                bestAheadM = aheadM
                bestCam = cam
            }
        }

        if (bestCam == null || bestAheadM > 460.0) {
            RideStateBus.updateNearestCamera("", -1, 50)
            return
        }

        val aheadInt = bestAheadM.toInt()
        RideStateBus.updateNearestCamera(bestCam.roadName, aheadInt, bestCam.speedLimit)

        if (!store.isCameraAlertEnabled() || speedKmh < 6) return

        // 교차로 회전 직후 30~89m 진입 사각지대 제거 (120초 쿨다운으로 1대당 1회 예고)
        if (aheadInt in 30..effectiveRadiusM) {
            val prevAlert = lastAlertMsByCam[bestCam.id] ?: 0L
            if (nowMs - prevAlert >= 120_000L) {
                lastAlertMsByCam[bestCam.id] = nowMs
                playChime()
                val rounded = if (aheadInt >= 90) (((aheadInt + 25) / 50) * 50).coerceAtLeast(100) else aheadInt
                val shown = CameraAlertPopup.show(
                    context = this,
                    roadName = bestCam.roadName,
                    distanceM = rounded,
                    speedLimit = bestCam.speedLimit,
                    currentSpeedKmh = speedKmh,
                    urgent = false,
                    durationMs = 2_400L
                )
                if (LocalAccessibilityService.isDiagModeEnabled(applicationContext)) {
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                    LocalAccessibilityService.appendDump(
                        applicationContext,
                        "[$ts] [POPUP] CAM ${bestCam.roadName} | ${rounded}m | spd=${speedKmh} | shown=$shown (${CameraAlertPopup.lastShowDetail})\n"
                    )
                }
                speak("전방 약 ${rounded}미터, 시속 ${bestCam.speedLimit}킬로미터 후면 단속카메라입니다.")
            }
        }
        if (aheadInt in 25..115 && speedKmh >= (bestCam.speedLimit - 3).coerceAtLeast(25)) {
            val prevClose = lastCloseAlertMsByCam[bestCam.id] ?: 0L
            if (nowMs - prevClose >= 90_000L) {
                lastCloseAlertMsByCam[bestCam.id] = nowMs
                playBeep()
                val shown = CameraAlertPopup.show(
                    context = this,
                    roadName = bestCam.roadName,
                    distanceM = aheadInt,
                    speedLimit = bestCam.speedLimit,
                    currentSpeedKmh = speedKmh,
                    urgent = true,
                    durationMs = 2_400L
                )
                if (LocalAccessibilityService.isDiagModeEnabled(applicationContext)) {
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                    LocalAccessibilityService.appendDump(
                        applicationContext,
                        "[$ts] [POPUP] CAM_URGENT ${bestCam.roadName} | ${aheadInt}m | spd=${speedKmh} | shown=$shown (${CameraAlertPopup.lastShowDetail})\n"
                    )
                }
                speak("후면 단속 구간입니다. 속도를 줄이세요.")
            }
        }
    }

    private fun reportCurrentCamera() {
        val snap = RideStateBus.snapshot()
        val lat = snap.lastLat
        val lng = snap.lastLng
        if (lat == null || lng == null) {
            speak("GPS 위치를 아직 수신하지 못했습니다.")
            return
        }
        val dirLabel = smoothedHeadingDeg?.let { "${compassKorean(it)} (${it.toInt()}°)" }.orEmpty()
        bgExecutor.execute {
            val label = "라이더 제보 (${SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date())})"
            val id = db.insertRearCamera(lat, lng, label, dirLabel, 50, "user", "운행 중 원터치 제보")
            if (id > 0L) {
                RideStateBus.addCameraMarker(lat, lng, label)
                cachedCameras = db.listRearCameras()
                db.addLog("후면단속", "ok", "현재 위치 후면단속 지점 등록 (${String.format(Locale.US, "%.5f, %.5f", lat, lng)}) $dirLabel")
                if (store.isLoggedIn()) {
                    CameraSyncClient.pushToServer(
                        store.getServerUrl(),
                        store.getSessionCookie(),
                        lat,
                        lng,
                        label,
                        dirLabel,
                        50,
                        "로컬 앱 원터치 제보"
                    )
                }
                speak("현재 위치에 후면 단속카메라가 등록되었습니다.")
            } else {
                speak("이미 근처에 등록된 단속 지점입니다.")
            }
        }
    }

    private fun undoLastCamera() {
        bgExecutor.execute {
            val latest = db.getLatestUserRearCamera()
            if (latest == null) {
                speak("취소할 최근 제보 기록이 없습니다.")
                return@execute
            }
            db.deleteRearCamera(latest.id)
            cachedCameras = db.listRearCameras()
            if (store.isLoggedIn()) {
                CameraSyncClient.deleteNearOnServer(store.getServerUrl(), store.getSessionCookie(), latest.lat, latest.lng)
            }
            db.addLog("후면단속", "ok", "최근 제보 취소 삭제: ${latest.roadName}")
            speak("방금 제보한 단속 지점을 취소했습니다.")
        }
    }

    private fun reloadCamerasAsync(syncServer: Boolean = false) {
        bgExecutor.execute {
            if (syncServer && store.isLoggedIn()) {
                CameraSyncClient.pullFromServer(store.getServerUrl(), store.getSessionCookie(), db)
            }
            cachedCameras = db.listRearCameras()
        }
    }

    private fun stopSessionAndSave() {
        handler.removeCallbacks(ticker)
        runCatching { locationManager?.removeUpdates(this) }
        val workDate = RideStateBus.getStartedWorkDate()
        val exported = RideStateBus.finishAndExport()
        QuickOverlayService.syncState(applicationContext)
        if (exported != null) {
            val (snap, jsonPair) = exported
            speak("운행을 종료하고 기록을 저장했습니다.")
            if (snap.durationSec >= 30L) {
                val endedAt = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
                // 중요: SQLite 저장이 완전히 끝난 뒤에 stopSelf()를 호출해야 onDestroy()에서 저장 작업이 유실되지 않는다.
                bgExecutor.execute {
                    try {
                        db.insertRideSession(
                            workDate = workDate,
                            startedAt = snap.startedAtText,
                            endedAt = endedAt,
                            durationSec = snap.durationSec,
                            waitCallSec = snap.waitCallSec,
                            waitCookSec = snap.waitCookSec,
                            deliveringSec = snap.deliveringSec,
                            distanceKm = snap.distanceKm,
                            completedOrders = snap.completedOrders,
                            trackJson = jsonPair.first,
                            eventsJson = jsonPair.second,
                            memo = "GPS 자동 운행 기록"
                        )
                        db.addLog(
                            "운행기록",
                            "ok",
                            "운행 종료 · ${formatMin(snap.durationSec)} · ${String.format(Locale.US, "%.1f", snap.distanceKm)}km · 완료 ${snap.completedOrders}건"
                        )
                        clearLiveDraft(applicationContext)
                        BackupManager.writeAutoSnapshot(applicationContext, store.getUsername())
                    } finally {
                        handler.post {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
                return
            } else {
                bgExecutor.execute { clearLiveDraft(applicationContext) }
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun playChime() {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 75)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            handler.postDelayed({ runCatching { tg.release() } }, 350L)
        }
    }

    private fun playBeep() {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 90)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
            handler.postDelayed({ runCatching { tg.release() } }, 450L)
        }
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        runCatching {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ride_${System.currentTimeMillis()}")
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "배달 운행·후면단속 안내",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "운행 시간·주행거리 측정 및 후면단속카메라 접근 경고"
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val snap = RideStateBus.snapshot()
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val camPart = if (snap.nearestCameraDistM in 1..400) " · ⚠️후면단속 ${snap.nearestCameraDistM}m" else ""
        val content = "${snap.phase.label} · ${formatMin(snap.durationSec)} · ${String.format(Locale.US, "%.1f", snap.distanceKm)}km$camPart"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scooter)
            .setContentTitle("배달장부 운행 중 (${snap.completedOrders}건)")
            .setContentText(content)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun formatMin(sec: Long): String {
        val m = sec / 60
        val h = m / 60
        val rm = m % 60
        return if (h > 0) "${h}시간 ${rm}분" else "${rm}분 ${sec % 60}초"
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        CameraAlertPopup.dismiss(applicationContext)
        DeliveryEventPopup.dismiss(applicationContext)
        runCatching { locationManager?.removeUpdates(this) }
        if (RideStateBus.isRunning) {
            runCatching { saveLiveDraftSync(applicationContext) }
        }
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        // shutdownNow()는 대기 중인 SQLite 저장 작업을 강제 취소하므로 절대 사용하지 않고 graceful shutdown() 사용
        bgExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "cloud.yhlee.ledger.RIDE_START"
        const val ACTION_STOP = "cloud.yhlee.ledger.RIDE_STOP"
        const val ACTION_SET_PHASE = "cloud.yhlee.ledger.RIDE_SET_PHASE"
        const val ACTION_REPORT_CAMERA = "cloud.yhlee.ledger.RIDE_REPORT_CAM"
        const val ACTION_UNDO_LAST_CAMERA = "cloud.yhlee.ledger.RIDE_UNDO_CAM"
        const val ACTION_RELOAD_CAMERAS = "cloud.yhlee.ledger.RIDE_RELOAD_CAMS"
        const val EXTRA_PHASE = "phase"

        private const val CHANNEL_ID = "ride_tracker_channel"
        private const val NOTIF_ID = 4102
        private const val DRAFT_FILE_NAME = "active_ride_draft.json"
        private val draftLock = Any()

        fun saveLiveDraftSync(context: Context) {
            val exported = RideStateBus.exportCurrentForCheckpoint() ?: return
            val (snap, jsonPair) = exported
            if (snap.durationSec < 10L) return
            val payload = JSONObject().apply {
                put("work_date", RideStateBus.getStartedWorkDate())
                put("started_at", snap.startedAtText)
                put("ended_at", SimpleDateFormat("HH:mm", Locale.KOREA).format(Date()))
                put("duration_sec", snap.durationSec)
                put("wait_call_sec", snap.waitCallSec)
                put("wait_cook_sec", snap.waitCookSec)
                put("delivering_sec", snap.deliveringSec)
                put("distance_km", Math.round(snap.distanceKm * 100.0) / 100.0)
                put("completed_orders", snap.completedOrders)
                put("track_json", jsonPair.first)
                put("events_json", jsonPair.second)
                put("saved_at_ms", System.currentTimeMillis())
            }.toString()
            synchronized(draftLock) {
                runCatching {
                    val dst = File(context.filesDir, DRAFT_FILE_NAME)
                    val tmp = File(context.filesDir, "$DRAFT_FILE_NAME.tmp")
                    tmp.writeText(payload, Charsets.UTF_8)
                    if (!tmp.renameTo(dst)) {
                        dst.writeText(payload, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }

        fun clearLiveDraft(context: Context) {
            synchronized(draftLock) {
                runCatching { File(context.filesDir, DRAFT_FILE_NAME).delete() }
                runCatching { File(context.filesDir, "$DRAFT_FILE_NAME.tmp").delete() }
            }
        }

        /**
         * 앱 업데이트·OS 강제종료 등으로 운행 종료 버튼을 누르지 못한 미저장 운행 초안이 있으면 자동 복구 저장한다.
         */
        fun recoverInterruptedDraftIfAny(context: Context): String? {
            if (RideStateBus.isRunning) return null
            val raw = synchronized(draftLock) {
                val f = File(context.filesDir, DRAFT_FILE_NAME)
                if (!f.exists()) return null
                val txt = runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
                runCatching { f.delete() }
                txt
            } ?: return null
            return runCatching {
                val obj = JSONObject(raw)
                val dur = obj.optLong("duration_sec", 0L)
                if (dur < 30L) return@runCatching null
                val workDate = obj.optString("work_date", LocalDate.now().toString()).ifBlank { LocalDate.now().toString() }
                val startedAt = obj.optString("started_at", "")
                val endedAt = obj.optString("ended_at", "")
                val distKm = obj.optDouble("distance_km", 0.0)
                val orders = obj.optInt("completed_orders", 0)
                val db = LocalLedgerDb(context.applicationContext)
                db.insertRideSession(
                    workDate = workDate,
                    startedAt = startedAt,
                    endedAt = endedAt,
                    durationSec = dur,
                    waitCallSec = obj.optLong("wait_call_sec", 0L),
                    waitCookSec = obj.optLong("wait_cook_sec", 0L),
                    deliveringSec = obj.optLong("delivering_sec", 0L),
                    distanceKm = distKm,
                    completedOrders = orders,
                    trackJson = obj.optString("track_json", "[]"),
                    eventsJson = obj.optString("events_json", "[]"),
                    memo = "GPS 자동 운행 기록 (중단 자동복구)"
                )
                val mins = (dur + 30L) / 60L
                val durLabel = if (mins >= 60L) "${mins / 60}시간 ${mins % 60}분" else "${mins}분"
                db.addLog("운행복구", "ok", "미저장 운행 자동 복구 · $workDate $startedAt~$endedAt ($durLabel · ${String.format(Locale.US, "%.1f", distKm)}km · ${orders}건)")
                val store = SecureAuthStore(context.applicationContext)
                BackupManager.writeAutoSnapshot(context.applicationContext, store.getUsername())
                "이전 미저장 운행($startedAt~$endedAt · $durLabel)을 자동 복구했습니다!"
            }.getOrNull()
        }

        private val CAM_BEARING_REGEX = Regex("""\((\d{1,3})\s*°\)""")

        fun parseCameraBearingDeg(direction: String, roadName: String): Double {
            if (direction.contains("↔") || direction.contains("양방향") ||
                roadName.contains("↔") || roadName.contains("양방향")
            ) return -1.0
            val m = CAM_BEARING_REGEX.find(direction) ?: return -1.0
            val deg = m.groupValues[1].toIntOrNull() ?: return -1.0
            return if (deg in 0..360) (deg % 360).toDouble() else -1.0
        }

        fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLon = Math.toRadians(lon2 - lon1)
            val y = sin(dLon) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
            return ((Math.toDegrees(atan2(y, x)) % 360.0) + 360.0) % 360.0
        }

        fun angleDiffDeg(a: Double, b: Double): Double {
            val diff = abs(((a - b + 540.0) % 360.0) - 180.0)
            return diff.coerceIn(0.0, 180.0)
        }

        fun smoothAngleDeg(prev: Double, next: Double, alpha: Double): Double {
            val delta = ((next - prev + 540.0) % 360.0) - 180.0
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
