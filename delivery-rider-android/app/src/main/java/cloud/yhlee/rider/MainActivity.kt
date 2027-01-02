package cloud.yhlee.rider

import android.Manifest
import android.app.DatePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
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
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Page {
        HOME,
        SETTINGS_HUB,
        MAIL_SETTINGS,
        A11Y_SETTINGS,
        DELIVERY_SETTINGS,
        SYNC_LOGS,
        DUMP_LOGS
    }

    private enum class PeriodFilter { TODAY, YESTERDAY, DAYS_7, MONTH, YEAR, CUSTOM_RANGE, ALL, SINGLE_DAY }
    private enum class DashTab { EARNINGS, CALENDAR, FUEL, MAINT, RIDES }

    private lateinit var store: SecureStore
    private lateinit var db: QueueDbHelper
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var currentPage: Page = Page.HOME
    private var currentPeriod: PeriodFilter = PeriodFilter.MONTH
    private var currentTab: DashTab = DashTab.EARNINGS
    private var selectedDay: LocalDate = LocalDate.now()
    private var selectedYear: Int = LocalDate.now().year
    private var customStartDate: LocalDate = LocalDate.now().withDayOfMonth(1)
    private var customEndDate: LocalDate = LocalDate.now()
    private var calendarMonth: YearMonth = YearMonth.now()
    private var currentDashData: ApiClient.WebDashboardData? = null
    private var calendarMonthData: ApiClient.WebDashboardData? = null
    private var isLoadingDashboard: Boolean = false
    private var lastFetchAtMs: Long = 0L
    private var seenServerSyncAtMs: Long = 0L
    private var pendingInstallAfterPerm: Boolean = false
    private var isCheckingUpdate: Boolean = false

    private lateinit var rootScroll: ScrollView
    private lateinit var pageHome: LinearLayout
    private lateinit var pageSettingsHub: LinearLayout
    private lateinit var pageMailSettings: LinearLayout
    private lateinit var pageA11ySettings: LinearLayout
    private lateinit var pageDeliverySettings: LinearLayout
    private lateinit var pageSyncLogs: LinearLayout
    private lateinit var pageDumpLogs: LinearLayout

    // 홈 대시보드 UI
    private lateinit var tvHomeSubtitle: TextView
    private lateinit var cardAppUpdate: MaterialCardView
    private lateinit var tvAppUpdateTitle: TextView
    private lateinit var tvAppUpdateNotes: TextView
    private lateinit var btnAppUpdateInstall: Button
    private lateinit var webLoginPromptCard: MaterialCardView
    private lateinit var btnFilterToday: Button
    private lateinit var btnFilterYesterday: Button
    private lateinit var btnFilter7d: Button
    private lateinit var btnFilterMonth: Button
    private lateinit var btnFilterAll: Button
    private lateinit var btnPickDay: Button
    private lateinit var btnPickYear: Button
    private lateinit var btnPickRange: Button

    private lateinit var tvPeriodLabel: TextView
    private lateinit var tvNetAfterFuel: TextView
    private lateinit var tvTotalNet: TextView
    private lateinit var tvTotalCount: TextView
    private lateinit var tvAvgPay: TextView
    private lateinit var tvTotalExpense: TextView
    private lateinit var tvHourlyWage: TextView
    private lateinit var tvRideDist: TextView
    private lateinit var tvTaxLabel: TextView
    private lateinit var tvEstTax: TextView
    private lateinit var tvBaeminSummary: TextView
    private lateinit var tvCoupangSummary: TextView
    private lateinit var barBaeminRatio: View
    private lateinit var barCoupangRatio: View
    private lateinit var tvGoalLabel: TextView
    private lateinit var tvGoalPct: TextView
    private lateinit var progressGoal: ProgressBar

    private lateinit var tabEarnings: Button
    private lateinit var tabCalendar: Button
    private lateinit var tabFuel: Button
    private lateinit var tabMaint: Button
    private lateinit var tabRides: Button
    private lateinit var calendarSection: MaterialCardView
    private lateinit var tvCalMonth: TextView
    private lateinit var tvCalSummary: TextView
    private lateinit var calendarGridContainer: LinearLayout
    private lateinit var listSection: LinearLayout
    private lateinit var tvListHint: TextView
    private lateinit var listContainer: LinearLayout

    // 설정 허브 요약 UI
    private lateinit var txtHomeMailStatus: TextView
    private lateinit var txtHomeA11yStatus: TextView
    private lateinit var txtHomeDeliveryStatus: TextView
    private lateinit var txtHomeDeliverySub: TextView
    private lateinit var txtSettingsCamStatus: TextView
    private lateinit var txtSettingsOverlayStatus: TextView
    private lateinit var btnSettingsPopupPreview: Button
    private lateinit var txtSettingsUpdateStatus: TextView
    private lateinit var btnSettingsCheckUpdate: Button
    private lateinit var btnOpenDeliverySettings: Button
    private lateinit var btnOpenSyncLogs: Button

    // 실시간 운행 · HUD · 후면단속 UI
    private lateinit var txtHomeRideStatus: TextView
    private lateinit var btnRideToggle: Button
    private lateinit var btnHudToggle: Button
    private lateinit var btnCameraHub: Button
    private lateinit var ridePhaseRow: LinearLayout
    private lateinit var btnPhaseCall: Button
    private lateinit var btnPhaseCook: Button
    private lateinit var btnPhaseDeliver: Button
    private lateinit var btnPhasePause: Button

    private val uiHandler = Handler(Looper.getMainLooper())
    private val rideTicker = object : Runnable {
        override fun run() {
            refreshRideCardUi()
            if (currentPage == Page.HOME && store.isLoggedIn()) {
                val syncedAt = RiderAccessibilityService.lastServerSyncAtMs
                if (syncedAt > seenServerSyncAtMs) {
                    seenServerSyncAtMs = syncedAt
                    fetchDashboardAsync(force = true)
                }
                if (RiderRideStateBus.isRunning && currentDashData != null) {
                    renderEfficiencyMetrics(currentDashData!!)
                }
            }
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private var pendingCameraReportAfterPerm = false

    private val requestLocPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            val ok = res[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                res[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            val forCamera = pendingCameraReportAfterPerm
            pendingCameraReportAfterPerm = false
            if (ok) {
                if (forCamera) startRiderCameraReportWith30sGps() else startRiderRideService()
            } else {
                toast("GPS 위치 권한을 허용해 주세요.")
            }
        }

    private val openCameraCsvLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            importCameraCsvFromUri(uri)
        }

    private val createActivityCsvLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            exportActivityLogsCsvToUri(uri)
        }

    private var selectedLogFilter: String = ""

    // 배달·주유 설정 UI
    private lateinit var loginContainer: LinearLayout
    private lateinit var dashboardContainer: LinearLayout
    private lateinit var inputServerUrl: EditText
    private lateinit var inputUsername: EditText
    private lateinit var inputPassword: EditText
    private lateinit var btnLogin: Button
    private lateinit var txtLoginStatus: TextView
    private lateinit var txtUserBadge: TextView
    private lateinit var txtListenerStatus: TextView
    private lateinit var txtQueueStatus: TextView
    private lateinit var rgVehicleType: RadioGroup
    private var updatingVehicleUi = false

    // 로그 / 덤프 UI
    private lateinit var txtLogsCycleSummary: TextView
    private lateinit var txtLogsQueueInfo: TextView
    private lateinit var txtSyncLogs: TextView
    private lateinit var btnLogFilterAll: Button
    private lateinit var btnLogFilterCycle: Button
    private lateinit var btnLogFilterRide: Button
    private lateinit var btnLogFilterSync: Button
    private lateinit var txtA11yStatus: TextView
    private lateinit var txtA11yDump: TextView
    private lateinit var chkDiagMode: CheckBox

    // 메일 알림 설정 UI
    private lateinit var mailLoginBox: LinearLayout
    private lateinit var mailConnectedBox: LinearLayout
    private lateinit var inputMailServer: EditText
    private lateinit var inputMailUser: EditText
    private lateinit var inputMailPass: EditText
    private lateinit var btnMailConnect: Button
    private lateinit var txtMailError: TextView
    private lateinit var txtMailStatus: TextView
    private lateinit var rgMailMode: RadioGroup
    private var updatingMailModeUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = SecureStore(this)
        db = QueueDbHelper(this)

        bindViews()
        setupNavigation()
        setupActions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (currentPage) {
                    Page.HOME -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                    Page.SETTINGS_HUB -> showPage(Page.HOME)
                    else -> showPage(Page.SETTINGS_HUB)
                }
            }
        })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }

        MailNotifier.ensureChannels(this)
        if (store.isMailConnected()) {
            MailNotifier.applyAlertMode(this, store)
        }
        AppUpdater.scheduleBackgroundChecks(applicationContext)
        ioExecutor.execute {
            val recoveredMsg = RiderRideService.recoverInterruptedDraftIfAny(applicationContext)
            if (recoveredMsg != null) {
                runOnUiThread {
                    toast(recoveredMsg)
                    fetchDashboardAsync(force = true)
                }
            }
        }

        showPage(Page.HOME)
        handleUpdateIntentIfAny(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUpdateIntentIfAny(intent)
    }

    private fun bindViews() {
        rootScroll = findViewById(R.id.root_scroll)
        pageHome = findViewById(R.id.page_home)
        pageSettingsHub = findViewById(R.id.page_settings_hub)
        pageMailSettings = findViewById(R.id.page_mail_settings)
        pageA11ySettings = findViewById(R.id.page_a11y_settings)
        pageDeliverySettings = findViewById(R.id.page_delivery_settings)
        pageSyncLogs = findViewById(R.id.page_sync_logs)
        pageDumpLogs = findViewById(R.id.page_dump_logs)

        // 홈 대시보드
        tvHomeSubtitle = findViewById(R.id.tv_home_subtitle)
        cardAppUpdate = findViewById(R.id.card_app_update)
        tvAppUpdateTitle = findViewById(R.id.tv_app_update_title)
        tvAppUpdateNotes = findViewById(R.id.tv_app_update_notes)
        btnAppUpdateInstall = findViewById(R.id.btn_app_update_install)
        webLoginPromptCard = findViewById(R.id.web_login_prompt_card)
        btnFilterToday = findViewById(R.id.btn_filter_today)
        btnFilterYesterday = findViewById(R.id.btn_filter_yesterday)
        btnFilter7d = findViewById(R.id.btn_filter_7d)
        btnFilterMonth = findViewById(R.id.btn_filter_month)
        btnFilterAll = findViewById(R.id.btn_filter_all)
        btnPickDay = findViewById(R.id.btn_pick_day)
        btnPickYear = findViewById(R.id.btn_pick_year)
        btnPickRange = findViewById(R.id.btn_pick_range)

        tvPeriodLabel = findViewById(R.id.tv_period_label)
        tvNetAfterFuel = findViewById(R.id.tv_net_after_fuel)
        tvTotalNet = findViewById(R.id.tv_total_net)
        tvTotalCount = findViewById(R.id.tv_total_count)
        tvAvgPay = findViewById(R.id.tv_avg_pay)
        tvTotalExpense = findViewById(R.id.tv_total_expense)
        tvHourlyWage = findViewById(R.id.tv_hourly_wage)
        tvRideDist = findViewById(R.id.tv_ride_dist)
        tvTaxLabel = findViewById(R.id.tv_tax_label)
        tvEstTax = findViewById(R.id.tv_est_tax)
        tvBaeminSummary = findViewById(R.id.tv_baemin_summary)
        tvCoupangSummary = findViewById(R.id.tv_coupang_summary)
        barBaeminRatio = findViewById(R.id.bar_baemin_ratio)
        barCoupangRatio = findViewById(R.id.bar_coupang_ratio)
        tvGoalLabel = findViewById(R.id.tv_goal_label)
        tvGoalPct = findViewById(R.id.tv_goal_pct)
        progressGoal = findViewById(R.id.progress_goal)

        tabEarnings = findViewById(R.id.tab_earnings)
        tabCalendar = findViewById(R.id.tab_calendar)
        tabFuel = findViewById(R.id.tab_fuel)
        tabMaint = findViewById(R.id.tab_maint)
        tabRides = findViewById(R.id.tab_rides)
        calendarSection = findViewById(R.id.calendar_section)
        tvCalMonth = findViewById(R.id.tv_cal_month)
        tvCalSummary = findViewById(R.id.tv_cal_summary)
        calendarGridContainer = findViewById(R.id.calendar_grid_container)
        listSection = findViewById(R.id.list_section)
        tvListHint = findViewById(R.id.tv_list_hint)
        listContainer = findViewById(R.id.list_container)

        // 설정 허브
        txtHomeMailStatus = findViewById(R.id.txt_home_mail_status)
        txtHomeA11yStatus = findViewById(R.id.txt_home_a11y_status)
        txtHomeDeliveryStatus = findViewById(R.id.txt_home_delivery_status)
        txtHomeDeliverySub = findViewById(R.id.txt_home_delivery_sub)
        txtSettingsCamStatus = findViewById(R.id.txt_settings_cam_status)
        txtSettingsOverlayStatus = findViewById(R.id.txt_settings_overlay_status)
        btnSettingsPopupPreview = findViewById(R.id.btn_settings_popup_preview)
        txtSettingsUpdateStatus = findViewById(R.id.txt_settings_update_status)
        btnSettingsCheckUpdate = findViewById(R.id.btn_settings_check_update)
        btnOpenDeliverySettings = findViewById(R.id.btn_open_delivery_settings)
        btnOpenSyncLogs = findViewById(R.id.btn_open_sync_logs)

        // 운행 제어
        txtHomeRideStatus = findViewById(R.id.txt_home_ride_status)
        btnRideToggle = findViewById(R.id.btn_ride_toggle)
        btnHudToggle = findViewById(R.id.btn_hud_toggle)
        btnCameraHub = findViewById(R.id.btn_camera_hub)
        ridePhaseRow = findViewById(R.id.ride_phase_row)
        btnPhaseCall = findViewById(R.id.btn_phase_call)
        btnPhaseCook = findViewById(R.id.btn_phase_cook)
        btnPhaseDeliver = findViewById(R.id.btn_phase_deliver)
        btnPhasePause = findViewById(R.id.btn_phase_pause)

        // 세부 설정 페이지들
        loginContainer = findViewById(R.id.login_container)
        dashboardContainer = findViewById(R.id.dashboard_container)
        inputServerUrl = findViewById(R.id.input_server_url)
        inputUsername = findViewById(R.id.input_username)
        inputPassword = findViewById(R.id.input_password)
        btnLogin = findViewById(R.id.btn_login)
        txtLoginStatus = findViewById(R.id.txt_login_status)

        txtUserBadge = findViewById(R.id.txt_user_badge)
        txtListenerStatus = findViewById(R.id.txt_listener_status)
        txtQueueStatus = findViewById(R.id.txt_queue_status)
        rgVehicleType = findViewById(R.id.rg_vehicle_type)

        txtLogsCycleSummary = findViewById(R.id.txt_logs_cycle_summary)
        txtLogsQueueInfo = findViewById(R.id.txt_logs_queue_info)
        txtSyncLogs = findViewById(R.id.txt_sync_logs)
        btnLogFilterAll = findViewById(R.id.btn_log_filter_all)
        btnLogFilterCycle = findViewById(R.id.btn_log_filter_cycle)
        btnLogFilterRide = findViewById(R.id.btn_log_filter_ride)
        btnLogFilterSync = findViewById(R.id.btn_log_filter_sync)
        txtA11yStatus = findViewById(R.id.txt_a11y_status)
        txtA11yDump = findViewById(R.id.txt_a11y_dump)
        chkDiagMode = findViewById(R.id.chk_diag_mode)

        mailLoginBox = findViewById(R.id.mail_login_box)
        mailConnectedBox = findViewById(R.id.mail_connected_box)
        inputMailServer = findViewById(R.id.input_mail_server)
        inputMailUser = findViewById(R.id.input_mail_user)
        inputMailPass = findViewById(R.id.input_mail_pass)
        btnMailConnect = findViewById(R.id.btn_mail_connect)
        txtMailError = findViewById(R.id.txt_mail_error)
        txtMailStatus = findViewById(R.id.txt_mail_status)
        rgMailMode = findViewById(R.id.rg_mail_mode)
    }

    private fun setupNavigation() {
        // 홈 → 설정 허브 / 로그인
        findViewById<Button>(R.id.btn_open_settings_hub).setOnClickListener { showPage(Page.SETTINGS_HUB) }
        findViewById<Button>(R.id.btn_back_from_settings_hub).setOnClickListener { showPage(Page.HOME) }
        findViewById<Button>(R.id.btn_prompt_login).setOnClickListener { showPage(Page.DELIVERY_SETTINGS) }

        // 설정 허브 → 하위 설정·로그 페이지
        findViewById<Button>(R.id.btn_settings_quick_overlay).setOnClickListener { showQuickOverlaySettingsDialog() }
        findViewById<Button>(R.id.btn_settings_popup_config).setOnClickListener { showPopupSettingsDialog() }
        findViewById<Button>(R.id.btn_settings_hud_opacity).setOnClickListener { showHudOpacityDialog() }
        btnSettingsPopupPreview.setOnClickListener { runDeliveryPopupPreviewSequence() }
        findViewById<Button>(R.id.btn_settings_cam_preview).setOnClickListener { runCameraPopupPreview() }
        findViewById<Button>(R.id.btn_open_mail_settings).setOnClickListener { showPage(Page.MAIL_SETTINGS) }
        findViewById<Button>(R.id.btn_open_a11y_settings).setOnClickListener { showPage(Page.A11Y_SETTINGS) }
        btnOpenDeliverySettings.setOnClickListener { showPage(Page.DELIVERY_SETTINGS) }
        findViewById<Button>(R.id.btn_settings_camera_hub).setOnClickListener { showCameraHubDialog() }
        btnAppUpdateInstall.setOnClickListener { triggerInstallReadyUpdate() }
        btnSettingsCheckUpdate.setOnClickListener { checkForAppUpdateAsync(force = true, userInitiated = true) }
        btnOpenSyncLogs.setOnClickListener { showPage(Page.SYNC_LOGS) }
        findViewById<Button>(R.id.btn_open_dump_logs).setOnClickListener { showPage(Page.DUMP_LOGS) }
        findViewById<Button>(R.id.btn_a11y_to_dump).setOnClickListener { showPage(Page.DUMP_LOGS) }

        // 하위 설정 페이지 → 설정 허브 복귀
        findViewById<Button>(R.id.btn_back_from_mail).setOnClickListener { showPage(Page.SETTINGS_HUB) }
        findViewById<Button>(R.id.btn_back_from_a11y).setOnClickListener { showPage(Page.SETTINGS_HUB) }
        findViewById<Button>(R.id.btn_back_from_delivery).setOnClickListener { showPage(Page.SETTINGS_HUB) }
        findViewById<Button>(R.id.btn_back_from_sync_logs).setOnClickListener { showPage(Page.SETTINGS_HUB) }
        findViewById<Button>(R.id.btn_back_from_dump_logs).setOnClickListener { showPage(Page.SETTINGS_HUB) }

        // 운행 제어
        btnRideToggle.setOnClickListener { handleRideToggle() }
        btnHudToggle.setOnClickListener { handleHudToggle() }
        btnHudToggle.setOnLongClickListener { showHudOpacityDialog(); true }
        btnCameraHub.setOnClickListener { handleCameraButtonClick() }
        btnCameraHub.setOnLongClickListener { showCameraReportQuickMenu(); true }
        btnPhaseCall.setOnClickListener { sendPhaseIntent(RiderPhase.WAIT_CALL) }
        btnPhaseCook.setOnClickListener { sendPhaseIntent(RiderPhase.WAIT_COOK) }
        btnPhaseDeliver.setOnClickListener { sendPhaseIntent(RiderPhase.DELIVERING) }
        btnPhasePause.setOnClickListener { sendPhaseIntent(RiderPhase.PAUSED) }
    }

    private fun setupActions() {
        // 홈 빠른 액션 바
        findViewById<Button>(R.id.btn_refresh_dashboard).setOnClickListener {
            fetchDashboardAsync(force = true, showToast = true)
            if (currentTab == DashTab.CALENDAR) fetchCalendarMonthAsync(force = true)
        }
        findViewById<Button>(R.id.btn_quick_add_earning).setOnClickListener { showQuickAddEarningChooser() }
        findViewById<Button>(R.id.btn_quick_add_expense).setOnClickListener { showQuickAddExpenseChooser() }
        findViewById<Button>(R.id.btn_quick_web_dash).setOnClickListener { openDeliveryWeb() }
        findViewById<Button>(R.id.btn_quick_mail).setOnClickListener {
            if (store.isMailConnected()) openWebmail() else showPage(Page.MAIL_SETTINGS)
        }

        // 기간 프리셋
        btnFilterToday.setOnClickListener { selectPeriod(PeriodFilter.TODAY) }
        btnFilterYesterday.setOnClickListener { selectPeriod(PeriodFilter.YESTERDAY) }
        btnFilter7d.setOnClickListener { selectPeriod(PeriodFilter.DAYS_7) }
        btnFilterMonth.setOnClickListener { selectPeriod(PeriodFilter.MONTH) }
        btnFilterAll.setOnClickListener { selectPeriod(PeriodFilter.ALL) }

        // 하루씩 탐색
        findViewById<Button>(R.id.btn_prev_day).setOnClickListener {
            selectedDay = if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay.minusDays(1) else LocalDate.now().minusDays(1)
            selectPeriod(PeriodFilter.SINGLE_DAY)
        }
        findViewById<Button>(R.id.btn_next_day).setOnClickListener {
            selectedDay = if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay.plusDays(1) else LocalDate.now()
            selectPeriod(PeriodFilter.SINGLE_DAY)
        }
        btnPickDay.setOnClickListener {
            val base = if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay else LocalDate.now()
            DatePickerDialog(this, { _, y, m, d ->
                selectedDay = LocalDate.of(y, m + 1, d)
                selectPeriod(PeriodFilter.SINGLE_DAY)
            }, base.year, base.monthValue - 1, base.dayOfMonth).show()
        }

        // 연도별 탐색 및 커스텀 기간 선택
        findViewById<Button>(R.id.btn_prev_year).setOnClickListener {
            selectedYear = if (currentPeriod == PeriodFilter.YEAR) {
                (selectedYear - 1).coerceAtLeast(2020)
            } else {
                LocalDate.now().year - 1
            }
            selectPeriod(PeriodFilter.YEAR)
        }
        findViewById<Button>(R.id.btn_next_year).setOnClickListener {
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

        // 하단 5종 탭
        tabEarnings.setOnClickListener { selectTab(DashTab.EARNINGS) }
        tabCalendar.setOnClickListener { selectTab(DashTab.CALENDAR) }
        tabFuel.setOnClickListener { selectTab(DashTab.FUEL) }
        tabMaint.setOnClickListener { selectTab(DashTab.MAINT) }
        tabRides.setOnClickListener { selectTab(DashTab.RIDES) }

        // 달력 이전/다음 월
        findViewById<Button>(R.id.btn_cal_prev).setOnClickListener {
            calendarMonth = calendarMonth.minusMonths(1)
            fetchCalendarMonthAsync(force = true)
        }
        findViewById<Button>(R.id.btn_cal_next).setOnClickListener {
            calendarMonth = calendarMonth.plusMonths(1)
            fetchCalendarMonthAsync(force = true)
        }

        // 설정 허브 바로가기
        findViewById<Button>(R.id.btn_home_open_webmail).setOnClickListener { openWebmail() }
        findViewById<Button>(R.id.btn_home_a11y_perm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btn_home_open_web).setOnClickListener { openDeliveryWeb() }

        // 접근성 설정
        chkDiagMode.isChecked = RiderAccessibilityService.isDiagModeEnabled(this)
        chkDiagMode.setOnCheckedChangeListener { _, isChecked ->
            RiderAccessibilityService.setDiagModeEnabled(this, isChecked)
        }
        findViewById<Button>(R.id.btn_a11y_perm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btn_copy_dump).setOnClickListener {
            val dump = RiderAccessibilityService.readDumps(this)
            if (dump.isBlank()) {
                toast("복사할 화면 덤프가 아직 없습니다.")
            } else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("delivery_screen_dump", dump))
                toast("화면 덤프를 클립보드에 복사했습니다.")
            }
        }
        findViewById<Button>(R.id.btn_clear_dump).setOnClickListener {
            RiderAccessibilityService.clearDumps(this)
            toast("화면 덤프를 초기화했습니다.")
            refreshAccessibilityUi()
        }

        // 배달·주유 설정
        syncVehicleRadioUi()
        rgVehicleType.setOnCheckedChangeListener { _, checkedId ->
            if (updatingVehicleUi) return@setOnCheckedChangeListener
            val mode = if (checkedId == R.id.rb_vehicle_car) "car" else "motorcycle"
            if (store.getVehicleType() != mode) {
                store.setVehicleType(mode)
                toast(
                    if (mode == "car") "자동차 모드: 2만원 이상 주유도 자동 기록됩니다."
                    else "오토바이 모드: 2만원 미만 주유만 자동 기록됩니다."
                )
                refreshDeliveryUi()
            }
        }

        btnLogin.setOnClickListener { handleLogin() }
        findViewById<Button>(R.id.btn_notif_perm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btn_retry_now).setOnClickListener { handleRetryNow() }
        findViewById<Button>(R.id.btn_logs_retry_now).setOnClickListener { handleRetryNow() }
        findViewById<Button>(R.id.btn_logs_export_csv).setOnClickListener {
            val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(Date())
            createActivityCsvLauncher.launch("배달활동로그_$ts.csv")
        }
        findViewById<Button>(R.id.btn_logs_open_web).setOnClickListener { openDeliveryWeb() }
        btnLogFilterAll.setOnClickListener { selectedLogFilter = ""; refreshSyncLogsUi() }
        btnLogFilterCycle.setOnClickListener { selectedLogFilter = "사이클"; refreshSyncLogsUi() }
        btnLogFilterRide.setOnClickListener { selectedLogFilter = "완료"; refreshSyncLogsUi() }
        btnLogFilterSync.setOnClickListener { selectedLogFilter = "픽업"; refreshSyncLogsUi() }
        findViewById<Button>(R.id.btn_open_web).setOnClickListener { openDeliveryWeb() }
        findViewById<Button>(R.id.btn_logout).setOnClickListener { handleLogout() }

        // 메일 알림 설정
        btnMailConnect.setOnClickListener { handleMailConnect() }
        findViewById<Button>(R.id.btn_mail_check_now).setOnClickListener { handleMailCheckNow() }
        findViewById<Button>(R.id.btn_open_webmail).setOnClickListener { openWebmail() }
        findViewById<Button>(R.id.btn_mail_disconnect).setOnClickListener { handleMailDisconnect() }

        rgMailMode.setOnCheckedChangeListener { _, checkedId ->
            if (updatingMailModeUi || !store.isMailConnected()) return@setOnCheckedChangeListener
            val mode = when (checkedId) {
                R.id.rb_mail_powersave -> SecureStore.MAIL_MODE_POWERSAVE
                R.id.rb_mail_off -> SecureStore.MAIL_MODE_OFF
                else -> SecureStore.MAIL_MODE_REALTIME
            }
            if (store.getMailAlertMode() != mode) {
                store.setMailAlertMode(mode)
                MailNotifier.applyAlertMode(this, store)
                toast(
                    when (mode) {
                        SecureStore.MAIL_MODE_REALTIME -> "실시간(1~3초) 메일 알림으로 전환했습니다."
                        SecureStore.MAIL_MODE_POWERSAVE -> "초절전(15분 주기) 메일 알림으로 전환했습니다."
                        else -> "메일 알림을 껐습니다."
                    }
                )
                refreshMailUi()
            }
        }
    }

    private fun showPage(page: Page) {
        currentPage = page
        pageHome.visibility = if (page == Page.HOME) View.VISIBLE else View.GONE
        pageSettingsHub.visibility = if (page == Page.SETTINGS_HUB) View.VISIBLE else View.GONE
        pageMailSettings.visibility = if (page == Page.MAIL_SETTINGS) View.VISIBLE else View.GONE
        pageA11ySettings.visibility = if (page == Page.A11Y_SETTINGS) View.VISIBLE else View.GONE
        pageDeliverySettings.visibility = if (page == Page.DELIVERY_SETTINGS) View.VISIBLE else View.GONE
        pageSyncLogs.visibility = if (page == Page.SYNC_LOGS) View.VISIBLE else View.GONE
        pageDumpLogs.visibility = if (page == Page.DUMP_LOGS) View.VISIBLE else View.GONE
        rootScroll.scrollTo(0, 0)
        refreshUi()
        if (page == Page.HOME && store.isLoggedIn()) {
            fetchDashboardAsync(force = (currentDashData == null))
        }
    }

    override fun onResume() {
        super.onResume()
        RiderQuickOverlayService.syncState(this)
        refreshUi()
        if (pendingInstallAfterPerm) {
            pendingInstallAfterPerm = false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                triggerInstallReadyUpdate()
            }
        }
        if (currentPage == Page.HOME && store.isLoggedIn()) {
            val syncedAt = RiderAccessibilityService.lastServerSyncAtMs
            val hasNewSync = syncedAt > seenServerSyncAtMs
            if (hasNewSync) seenServerSyncAtMs = syncedAt
            fetchDashboardAsync(force = hasNewSync || (System.currentTimeMillis() - lastFetchAtMs > 15_000L))
            checkForAppUpdateAsync(force = false, userInitiated = false)
        }
        uiHandler.removeCallbacks(rideTicker)
        uiHandler.post(rideTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(rideTicker)
        super.onPause()
    }

    private fun refreshUi() {
        refreshHeaderSubtitle()
        refreshFilterAndTabButtons()
        refreshMailUi()
        refreshRideCardUi()
        refreshAccessibilityUi()
        refreshDeliveryUi()
        refreshSyncLogsUi()
        refreshCameraSettingsSummary()
        refreshAppUpdateUi()
        webLoginPromptCard.visibility = if (store.isLoggedIn()) View.GONE else View.VISIBLE
        currentDashData?.let { renderDashboard(it) }
    }

    private fun refreshHeaderSubtitle() {
        val mailDot = if (store.isMailConnected() && store.getMailAlertMode() != SecureStore.MAIL_MODE_OFF) " · 📬메일ON" else ""
        tvHomeSubtitle.text = if (store.isLoggedIn()) {
            "${store.getUsername()} · ☁️ delivery.yhlee.cloud 연동$mailDot"
        } else {
            "미로그인 · ⚙️ 설정에서 계정을 연결해 주세요$mailDot"
        }
    }

    private fun refreshCameraSettingsSummary() {
        val count = db.countRearCameras()
        val on = store.isCameraAlertEnabled()
        val rad = store.getCameraAlertRadiusM()
        txtSettingsCamStatus.text = "등록 카메라 ${count}개 · TTS 음성경고 ${if (on) "ON (${rad}m)" else "OFF"}"
        val quickSum = RiderQuickOverlayService.statusSummary(this)
        val popupDurLabel = DeliveryEventPopup.durationSummaryLabel(this)
        val popupAlpha = DeliveryEventPopup.getAlphaPct(this)
        val hudAlpha = store.getHudAlphaPct()
        txtSettingsOverlayStatus.text = "퀵 오버레이: $quickSum  |  팝업 $popupDurLabel·${popupAlpha}%  |  HUD ${hudAlpha}%"
        btnSettingsPopupPreview.text = "🍳 팝업 미리보기 ($popupDurLabel)"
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

    private fun refreshAppUpdateUi() {
        val (curVer, curCode) = AppUpdater.currentVersion(this)
        val ready = AppUpdater.getReadyUpdate(this)
        if (ready != null) {
            cardAppUpdate.visibility = View.VISIBLE
            tvAppUpdateTitle.text = "📦 새 버전 v${ready.version} 다운로드 완료 (현재 v$curVer)"
            tvAppUpdateNotes.text = ready.notes.ifBlank { "터치 한 번으로 기존 데이터 유지하며 바로 업데이트합니다." }
            txtSettingsUpdateStatus.text = "현재 v$curVer (code $curCode) · 🆕 v${ready.version} 다운로드 완료 (설치 대기)"
            btnSettingsCheckUpdate.text = "⚡ v${ready.version} 지금 바로 설치"
        } else {
            cardAppUpdate.visibility = View.GONE
            txtSettingsUpdateStatus.text = "현재 v$curVer (code $curCode) · 백그라운드 4시간마다 자동 확인·사전 다운로드"
            btnSettingsCheckUpdate.text = "지금 업데이트 확인 · 다운로드"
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
            if (userInitiated) toast("웹 계정에 먼저 로그인해 주세요.")
            return
        }
        isCheckingUpdate = true
        if (userInitiated) {
            btnSettingsCheckUpdate.isEnabled = false
            btnSettingsCheckUpdate.text = "업데이트 확인 중..."
        }
        ioExecutor.execute {
            val outcome = AppUpdater.checkAndDownload(applicationContext, force = force)
            runOnUiThread {
                isCheckingUpdate = false
                btnSettingsCheckUpdate.isEnabled = true
                refreshAppUpdateUi()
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

    // ── 실시간 웹 대시보드 조회 & 렌더링 ─────────────────────

    private fun selectPeriod(period: PeriodFilter) {
        currentPeriod = period
        if (period == PeriodFilter.TODAY) selectedDay = LocalDate.now()
        else if (period == PeriodFilter.YESTERDAY) selectedDay = LocalDate.now().minusDays(1)
        refreshFilterAndTabButtons()
        fetchDashboardAsync(force = true)
    }

    private fun selectTab(tab: DashTab) {
        currentTab = tab
        refreshFilterAndTabButtons()
        calendarSection.visibility = if (tab == DashTab.CALENDAR) View.VISIBLE else View.GONE
        listSection.visibility = if (tab == DashTab.CALENDAR) View.GONE else View.VISIBLE
        if (tab == DashTab.CALENDAR) {
            fetchCalendarMonthAsync(force = (calendarMonthData == null))
        } else {
            currentDashData?.let { renderTabList(it) }
        }
    }

    private fun currentPeriodRange(): Pair<String?, String?> {
        val today = LocalDate.now()
        return when (currentPeriod) {
            PeriodFilter.TODAY -> today.toString() to today.toString()
            PeriodFilter.YESTERDAY -> today.minusDays(1).toString() to today.minusDays(1).toString()
            PeriodFilter.DAYS_7 -> today.minusDays(6).toString() to today.toString()
            PeriodFilter.MONTH -> today.withDayOfMonth(1).toString() to today.toString()
            PeriodFilter.YEAR -> LocalDate.of(selectedYear, 1, 1).toString() to LocalDate.of(selectedYear, 12, 31).toString()
            PeriodFilter.CUSTOM_RANGE -> customStartDate.toString() to customEndDate.toString()
            PeriodFilter.ALL -> null to null
            PeriodFilter.SINGLE_DAY -> selectedDay.toString() to selectedDay.toString()
        }
    }

    private fun currentPeriodTitle(): String = when (currentPeriod) {
        PeriodFilter.TODAY -> "오늘 순수익"
        PeriodFilter.YESTERDAY -> "어제 순수익"
        PeriodFilter.DAYS_7 -> "최근 7일 순수익"
        PeriodFilter.MONTH -> "이번 달 순수익"
        PeriodFilter.YEAR -> "${selectedYear}년 전체 순수익"
        PeriodFilter.CUSTOM_RANGE -> "${formatCompactRange(customStartDate, customEndDate)} 순수익"
        PeriodFilter.ALL -> "전체 누적 순수익"
        PeriodFilter.SINGLE_DAY -> "${formatShortDay(selectedDay)} 하루 순수익"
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

    private fun formatShortDay(d: LocalDate): String {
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

    private fun refreshFilterAndTabButtons() {
        fun tint(btn: Button, active: Boolean, activeHex: String, idleHex: String = "#1E293B") {
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (active) activeHex else idleHex))
        }
        tint(btnFilterToday, currentPeriod == PeriodFilter.TODAY, "#2563EB", "#334155")
        tint(btnFilterYesterday, currentPeriod == PeriodFilter.YESTERDAY, "#2563EB", "#334155")
        tint(btnFilter7d, currentPeriod == PeriodFilter.DAYS_7, "#2563EB", "#334155")
        tint(btnFilterMonth, currentPeriod == PeriodFilter.MONTH, "#2563EB", "#334155")
        tint(btnFilterAll, currentPeriod == PeriodFilter.ALL, "#2563EB", "#334155")
        btnPickDay.text = if (currentPeriod == PeriodFilter.SINGLE_DAY) {
            "📅 ${formatShortDay(selectedDay)}"
        } else {
            "📅 하루 날짜 선택"
        }
        tint(btnPickDay, currentPeriod == PeriodFilter.SINGLE_DAY, "#1D4ED8", "#131C31")

        btnPickYear.text = "📆 ${selectedYear}년"
        tint(btnPickYear, currentPeriod == PeriodFilter.YEAR, "#1D4ED8", "#131C31")

        btnPickRange.text = if (currentPeriod == PeriodFilter.CUSTOM_RANGE) {
            "🗓 ${formatCompactRange(customStartDate, customEndDate)}"
        } else {
            "🗓 기간 선택"
        }
        tint(btnPickRange, currentPeriod == PeriodFilter.CUSTOM_RANGE, "#1D4ED8", "#131C31")

        tint(tabEarnings, currentTab == DashTab.EARNINGS, "#0D9488")
        tint(tabCalendar, currentTab == DashTab.CALENDAR, "#7C3AED")
        tint(tabFuel, currentTab == DashTab.FUEL, "#2563EB")
        tint(tabMaint, currentTab == DashTab.MAINT, "#D97706")
        tint(tabRides, currentTab == DashTab.RIDES, "#059669")
    }

    private fun fetchDashboardAsync(force: Boolean = false, showToast: Boolean = false) {
        if (!store.isLoggedIn()) return
        if (isLoadingDashboard && !force) return
        isLoadingDashboard = true
        tvListHint.text = "☁️ 웹 서버에서 실시간 데이터를 불러오는 중..."

        val (startDate, endDate) = currentPeriodRange()
        val serverUrl = store.getServerUrl()
        val token = store.getWebhookToken()

        ioExecutor.execute {
            val res = ApiClient.fetchDashboard(serverUrl, token, startDate, endDate)
            runOnUiThread {
                isLoadingDashboard = false
                when (res) {
                    is ApiClient.DashboardResult.Ok -> {
                        currentDashData = res.data
                        lastFetchAtMs = System.currentTimeMillis()
                        renderDashboard(res.data)
                        if (showToast) toast("웹 서버 최신 데이터를 불러왔습니다.")
                    }
                    is ApiClient.DashboardResult.AuthError -> {
                        tvListHint.text = "⚠️ ${res.message}"
                        if (showToast) toast(res.message)
                    }
                    is ApiClient.DashboardResult.Error -> {
                        tvListHint.text = "⚠️ ${res.message} (🔄 버튼으로 재시도)"
                        if (showToast) toast(res.message)
                    }
                }
            }
        }
    }

    private fun renderDashboard(d: ApiClient.WebDashboardData) {
        val totalExpense = d.fuelCost + d.maintCost
        val estTax = if (d.taxEnabled && d.totalNet > 0L) Math.round(d.totalNet * d.totalTaxRatePct / 100.0) else 0L
        val realNet = d.totalNet - totalExpense - estTax

        tvPeriodLabel.text = currentPeriodTitle()
        tvTotalNet.text = "${fmtWon(realNet)}원"
        tvNetAfterFuel.text = "배달 ${fmtWon(d.totalNet)}원"
        tvTotalCount.text = "${d.totalDeliveries}건"
        tvAvgPay.text = "${fmtWon(d.avgPerDelivery)}원"
        tvTotalExpense.text = if (totalExpense > 0L) "-${fmtWon(totalExpense)}원" else "0원"

        renderEfficiencyMetrics(d)

        val totalPlatform = (d.baeminNet.coerceAtLeast(0L) + d.coupangNet.coerceAtLeast(0L))
        val bPct = if (totalPlatform > 0L) ((d.baeminNet * 100L) / totalPlatform).toInt().coerceIn(0, 100) else 50
        val cPct = if (totalPlatform > 0L) (100 - bPct) else 50
        tvBaeminSummary.text = "배민 ${fmtWon(d.baeminNet)}원 (${d.baeminCount}건 · $bPct%)"
        tvCoupangSummary.text = "쿠팡 ${fmtWon(d.coupangNet)}원 (${d.coupangCount}건 · $cPct%)"
        (barBaeminRatio.layoutParams as LinearLayout.LayoutParams).weight = bPct.coerceAtLeast(1).toFloat()
        (barCoupangRatio.layoutParams as LinearLayout.LayoutParams).weight = cPct.coerceAtLeast(1).toFloat()
        barBaeminRatio.requestLayout()
        barCoupangRatio.requestLayout()

        val goal = d.monthlyGoal.coerceAtLeast(1L)
        val pct = ((d.currentMonthNet.coerceAtLeast(0L) * 100L) / goal).toInt().coerceIn(0, 100)
        tvGoalLabel.text = "🎯 이번 달 목표 ${fmtWon(d.monthlyGoal)}원 (달성 ${fmtWon(d.currentMonthNet)}원)"
        tvGoalPct.text = "$pct%"
        progressGoal.progress = pct

        if (currentTab != DashTab.CALENDAR) {
            renderTabList(d)
        }
    }

    private fun renderEfficiencyMetrics(d: ApiClient.WebDashboardData) {
        val snap = RiderRideStateBus.snapshot()
        val today = LocalDate.now()
        val includeLive = snap.isRunning && (
            currentPeriod == PeriodFilter.TODAY ||
                currentPeriod == PeriodFilter.DAYS_7 ||
                currentPeriod == PeriodFilter.MONTH ||
                currentPeriod == PeriodFilter.ALL ||
                (currentPeriod == PeriodFilter.YEAR && selectedYear == today.year) ||
                (currentPeriod == PeriodFilter.CUSTOM_RANGE && !today.isBefore(customStartDate) && !today.isAfter(customEndDate)) ||
                (currentPeriod == PeriodFilter.SINGLE_DAY && selectedDay == today)
            )
        val totalSec = d.rideDurationSec + (if (includeLive) snap.durationSec else 0L)
        val totalDist = d.rideDistanceKm + (if (includeLive) snap.distanceKm else 0.0)
        val hourly = if (totalSec >= 60L) (d.totalNet * 3600L) / totalSec else 0L
        val perKm = if (totalDist >= 0.5) Math.round(d.totalNet / totalDist) else 0L

        tvHourlyWage.text = if (hourly > 0L) "${fmtWon(hourly)}원/h" else "0원/h"
        tvRideDist.text = if (perKm > 0L) {
            "${String.format(Locale.US, "%.1f", totalDist)}km · ${fmtWon(perKm)}원"
        } else {
            "${String.format(Locale.US, "%.1f", totalDist)}km"
        }

        if (d.taxEnabled) {
            val estTax = if (d.totalNet > 0L) Math.round(d.totalNet * d.totalTaxRatePct / 100.0) else 0L
            tvTaxLabel.text = "🧾 세금 (${String.format(Locale.US, "%.1f", d.totalTaxRatePct)}%)"
            tvEstTax.text = "-${fmtWon(estTax)}원"
        } else {
            tvTaxLabel.text = "🧾 세금·보험"
            tvEstTax.text = "OFF"
        }
    }

    private fun renderTabList(d: ApiClient.WebDashboardData) {
        listContainer.removeAllViews()
        when (currentTab) {
            DashTab.EARNINGS -> {
                tvListHint.text = "☁️ 서버 수익 내역 ${d.earnings.size}건 · 수정/삭제는 🌐 웹 대시보드에서 가능"
                if (d.earnings.isEmpty()) {
                    addEmptyCard("선택한 기간에 등록된 배달 수익이 없습니다.")
                    return
                }
                for (item in d.earnings) {
                    val plat = if (item.platform == "baemin") "[배민]" else "[쿠팡]"
                    val accent = if (item.platform == "baemin") "#2DD4BF" else "#60A5FA"
                    val sub = buildString {
                        if (item.promoPay > 0L) append("프로모션 +${fmtWon(item.promoPay)}원")
                        if (item.deduction > 0L) {
                            if (isNotEmpty()) append(" · ")
                            append("공제 -${fmtWon(item.deduction)}원")
                        }
                        if (item.memo.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(item.memo)
                        }
                    }.ifBlank { "기본 배달료 ${fmtWon(item.basePay)}원" }
                    addListCard(
                        title = "${item.workDate} · $plat ${item.deliveryCount}건",
                        rightText = "${fmtWon(item.netPay)}원",
                        rightColor = accent,
                        subtitle = sub
                    )
                }
            }
            DashTab.FUEL -> {
                tvListHint.text = "⛽ 주유 내역 ${d.fuelLogs.size}건 · 합계 -${fmtWon(d.fuelCost)}원"
                if (d.fuelLogs.isEmpty()) {
                    addEmptyCard("선택한 기간에 등록된 주유 내역이 없습니다.")
                    return
                }
                for (f in d.fuelLogs) {
                    val lit = if (f.liters > 0.0) " · ${String.format(Locale.US, "%.2f", f.liters)}L" else ""
                    addListCard(
                        title = "${f.fuelDate} · ${f.stationName.ifBlank { "주유소" }}",
                        rightText = "-${fmtWon(f.totalCost)}원",
                        rightColor = "#F87171",
                        subtitle = "${f.memo.ifBlank { "주유 자동/수동 기록" }}$lit"
                    )
                }
            }
            DashTab.MAINT -> {
                val odoPart = if (d.estimatedOdometer > 0L) " · 추정 ${fmtWon(d.estimatedOdometer)}km" else ""
                tvListHint.text = "🔧 정비 내역 ${d.maintenanceLogs.size}건 · 합계 -${fmtWon(d.maintCost)}원$odoPart"
                if (d.maintenanceLogs.isEmpty()) {
                    addEmptyCard("선택한 기간에 등록된 정비 내역이 없습니다.")
                    return
                }
                for (m in d.maintenanceLogs) {
                    val dueBadge = if (m.nextDueKm > 0L && d.estimatedOdometer > 0L) {
                        val rem = m.nextDueKm - d.estimatedOdometer
                        when {
                            rem <= 0L -> " · ⚠️ 교체초과"
                            rem <= 300L -> " · ⚠️ 임박 (${fmtWon(rem)}km)"
                            else -> " · 남은 ${fmtWon(rem)}km"
                        }
                    } else ""
                    val odoStr = if (m.odometer > 0L) "${fmtWon(m.odometer)}km" else ""
                    val shop = if (m.shopName.isNotBlank()) " · ${m.shopName}" else ""
                    addListCard(
                        title = "${m.serviceDate} · [${m.category}] ${m.itemName}",
                        rightText = "-${fmtWon(m.cost)}원",
                        rightColor = "#FBBF24",
                        subtitle = "$odoStr$shop$dueBadge${if (m.memo.isNotBlank()) " · ${m.memo}" else ""}".trim(' ', '·')
                    )
                }
            }
            DashTab.RIDES -> {
                tvListHint.text = "🛵 운행 ${d.rides.size}회 · 총 ${formatDurHM(d.rideDurationSec)} · ${String.format(Locale.US, "%.1f", d.rideDistanceKm)}km (콜대기 ${formatDurHM(d.rideWaitCallSec)} · 조리 ${formatDurHM(d.rideWaitCookSec)})"
                if (d.rides.isEmpty()) {
                    addEmptyCard("선택한 기간에 저장된 운행 기록이 없습니다. 상단 '▶ 운행 시작'으로 자동 기록해 보세요.")
                    return
                }
                val groupedByDate = LinkedHashMap<String, MutableList<ApiClient.WebRideItem>>()
                for (r in d.rides) {
                    groupedByDate.getOrPut(r.workDate) { ArrayList() }.add(r)
                }
                val todayStr = LocalDate.now().toString()
                val todayRides = groupedByDate[todayStr]
                if (todayRides != null && todayRides.size >= 2) {
                    val dp = resources.displayMetrics.density
                    val tDur = todayRides.sumOf { it.durationSec }
                    val tKm = todayRides.sumOf { it.distanceKm }
                    val btnTodayMerge = MaterialButton(this).apply {
                        text = "🎬 오늘 운행 전체 통합 지도 · 동영상 (${todayRides.size}회 · ${formatDurHM(tDur)} · ${String.format(Locale.US, "%.1f", tKm)}km)"
                        textSize = 12f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        isAllCaps = false
                        backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))
                        cornerRadius = (10 * dp).toInt()
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (8 * dp).toInt() }
                        setOnClickListener {
                            openMergedWebRideMapDialog(todayStr, todayRides.map { it.id })
                        }
                    }
                    listContainer.addView(btnTodayMerge)
                }
                for ((date, dayRides) in groupedByDate) {
                    if (dayRides.size >= 2) {
                        val sortedDay = dayRides.sortedWith(compareBy<ApiClient.WebRideItem>({ it.startedAt.ifBlank { "99:99" } }, { it.id }))
                        val spanStart = sortedDay.firstOrNull { it.startedAt.isNotBlank() }?.startedAt.orEmpty()
                        val spanEnd = sortedDay.lastOrNull { it.endedAt.isNotBlank() }?.endedAt.orEmpty()
                        val dDur = dayRides.sumOf { it.durationSec }
                        val dKm = dayRides.sumOf { it.distanceKm }
                        val dOrders = dayRides.sumOf { it.completedOrders }
                        val dCall = dayRides.sumOf { it.waitCallSec }
                        val dCook = dayRides.sumOf { it.waitCookSec }
                        val dDeliv = dayRides.sumOf { it.deliveringSec }
                        addListCard(
                            title = "🎬 $date 전체 통합 (${dayRides.size}회 · $spanStart~$spanEnd · ${formatDurHM(dDur)})",
                            rightText = "${String.format(Locale.US, "%.1f", dKm)}km · 🎬",
                            rightColor = "#A78BFA",
                            subtitle = "당일 합산 · 완료 ${dOrders}건 · 콜대기 ${formatDurHM(dCall)} · 조리 ${formatDurHM(dCook)} · 배달 ${formatDurHM(dDeliv)} (탭→통합 동영상)",
                            onClick = { openMergedWebRideMapDialog(date, dayRides.map { it.id }) }
                        )
                    }
                    for (r in dayRides) {
                        val timeSpan = if (r.startedAt.isNotBlank()) "${r.startedAt}~${r.endedAt}" else ""
                        addListCard(
                            title = "${r.workDate} $timeSpan · ${formatDurHM(r.durationSec)}",
                            rightText = "${String.format(Locale.US, "%.1f", r.distanceKm)}km · 🗺️",
                            rightColor = "#34D399",
                            subtitle = "완료 ${r.completedOrders}건 · 콜대기 ${formatDurHM(r.waitCallSec)} · 조리대기 ${formatDurHM(r.waitCookSec)} · 배달중 ${formatDurHM(r.deliveringSec)} (탭→동선 지도)",
                            onClick = { openWebRideMapDialog(r.id) }
                        )
                    }
                }
            }
            DashTab.CALENDAR -> Unit
        }
    }

    private fun fetchCalendarMonthAsync(force: Boolean = false) {
        if (!store.isLoggedIn()) return
        if (!force && calendarMonthData != null) {
            renderCalendarGrid(calendarMonthData!!)
            return
        }
        tvCalMonth.text = "${calendarMonth.year}년 ${calendarMonth.monthValue}월"
        tvCalSummary.text = "☁️ 월간 수익 달력을 불러오는 중..."

        val startStr = calendarMonth.atDay(1).toString()
        val endStr = calendarMonth.atEndOfMonth().toString()
        val serverUrl = store.getServerUrl()
        val token = store.getWebhookToken()

        ioExecutor.execute {
            val res = ApiClient.fetchDashboard(serverUrl, token, startStr, endStr)
            runOnUiThread {
                when (res) {
                    is ApiClient.DashboardResult.Ok -> {
                        calendarMonthData = res.data
                        renderCalendarGrid(res.data)
                    }
                    is ApiClient.DashboardResult.AuthError -> tvCalSummary.text = "⚠️ ${res.message}"
                    is ApiClient.DashboardResult.Error -> tvCalSummary.text = "⚠️ ${res.message}"
                }
            }
        }
    }

    private fun renderCalendarGrid(d: ApiClient.WebDashboardData) {
        val dp = resources.displayMetrics.density
        tvCalMonth.text = "${calendarMonth.year}년 ${calendarMonth.monthValue}월"
        val monthNetReal = d.totalNet - d.fuelCost - d.maintCost
        tvCalSummary.text = "월 실순이익 ${fmtWon(monthNetReal)}원 · ${d.totalDeliveries}건 · 주유·정비 -${fmtWon(d.fuelCost + d.maintCost)}원 (날짜 탭→상세)"

        val earnByDate = HashMap<String, Pair<Long, Int>>()
        for (b in d.daily) {
            earnByDate[b.workDate] = b.totalNet to b.deliveryCount
        }
        val expByDate = HashMap<String, Long>()
        for (f in d.fuelLogs) expByDate[f.fuelDate] = (expByDate[f.fuelDate] ?: 0L) + f.totalCost
        for (m in d.maintenanceLogs) expByDate[m.serviceDate] = (expByDate[m.serviceDate] ?: 0L) + m.cost

        calendarGridContainer.removeAllViews()

        // 요일 헤더
        val headerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dowLabels = arrayOf("일", "월", "화", "수", "목", "금", "토")
        for (i in dowLabels.indices) {
            val tv = TextView(this).apply {
                text = dowLabels[i]
                gravity = Gravity.CENTER
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    when (i) {
                        0 -> Color.parseColor("#F87171")
                        6 -> Color.parseColor("#60A5FA")
                        else -> Color.parseColor("#94A3B8")
                    }
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt())
            }
            headerRow.addView(tv)
        }
        calendarGridContainer.addView(headerRow)

        val firstDay = calendarMonth.atDay(1)
        val startOffset = firstDay.dayOfWeek.value % 7 // Sun=0..Sat=6
        val daysInMonth = calendarMonth.lengthOfMonth()
        val totalCells = ((startOffset + daysInMonth + 6) / 7) * 7
        val today = LocalDate.now()

        var row: LinearLayout? = null
        for (cell in 0 until totalCells) {
            if (cell % 7 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3 * dp).toInt() }
                }
                calendarGridContainer.addView(row)
            }
            val dayNum = cell - startOffset + 1
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(0, (54 * dp).toInt(), 1f).apply {
                    setMargins((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
                }
            }
            if (dayNum in 1..daysInMonth) {
                val dateObj = calendarMonth.atDay(dayNum)
                val dateKey = dateObj.toString()
                val earnPair = earnByDate[dateKey]
                val exp = expByDate[dateKey] ?: 0L
                val netDay = (earnPair?.first ?: 0L) - exp
                val cnt = earnPair?.second ?: 0

                val isToday = dateObj == today
                box.setBackgroundColor(
                    Color.parseColor(
                        when {
                            isToday -> "#1E3A5F"
                            cnt > 0 || exp > 0L -> "#0F1D36"
                            else -> "#0B1120"
                        }
                    )
                )

                val tvDay = TextView(this).apply {
                    text = dayNum.toString()
                    textSize = 11f
                    setTypeface(null, if (isToday) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(
                        when {
                            isToday -> Color.parseColor("#38BDF8")
                            cell % 7 == 0 -> Color.parseColor("#FCA5A5")
                            cell % 7 == 6 -> Color.parseColor("#93C5FD")
                            else -> Color.parseColor("#CBD5E1")
                        }
                    )
                }
                box.addView(tvDay)

                if (cnt > 0 || exp > 0L) {
                    val tvAmt = TextView(this).apply {
                        text = fmtCompactWon(netDay)
                        textSize = 9.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(if (netDay >= 0L) "#34D399" else "#F87171"))
                    }
                    box.addView(tvAmt)
                    if (cnt > 0) {
                        val tvCnt = TextView(this).apply {
                            text = "${cnt}건"
                            textSize = 8.5f
                            setTextColor(Color.parseColor("#94A3B8"))
                        }
                        box.addView(tvCnt)
                    }
                }

                box.setOnClickListener {
                    selectedDay = dateObj
                    currentTab = DashTab.EARNINGS
                    calendarSection.visibility = View.GONE
                    listSection.visibility = View.VISIBLE
                    selectPeriod(PeriodFilter.SINGLE_DAY)
                }
            }
            row?.addView(box)
        }
    }

    private fun addEmptyCard(msg: String) {
        val dp = resources.displayMetrics.density
        val tv = TextView(this).apply {
            text = msg
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12.5f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#131C31"))
            setPadding((14 * dp).toInt(), (18 * dp).toInt(), (14 * dp).toInt(), (18 * dp).toInt())
        }
        listContainer.addView(tv)
    }

    private fun addListCard(
        title: String,
        rightText: String,
        rightColor: String,
        subtitle: String,
        onClick: (() -> Unit)? = null
    ) {
        val dp = resources.displayMetrics.density
        val card = MaterialCardView(this).apply {
            setCardBackgroundColor(Color.parseColor("#131C31"))
            radius = 12 * dp
            strokeColor = Color.parseColor("#273552")
            strokeWidth = (1 * dp).toInt().coerceAtLeast(1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (7 * dp).toInt() }
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvRight = TextView(this).apply {
            text = rightText
            setTextColor(Color.parseColor(rightColor))
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
        }
        row.addView(tvTitle)
        row.addView(tvRight)
        inner.addView(row)

        if (subtitle.isNotBlank()) {
            val tvSub = TextView(this).apply {
                text = subtitle
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11.5f
                setPadding(0, (3 * dp).toInt(), 0, 0)
            }
            inner.addView(tvSub)
        }
        card.addView(inner)
        listContainer.addView(card)
    }

    private fun openWebRideMapDialog(rideId: Long) {
        toast("운행 동선 지도를 불러오는 중...")
        val url = store.getServerUrl()
        val tok = store.getWebhookToken()
        ioExecutor.execute {
            val detail = ApiClient.fetchRideDetail(url, tok, rideId)
            runOnUiThread {
                if (detail == null) {
                    toast("운행 동선 데이터를 불러오지 못했습니다.")
                    return@runOnUiThread
                }
                showWebRideMapDialog(detail)
            }
        }
    }

    private fun openMergedWebRideMapDialog(workDate: String, fallbackRideIds: List<Long>) {
        toast("$workDate 전체 운행 동선을 통합하는 중...")
        val url = store.getServerUrl()
        val tok = store.getWebhookToken()
        ioExecutor.execute {
            val list = ApiClient.fetchRidesByDate(url, tok, workDate, fallbackRideIds)
            runOnUiThread {
                if (list.isEmpty()) {
                    toast("통합할 운행 동선 데이터를 불러오지 못했습니다.")
                    return@runOnUiThread
                }
                val merged = RiderRouteVideoExporter.mergeDailyDetails(list)
                showWebRideMapDialog(merged)
            }
        }
    }

    private fun showWebRideMapDialog(d: ApiClient.WebRideDetail) {
        val dp = resources.displayMetrics.density
        val pad = (14 * dp).toInt()
        val durStr = formatDurHM(d.durationSec)
        val dispOrders = if (d.dayDeliveries > 0) d.dayDeliveries else d.completedOrders
        val sameDayRides = if (d.mergedCount <= 1) {
            currentDashData?.rides?.filter { it.workDate == d.workDate }.orEmpty()
        } else {
            emptyList()
        }
        var dialogRef: AlertDialog? = null

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(pad, pad, pad, pad)
        }

        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#131C31"))
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val mergeTag = if (d.mergedCount > 1) " (${d.mergedCount}회 통합)" else ""
        heroCard.addView(TextView(this).apply {
            text = "${d.workDate}$mergeTag · ${d.startedAt} ~ ${d.endedAt} · $durStr"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        val payPart = if (d.dayNet > 0L) " · ${fmtWon(d.dayNet)}원" else ""
        heroCard.addView(TextView(this).apply {
            text = "${dispOrders}건$payPart"
            setTextColor(Color.parseColor("#FACC15"))
            textSize = 18.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, (3 * dp).toInt(), 0, (2 * dp).toInt())
        })
        heroCard.addView(TextView(this).apply {
            text = "${String.format(Locale.US, "%.1f", d.distanceKm)}km · 콜대기 ${formatDurHM(d.waitCallSec)} · 조리대기 ${formatDurHM(d.waitCookSec)} · 배달 ${formatDurHM(d.deliveringSec)}"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            gravity = Gravity.CENTER
        })
        box.addView(heroCard)

        if (d.mergedCount <= 1 && sameDayRides.size >= 2) {
            val btnMergeDay = MaterialButton(this).apply {
                text = "🔗 ${d.workDate} 전체 ${sameDayRides.size}회 하나로 통합 보기 · 동영상"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                isAllCaps = false
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#4F46E5"))
                cornerRadius = (10 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * dp).toInt() }
                setOnClickListener {
                    dialogRef?.dismiss()
                    openMergedWebRideMapDialog(d.workDate, sameDayRides.map { it.id })
                }
            }
            box.addView(btnMergeDay)
        }

        val mapView = RiderRouteMapView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (340 * dp).toInt()
            ).apply { topMargin = (8 * dp).toInt() }
            setTileServer(store.getServerUrl(), store.getWebhookToken())
            setRouteData(d.trackJson, d.eventsJson, d.waitCallSec, d.waitCookSec, d.deliveringSec)
        }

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
        val headerTop = "${d.workDate} · ${d.startedAt} ~ ${d.endedAt} · $durStr"
        val countText = "${dispOrders}건"
        val payOnlyText = if (d.dayNet > 0L) "${fmtWon(d.dayNet)}원" else ""
        val metaLine = "${String.format(Locale.US, "%.1f", d.distanceKm)}km · 콜대기 ${formatDurHM(d.waitCallSec)} · 조리대기 ${formatDurHM(d.waitCookSec)} · 배달 ${formatDurHM(d.deliveringSec)}"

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

        val btnSaveImg = MaterialButton(this).apply {
            text = "📸 이미지 (PNG)"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            cornerRadius = (10 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = (5 * dp).toInt()
            }
        }
        val btnSaveVid = MaterialButton(this).apply {
            text = "🎬 동영상 (MP4)"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))
            cornerRadius = (10 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = (5 * dp).toInt()
            }
        }

        btnSaveImg.setOnClickListener {
            btnSaveImg.isEnabled = false
            btnSaveVid.isEnabled = false
            tvExportStatus.visibility = View.VISIBLE
            tvExportStatus.text = "🖼️ 고화질 PNG(1080p) 이미지 생성 중..."
            val sUrl = store.getServerUrl()
            val sTok = store.getWebhookToken()
            val selIdx = mapView.getCurrentSelectedMarkerIdx()
            ioExecutor.execute {
                val res = RiderRouteVideoExporter.exportImageToGallery(
                    context = applicationContext,
                    detail = d,
                    serverUrl = sUrl,
                    bearerToken = sTok,
                    selectedMarkerIdx = selIdx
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
            val sTok = store.getWebhookToken()
            ioExecutor.execute {
                val res = RiderRouteVideoExporter.exportToGallery(
                    context = applicationContext,
                    detail = d,
                    serverUrl = sUrl,
                    bearerToken = sTok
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

        dialogRef = AlertDialog.Builder(this)
            .setView(box)
            .setPositiveButton("닫기", null)
            .show()
    }

    private fun saveRouteBitmapToGallery(bitmap: Bitmap, workDate: String, onDone: () -> Unit) {
        val ts = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val safeDate = workDate.replace(Regex("[^0-9\\-]"), "").ifBlank { "ride" }
        val fileName = "delivery-route-${safeDate}-${ts}.png"
        ioExecutor.execute {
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

    // ── 빠른 서버 등록 팝업 (+ 수익 / + 미션 / + 주유 / + 정비) ──

    private fun showQuickAddEarningChooser() {
        if (!store.isLoggedIn()) {
            toast("먼저 ⚙️ 설정에서 웹 계정에 로그인해 주세요.")
            showPage(Page.DELIVERY_SETTINGS)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("수익 빠르게 등록 (웹 서버 저장)")
            .setItems(arrayOf("📦 배달 수익 직접 등록", "🏆 미션보상금 등록")) { _, which ->
                if (which == 0) showAddEarningDialog() else showAddMissionDialog()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showQuickAddExpenseChooser() {
        if (!store.isLoggedIn()) {
            toast("먼저 ⚙️ 설정에서 웹 계정에 로그인해 주세요.")
            showPage(Page.DELIVERY_SETTINGS)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("지출 빠르게 등록 (웹 서버 저장)")
            .setItems(arrayOf("⛽ 주유 내역 등록", "🔧 정비 이력 등록")) { _, which ->
                if (which == 0) showAddFuelDialog() else showAddMaintDialog()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAddEarningDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbBaemin = RadioButton(this).apply { text = "배민"; isChecked = true }
        val rbCoupang = RadioButton(this).apply { text = "쿠팡" }
        rg.addView(rbBaemin); rg.addView(rbCoupang)
        val etDate = EditText(this).apply {
            hint = "날짜 (YYYY-MM-DD)"
            setText(if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay.toString() else LocalDate.now().toString())
        }
        val etCount = EditText(this).apply { hint = "배달 건수 (예: 15)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etBase = EditText(this).apply { hint = "배달료 금액 (원)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etPromo = EditText(this).apply { hint = "프로모션·미션 수당 (선택, 원)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etMemo = EditText(this).apply { hint = "메모 (선택)" }
        box.addView(rg); box.addView(etDate); box.addView(etCount); box.addView(etBase); box.addView(etPromo); box.addView(etMemo)

        AlertDialog.Builder(this)
            .setTitle("📦 배달 수익 등록")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val date = etDate.text.toString().trim()
                val cnt = etCount.text.toString().trim().toIntOrNull() ?: 0
                val base = etBase.text.toString().trim().toLongOrNull() ?: 0L
                val promo = etPromo.text.toString().trim().toLongOrNull() ?: 0L
                if (base <= 0L && promo <= 0L) {
                    toast("금액을 입력해 주세요.")
                    return@setPositiveButton
                }
                val payload = JSONObject().apply {
                    put("work_date", date)
                    put("platform", if (rbCoupang.isChecked) "coupang" else "baemin")
                    put("delivery_count", cnt)
                    put("base_pay", base)
                    put("promo_pay", promo)
                    put("deduction", 0)
                    put("work_minutes", 0)
                    put("memo", etMemo.text.toString().trim().ifBlank { "앱 수동 등록" })
                }.toString()
                postQuickWebhook("/api/webhook/earning", payload, "수익을 웹 서버에 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAddMissionDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbBaemin = RadioButton(this).apply { text = "배민"; isChecked = true }
        val rbCoupang = RadioButton(this).apply { text = "쿠팡" }
        rg.addView(rbBaemin); rg.addView(rbCoupang)
        val etDate = EditText(this).apply {
            hint = "날짜 (YYYY-MM-DD)"
            setText(if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay.toString() else LocalDate.now().toString())
        }
        val etAmount = EditText(this).apply { hint = "미션 보상금 (100원 단위, 원)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etTitle = EditText(this).apply { hint = "미션 이름 (예: 피크타임 미션)" }
        box.addView(rg); box.addView(etDate); box.addView(etAmount); box.addView(etTitle)

        AlertDialog.Builder(this)
            .setTitle("🏆 미션보상금 등록")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val date = etDate.text.toString().trim()
                val amount = etAmount.text.toString().trim().toLongOrNull() ?: 0L
                val title = etTitle.text.toString().trim().ifBlank { "미션 보상금" }
                if (amount < 1000L || amount % 100L != 0L) {
                    toast("미션 금액은 1,000원 이상 100원 단위로 입력해 주세요.")
                    return@setPositiveButton
                }
                val platform = if (rbCoupang.isChecked) "coupang" else "baemin"
                val item = JSONObject().apply {
                    put("platform", platform)
                    put("work_date", date)
                    put("amount", amount)
                    put("title", title)
                    put("claim_key", "manual|$platform|$date|$amount|${System.currentTimeMillis()}")
                    put("source", "manual_app")
                }
                val payload = JSONObject().put("items", JSONArray().put(item)).toString()
                postQuickWebhook("/api/webhook/mission", payload, "미션보상금을 웹 서버에 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAddFuelDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etDate = EditText(this).apply {
            hint = "날짜 (YYYY-MM-DD)"
            setText(if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay.toString() else LocalDate.now().toString())
        }
        val etStation = EditText(this).apply { hint = "주유소 이름 (예: SK셀프주유소)" }
        val etCost = EditText(this).apply { hint = "주유 금액 (원)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etMemo = EditText(this).apply { hint = "메모 (선택)" }
        box.addView(etDate); box.addView(etStation); box.addView(etCost); box.addView(etMemo)

        AlertDialog.Builder(this)
            .setTitle("⛽ 주유 내역 등록")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val cost = etCost.text.toString().trim().toLongOrNull() ?: 0L
                if (cost <= 0L) {
                    toast("주유 금액을 입력해 주세요.")
                    return@setPositiveButton
                }
                val payload = JSONObject().apply {
                    put("fuel_date", etDate.text.toString().trim())
                    put("station_name", etStation.text.toString().trim().ifBlank { "주유소" })
                    put("fuel_type", "휘발유")
                    put("total_cost", cost)
                    put("memo", etMemo.text.toString().trim().ifBlank { "앱 수동 등록" })
                    put("force", true)
                }.toString()
                postQuickWebhook("/api/webhook/fuel-entry", payload, "주유 내역을 웹 서버에 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showAddMaintDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etDate = EditText(this).apply {
            hint = "정비 날짜 (YYYY-MM-DD)"
            setText(if (currentPeriod == PeriodFilter.SINGLE_DAY) selectedDay.toString() else LocalDate.now().toString())
        }
        val etCategory = EditText(this).apply { hint = "분류 (예: 엔진오일, 브레이크, 타이어)"; setText("엔진오일") }
        val etItem = EditText(this).apply { hint = "정비 항목 (예: 엔진오일 교체)" }
        val etCost = EditText(this).apply { hint = "비용 (원)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etOdo = EditText(this).apply {
            hint = "현재 주행거리 km (선택)"
            inputType = InputType.TYPE_CLASS_NUMBER
            currentDashData?.estimatedOdometer?.takeIf { it > 0L }?.let { setText(it.toString()) }
        }
        val etNext = EditText(this).apply { hint = "다음 교체 예정 km (선택)"; inputType = InputType.TYPE_CLASS_NUMBER }
        box.addView(etDate); box.addView(etCategory); box.addView(etItem); box.addView(etCost); box.addView(etOdo); box.addView(etNext)

        AlertDialog.Builder(this)
            .setTitle("🔧 정비 이력 등록")
            .setView(box)
            .setPositiveButton("저장") { _, _ ->
                val item = etItem.text.toString().trim()
                val cost = etCost.text.toString().trim().toLongOrNull() ?: 0L
                if (item.isBlank()) {
                    toast("정비 항목명을 입력해 주세요.")
                    return@setPositiveButton
                }
                val payload = JSONObject().apply {
                    put("service_date", etDate.text.toString().trim())
                    put("category", etCategory.text.toString().trim().ifBlank { "정비" })
                    put("item_name", item)
                    put("cost", cost)
                    put("odometer", etOdo.text.toString().trim().toLongOrNull() ?: 0L)
                    put("next_due_km", etNext.text.toString().trim().toLongOrNull() ?: 0L)
                }.toString()
                postQuickWebhook("/api/webhook/maintenance", payload, "정비 이력을 웹 서버에 저장했습니다.")
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun postQuickWebhook(endpoint: String, payloadJson: String, okMsg: String) {
        ioExecutor.execute {
            val res = ApiClient.sendWebhook(store.getServerUrl(), endpoint, store.getWebhookToken(), payloadJson)
            runOnUiThread {
                when (res) {
                    is WebhookSendResult.Sent -> {
                        toast(okMsg)
                        calendarMonthData = null
                        fetchDashboardAsync(force = true)
                    }
                    is WebhookSendResult.AuthFailed -> toast(res.message)
                    is WebhookSendResult.BadPayload -> toast(res.message)
                    is WebhookSendResult.RetryableFailure -> toast("전송 실패: ${res.message}")
                }
            }
        }
    }

    // ── 기존 계정 · 접근성 · 로그 · 메일 · 운행 기능 ──────────

    private fun openWebmail() {
        val url = store.getMailServerUrl().trimEnd('/') + "/inbox"
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun openDeliveryWeb() {
        val url = store.getServerUrl()
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun refreshDeliveryUi() {
        val loggedIn = store.isLoggedIn()
        loginContainer.visibility = if (loggedIn) View.GONE else View.VISIBLE
        dashboardContainer.visibility = if (loggedIn) View.VISIBLE else View.GONE

        if (!loggedIn) {
            if (inputServerUrl.text.isNullOrBlank()) {
                inputServerUrl.setText(store.getServerUrl())
            }
            txtHomeDeliveryStatus.text = "미로그인 · 아래 버튼으로 배달 계정에 로그인하세요"
            txtHomeDeliverySub.text = "로그인 후 수익·주유·운행 기록이 웹 대시보드와 자동 연동됩니다."
            btnOpenDeliverySettings.text = "배달 계정 로그인"
            return
        }

        val vehicleLabel = if (store.getVehicleType() == "car") "자동차" else "오토바이"
        val listenerOk = isNotificationServiceEnabled()
        val pendingCount = db.pendingCount()

        txtHomeDeliveryStatus.text = "계정: ${store.getUsername()} · $vehicleLabel 모드"
        txtHomeDeliverySub.text = "알림 권한: ${if (listenerOk) "허용됨" else "미허용"} · 미전송 대기열: ${pendingCount}건"
        btnOpenDeliverySettings.text = "계정·주유 설정"

        txtUserBadge.text = "로그인 계정: ${store.getUsername()} (Keystore 암호화 활성)"
        syncVehicleRadioUi()
        txtListenerStatus.text = if (listenerOk) {
            "알림 접근 권한: 허용됨 (주유·정산 자동 감지 중)"
        } else {
            "알림 접근 권한: 미허용 (아래 버튼으로 허용해 주세요)"
        }
        txtQueueStatus.text = "미전송 대기열: ${pendingCount}건 (서버 꺼짐 시 2시간 주기 재전송)"
    }

    private fun refreshSyncLogsUi() {
        val pendingCount = db.pendingCount()
        val allLogs = db.listRecentLogs(category = "", limit = 500)
        val logs = if (selectedLogFilter.isBlank()) allLogs else db.listRecentLogs(category = selectedLogFilter, limit = 200)
        val cycles = allLogs.filter { it.category == "사이클" }
        val pickups = allLogs.filter { it.category == "픽업" && it.cookWaitSec > 0L }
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

        btnOpenSyncLogs.text = if (pendingCount > 0) {
            "콜·사이클 분석 (대기 ${pendingCount}건)"
        } else {
            "콜·사이클 분석 (${allLogs.size}건)"
        }
        txtLogsCycleSummary.text = if (cycCount > 0) {
            val feePart = if (cycFee > 0L) " · 합계 ${fmtWon(cycFee)}원" else ""
            val effParts = mutableListOf<String>()
            if (wonPerKm > 0L) effParts.add("${fmtWon(wonPerKm)}원/km")
            if (hourlyWage > 0L) effParts.add("시급 ${fmtWon(hourlyWage)}원")
            if (avgCookSec > 0L) effParts.add("조리 ${formatDurHMS(avgCookSec)}")
            val line3 = if (effParts.isNotEmpty()) "\n${effParts.joinToString(" · ")}" else ""
            "📊 사이클 ${cycCount}회 (총 ${cycOrders}건)$feePart\n" +
                "평균 ${String.format(Locale.US, "%.1f", avgKm)}km (누적 ${String.format(Locale.US, "%.1f", cycKm)}km) · 평균 ${formatDurHMS(avgSec)} · 건당 ${formatDurHMS(perOrderSec)}$line3"
        } else {
            "📊 완료 사이클 0회 · 운행 시 콜수락·픽업·완료·사이클 기록이 웹(📊 콜·사이클 분석)과 폰에 자동 정리됩니다."
        }
        val filterPairs = listOf(
            btnLogFilterAll to "",
            btnLogFilterCycle to "사이클",
            btnLogFilterRide to "완료",
            btnLogFilterSync to "픽업"
        )
        for ((btn, key) in filterPairs) {
            btn.backgroundTintList = ColorStateList.valueOf(
                Color.parseColor(if (selectedLogFilter == key) "#0284C7" else "#334155")
            )
        }
        txtLogsQueueInfo.text = "분석 기록 ${allLogs.size}건 (최대 1,000건) · 미전송 대기열 ${pendingCount}건"
        txtSyncLogs.text = if (logs.isEmpty()) {
            "조회된 콜·픽업·완료·사이클 기록이 없습니다."
        } else {
            logs.take(120).joinToString("\n\n") { entry ->
                val shortTs = if (entry.createdAt.length >= 16) entry.createdAt.substring(5, 16) else entry.createdAt
                val catIcon = when (entry.category) {
                    "사이클" -> "🔄 사이클"
                    "완료" -> "✅ 완료"
                    "픽업" -> "🍳 픽업"
                    "콜수락" -> "📞 콜수락"
                    "금액차이" -> "🚨 금액차이"
                    else -> entry.category
                }
                val headParts = mutableListOf(catIcon)
                if (entry.platform.isNotBlank()) headParts.add(entry.platform)
                if (entry.feeWon > 0) headParts.add("${fmtWon(entry.feeWon.toLong())}원")
                else if (entry.expectedFeeWon > 0) headParts.add("제시 ${fmtWon(entry.expectedFeeWon.toLong())}원")

                val metrics = mutableListOf<String>()
                if (entry.category == "사이클" && entry.cycleSeq > 0) metrics.add("#${entry.cycleSeq}(${entry.cycleOrders}건)")
                if (entry.cycleDistanceKm > 0.01) metrics.add(String.format(Locale.US, "%.1fkm", entry.cycleDistanceKm))
                if (entry.cycleDurationSec > 0L) metrics.add(formatDurHMS(entry.cycleDurationSec))
                if ((entry.category == "픽업" || entry.category == "사이클") && entry.cookWaitSec > 0L) metrics.add("조리 ${formatDurHMS(entry.cookWaitSec)}")
                if (entry.startClock.isNotBlank() && entry.endClock.isNotBlank()) metrics.add("${entry.startClock}~${entry.endClock}")
                if (entry.feeWon > 0 && entry.cycleDistanceKm >= 0.1) {
                    metrics.add("${fmtWon(Math.round(entry.feeWon / entry.cycleDistanceKm))}원/km")
                }
                if (entry.feeWon > 0 && entry.cycleDurationSec >= 60L) {
                    metrics.add("시급 ${fmtWon((entry.feeWon.toLong() * 3600L) / entry.cycleDurationSec)}원")
                }
                val extra = listOfNotNull(
                    entry.storeName.takeIf { it.isNotBlank() },
                    entry.orderCode.takeIf { it.isNotBlank() }?.let { "#$it" }
                ).joinToString(" ")
                val body = buildString {
                    if (metrics.isNotEmpty()) append(metrics.joinToString(" · "))
                    if (extra.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(extra)
                    } else if (isEmpty() || entry.category == "금액차이") {
                        if (isNotEmpty()) append("\n")
                        append(entry.message)
                    }
                    if (entry.feeWon > 0 && entry.expectedFeeWon > 0 && entry.feeWon != entry.expectedFeeWon) {
                        val diff = entry.feeWon - entry.expectedFeeWon
                        val sign = if (diff > 0) "+" else ""
                        append(" (제시 대비 ${sign}${fmtWon(diff.toLong())}원)")
                    }
                }
                "[$shortTs] ${headParts.joinToString(" · ")}\n$body"
            }
        }
    }

    private fun exportActivityLogsCsvToUri(uri: Uri) {
        val filter = selectedLogFilter
        ioExecutor.execute {
            val res = runCatching {
                val csv = db.buildActivityLogsCsv(filter)
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(csv.toByteArray(Charsets.UTF_8))
                } ?: error("파일 쓰기 스트림을 열 수 없습니다.")
            }
            runOnUiThread {
                if (res.isSuccess) {
                    toast("✅ 활동로그 분석용 CSV를 저장했습니다.")
                } else {
                    toast("❌ CSV 저장 실패: ${res.exceptionOrNull()?.message}")
                }
            }
        }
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

    private fun handleLogin() {
        val url = inputServerUrl.text.toString().trim()
        val username = inputUsername.text.toString().trim()
        val password = inputPassword.text.toString()

        if (username.isBlank() || password.isBlank()) {
            showLoginError("아이디와 비밀번호를 입력해 주세요.")
            return
        }

        btnLogin.isEnabled = false
        txtLoginStatus.visibility = View.GONE

        ioExecutor.execute {
            val result = ApiClient.login(url, username, password)
            runOnUiThread {
                btnLogin.isEnabled = true
                when (result) {
                    is LoginResult.Success -> {
                        store.saveSession(url, result.username, result.sessionCookie, result.webhookToken)
                        inputPassword.setText("")
                        toast("보안 로그인 완료! 실시간 수익을 불러옵니다.")
                        currentDashData = null
                        calendarMonthData = null
                        showPage(Page.HOME)
                        fetchDashboardAsync(force = true)
                    }
                    is LoginResult.Error -> showLoginError(result.message)
                }
            }
        }
    }

    private fun handleRetryNow() {
        toast("대기열 전송을 확인 중입니다...")
        ioExecutor.execute {
            val outcome = RetryWorker.drainQueue(applicationContext)
            runOnUiThread {
                val msg = when {
                    outcome.serverOffline -> "서버가 꺼져 있어 전송하지 못했습니다."
                    outcome.sent > 0 -> "${outcome.sent}건 재전송 완료!"
                    outcome.remaining == 0 -> "미전송 대기열이 비어 있습니다."
                    else -> "남은 대기열: ${outcome.remaining}건"
                }
                toast(msg)
                refreshUi()
            }
        }
    }

    private fun handleLogout() {
        val url = store.getServerUrl()
        val cookie = store.getSessionCookie()
        RetryWorker.cancelPeriodic(applicationContext)
        store.clearAll()
        db.clearAll()
        currentDashData = null
        calendarMonthData = null
        ioExecutor.execute { ApiClient.logout(url, cookie) }
        toast("로그아웃 및 보안 토큰 삭제 완료")
        refreshUi()
    }

    private fun showLoginError(msg: String) {
        txtLoginStatus.text = msg
        txtLoginStatus.visibility = View.VISIBLE
    }

    private fun syncVehicleRadioUi() {
        val targetId = if (store.getVehicleType() == "car") {
            R.id.rb_vehicle_car
        } else {
            R.id.rb_vehicle_motorcycle
        }
        updatingVehicleUi = true
        if (rgVehicleType.checkedRadioButtonId != targetId) {
            rgVehicleType.check(targetId)
        }
        updatingVehicleUi = false
    }

    private fun refreshAccessibilityUi() {
        val a11yOk = isAccessibilityServiceEnabled()
        val diagOn = RiderAccessibilityService.isDiagModeEnabled(this)
        txtHomeA11yStatus.text = if (a11yOk) {
            "허용됨 · 배민·쿠팡 화면 자동 동기화 중${if (diagOn) " (덤프 ON)" else ""}"
        } else {
            "미허용 · '권한 바로가기'에서 배민·쿠팡 읽기 권한을 켜주세요"
        }
        txtA11yStatus.text = if (a11yOk) {
            "접근성 권한: 허용됨 (배민·쿠팡 화면 읽기 대기 중)"
        } else {
            "접근성 권한: 미허용 (아래 버튼으로 '배달 화면 읽기'를 켜주세요)"
        }
        val dump = RiderAccessibilityService.readDumps(this)
        txtA11yDump.text = if (dump.isBlank()) {
            "아직 읽힌 배민·쿠팡 화면 텍스트가 없습니다."
        } else {
            dump.take(3500)
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val cn = ComponentName(this, RiderAccessibilityService::class.java)
        val flat = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return flat.contains(cn.flattenToString()) || flat.contains("${packageName}/${RiderAccessibilityService::class.java.name}")
    }

    private fun isNotificationServiceEnabled(): Boolean {
        val cn = ComponentName(this, RiderNotificationService::class.java)
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(cn.flattenToString())
    }

    private fun refreshMailUi() {
        val connected = store.isMailConnected()
        mailLoginBox.visibility = if (connected) View.GONE else View.VISIBLE
        mailConnectedBox.visibility = if (connected) View.VISIBLE else View.GONE

        if (!connected) {
            if (inputMailServer.text.isNullOrBlank()) {
                inputMailServer.setText(store.getMailServerUrl())
            }
            txtHomeMailStatus.text = "미연결 · '메일 알림 설정'에서 메일 계정을 연결하세요"
            return
        }

        val mode = store.getMailAlertMode()
        val modeLabel = when (mode) {
            SecureStore.MAIL_MODE_REALTIME -> "실시간 (1~3초)"
            SecureStore.MAIL_MODE_POWERSAVE -> "초절전 (15분 주기)"
            else -> "알림 꺼짐"
        }
        txtHomeMailStatus.text = "${store.getMailEmail()} · $modeLabel"
        txtMailStatus.text = "연결됨: ${store.getMailEmail()} · $modeLabel"

        val targetId = when (mode) {
            SecureStore.MAIL_MODE_POWERSAVE -> R.id.rb_mail_powersave
            SecureStore.MAIL_MODE_OFF -> R.id.rb_mail_off
            else -> R.id.rb_mail_realtime
        }
        updatingMailModeUi = true
        if (rgMailMode.checkedRadioButtonId != targetId) {
            rgMailMode.check(targetId)
        }
        updatingMailModeUi = false
    }

    private fun handleMailConnect() {
        val url = inputMailServer.text.toString().trim()
        val user = inputMailUser.text.toString().trim()
        val pass = inputMailPass.text.toString()

        if (user.isBlank() || pass.isBlank()) {
            txtMailError.text = "메일 아이디와 비밀번호를 입력해 주세요."
            txtMailError.visibility = View.VISIBLE
            return
        }

        btnMailConnect.isEnabled = false
        txtMailError.visibility = View.GONE

        ioExecutor.execute {
            val result = MailPushClient.loginForPushToken(url, user, pass)
            runOnUiThread {
                btnMailConnect.isEnabled = true
                when (result) {
                    is MailLoginResult.Success -> {
                        store.saveMailPush(url, result.username, result.email, result.pushToken, result.cursor)
                        inputMailPass.setText("")
                        MailNotifier.applyAlertMode(this, store)
                        toast("${result.email} 메일 알림 연결 완료!")
                        refreshMailUi()
                        refreshHeaderSubtitle()
                    }
                    is MailLoginResult.Error -> {
                        txtMailError.text = result.message
                        txtMailError.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun handleMailCheckNow() {
        if (!store.isMailConnected()) return
        toast("새 메일을 확인 중입니다...")
        val serverUrl = store.getMailServerUrl()
        val token = store.getMailPushToken()
        val cursor = store.getMailCursor()

        ioExecutor.execute {
            val res = MailPushClient.pollNewMail(serverUrl, token, cursor)
            runOnUiThread {
                when {
                    res.unauthorized -> {
                        store.clearMailPush()
                        MailNotifier.applyAlertMode(this, store)
                        toast("알림 토큰이 만료되었습니다. 다시 연결해 주세요.")
                        refreshMailUi()
                    }
                    !res.ok -> toast("메일 서버에 연결할 수 없습니다.")
                    else -> {
                        if (res.cursor.isNotBlank()) store.setMailCursor(res.cursor)
                        if (res.messages.isNotEmpty()) {
                            val shown = MailNotifier.notifyNewMessages(this, serverUrl, res.messages)
                            toast("새 메일 ${shown}건 알림을 표시했습니다.")
                        } else {
                            toast("새로 도착한 메일이 없습니다.")
                        }
                    }
                }
            }
        }
    }

    private fun handleMailDisconnect() {
        val url = store.getMailServerUrl()
        val token = store.getMailPushToken()
        store.clearMailPush()
        MailNotifier.applyAlertMode(this, store)
        ioExecutor.execute { MailPushClient.revokePushToken(url, token) }
        toast("메일 알림 연결이 해제되었습니다.")
        refreshMailUi()
        refreshHeaderSubtitle()
    }

    // ── 실시간 GPS 운행 · 미니HUD · 후면단속 제어 ────────────

    private fun handleRideToggle() {
        if (RiderRideStateBus.isRunning) {
            startService(Intent(this, RiderRideService::class.java).apply {
                action = RiderRideService.ACTION_STOP
            })
            toast("운행을 종료하고 웹 대시보드로 전송합니다.")
            uiHandler.postDelayed({
                refreshUi()
                fetchDashboardAsync(force = true)
            }, 1200L)
            return
        }
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.POST_NOTIFICATIONS)
            requestLocPermLauncher.launch(perms.toTypedArray())
            return
        }
        startRiderRideService()
    }

    private fun startRiderRideService() {
        val i = Intent(this, RiderRideService::class.java).apply { action = RiderRideService.ACTION_START }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        toast("운행 시작! GPS 주행거리·콜/조리대기·후면단속 활성화")
        refreshRideCardUi()
    }

    private fun sendPhaseIntent(phase: RiderPhase) {
        val prevPhase = RiderRideStateBus.snapshot().phase
        startService(Intent(this, RiderRideService::class.java).apply {
            action = RiderRideService.ACTION_SET_PHASE
            putExtra(RiderRideService.EXTRA_PHASE, phase.name)
        })
        val extra = when {
            phase == RiderPhase.PAUSED && RiderQuickOverlayService.isEnabled(this) && RiderQuickOverlayService.isHideOnPause(this) ->
                " (오버레이 숨김)"
            prevPhase == RiderPhase.PAUSED && phase != RiderPhase.PAUSED && RiderQuickOverlayService.isEnabled(this) && RiderQuickOverlayService.isHideOnPause(this) ->
                " (오버레이 복귀)"
            else -> ""
        }
        toast("상태 변경: ${phase.label}$extra")
        refreshRideCardUi()
    }

    private fun handleHudToggle() {
        RiderQuickOverlayService.clearHudPausedFlag()
        if (RiderFloatingHudService.isShowing) {
            startService(Intent(this, RiderFloatingHudService::class.java).apply {
                action = RiderFloatingHudService.ACTION_HIDE
            })
            toast("미니 HUD를 껐습니다.")
            refreshRideCardUi()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("다른 앱 위에 표시 권한 필요")
                .setMessage("배민·쿠팡 앱 위에 미니 수익·시급 HUD를 띄우려면 '다른 앱 위에 표시' 권한을 허용해 주세요.")
                .setPositiveButton("권한 설정 열기") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("취소", null)
                .show()
            return
        }
        startService(Intent(this, RiderFloatingHudService::class.java).apply {
            action = RiderFloatingHudService.ACTION_SHOW
        })
        toast("미니 HUD를 켰습니다. 드래그로 이동할 수 있습니다.")
        refreshRideCardUi()
    }

    private fun handleCameraButtonClick() {
        if (RiderRideService.isReportingCamera30s) {
            startService(Intent(this, RiderRideService::class.java).apply {
                action = RiderRideService.ACTION_CANCEL_CAMERA_REPORT
            })
            refreshRideCardUi()
            return
        }
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            pendingCameraReportAfterPerm = true
            val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.POST_NOTIFICATIONS)
            requestLocPermLauncher.launch(perms.toTypedArray())
            return
        }
        startRiderCameraReportWith30sGps()
    }

    private fun startRiderCameraReportWith30sGps() {
        val i = Intent(this, RiderRideService::class.java).apply {
            action = RiderRideService.ACTION_REPORT_CAMERA
        }
        if (!RiderRideStateBus.isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i)
        } else {
            startService(i)
        }
        refreshRideCardUi()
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
                        refreshRideCardUi()
                        refreshCameraSettingsSummary()
                    }
                } else {
                    showCameraListDialog()
                }
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun showCameraHubDialog() {
        val dp = resources.displayMetrics.density
        val count = db.countRearCameras()
        val alertOn = store.isCameraAlertEnabled()
        val radius = store.getCameraAlertRadiusM()
        val latestUserCam = db.getLatestUserRearCamera()

        val scroll = android.widget.ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            val p = (16 * dp).toInt()
            setPadding(p, p, p, (10 * dp).toInt())
        }
        scroll.addView(box)

        box.addView(TextView(this).apply {
            text = "📷 후면단속 DB · CSV · 음성 설정"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = "등록 ${count}개 · 음성 경고 ${if (alertOn) "전방 ${radius}m" else "꺼짐"}"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
        })

        var dlg: AlertDialog? = null
        fun makeCardBtn(label: String, bgHex: String, borderHex: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                val hp = (14 * dp).toInt()
                val vp = (12 * dp).toInt()
                setPadding(hp, vp, hp, vp)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 11f * dp
                    setColor(Color.parseColor(bgHex))
                    setStroke((1.5f * dp).toInt().coerceAtLeast(2), Color.parseColor(borderHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * dp).toInt()
                }
                setOnClickListener { onClick() }
            }
        }

        if (latestUserCam != null) {
            box.addView(makeCardBtn("↩️ 방금 제보 취소 (${latestUserCam.roadName.take(18)})", "#B91C1C", "#F87171") {
                dlg?.dismiss()
                deleteCameraBothLocalAndServer(latestUserCam) {
                    toast("방금 제보한 단속 지점을 삭제했습니다.")
                    refreshRideCardUi()
                    refreshCameraSettingsSummary()
                }
            })
        }
        box.addView(makeCardBtn("📋 등록 지점 보기 · 삭제 (${count}개)", "#1E293B", "#64748B") {
            dlg?.dismiss()
            showCameraListDialog()
        })
        box.addView(makeCardBtn("☁️ 웹 서버 공유 후면단속 DB 동기화", "#1D4ED8", "#60A5FA") {
            dlg?.dismiss()
            ioExecutor.execute {
                val (_, msg) = ApiClient.pullSharedCameras(store.getServerUrl(), store.getWebhookToken(), db)
                if (RiderRideStateBus.isRunning) {
                    startService(Intent(this, RiderRideService::class.java).apply { action = RiderRideService.ACTION_RELOAD_CAMERAS })
                }
                runOnUiThread {
                    toast(msg)
                    refreshRideCardUi()
                    refreshCameraSettingsSummary()
                }
            }
        })
        box.addView(makeCardBtn("📂 공공데이터포털 무인단속 CSV 가져오기", "#0F766E", "#2DD4BF") {
            dlg?.dismiss()
            openCameraCsvLauncher.launch(arrayOf("text/*", "application/octet-stream"))
        })
        box.addView(makeCardBtn(
            if (alertOn) "🔊 TTS 음성 경고: ON (${radius}m) → 끄기" else "🔇 TTS 음성 경고: OFF → 켜기",
            if (alertOn) "#B45309" else "#334155",
            if (alertOn) "#FBBF24" else "#64748B"
        ) {
            store.setCameraAlertEnabled(!alertOn)
            toast("후면단속 TTS 경고: ${if (!alertOn) "ON" else "OFF"}")
            refreshRideCardUi()
            refreshCameraSettingsSummary()
            dlg?.dismiss()
            showCameraHubDialog()
        })
        box.addView(makeCardBtn("📏 경고 거리 변경 (현재 ${radius}m → 100/200/300/500m)", "#0369A1", "#38BDF8") {
            val next = when (radius) { 100 -> 200; 200 -> 300; 300 -> 500; else -> 100 }
            store.setCameraAlertRadiusM(next)
            toast("후면단속 경고 거리: 전방 ${next}m")
            refreshRideCardUi()
            refreshCameraSettingsSummary()
            dlg?.dismiss()
            showCameraHubDialog()
        })

        dlg = AlertDialog.Builder(this)
            .setView(scroll)
            .setNegativeButton("닫기", null)
            .create()
        dlg.setOnDismissListener { refreshCameraSettingsSummary() }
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
            if (RiderFloatingHudService.isShowing) {
                startService(Intent(this, RiderFloatingHudService::class.java).apply {
                    action = RiderFloatingHudService.ACTION_UPDATE_ALPHA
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
            val b = Button(this).apply {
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
            .setOnDismissListener { refreshCameraSettingsSummary() }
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
        val presetButtons = ArrayList<Pair<Int, Button>>() // sec (0 = keepOpen)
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
            val b = Button(this).apply {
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
            val b = Button(this).apply {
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

        val btnTest = Button(this).apply {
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

        val btnTestMismatch = Button(this).apply {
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
            .setOnDismissListener { refreshCameraSettingsSummary() }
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
            val on = RiderQuickOverlayService.isEnabled(this)
            val mode = RiderQuickOverlayService.getDisplayMode(this)
            val snap = RiderRideStateBus.snapshot()
            tvHint.text = when {
                !on -> "꺼짐 상태입니다. 켜면 쿠팡·배민 원탭 전환과 볼륨(+/-) 버튼을 화면 위에 띄웁니다."
                RiderQuickOverlayService.isHideOnPause(this) && snap.isRunning && snap.phase == RiderPhase.PAUSED ->
                    "⏸ 현재 '휴식' 상태라 퀵 오버레이가 자동 숨김 중입니다. 콜대기·배달중으로 전환하면 다시 표시됩니다."
                mode == RiderQuickOverlayService.MODE_RIDE_ONLY && !snap.isRunning ->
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
            isChecked = RiderQuickOverlayService.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { buttonView, isChecked ->
                if (isChecked && !Settings.canDrawOverlays(this@MainActivity)) {
                    buttonView.isChecked = false
                    toast("'다른 앱 위에 표시' 권한을 먼저 허용해 주세요.")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    return@setOnCheckedChangeListener
                }
                RiderQuickOverlayService.setEnabled(this@MainActivity, isChecked)
                RiderQuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        box.addView(swMaster)
        box.addView(tvHint)
        refreshHint()

        // 표시 시점 선택
        box.addView(sectionTitle("표시 시점", "#FDE68A", 6))
        val dispRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var btnRideOnly: Button
        lateinit var btnAlways: Button
        fun styleDispButtons() {
            val isAlways = RiderQuickOverlayService.getDisplayMode(this) == RiderQuickOverlayService.MODE_ALWAYS
            btnRideOnly.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (!isAlways) "#0284C7" else "#334155"))
            btnAlways.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isAlways) "#0284C7" else "#334155"))
        }
        btnRideOnly = Button(this).apply {
            text = "🛵 운행 중 자동"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * dp).toInt() }
            setOnClickListener {
                RiderQuickOverlayService.setDisplayMode(this@MainActivity, RiderQuickOverlayService.MODE_RIDE_ONLY)
                styleDispButtons()
                RiderQuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        btnAlways = Button(this).apply {
            text = "📌 항상 표시"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                RiderQuickOverlayService.setDisplayMode(this@MainActivity, RiderQuickOverlayService.MODE_ALWAYS)
                styleDispButtons()
                RiderQuickOverlayService.syncState(this@MainActivity)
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
            isChecked = RiderQuickOverlayService.isHideOnPause(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setHideOnPause(this@MainActivity, checked)
                RiderQuickOverlayService.syncState(this@MainActivity)
                refreshHint()
            }
        }
        val cbHideHudOnPause = android.widget.CheckBox(this).apply {
            text = "⏸ 휴식 시 미니 HUD도 함께 숨김 (복귀 시 자동 재표시)"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            isChecked = RiderQuickOverlayService.isHideHudOnPause(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setHideHudOnPause(this@MainActivity, checked)
                RiderQuickOverlayService.syncState(this@MainActivity)
                refreshRideCardUi()
            }
        }
        box.addView(cbHideOnPause)
        box.addView(cbHideHudOnPause)

        // 배치 방식 선택
        box.addView(sectionTitle("배치 방식", "#7DD3FC"))
        val layRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var btnFree: Button
        lateinit var btnDock: Button
        fun styleLayButtons() {
            val isDock = RiderQuickOverlayService.getLayoutMode(this) == RiderQuickOverlayService.LAYOUT_DOCK
            btnFree.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (!isDock) "#7C3AED" else "#334155"))
            btnDock.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isDock) "#7C3AED" else "#334155"))
        }
        btnFree = Button(this).apply {
            text = "✨ 자유 배치 (개별)"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * dp).toInt() }
            setOnClickListener {
                RiderQuickOverlayService.setLayoutMode(this@MainActivity, RiderQuickOverlayService.LAYOUT_FREE)
                styleLayButtons()
                RiderQuickOverlayService.syncState(this@MainActivity)
            }
        }
        btnDock = Button(this).apply {
            text = "📦 묶음 바 (일괄)"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                RiderQuickOverlayService.setLayoutMode(this@MainActivity, RiderQuickOverlayService.LAYOUT_DOCK)
                styleLayButtons()
                RiderQuickOverlayService.syncState(this@MainActivity)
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
            isChecked = RiderQuickOverlayService.isShowCoupang(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setShowCoupang(this@MainActivity, checked)
                RiderQuickOverlayService.syncState(this@MainActivity)
            }
        }
        val cbBaemin = android.widget.CheckBox(this).apply {
            text = "배민커넥트 원탭 전환"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = RiderQuickOverlayService.isShowBaemin(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setShowBaemin(this@MainActivity, checked)
                RiderQuickOverlayService.syncState(this@MainActivity)
            }
        }
        val cbVolume = android.widget.CheckBox(this).apply {
            text = "볼륨 조절 (+ / − 버튼)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = RiderQuickOverlayService.isShowVolume(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setShowVolume(this@MainActivity, checked)
                RiderQuickOverlayService.syncState(this@MainActivity)
            }
        }
        val cbCamera = android.widget.CheckBox(this).apply {
            text = "📷 후면단속 카메라 제보 (탭: 제보 · 길게: 직전 취소)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            isChecked = RiderQuickOverlayService.isShowCamera(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setShowCamera(this@MainActivity, checked)
                RiderQuickOverlayService.syncState(this@MainActivity)
            }
        }
        box.addView(cbCoupang)
        box.addView(cbBaemin)
        box.addView(cbCamera)
        box.addView(cbVolume)

        // 다른 앱 추가 / 관리 섹션
        val tvCustomTitle = sectionTitle("추가된 다른 앱 (0/${RiderQuickOverlayService.MAX_CUSTOM_APPS}개)", "#C4B5FD")
        val customListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun refreshCustomAppRows() {
            customListBox.removeAllViews()
            val pkgs = RiderQuickOverlayService.getCustomApps(this)
            tvCustomTitle.text = "추가된 다른 앱 (${pkgs.size}/${RiderQuickOverlayService.MAX_CUSTOM_APPS}개)"
            if (pkgs.isEmpty()) {
                customListBox.addView(TextView(this).apply {
                    text = "티맵·카카오내비·네이버지도·계산기·전화 등 원하는 앱을 추가할 수 있습니다."
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 11.5f
                    setPadding(0, 0, 0, (8 * dp).toInt())
                })
            } else {
                for (pkg in pkgs) {
                    val appName = RiderQuickOverlayService.getAppDisplayName(this, pkg)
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
                    row.addView(Button(this).apply {
                        text = "삭제"
                        textSize = 11.5f
                        setTextColor(Color.WHITE)
                        minWidth = 0
                        minimumWidth = 0
                        setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                        backgroundTintList = ColorStateList.valueOf(Color.parseColor("#B91C1C"))
                        setOnClickListener {
                            RiderQuickOverlayService.removeCustomApp(this@MainActivity, pkg)
                            RiderQuickOverlayService.syncState(this@MainActivity)
                            refreshCustomAppRows()
                            refreshHint()
                        }
                    })
                    customListBox.addView(row)
                }
            }
        }
        val btnAddCustomApps = Button(this).apply {
            text = "➕ 다른 앱 추가 · 선택 (최대 ${RiderQuickOverlayService.MAX_CUSTOM_APPS}개)"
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
        lateinit var btnMusic: Button
        lateinit var btnRing: Button
        lateinit var btnNotif: Button
        fun styleVolButtons() {
            val st = RiderQuickOverlayService.getVolumeStream(this)
            btnMusic.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (st == RiderQuickOverlayService.STREAM_MUSIC) "#2563EB" else "#334155"))
            btnRing.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (st == RiderQuickOverlayService.STREAM_RING) "#2563EB" else "#334155"))
            btnNotif.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (st == RiderQuickOverlayService.STREAM_NOTIF) "#2563EB" else "#334155"))
        }
        btnMusic = Button(this).apply {
            text = "미디어"
            textSize = 12f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
            setOnClickListener {
                RiderQuickOverlayService.setVolumeStream(this@MainActivity, RiderQuickOverlayService.STREAM_MUSIC)
                styleVolButtons()
            }
        }
        btnRing = Button(this).apply {
            text = "벨소리"
            textSize = 12f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
            setOnClickListener {
                RiderQuickOverlayService.setVolumeStream(this@MainActivity, RiderQuickOverlayService.STREAM_RING)
                styleVolButtons()
            }
        }
        btnNotif = Button(this).apply {
            text = "알림음"
            textSize = 12f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                RiderQuickOverlayService.setVolumeStream(this@MainActivity, RiderQuickOverlayService.STREAM_NOTIF)
                styleVolButtons()
            }
        }
        styleVolButtons()
        volRow.addView(btnMusic)
        volRow.addView(btnRing)
        volRow.addView(btnNotif)
        box.addView(volRow)

        // 크기 슬라이더
        val curSize = RiderQuickOverlayService.getSizeDp(this)
        val tvSize = sectionTitle("버튼 크기: ${curSize}dp (40~68dp)", "#FDE68A")
        fun applySize(sz: Int) {
            val clamped = sz.coerceIn(RiderQuickOverlayService.MIN_SIZE_DP, RiderQuickOverlayService.MAX_SIZE_DP)
            RiderQuickOverlayService.setSizeDp(this, clamped)
            tvSize.text = "버튼 크기: ${clamped}dp (40~68dp)"
            RiderQuickOverlayService.syncState(this)
        }
        val seekSize = android.widget.SeekBar(this).apply {
            max = RiderQuickOverlayService.MAX_SIZE_DP - RiderQuickOverlayService.MIN_SIZE_DP
            progress = (curSize - RiderQuickOverlayService.MIN_SIZE_DP).coerceIn(0, max)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val sz = progress + RiderQuickOverlayService.MIN_SIZE_DP
                        tvSize.text = "버튼 크기: ${sz}dp (40~68dp)"
                    }
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    applySize((sb?.progress ?: 0) + RiderQuickOverlayService.MIN_SIZE_DP)
                }
            })
        }
        val sizePresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * dp).toInt(), 0, 0)
        }
        for ((lbl, sz) in listOf("작게 44" to 44, "보통 52" to 52, "크게 62" to 62)) {
            val b = Button(this).apply {
                text = lbl
                textSize = 11.5f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
                setOnClickListener {
                    seekSize.progress = (sz - RiderQuickOverlayService.MIN_SIZE_DP).coerceIn(0, seekSize.max)
                    applySize(sz)
                }
            }
            sizePresetRow.addView(b)
        }
        box.addView(tvSize)
        box.addView(seekSize)
        box.addView(sizePresetRow)

        // 불투명도 슬라이더
        val curAlpha = RiderQuickOverlayService.getAlphaPct(this)
        val tvAlpha = sectionTitle("불투명도: ${curAlpha}% (낮을수록 투명)", "#7DD3FC")
        fun applyAlpha(pct: Int) {
            val clamped = pct.coerceIn(RiderQuickOverlayService.MIN_ALPHA_PCT, RiderQuickOverlayService.MAX_ALPHA_PCT)
            RiderQuickOverlayService.setAlphaPct(this, clamped)
            tvAlpha.text = "불투명도: ${clamped}% (낮을수록 투명)"
            RiderQuickOverlayService.updateLiveAlpha(this)
        }
        val seekAlpha = android.widget.SeekBar(this).apply {
            max = RiderQuickOverlayService.MAX_ALPHA_PCT - RiderQuickOverlayService.MIN_ALPHA_PCT
            progress = (curAlpha - RiderQuickOverlayService.MIN_ALPHA_PCT).coerceIn(0, max)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) applyAlpha(progress + RiderQuickOverlayService.MIN_ALPHA_PCT)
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
            val b = Button(this).apply {
                text = "${p}%"
                textSize = 11.5f
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
                setOnClickListener {
                    seekAlpha.progress = (p - RiderQuickOverlayService.MIN_ALPHA_PCT).coerceIn(0, seekAlpha.max)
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
            isChecked = RiderQuickOverlayService.isLocked(this@MainActivity)
            setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
            setOnCheckedChangeListener { _, checked ->
                RiderQuickOverlayService.setLocked(this@MainActivity, checked)
            }
        }
        val btnResetPos = Button(this).apply {
            text = "↺ 버튼 위치 기본값으로 초기화"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#475569"))
            setOnClickListener {
                RiderQuickOverlayService.resetPositions(this@MainActivity)
                RiderQuickOverlayService.syncState(this@MainActivity)
                toast("퀵 오버레이 위치를 기본값으로 초기화했습니다.")
            }
        }
        box.addView(swLock)
        box.addView(btnResetPos)

        AlertDialog.Builder(this)
            .setTitle("🎛 퀵 오버레이 (쿠팡·배민·볼륨)")
            .setView(scroll)
            .setPositiveButton("완료", null)
            .setOnDismissListener { refreshCameraSettingsSummary() }
            .show()
    }

    private fun showCustomAppPickerDialog(onSaved: () -> Unit) {
        val dp = resources.displayMetrics.density
        val pad = (14 * dp).toInt()
        val selected = LinkedHashSet(RiderQuickOverlayService.getCustomApps(this))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(pad, pad, pad, (8 * dp).toInt())
        }
        val tvCount = TextView(this).apply {
            text = "선택됨: ${selected.size} / ${RiderQuickOverlayService.MAX_CUSTOM_APPS}개 (불러오는 중...)"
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
            tvCount.text = "선택됨: ${selected.size} / ${RiderQuickOverlayService.MAX_CUSTOM_APPS}개"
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
                        if (selected.size >= RiderQuickOverlayService.MAX_CUSTOM_APPS) {
                            toast("최대 ${RiderQuickOverlayService.MAX_CUSTOM_APPS}개까지 추가할 수 있습니다.")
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
                    tvCount.text = "선택됨: ${selected.size} / ${RiderQuickOverlayService.MAX_CUSTOM_APPS}개"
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
                RiderQuickOverlayService.setCustomApps(this, selected.toList())
                RiderQuickOverlayService.syncState(this)
                refreshCameraSettingsSummary()
                onSaved()
            }
            .create()
        dlg.show()

        ioExecutor.execute {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = runCatching { packageManager.queryIntentActivities(mainIntent, 0) }.getOrDefault(emptyList())
            val seen = HashSet<String>()
            val items = ArrayList<AppItem>()
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == RiderQuickOverlayService.PKG_COUPANG || pkg == RiderQuickOverlayService.PKG_BAEMIN) continue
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
        ioExecutor.execute {
            db.deleteRearCamera(cam.id)
            if (store.isLoggedIn()) {
                ApiClient.deleteCameraNearOnServer(store.getServerUrl(), store.getWebhookToken(), cam.lat, cam.lng)
            }
            if (RiderRideStateBus.isRunning) {
                startService(Intent(this, RiderRideService::class.java).apply {
                    action = RiderRideService.ACTION_RELOAD_CAMERAS
                })
            }
            runOnUiThread(onDone)
        }
    }

    private fun showCameraListDialog() {
        val removedDups = db.deduplicateRearCameras()
        if (removedDups > 0) {
            toast("중복 단속 지점 ${removedDups}건을 자동 정리했습니다.")
            refreshRideCardUi()
            refreshCameraSettingsSummary()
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
                            refreshRideCardUi()
                            refreshCameraSettingsSummary()
                            showCameraListDialog()
                        }
                    }
                    .setNegativeButton("취소", null)
                    .show()
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun importCameraCsvFromUri(uri: Uri) {
        ioExecutor.execute {
            val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                runOnUiThread { toast("CSV 파일을 읽지 못했습니다.") }
                return@execute
            }
            val (added, skipped) = ApiClient.importPublicCameraCsv(bytes, db)
            if (RiderRideStateBus.isRunning) {
                startService(Intent(this, RiderRideService::class.java).apply { action = RiderRideService.ACTION_RELOAD_CAMERAS })
            }
            runOnUiThread {
                toast("공공데이터 후면단속 ${added}건 등록 (중복/제외 ${skipped}건)")
                refreshRideCardUi()
                refreshCameraSettingsSummary()
            }
        }
    }

    private fun refreshRideCardUi() {
        val snap = RiderRideStateBus.snapshot()
        btnHudToggle.backgroundTintList = ColorStateList.valueOf(
            Color.parseColor(if (RiderFloatingHudService.isShowing) "#0D9488" else "#1E40AF")
        )
        btnHudToggle.text = if (RiderFloatingHudService.isShowing) "🪟 HUD 켜짐" else "🪟 미니HUD"

        if (RiderRideService.isReportingCamera30s) {
            val rem = RiderRideService.reportCountdownSec.coerceIn(0, 30)
            btnCameraHub.text = "📡 측정 ${rem}초"
            btnCameraHub.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D97706"))
        } else {
            btnCameraHub.text = "📷 단속제보"
            btnCameraHub.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#BE123C"))
        }

        if (!snap.isRunning) {
            btnRideToggle.text = "▶ 운행 시작"
            btnRideToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            ridePhaseRow.visibility = View.GONE
            val cams = db.countRearCameras()
            txtHomeRideStatus.text = "운행 대기 · 공유 후면단속 ${cams}개 · 종료 시 웹 대시보드에 자동 전송됩니다."
            txtHomeRideStatus.setTextColor(Color.parseColor("#94A3B8"))
            return
        }

        btnRideToggle.text = "■ 종료·웹전송"
        btnRideToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
        ridePhaseRow.visibility = View.VISIBLE

        fun stylePhase(btn: Button, target: RiderPhase, label: String, activeHex: String) {
            val on = snap.phase == target
            btn.text = if (on) "● $label" else label
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (on) activeHex else "#0F172A"))
            btn.setTextColor(Color.parseColor(if (on) "#FFFFFF" else "#94A3B8"))
        }
        stylePhase(btnPhaseCall, RiderPhase.WAIT_CALL, "콜대기", "#0284C7")
        stylePhase(btnPhaseCook, RiderPhase.WAIT_COOK, "조리대기", "#D97706")
        stylePhase(btnPhaseDeliver, RiderPhase.DELIVERING, "배달중", "#059669")
        stylePhase(btnPhasePause, RiderPhase.PAUSED, "휴식", "#475569")

        val hh = snap.durationSec / 3600
        val mm = (snap.durationSec % 3600) / 60
        val ss = snap.durationSec % 60
        val clock = String.format(Locale.US, "%02d:%02d:%02d", hh, mm, ss)
        val pClock = String.format(Locale.US, "%02d:%02d", snap.phaseElapsedSec / 60, snap.phaseElapsedSec % 60)
        val dot = when (snap.phase) {
            RiderPhase.WAIT_CALL -> "🔵"
            RiderPhase.WAIT_COOK -> "🟠"
            RiderPhase.DELIVERING -> "🟢"
            RiderPhase.PAUSED -> "⏸"
            RiderPhase.IDLE -> "⚪"
        }
        val camWarn = if (snap.nearestCameraDistM in 1..400) {
            "\n⚠️ 전방 ${snap.nearestCameraDistM}m 후면단속 (${snap.nearestCameraLabel} · ${snap.nearestCameraSpeed}km/h)"
        } else ""
        txtHomeRideStatus.text =
            "$dot 현재 [${snap.phase.label} $pClock] (${snap.lastSwitchSource}) · 총 $clock · ${String.format(Locale.US, "%.1f", snap.distanceKm)}km\n" +
                "누적: 콜대기 ${formatDurHM(snap.waitCallSec)} · 조리대기 ${formatDurHM(snap.waitCookSec)} · 배달중 ${formatDurHM(snap.deliveringSec)} · 완료 ${snap.completedOrders}건$camWarn"
        txtHomeRideStatus.setTextColor(Color.parseColor(if (camWarn.isNotEmpty()) "#FCA5A5" else "#E2E8F0"))
    }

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

    private fun fmtWon(v: Long): String = String.format(Locale.KOREA, "%,d", v)

    private fun fmtCompactWon(v: Long): String {
        val sign = if (v < 0L) "-" else ""
        val abs = kotlin.math.abs(v)
        return when {
            abs >= 10_000L -> String.format(Locale.KOREA, "%s%.1f만", sign, abs / 10_000.0)
            abs >= 1_000L -> String.format(Locale.KOREA, "%s%.1f천", sign, abs / 1_000.0)
            else -> "${sign}${abs}"
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
