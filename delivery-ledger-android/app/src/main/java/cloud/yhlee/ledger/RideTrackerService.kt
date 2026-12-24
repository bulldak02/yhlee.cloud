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
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.asin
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

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var cachedCameras: List<RearCameraRecord> = emptyList()
    private val lastAlertMsByCam = HashMap<Long, Long>()
    private val lastCloseAlertMsByCam = HashMap<Long, Long>()
    private var tickCount = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!RideStateBus.isRunning) return
            RideStateBus.tickOneSecond()
            tickCount++
            if (tickCount % 15 == 0) {
                updateNotification()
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
                RideStateBus.setPhase(phase, marker, phase.label)
                updateNotification()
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
                    val startText = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
                    RideStateBus.startSession(startText)
                    lastValidLocation = null
                    lastTrackPointLoc = null
                    lastAlertMsByCam.clear()
                    lastCloseAlertMsByCam.clear()
                    tickCount = 0
                    startForeground(NOTIF_ID, buildNotification())
                    startLocationUpdates()
                    reloadCamerasAsync(syncServer = true)
                    handler.removeCallbacks(ticker)
                    handler.postDelayed(ticker, 1000L)
                    LocalAccessibilityService.requestImmediatePhaseScan()
                    handler.postDelayed({ LocalAccessibilityService.requestImmediatePhaseScan() }, 800L)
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
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 4_000L, 12f, this, Looper.getMainLooper())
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
        if (location.hasAccuracy() && location.accuracy > 45f) return

        var addedKm = 0.0
        val prev = lastValidLocation
        if (prev != null) {
            val stepM = prev.distanceTo(location)
            val dtSec = ((location.time - prev.time).coerceAtLeast(1000L)) / 1000.0
            val impliedKmh = (stepM / dtSec) * 3.6
            if (stepM in 4.0f..550.0f && impliedKmh <= 150.0) {
                addedKm = stepM / 1000.0
            }
        }
        lastValidLocation = location

        val speedKmh = if (location.hasSpeed()) (location.speed * 3.6f).toInt() else 0
        val recordTrack = lastTrackPointLoc == null || lastTrackPointLoc!!.distanceTo(location) >= 35f
        if (recordTrack) lastTrackPointLoc = location

        RideStateBus.updateLocation(location.latitude, location.longitude, addedKm, speedKmh, recordTrack)
        checkRearCameras(location.latitude, location.longitude, speedKmh)
    }

    @Deprecated("Deprecated in API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    private fun checkRearCameras(lat: Double, lng: Double, speedKmh: Int) {
        val cams = cachedCameras
        if (cams.isEmpty()) {
            RideStateBus.updateNearestCamera("", -1, 50)
            return
        }
        val alertRadiusM = store.getCameraAlertRadiusM()
        val nowMs = System.currentTimeMillis()
        var nearestCam: RearCameraRecord? = null
        var nearestDistM = Double.MAX_VALUE

        for (cam in cams) {
            if (kotlin.math.abs(cam.lat - lat) > 0.006 || kotlin.math.abs(cam.lng - lng) > 0.007) continue
            val d = haversineMeters(lat, lng, cam.lat, cam.lng)
            if (d < nearestDistM) {
                nearestDistM = d
                nearestCam = cam
            }
        }

        if (nearestCam == null || nearestDistM > 500.0) {
            RideStateBus.updateNearestCamera("", -1, 50)
            return
        }

        val distInt = nearestDistM.toInt()
        RideStateBus.updateNearestCamera(nearestCam.roadName, distInt, nearestCam.speedLimit)

        if (!store.isCameraAlertEnabled()) return

        if (distInt <= alertRadiusM) {
            val prevAlert = lastAlertMsByCam[nearestCam.id] ?: 0L
            if (nowMs - prevAlert >= 90_000L) {
                lastAlertMsByCam[nearestCam.id] = nowMs
                playBeep()
                val rounded = ((distInt + 25) / 50) * 50
                val distSpeak = if (rounded >= 50) "전방 ${rounded}미터" else "전방"
                speak("$distSpeak, 후면 단속카메라 구간입니다. 제한속도 ${nearestCam.speedLimit}킬로미터입니다.")
            } else if (distInt <= 120 && speedKmh >= 20) {
                val prevClose = lastCloseAlertMsByCam[nearestCam.id] ?: 0L
                if (nowMs - prevClose >= 60_000L) {
                    lastCloseAlertMsByCam[nearestCam.id] = nowMs
                    playBeep()
                    speak("후면 단속카메라 근접! 감속하세요.")
                }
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
        bgExecutor.execute {
            val label = "라이더 제보 (${SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date())})"
            val id = db.insertRearCamera(lat, lng, label, "", 50, "user", "운행 중 원터치 제보")
            if (id > 0L) {
                RideStateBus.addCameraMarker(lat, lng, label)
                cachedCameras = db.listRearCameras()
                db.addLog("후면단속", "ok", "현재 위치 후면단속 지점 등록 (${String.format(Locale.US, "%.5f, %.5f", lat, lng)})")
                if (store.isLoggedIn()) {
                    CameraSyncClient.pushToServer(
                        store.getServerUrl(),
                        store.getSessionCookie(),
                        lat,
                        lng,
                        label,
                        "",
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
        val exported = RideStateBus.finishAndExport()
        if (exported != null) {
            val (snap, jsonPair) = exported
            if (snap.durationSec >= 30L) {
                val today = LocalDate.now().toString()
                val endedAt = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())
                bgExecutor.execute {
                    db.insertRideSession(
                        workDate = today,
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
                    BackupManager.writeAutoSnapshot(applicationContext, store.getUsername())
                }
            }
            speak("운행을 종료하고 기록을 저장했습니다.")
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun playBeep() {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 90)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 350)
            handler.postDelayed({ runCatching { tg.release() } }, 500L)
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
        runCatching { locationManager?.removeUpdates(this) }
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        bgExecutor.shutdownNow()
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
