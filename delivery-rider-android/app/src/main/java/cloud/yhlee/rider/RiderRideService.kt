package cloud.yhlee.rider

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
import android.widget.Toast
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
 * 웹 연동 버전용 Foreground GPS 운행·시급·후면단속 TTS 서비스.
 * - 운행 종료 시 GPS 주행거리·콜/조리대기·경로 타임라인을 delivery.yhlee.cloud(/api/webhook/ride)로 자동 전송
 * - 오프라인 시 QueueDbHelper 대기열에 보관 후 자동 재전송
 * - 원터치 후면단속 제보 시 로컬 캐시 + 서버 공유 DB(/api/webhook/camera) 동시 등록
 */
class RiderRideService : Service(), LocationListener, TextToSpeech.OnInitListener {

    private val handler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private lateinit var store: SecureStore
    private lateinit var db: QueueDbHelper

    private var locationManager: LocationManager? = null
    private var lastValidLocation: Location? = null
    private var lastTrackPointLoc: Location? = null
    private val navEngine = RearCameraNavEngine()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var cachedCameras: List<RearCameraRecord> = emptyList()
    private var tickCount = 0

    private data class PendingCameraReport(
        var anchorLat: Double?,
        var anchorLng: Double?,
        val startedAtMs: Long,
        val standalone: Boolean,
        val samples: ArrayList<GpsTrailSample> = ArrayList()
    )

    private var pendingReport: PendingCameraReport? = null
    private var standaloneGpsActive = false

