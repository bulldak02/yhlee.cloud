package cloud.yhlee.ledger

import android.Manifest
import android.app.DatePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var store: SecureAuthStore
    private lateinit var db: LocalLedgerDb
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var isRegisterMode = false
    private var currentPeriod = PeriodFilter.MONTH
    private var currentTab = ListTab.EARNINGS
    private var selectedDay: LocalDate = LocalDate.now()
    private var selectedYear: Int = LocalDate.now().year
    private var customStartDate: LocalDate = LocalDate.now().withDayOfMonth(1)
    private var customEndDate: LocalDate = LocalDate.now()
    private var calendarMonth: YearMonth = YearMonth.now()
    private var pendingInstallAfterPerm = false
    private var isCheckingUpdate = false
    private var isSettingsOpen = false

    // Auth & main page views
    private lateinit var rootScroll: android.widget.ScrollView
    private lateinit var authSection: View
    private lateinit var dashboardSection: View
    private lateinit var settingsSection: View
    private lateinit var tvSettingsQuickStatus: TextView
    private lateinit var tvSettingsPopupHudStatus: TextView
    private lateinit var tvSettingsCamStatus: TextView
    private lateinit var tvSettingsAutoStatus: TextView
    private lateinit var tvSettingsLedgerStatus: TextView
    private lateinit var tvSettingsUpdateStatus: TextView
    private lateinit var btnSettingsPopupPreview: MaterialButton
    private lateinit var btnModeLogin: MaterialButton
    private lateinit var btnModeRegister: MaterialButton
    private lateinit var etServerUrl: EditText
    private lateinit var etUsername: EditText
    private lateinit var etEmail: EditText
    private lateinit var etPassword: EditText
    private lateinit var tvAuthMsg: TextView
    private lateinit var btnAuthSubmit: MaterialButton

    // Dashboard views
    private lateinit var tvUserStatus: TextView
    private lateinit var cardAppUpdate: MaterialCardView
    private lateinit var tvAppUpdateTitle: TextView
    private lateinit var tvAppUpdateNotes: TextView
    private lateinit var btnAppUpdateInstall: MaterialButton
    private lateinit var tvPeriodLabel: TextView
    private lateinit var tvTotalNet: TextView
    private lateinit var tvNetAfterFuel: TextView
    private lateinit var tvTotalCount: TextView
    private lateinit var tvAvgPay: TextView
    private lateinit var tvTotalFuel: TextView
    private lateinit var tvBaeminSummary: TextView
    private lateinit var tvCoupangSummary: TextView
    private lateinit var barBaeminRatio: View
    private lateinit var barCoupangRatio: View
    private lateinit var tvGoalTitle: TextView
    private lateinit var tvGoalPercent: TextView
    private lateinit var pbMonthlyGoal: ProgressBar
    private lateinit var chartCard: View
    private lateinit var dailyBarChart: DailyBarChartView

    private lateinit var btnFilterToday: MaterialButton
    private lateinit var btnFilterYesterday: MaterialButton
    private lateinit var btnFilter7d: MaterialButton
    private lateinit var btnFilterMonth: MaterialButton
    private lateinit var btnFilterAll: MaterialButton
    private lateinit var btnPrevDay: MaterialButton
    private lateinit var btnPickDay: MaterialButton
    private lateinit var btnNextDay: MaterialButton
    private lateinit var btnPrevYear: MaterialButton
    private lateinit var btnPickYear: MaterialButton
    private lateinit var btnNextYear: MaterialButton
    private lateinit var btnPickRange: MaterialButton

    private lateinit var btnTabEarnings: MaterialButton
    private lateinit var btnTabCalendar: MaterialButton
    private lateinit var btnTabRide: MaterialButton
    private lateinit var btnTabFuel: MaterialButton
    private lateinit var btnTabMaintenance: MaterialButton
    private lateinit var btnTabLogs: MaterialButton

    private lateinit var btnRideToggle: MaterialButton
    private lateinit var btnHudToggle: MaterialButton
    private lateinit var btnQuickCamera: MaterialButton
    private lateinit var tvRideLiveStatus: TextView
    private lateinit var ridePhaseRow: View
    private lateinit var btnPhaseCall: MaterialButton
    private lateinit var btnPhaseCook: MaterialButton
    private lateinit var btnPhaseDeliver: MaterialButton
    private lateinit var btnPhasePause: MaterialButton
    private lateinit var tvHourlyWage: TextView
    private lateinit var tvRideDist: TextView
    private lateinit var tvEstTax: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private val liveRideRefresher = object : Runnable {
        override fun run() {
            updateRideControlBanner()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private lateinit var calendarSection: View
    private lateinit var tvCalMonthTitle: TextView
    private lateinit var tvCalMonthTotal: TextView
    private lateinit var calendarGrid: LinearLayout

    private lateinit var tvListHint: TextView
    private lateinit var listContainer: LinearLayout

    // SAF launchers for local backup & restore
    private val createJsonBackupLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            exportJsonToUri(uri)
        }

    private var selectedLogCategory: String = ""

    private val createCsvExportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            exportCsvToUri(uri)
        }

    private val createActivityCsvExportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            exportActivityLogsCsvToUri(uri)
        }

    private val openJsonRestoreLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            importJsonFromUri(uri)
        }

    private val openCameraCsvLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            importCameraCsvFromUri(uri)
        }

    private var pendingCameraReportAfterPerm = false

    private val requestLocationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            val forCamera = pendingCameraReportAfterPerm
            pendingCameraReportAfterPerm = false
            if (granted) {
                if (forCamera) startCameraReportWith30sGps() else startRideTrackerNow()
            } else {
                toast("GPS 위치 권한을 허용하면 주행거리·후면단속 제보/경고가 동작합니다.")
            }
        }

    enum class PeriodFilter { TODAY, YESTERDAY, LAST_7D, MONTH, YEAR, CUSTOM_RANGE, ALL, SINGLE_DAY }
    enum class ListTab { EARNINGS, CALENDAR, RIDE, FUEL, MAINTENANCE, LOGS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = SecureAuthStore(this)
        db = LocalLedgerDb(this)

        bindViews()
        setupListeners()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isSettingsOpen) {
                    showSettingsPage(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        syncAuthStateAndRender()
        AppUpdater.scheduleBackgroundChecks(applicationContext)
        bgExecutor.execute {
            val recoveredMsg = RideTrackerService.recoverInterruptedDraftIfAny(applicationContext)
            if (recoveredMsg != null) {
                runOnUiThread {
                    toast(recoveredMsg)
                    refreshDashboard()
                }
            }
        }
        handleUpdateIntentIfAny(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUpdateIntentIfAny(intent)
    }

    override fun onResume() {
        super.onResume()
        QuickOverlayService.syncState(this)
        if (pendingInstallAfterPerm) {
            pendingInstallAfterPerm = false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                triggerInstallReadyUpdate()
            }
        }
        if (store.hasValidOfflineAccess()) {
            refreshDashboard()
            refreshSettingsSection()
            refreshAppUpdateBanner()
            uiHandler.removeCallbacks(liveRideRefresher)
            uiHandler.post(liveRideRefresher)
            if (store.needsOnlineReverify()) {
                reverifySessionInBackground()
            }
            checkForAppUpdateAsync(force = false, userInitiated = false)
        }
    }

    override fun onPause() {
        uiHandler.removeCallbacks(liveRideRefresher)
        super.onPause()
    }

    private fun bindViews() {
        rootScroll = findViewById(R.id.rootScroll)
        authSection = findViewById(R.id.authSection)
        dashboardSection = findViewById(R.id.dashboardSection)
        settingsSection = findViewById(R.id.settingsSection)
        tvSettingsQuickStatus = findViewById(R.id.tvSettingsQuickStatus)
        tvSettingsPopupHudStatus = findViewById(R.id.tvSettingsPopupHudStatus)
        tvSettingsCamStatus = findViewById(R.id.tvSettingsCamStatus)
        tvSettingsAutoStatus = findViewById(R.id.tvSettingsAutoStatus)
        tvSettingsLedgerStatus = findViewById(R.id.tvSettingsLedgerStatus)
        tvSettingsUpdateStatus = findViewById(R.id.tvSettingsUpdateStatus)
        btnSettingsPopupPreview = findViewById(R.id.btnSettingsPopupPreview)
        btnModeLogin = findViewById(R.id.btnModeLogin)
        btnModeRegister = findViewById(R.id.btnModeRegister)
        etServerUrl = findViewById(R.id.etServerUrl)
        etUsername = findViewById(R.id.etUsername)
        etEmail = findViewById(R.id.etEmail)
        etPassword = findViewById(R.id.etPassword)
        tvAuthMsg = findViewById(R.id.tvAuthMsg)
        btnAuthSubmit = findViewById(R.id.btnAuthSubmit)

        tvUserStatus = findViewById(R.id.tvUserStatus)
        cardAppUpdate = findViewById(R.id.cardAppUpdate)
        tvAppUpdateTitle = findViewById(R.id.tvAppUpdateTitle)
        tvAppUpdateNotes = findViewById(R.id.tvAppUpdateNotes)
        btnAppUpdateInstall = findViewById(R.id.btnAppUpdateInstall)
        tvPeriodLabel = findViewById(R.id.tvPeriodLabel)
        tvTotalNet = findViewById(R.id.tvTotalNet)
        tvNetAfterFuel = findViewById(R.id.tvNetAfterFuel)
        tvTotalCount = findViewById(R.id.tvTotalCount)
        tvAvgPay = findViewById(R.id.tvAvgPay)
        tvTotalFuel = findViewById(R.id.tvTotalFuel)
        tvBaeminSummary = findViewById(R.id.tvBaeminSummary)
        tvCoupangSummary = findViewById(R.id.tvCoupangSummary)
        barBaeminRatio = findViewById(R.id.barBaeminRatio)
        barCoupangRatio = findViewById(R.id.barCoupangRatio)
        tvGoalTitle = findViewById(R.id.tvGoalTitle)
        tvGoalPercent = findViewById(R.id.tvGoalPercent)
        pbMonthlyGoal = findViewById(R.id.pbMonthlyGoal)
        chartCard = findViewById(R.id.chartCard)
        dailyBarChart = findViewById(R.id.dailyBarChart)

        btnFilterToday = findViewById(R.id.btnFilterToday)
        btnFilterYesterday = findViewById(R.id.btnFilterYesterday)
        btnFilter7d = findViewById(R.id.btnFilter7d)
        btnFilterMonth = findViewById(R.id.btnFilterMonth)
        btnFilterAll = findViewById(R.id.btnFilterAll)
        btnPrevDay = findViewById(R.id.btnPrevDay)
        btnPickDay = findViewById(R.id.btnPickDay)
        btnNextDay = findViewById(R.id.btnNextDay)
        btnPrevYear = findViewById(R.id.btnPrevYear)
        btnPickYear = findViewById(R.id.btnPickYear)
        btnNextYear = findViewById(R.id.btnNextYear)
        btnPickRange = findViewById(R.id.btnPickRange)

        btnTabEarnings = findViewById(R.id.btnTabEarnings)
        btnTabCalendar = findViewById(R.id.btnTabCalendar)
        btnTabRide = findViewById(R.id.btnTabRide)
        btnTabFuel = findViewById(R.id.btnTabFuel)
        btnTabMaintenance = findViewById(R.id.btnTabMaintenance)
        btnTabLogs = findViewById(R.id.btnTabLogs)

        btnRideToggle = findViewById(R.id.btnRideToggle)
        btnHudToggle = findViewById(R.id.btnHudToggle)
        btnQuickCamera = findViewById(R.id.btnQuickCamera)
        tvRideLiveStatus = findViewById(R.id.tvRideLiveStatus)
        ridePhaseRow = findViewById(R.id.ridePhaseRow)
        btnPhaseCall = findViewById(R.id.btnPhaseCall)
        btnPhaseCook = findViewById(R.id.btnPhaseCook)
        btnPhaseDeliver = findViewById(R.id.btnPhaseDeliver)
        btnPhasePause = findViewById(R.id.btnPhasePause)
        tvHourlyWage = findViewById(R.id.tvHourlyWage)
        tvRideDist = findViewById(R.id.tvRideDist)
        tvEstTax = findViewById(R.id.tvEstTax)

        calendarSection = findViewById(R.id.calendarSection)
        tvCalMonthTitle = findViewById(R.id.tvCalMonthTitle)
        tvCalMonthTotal = findViewById(R.id.tvCalMonthTotal)
        calendarGrid = findViewById(R.id.calendarGrid)

        tvListHint = findViewById(R.id.tvListHint)
        listContainer = findViewById(R.id.listContainer)

        etServerUrl.setText(store.getServerUrl())
    }

    private fun setupListeners() {
        btnModeLogin.setOnClickListener { setAuthMode(register = false) }
        btnModeRegister.setOnClickListener { setAuthMode(register = true) }
        btnAuthSubmit.setOnClickListener { handleAuthSubmit() }

        findViewById<MaterialButton>(R.id.btnOpenSettings).setOnClickListener { showSettingsPage(true) }
        findViewById<MaterialButton>(R.id.btnBackFromSettings).setOnClickListener { showSettingsPage(false) }
        findViewById<MaterialButton>(R.id.btnSettingsQuickOverlay).setOnClickListener { showQuickOverlaySettingsDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsPopupConfig).setOnClickListener { showPopupSettingsDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsHudOpacity).setOnClickListener { showHudOpacityDialog() }
        btnSettingsPopupPreview.setOnClickListener { runDeliveryPopupPreviewSequence() }
        findViewById<MaterialButton>(R.id.btnSettingsCameraHub).setOnClickListener { showCameraHubDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsCamPreview).setOnClickListener { runCameraPopupPreview() }
        findViewById<MaterialButton>(R.id.btnSettingsAutoCollection).setOnClickListener { showAutoCollectionDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsTax).setOnClickListener { showTaxSettingsDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsGoal).setOnClickListener { showMonthlyGoalDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsBackup).setOnClickListener { showBackupHubDialog() }
        findViewById<MaterialButton>(R.id.btnSettingsCheckUpdate).setOnClickListener { checkForAppUpdateAsync(force = true, userInitiated = true) }
        findViewById<MaterialButton>(R.id.btnSettingsLogout).setOnClickListener { confirmLogout() }

        findViewById<MaterialButton>(R.id.btnLogout).setOnClickListener { confirmLogout() }
        findViewById<MaterialButton>(R.id.btnAddEarning).setOnClickListener { showAddEarningChooser() }
        findViewById<MaterialButton>(R.id.btnAddFuel).setOnClickListener { showAddExpenseChooser() }
        findViewById<MaterialButton>(R.id.btnBackupHub).setOnClickListener { showBackupHubDialog() }
        findViewById<MaterialButton>(R.id.btnAutoSettings).setOnClickListener { showAutoCollectionDialog() }
        btnAppUpdateInstall.setOnClickListener { triggerInstallReadyUpdate() }
        findViewById<View>(R.id.goalRow).setOnClickListener { showMonthlyGoalDialog() }

        btnFilterToday.setOnClickListener {
            selectedDay = LocalDate.now()
            selectPeriod(PeriodFilter.TODAY)
        }
        btnFilterYesterday.setOnClickListener {
            selectedDay = LocalDate.now().minusDays(1)
            selectPeriod(PeriodFilter.YESTERDAY)
        }
        btnFilter7d.setOnClickListener { selectPeriod(PeriodFilter.LAST_7D) }
        btnFilterMonth.setOnClickListener { selectPeriod(PeriodFilter.MONTH) }
        btnFilterAll.setOnClickListener { selectPeriod(PeriodFilter.ALL) }

        btnPrevDay.setOnClickListener {
            selectedDay = selectedDay.minusDays(1)
            calendarMonth = YearMonth.from(selectedDay)
            selectPeriod(PeriodFilter.SINGLE_DAY)
        }
        btnNextDay.setOnClickListener {
            selectedDay = selectedDay.plusDays(1)
            calendarMonth = YearMonth.from(selectedDay)
            selectPeriod(PeriodFilter.SINGLE_DAY)
        }
        btnPickDay.setOnClickListener {
            DatePickerDialog(
                this,
                { _, y, m, d ->
                    selectedDay = LocalDate.of(y, m + 1, d)
                    calendarMonth = YearMonth.from(selectedDay)
                    selectPeriod(PeriodFilter.SINGLE_DAY)
                },
                selectedDay.year,
                selectedDay.monthValue - 1,
                selectedDay.dayOfMonth
            ).show()
        }

        btnPrevYear.setOnClickListener {
            selectedYear = if (currentPeriod == PeriodFilter.YEAR) {
                (selectedYear - 1).coerceAtLeast(2020)
            } else {
                LocalDate.now().year - 1
            }
            selectPeriod(PeriodFilter.YEAR)
        }
        btnNextYear.setOnClickListener {
            val maxYear = LocalDate.now().year + 1
            selectedYear = if (currentPeriod == PeriodFilter.YEAR) {
                (selectedYear + 1).coerceAtMost(maxYear)
            } else {
                LocalDate.now().year
            }
            selectPeriod(PeriodFilter.YEAR)
        }
        btnPickYear.setOnClickListener { showYearPickerDialog() }
        btnPickRange.setOnClickListener { showCustomRangeDialog() }

        btnTabEarnings.setOnClickListener { selectTab(ListTab.EARNINGS) }
        btnTabCalendar.setOnClickListener { selectTab(ListTab.CALENDAR) }
        btnTabRide.setOnClickListener { selectTab(ListTab.RIDE) }
        btnTabFuel.setOnClickListener { selectTab(ListTab.FUEL) }
        btnTabMaintenance.setOnClickListener { selectTab(ListTab.MAINTENANCE) }
        btnTabLogs.setOnClickListener { selectTab(ListTab.LOGS) }

        btnRideToggle.setOnClickListener { toggleRideTracking() }
        btnHudToggle.setOnClickListener { toggleFloatingHud() }
        btnHudToggle.setOnLongClickListener { showHudOpacityDialog(); true }
        btnQuickCamera.setOnClickListener { handleQuickCameraClick() }
        btnQuickCamera.setOnLongClickListener { showCameraReportQuickMenu(); true }
        btnPhaseCall.setOnClickListener { sendRidePhaseIntent(RidePhase.WAIT_CALL) }
        btnPhaseCook.setOnClickListener { sendRidePhaseIntent(RidePhase.WAIT_COOK) }
        btnPhaseDeliver.setOnClickListener { sendRidePhaseIntent(RidePhase.DELIVERING) }
        btnPhasePause.setOnClickListener { sendRidePhaseIntent(RidePhase.PAUSED) }
        findViewById<View>(R.id.rideEfficiencyRow).setOnClickListener { showTaxSettingsDialog() }

        findViewById<MaterialButton>(R.id.btnCalPrevMonth).setOnClickListener {
            calendarMonth = calendarMonth.minusMonths(1)
            renderCalendar()
        }
        findViewById<MaterialButton>(R.id.btnCalNextMonth).setOnClickListener {
            calendarMonth = calendarMonth.plusMonths(1)
            renderCalendar()
        }
    }

    private fun setAuthMode(register: Boolean) {
        isRegisterMode = register
        etEmail.visibility = if (register) View.VISIBLE else View.GONE
        btnAuthSubmit.text = if (register) "가입 승인 신청" else "보안 로그인"
        btnModeLogin.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (!register) "#2563EB" else "#334155"))
        btnModeRegister.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (register) "#2563EB" else "#334155"))
        tvAuthMsg.visibility = View.GONE
    }

    private fun showSettingsPage(open: Boolean) {
        isSettingsOpen = open && store.hasValidOfflineAccess()
        if (!store.hasValidOfflineAccess()) {
            authSection.visibility = View.VISIBLE
            dashboardSection.visibility = View.GONE
            settingsSection.visibility = View.GONE
            return
        }
        authSection.visibility = View.GONE
        dashboardSection.visibility = if (isSettingsOpen) View.GONE else View.VISIBLE
        settingsSection.visibility = if (isSettingsOpen) View.VISIBLE else View.GONE
        rootScroll.scrollTo(0, 0)
        if (isSettingsOpen) {
            refreshSettingsSection()
        } else {
            refreshDashboard()
        }
    }

    private fun refreshSettingsSection() {
        if (!::tvSettingsQuickStatus.isInitialized) return
        val quickSum = QuickOverlayService.statusSummary(this)
        val quickSize = QuickOverlayService.getSizeDp(this)
        val quickAlpha = QuickOverlayService.getAlphaPct(this)
        tvSettingsQuickStatus.text = if (QuickOverlayService.isEnabled(this)) {
            "$quickSum · 크기 ${quickSize}dp · 불투명도 ${quickAlpha}%"
        } else {
            "현재 꺼짐 · 켜면 쿠팡·배민 원탭 전환과 볼륨(+/-) 버튼을 화면에 띄웁니다."
        }

        val popupDurLabel = DeliveryEventPopup.durationSummaryLabel(this)
        val popupAlpha = DeliveryEventPopup.getAlphaPct(this)
        val hudAlpha = store.getHudAlphaPct()
        tvSettingsPopupHudStatus.text = "알림 팝업 $popupDurLabel · 불투명도 ${popupAlpha}%  |  미니 HUD 불투명도 ${hudAlpha}%"
        btnSettingsPopupPreview.text = "🍳 픽업·배달완료 팝업 미리보기 ($popupDurLabel)"

        val camCount = db.countRearCameras()
        val camOn = store.isCameraAlertEnabled()
        val camRad = store.getCameraAlertRadiusM()
        tvSettingsCamStatus.text = "등록 지점 ${camCount}개 · TTS 음성경고 ${if (camOn) "켜짐 (전방 ${camRad}m)" else "꺼짐"}"

        val a11yOn = isAccessibilityEnabled()
        val notifOn = isNotificationListenerEnabled()
        val veh = if (store.getVehicleType() == "car") "자동차(전액)" else "오토바이(2만 미만)"
        tvSettingsAutoStatus.text = "접근성 ${if (a11yOn) "켜짐" else "꺼짐"} · 주유알림 ${if (notifOn) "켜짐" else "꺼짐"} · $veh"

        val taxTxt = if (store.isTaxEnabled()) "${String.format(Locale.US, "%.1f", store.getTotalTaxRate())}% 차감" else "꺼짐"
        val goalWon = store.getMonthlyGoal()
        val goalTxt = if (goalWon > 0) "${fmtWon(goalWon.toLong())}원" else "미설정"
        tvSettingsLedgerStatus.text = "세금·보험 $taxTxt · 월 목표 $goalTxt"

        val (curVer, curCode) = AppUpdater.currentVersion(this)
        val ready = AppUpdater.getReadyUpdate(this)
        tvSettingsUpdateStatus.text = if (ready != null) {
            "현재 v$curVer (code $curCode) · 🆕 v${ready.version} 설치 준비됨 · 계정 ${store.getUsername()}"
        } else {
            "현재 v$curVer (code $curCode) · 최신 확인 가능 · 계정 ${store.getUsername()}"
        }
    }

    private fun runCameraPopupPreview() {
        val ok = CameraAlertPopup.show(
            context = this,
            roadName = "한빛지하차도 (일산방면)",
            distanceM = 200,
            speedLimit = 50,
            currentSpeedKmh = 48,
            urgent = false,
            durationMs = 2_400L
        )
        if (!ok) {
            toast("팝업 표시 실패 (${CameraAlertPopup.lastShowDetail}) · '다른 앱 위에 표시' 권한을 확인해 주세요.")
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun runDeliveryPopupPreviewSequence() {
        if (DeliveryEventPopup.isKeepOpen(this)) {
            val ok = DeliveryEventPopup.showDeliveryComplete(
                context = this,
                platformLabel = "쿠팡",
                feeWon = 4390,
                completedOrders = 12,
                storeName = "샘플 치킨점",
                durationMs = -1L,
                batchDistanceKm = 4.5,
                batchOrders = 2,
                legDistanceKm = 1.3,
                legLabel = "배달→배달",
                isBatchFinal = true,
                legDurationSec = 230L,
                batchDurationSec = 1070L,
                orderCode = "2771KD",
                orderDistanceKm = 2.9,
                orderDurationSec = 550L,
                cycleCompleted = true,
                cycleSeq = 1,
                cycleOrders = 2,
                cycleDistanceKm = 5.4,
                cycleDurationSec = 1270L,
                cycleCookWaitSec = 290L,
                cycleNextAnchored = true,
                cycleFeeWon = 8190
            )
            if (!ok) {
                toast("팝업 표시 실패 (${DeliveryEventPopup.lastShowDetail}) · '다른 앱 위에 표시' 권한을 확인해 주세요.")
                if (!Settings.canDrawOverlays(this)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            } else {
                toast("계속표시 모드: 팝업의 '확인' 버튼을 눌러 닫아보세요.")
            }
            return
        }
        val durMs = DeliveryEventPopup.getDurationMs(this)
        val stepMs = durMs + 300L
        val ok = DeliveryEventPopup.showPickupComplete(
            context = this,
            platformLabel = "배민",
            cookWaitSec = 205L,
            storeName = "샘플 피자점",
            durationMs = durMs,
            legDistanceKm = 1.2,
            legLabel = "콜→픽업",
            batchTotalKm = 1.2,
            legDurationSec = 250L,
            batchDurationSec = 455L,
            orderCode = "T2IV0000-6DW1",
            orderDistanceKm = 1.2,
            orderDurationSec = 455L
        )
        if (!ok) {
            toast("팝업 표시 실패 (${DeliveryEventPopup.lastShowDetail}) · '다른 앱 위에 표시' 권한을 확인해 주세요.")
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        } else {
            uiHandler.postDelayed({
                DeliveryEventPopup.showPickupComplete(
                    context = this,
                    platformLabel = "쿠팡",
                    cookWaitSec = 85L,
                    storeName = "샘플 치킨점",
                    durationMs = durMs,
                    legDistanceKm = 0.8,
                    legLabel = "픽업→픽업",
                    batchTotalKm = 2.0,
                    legDurationSec = 150L,
                    batchDurationSec = 690L,
                    orderCode = "0JG3MD",
                    orderDistanceKm = 1.1,
                    orderDurationSec = 255L
                )
            }, stepMs)
            uiHandler.postDelayed({
                DeliveryEventPopup.showDeliveryComplete(
                    context = this,
                    platformLabel = "쿠팡",
                    feeWon = 4390,
                    completedOrders = 12,
                    storeName = "샘플 치킨점",
                    durationMs = durMs,
                    batchDistanceKm = 4.5,
                    batchOrders = 2,
                    legDistanceKm = 1.3,
                    legLabel = "배달→배달",
                    isBatchFinal = true,
                    legDurationSec = 230L,
                    batchDurationSec = 1070L,
                    orderCode = "2771KD",
                    orderDistanceKm = 2.9,
                    orderDurationSec = 550L,
                    cycleCompleted = true,
                    cycleSeq = 1,
                    cycleOrders = 2,
                    cycleDistanceKm = 5.4,
                    cycleDurationSec = 1270L,
                    cycleCookWaitSec = 290L,
                    cycleNextAnchored = true,
                    cycleFeeWon = 8190
                )
            }, stepMs * 2L)
        }
    }

    private fun syncAuthStateAndRender() {
        if (store.hasValidOfflineAccess()) {
            authSection.visibility = View.GONE
            dashboardSection.visibility = if (isSettingsOpen) View.GONE else View.VISIBLE
            settingsSection.visibility = if (isSettingsOpen) View.VISIBLE else View.GONE
            refreshDashboard()
            refreshSettingsSection()
            if (store.needsOnlineReverify()) {
                reverifySessionInBackground()
            }
        } else {
            isSettingsOpen = false
            authSection.visibility = View.VISIBLE
            dashboardSection.visibility = View.GONE
            settingsSection.visibility = View.GONE
            if (store.isLoggedIn()) {
                showAuthMsg("오프라인 인증 유예기간(7일)이 만료되었습니다. 온라인 상태에서 다시 로그인해 주세요.")
            }
        }
    }

    private fun showAuthMsg(msg: String) {
        tvAuthMsg.text = msg
        tvAuthMsg.visibility = View.VISIBLE
    }

    private fun handleAuthSubmit() {
        val server = etServerUrl.text.toString().trim()
        val username = etUsername.text.toString().trim()
        val email = etEmail.text.toString().trim()
        val password = etPassword.text.toString()

        if (username.isBlank() || password.isBlank()) {
            showAuthMsg("아이디와 비밀번호를 입력해 주세요.")
            return
        }
        if (isRegisterMode && email.isBlank()) {
            showAuthMsg("가입 신청 시 이메일을 입력해 주세요.")
            return
        }

        btnAuthSubmit.isEnabled = false
        showAuthMsg(if (isRegisterMode) "가입 신청 전송 중..." else "인증 서버 확인 중...")

        bgExecutor.execute {
            if (isRegisterMode) {
                when (val res = AuthClient.register(server, username, email, password)) {
                    is RegisterResult.Success -> runOnUiThread {
                        btnAuthSubmit.isEnabled = true
                        setAuthMode(false)
                        showAuthMsg("✅ ${res.message}")
                    }
                    is RegisterResult.Error -> runOnUiThread {
                        btnAuthSubmit.isEnabled = true
                        showAuthMsg("❌ ${res.message}")
                    }
                }
            } else {
                when (val res = AuthClient.login(server, username, password)) {
                    is AuthResult.Success -> {
                        store.saveAuth(server, res.username, res.sessionCookie)
                        AuthClient.fetchUpdateToken(server, res.sessionCookie)?.let { store.saveUpdateToken(it) }
                        BackupManager.writeAutoSnapshot(applicationContext, res.username)
                        runOnUiThread {
                            btnAuthSubmit.isEnabled = true
                            etPassword.setText("")
                            tvAuthMsg.visibility = View.GONE
                            toast("${res.username}님 로그인 완료 (로컬 DB 모드)")
                            syncAuthStateAndRender()
                        }
                    }
                    is AuthResult.Error -> runOnUiThread {
                        btnAuthSubmit.isEnabled = true
                        showAuthMsg("❌ ${res.message}")
                    }
                }
            }
        }
    }

    private fun reverifySessionInBackground() {
        val server = store.getServerUrl()
        val cookie = store.getSessionCookie()
        bgExecutor.execute {
            when (val res = AuthClient.verifySession(server, cookie)) {
                is VerifyResult.Valid -> {
                    store.markVerifiedNow()
                    runOnUiThread { updateHeaderStatus() }
                }
                is VerifyResult.Revoked -> {
                    store.clearAuthOnly()
                    runOnUiThread {
                        syncAuthStateAndRender()
                        showAuthMsg("🔒 ${res.message}")
                    }
                }
                is VerifyResult.Offline -> Unit
            }
        }
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("로그아웃")
            .setMessage("로그아웃하시겠습니까?\n폰 내부 로컬 DB에 저장된 수익·주유 데이터는 삭제되지 않고 안전하게 유지됩니다.")
            .setPositiveButton("로그아웃") { _, _ ->
                val server = store.getServerUrl()
                val cookie = store.getSessionCookie()
                store.clearAuthOnly()
                bgExecutor.execute { AuthClient.logout(server, cookie) }
                syncAuthStateAndRender()
                toast("로그아웃되었습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun selectPeriod(period: PeriodFilter) {
        currentPeriod = period
        val map = listOf(
            btnFilterToday to PeriodFilter.TODAY,
            btnFilterYesterday to PeriodFilter.YESTERDAY,
            btnFilter7d to PeriodFilter.LAST_7D,
            btnFilterMonth to PeriodFilter.MONTH,
            btnFilterAll to PeriodFilter.ALL
        )
        for ((btn, p) in map) {
            val tint = if (p == period) "#2563EB" else "#334155"
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(tint))
        }
        val dayActive = period == PeriodFilter.SINGLE_DAY || period == PeriodFilter.TODAY || period == PeriodFilter.YESTERDAY
        btnPickDay.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (dayActive) "#1E3A5F" else "#131C31"))
        btnPickDay.text = "📅 ${formatDayWithDow(selectedDay)}"
        btnPickYear.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (period == PeriodFilter.YEAR) "#1D4ED8" else "#131C31"))
        btnPickYear.text = "📆 ${selectedYear}년"
        btnPickRange.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (period == PeriodFilter.CUSTOM_RANGE) "#1D4ED8" else "#131C31"))
        btnPickRange.text = if (period == PeriodFilter.CUSTOM_RANGE) {
            "🗓 ${formatCompactRange(customStartDate, customEndDate)}"
        } else {
            "🗓 기간 선택"
        }
        refreshDashboard()
    }

    private fun selectTab(tab: ListTab) {
        currentTab = tab
        val map = listOf(
            btnTabEarnings to ListTab.EARNINGS,
            btnTabCalendar to ListTab.CALENDAR,
            btnTabRide to ListTab.RIDE,
            btnTabFuel to ListTab.FUEL,
            btnTabMaintenance to ListTab.MAINTENANCE,
            btnTabLogs to ListTab.LOGS
        )
        for ((btn, t) in map) {
            val tint = if (t == tab) "#0D9488" else "#334155"
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(tint))
        }
        refreshDashboard()
    }

    private fun getPeriodRange(): Triple<String?, String?, String> {
        val today = LocalDate.now()
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE
        return when (currentPeriod) {
            PeriodFilter.TODAY -> Triple(today.format(fmt), today.format(fmt), "오늘 (${formatDayWithDow(today)}) 순수익")
            PeriodFilter.YESTERDAY -> {
                val y = today.minusDays(1)
                Triple(y.format(fmt), y.format(fmt), "어제 (${formatDayWithDow(y)}) 순수익")
            }
            PeriodFilter.SINGLE_DAY -> {
                val d = selectedDay.format(fmt)
                Triple(d, d, "${formatDayWithDow(selectedDay)} 하루 순수익")
            }
            PeriodFilter.LAST_7D -> Triple(today.minusDays(6).format(fmt), today.format(fmt), "최근 7일 총 순수익")
            PeriodFilter.MONTH -> Triple(today.withDayOfMonth(1).format(fmt), today.format(fmt), "이번 달 총 순수익")
            PeriodFilter.YEAR -> Triple(
                LocalDate.of(selectedYear, 1, 1).format(fmt),
                LocalDate.of(selectedYear, 12, 31).format(fmt),
                "${selectedYear}년 전체 순수익"
            )
            PeriodFilter.CUSTOM_RANGE -> Triple(
                customStartDate.format(fmt),
                customEndDate.format(fmt),
                "${formatCompactRange(customStartDate, customEndDate)} 순수익"
            )
            PeriodFilter.ALL -> Triple(null, null, "전체 누적 순수익")
        }
    }

    private fun formatCompactRange(start: LocalDate, end: LocalDate): String {
        val sameYear = start.year == end.year && start.year == LocalDate.now().year
        return if (sameYear) {
            String.format(Locale.US, "%02d.%02d~%02d.%02d", start.monthValue, start.dayOfMonth, end.monthValue, end.dayOfMonth)
        } else {
            String.format(
                Locale.US,
                "%02d.%02d.%02d~%02d.%02d.%02d",
                start.year % 100, start.monthValue, start.dayOfMonth,
                end.year % 100, end.monthValue, end.dayOfMonth
            )
        }
    }

    private fun showYearPickerDialog() {
        val nowYear = LocalDate.now().year
        val years = (nowYear downTo minOf(2023, nowYear - 4)).toList()
        val labels = years.map { y ->
            when (y) {
                nowYear -> "${y}년 (올해)"
                nowYear - 1 -> "${y}년 (작년)"
                else -> "${y}년"
            }
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("📆 연도별 조회")
            .setItems(labels) { _, which ->
                selectedYear = years[which]
                selectPeriod(PeriodFilter.YEAR)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showCustomRangeDialog() {
        val dp = resources.displayMetrics.density
        var tmpStart = customStartDate
        var tmpEnd = customEndDate

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt(), (8 * dp).toInt())
        }

        val btnStart = MaterialButton(this).apply {
            text = "시작일: $tmpStart"
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E293B"))
            cornerRadius = (10 * dp).toInt()
        }
        val btnEnd = MaterialButton(this).apply {
            text = "종료일: $tmpEnd"
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E293B"))
            cornerRadius = (10 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
        }
        fun syncLabels() {
            btnStart.text = "시작일: $tmpStart"
            btnEnd.text = "종료일: $tmpEnd"
        }

        btnStart.setOnClickListener {
            DatePickerDialog(this, { _, y, m, d ->
                tmpStart = LocalDate.of(y, m + 1, d)
                if (tmpStart.isAfter(tmpEnd)) tmpEnd = tmpStart
                syncLabels()
            }, tmpStart.year, tmpStart.monthValue - 1, tmpStart.dayOfMonth).show()
        }
        btnEnd.setOnClickListener {
            DatePickerDialog(this, { _, y, m, d ->
                tmpEnd = LocalDate.of(y, m + 1, d)
                if (tmpEnd.isBefore(tmpStart)) tmpStart = tmpEnd
                syncLabels()
            }, tmpEnd.year, tmpEnd.monthValue - 1, tmpEnd.dayOfMonth).show()
        }
        root.addView(btnStart)
        root.addView(btnEnd)

        val quickTitle = TextView(this).apply {
            text = "빠른 기간 선택"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
        }
        root.addView(quickTitle)

        val today = LocalDate.now()
        val presets = listOf(
            "올해" to (LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)),
            "작년" to (LocalDate.of(today.year - 1, 1, 1) to LocalDate.of(today.year - 1, 12, 31)),
            "최근 30일" to (today.minusDays(29) to today),
            "최근 90일" to (today.minusDays(89) to today),
            "작년 상반기" to (LocalDate.of(today.year - 1, 1, 1) to LocalDate.of(today.year - 1, 6, 30)),
            "작년 하반기" to (LocalDate.of(today.year - 1, 7, 1) to LocalDate.of(today.year - 1, 12, 31))
        )
        for (chunk in presets.chunked(2)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * dp).toInt() }
            }
            for ((idx, pair) in chunk.withIndex()) {
                val (label, range) = pair
                val b = MaterialButton(this).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#E2E8F0"))
                    backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                    cornerRadius = (8 * dp).toInt()
                    layoutParams = LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f).apply {
                        if (idx == 0) rightMargin = (6 * dp).toInt()
                    }
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        tmpStart = range.first
                        tmpEnd = range.second
                        syncLabels()
                    }
                }
                row.addView(b)
            }
            root.addView(row)
        }

        AlertDialog.Builder(this)
            .setTitle("🗓 기간 직접 선택")
            .setView(root)
            .setPositiveButton("조회") { _, _ ->
                if (tmpStart.isAfter(tmpEnd)) {
                    customStartDate = tmpEnd
                    customEndDate = tmpStart
                } else {
                    customStartDate = tmpStart
                    customEndDate = tmpEnd
                }
                selectPeriod(PeriodFilter.CUSTOM_RANGE)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun updateHeaderStatus() {
        val days = store.remainingGraceDays()
        tvUserStatus.text = "${store.getUsername()} · 로컬 SQLite DB · 오프라인 ${days}일 유예"
    }

    private fun refreshDashboard() {
        updateHeaderStatus()
        btnPickDay.text = "📅 ${formatDayWithDow(selectedDay)}"

        val (startDate, endDate, label) = getPeriodRange()
        val summary = db.getSummary(startDate, endDate)

        val taxRate = store.getTotalTaxRate()
        val estTax = if (summary.totalNet > 0 && taxRate > 0f) Math.round(summary.totalNet * taxRate / 100.0) else 0L
        val netTakeHome = summary.netAfterFuel - estTax

        tvPeriodLabel.text = if (store.isTaxEnabled()) {
            "$label (주유·정비·세금 ${String.format(Locale.US, "%.1f", taxRate)}% 차감)"
        } else {
            "$label (주유·정비 차감)"
        }
        tvTotalNet.text = "${fmtWon(netTakeHome)}원"
        val deductParts = mutableListOf<String>()
        if (summary.totalFuel > 0) deductParts.add("주유 -${fmtWon(summary.totalFuel)}")
        if (summary.totalMaintenance > 0) deductParts.add("정비 -${fmtWon(summary.totalMaintenance)}")
        if (estTax > 0) deductParts.add("세금 -${fmtWon(estTax)}")
        tvNetAfterFuel.text = if (deductParts.isNotEmpty()) {
            "배달 ${fmtWon(summary.totalNet)}원 (${deductParts.joinToString(" · ")})"
        } else {
            "배달 ${fmtWon(summary.totalNet)}원"
        }
        tvTotalCount.text = "${summary.totalDeliveries}건"
        tvAvgPay.text = "${fmtWon(summary.avgPerDelivery)}원"
        tvTotalFuel.text = "${fmtWon(summary.totalExpense)}원"

        val liveSnap = RideStateBus.snapshot()
        val todayDate = LocalDate.now()
        val includeLive = liveSnap.isRunning && (
            currentPeriod == PeriodFilter.TODAY ||
                currentPeriod == PeriodFilter.LAST_7D ||
                currentPeriod == PeriodFilter.MONTH ||
                currentPeriod == PeriodFilter.ALL ||
                (currentPeriod == PeriodFilter.YEAR && selectedYear == todayDate.year) ||
                (currentPeriod == PeriodFilter.CUSTOM_RANGE && !todayDate.isBefore(customStartDate) && !todayDate.isAfter(customEndDate)) ||
                (currentPeriod == PeriodFilter.SINGLE_DAY && selectedDay == todayDate)
            )
        val totalSec = summary.totalDurationSec + (if (includeLive) liveSnap.durationSec else 0L)
        val totalDist = summary.totalDistanceKm + (if (includeLive) liveSnap.distanceKm else 0.0)
        val hourly = if (totalSec >= 60L) (summary.totalNet * 3600L) / totalSec else 0L
        val wonPerKm = if (totalDist >= 0.2) (summary.totalNet / totalDist).toLong() else 0L
        tvHourlyWage.text = if (hourly > 0) "${fmtWon(hourly)}원/h" else "운행기록 없음"
        tvRideDist.text = if (totalDist >= 0.1) {
            "${String.format(Locale.US, "%.1f", totalDist)}km (${fmtWon(wonPerKm)}원)"
        } else {
            "0.0km"
        }
        tvEstTax.text = if (store.isTaxEnabled()) "-${fmtWon(estTax)}원" else "미적용 (탭)"
        updateRideControlBanner()

        val total = summary.totalNet.coerceAtLeast(1L)
        val bPct = if (summary.totalNet > 0) ((summary.baeminNet * 100) / total).toInt() else 0
        val cPct = if (summary.totalNet > 0) (100 - bPct) else 0
        tvBaeminSummary.text = "배민 ${fmtWon(summary.baeminNet)}원 (${summary.baeminCount}건 · $bPct%)"
        tvCoupangSummary.text = "쿠팡 ${fmtWon(summary.coupangNet)}원 (${summary.coupangCount}건 · $cPct%)"

        val bWeight = if (summary.totalNet > 0) bPct.coerceAtLeast(if (summary.baeminNet > 0) 4 else 0).toFloat() else 50f
        val cWeight = if (summary.totalNet > 0) cPct.coerceAtLeast(if (summary.coupangNet > 0) 4 else 0).toFloat() else 50f
        (barBaeminRatio.layoutParams as LinearLayout.LayoutParams).weight = bWeight
        (barCoupangRatio.layoutParams as LinearLayout.LayoutParams).weight = cWeight
        barBaeminRatio.requestLayout()
        barCoupangRatio.requestLayout()

        // 이번 달 목표 달성률 (항상 이번 달 기준 계산)
        val today = LocalDate.now()
        val monthStart = today.withDayOfMonth(1).toString()
        val monthEnd = today.withDayOfMonth(today.lengthOfMonth()).toString()
        val monthSummary = db.getSummary(monthStart, monthEnd)
        val goal = store.getMonthlyGoal()
        val goalPct = ((monthSummary.totalNet * 100) / goal).toInt().coerceIn(0, 100)
        tvGoalTitle.text = "🎯 이번 달 목표 ${fmtWon(goal)}원 (${fmtWon(monthSummary.totalNet)}원 달성 · 탭하여 변경)"
        tvGoalPercent.text = "$goalPct%"
        pbMonthlyGoal.progress = goalPct

        // 일별 누적 막대 차트 (단일 일자가 아닐 때 표시)
        val isSingleDay = currentPeriod == PeriodFilter.TODAY ||
            currentPeriod == PeriodFilter.YESTERDAY ||
            currentPeriod == PeriodFilter.SINGLE_DAY
        if (isSingleDay || currentTab == ListTab.CALENDAR) {
            chartCard.visibility = View.GONE
        } else {
            chartCard.visibility = View.VISIBLE
            dailyBarChart.setData(db.getDailyStats(startDate, endDate))
        }

        if (currentTab == ListTab.CALENDAR) {
            calendarSection.visibility = View.VISIBLE
            tvListHint.visibility = View.GONE
            listContainer.visibility = View.GONE
            renderCalendar()
        } else {
            calendarSection.visibility = View.GONE
            tvListHint.visibility = View.VISIBLE
            listContainer.visibility = View.VISIBLE
            renderList(startDate, endDate)
        }
    }

    // ══════════════════════════════════════════════════
    // 달력 보기 (월간 7열 그리드 + 일별 수익·건수·주유)
    // ══════════════════════════════════════════════════
    private fun renderCalendar() {
        calendarGrid.removeAllViews()

        val startStr = calendarMonth.atDay(1).toString()
        val endStr = calendarMonth.atEndOfMonth().toString()
        val stats = db.getDailyStats(startStr, endStr).associateBy { it.workDate }
        val monthSum = db.getSummary(startStr, endStr)

        tvCalMonthTitle.text = "${calendarMonth.year}년 ${calendarMonth.monthValue}월"
        val calExpText = if (monthSum.totalMaintenance > 0) {
            "주유 ${fmtWon(monthSum.totalFuel)} · 정비 ${fmtWon(monthSum.totalMaintenance)}"
        } else {
            "주유 ${fmtWon(monthSum.totalFuel)}원"
        }
        tvCalMonthTotal.text = "실순수익 ${fmtWon(monthSum.netAfterFuel)}원 · ${monthSum.totalDeliveries}건 ($calExpText)"

        val firstDay = calendarMonth.atDay(1)
        val startOffset = when (firstDay.dayOfWeek) {
            DayOfWeek.SUNDAY -> 0
            DayOfWeek.MONDAY -> 1
            DayOfWeek.TUESDAY -> 2
            DayOfWeek.WEDNESDAY -> 3
            DayOfWeek.THURSDAY -> 4
            DayOfWeek.FRIDAY -> 5
            DayOfWeek.SATURDAY -> 6
        }
        val daysInMonth = calendarMonth.lengthOfMonth()
        val totalCells = ((startOffset + daysInMonth + 6) / 7) * 7
        val today = LocalDate.now()
        val dp = resources.displayMetrics.density

        var cellIdx = 0
        while (cellIdx < totalCells) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (4 * dp).toInt() }
            }

            for (col in 0 until 7) {
                val dayNum = cellIdx - startOffset + 1
                val cellCard = MaterialCardView(this).apply {
                    radius = 8 * dp
                    layoutParams = LinearLayout.LayoutParams(0, (66 * dp).toInt(), 1f).apply {
                        val m = (2 * dp).toInt()
                        setMargins(m, 0, m, 0)
                    }
                }

                if (dayNum in 1..daysInMonth) {
                    val date = calendarMonth.atDay(dayNum)
                    val dateStr = date.toString()
                    val st = stats[dateStr]
                    val isToday = date == today
                    val isSelected = date == selectedDay && currentPeriod == PeriodFilter.SINGLE_DAY

                    cellCard.setCardBackgroundColor(
                        Color.parseColor(
                            when {
                                isSelected -> "#1E3A5F"
                                st != null && st.totalNet > 0 -> "#0F2438"
                                else -> "#0D1426"
                            }
                        )
                    )
                    cellCard.strokeWidth = (if (isToday || isSelected) 1.5f else 0.8f * dp).toInt().coerceAtLeast(1)
                    cellCard.strokeColor = Color.parseColor(
                        when {
                            isToday -> "#2AC1BC"
                            isSelected -> "#60A5FA"
                            else -> "#1E293B"
                        }
                    )

                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        val p = (3 * dp).toInt()
                        setPadding(p, p, p, p)
                    }

                    val dayColor = when (col) {
                        0 -> "#F87171"
                        6 -> "#60A5FA"
                        else -> "#E2E8F0"
                    }
                    val tvDay = TextView(this).apply {
                        text = dayNum.toString()
                        setTextColor(Color.parseColor(dayColor))
                        textSize = 11.5f
                        setTypeface(null, if (isToday) Typeface.BOLD else Typeface.NORMAL)
                    }
                    box.addView(tvDay)

                    if (st != null && st.totalNet > 0) {
                        val tvAmt = TextView(this).apply {
                            text = compactWon(st.netReal)
                            setTextColor(Color.parseColor(if (st.netReal >= 0) "#34D399" else "#F87171"))
                            textSize = 9.5f
                            setTypeface(null, Typeface.BOLD)
                            maxLines = 1
                        }
                        val badges = buildString {
                            append("${st.deliveryCount}건")
                            if (st.fuelAmount > 0) append("·⛽")
                            if (st.maintenanceAmount > 0) append("·🔧")
                        }
                        val tvCnt = TextView(this).apply {
                            text = badges
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 8.5f
                            maxLines = 1
                        }
                        box.addView(tvAmt)
                        box.addView(tvCnt)
                    } else if (st != null && (st.fuelAmount > 0 || st.maintenanceAmount > 0)) {
                        val totalExp = st.fuelAmount + st.maintenanceAmount
                        val ico = if (st.maintenanceAmount > 0) "🔧" else "⛽"
                        val tvFuel = TextView(this).apply {
                            text = "$ico-${compactWon(totalExp)}"
                            setTextColor(Color.parseColor("#F87171"))
                            textSize = 8.5f
                            maxLines = 1
                        }
                        box.addView(tvFuel)
                    }

                    cellCard.addView(box)
                    cellCard.isClickable = true
                    cellCard.isFocusable = true
                    cellCard.setOnClickListener {
                        selectedDay = date
                        currentTab = ListTab.EARNINGS
                        selectTab(ListTab.EARNINGS)
                        selectPeriod(PeriodFilter.SINGLE_DAY)
                    }
                } else {
                    cellCard.setCardBackgroundColor(Color.TRANSPARENT)
                    cellCard.strokeWidth = 0
                }

                row.addView(cellCard)
                cellIdx++
            }
            calendarGrid.addView(row)
        }
    }

    private fun renderList(startDate: String?, endDate: String?) {
        listContainer.removeAllViews()
        when (currentTab) {
            ListTab.EARNINGS -> {
                tvListHint.text = "수익 항목을 누르면 수정하거나 삭제할 수 있습니다."
                val items = db.listEarnings(startDate, endDate, 100)
                if (items.isEmpty()) {
                    addEmptyNotice("해당 기간에 등록된 수익 내역이 없습니다.\n상단 '+ 수익' 버튼이나 자동수집으로 기록해 보세요.")
                    return
                }
                for (item in items) {
                    val isCoupang = item.platform == "coupang"
                    val badge = if (isCoupang) "쿠팡" else "배민"
                    val accent = if (isCoupang) "#60A5FA" else "#2DD4BF"
                    val title = "${item.workDate} · [$badge] ${item.deliveryCount}건"
                    val amount = "${fmtWon(item.netPay.toLong())}원"
                    val sub = buildString {
                        if (item.promoPay > 0) append("프로모션 +${fmtWon(item.promoPay.toLong())}원 · ")
                        if (item.deduction > 0) append("공제 -${fmtWon(item.deduction.toLong())}원 · ")
                        append(item.memo.ifBlank { if (item.source == "screen_auto") "화면 자동수집" else "수동 등록" })
                    }
                    addRowCard(title, amount, sub, accent) {
                        showEarningActionDialog(item)
                    }
                }
            }

            ListTab.FUEL -> {
                tvListHint.text = "주유 항목을 누르면 삭제할 수 있습니다."
                val items = db.listFuel(startDate, endDate, 100)
                if (items.isEmpty()) {
                    addEmptyNotice("해당 기간에 등록된 주유 내역이 없습니다.\n상단 '+ 주유' 버튼이나 주유 알림 자동수집으로 기록됩니다.")
                    return
                }
                for (item in items) {
                    val title = "${item.workDate} · ${item.station.ifBlank { "주유소" }}"
                    val amount = "-${fmtWon(item.amount.toLong())}원"
                    val sub = item.memo.ifBlank { if (item.source == "notify_auto") "알림 자동기록" else "수동 등록" }
                    addRowCard(title, amount, sub, "#F87171") {
                        AlertDialog.Builder(this)
                            .setTitle("주유 내역 삭제")
                            .setMessage("$title (${fmtWon(item.amount.toLong())}원)\n이 기록을 삭제하시겠습니까?")
                            .setPositiveButton("삭제") { _, _ ->
                                db.deleteFuel(item.id)
                                triggerAutoBackup()
                                refreshDashboard()
                                toast("주유 내역을 삭제했습니다.")
                            }
                            .setNegativeButton("취소", null)
                            .show()
                    }
                }
            }

            ListTab.MAINTENANCE -> {
                val items = db.listMaintenance(startDate, endDate, 100)
                val sumCost = items.sumOf { it.cost.toLong() }
                val (latestOdo, latestMaintDate) = db.getLatestMaintenanceOdometer()
                val gpsSinceKm = if (latestMaintDate.isNotBlank()) db.getDistanceKmSince(latestMaintDate) else 0.0
                val estCurrentOdo = if (latestOdo > 0) latestOdo + gpsSinceKm.toInt() else 0
                val odoHint = if (estCurrentOdo > 0) " · 추정 누적 ${fmtWon(estCurrentOdo.toLong())}km (GPS +${gpsSinceKm.toInt()}km)" else ""
                tvListHint.text = "정비 합계 ${fmtWon(sumCost)}원 (${items.size}건)$odoHint"
                listContainer.addView(makeDialogButton("🔧 + 새 정비 이력 등록하기", "#4F46E5") {
                    showMaintenanceDialog(null)
                })
                if (items.isEmpty()) {
                    addEmptyNotice("등록된 정비 이력이 없습니다.\n위 버튼이나 상단 '+ 주유·정비'로 엔진오일·타이어·브레이크 등을 기록해 보세요.")
                    return
                }
                for (item in items) {
                    val odoPart = if (item.odometer > 0) " · ${fmtWon(item.odometer.toLong())}km" else ""
                    val remainBadge = if (item.nextDueKm > 0 && estCurrentOdo > 0) {
                        val remain = item.nextDueKm - estCurrentOdo
                        if (remain <= 0) " ⚠️교체초과(${-remain}km)" else if (remain <= 300) " ⚠️임박(${remain}km남음)" else " (${remain}km남음)"
                    } else ""
                    val title = "${item.serviceDate} · [${item.category}] ${item.itemName}$remainBadge"
                    val amount = "-${fmtWon(item.cost.toLong())}원"
                    val sub = buildString {
                        if (item.odometer > 0) append("주행 ${fmtWon(item.odometer.toLong())}km")
                        if (item.shopName.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(item.shopName)
                        }
                        if (item.nextDueKm > 0 || item.nextDueDate.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append("다음예정:")
                            if (item.nextDueKm > 0) append(" ${fmtWon(item.nextDueKm.toLong())}km")
                            if (item.nextDueDate.isNotBlank()) append(" ${item.nextDueDate}")
                        }
                        if (item.memo.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(item.memo)
                        }
                        if (isEmpty()) append("수동 정비 기록$odoPart")
                    }
                    val accent = if (remainBadge.contains("⚠️")) "#EF4444" else "#FBBF24"
                    addRowCard(title, amount, sub, accent) {
                        showMaintenanceActionDialog(item)
                    }
                }
            }

            ListTab.RIDE -> {
                val rides = db.listRideSessions(startDate, endDate, 100)
                val camCount = db.countRearCameras()
                val totalDurSec = rides.sumOf { it.durationSec }
                val totalCallSec = rides.sumOf { it.waitCallSec }
                val totalCookSec = rides.sumOf { it.waitCookSec }
                val totalDist = rides.sumOf { it.distanceKm }
                tvListHint.text = "운행 ${rides.size}회 · ${formatDurHM(totalDurSec)} · ${String.format(Locale.US, "%.1f", totalDist)}km (콜대기 ${formatDurHM(totalCallSec)} · 조리 ${formatDurHM(totalCookSec)})"
                listContainer.addView(makeDialogButton("📷 후면단속카메라 관리 · 공유 동기화 (${camCount}개)", "#BE123C") {
                    showCameraHubDialog()
                })
                listContainer.addView(makeDialogButton("🧾 세금·보험 자동 차감 설정 (${if (store.isTaxEnabled()) "${String.format(Locale.US, "%.1f", store.getTotalTaxRate())}%" else "꺼짐"})", "#D97706") {
                    showTaxSettingsDialog()
                })
                val todayStr = LocalDate.now().toString()
                val todayRides = db.listRideSessions(todayStr, todayStr, 50)
                if (todayRides.size >= 2) {
                    val todayDur = todayRides.sumOf { it.durationSec }
                    val todayKm = todayRides.sumOf { it.distanceKm }
                    listContainer.addView(
                        makeDialogButton(
                            "🎬 오늘 운행 전체 통합 지도 · 동영상 (${todayRides.size}회 · ${formatDurHM(todayDur)} · ${String.format(Locale.US, "%.1f", todayKm)}km)",
                            "#7C3AED"
                        ) {
                            val merged = RouteVideoExporter.mergeDailySessions(todayRides)
                            showRideTimelineDialog(merged, isMergedDay = true, mergedCount = todayRides.size)
                        }
                    )
                }
                if (rides.isEmpty()) {
                    addEmptyNotice("저장된 운행 기록이 없습니다.\n상단 '▶ 운행 시작'을 눌러 주행하면 시급·주행거리·콜/조리대기·경로가 자동 저장됩니다.")
                    return
                }
                val groupedByDate = LinkedHashMap<String, MutableList<RideSessionRecord>>()
                for (r in rides) {
                    groupedByDate.getOrPut(r.workDate) { ArrayList() }.add(r)
                }
                for ((date, dayRides) in groupedByDate) {
                    if (dayRides.size >= 2) {
                        val sortedDay = dayRides.sortedWith(compareBy<RideSessionRecord>({ it.startedAt.ifBlank { "99:99" } }, { it.id }))
                        val spanStart = sortedDay.firstOrNull { it.startedAt.isNotBlank() }?.startedAt.orEmpty()
                        val spanEnd = sortedDay.lastOrNull { it.endedAt.isNotBlank() }?.endedAt.orEmpty()
                        val dDur = dayRides.sumOf { it.durationSec }
                        val dKm = dayRides.sumOf { it.distanceKm }
                        val dOrders = dayRides.sumOf { it.completedOrders }
                        val dCall = dayRides.sumOf { it.waitCallSec }
                        val dCook = dayRides.sumOf { it.waitCookSec }
                        val dDeliv = dayRides.sumOf { it.deliveringSec }
                        addRowCard(
                            "🎬 $date 전체 통합 (${dayRides.size}회 · $spanStart~$spanEnd · ${formatDurHM(dDur)})",
                            "${String.format(Locale.US, "%.1f", dKm)}km",
                            "당일 합산 · 완료 ${dOrders}건 · 콜대기 ${formatDurHM(dCall)} · 조리 ${formatDurHM(dCook)} · 배달 ${formatDurHM(dDeliv)} (탭→통합 동영상)",
                            "#A78BFA"
                        ) {
                            val merged = RouteVideoExporter.mergeDailySessions(dayRides)
                            showRideTimelineDialog(merged, isMergedDay = true, mergedCount = dayRides.size)
                        }
                    }
                    for (r in dayRides) {
                        val hm = formatDurHM(r.durationSec)
                        val title = "${r.workDate} (${r.startedAt}~${r.endedAt}) · $hm"
                        val right = "${String.format(Locale.US, "%.1f", r.distanceKm)}km"
                        val sub = "완료 ${r.completedOrders}건 · 콜대기 ${formatDurHM(r.waitCallSec)} · 조리대기 ${formatDurHM(r.waitCookSec)} · 배달 ${formatDurHM(r.deliveringSec)}"
                        addRowCard(title, right, sub, "#38BDF8") {
                            showRideTimelineDialog(r)
                        }
                    }
                }
            }

            ListTab.LOGS -> {
                val allInPeriod = db.listActivityLogs(startDate, endDate, "", 1000)
                val logs = if (selectedLogCategory.isBlank()) {
                    allInPeriod
                } else {
                    db.listActivityLogs(startDate, endDate, selectedLogCategory, 500)
                }
                val cycles = allInPeriod.filter { it.category == "사이클" }
                val pickups = allInPeriod.filter { it.category == "픽업" && it.cookWaitSec > 0L }
                val cycCount = cycles.size
                val cycOrders = cycles.sumOf { it.cycleOrders }
                val cycKm = cycles.sumOf { it.cycleDistanceKm }
                val cycSec = cycles.sumOf { it.cycleDurationSec }
                val cycFee = cycles.sumOf { it.feeWon.toLong() }
                val avgKm = if (cycCount > 0) cycKm / cycCount else 0.0
                val avgSec = if (cycCount > 0) cycSec / cycCount else 0L
                val perOrderSec = if (cycOrders > 0) cycSec / cycOrders else 0L
                val wonPerKm = if (cycKm >= 0.1 && cycFee > 0L) Math.round(cycFee / cycKm) else 0L
                val hourlyWage = if (cycSec >= 60L && cycFee > 0L) (cycFee * 3600L) / cycSec else 0L
                val avgCookSec = if (pickups.isNotEmpty()) pickups.sumOf { it.cookWaitSec } / pickups.size else 0L

                tvListHint.text = "콜·픽업·완료·사이클 ${logs.size}건 · 사이클 ${cycCount}회 (${cycOrders}건)"

                // 1) 콜·사이클 분석 요약 카드
                val summaryBody = if (cycCount > 0) {
                    val line1 = "완료 사이클 ${cycCount}회 (총 ${cycOrders}건 · 평균 ${String.format(Locale.US, "%.1f", cycOrders.toDouble() / cycCount)}건)"
                    val line2 = buildString {
                        append("평균 ${String.format(Locale.US, "%.1f", avgKm)}km (누적 ${String.format(Locale.US, "%.1f", cycKm)}km)")
                        if (wonPerKm > 0L) append(" · km당 ${fmtWon(wonPerKm)}원")
                    }
                    val line3 = buildString {
                        append("평균 ${formatDurHMS(avgSec)} · 건당 ${formatDurHMS(perOrderSec)}")
                        if (hourlyWage > 0L) append(" · 시급 ${fmtWon(hourlyWage)}원")
                        if (avgCookSec > 0L) append("\n평균 조리대기 ${formatDurHMS(avgCookSec)}")
                    }
                    "$line1\n$line2\n$line3"
                } else {
                    "선택 기간에 완료된 사이클 기록이 없습니다. 운행 시 콜수락·픽업·완료·사이클이 자동 집계됩니다."
                }
                val rightSummary = if (cycFee > 0L) "${fmtWon(cycFee)}원" else "${cycCount}회"
                addRowCard("📊 콜 · 사이클 분석 요약", rightSummary, summaryBody, "#FDE047", null)

                // 2) 분석 카테고리 필터 칩 행 (불필요한 상태 전환 로그 제외)
                val dp = resources.displayMetrics.density
                val filterRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * dp).toInt() }
                }
                val filterItems = listOf(
                    "" to "전체",
                    "사이클" to "🔄사이클",
                    "완료" to "✅완료",
                    "픽업" to "🍳픽업",
                    "콜수락" to "📞콜"
                )
                for ((key, label) in filterItems) {
                    val active = selectedLogCategory == key
                    val chip = MaterialButton(this).apply {
                        text = label
                        textSize = 11f
                        setTextColor(Color.WHITE)
                        backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (active) "#0284C7" else "#1E293B"))
                        cornerRadius = (10 * dp).toInt()
                        minWidth = 0
                        minimumWidth = 0
                        setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
                        layoutParams = LinearLayout.LayoutParams(0, (38 * dp).toInt(), 1f).apply {
                            marginEnd = (3 * dp).toInt()
                        }
                        setOnClickListener {
                            selectedLogCategory = key
                            val (s, e, _) = getPeriodRange()
                            renderList(s, e)
                        }
                    }
                    filterRow.addView(chip)
                }
                listContainer.addView(filterRow)

                // 3) 분석용 CSV 내보내기 · 메모 추가 버튼 행
                val actionRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * dp).toInt() }
                }
                val btnCsv = MaterialButton(this).apply {
                    text = "📤 분석용 CSV 저장"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
                    cornerRadius = (10 * dp).toInt()
                    layoutParams = LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1.3f).apply {
                        marginEnd = (6 * dp).toInt()
                    }
                    setOnClickListener {
                        createActivityCsvExportLauncher.launch(BackupManager.suggestActivityCsvFileName())
                    }
                }
                val btnMemo = MaterialButton(this).apply {
                    text = "📝 메모 기록"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))
                    cornerRadius = (10 * dp).toInt()
                    layoutParams = LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f)
                    setOnClickListener { showAddActivityMemoDialog() }
                }
                actionRow.addView(btnCsv)
                actionRow.addView(btnMemo)
                listContainer.addView(actionRow)

                if (logs.isEmpty()) {
                    addEmptyNotice("조회된 콜·픽업·완료·사이클 기록이 없습니다.")
                    return
                }
                for (log in logs.take(200)) {
                    val shortTime = if (log.occurredAt.length >= 16) log.occurredAt.substring(5, 16) else log.occurredAt
                    val catIcon = when (log.category) {
                        "사이클" -> "🔄 사이클"
                        "완료" -> "✅ 완료"
                        "픽업" -> "🍳 픽업"
                        "콜수락" -> "📞 콜수락"
                        "금액차이" -> "🚨 금액차이"
                        "메모" -> "📝 메모"
                        else -> log.category
                    }
                    val accent = when (log.category) {
                        "사이클" -> "#FDE047"
                        "완료" -> "#34D399"
                        "픽업" -> "#FDBA74"
                        "콜수락" -> "#60A5FA"
                        "금액차이" -> "#F87171"
                        else -> "#94A3B8"
                    }
                    val rightLabel = when {
                        log.feeWon > 0 -> "${fmtWon(log.feeWon.toLong())}원"
                        log.expectedFeeWon > 0 -> "제시 ${fmtWon(log.expectedFeeWon.toLong())}원"
                        log.category == "픽업" && log.cookWaitSec > 0L -> "조리 ${formatDurHMS(log.cookWaitSec)}"
                        log.category == "사이클" && log.cycleOrders > 0 -> "#${log.cycleSeq} · ${log.cycleOrders}건"
                        else -> log.platform.ifBlank { "-" }
                    }
                    val metricParts = mutableListOf<String>()
                    if (log.platform.isNotBlank()) metricParts.add(log.platform)
                    if (log.category == "사이클" && log.cycleSeq > 0) metricParts.add("#${log.cycleSeq}(${log.cycleOrders}건)")
                    if (log.cycleDistanceKm > 0.01) metricParts.add(String.format(Locale.US, "%.1fkm", log.cycleDistanceKm))
                    if (log.cycleDurationSec > 0L) metricParts.add(formatDurHMS(log.cycleDurationSec))
                    if ((log.category == "픽업" || log.category == "사이클") && log.cookWaitSec > 0L) metricParts.add("조리 ${formatDurHMS(log.cookWaitSec)}")
                    if (log.startClock.isNotBlank() && log.endClock.isNotBlank()) metricParts.add("${log.startClock}~${log.endClock}")
                    if (log.feeWon > 0 && log.cycleDistanceKm >= 0.1) {
                        metricParts.add("${fmtWon(Math.round(log.feeWon / log.cycleDistanceKm))}원/km")
                    }
                    if (log.feeWon > 0 && log.cycleDurationSec >= 60L) {
                        metricParts.add("시급 ${fmtWon((log.feeWon.toLong() * 3600L) / log.cycleDurationSec)}원")
                    }
                    val detailLine = buildString {
                        if (metricParts.isNotEmpty()) append(metricParts.joinToString(" · "))
                        val extra = listOfNotNull(
                            log.storeName.takeIf { it.isNotBlank() },
                            log.orderCode.takeIf { it.isNotBlank() }?.let { "#$it" }
                        ).joinToString(" ")
                        if (extra.isNotBlank()) {
                            if (isNotEmpty()) append("\n")
                            append(extra)
                        } else if (isEmpty() || log.category == "메모" || log.category == "금액차이") {
                            if (isNotEmpty()) append("\n")
                            append(log.message)
                        }
                        if (log.feeWon > 0 && log.expectedFeeWon > 0 && log.feeWon != log.expectedFeeWon) {
                            val diff = log.feeWon - log.expectedFeeWon
                            val sign = if (diff > 0) "+" else ""
                            append("\n제시 대비 ${sign}${fmtWon(diff.toLong())}원")
                        }
                    }
                    addRowCard("$catIcon · $shortTime", rightLabel, detailLine, accent) {
                        AlertDialog.Builder(this)
                            .setTitle("$catIcon 상세")
                            .setMessage("발생시각: ${log.occurredAt}\n${detailLine}\n\n${log.message}")
                            .setNegativeButton("닫기", null)
                            .setNeutralButton("삭제") { _, _ ->
                                db.deleteActivityLog(log.id)
                                toast("기록을 삭제했습니다.")
                                val (s, e, _) = getPeriodRange()
                                renderList(s, e)
                            }
                            .show()
                    }
                }
            }

            ListTab.CALENDAR -> Unit
        }
    }

    private fun addEmptyNotice(msg: String) {
        val tv = TextView(this).apply {
            text = msg
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(16, 28, 16, 28)
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        }
        listContainer.addView(tv)
    }

    private fun addRowCard(
        leftTitle: String,
        rightValue: String,
        subtitle: String,
        rightColorHex: String,
        onClick: (() -> Unit)?
    ) {
        val dp = resources.displayMetrics.density
        val card = MaterialCardView(this).apply {
            radius = 12 * dp
            setCardBackgroundColor(Color.parseColor("#131C31"))
            strokeColor = Color.parseColor("#24314D")
            strokeWidth = (1 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * dp).toInt()
            }
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (12 * dp).toInt()
            setPadding(p, p, p, p)
        }

        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tvLeft = TextView(this).apply {
            text = leftTitle
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvRight = TextView(this).apply {
            text = rightValue
            setTextColor(Color.parseColor(rightColorHex))
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
        }
        topRow.addView(tvLeft)
        topRow.addView(tvRight)

        val tvSub = TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }

        inner.addView(topRow)
        inner.addView(tvSub)
        card.addView(inner)
        listContainer.addView(card)
    }

    private fun showMonthlyGoalDialog() {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        val etGoal = makeInput("이번 달 목표 수익 (원)", store.getMonthlyGoal().toString(), InputType.TYPE_CLASS_NUMBER)
        layout.addView(etGoal)

        AlertDialog.Builder(this)
            .setTitle("🎯 월 목표 수익 설정")
            .setView(layout)
            .setPositiveButton("저장") { _, _ ->
                val v = etGoal.text.toString().trim().toLongOrNull()
                if (v == null || v < 100_000L) {
                    toast("100,000원 이상의 금액을 입력해 주세요.")
                    return@setPositiveButton
                }
                store.setMonthlyGoal(v)
                refreshDashboard()
                toast("월 목표를 ${fmtWon(v)}원으로 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEarningActionDialog(item: EarningRecord) {
        val box = createDialogContainer("수익 관리 · ${item.workDate}", "${fmtWon(item.netPay.toLong())}원 (${item.deliveryCount}건)")
        var dlg: AlertDialog? = null
        box.addView(makeDialogButton("✏️ 이 수익 내역 수정하기", "#2563EB") {
            dlg?.dismiss()
            showEarningDialog(item)
        })
        box.addView(makeDialogButton("🗑️ 이 수익 내역 삭제하기", "#DC2626") {
            dlg?.dismiss()
            AlertDialog.Builder(this)
                .setTitle("수익 삭제")
                .setMessage("이 수익 내역을 삭제하시겠습니까?")
                .setPositiveButton("삭제") { _, _ ->
                    db.deleteEarning(item.id)
                    triggerAutoBackup()
                    refreshDashboard()
                    toast("수익 내역을 삭제했습니다.")
                }
                .setNegativeButton("취소", null)
                .show()
        })
        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun showAddEarningChooser() {
        val box = createDialogContainer("➕ 수익 / 미션 등록", "등록할 항목 버튼을 선택해 주세요.")
        var dlg: AlertDialog? = null
        box.addView(makeDialogButton("🛵 일반 배달 수익 등록 (건수 · 기본료 · 프로모션)", "#0D9488") {
            dlg?.dismiss()
            showEarningDialog(null)
        })
        box.addView(makeDialogButton("🏆 미션보상금만 빠르게 추가 (당일 프로모션 합산)", "#D97706") {
            dlg?.dismiss()
            showQuickMissionDialog()
        })
        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun showQuickMissionDialog() {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }

        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbBaemin = RadioButton(this).apply { text = "배민커넥트"; id = View.generateViewId(); isChecked = true }
        val rbCoupang = RadioButton(this).apply { text = "쿠팡이츠"; id = View.generateViewId() }
        rg.addView(rbBaemin)
        rg.addView(rbCoupang)
        layout.addView(rg)

        val etDate = makeInput("달성일 (YYYY-MM-DD)", selectedDay.toString(), InputType.TYPE_CLASS_TEXT)
        val etAmount = makeInput("미션보상금 (원, 예: 15000)", "", InputType.TYPE_CLASS_NUMBER)
        val etTitle = makeInput("미션 이름 (예: 점심 피크 미션)", "", InputType.TYPE_CLASS_TEXT)
        listOf(etDate, etAmount, etTitle).forEach { layout.addView(it) }

        AlertDialog.Builder(this)
            .setTitle("🏆 미션보상금 빠른 등록")
            .setView(layout)
            .setPositiveButton("적립") { _, _ ->
                val date = etDate.text.toString().trim()
                val platform = if (rbCoupang.isChecked) "coupang" else "baemin"
                val amount = etAmount.text.toString().trim().toIntOrNull() ?: 0
                val title = etTitle.text.toString().trim().ifBlank { "미션 보상" }

                if (!Regex("""^\d{4}-\d{2}-\d{2}$""").matches(date)) {
                    toast("날짜를 YYYY-MM-DD 형식으로 입력해 주세요.")
                    return@setPositiveButton
                }
                if (amount <= 0) {
                    toast("미션보상금을 1원 이상 입력해 주세요.")
                    return@setPositiveButton
                }
                val key = "manual_mission|$platform|$date|$amount|${System.currentTimeMillis()}"
                db.addMissionBonus(platform, date, amount, title, key, "manual_mission")
                db.addLog("미션수동", "ok", "$title +${fmtWon(amount.toLong())}원 등록")
                triggerAutoBackup()
                refreshDashboard()
                toast("🏆 미션보상금 +${fmtWon(amount.toLong())}원을 합산했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEarningDialog(existing: EarningRecord?) {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }

        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbBaemin = RadioButton(this).apply { text = "배민커넥트"; id = View.generateViewId() }
        val rbCoupang = RadioButton(this).apply { text = "쿠팡이츠"; id = View.generateViewId() }
        rg.addView(rbBaemin)
        rg.addView(rbCoupang)
        if (existing?.platform == "coupang") rbCoupang.isChecked = true else rbBaemin.isChecked = true
        layout.addView(rg)

        val defaultDate = existing?.workDate ?: selectedDay.toString()
        val etDate = makeInput("운행일 (YYYY-MM-DD)", defaultDate, InputType.TYPE_CLASS_TEXT)
        val etCount = makeInput("배달 건수", existing?.deliveryCount?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etBase = makeInput("기본 배달료 (원)", existing?.basePay?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etPromo = makeInput("프로모션/미션 수당 (원, 선택)", existing?.promoPay?.takeIf { it > 0 }?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etDed = makeInput("공제액 (원, 선택)", existing?.deduction?.takeIf { it > 0 }?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etMemo = makeInput("메모 (선택)", existing?.memo ?: "", InputType.TYPE_CLASS_TEXT)

        listOf(etDate, etCount, etBase, etPromo, etDed, etMemo).forEach { layout.addView(it) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "수익 등록 (로컬 DB)" else "수익 수정")
            .setView(layout)
            .setPositiveButton("저장") { _, _ ->
                val date = etDate.text.toString().trim()
                val platform = if (rbCoupang.isChecked) "coupang" else "baemin"
                val count = etCount.text.toString().trim().toIntOrNull() ?: 0
                val base = etBase.text.toString().trim().toIntOrNull() ?: 0
                val promo = etPromo.text.toString().trim().toIntOrNull() ?: 0
                val ded = etDed.text.toString().trim().toIntOrNull() ?: 0
                val memo = etMemo.text.toString().trim()

                if (!Regex("""^\d{4}-\d{2}-\d{2}$""").matches(date)) {
                    toast("날짜를 YYYY-MM-DD 형식으로 입력해 주세요.")
                    return@setPositiveButton
                }
                if (base <= 0 && promo <= 0) {
                    toast("금액을 1원 이상 입력해 주세요.")
                    return@setPositiveButton
                }

                if (existing == null) {
                    db.insertEarning(date, platform, count, base, promo, ded, memo, "manual")
                    toast("로컬 DB에 수익을 저장했습니다.")
                } else {
                    db.updateEarning(existing.id, date, platform, count, base, promo, ded, memo)
                    toast("수익 내역을 수정했습니다.")
                }
                triggerAutoBackup()
                refreshDashboard()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAddExpenseChooser() {
        val box = createDialogContainer("⛽ 주유 / 🔧 정비 등록", "등록할 지출 항목 버튼을 선택해 주세요.")
        var dlg: AlertDialog? = null
        box.addView(makeDialogButton("⛽ 주유 내역 등록", "#2563EB") {
            dlg?.dismiss()
            showFuelDialog()
        })
        box.addView(makeDialogButton("🔧 정비 이력 등록 (엔진오일 · 타이어 · 키로수)", "#4F46E5") {
            dlg?.dismiss()
            showMaintenanceDialog(null)
        })
        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun showMaintenanceActionDialog(item: MaintenanceRecord) {
        val box = createDialogContainer(
            "🔧 정비 관리 · ${item.serviceDate}",
            "[${item.category}] ${item.itemName} (${fmtWon(item.cost.toLong())}원)"
        )
        var dlg: AlertDialog? = null
        box.addView(makeDialogButton("✏️ 이 정비 이력 수정하기", "#2563EB") {
            dlg?.dismiss()
            showMaintenanceDialog(item)
        })
        box.addView(makeDialogButton("🗑️ 이 정비 이력 삭제하기", "#DC2626") {
            dlg?.dismiss()
            AlertDialog.Builder(this)
                .setTitle("정비 이력 삭제")
                .setMessage("이 정비 이력을 삭제하시겠습니까?")
                .setPositiveButton("삭제") { _, _ ->
                    db.deleteMaintenance(item.id)
                    triggerAutoBackup()
                    refreshDashboard()
                    toast("정비 이력을 삭제했습니다.")
                }
                .setNegativeButton("취소", null)
                .show()
        })
        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun showMaintenanceDialog(existing: MaintenanceRecord?) {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (8 * dp).toInt())
        }
        scroll.addView(layout)

        val categories = arrayOf(
            "엔진오일", "브레이크 패드", "타이어", "구동계/벨트/체인",
            "배터리/전기", "점화플러그/필터", "사고/외장 수리", "정기점검/소모품", "기타"
        )
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, categories)
            val idx = categories.indexOf(existing?.category ?: "엔진오일").coerceAtLeast(0)
            setSelection(idx)
        }
        layout.addView(spinner)

        val etDate = makeInput("정비 날짜 (YYYY-MM-DD)", existing?.serviceDate ?: selectedDay.toString(), InputType.TYPE_CLASS_TEXT)
        val etItem = makeInput("정비 항목 * (예: 합성유 10W40, 리어 타이어)", existing?.itemName ?: "", InputType.TYPE_CLASS_TEXT)
        val etOdo = makeInput("누적 주행거리 (km, 예: 18500)", existing?.odometer?.takeIf { it > 0 }?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etCost = makeInput("정비 비용 (원) *", existing?.cost?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etShop = makeInput("정비소 / 센터명 (선택)", existing?.shopName ?: "", InputType.TYPE_CLASS_TEXT)
        val etNextKm = makeInput("다음 교체 예정 (km, 비워두면 자동 추천)", existing?.nextDueKm?.takeIf { it > 0 }?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val etNextDate = makeInput("다음 점검 예정일 (YYYY-MM-DD, 선택)", existing?.nextDueDate ?: "", InputType.TYPE_CLASS_TEXT)
        val etMemo = makeInput("메모 (부품 브랜드 등, 선택)", existing?.memo ?: "", InputType.TYPE_CLASS_TEXT)

        listOf(etDate, etItem, etOdo, etCost, etShop, etNextKm, etNextDate, etMemo).forEach { layout.addView(it) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "🔧 정비 이력 등록 (로컬 DB)" else "🔧 정비 이력 수정")
            .setView(scroll)
            .setPositiveButton("저장") { _, _ ->
                val date = etDate.text.toString().trim()
                val category = spinner.selectedItem?.toString() ?: "엔진오일"
                val itemName = etItem.text.toString().trim()
                val odo = etOdo.text.toString().trim().toIntOrNull() ?: 0
                val cost = etCost.text.toString().trim().toIntOrNull() ?: -1
                val shop = etShop.text.toString().trim()
                var nextKm = etNextKm.text.toString().trim().toIntOrNull() ?: 0
                val nextDate = etNextDate.text.toString().trim()
                val memo = etMemo.text.toString().trim()

                if (!Regex("""^\d{4}-\d{2}-\d{2}$""").matches(date)) {
                    toast("정비 날짜를 YYYY-MM-DD 형식으로 입력해 주세요.")
                    return@setPositiveButton
                }
                if (itemName.isBlank()) {
                    toast("정비 항목을 입력해 주세요.")
                    return@setPositiveButton
                }
                if (cost < 0) {
                    toast("정비 비용을 숫자로 입력해 주세요.")
                    return@setPositiveButton
                }
                if (nextDate.isNotBlank() && !Regex("""^\d{4}-\d{2}-\d{2}$""").matches(nextDate)) {
                    toast("다음 점검 예정일을 YYYY-MM-DD 형식으로 입력해 주세요.")
                    return@setPositiveButton
                }
                // 신규 등록 시 주행거리가 있고 다음 예정 km를 비워뒀으면 분류별 권장 주기 자동 추천
                if (existing == null && odo > 0 && nextKm == 0) {
                    val delta = when (category) {
                        "엔진오일" -> 1500
                        "브레이크 패드" -> 5000
                        "구동계/벨트/체인" -> 10000
                        "타이어" -> 12000
                        "점화플러그/필터" -> 6000
                        else -> 0
                    }
                    if (delta > 0) nextKm = odo + delta
                }

                if (existing == null) {
                    db.insertMaintenance(date, odo, category, itemName, cost, shop, nextKm, nextDate, memo)
                    db.addLog("정비", "ok", "[$category] $itemName (${fmtWon(cost.toLong())}원)")
                    toast("🔧 정비 이력을 저장했습니다.")
                } else {
                    db.updateMaintenance(existing.id, date, odo, category, itemName, cost, shop, nextKm, nextDate, memo)
                    toast("정비 이력을 수정했습니다.")
                }
                triggerAutoBackup()
                selectTab(ListTab.MAINTENANCE)
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showFuelDialog() {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }

        val etDate = makeInput("주유일 (YYYY-MM-DD)", selectedDay.toString(), InputType.TYPE_CLASS_TEXT)
        val etStation = makeInput("주유소명 (예: GS칼텍스)", "", InputType.TYPE_CLASS_TEXT)
        val etAmount = makeInput("주유 금액 (원)", "", InputType.TYPE_CLASS_NUMBER)
        val etMemo = makeInput("메모 (선택)", "", InputType.TYPE_CLASS_TEXT)
        listOf(etDate, etStation, etAmount, etMemo).forEach { layout.addView(it) }

        AlertDialog.Builder(this)
            .setTitle("주유 내역 등록 (로컬 DB)")
            .setView(layout)
            .setPositiveButton("저장") { _, _ ->
                val date = etDate.text.toString().trim()
                val station = etStation.text.toString().trim().ifBlank { "주유소" }
                val amount = etAmount.text.toString().trim().toIntOrNull() ?: 0
                val memo = etMemo.text.toString().trim()

                if (!Regex("""^\d{4}-\d{2}-\d{2}$""").matches(date)) {
                    toast("날짜를 YYYY-MM-DD 형식으로 입력해 주세요.")
                    return@setPositiveButton
                }
                if (amount <= 0) {
                    toast("주유 금액을 입력해 주세요.")
                    return@setPositiveButton
                }
                db.insertFuel(date, station, amount, memo, "manual")
                triggerAutoBackup()
                refreshDashboard()
                toast("로컬 DB에 주유 내역을 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    // ══════════════════════════════════════════════════
    // 버튼형 로컬 백업 / 복원 허브
    // ══════════════════════════════════════════════════
    private fun showBackupHubDialog() {
        val (eCount, fCount) = db.countAll()
        val mCount = db.countMaintenance()
        val lastAuto = store.getLastAutoBackupText()
        val snapshots = BackupManager.listAutoSnapshots(this)

        val box = createDialogContainer(
            "💾 로컬 데이터 백업 / 복원",
            "현재 DB: 수익 ${eCount}건 · 주유 ${fCount}건 · 정비 ${mCount}건\n최근 자동 스냅샷: $lastAuto (${snapshots.size}개 보관)"
        )
        var dlg: AlertDialog? = null

        box.addView(makeDialogButton("💾 JSON 백업 파일로 내보내기 (폰 교체용)", "#7C3AED") {
            dlg?.dismiss()
            createJsonBackupLauncher.launch(BackupManager.suggestJsonFileName())
        })
        box.addView(makeDialogButton("📥 JSON 백업 파일에서 복원하기", "#0D9488") {
            dlg?.dismiss()
            openJsonRestoreLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        })
        box.addView(makeDialogButton("📊 엑셀(CSV) 파일로 내보내기", "#2563EB") {
            dlg?.dismiss()
            createCsvExportLauncher.launch(BackupManager.suggestCsvFileName())
        })
        box.addView(makeDialogButton("🕒 최근 7일 자동 백업에서 복원 (${snapshots.size}개)", "#0284C7") {
            dlg?.dismiss()
            showAutoSnapshotRestoreDialog()
        })
        box.addView(makeDialogButton("🔄 지금 즉시 로컬 스냅샷 저장", "#475569") {
            bgExecutor.execute {
                val ok = BackupManager.writeAutoSnapshot(applicationContext, store.getUsername())
                runOnUiThread {
                    toast(if (ok) "로컬 자동 스냅샷을 저장했습니다." else "자동 스냅샷 저장 실패")
                    dlg?.dismiss()
                }
            }
        })

        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun exportJsonToUri(uri: Uri) {
        bgExecutor.execute {
            val result = runCatching {
                val json = BackupManager.buildBackupJson(applicationContext, store.getUsername())
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: error("파일 쓰기 스트림을 열 수 없습니다.")
                db.addLog("백업", "ok", "JSON 백업 파일 내보내기 완료")
            }
            runOnUiThread {
                if (result.isSuccess) {
                    toast("✅ JSON 백업 파일 저장 완료!")
                    refreshDashboard()
                } else {
                    toast("❌ 백업 저장 실패: ${result.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private fun exportCsvToUri(uri: Uri) {
        bgExecutor.execute {
            val result = runCatching {
                val csv = BackupManager.buildCsvExport(applicationContext)
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(csv.toByteArray(Charsets.UTF_8))
                } ?: error("파일 쓰기 스트림을 열 수 없습니다.")
                db.addLog("백업", "ok", "엑셀(CSV) 내보내기 완료")
            }
            runOnUiThread {
                if (result.isSuccess) {
                    toast("✅ 엑셀(CSV) 파일 저장 완료!")
                    refreshDashboard()
                } else {
                    toast("❌ CSV 저장 실패: ${result.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private fun exportActivityLogsCsvToUri(uri: Uri) {
        val (startDate, endDate, _) = getPeriodRange()
        val cat = selectedLogCategory
        bgExecutor.execute {
            val result = runCatching {
                val csv = BackupManager.buildActivityLogsCsvExport(applicationContext, startDate, endDate, cat)
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(csv.toByteArray(Charsets.UTF_8))
                } ?: error("파일 쓰기 스트림을 열 수 없습니다.")
            }
            runOnUiThread {
                if (result.isSuccess) {
                    toast("✅ 활동로그 분석용 CSV 저장 완료!")
                } else {
                    toast("❌ 활동로그 CSV 저장 실패: ${result.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private fun showAddActivityMemoDialog() {
        val input = makeInput("분석용 메모 (예: 저녁 피크 운정역 회전 빠름)", "", InputType.TYPE_CLASS_TEXT)
        AlertDialog.Builder(this)
            .setTitle("📝 활동 로그 메모 추가")
            .setView(input)
            .setPositiveButton("저장") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    db.addLog("메모", "ok", text)
                    toast("메모 로그를 저장했습니다.")
                    val (s, e, _) = getPeriodRange()
                    renderList(s, e)
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun formatDurHMS(sec: Long): String {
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

    private fun importJsonFromUri(uri: Uri) {
        bgExecutor.execute {
            val rawResult = runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("파일을 읽을 수 없습니다.")
            }
            if (rawResult.isFailure) {
                runOnUiThread { toast("❌ 파일 읽기 실패: ${rawResult.exceptionOrNull()?.message}") }
                return@execute
            }
            val parsed = BackupManager.parseAndVerifyBackupJson(rawResult.getOrThrow())
            runOnUiThread {
                if (parsed.isFailure) {
                    AlertDialog.Builder(this)
                        .setTitle("복원 불가")
                        .setMessage(parsed.exceptionOrNull()?.message ?: "백업 파일 검증 실패")
                        .setPositiveButton("확인", null)
                        .show()
                } else {
                    confirmRestoreDialog(parsed.getOrThrow())
                }
            }
        }
    }

    private fun showAutoSnapshotRestoreDialog() {
        val snapshots = BackupManager.listAutoSnapshots(this)
        if (snapshots.isEmpty()) {
            toast("보관된 자동 백업 스냅샷이 아직 없습니다.")
            return
        }
        val box = createDialogContainer("🕒 최근 7일 자동 백업", "복원할 날짜 스냅샷 버튼을 눌러 주세요.")
        var dlg: AlertDialog? = null
        for (snap in snapshots) {
            box.addView(makeDialogButton("📦 ${snap.displayName}", "#1D4ED8") {
                dlg?.dismiss()
                bgExecutor.execute {
                    val parsed = runCatching { snap.file.readText(Charsets.UTF_8) }
                        .mapCatching { BackupManager.parseAndVerifyBackupJson(it).getOrThrow() }
                    runOnUiThread {
                        if (parsed.isFailure) {
                            toast("❌ 스냅샷 오류: ${parsed.exceptionOrNull()?.message}")
                        } else {
                            confirmRestoreDialog(parsed.getOrThrow())
                        }
                    }
                }
            })
        }
        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun confirmRestoreDialog(backup: ParsedBackup) {
        val msg = buildString {
            append("백업 일시: ${backup.exportedAt}\n")
            append("계정: ${backup.account}\n")
            append("포함 내역: 수익 ${backup.earnings.size}건 · 주유 ${backup.fuels.size}건 · 정비 ${backup.maintenances.size}건\n\n")
            append("• 병합 복원: 현재 데이터 유지 + 없는 기록만 추가\n")
            append("• 전체 덮어쓰기: 현재 로컬 DB를 백업 상태로 교체")
        }
        AlertDialog.Builder(this)
            .setTitle("✅ 백업 무결성 검증 통과")
            .setMessage(msg)
            .setPositiveButton("병합 복원") { _, _ -> executeRestore(backup, replaceAll = false) }
            .setNeutralButton("전체 덮어쓰기") { _, _ -> executeRestore(backup, replaceAll = true) }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun executeRestore(backup: ParsedBackup, replaceAll: Boolean) {
        bgExecutor.execute {
            val (addedE, addedF, addedM) = db.restoreSnapshot(backup.earnings, backup.fuels, replaceAll, backup.maintenances)
            val modeText = if (replaceAll) "전체 덮어쓰기" else "병합"
            db.addLog("복원", "ok", "$modeText 복원 완료 (수익 ${addedE}건 · 주유 ${addedF}건 · 정비 ${addedM}건)")
            BackupManager.writeAutoSnapshot(applicationContext, store.getUsername())
            runOnUiThread {
                refreshDashboard()
                toast("✅ $modeText 복원 완료! (수익 ${addedE}건 · 주유 ${addedF}건 · 정비 ${addedM}건)")
            }
        }
    }

    // ══════════════════════════════════════════════════
    // 버튼형 로컬 자동수집 설정 모달
    // ══════════════════════════════════════════════════
    private fun showAutoCollectionDialog() {
        val accOk = isAccessibilityEnabled()
        val notiOk = isNotificationListenerEnabled()
        val isCar = store.getVehicleType() == "car"
        val diagOn = LocalAccessibilityService.isDiagModeEnabled(this)

        val box = createDialogContainer(
            "⚙️ 로컬 자동수집 설정",
            "배달 화면·주유 알림·미션보상금(달성 알림+미션화면)을 로컬 DB에 자동 기록합니다."
        )
        var dlg: AlertDialog? = null

        box.addView(
            makeDialogButton(
                "📱 배달 화면 자동수집 권한 · ${if (accOk) "✅ 켜짐 (설정)" else "❌ 꺼짐 (켜러 가기)"}",
                if (accOk) "#059669" else "#DC2626"
            ) {
                dlg?.dismiss()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )

        box.addView(
            makeDialogButton(
                "🔔 주유 알림 자동수집 권한 · ${if (notiOk) "✅ 켜짐 (설정)" else "❌ 꺼짐 (켜러 가기)"}",
                if (notiOk) "#059669" else "#DC2626"
            ) {
                dlg?.dismiss()
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        )

        box.addView(
            makeDialogButton(
                if (isCar) "🚗 주유 모드: 자동차 (전액) → 오토바이로 전환" else "🛵 주유 모드: 오토바이 (2만원 미만) → 자동차로 전환",
                "#2563EB"
            ) {
                val next = if (isCar) "motorcycle" else "car"
                store.setVehicleType(next)
                toast(if (next == "car") "자동차 모드(주유 전액 기록)로 변경했습니다." else "오토바이 모드(2만원 미만 기록)로 변경했습니다.")
                dlg?.dismiss()
                showAutoCollectionDialog()
            }
        )

        box.addView(
            makeDialogButton(
                "🧪 화면 진단 로그 모드: ${if (diagOn) "ON → 끄기" else "OFF → 켜기"}",
                if (diagOn) "#D97706" else "#475569"
            ) {
                val next = !diagOn
                LocalAccessibilityService.setDiagModeEnabled(this, next)
                toast("화면 진단 덤프 모드: ${if (next) "ON" else "OFF"}")
                dlg?.dismiss()
                showAutoCollectionDialog()
            }
        )

        box.addView(
            makeDialogButton("📄 화면 자동수집 진단 덤프 보기", "#7C3AED") {
                dlg?.dismiss()
                val dumps = LocalAccessibilityService.readDumps(this).ifBlank { "기록된 덤프가 없습니다." }
                AlertDialog.Builder(this)
                    .setTitle("화면 자동수집 덤프")
                    .setMessage(dumps.take(3500))
                    .setPositiveButton("닫기", null)
                    .setNegativeButton("복사") { _, _ ->
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("ledger_screen_dump", dumps))
                        toast("덤프 내용을 클립보드에 복사했습니다.")
                    }
                    .setNeutralButton("비우기") { _, _ ->
                        LocalAccessibilityService.clearDumps(this)
                        toast("덤프를 비웠습니다.")
                    }
                    .show()
            }
        )

        val (curVer, _) = AppUpdater.currentVersion(this)
        val readyUpd = AppUpdater.getReadyUpdate(this)
        box.addView(
            makeDialogButton(
                if (readyUpd != null) "⚡ 새 버전 v${readyUpd.version} 바로 업데이트 (현재 v$curVer)"
                else "🔄 앱 업데이트 확인 · 다운로드 (현재 v$curVer)",
                "#059669"
            ) {
                dlg?.dismiss()
                if (readyUpd != null) triggerInstallReadyUpdate()
                else checkForAppUpdateAsync(force = true, userInitiated = true)
            }
        )

        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun createDialogContainer(title: String, subtitle: String): LinearLayout {
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(pad, pad, pad, (8 * dp).toInt())

            addView(TextView(context).apply {
                text = title
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12.5f
                setPadding(0, (6 * dp).toInt(), 0, (14 * dp).toInt())
            })
        }
    }

    private fun makeDialogButton(label: String, bgColorHex: String, onClick: () -> Unit): MaterialButton {
        val dp = resources.displayMetrics.density
        return MaterialButton(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            backgroundTintList = ColorStateList.valueOf(Color.parseColor(bgColorHex))
            cornerRadius = (12 * dp).toInt()
            val hp = (14 * dp).toInt()
            val vp = (11 * dp).toInt()
            setPadding(hp, vp, hp, vp)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (9 * dp).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, LocalAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    }

    private fun triggerAutoBackup() {
        val user = store.getUsername()
        bgExecutor.execute {
            BackupManager.writeAutoSnapshot(applicationContext, user)
        }
    }

    private fun makeInput(hintText: String, initialValue: String, inputTypeFlag: Int): EditText {
        val dp = resources.displayMetrics.density
        return EditText(this).apply {
            hint = hintText
            setText(initialValue)
            inputType = inputTypeFlag
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * dp).toInt()
            }
        }
    }

    private fun formatDayWithDow(d: LocalDate): String {
        val dow = when (d.dayOfWeek) {
            DayOfWeek.MONDAY -> "월"
            DayOfWeek.TUESDAY -> "화"
            DayOfWeek.WEDNESDAY -> "수"
            DayOfWeek.THURSDAY -> "목"
            DayOfWeek.FRIDAY -> "금"
            DayOfWeek.SATURDAY -> "토"
            DayOfWeek.SUNDAY -> "일"
        }
        return "${d.monthValue}/${d.dayOfMonth} ($dow)"
    }

    private fun compactWon(amount: Long): String = when {
        amount >= 10_000L || amount <= -10_000L -> String.format(Locale.KOREA, "%.1f만", amount / 10_000.0)
        else -> fmtWon(amount)
    }

    private fun fmtWon(n: Long): String = String.format(Locale.KOREA, "%,d", n)

    private fun formatDurHM(sec: Long): String {
        val m = (sec.coerceAtLeast(0L) + 30L) / 60L
        val h = m / 60L
        val rm = m % 60L
        return when {
            h > 0L && rm == 0L -> "${h}시간"
            h > 0L -> "${h}시간 ${rm}분"
            else -> "${rm}분"
        }
    }

    // ══════════════════════════════════════════════════
    // 드림라이더 스타일 Pro 기능 (운행타이머 · 미니HUD · 세금 · 후면단속 · 경로타임라인)
    // ══════════════════════════════════════════════════
    private fun toggleRideTracking() {
        if (RideStateBus.isRunning) {
            val stopIntent = Intent(this, RideTrackerService::class.java).apply {
                action = RideTrackerService.ACTION_STOP
            }
            startService(stopIntent)
            toast("운행을 종료하고 기록을 저장했습니다.")
            uiHandler.postDelayed({ refreshDashboard() }, 600L)
            return
        }

        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            requestLocationPermLauncher.launch(perms.toTypedArray())
            return
        }
        startRideTrackerNow()
    }

    private fun startRideTrackerNow() {
        val i = Intent(this, RideTrackerService::class.java).apply {
            action = RideTrackerService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i)
        } else {
            startService(i)
        }
        toast("운행을 시작합니다! GPS 주행거리·시급·후면단속 안내 활성화")
        updateRideControlBanner()
    }

    private fun sendRidePhaseIntent(phase: RidePhase) {
        val prevPhase = RideStateBus.snapshot().phase
        val i = Intent(this, RideTrackerService::class.java).apply {
            action = RideTrackerService.ACTION_SET_PHASE
            putExtra(RideTrackerService.EXTRA_PHASE, phase.name)
        }
        startService(i)
        val extra = when {
            phase == RidePhase.PAUSED && QuickOverlayService.isEnabled(this) && QuickOverlayService.isHideOnPause(this) ->
                " (오버레이 숨김)"
            prevPhase == RidePhase.PAUSED && phase != RidePhase.PAUSED && QuickOverlayService.isEnabled(this) && QuickOverlayService.isHideOnPause(this) ->
                " (오버레이 복귀)"
            else -> ""
        }
        toast("상태 변경: ${phase.label}$extra")
        updateRideControlBanner()
    }

    private fun toggleFloatingHud() {
        QuickOverlayService.clearHudPausedFlag()
        if (FloatingHudService.isShowing) {
            startService(Intent(this, FloatingHudService::class.java).apply {
                action = FloatingHudService.ACTION_HIDE
            })
            toast("미니 HUD 오버레이를 껐습니다.")
            updateRideControlBanner()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("다른 앱 위에 표시 권한 필요")
                .setMessage("배민·쿠팡 앱 위에 미니 수익·시급 HUD를 띄우려면 '다른 앱 위에 표시' 권한을 허용해 주세요.")
                .setPositiveButton("권한 설정 열기") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
                .setNegativeButton("취소", null)
                .show()
            return
        }
        startService(Intent(this, FloatingHudService::class.java).apply {
            action = FloatingHudService.ACTION_SHOW
        })
        toast("미니 HUD 오버레이를 켰습니다. 드래그로 위치를 옮길 수 있습니다.")
        updateRideControlBanner()
    }

    private fun handleQuickCameraClick() {
        if (RideTrackerService.isReportingCamera30s) {
            startService(Intent(this, RideTrackerService::class.java).apply {
                action = RideTrackerService.ACTION_CANCEL_CAMERA_REPORT
            })
            updateRideControlBanner()
            return
        }
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            pendingCameraReportAfterPerm = true
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            requestLocationPermLauncher.launch(perms.toTypedArray())
            return
        }
        startCameraReportWith30sGps()
    }

    private fun startCameraReportWith30sGps() {
        val i = Intent(this, RideTrackerService::class.java).apply {
            action = RideTrackerService.ACTION_REPORT_CAMERA
        }
        if (!RideStateBus.isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i)
        } else {
            startService(i)
        }
        updateRideControlBanner()
    }

    private fun showCameraReportQuickMenu() {
        val latest = db.getLatestUserRearCamera()
        val items = mutableListOf<String>()
        if (latest != null) items.add("↩️ 방금 제보 취소 (${latest.roadName.take(18)})")
        items.add("📋 등록된 후면단속 지점 보기 (${db.countRearCameras()}개)")
        AlertDialog.Builder(this)
            .setTitle("📷 단속제보 빠른 관리")
            .setItems(items.toTypedArray()) { _, which ->
                if (latest != null && which == 0) {
                    deleteCameraBothLocalAndServer(latest) {
                        toast("방금 제보한 단속 지점을 취소했습니다.")
                        refreshDashboard()
                    }
                } else {
                    showCameraListDialog()
                }
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun updateRideControlBanner() {
        val snap = RideStateBus.snapshot()
        btnHudToggle.backgroundTintList = ColorStateList.valueOf(
            Color.parseColor(if (FloatingHudService.isShowing) "#0D9488" else "#1E40AF")
        )
        btnHudToggle.text = if (FloatingHudService.isShowing) "🪟 HUD 켜짐" else "🪟 미니HUD"

        if (RideTrackerService.isReportingCamera30s) {
            val rem = RideTrackerService.reportCountdownSec.coerceIn(0, 30)
            btnQuickCamera.text = "📡 측정 ${rem}초"
            btnQuickCamera.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D97706"))
        } else {
            btnQuickCamera.text = "📷 단속제보"
            btnQuickCamera.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#BE123C"))
        }

        if (!snap.isRunning) {
            btnRideToggle.text = "▶ 운행 시작"
            btnRideToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            ridePhaseRow.visibility = View.GONE
            val camCnt = db.countRearCameras()
            tvRideLiveStatus.text = "대기 중 · 후면단속 DB ${camCnt}개 · 운행 시작 시 GPS·시급·음성경고 자동 실행"
            tvRideLiveStatus.setTextColor(Color.parseColor("#94A3B8"))
            return
        }

        btnRideToggle.text = "■ 운행 종료"
        btnRideToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
        ridePhaseRow.visibility = View.VISIBLE

        val activePhase = snap.phase
        fun stylePhaseBtn(btn: MaterialButton, target: RidePhase, label: String, activeHex: String) {
            val isOn = activePhase == target
            btn.text = if (isOn) "● $label" else label
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isOn) activeHex else "#1E293B"))
            btn.setTextColor(Color.parseColor(if (isOn) "#FFFFFF" else "#94A3B8"))
        }
        stylePhaseBtn(btnPhaseCall, RidePhase.WAIT_CALL, "콜대기", "#0284C7")
        stylePhaseBtn(btnPhaseCook, RidePhase.WAIT_COOK, "조리대기", "#D97706")
        stylePhaseBtn(btnPhaseDeliver, RidePhase.DELIVERING, "배달중", "#059669")
        stylePhaseBtn(btnPhasePause, RidePhase.PAUSED, "휴식", "#475569")

        val hh = snap.durationSec / 3600
        val mm = (snap.durationSec % 3600) / 60
        val ss = snap.durationSec % 60
        val clock = String.format(Locale.US, "%02d:%02d:%02d", hh, mm, ss)
        val pClock = String.format(Locale.US, "%02d:%02d", snap.phaseElapsedSec / 60, snap.phaseElapsedSec % 60)
        val dot = when (activePhase) {
            RidePhase.WAIT_CALL -> "🔵"
            RidePhase.WAIT_COOK -> "🟠"
            RidePhase.DELIVERING -> "🟢"
            RidePhase.PAUSED -> "⏸"
            RidePhase.IDLE -> "⚪"
        }
        val camWarn = if (snap.nearestCameraDistM in 1..400) {
            "\n⚠️ 전방 ${snap.nearestCameraDistM}m 후면단속 (${snap.nearestCameraLabel} · ${snap.nearestCameraSpeed}km/h)"
        } else ""
        tvRideLiveStatus.text =
            "$dot 현재 [${activePhase.label} $pClock] (${snap.lastSwitchSource}) · 총 $clock · ${String.format(Locale.US, "%.1f", snap.distanceKm)}km\n" +
                "누적: 콜대기 ${formatDurHM(snap.waitCallSec)} · 조리대기 ${formatDurHM(snap.waitCookSec)} · 배달중 ${formatDurHM(snap.deliveringSec)} · 완료 ${snap.completedOrders}건$camWarn"
        tvRideLiveStatus.setTextColor(Color.parseColor(if (camWarn.isNotEmpty()) "#FCA5A5" else "#E2E8F0"))
    }

    private fun showTaxSettingsDialog() {
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val cbEnable = CheckBox(this).apply {
            text = "총 순수익에 예상 세금·보험료 자동 차감"
            isChecked = store.isTaxEnabled()
            setTextColor(Color.parseColor("#F8FAFC"))
        }
        val etInc = makeInput("원천징수 사업소득세 (%)", store.getIncomeTaxRate().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etEmp = makeInput("고용보험 라이더 부담 (%)", store.getEmpInsRate().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etInd = makeInput("산재보험 라이더 부담 (%)", store.getIndInsRate().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        box.addView(cbEnable)
        box.addView(etInc)
        box.addView(etEmp)
        box.addView(etInd)

        AlertDialog.Builder(this)
            .setTitle("🧾 세금·보험 자동 차감 설정")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                store.setTaxEnabled(cbEnable.isChecked)
                store.setIncomeTaxRate(etInc.text.toString().toFloatOrNull() ?: 3.3f)
                store.setEmpInsRate(etEmp.text.toString().toFloatOrNull() ?: 0.8f)
                store.setIndInsRate(etInd.text.toString().toFloatOrNull() ?: 0.8f)
                refreshDashboard()
                toast("세금·보험 설정을 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showCameraHubDialog() {
        val count = db.countRearCameras()
        val alertOn = store.isCameraAlertEnabled()
        val radiusM = store.getCameraAlertRadiusM()
        val latestUserCam = db.getLatestUserRearCamera()
        val box = createDialogContainer(
            "📷 후면단속 DB · CSV · 음성 설정",
            "등록 ${count}개 · 음성 경고 ${if (alertOn) "전방 ${radiusM}m" else "꺼짐"}"
        )
        var dlg: AlertDialog? = null

        if (latestUserCam != null) {
            box.addView(makeDialogButton("↩️ 방금 제보 취소 (${latestUserCam.roadName.take(18)})", "#DC2626") {
                dlg?.dismiss()
                deleteCameraBothLocalAndServer(latestUserCam) {
                    toast("방금 제보한 단속 지점을 삭제했습니다.")
                    refreshDashboard()
                }
            })
        }

        box.addView(makeDialogButton("📋 등록 지점 보기 · 삭제 (${count}개)", "#334155") {
            dlg?.dismiss()
            showCameraListDialog()
        })

        box.addView(makeDialogButton("☁️ 지인 공유 서버 DB 동기화 (delivery.yhlee.cloud)", "#2563EB") {
            dlg?.dismiss()
            bgExecutor.execute {
                val res = CameraSyncClient.pullFromServer(store.getServerUrl(), store.getSessionCookie(), db)
                if (RideStateBus.isRunning) {
                    startService(Intent(this, RideTrackerService::class.java).apply {
                        action = RideTrackerService.ACTION_RELOAD_CAMERAS
                    })
                }
                runOnUiThread {
                    toast(res.message)
                    refreshDashboard()
                }
            }
        })

        box.addView(makeDialogButton("📂 공공데이터포털 무인단속 CSV 가져오기", "#0D9488") {
            dlg?.dismiss()
            openCameraCsvLauncher.launch(arrayOf("text/*", "application/octet-stream"))
        })

        box.addView(makeDialogButton("📍 좌표/도로명 직접 등록하기", "#7C3AED") {
            dlg?.dismiss()
            showManualCameraDialog()
        })

        box.addView(makeDialogButton(
            if (alertOn) "🔊 TTS 음성 경고: ON (${radiusM}m) → 끄기" else "🔇 TTS 음성 경고: OFF → 켜기",
            if (alertOn) "#D97706" else "#475569"
        ) {
            store.setCameraAlertEnabled(!alertOn)
            dlg?.dismiss()
            showCameraHubDialog()
        })

        box.addView(makeDialogButton("📏 경고 거리 변경 (현재 ${radiusM}m → 100/200/300/500m)", "#0284C7") {
            val next = when (radiusM) {
                100 -> 200
                200 -> 300
                300 -> 500
                else -> 100
            }
            store.setCameraAlertRadiusM(next)
            toast("후면단속 경고 거리: 전방 ${next}m")
            dlg?.dismiss()
            showCameraHubDialog()
        })

        val scrollWrap = android.widget.ScrollView(this).apply { addView(box) }
        dlg = AlertDialog.Builder(this)
            .setView(scrollWrap)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshSettingsSection() }
        dlg.show()
    }

    private fun showHudOpacityDialog() {
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()
        val curPct = store.getHudAlphaPct()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val tvVal = TextView(this).apply {
            text = "현재 HUD 불투명도: ${curPct}% (HUD 상단 ◐ 버튼으로도 즉시 순환 가능)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        fun applyPct(pct: Int) {
            val clamped = pct.coerceIn(25, 100)
            store.setHudAlphaPct(clamped)
            tvVal.text = "현재 HUD 불투명도: ${clamped}% (낮을수록 더 투명)"
            if (FloatingHudService.isShowing) {
                startService(Intent(this, FloatingHudService::class.java).apply {
                    action = FloatingHudService.ACTION_UPDATE_ALPHA
                })
            }
        }
        val seek = android.widget.SeekBar(this).apply {
            max = 75
            progress = (curPct - 25).coerceIn(0, 75)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) applyPct(progress + 25)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) = Unit
            })
        }
        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (14 * dp).toInt(), 0, 0)
        }
        for (p in listOf(30, 50, 75, 100)) {
            val b = android.widget.Button(this).apply {
                text = "${p}%"
                textSize = 12f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (4 * dp).toInt()
                }
                setOnClickListener {
                    seek.progress = (p - 25).coerceIn(0, 75)
                    applyPct(p)
                }
            }
            presetRow.addView(b)
        }
        box.addView(tvVal)
        box.addView(seek)
        box.addView(presetRow)

        AlertDialog.Builder(this)
            .setTitle("🪟 미니 HUD 투명도 조절")
            .setView(box)
            .setPositiveButton("완료", null)
            .setOnDismissListener { refreshSettingsSection() }
            .show()
    }

    private fun showPopupSettingsDialog() {
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()
        val curSec = DeliveryEventPopup.getDurationSec(this)
        val curKeepOpen = DeliveryEventPopup.isKeepOpen(this)
        val curAlpha = DeliveryEventPopup.getAlphaPct(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val tvDur = TextView(this).apply {
            setTextColor(Color.parseColor("#FDE68A"))
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, (6 * dp).toInt(), 0, (8 * dp).toInt())
        }
        val seekDur = android.widget.SeekBar(this).apply {
            max = DeliveryEventPopup.MAX_DURATION_SEC - DeliveryEventPopup.MIN_DURATION_SEC
            progress = (curSec - DeliveryEventPopup.MIN_DURATION_SEC).coerceIn(0, max)
        }
        val presetButtons = ArrayList<Pair<Int, android.widget.Button>>() // sec (0 = keepOpen)
        lateinit var swKeepOpen: android.widget.Switch

        fun refreshDurationUi() {
            val keep = DeliveryEventPopup.isKeepOpen(this)
            val sec = DeliveryEventPopup.getDurationSec(this)
            tvDur.text = if (keep) {
                "표시 시간: 계속 표시 ('확인' 누를 때까지 유지)"
            } else {
                "표시 시간: ${sec}초 (2초 ~ 10초 · '확인' 누르면 즉시 닫힘)"
            }
            seekDur.alpha = if (keep) 0.45f else 1.0f
            for ((v, btn) in presetButtons) {
                val active = if (v == 0) keep else (!keep && sec == v)
                btn.backgroundTintList = ColorStateList.valueOf(
                    Color.parseColor(if (active) "#0D9488" else "#334155")
                )
            }
        }

        fun applyDuration(sec: Int) {
            val clamped = sec.coerceIn(DeliveryEventPopup.MIN_DURATION_SEC, DeliveryEventPopup.MAX_DURATION_SEC)
            DeliveryEventPopup.setKeepOpen(this, false)
            DeliveryEventPopup.setDurationSec(this, clamped)
            if (swKeepOpen.isChecked) swKeepOpen.isChecked = false
            refreshDurationUi()
        }

        swKeepOpen = android.widget.Switch(this).apply {
            text = "📌 확인 누를 때까지 팝업 계속 표시"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            isChecked = curKeepOpen
            setOnCheckedChangeListener { _, isChecked ->
                DeliveryEventPopup.setKeepOpen(this@MainActivity, isChecked)
                refreshDurationUi()
            }
        }
        val tvKeepHint = TextView(this).apply {
            text = "켜면 픽업·배달완료·후면단속 팝업이 자동으로 사라지지 않고 '확인' 버튼을 누를 때까지 유지됩니다. (시간 설정 시에도 '확인'을 누르면 즉시 닫힙니다.)"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
        }

        seekDur.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) applyDuration(progress + DeliveryEventPopup.MIN_DURATION_SEC)
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) = Unit
        })

        val durPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10 * dp).toInt(), 0, (18 * dp).toInt())
        }
        for (s in listOf(3, 5, 7, 10, 0)) {
            val b = android.widget.Button(this).apply {
                text = if (s == 0) "계속" else "${s}초"
                textSize = 11.5f
                setTextColor(Color.WHITE)
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                minWidth = 0
                minimumWidth = 0
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (s == 0) 0 else (4 * dp).toInt()
                }
                setOnClickListener {
                    if (s == 0) {
                        DeliveryEventPopup.setKeepOpen(this@MainActivity, true)
                        if (!swKeepOpen.isChecked) swKeepOpen.isChecked = true
                        refreshDurationUi()
                    } else {
                        seekDur.progress = (s - DeliveryEventPopup.MIN_DURATION_SEC).coerceIn(0, seekDur.max)
                        applyDuration(s)
                    }
                }
            }
            presetButtons.add(s to b)
            durPresetRow.addView(b)
        }
        refreshDurationUi()

        val tvAlpha = TextView(this).apply {
            text = "팝업 불투명도: ${curAlpha}% (낮을수록 더 투명)"
            setTextColor(Color.parseColor("#7DD3FC"))
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
        fun applyAlpha(pct: Int) {
            val clamped = pct.coerceIn(DeliveryEventPopup.MIN_ALPHA_PCT, DeliveryEventPopup.MAX_ALPHA_PCT)
            DeliveryEventPopup.setAlphaPct(this, clamped)
            tvAlpha.text = "팝업 불투명도: ${clamped}% (낮을수록 더 투명)"
        }
        val seekAlpha = android.widget.SeekBar(this).apply {
            max = DeliveryEventPopup.MAX_ALPHA_PCT - DeliveryEventPopup.MIN_ALPHA_PCT
            progress = (curAlpha - DeliveryEventPopup.MIN_ALPHA_PCT).coerceIn(0, max)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) applyAlpha(progress + DeliveryEventPopup.MIN_ALPHA_PCT)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) = Unit
            })
        }
        val alphaPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10 * dp).toInt(), 0, (14 * dp).toInt())
        }
        for (p in listOf(40, 60, 80, 100)) {
            val b = android.widget.Button(this).apply {
                text = "${p}%"
                textSize = 12f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (4 * dp).toInt()
                }
                setOnClickListener {
                    seekAlpha.progress = (p - DeliveryEventPopup.MIN_ALPHA_PCT).coerceIn(0, seekAlpha.max)
                    applyAlpha(p)
                }
            }
            alphaPresetRow.addView(b)
        }

        val btnTest = android.widget.Button(this).apply {
            text = "👀 지금 설정으로 팝업 미리보기"
            textSize = 13f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            setOnClickListener {
                val ok = DeliveryEventPopup.showDeliveryComplete(
                    context = this@MainActivity,
                    platformLabel = "쿠팡",
                    feeWon = 4390,
                    completedOrders = 12,
                    storeName = "샘플 치킨점",
                    batchDistanceKm = 4.5,
                    batchOrders = 2,
                    legDistanceKm = 1.3,
                    legLabel = "배달→배달",
                    isBatchFinal = true,
                    legDurationSec = 230L,
                    batchDurationSec = 1070L,
                    orderCode = "2771KD",
                    orderDistanceKm = 2.9,
                    orderDurationSec = 550L,
                    cycleCompleted = true,
                    cycleSeq = 1,
                    cycleOrders = 2,
                    cycleDistanceKm = 5.4,
                    cycleDurationSec = 1270L,
                    cycleCookWaitSec = 290L,
                    cycleNextAnchored = true,
                    cycleFeeWon = 8190
                )
                if (!ok) {
                    toast("팝업 표시 실패 (${DeliveryEventPopup.lastShowDetail}) · '다른 앱 위에 표시' 권한을 확인해 주세요.")
                }
            }
        }

        val btnTestMismatch = android.widget.Button(this).apply {
            text = "🚨 금액차이 경고음(삐용삐용삐용) 테스트"
            textSize = 13f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
            setOnClickListener {
                val ok = DeliveryEventPopup.showDeliveryComplete(
                    context = this@MainActivity,
                    platformLabel = "쿠팡",
                    feeWon = 4390,
                    completedOrders = 12,
                    storeName = "샘플 치킨점",
                    batchDistanceKm = 4.5,
                    batchOrders = 2,
                    legDistanceKm = 1.3,
                    legLabel = "배달→배달",
                    isBatchFinal = true,
                    legDurationSec = 230L,
                    batchDurationSec = 1070L,
                    orderCode = "2771KD",
                    orderDistanceKm = 2.9,
                    orderDurationSec = 550L,
                    cycleCompleted = true,
                    cycleSeq = 1,
                    cycleOrders = 2,
                    cycleDistanceKm = 5.4,
                    cycleDurationSec = 1270L,
                    cycleCookWaitSec = 290L,
                    cycleNextAnchored = false,
                    cycleFeeWon = 8190,
                    cycleExpectedFeeWon = 8890,
                    playMismatchSiren = true
                )
                if (!ok) {
                    toast("팝업 표시 실패 (${DeliveryEventPopup.lastShowDetail}) · '다른 앱 위에 표시' 권한을 확인해 주세요.")
                }
            }
        }

        box.addView(swKeepOpen)
        box.addView(tvKeepHint)
        box.addView(tvDur)
        box.addView(seekDur)
        box.addView(durPresetRow)
        box.addView(tvAlpha)
        box.addView(seekAlpha)
        box.addView(alphaPresetRow)
        box.addView(btnTest)
        box.addView(btnTestMismatch)

        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("⏱ 팝업 시간·투명도 설정")
            .setView(scroll)
            .setPositiveButton("완료", null)
            .setOnDismissListener { refreshSettingsSection() }
            .show()
    }

    private fun showQuickOverlaySettingsDialog() {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val scroll = android.widget.ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(box)

        fun sectionTitle(text: String, colorHex: String = "#93C5FD", topDp: Int = 12): TextView =
            TextView(this).apply {
                this.text = text
                setTextColor(Color.parseColor(colorHex))
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, (topDp * dp).toInt(), 0, (6 * dp).toInt())
            }

        val tvHint = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
        }

        fun refreshHint() {
            val on = QuickOverlayService.isEnabled(this)
            val mode = QuickOverlayService.getDisplayMode(this)
            val snap = RideStateBus.snapshot()
            tvHint.text = when {
                !on -> "꺼짐 상태입니다. 켜면 쿠팡·배민 원탭 전환과 볼륨(+/-) 버튼을 화면 위에 띄웁니다."
                QuickOverlayService.isHideOnPause(this) && snap.isRunning && snap.phase == RidePhase.PAUSED ->
                    "⏸ 현재 '휴식' 상태라 퀵 오버레이가 자동 숨김 중입니다. 콜대기·배달중으로 전환하면 다시 표시됩니다."
                mode == QuickOverlayService.MODE_RIDE_ONLY && !snap.isRunning ->
                    "※ '운행 중 자동' 선택됨: 운행 시작 시 자동 표시됩니다. 지금 바로 보려면 '항상 표시'를 선택하세요."
                else ->
                    "현재 화면에 표시 중입니다. 버튼을 드래그해 원하는 위치에 놓으세요."
            }
        }

        val swMaster = android.widget.Switch(this).apply {
            text = "퀵 오버레이 사용 (켜기 / 끄기)"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            isChecked = QuickOverlayService.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { buttonView, isChecked ->
                if (isChecked && !Settings.canDrawOverlays(this@MainActivity)) {
                    buttonView.isChecked = false
                    toast("'다른 앱 위에 표시' 권한을 먼저 허용해 주세요.")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    return@setOnCheckedChangeListener
                }
                QuickOverlayService.setEnabled(this@MainActivity, isChecked)
                QuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        box.addView(swMaster)
        box.addView(tvHint)
        refreshHint()

        // 표시 시점 선택
        box.addView(sectionTitle("표시 시점", "#FDE68A", 6))
        val dispRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var btnRideOnly: android.widget.Button
        lateinit var btnAlways: android.widget.Button
        fun styleDispButtons() {
            val isAlways = QuickOverlayService.getDisplayMode(this) == QuickOverlayService.MODE_ALWAYS
            btnRideOnly.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (!isAlways) "#0284C7" else "#334155"))
            btnAlways.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isAlways) "#0284C7" else "#334155"))
        }
        btnRideOnly = android.widget.Button(this).apply {
            text = "🛵 운행 중 자동"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * dp).toInt() }
            setOnClickListener {
                QuickOverlayService.setDisplayMode(this@MainActivity, QuickOverlayService.MODE_RIDE_ONLY)
                styleDispButtons()
                QuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        btnAlways = android.widget.Button(this).apply {
            text = "📌 항상 표시"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                QuickOverlayService.setDisplayMode(this@MainActivity, QuickOverlayService.MODE_ALWAYS)
                styleDispButtons()
                QuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        styleDispButtons()
        dispRow.addView(btnRideOnly)
        dispRow.addView(btnAlways)
        box.addView(dispRow)

        val cbHideOnPause = android.widget.CheckBox(this).apply {
            text = "⏸ 휴식 시 퀵 오버레이 자동 숨김 (콜대기·배달 복귀 시 재표시)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            isChecked = QuickOverlayService.isHideOnPause(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setHideOnPause(this@MainActivity, checked)
                QuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        val cbHideHudOnPause = android.widget.CheckBox(this).apply {
            text = "⏸ 휴식 시 미니 HUD도 함께 숨김 (복귀 시 자동 재표시)"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            isChecked = QuickOverlayService.isHideHudOnPause(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setHideHudOnPause(this@MainActivity, checked)
                QuickOverlayService.syncState(this@MainActivity)
                updateRideControlBanner()
            }
        }
        box.addView(cbHideOnPause)
        box.addView(cbHideHudOnPause)

        // 배치 방식 선택
        box.addView(sectionTitle("배치 방식", "#7DD3FC"))
        val layRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var btnFree: android.widget.Button
        lateinit var btnDock: android.widget.Button
        fun styleLayButtons() {
            val isDock = QuickOverlayService.getLayoutMode(this) == QuickOverlayService.LAYOUT_DOCK
            btnFree.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (!isDock) "#7C3AED" else "#334155"))
            btnDock.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isDock) "#7C3AED" else "#334155"))
        }
        btnFree = android.widget.Button(this).apply {
            text = "✨ 자유 배치 (개별)"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * dp).toInt() }
            setOnClickListener {
                QuickOverlayService.setLayoutMode(this@MainActivity, QuickOverlayService.LAYOUT_FREE)
                styleLayButtons()
                QuickOverlayService.syncState(this@MainActivity)
            }
        }
        btnDock = android.widget.Button(this).apply {
            text = "📦 묶음 바 (일괄)"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                QuickOverlayService.setLayoutMode(this@MainActivity, QuickOverlayService.LAYOUT_DOCK)
                styleLayButtons()
                QuickOverlayService.syncState(this@MainActivity)
            }
        }
        styleLayButtons()
        layRow.addView(btnFree)
        layRow.addView(btnDock)
        box.addView(layRow)

        // 표시할 버튼 체크박스
        box.addView(sectionTitle("표시할 버튼 선택", "#A7F3D0"))
        val cbCoupang = android.widget.CheckBox(this).apply {
            text = "쿠팡이츠 배달파트너 원탭 전환"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = QuickOverlayService.isShowCoupang(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setShowCoupang(this@MainActivity, checked)
                QuickOverlayService.syncState(this@MainActivity)
            }
        }
        val cbBaemin = android.widget.CheckBox(this).apply {
            text = "배민커넥트 원탭 전환"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = QuickOverlayService.isShowBaemin(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setShowBaemin(this@MainActivity, checked)
                QuickOverlayService.syncState(this@MainActivity)
            }
        }
        val cbVolume = android.widget.CheckBox(this).apply {
            text = "볼륨 조절 (+ / − 버튼)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = QuickOverlayService.isShowVolume(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setShowVolume(this@MainActivity, checked)
                QuickOverlayService.syncState(this@MainActivity)
            }
        }
        val cbCamera = android.widget.CheckBox(this).apply {
            text = "📷 후면단속 카메라 제보 (탭: 제보 · 길게: 직전 취소)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = QuickOverlayService.isShowCamera(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setShowCamera(this@MainActivity, checked)
                QuickOverlayService.syncState(this@MainActivity)
            }
        }
        box.addView(cbCoupang)
        box.addView(cbBaemin)
        box.addView(cbCamera)
        box.addView(cbVolume)

        // 다른 앱 추가 / 관리 섹션
        val tvCustomTitle = sectionTitle("추가된 다른 앱 (0/${QuickOverlayService.MAX_CUSTOM_APPS}개)", "#C4B5FD")
        val customListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun refreshCustomAppRows() {
            customListBox.removeAllViews()
            val pkgs = QuickOverlayService.getCustomApps(this)
            tvCustomTitle.text = "추가된 다른 앱 (${pkgs.size}/${QuickOverlayService.MAX_CUSTOM_APPS}개)"
            if (pkgs.isEmpty()) {
                customListBox.addView(TextView(this).apply {
                    text = "티맵·카카오내비·네이버지도·계산기·전화 등 원하는 앱을 추가할 수 있습니다."
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 11.5f
                    setPadding(0, 0, 0, (8 * dp).toInt())
                })
            } else {
                for (pkg in pkgs) {
                    val appName = QuickOverlayService.getAppDisplayName(this, pkg)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        val hp = (10 * dp).toInt()
                        val vp = (7 * dp).toInt()
                        setPadding(hp, vp, hp, vp)
                        background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                            cornerRadius = 10f * dp
                            setColor(Color.parseColor("#152238"))
                            setStroke((1 * dp).toInt().coerceAtLeast(1), Color.parseColor("#3B4F73"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (6 * dp).toInt() }
                    }
                    val iconDrawable = runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
                    if (iconDrawable != null) {
                        val sz = (28 * dp).toInt()
                        row.addView(android.widget.ImageView(this).apply {
                            setImageDrawable(iconDrawable)
                            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (10 * dp).toInt() }
                        })
                    }
                    row.addView(TextView(this).apply {
                        text = appName
                        setTextColor(Color.parseColor("#F8FAFC"))
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    row.addView(android.widget.Button(this).apply {
                        text = "삭제"
                        textSize = 11.5f
                        setTextColor(Color.WHITE)
                        minWidth = 0
                        minimumWidth = 0
                        setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                        backgroundTintList = ColorStateList.valueOf(Color.parseColor("#B91C1C"))
                        setOnClickListener {
                            QuickOverlayService.removeCustomApp(this@MainActivity, pkg)
                            QuickOverlayService.syncState(this@MainActivity)
                            refreshCustomAppRows()
                            refreshHint()
                        }
                    })
                    customListBox.addView(row)
                }
            }
        }
        val btnAddCustomApps = android.widget.Button(this).apply {
            text = "➕ 다른 앱 추가 · 선택 (최대 ${QuickOverlayService.MAX_CUSTOM_APPS}개)"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0D9488"))
            setOnClickListener {
                showCustomAppPickerDialog {
                    refreshCustomAppRows()
                    refreshHint()
                }
            }
        }
        box.addView(tvCustomTitle)
        box.addView(customListBox)
        box.addView(btnAddCustomApps)
        refreshCustomAppRows()

        // 볼륨 대상 선택
        box.addView(sectionTitle("볼륨 조절 대상", "#93C5FD"))
        val volRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var btnMusic: android.widget.Button
        lateinit var btnRing: android.widget.Button
        lateinit var btnNotif: android.widget.Button
        fun styleVolButtons() {
            val st = QuickOverlayService.getVolumeStream(this)
            btnMusic.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (st == QuickOverlayService.STREAM_MUSIC) "#2563EB" else "#334155"))
            btnRing.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (st == QuickOverlayService.STREAM_RING) "#2563EB" else "#334155"))
            btnNotif.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (st == QuickOverlayService.STREAM_NOTIF) "#2563EB" else "#334155"))
        }
        btnMusic = android.widget.Button(this).apply {
            text = "미디어"
            textSize = 12f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
            setOnClickListener {
                QuickOverlayService.setVolumeStream(this@MainActivity, QuickOverlayService.STREAM_MUSIC)
                styleVolButtons()
            }
        }
        btnRing = android.widget.Button(this).apply {
            text = "벨소리"
            textSize = 12f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
            setOnClickListener {
                QuickOverlayService.setVolumeStream(this@MainActivity, QuickOverlayService.STREAM_RING)
                styleVolButtons()
            }
        }
        btnNotif = android.widget.Button(this).apply {
            text = "알림음"
            textSize = 12f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                QuickOverlayService.setVolumeStream(this@MainActivity, QuickOverlayService.STREAM_NOTIF)
                styleVolButtons()
            }
        }
        styleVolButtons()
        volRow.addView(btnMusic)
        volRow.addView(btnRing)
        volRow.addView(btnNotif)
        box.addView(volRow)

        // 크기 슬라이더
        val curSize = QuickOverlayService.getSizeDp(this)
        val tvSize = sectionTitle("버튼 크기: ${curSize}dp (40~68dp)", "#FDE68A")
        fun applySize(sz: Int) {
            val clamped = sz.coerceIn(QuickOverlayService.MIN_SIZE_DP, QuickOverlayService.MAX_SIZE_DP)
            QuickOverlayService.setSizeDp(this, clamped)
            tvSize.text = "버튼 크기: ${clamped}dp (40~68dp)"
            QuickOverlayService.syncState(this)
        }
        val seekSize = android.widget.SeekBar(this).apply {
            max = QuickOverlayService.MAX_SIZE_DP - QuickOverlayService.MIN_SIZE_DP
            progress = (curSize - QuickOverlayService.MIN_SIZE_DP).coerceIn(0, max)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val sz = progress + QuickOverlayService.MIN_SIZE_DP
                        tvSize.text = "버튼 크기: ${sz}dp (40~68dp)"
                    }
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    applySize((sb?.progress ?: 0) + QuickOverlayService.MIN_SIZE_DP)
                }
            })
        }
        val sizePresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * dp).toInt(), 0, 0)
        }
        for ((lbl, sz) in listOf("작게 44" to 44, "보통 52" to 52, "크게 62" to 62)) {
            val b = android.widget.Button(this).apply {
                text = lbl
                textSize = 11.5f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
                setOnClickListener {
                    seekSize.progress = (sz - QuickOverlayService.MIN_SIZE_DP).coerceIn(0, seekSize.max)
                    applySize(sz)
                }
            }
            sizePresetRow.addView(b)
        }
        box.addView(tvSize)
        box.addView(seekSize)
        box.addView(sizePresetRow)

        // 불투명도 슬라이더
        val curAlpha = QuickOverlayService.getAlphaPct(this)
        val tvAlpha = sectionTitle("불투명도: ${curAlpha}% (낮을수록 투명)", "#7DD3FC")
        fun applyAlpha(pct: Int) {
            val clamped = pct.coerceIn(QuickOverlayService.MIN_ALPHA_PCT, QuickOverlayService.MAX_ALPHA_PCT)
            QuickOverlayService.setAlphaPct(this, clamped)
            tvAlpha.text = "불투명도: ${clamped}% (낮을수록 투명)"
            QuickOverlayService.updateLiveAlpha(this)
        }
        val seekAlpha = android.widget.SeekBar(this).apply {
            max = QuickOverlayService.MAX_ALPHA_PCT - QuickOverlayService.MIN_ALPHA_PCT
            progress = (curAlpha - QuickOverlayService.MIN_ALPHA_PCT).coerceIn(0, max)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) applyAlpha(progress + QuickOverlayService.MIN_ALPHA_PCT)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) = Unit
            })
        }
        val alphaPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
        }
        for (p in listOf(30, 50, 75, 100)) {
            val b = android.widget.Button(this).apply {
                text = "${p}%"
                textSize = 11.5f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
                setOnClickListener {
                    seekAlpha.progress = (p - QuickOverlayService.MIN_ALPHA_PCT).coerceIn(0, seekAlpha.max)
                    applyAlpha(p)
                }
            }
            alphaPresetRow.addView(b)
        }
        box.addView(tvAlpha)
        box.addView(seekAlpha)
        box.addView(alphaPresetRow)

        // 위치 잠금 & 초기화
        val swLock = android.widget.Switch(this).apply {
            text = "🔒 위치 잠금 (주행 중 드래그 방지)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = QuickOverlayService.isLocked(this@MainActivity)
            setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
            setOnCheckedChangeListener { _, checked ->
                QuickOverlayService.setLocked(this@MainActivity, checked)
            }
        }
        val btnResetPos = android.widget.Button(this).apply {
            text = "↺ 버튼 위치 기본값으로 초기화"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#475569"))
            setOnClickListener {
                QuickOverlayService.resetPositions(this@MainActivity)
                QuickOverlayService.syncState(this@MainActivity)
                toast("퀵 오버레이 위치를 기본값으로 초기화했습니다.")
            }
        }
        box.addView(swLock)
        box.addView(btnResetPos)

        AlertDialog.Builder(this)
            .setTitle("🎛 퀵 오버레이 (쿠팡·배민·볼륨)")
            .setView(scroll)
            .setPositiveButton("완료", null)
            .setOnDismissListener { refreshSettingsSection() }
            .show()
    }

    private fun showCustomAppPickerDialog(onSaved: () -> Unit) {
        val dp = resources.displayMetrics.density
        val pad = (14 * dp).toInt()
        val selected = LinkedHashSet(QuickOverlayService.getCustomApps(this))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(pad, pad, pad, (8 * dp).toInt())
        }
        val tvCount = TextView(this).apply {
            text = "선택됨: ${selected.size} / ${QuickOverlayService.MAX_CUSTOM_APPS}개 (불러오는 중...)"
            setTextColor(Color.parseColor("#7DD3FC"))
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
        val etSearch = EditText(this).apply {
            hint = "🔍 앱 이름 검색 (예: 티맵, 내비, 지도, 계산기)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13.5f
            isSingleLine = true
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 10f * dp
                setColor(Color.parseColor("#152238"))
                setStroke((1 * dp).toInt().coerceAtLeast(1), Color.parseColor("#3B4F73"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        val scroll = android.widget.ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (380 * dp).toInt()
            )
        }
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(listBox)
        root.addView(tvCount)
        root.addView(etSearch)
        root.addView(scroll)

        class AppItem(
            val pkg: String,
            val label: String,
            val icon: android.graphics.drawable.Drawable?,
            val recommended: Boolean
        )

        var allApps: List<AppItem> = emptyList()
        val recommendedTokens = listOf(
            "tmap", "kimgisa", "nmap", "daum.android.map", "kakao.taxi", "baedalpan",
            "dreamrider", "calculator", "dialer", "telecom", "messaging", "youtube.music",
            "melon", "cloud.yhlee"
        )

        fun renderFiltered(query: String) {
            listBox.removeAllViews()
            tvCount.text = "선택됨: ${selected.size} / ${QuickOverlayService.MAX_CUSTOM_APPS}개"
            val q = query.trim().lowercase(Locale.ROOT)
            val filtered = if (q.isEmpty()) {
                allApps
            } else {
                allApps.filter {
                    it.label.lowercase(Locale.ROOT).contains(q) ||
                        it.pkg.lowercase(Locale.ROOT).contains(q)
                }
            }
            if (filtered.isEmpty()) {
                listBox.addView(TextView(this).apply {
                    text = if (allApps.isEmpty()) "설치된 앱 목록을 불러오는 중..." else "검색 결과가 없습니다."
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(0, (24 * dp).toInt(), 0, (24 * dp).toInt())
                })
                return
            }
            for (item in filtered) {
                val isCheckedNow = item.pkg in selected
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val hp = (10 * dp).toInt()
                    val vp = (8 * dp).toInt()
                    setPadding(hp, vp, hp, vp)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius = 10f * dp
                        setColor(Color.parseColor(if (isCheckedNow) "#1E2F52" else "#131F35"))
                        setStroke(
                            (1 * dp).toInt().coerceAtLeast(1),
                            Color.parseColor(if (isCheckedNow) "#6366F1" else "#2A3B5E")
                        )
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (6 * dp).toInt() }
                }
                val iconSz = (34 * dp).toInt()
                if (item.icon != null) {
                    row.addView(android.widget.ImageView(this).apply {
                        setImageDrawable(item.icon)
                        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(iconSz, iconSz).apply { marginEnd = (10 * dp).toInt() }
                    })
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(this).apply {
                    text = if (item.recommended) "${item.label}  ★" else item.label
                    setTextColor(Color.parseColor("#F8FAFC"))
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                })
                textCol.addView(TextView(this).apply {
                    text = item.pkg
                    setTextColor(Color.parseColor("#64748B"))
                    textSize = 10.5f
                    maxLines = 1
                })
                row.addView(textCol)
                val cb = android.widget.CheckBox(this).apply {
                    isChecked = isCheckedNow
                    isClickable = false
                    isFocusable = false
                }
                row.addView(cb)
                row.setOnClickListener {
                    if (item.pkg in selected) {
                        selected.remove(item.pkg)
                        cb.isChecked = false
                    } else {
                        if (selected.size >= QuickOverlayService.MAX_CUSTOM_APPS) {
                            toast("최대 ${QuickOverlayService.MAX_CUSTOM_APPS}개까지 추가할 수 있습니다.")
                            return@setOnClickListener
                        }
                        selected.add(item.pkg)
                        cb.isChecked = true
                    }
                    val onNow = item.pkg in selected
                    (row.background as? android.graphics.drawable.GradientDrawable)?.apply {
                        setColor(Color.parseColor(if (onNow) "#1E2F52" else "#131F35"))
                        setStroke(
                            (1 * dp).toInt().coerceAtLeast(1),
                            Color.parseColor(if (onNow) "#6366F1" else "#2A3B5E")
                        )
                    }
                    tvCount.text = "선택됨: ${selected.size} / ${QuickOverlayService.MAX_CUSTOM_APPS}개"
                }
                listBox.addView(row)
            }
        }

        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                renderFiltered(s?.toString().orEmpty())
            }
        })

        renderFiltered("")

        val dlg = AlertDialog.Builder(this)
            .setTitle("➕ 퀵 오버레이 앱 선택")
            .setView(root)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장 및 적용") { _, _ ->
                QuickOverlayService.setCustomApps(this, selected.toList())
                QuickOverlayService.syncState(this)
                refreshSettingsSection()
                onSaved()
            }
            .create()
        dlg.show()

        bgExecutor.execute {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = runCatching { packageManager.queryIntentActivities(mainIntent, 0) }.getOrDefault(emptyList())
            val seen = HashSet<String>()
            val items = ArrayList<AppItem>()
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == QuickOverlayService.PKG_COUPANG || pkg == QuickOverlayService.PKG_BAEMIN) continue
                if (!seen.add(pkg)) continue
                val lbl = runCatching { ri.loadLabel(packageManager).toString().trim() }.getOrNull().orEmpty()
                    .ifBlank { pkg.substringAfterLast('.') }
                val ico = runCatching { ri.loadIcon(packageManager) }.getOrNull()
                val lowPkg = pkg.lowercase(Locale.ROOT)
                val lowLbl = lbl.lowercase(Locale.ROOT)
                val rec = recommendedTokens.any { lowPkg.contains(it) } ||
                    lowLbl.contains("티맵") || lowLbl.contains("내비") || lowLbl.contains("지도") ||
                    lowLbl.contains("계산기") || lowLbl.contains("전화") || lowLbl.contains("배달")
                items.add(AppItem(pkg, lbl, ico, rec))
            }
            items.sortWith(
                compareByDescending<AppItem> { it.pkg in selected }
                    .thenByDescending { it.recommended }
                    .thenBy { it.label.lowercase(Locale.KOREA) }
            )
            runOnUiThread {
                if (dlg.isShowing) {
                    allApps = items
                    renderFiltered(etSearch.text?.toString().orEmpty())
                }
            }
        }
    }

    private fun deleteCameraBothLocalAndServer(cam: RearCameraRecord, onDone: () -> Unit) {
        bgExecutor.execute {
            db.deleteRearCamera(cam.id)
            if (store.isLoggedIn()) {
                CameraSyncClient.deleteNearOnServer(store.getServerUrl(), store.getSessionCookie(), cam.lat, cam.lng)
            }
            if (RideStateBus.isRunning) {
                startService(Intent(this, RideTrackerService::class.java).apply {
                    action = RideTrackerService.ACTION_RELOAD_CAMERAS
                })
            }
            runOnUiThread(onDone)
        }
    }

    private fun showCameraListDialog() {
        val removedDups = db.deduplicateRearCameras()
        if (removedDups > 0) {
            toast("중복 단속 지점 ${removedDups}건을 자동 정리했습니다.")
            refreshDashboard()
        }
        val all = db.listRearCameras(1500)
        if (all.isEmpty()) {
            toast("등록된 후면단속 지점이 없습니다.")
            return
        }
        val sorted = all.sortedWith(compareBy<RearCameraRecord>({ if (it.source == "user") 0 else 1 }, { -it.id }))
        val shown = sorted.take(80)
        val labels = shown.map { c ->
            val tag = if (c.source == "user") "[내 제보]" else "[공유]"
            "$tag ${c.roadName} (${c.speedLimit}km/h)"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("📋 등록 지점 (탭하여 삭제 · 총 ${all.size}개)")
            .setItems(labels) { _, idx ->
                val target = shown[idx]
                AlertDialog.Builder(this)
                    .setTitle("지점 삭제")
                    .setMessage("${target.roadName}\n(${String.format(Locale.US, "%.5f, %.5f", target.lat, target.lng)})\n\n폰과 공유 서버 DB에서 함께 삭제할까요?")
                    .setPositiveButton("삭제") { _, _ ->
                        deleteCameraBothLocalAndServer(target) {
                            toast("단속 지점을 삭제했습니다.")
                            refreshDashboard()
                            showCameraListDialog()
                        }
                    }
                    .setNegativeButton("취소", null)
                    .show()
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun showManualCameraDialog() {
        val snap = RideStateBus.snapshot()
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val etLat = makeInput("위도 (예: 37.5665)", snap.lastLat?.let { String.format(Locale.US, "%.6f", it) } ?: "", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etLng = makeInput("경도 (예: 126.9780)", snap.lastLng?.let { String.format(Locale.US, "%.6f", it) } ?: "", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etRoad = makeInput("도로명 / 교차로명", "", InputType.TYPE_CLASS_TEXT)
        val etSpeed = makeInput("제한속도 (km/h)", "50", InputType.TYPE_CLASS_NUMBER)
        val dirOptions = arrayOf(
            "북향 (0°)",
            "북동향 (45°)",
            "동향 (90°)",
            "남동향 (135°)",
            "남향 (180°)",
            "남서향 (225°)",
            "서향 (270°)",
            "북서향 (315°)",
            "양방향 (↔)"
        )
        val tvDirLabel = TextView(this).apply {
            text = "단속 방향 (반대편 오알림 방지)"
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 12f
            setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val spDir = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                dirOptions
            )
        }
        val cbShare = CheckBox(this).apply {
            text = "지인 공유 서버(delivery.yhlee.cloud)에도 함께 제보"
            isChecked = true
            setTextColor(Color.parseColor("#E2E8F0"))
        }
        box.addView(etLat)
        box.addView(etLng)
        box.addView(etRoad)
        box.addView(etSpeed)
        box.addView(tvDirLabel)
        box.addView(spDir)
        box.addView(cbShare)

        AlertDialog.Builder(this)
            .setTitle("📷 후면단속 지점 수동 등록")
            .setView(box)
            .setPositiveButton("등록") { _, _ ->
                val lat = etLat.text.toString().toDoubleOrNull()
                val lng = etLng.text.toString().toDoubleOrNull()
                val road = etRoad.text.toString().trim().ifBlank { "후면단속 지점" }
                val spd = etSpeed.text.toString().toIntOrNull() ?: 50
                val selectedDir = dirOptions.getOrElse(spDir.selectedItemPosition) { "" }
                if (lat == null || lng == null || lat !in 32.5..39.2 || lng !in 124.0..132.5) {
                    toast("대한민국 위도·경도 범위를 정확히 입력해 주세요.")
                    return@setPositiveButton
                }
                val id = db.insertRearCamera(lat, lng, road, selectedDir, spd, "user", "수동 등록")
                if (id > 0L) {
                    startService(Intent(this, RideTrackerService::class.java).apply {
                        action = RideTrackerService.ACTION_RELOAD_CAMERAS
                    })
                    if (cbShare.isChecked && store.isLoggedIn()) {
                        bgExecutor.execute {
                            CameraSyncClient.pushToServer(store.getServerUrl(), store.getSessionCookie(), lat, lng, road, selectedDir, spd, "수동 제보")
                        }
                    }
                    toast("후면단속 지점을 등록했습니다 ($selectedDir).")
                    refreshDashboard()
                } else {
                    toast("이미 50m 이내에 등록된 지점입니다.")
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun importCameraCsvFromUri(uri: Uri) {
        bgExecutor.execute {
            val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                runOnUiThread { toast("CSV 파일을 읽지 못했습니다.") }
                return@execute
            }
            val (added, skipped) = CameraSyncClient.importPublicCsv(bytes, db)
            startService(Intent(this, RideTrackerService::class.java).apply {
                action = RideTrackerService.ACTION_RELOAD_CAMERAS
            })
            runOnUiThread {
                toast("공공데이터 후면단속 ${added}건 등록 (중복/제외 ${skipped}건)")
                refreshDashboard()
            }
        }
    }

    private fun showRideTimelineDialog(
        session: RideSessionRecord,
        isMergedDay: Boolean = false,
        mergedCount: Int = 1
    ) {
        val dp = resources.displayMetrics.density
        val pad = (14 * dp).toInt()
        val daySum = db.getSummary(session.workDate, session.workDate)
        val dispOrders = if (daySum.totalDeliveries > 0) daySum.totalDeliveries else session.completedOrders
        val sameDayRides = if (!isMergedDay) db.listRideSessions(session.workDate, session.workDate, 50) else emptyList()
        var dialogRef: AlertDialog? = null

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(pad, pad, pad, pad)
        }

        // 상단 다크 요약 배너 (공유 카드 스타일)
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#131C31"))
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val mergeTag = if (isMergedDay && mergedCount > 1) " (${mergedCount}회 통합)" else ""
        heroCard.addView(TextView(this).apply {
            text = "${session.workDate}$mergeTag · ${session.startedAt} ~ ${session.endedAt} · ${formatDurHM(session.durationSec)}"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        val payPart = if (daySum.totalNet > 0L) " · ${String.format(Locale.KOREA, "%,d", daySum.totalNet)}원" else ""
        heroCard.addView(TextView(this).apply {
            text = "${dispOrders}건$payPart"
            setTextColor(Color.parseColor("#FACC15"))
            textSize = 18.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, (3 * dp).toInt(), 0, (2 * dp).toInt())
        })
        heroCard.addView(TextView(this).apply {
            text = "${String.format(Locale.US, "%.1f", session.distanceKm)}km · 콜대기 ${formatDurHM(session.waitCallSec)} · 조리대기 ${formatDurHM(session.waitCookSec)} · 배달 ${formatDurHM(session.deliveringSec)}"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            gravity = Gravity.CENTER
        })
        box.addView(heroCard)

        if (!isMergedDay && sameDayRides.size >= 2) {
            val btnMergeDay = makeDialogButton("🔗 ${session.workDate} 전체 ${sameDayRides.size}회 하나로 통합 보기 · 동영상", "#4F46E5") {
                dialogRef?.dismiss()
                val merged = RouteVideoExporter.mergeDailySessions(sameDayRides)
                showRideTimelineDialog(merged, isMergedDay = true, mergedCount = sameDayRides.size)
            }
            btnMergeDay.gravity = Gravity.CENTER
            btnMergeDay.textSize = 12f
            btnMergeDay.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
            box.addView(btnMergeDay)
        }

        val mapView = RideTimelineView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (340 * dp).toInt()
            ).apply { topMargin = (8 * dp).toInt() }
            setTileServer(store.getServerUrl(), store.getSessionCookie())
            setSession(session)
        }

        // 확대 / 축소 / 전체 맞춤 툴바
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (6 * dp).toInt(), 0, 0)
        }
        fun makeCtrl(lbl: String, onClick: () -> Unit): MaterialButton = MaterialButton(this).apply {
            text = lbl
            textSize = 11.5f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E293B"))
            cornerRadius = (8 * dp).toInt()
            minWidth = 0
            minimumWidth = 0
            setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (34 * dp).toInt()
            ).apply { leftMargin = (6 * dp).toInt() }
            setOnClickListener { onClick() }
        }
        val headerTop = "${session.workDate} · ${session.startedAt} ~ ${session.endedAt} · ${formatDurHM(session.durationSec)}"
        val countText = "${dispOrders}건"
        val payOnlyText = if (daySum.totalNet > 0L) "${String.format(Locale.KOREA, "%,d", daySum.totalNet)}원" else ""
        val metaLine = "${String.format(Locale.US, "%.1f", session.distanceKm)}km · 콜대기 ${formatDurHM(session.waitCallSec)} · 조리대기 ${formatDurHM(session.waitCookSec)} · 배달 ${formatDurHM(session.deliveringSec)}"

        ctrlRow.addView(makeCtrl("＋ 확대") { mapView.zoomIn() })
        ctrlRow.addView(makeCtrl("－ 축소") { mapView.zoomOut() })
        ctrlRow.addView(makeCtrl("🎯 전체") { mapView.fitToRoute() })

        val exportRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        }
        val tvExportStatus = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11.5f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, (5 * dp).toInt(), 0, 0)
        }

        val btnSaveImg = makeDialogButton("📸 이미지 (PNG)", "#059669") {}
        btnSaveImg.gravity = Gravity.CENTER
        btnSaveImg.textSize = 12.5f
        btnSaveImg.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = (5 * dp).toInt()
        }

        val btnSaveVid = makeDialogButton("🎬 동영상 (MP4)", "#7C3AED") {}
        btnSaveVid.gravity = Gravity.CENTER
        btnSaveVid.textSize = 12.5f
        btnSaveVid.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = (5 * dp).toInt()
        }

        btnSaveImg.setOnClickListener {
            btnSaveImg.isEnabled = false
            btnSaveVid.isEnabled = false
            tvExportStatus.visibility = View.VISIBLE
            tvExportStatus.text = "🖼️ 고화질 PNG(1080p) 이미지 생성 중..."
            val sUrl = store.getServerUrl()
            val sCookie = store.getSessionCookie()
            val selIdx = mapView.getCurrentSelectedMarkerIdx()
            bgExecutor.execute {
                val res = RouteVideoExporter.exportImageToGallery(
                    context = applicationContext,
                    session = session,
                    dayNetWon = daySum.totalNet,
                    dayDeliveries = daySum.totalDeliveries,
                    serverUrl = sUrl,
                    sessionCookie = sCookie,
                    selectedMarkerIdx = selIdx,
                    mergedCount = if (isMergedDay) mergedCount else 1
                ) { msg ->
                    runOnUiThread { tvExportStatus.text = msg }
                }
                runOnUiThread {
                    btnSaveImg.isEnabled = true
                    btnSaveVid.isEnabled = true
                    res.onSuccess { where ->
                        tvExportStatus.text = "✅ $where 저장 완료!"
                        toast("✅ $where 에 고화질 이미지를 저장했습니다!")
                    }.onFailure { err ->
                        tvExportStatus.text = "⚠️ ${err.message ?: "이미지 저장 실패"}"
                        toast(err.message ?: "이미지 저장에 실패했습니다.")
                    }
                }
            }
        }
        btnSaveVid.setOnClickListener {
            btnSaveImg.isEnabled = false
            btnSaveVid.isEnabled = false
            tvExportStatus.visibility = View.VISIBLE
            tvExportStatus.text = "🎬 동선 타임랩스 동영상 준비 중..."
            val sUrl = store.getServerUrl()
            val sCookie = store.getSessionCookie()
            bgExecutor.execute {
                val res = RouteVideoExporter.exportToGallery(
                    context = applicationContext,
                    session = session,
                    dayNetWon = daySum.totalNet,
                    dayDeliveries = daySum.totalDeliveries,
                    serverUrl = sUrl,
                    sessionCookie = sCookie,
                    mergedCount = if (isMergedDay) mergedCount else 1
                ) { msg ->
                    runOnUiThread { tvExportStatus.text = msg }
                }
                runOnUiThread {
                    btnSaveImg.isEnabled = true
                    btnSaveVid.isEnabled = true
                    res.onSuccess { where ->
                        tvExportStatus.text = "✅ $where 저장 완료!"
                        toast("✅ $where 에 동영상을 저장했습니다!")
                    }.onFailure { err ->
                        tvExportStatus.text = "⚠️ ${err.message ?: "동영상 생성 실패"}"
                        toast(err.message ?: "동영상 생성에 실패했습니다.")
                    }
                }
            }
        }

        exportRow.addView(btnSaveImg)
        exportRow.addView(btnSaveVid)

        box.addView(mapView)
        box.addView(ctrlRow)
        box.addView(exportRow)
        box.addView(tvExportStatus)
        box.addView(TextView(this).apply {
            text = "🟨 노란 번호: 픽업  ·  ⬛ 검정 번호: 전달  (번호 탭→말풍선·구간 동선, 드래그 이동)"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 10.5f
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })

        val builder = AlertDialog.Builder(this)
            .setView(box)
            .setPositiveButton("닫기", null)
        if (!isMergedDay && session.id > 0L) {
            builder.setNegativeButton("기록 삭제") { _, _ ->
                db.deleteRideSession(session.id)
                refreshDashboard()
                toast("운행 기록을 삭제했습니다.")
            }
        }
        dialogRef = builder.show()
    }

    private fun saveRouteBitmapToGallery(bitmap: Bitmap, workDate: String, onDone: () -> Unit) {
        val ts = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val safeDate = workDate.replace(Regex("[^0-9\\-]"), "").ifBlank { "ride" }
        val fileName = "delivery-route-${safeDate}-${ts}.png"
        bgExecutor.execute {
            val savedPath = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/배달장부")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("MediaStore insert failed")
                    contentResolver.openOutputStream(uri)?.use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("PNG compress failed")
                    } ?: error("OutputStream null")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                    "갤러리(Pictures/배달장부)"
                } else {
                    val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "배달장부").apply { mkdirs() }
                    val file = File(dir, fileName)
                    FileOutputStream(file).use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("PNG compress failed")
                    }
                    MediaScannerConnection.scanFile(applicationContext, arrayOf(file.absolutePath), arrayOf("image/png"), null)
                    file.name
                }
            }.getOrNull()
            bitmap.recycle()
            runOnUiThread {
                onDone()
                if (savedPath != null) {
                    toast("✅ $savedPath 에 이미지를 저장했습니다!")
                } else {
                    toast("❌ 이미지 저장에 실패했습니다.")
                }
            }
        }
    }

    private fun refreshAppUpdateBanner() {
        val (curVer, _) = AppUpdater.currentVersion(this)
        val ready = AppUpdater.getReadyUpdate(this)
        if (ready != null) {
            cardAppUpdate.visibility = View.VISIBLE
            tvAppUpdateTitle.text = "📦 새 버전 v${ready.version} 다운로드 완료 (현재 v$curVer)"
            tvAppUpdateNotes.text = ready.notes.ifBlank { "터치 한 번으로 기존 로컬 DB를 유지하며 업데이트합니다." }
        } else {
            cardAppUpdate.visibility = View.GONE
        }
    }

    private fun handleUpdateIntentIfAny(intent: Intent?) {
        if (intent?.getBooleanExtra(AppUpdater.EXTRA_TRIGGER_INSTALL, false) == true) {
            intent.removeExtra(AppUpdater.EXTRA_TRIGGER_INSTALL)
            triggerInstallReadyUpdate()
        }
    }

    private fun triggerInstallReadyUpdate() {
        val ready = AppUpdater.getReadyUpdate(this)
        if (ready == null) {
            checkForAppUpdateAsync(force = true, userInitiated = true)
            return
        }
        val launched = AppUpdater.launchInstall(this, ready)
        if (!launched) {
            pendingInstallAfterPerm = true
            toast("처음 한 번만 '이 출처 허용'을 켜주시면 자동으로 업데이트 창이 열립니다.")
        }
    }

    private fun checkForAppUpdateAsync(force: Boolean, userInitiated: Boolean) {
        if (userInitiated) {
            val existing = AppUpdater.getReadyUpdate(this)
            if (existing != null) {
                triggerInstallReadyUpdate()
                return
            }
        }
        if (isCheckingUpdate) return
        if (!store.isLoggedIn()) {
            if (userInitiated) toast("로그인 후 업데이트를 확인할 수 있습니다.")
            return
        }
        isCheckingUpdate = true
        if (userInitiated) toast("새 버전 확인 중...")
        bgExecutor.execute {
            val outcome = AppUpdater.checkAndDownload(applicationContext, force = force)
            runOnUiThread {
                isCheckingUpdate = false
                refreshAppUpdateBanner()
                when (outcome) {
                    is UpdateCheckOutcome.Ready -> {
                        if (userInitiated) {
                            toast("새 버전 v${outcome.update.version} 준비 완료! 설치 창을 엽니다.")
                            triggerInstallReadyUpdate()
                        } else if (outcome.freshlyDownloaded) {
                            toast("📦 새 버전 v${outcome.update.version} 다운로드 완료! 상단 배너에서 바로 업데이트하세요.")
                        }
                    }
                    is UpdateCheckOutcome.UpToDate -> {
                        if (userInitiated) toast("최신 버전(v${outcome.currentVersion})을 사용 중입니다.")
                    }
                    is UpdateCheckOutcome.Error -> {
                        if (userInitiated) toast("업데이트 확인 실패: ${outcome.message}")
                    }
                    is UpdateCheckOutcome.Skipped -> {
                        if (userInitiated) toast(outcome.reason)
                    }
                }
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