    private val reportTicker = object : Runnable {
        override fun run() {
            val pr = pendingReport ?: return
            val elapsedMs = System.currentTimeMillis() - pr.startedAtMs
            val remSec = ((REPORT_WINDOW_MS - elapsedMs + 999L) / 1000L).toInt().coerceAtLeast(0)
            reportCountdownSec = remSec
            if (pr.standalone && !RiderRideStateBus.isRunning) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildReportNotification("진행 방향 자동 계산 중 · ${remSec}초 남음 (이동해 주세요)"))
            }
            if (elapsedMs >= REPORT_WINDOW_MS) {
                finalizePendingCameraReport(timedOut = true)
            } else {
                handler.postDelayed(this, 1_000L)
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!RiderRideStateBus.isRunning) return
            RiderRideStateBus.tickOneSecond()
            val cookAlert = RiderRideStateBus.checkCookWaitFiveMinAlert()
            if (cookAlert != null) {
                val (plat, waitedSec) = cookAlert
                val (storeName, orderCode) = RiderAccessibilityService.currentCookWaitInfo()
                val shown = DeliveryEventPopup.showCookWaitAlert(
                    context = applicationContext,
                    platformLabel = plat,
                    cookWaitSec = waitedSec,
                    storeName = storeName,
                    orderCode = orderCode,
                    durationMs = 3_000L
                )
                if (shown || DeliveryEventPopup.lastShowDetail != "skip:screen_off") {
                    RiderRideStateBus.markCookWaitFiveMinAlerted()
                }
            }
            tickCount++
            if (tickCount % 15 == 0) {
                updateNotification()
                bgExecutor.execute { saveLiveDraftSync(applicationContext) }
            }
            if (tickCount % 30 == 0) {
                refreshTodaySummaryAsync()
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = SecureStore(applicationContext)
        db = QueueDbHelper(applicationContext)
        ensureChannel()
        tts = runCatching { TextToSpeech(applicationContext, this) }.getOrNull()
        reloadCamerasAsync(syncServer = true)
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
                stopSessionAndUpload()
                return START_NOT_STICKY
            }
            ACTION_SET_PHASE -> {
                val name = intent.getStringExtra(EXTRA_PHASE) ?: return START_STICKY
                val phase = runCatching { RiderPhase.valueOf(name) }.getOrNull() ?: return START_STICKY
                val marker = when (phase) {
                    RiderPhase.DELIVERING -> "pickup"
                    RiderPhase.WAIT_CALL -> "deliver"
                    else -> null
                }
                val outcome = RiderRideStateBus.setPhase(phase, marker, phase.label)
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
                refreshTodaySummaryAsync()
                RiderQuickOverlayService.syncState(applicationContext)
                bgExecutor.execute { saveLiveDraftSync(applicationContext) }
                return START_STICKY
            }
            ACTION_REFRESH_SUMMARY -> {
                if (RiderRideStateBus.isRunning) {
                    updateNotification()
                    if (intent.getBooleanExtra(EXTRA_FETCH_SERVER, true)) {
                        refreshTodaySummaryAsync()
                    }
                }
                return START_STICKY
            }
            ACTION_REPORT_CAMERA -> {
                reportCurrentCamera()
                return START_STICKY
            }
            ACTION_CANCEL_CAMERA_REPORT -> {
                cancelPendingCameraReport(notifyUser = true)
                return START_NOT_STICKY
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
                if (!RiderRideStateBus.isRunning) {
                    bgExecutor.execute { recoverInterruptedDraftIfAny(applicationContext) }
                    val startText = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
                    RiderRideStateBus.startSession(startText, LocalDate.now().toString())
                    lastValidLocation = null
                    lastTrackPointLoc = null
                    navEngine.reset()
                    tickCount = 0
                    startForeground(NOTIF_ID, buildNotification())
                    refreshTodaySummaryAsync()
                    startLocationUpdates()
                    reloadCamerasAsync(syncServer = true)
                    handler.removeCallbacks(ticker)
                    handler.postDelayed(ticker, 1000L)
                    RiderAccessibilityService.requestImmediatePhaseScan()
                    handler.postDelayed({ RiderAccessibilityService.requestImmediatePhaseScan() }, 800L)
                    RiderQuickOverlayService.syncState(applicationContext)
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
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 5f, this, Looper.getMainLooper())
                gpsRegistered = true
            }
            // GPS 사용 가능 시 NETWORK_PROVIDER 동시 요청을 생략해 Google Play 서비스 Wi-Fi/셀 스캔 배터리 소모 방지
            if (!gpsRegistered && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 12_000L, 25f, this, Looper.getMainLooper())
            }
            val seed = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (seed != null) {
                RiderRideStateBus.updateLocation(seed.latitude, seed.longitude, 0.0, 0, true)
                lastValidLocation = seed
                lastTrackPointLoc = seed
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        val acc = if (location.hasAccuracy()) location.accuracy else 15f
        val nowMs = System.currentTimeMillis()

        // 진행 중인 30초 단속제보 방향 측정이 있으면 운행 중 여부와 무관하게 GPS 샘플을 수집
        if (pendingReport != null && acc <= 60f) {
            handlePendingCameraLocation(location, acc, nowMs)
        }

        if (!RiderRideStateBus.isRunning) return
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
        val gpsBrg = if (location.hasBearing()) location.bearing.toDouble() else null
        val brgAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy()) {
            location.bearingAccuracyDegrees
        } else {
            if (location.hasBearing()) 20f else 999f
        }
        // 카메라 DB가 비어 있더라도 최근 30초 주행 이력은 항상 누적해 제보 시 즉시 방향 계산 가능
        navEngine.recordGpsSampleFor30s(nowMs, location.latitude, location.longitude, acc, speedKmh, gpsBrg, brgAcc)

        val recordTrack = acc <= 45f && (lastTrackPointLoc == null || lastTrackPointLoc!!.distanceTo(location) >= 35f)
        if (recordTrack) lastTrackPointLoc = location

        RiderRideStateBus.updateLocation(location.latitude, location.longitude, addedKm, speedKmh, recordTrack)
        checkRearCameras(location, acc, speedKmh)
    }

    @Deprecated("Deprecated in API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    /**
     * 내비게이션형 정밀 후면단속 경고 (RearCameraNavEngine):
     * - GPS 궤적 + 유턴/급회전 즉시 스냅 + 정차 후 재출발 변위 검증 + GPS 베어링 교차 검증
     * - 카메라 도로 축 수직 이격(camCrossTrack) + 방위각 일치(≤30°) + CPA 최근접거리 + 우측통행 편향
     * - 다중 프레임 단조 접근 확증 후 1차 예고 및 2차 과속 감속 경고 발동
     */
    private fun checkRearCameras(location: Location, acc: Float, speedKmh: Int) {
        val cams = cachedCameras
        if (cams.isEmpty()) {
            RiderRideStateBus.updateNearestCamera("", -1, 50)
            return
        }
        val gpsBrg = if (location.hasBearing()) location.bearing.toDouble() else null
        val brgAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy()) {
            location.bearingAccuracyDegrees
        } else {
            if (location.hasBearing()) 20f else 999f
        }
        val eval = navEngine.onLocationFix(
            nowMs = System.currentTimeMillis(),
            lat = location.latitude,
            lng = location.longitude,
            accuracyM = acc,
            speedKmh = speedKmh,
            gpsBearingDeg = gpsBrg,
            bearingAccuracyDeg = brgAcc,
            cameras = cams,
            alertRadiusM = store.getCameraAlertRadiusM(),
            alertEnabled = store.isCameraAlertEnabled()
        )

        val hudMatch = eval.nearestForHud
        if (hudMatch != null) {
            RiderRideStateBus.updateNearestCamera(hudMatch.cam.roadName, hudMatch.alongM, hudMatch.cam.speedLimit)
        } else {
            RiderRideStateBus.updateNearestCamera("", -1, 50)
        }

        eval.primaryAlert?.let { m ->
            playChime()
            val rounded = if (m.alongM >= 90) (((m.alongM + 25) / 50) * 50).coerceAtLeast(100) else m.alongM
            val shown = CameraAlertPopup.show(
                context = this,
                roadName = m.cam.roadName,
                distanceM = rounded,
                speedLimit = m.cam.speedLimit,
                currentSpeedKmh = speedKmh,
                urgent = false,
                durationMs = 2_400L
            )
            if (RiderAccessibilityService.isDiagModeEnabled(applicationContext)) {
                val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                RiderAccessibilityService.appendDump(
                    applicationContext,
                    "[$ts] [POPUP] CAM ${m.cam.roadName} | ${rounded}m (ct=${m.camCrossTrackM.toInt()}m,cpa=${m.cpaM.toInt()}m,hd=${m.headingDiffDeg.toInt()}°,hits=${m.hits}) | spd=${speedKmh} | shown=$shown (${CameraAlertPopup.lastShowDetail})\n"
                )
            }
            speak("전방 약 ${rounded}미터, 시속 ${m.cam.speedLimit}킬로미터 후면 단속카메라입니다.")
        }

        eval.closeSpeedAlert?.let { m ->
            playBeep()
            val shown = CameraAlertPopup.show(
                context = this,
                roadName = m.cam.roadName,
                distanceM = m.alongM,
                speedLimit = m.cam.speedLimit,
                currentSpeedKmh = speedKmh,
                urgent = true,
                durationMs = 2_400L
            )
            if (RiderAccessibilityService.isDiagModeEnabled(applicationContext)) {
                val ts = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date())
                RiderAccessibilityService.appendDump(
                    applicationContext,
                    "[$ts] [POPUP] CAM_URGENT ${m.cam.roadName} | ${m.alongM}m (ct=${m.camCrossTrackM.toInt()}m,hd=${m.headingDiffDeg.toInt()}°) | spd=${speedKmh} | shown=$shown (${CameraAlertPopup.lastShowDetail})\n"
                )
            }
            speak("후면 단속 구간입니다. 속도를 줄이세요.")
        }
    }

    private fun showServiceToast(msg: String) {
        handler.post {
            runCatching { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
        }
    }

    private fun reportCurrentCamera() {
        val nowMs = System.currentTimeMillis()
        val standalone = !RiderRideStateBus.isRunning
        if (standalone) {
            startForeground(NOTIF_ID, buildReportNotification("GPS 위치 확인 및 30초 방향 측정 준비 중..."))
        }

        if (pendingReport != null) {
            showServiceToast("📡 이미 단속 방향 측정 중입니다 (${reportCountdownSec}초 남음).")
            return
        }

        val snap = RiderRideStateBus.snapshot()
        val curLat = snap.lastLat
        val curLng = snap.lastLng

        // 1) 운행 중이며 직전 30초 주행 GPS 궤적(≥18m)이 이미 충분히 쌓여 있으면 즉시 방향 계산 후 등록
        if (!standalone && curLat != null && curLng != null) {
            val pastEst = navEngine.getLast30sTravelHeading(nowMs)
            if (pastEst != null && pastEst.spanMeters >= 18.0) {
                commitRearCameraReport(
                    lat = curLat,
                    lng = curLng,
                    headingEstimate = pastEst,
                    sourceNote = "직전 30초 GPS 자동계산 (${pastEst.spanMeters.toInt()}m)"
                )
                return
            }
        }

        // 2) 비운행 상태이거나 직전 30초 이동 이력이 부족(정차·신호대기·방금 시작)하면
        //    현재 위치를 앵커로 고정하고 최대 30초간 GPS를 수집해 진행 방향(후면카메라 단속 방향)을 자동 계산
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            showServiceToast("GPS 위치 권한이 없어 단속 제보를 진행할 수 없습니다.")
            if (standalone) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        var seedLat = curLat
        var seedLng = curLng
        val seedSamples = ArrayList<GpsTrailSample>()
        if (seedLat == null || seedLng == null) {
            val seed = runCatching {
                lm?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            }.getOrNull()
            if (seed != null) {
                val ageMs = nowMs - seed.time
                val acc = if (seed.hasAccuracy()) seed.accuracy else 25f
                if (ageMs in 0L..20_000L && acc <= 45f) {
                    seedLat = seed.latitude
                    seedLng = seed.longitude
                    seedSamples.add(
                        GpsTrailSample(
                            tsMs = nowMs,
                            lat = seed.latitude,
                            lng = seed.longitude,
                            accuracyM = acc,
                            speedKmh = if (seed.hasSpeed()) (seed.speed * 3.6f).toInt() else 0,
                            gpsBearingDeg = if (seed.hasBearing()) seed.bearing.toDouble() else null,
                            bearingAccDeg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && seed.hasBearingAccuracy()) seed.bearingAccuracyDegrees else 25f
                        )
                    )
                }
            }
        } else {
            seedSamples.add(GpsTrailSample(nowMs, seedLat, seedLng, 15f, 0, null, 999f))
        }

        pendingReport = PendingCameraReport(
            anchorLat = seedLat,
            anchorLng = seedLng,
            startedAtMs = nowMs,
            standalone = standalone,
            samples = seedSamples
        )
        isReportingCamera30s = true
        reportCountdownSec = (REPORT_WINDOW_MS / 1000L).toInt()

        if (standalone) {
            startStandaloneReportGps()
        }
        handler.removeCallbacks(reportTicker)
        handler.postDelayed(reportTicker, 1_000L)

        showServiceToast("📷 단속 위치 저장! 최대 30초간 이동 방향을 GPS로 측정해 후면카메라를 자동 등록합니다.")
        speak("단속 위치를 잡았습니다. 앞으로 이동하시면 최대 30초 안에 방향을 자동 계산해 등록합니다.")
    }

    private fun startStandaloneReportGps() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = lm
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        runCatching {
            if (hasFine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 2f, this, Looper.getMainLooper())
                standaloneGpsActive = true
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2_000L, 5f, this, Looper.getMainLooper())
                standaloneGpsActive = true
            }
        }
    }

    private fun handlePendingCameraLocation(location: Location, acc: Float, nowMs: Long) {
        val pr = pendingReport ?: return
        if (pr.anchorLat == null || pr.anchorLng == null) {
            pr.anchorLat = location.latitude
            pr.anchorLng = location.longitude
        }
        val speedKmh = if (location.hasSpeed() && location.speed >= 0f) (location.speed * 3.6f).toInt() else 0
        val gpsBrg = if (location.hasBearing()) location.bearing.toDouble() else null
        val brgAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy()) {
            location.bearingAccuracyDegrees
        } else {
            if (location.hasBearing()) 20f else 999f
        }
        pr.samples.add(GpsTrailSample(nowMs, location.latitude, location.longitude, acc, speedKmh, gpsBrg, brgAcc))

        val elapsed = nowMs - pr.startedAtMs
        val est = RearCameraNavEngine.estimateTravelHeading(pr.samples, fromEnd = false)
        // 최소 6초·35m 직진 확보 또는 18m 직진 후 코너 회전 감지 시 즉시 확정
        if (est != null && ((elapsed >= 6_000L && est.spanMeters >= 35.0) || (est.turnDetectedAfterSpan && est.spanMeters >= 18.0))) {
            finalizePendingCameraReport(timedOut = false, precomputed = est)
        }
    }

    private fun finalizePendingCameraReport(timedOut: Boolean, precomputed: Heading30sEstimate? = null) {
        val pr = pendingReport ?: return
        pendingReport = null
        handler.removeCallbacks(reportTicker)
        isReportingCamera30s = false
        reportCountdownSec = 0

        val nowMs = System.currentTimeMillis()
        val est = precomputed
            ?: RearCameraNavEngine.estimateTravelHeading(pr.samples, fromEnd = false)
            ?: if (RiderRideStateBus.isRunning) navEngine.getLast30sTravelHeading(nowMs) else null

        val lat = pr.anchorLat
        val lng = pr.anchorLng
        val wasStandalone = pr.standalone

        if (wasStandalone && !RiderRideStateBus.isRunning) {
            if (standaloneGpsActive) {
                runCatching { locationManager?.removeUpdates(this) }
                standaloneGpsActive = false
            }
        }

        if (lat == null || lng == null) {
            showServiceToast("❌ 30초 내 GPS 위치를 수신하지 못해 단속 제보를 중단했습니다.")
            speak("GPS 위치를 수신하지 못했습니다.")
            if (wasStandalone && !RiderRideStateBus.isRunning) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        val note = if (est != null) {
            "30초 GPS 자동방향 (${est.spanMeters.toInt()}m · ${est.usedWindowSec}초)"
        } else {
            if (timedOut) "원터치 제보 (30초 내 이동 부족)" else "원터치 제보"
        }
        commitRearCameraReport(
            lat = lat,
            lng = lng,
            headingEstimate = est,
            sourceNote = note,
            stopAfterSave = wasStandalone && !RiderRideStateBus.isRunning
        )
    }

    private fun cancelPendingCameraReport(notifyUser: Boolean) {
        val pr = pendingReport ?: return
        pendingReport = null
        handler.removeCallbacks(reportTicker)
        isReportingCamera30s = false
        reportCountdownSec = 0
        if (pr.standalone && !RiderRideStateBus.isRunning) {
            if (standaloneGpsActive) {
                runCatching { locationManager?.removeUpdates(this) }
                standaloneGpsActive = false
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        if (notifyUser) {
            showServiceToast("단속제보 30초 방향 측정을 취소했습니다.")
        }
    }

    private fun commitRearCameraReport(
        lat: Double,
        lng: Double,
        headingEstimate: Heading30sEstimate?,
        sourceNote: String,
        stopAfterSave: Boolean = false
    ) {
        val deg = headingEstimate?.bearingDeg ?: navEngine.getVerifiedHeadingDeg()
        val dirLabel = deg?.let { "${RearCameraNavEngine.compassKorean(it)} (${it.toInt()}°)" }.orEmpty()
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        bgExecutor.execute {
            try {
                val label = "라이더 제보 (${SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date())})"
                val id = db.insertRearCamera(lat, lng, label, dirLabel, 50, "user", sourceNote)
                if (id > 0L) {
                    if (RiderRideStateBus.isRunning) RiderRideStateBus.addCameraMarker(lat, lng, label)
                    cachedCameras = db.listRearCameras()
                }
                if (store.isLoggedIn()) {
                    val payload = JSONObject().apply {
                        put("lat", lat)
                        put("lng", lng)
                        put("road_name", label)
                        put("direction", dirLabel)
                        put("speed_limit", 50)
                        put("memo", "웹 연동 앱 $sourceNote")
                    }.toString()
                    when (val res = ApiClient.sendWebhook(store.getServerUrl(), ENDPOINT_CAMERA, store.getWebhookToken(), payload)) {
                        is WebhookSendResult.Sent -> {
                            db.addLog("후면단속", res.status, "서버 제보 완료 (${String.format(Locale.US, "%.5f, %.5f", lat, lng)}) ${dirLabel.ifBlank { "방향미상" }} · $sourceNote", ts)
                        }
                        is WebhookSendResult.RetryableFailure -> {
                            db.enqueue(ENDPOINT_CAMERA, payload, ts, res.message)
                            db.addLog("후면단속", "queued", "서버 미응답 → 재전송 대기열 저장", ts)
                            RetryWorker.schedulePeriodic(applicationContext)
                        }
                        else -> Unit
                    }
                }
                if (id > 0L) {
                    if (deg != null) {
                        val comp = RearCameraNavEngine.compassKorean(deg)
                        showServiceToast("✅ 후면단속 등록 완료! $comp (${deg.toInt()}°) · 자동방향")
                        speak("후면 단속카메라 등록 완료. $comp ${deg.toInt()}도 방향입니다.")
                    } else {
                        showServiceToast("✅ 단속 위치 등록 완료 (이동이 적어 방향 미지정)")
                        speak("이동이 적어 후면 단속카메라 위치만 등록했습니다.")
                    }
                } else {
                    showServiceToast("이미 근처에 등록된 단속 지점입니다.")
                    speak("이미 근처에 등록된 단속 지점입니다.")
                }
            } finally {
                if (stopAfterSave && !RiderRideStateBus.isRunning && pendingReport == null) {
                    handler.postDelayed({
                        if (!RiderRideStateBus.isRunning && pendingReport == null) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }, 2_200L)
                }
            }
        }
    }

    private fun undoLastCamera() {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
        bgExecutor.execute {
            val latest = db.getLatestUserRearCamera()
            if (latest == null) {
                speak("취소할 최근 제보 기록이 없습니다.")
                return@execute
            }
            db.deleteRearCamera(latest.id)
            cachedCameras = db.listRearCameras()
            if (store.isLoggedIn()) {
                ApiClient.deleteCameraNearOnServer(store.getServerUrl(), store.getWebhookToken(), latest.lat, latest.lng)
            }
            db.addLog("후면단속", "ok", "최근 제보 취소 삭제: ${latest.roadName}", ts)
            speak("방금 제보한 단속 지점을 취소했습니다.")
        }
    }

    private fun reloadCamerasAsync(syncServer: Boolean) {
        bgExecutor.execute {
            if (syncServer && store.isLoggedIn()) {
                ApiClient.pullSharedCameras(store.getServerUrl(), store.getWebhookToken(), db)
            }
            cachedCameras = db.listRearCameras()
        }
    }

    private fun stopSessionAndUpload() {
        handler.removeCallbacks(ticker)
        runCatching { locationManager?.removeUpdates(this) }
        val workDate = RiderRideStateBus.getStartedWorkDate()
        val exported = RiderRideStateBus.finishAndExport()
        RiderQuickOverlayService.syncState(applicationContext)
        if (exported != null) {
            val (snap, jsonPair) = exported
            speak("운행을 종료하고 웹 대시보드로 기록을 전송합니다.")
            if (snap.durationSec >= 30L && store.isLoggedIn()) {
                val endedAt = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
                val payload = JSONObject().apply {
                    put("work_date", workDate)
                    put("started_at", snap.startedAtText)
                    put("ended_at", endedAt)
                    put("duration_sec", snap.durationSec)
                    put("wait_call_sec", snap.waitCallSec)
                    put("wait_cook_sec", snap.waitCookSec)
                    put("delivering_sec", snap.deliveringSec)
                    put("distance_km", Math.round(snap.distanceKm * 100.0) / 100.0)
                    put("completed_orders", snap.completedOrders)
                    put("track_json", jsonPair.first)
                    put("events_json", jsonPair.second)
                    put("memo", "웹 연동 앱 GPS 자동 운행 기록")
                }.toString()

                // 중요: HTTP 업로드 또는 재전송 대기열 적재가 완전히 끝난 뒤에 stopSelf()를 호출해야 전송이 중도 취소되지 않는다.
                bgExecutor.execute {
                    try {
                        when (val res = ApiClient.sendWebhook(store.getServerUrl(), ENDPOINT_RIDE, store.getWebhookToken(), payload)) {
                            is WebhookSendResult.Sent -> {
                                db.addLog("운행전송", "ok", "웹 서버 저장 완료 · ${formatMin(snap.durationSec)} · ${String.format(Locale.US, "%.1f", snap.distanceKm)}km · ${snap.completedOrders}건", ts)
                            }
                            is WebhookSendResult.RetryableFailure -> {
                                db.enqueue(ENDPOINT_RIDE, payload, ts, res.message)
                                db.addLog("운행전송", "queued", "서버 미응답 → 재전송 대기열 저장 (${formatMin(snap.durationSec)})", ts)
                                RetryWorker.schedulePeriodic(applicationContext)
                            }
                            is WebhookSendResult.AuthFailed -> {
                                db.addLog("운행전송", "auth_error", res.message, ts)
                            }
                            is WebhookSendResult.BadPayload -> {
                                db.addLog("운행전송", "ignored", res.message, ts)
                            }
                        }
                        clearLiveDraft(applicationContext)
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
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rider_ride_${System.currentTimeMillis()}")
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "배달 운행·후면단속 안내",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildReportNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scooter)
            .setContentTitle("📷 후면단속 자동 방향 제보 중")
            .setContentText(content)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private fun refreshTodaySummaryAsync() {
        bgExecutor.execute {
            if (!store.isLoggedIn()) return@execute
            val startedMs = System.currentTimeMillis()
            val stats = ApiClient.fetchTodaySummary(store.getServerUrl(), store.getWebhookToken()) ?: return@execute
            RiderRideStateBus.updateTodaySummary(
                dateStr = LocalDate.now().toString(),
                netWon = stats.todayNet,
                deliveries = stats.todayDeliveries,
                fetchStartedAtMs = startedMs
            )
            handler.post {
                if (RiderRideStateBus.isRunning) updateNotification()
            }
        }
    }

    private fun buildNotification(): Notification {
        val snap = RiderRideStateBus.snapshot()
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val dispOrders = maxOf(snap.completedOrders, snap.todayDeliveries)
        val fmtWon = String.format(Locale.KOREA, "%,d", snap.todayTotalWon)
        val camPart = if (snap.nearestCameraDistM in 1..400) " · ⚠️후면단속 ${snap.nearestCameraDistM}m" else ""
        val content = "총 ${fmtWon}원 · ${snap.phase.label} · ${formatMin(snap.durationSec)} · ${String.format(Locale.US, "%.1f", snap.distanceKm)}km$camPart"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scooter)
            .setContentTitle("웹 연동 운행 중 (${dispOrders}건)")
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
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
        handler.removeCallbacks(reportTicker)
        pendingReport = null
        isReportingCamera30s = false
        reportCountdownSec = 0
        standaloneGpsActive = false
        CameraAlertPopup.dismiss(applicationContext)
        DeliveryEventPopup.dismiss(applicationContext)
        runCatching { locationManager?.removeUpdates(this) }
        if (RiderRideStateBus.isRunning) {
            runCatching { saveLiveDraftSync(applicationContext) }
        }
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        // shutdownNow()는 진행 중인 HTTP 업로드·대기열 저장을 강제 중단하므로 graceful shutdown() 사용
        bgExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "cloud.yhlee.rider.RIDE_START"
        const val ACTION_STOP = "cloud.yhlee.rider.RIDE_STOP"
        const val ACTION_SET_PHASE = "cloud.yhlee.rider.RIDE_SET_PHASE"
        const val ACTION_REPORT_CAMERA = "cloud.yhlee.rider.RIDE_REPORT_CAM"
        const val ACTION_CANCEL_CAMERA_REPORT = "cloud.yhlee.rider.RIDE_CANCEL_CAM"
        const val ACTION_UNDO_LAST_CAMERA = "cloud.yhlee.rider.RIDE_UNDO_CAM"
        const val ACTION_RELOAD_CAMERAS = "cloud.yhlee.rider.RIDE_RELOAD_CAMS"
        const val ACTION_REFRESH_SUMMARY = "cloud.yhlee.rider.RIDE_REFRESH_SUMMARY"
        const val EXTRA_PHASE = "phase"
        const val EXTRA_FETCH_SERVER = "fetch_server"

        fun refreshSummaryIfRunning(context: Context, fetchServer: Boolean = true) {
            if (!RiderRideStateBus.isRunning) return
            runCatching {
                context.startService(
                    Intent(context, RiderRideService::class.java).apply {
                        action = ACTION_REFRESH_SUMMARY
                        putExtra(EXTRA_FETCH_SERVER, fetchServer)
                    }
                )
            }
        }

        private const val REPORT_WINDOW_MS = 30_000L

        @Volatile
        var isReportingCamera30s: Boolean = false
            private set

        @Volatile
        var reportCountdownSec: Int = 0
            private set

        private const val ENDPOINT_RIDE = "/api/webhook/ride"
        private const val ENDPOINT_CAMERA = "/api/webhook/camera"
        private const val CHANNEL_ID = "rider_gps_channel"
        private const val NOTIF_ID = 4202
        private const val DRAFT_FILE_NAME = "active_rider_draft.json"
        private val draftLock = Any()

        fun saveLiveDraftSync(context: Context) {
            val exported = RiderRideStateBus.exportCurrentForCheckpoint() ?: return
            val (snap, jsonPair) = exported
            if (snap.durationSec < 10L) return
            val payload = JSONObject().apply {
                put("work_date", RiderRideStateBus.getStartedWorkDate())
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
                put("memo", "웹 연동 앱 GPS 자동 운행 기록 (중단 자동복구)")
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
         * 앱 업데이트·OS 강제종료 등으로 운행 종료 버튼을 누르지 못한 미저장 운행 초안이 있으면 서버로 자동 복구 전송한다.
         */
        fun recoverInterruptedDraftIfAny(context: Context): String? {
            if (RiderRideStateBus.isRunning) return null
            val store = SecureStore(context.applicationContext)
            if (!store.isLoggedIn()) return null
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
                val startedAt = obj.optString("started_at", "")
                val endedAt = obj.optString("ended_at", "")
                val distKm = obj.optDouble("distance_km", 0.0)
                val orders = obj.optInt("completed_orders", 0)
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
                val db = QueueDbHelper(context.applicationContext)
                val mins = (dur + 30L) / 60L
                val durLabel = if (mins >= 60L) "${mins / 60}시간 ${mins % 60}분" else "${mins}분"
                when (val res = ApiClient.sendWebhook(store.getServerUrl(), ENDPOINT_RIDE, store.getWebhookToken(), raw)) {
                    is WebhookSendResult.Sent -> {
                        db.addLog("운행복구", "ok", "미저장 운행 서버 복구 완료 · $startedAt~$endedAt ($durLabel · ${String.format(Locale.US, "%.1f", distKm)}km · ${orders}건)", ts)
                    }
                    is WebhookSendResult.RetryableFailure -> {
                        db.enqueue(ENDPOINT_RIDE, raw, ts, res.message)
                        db.addLog("운행복구", "queued", "미저장 운행 대기열 복구 · $startedAt~$endedAt ($durLabel)", ts)
                        RetryWorker.schedulePeriodic(context.applicationContext)
                    }
                    is WebhookSendResult.AuthFailed -> {
                        db.addLog("운행복구", "auth_error", res.message, ts)
                        return@runCatching null
                    }
                    is WebhookSendResult.BadPayload -> {
                        db.addLog("운행복구", "ignored", res.message, ts)
                        return@runCatching null
                    }
                }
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
