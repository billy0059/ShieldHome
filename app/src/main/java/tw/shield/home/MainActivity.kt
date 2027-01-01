package tw.shield.home

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.shield.home.calendar.CalendarEvent
import tw.shield.home.calendar.CalendarRepository
import tw.shield.home.calendar.DiscoveredCalendar
import tw.shield.home.data.AppRepository
import tw.shield.home.data.LauncherPrefs
import tw.shield.home.data.TvAppInfo
import tw.shield.home.ui.AllAppsAdapter
import tw.shield.home.ui.AmbientBackdropView
import tw.shield.home.ui.AppActionDialog
import tw.shield.home.ui.AppTileFactory
import tw.shield.home.ui.CalendarFilterDialog
import tw.shield.home.ui.CalendarMonthView
import tw.shield.home.ui.CalendarSetupDialog
import tw.shield.home.ui.DockEditorDialog
import tw.shield.home.ui.TempRangeBarView
import tw.shield.home.ui.WeatherIconView
import tw.shield.home.weather.WeatherKind
import tw.shield.home.weather.WeatherRepository
import tw.shield.home.weather.WeatherSnapshot
import tw.shield.home.weather.WmoWeather
import kotlin.math.roundToInt
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {

    companion object {
        private const val ALL_APPS_SPAN_COUNT = 5
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var prefs: LauncherPrefs
    private lateinit var appRepo: AppRepository
    private lateinit var calendarRepo: CalendarRepository
    private lateinit var weatherRepo: WeatherRepository

    // Views
    private lateinit var ambientBackdrop: AmbientBackdropView
    private lateinit var homeContent: LinearLayout
    private lateinit var calendarCard: LinearLayout
    private lateinit var tvClock: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvNetworkStatus: TextView
    private lateinit var btnCalendarSetup: TextView
    private lateinit var btnEditDock: TextView
    private lateinit var btnAllApps: TextView
    private lateinit var btnSystemSettings: TextView

    private lateinit var tvMonthTitle: TextView
    private lateinit var btnPrevMonth: TextView
    private lateinit var btnToday: TextView
    private lateinit var btnNextMonth: TextView
    private lateinit var calendarMonthView: CalendarMonthView

    private lateinit var tvSelectedDateHeader: TextView
    private lateinit var tvSyncStatus: TextView
    private lateinit var selectedDayEventsContainer: LinearLayout
    private lateinit var upcomingEventsContainer: LinearLayout

    private lateinit var weatherCard: LinearLayout
    private lateinit var tvWeatherLocation: TextView
    private lateinit var tvWeatherCondition: TextView
    private lateinit var ivWeatherIcon: WeatherIconView
    private lateinit var tvWeatherTemp: TextView
    private lateinit var tvWeatherApparent: TextView
    private lateinit var tvWeatherHiLo: TextView
    private lateinit var tvWeatherDetail: TextView
    private lateinit var weatherForecastContainer: LinearLayout

    private lateinit var dockBand: LinearLayout
    private lateinit var tvFocusedAppLabel: TextView

    private lateinit var allAppsOverlay: LinearLayout
    private lateinit var btnCloseAllApps: TextView
    private lateinit var rvAllApps: RecyclerView
    private lateinit var allAppsAdapter: AllAppsAdapter

    // State
    private var allApps: List<TvAppInfo> = emptyList()
    private var dockApps: List<TvAppInfo> = emptyList()
    private var allEvents: List<CalendarEvent> = emptyList()
    private var visibleEvents: List<CalendarEvent> = emptyList()
    private var discoveredCalendars: List<DiscoveredCalendar> = emptyList()
    private var lastSyncedMs: Long = 0L
    private var lastWeatherSyncedMs: Long = 0L
    private var lastFocusedDockIndex: Int = 0
    private var periodicSyncJob: Job? = null
    private var backInvokedCallback: OnBackInvokedCallback? = null

    private val globalFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        if (newFocus == null) return@OnGlobalFocusChangeListener
        if (isDescendantOf(newFocus, calendarCard)) {
            calendarMonthView.setSelectionHighlightVisible(true)
            ambientBackdrop.resetToNeutral()
            tvFocusedAppLabel.text = ""
        } else {
            calendarMonthView.setSelectionHighlightVisible(false)
            resetCalendarToTodayIfNeeded()
        }
    }

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            updateClockAndDate()
            updateNetworkLabel()
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshApps(preserveFocus = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = LauncherPrefs(this)
        appRepo = AppRepository(this)
        calendarRepo = CalendarRepository(this)
        weatherRepo = WeatherRepository(this)

        bindViews()
        wireInteractions()
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(globalFocusListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { returnToDefaultDockState() }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        }

        updateClockAndDate()
        updateNetworkLabel()

        // Instant cached calendar & weather render before network calls
        val cached = calendarRepo.loadCached()
        allEvents = cached.events
        discoveredCalendars = cached.calendars
        lastSyncedMs = cached.syncedAtEpochMs
        visibleEvents = filterVisibleEvents(allEvents)
        calendarMonthView.setEvents(visibleEvents)
        calendarMonthView.setSelectionHighlightVisible(false)
        calendarMonthView.jumpToToday(requestCellFocus = false)
        renderSyncStatus(fromCache = true, errorMsg = null)

        weatherRepo.loadCached()?.let {
            lastWeatherSyncedMs = it.updatedAtEpochMs
            renderWeather(it)
        }

        // Load apps and land initial focus on Dock #0 so pressing OK opens favorite app immediately
        refreshApps(preserveFocus = false, requestInitialDockFocus = true)

        // Kick off fresh calendar & weather sync in background
        scope.launch { performCalendarSync() }
        scope.launch { performWeatherSync() }
        startPeriodicSync()
    }

    override fun onStart() {
        super.onStart()
        val timeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        registerReceiver(timeReceiver, timeFilter)

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, pkgFilter)
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(timeReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        updateClockAndDate()
        updateNetworkLabel()
        if (allAppsOverlay.visibility != View.VISIBLE) {
            returnToDefaultDockState()
        }

        // Refresh calendar & weather if interval elapsed while watching TV
        val intervalMs = prefs.syncIntervalMinutes * 60_000L
        if (prefs.getCalendarSources().any { it.enabled } &&
            System.currentTimeMillis() - lastSyncedMs > intervalMs
        ) {
            scope.launch { performCalendarSync() }
        }
        if (System.currentTimeMillis() - lastWeatherSyncedMs > intervalMs) {
            scope.launch { performWeatherSync() }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        returnToDefaultDockState()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        window.decorView.viewTreeObserver.removeOnGlobalFocusChangeListener(globalFocusListener)
        periodicSyncJob?.cancel()
        scope.cancel()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            returnToDefaultDockState()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun returnToDefaultDockState() {
        if (allAppsOverlay.visibility == View.VISIBLE) {
            closeAllApps()
            return
        }
        calendarMonthView.setSelectionHighlightVisible(false)
        resetCalendarToTodayIfNeeded()
        focusDock(lastFocusedDockIndex)
        dockBand.post {
            if (allAppsOverlay.visibility != View.VISIBLE && !isDescendantOf(currentFocus, dockBand)) {
                focusDock(lastFocusedDockIndex)
            }
        }
    }

    private fun bindViews() {
        ambientBackdrop = findViewById(R.id.ambientBackdrop)
        homeContent = findViewById(R.id.homeContent)
        calendarCard = findViewById(R.id.calendarCard)
        tvClock = findViewById(R.id.tvClock)
        tvDate = findViewById(R.id.tvDate)
        tvNetworkStatus = findViewById(R.id.tvNetworkStatus)
        btnCalendarSetup = findViewById(R.id.btnCalendarSetup)
        btnEditDock = findViewById(R.id.btnEditDock)
        btnAllApps = findViewById(R.id.btnAllApps)
        btnSystemSettings = findViewById(R.id.btnSystemSettings)

        tvMonthTitle = findViewById(R.id.tvMonthTitle)
        btnPrevMonth = findViewById(R.id.btnPrevMonth)
        btnToday = findViewById(R.id.btnToday)
        btnNextMonth = findViewById(R.id.btnNextMonth)
        calendarMonthView = findViewById(R.id.calendarMonthView)

        tvSelectedDateHeader = findViewById(R.id.tvSelectedDateHeader)
        tvSyncStatus = findViewById(R.id.tvSyncStatus)
        selectedDayEventsContainer = findViewById(R.id.selectedDayEventsContainer)
        upcomingEventsContainer = findViewById(R.id.upcomingEventsContainer)

        weatherCard = findViewById(R.id.weatherCard)
        tvWeatherLocation = findViewById(R.id.tvWeatherLocation)
        tvWeatherCondition = findViewById(R.id.tvWeatherCondition)
        ivWeatherIcon = findViewById(R.id.ivWeatherIcon)
        tvWeatherTemp = findViewById(R.id.tvWeatherTemp)
        tvWeatherApparent = findViewById(R.id.tvWeatherApparent)
        tvWeatherHiLo = findViewById(R.id.tvWeatherHiLo)
        tvWeatherDetail = findViewById(R.id.tvWeatherDetail)
        weatherForecastContainer = findViewById(R.id.weatherForecastContainer)

        val pinDrawable = ContextCompat.getDrawable(this, R.drawable.ic_location_pin)
        pinDrawable?.setBounds(0, 0, dp(13), dp(13))
        tvWeatherLocation.setCompoundDrawables(pinDrawable, null, null, null)
        tvWeatherLocation.compoundDrawablePadding = dp(5)

        dockBand = findViewById(R.id.dockBand)
        tvFocusedAppLabel = findViewById(R.id.tvFocusedAppLabel)

        allAppsOverlay = findViewById(R.id.allAppsOverlay)
        btnCloseAllApps = findViewById(R.id.btnCloseAllApps)
        rvAllApps = findViewById(R.id.rvAllApps)

        allAppsAdapter = AllAppsAdapter(
            spanCount = ALL_APPS_SPAN_COUNT,
            onAppClick = { app -> appRepo.launchApp(app) },
            onAppLongClick = { app -> showAppActions(app); true },
            onNavigateToPosition = { pos -> focusAllAppsPosition(pos) },
            onNavigateUpOut = { closeAllApps() }
        )
        rvAllApps.layoutManager = GridLayoutManager(this, ALL_APPS_SPAN_COUNT)
        rvAllApps.itemAnimator = null
        rvAllApps.adapter = allAppsAdapter
    }

    private fun wireInteractions() {
        // Top bar deterministic navigation (ends never fall through unintentionally)
        btnCalendarSetup.nextFocusRightId = R.id.btnEditDock
        btnCalendarSetup.nextFocusLeftId = R.id.btnCalendarSetup
        btnCalendarSetup.nextFocusDownId = R.id.btnPrevMonth

        btnEditDock.nextFocusLeftId = R.id.btnCalendarSetup
        btnEditDock.nextFocusRightId = R.id.btnAllApps
        btnEditDock.nextFocusDownId = R.id.btnPrevMonth

        btnAllApps.nextFocusLeftId = R.id.btnEditDock
        btnAllApps.nextFocusRightId = R.id.btnSystemSettings
        btnAllApps.nextFocusDownId = R.id.btnToday

        btnSystemSettings.nextFocusLeftId = R.id.btnAllApps
        btnSystemSettings.nextFocusRightId = R.id.btnSystemSettings
        btnSystemSettings.nextFocusDownId = R.id.btnNextMonth

        // Reset ambient backdrop to calm charcoal when navigating top controls or calendar
        val neutralFocusListener = View.OnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                ambientBackdrop.resetToNeutral()
                tvFocusedAppLabel.text = ""
                if (!isDescendantOf(v, calendarCard)) {
                    resetCalendarToTodayIfNeeded()
                }
            }
        }
        listOf(btnCalendarSetup, btnEditDock, btnAllApps, btnSystemSettings, btnPrevMonth, btnToday, btnNextMonth).forEach {
            it.onFocusChangeListener = neutralFocusListener
        }

        btnCalendarSetup.setOnClickListener { openCalendarSetupDialog() }
        btnEditDock.setOnClickListener { openDockEditorDialog() }
        btnAllApps.setOnClickListener { openAllApps() }
        btnSystemSettings.setOnClickListener { openSystemSettings() }
        btnCloseAllApps.setOnClickListener { closeAllApps() }

        // Month header controls
        btnPrevMonth.nextFocusUpId = R.id.btnCalendarSetup
        btnPrevMonth.nextFocusRightId = R.id.btnToday
        btnPrevMonth.nextFocusLeftId = R.id.btnPrevMonth

        btnToday.nextFocusUpId = R.id.btnAllApps
        btnToday.nextFocusLeftId = R.id.btnPrevMonth
        btnToday.nextFocusRightId = R.id.btnNextMonth

        btnNextMonth.nextFocusUpId = R.id.btnSystemSettings
        btnNextMonth.nextFocusLeftId = R.id.btnToday
        btnNextMonth.nextFocusRightId = R.id.btnNextMonth

        val downToGrid = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                calendarMonthView.focusSelectedDate()
                true
            } else {
                false
            }
        }
        btnPrevMonth.setOnKeyListener(downToGrid)
        btnToday.setOnKeyListener(downToGrid)
        btnNextMonth.setOnKeyListener(downToGrid)

        btnPrevMonth.setOnClickListener {
            calendarMonthView.showMonth(calendarMonthView.getDisplayedMonth().minusMonths(1), requestCellFocus = false)
        }
        btnToday.setOnClickListener {
            calendarMonthView.jumpToToday(requestCellFocus = false)
        }
        btnNextMonth.setOnClickListener {
            calendarMonthView.showMonth(calendarMonthView.getDisplayedMonth().plusMonths(1), requestCellFocus = false)
        }

        // Calendar grid callbacks
        calendarMonthView.onMonthChanged = { ym ->
            tvMonthTitle.text = "${ym.year} 年 ${ym.monthValue} 月"
        }
        calendarMonthView.onDateSelected = { date ->
            if (isDescendantOf(currentFocus, calendarCard)) {
                ambientBackdrop.resetToNeutral()
                tvFocusedAppLabel.text = ""
            }
            renderAgendaForDate(date)
        }
        calendarMonthView.onNavigateUpOut = { btnToday.requestFocus() }
        calendarMonthView.onNavigateDownOut = {
            resetCalendarToTodayIfNeeded()
            focusDock(lastFocusedDockIndex)
        }
        calendarMonthView.onDateActivated = { date ->
            if (prefs.getCalendarSources().none { it.enabled }) {
                openCalendarSetupDialog()
            } else {
                renderAgendaForDate(date)
            }
        }
    }

    private fun refreshApps(preserveFocus: Boolean, requestInitialDockFocus: Boolean = false) {
        scope.launch {
            val loaded = appRepo.loadInstalledApps(prefs.showMobileApps)
            allApps = loaded
            val hidden = prefs.getHiddenPackages()
            val visibleApps = loaded.filterNot { it.packageName in hidden }
            allAppsAdapter.submitList(visibleApps)

            val savedDock = prefs.getDockPackages()
            dockApps = appRepo.resolveDockApps(loaded, savedDock)
            rebuildDock()

            if (requestInitialDockFocus || preserveFocus) {
                focusDock(lastFocusedDockIndex.coerceIn(0, (dockApps.size - 1).coerceAtLeast(0)))
            }
        }
    }

    private fun rebuildDock() {
        dockBand.removeAllViews()
        val count = dockApps.size
        // Adjust tile width subtly when dock holds 7 apps so it always fits comfortably on 16:9
        val tileW = if (count >= 7) 108 else 122
        val tileH = if (count >= 7) 62 else 70
        val marginPx = AppTileFactory.dp(this, 6)

        for (i in dockApps.indices) {
            val app = dockApps[i]
            val tile = AppTileFactory.createTile(
                context = this,
                app = app,
                widthDp = tileW,
                heightDp = tileH,
                onFocused = { focusedApp, hasFocus ->
                    if (hasFocus) {
                        resetCalendarToTodayIfNeeded()
                        lastFocusedDockIndex = i
                        tvFocusedAppLabel.text = focusedApp.label
                        ambientBackdrop.setAmbientColor(focusedApp.ambientColor)
                    }
                },
                onClick = { clicked -> appRepo.launchApp(clicked) },
                onLongClick = { clicked -> showAppActions(clicked); true }
            )
            tile.layoutParams = LinearLayout.LayoutParams(
                AppTileFactory.dp(this, tileW),
                AppTileFactory.dp(this, tileH)
            ).apply {
                setMargins(marginPx, 0, marginPx, 0)
            }

            tile.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        calendarMonthView.focusSelectedDate()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        openAllApps()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (i > 0) dockBand.getChildAt(i - 1)?.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (i < dockApps.lastIndex) dockBand.getChildAt(i + 1)?.requestFocus()
                        true
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        showAppActions(app)
                        true
                    }
                    else -> false
                }
            }
            dockBand.addView(tile)
        }
    }

    private fun isDescendantOf(view: View?, ancestor: View): Boolean {
        var cur = view
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun resetCalendarToTodayIfNeeded() {
        val today = LocalDate.now()
        val currentMonth = YearMonth.from(today)
        if (calendarMonthView.getDisplayedMonth() != currentMonth ||
            calendarMonthView.getSelectedDate() != today
        ) {
            calendarMonthView.jumpToToday(requestCellFocus = false)
        }
    }

    private fun focusDock(index: Int) {
        if (dockBand.childCount == 0) {
            btnAllApps.requestFocus()
            return
        }
        val clamped = index.coerceIn(0, dockBand.childCount - 1)
        dockBand.getChildAt(clamped)?.requestFocus()
    }

    private fun openAllApps() {
        resetCalendarToTodayIfNeeded()
        homeContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        homeContent.visibility = View.INVISIBLE
        allAppsOverlay.visibility = View.VISIBLE
        allAppsOverlay.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        (rvAllApps.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
        focusAllAppsPosition(0)
    }

    private fun closeAllApps() {
        allAppsOverlay.visibility = View.GONE
        homeContent.visibility = View.VISIBLE
        homeContent.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        resetCalendarToTodayIfNeeded()
        focusDock(lastFocusedDockIndex)
    }

    private fun focusAllAppsPosition(position: Int) {
        val count = allAppsAdapter.itemCount
        if (count == 0) return
        val target = position.coerceIn(0, count - 1)

        // Fast synchronous focus when the target item is already laid out and fully visible
        if (rvAllApps.isLaidOut && allAppsOverlay.visibility == View.VISIBLE) {
            val vh = rvAllApps.findViewHolderForAdapterPosition(target)
            if (vh != null) {
                val view = vh.itemView
                val visibleTop = rvAllApps.paddingTop
                val visibleBottom = rvAllApps.height - rvAllApps.paddingBottom
                if (rvAllApps.height > 0 && view.top >= visibleTop && view.bottom <= visibleBottom) {
                    view.requestFocus()
                    return
                }
            }
        }

        fun tryFocus(retriesLeft: Int) {
            if (allAppsOverlay.visibility != View.VISIBLE) return
            val vh = rvAllApps.findViewHolderForAdapterPosition(target)
            if (vh != null) {
                val view = vh.itemView
                val visibleTop = rvAllApps.paddingTop
                val visibleBottom = rvAllApps.height - rvAllApps.paddingBottom
                if (rvAllApps.height > 0 && (view.top < visibleTop || view.bottom > visibleBottom)) {
                    rvAllApps.scrollToPosition(target)
                    rvAllApps.post {
                        rvAllApps.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                    }
                } else {
                    view.requestFocus()
                }
            } else if (retriesLeft > 0) {
                rvAllApps.scrollToPosition(target)
                rvAllApps.post { tryFocus(retriesLeft - 1) }
            }
        }

        rvAllApps.post { tryFocus(5) }
    }

    private fun openDockEditorDialog() {
        val hidden = prefs.getHiddenPackages()
        val editableApps = allApps.filterNot { it.packageName in hidden }.ifEmpty { allApps }
        val currentDockPkgs = dockApps.map { it.packageName }
        DockEditorDialog(
            context = this,
            allApps = editableApps,
            initialDockPackages = currentDockPkgs,
            onDockUpdated = { updatedPkgs ->
                prefs.setDockPackages(updatedPkgs)
                dockApps = appRepo.resolveDockApps(allApps, updatedPkgs)
                rebuildDock()
            },
            onResetDefaults = {
                prefs.clearDockPackages()
                dockApps = appRepo.resolveDockApps(allApps, emptyList())
                rebuildDock()
                dockApps.map { it.packageName }
            }
        ).apply {
            setOnDismissListener {
                if (allAppsOverlay.visibility != View.VISIBLE) {
                    focusDock(lastFocusedDockIndex.coerceIn(0, (dockApps.size - 1).coerceAtLeast(0)))
                }
            }
        }.show()
    }

    private fun openCalendarSetupDialog() {
        CalendarSetupDialog(
            context = this,
            scope = scope,
            prefs = prefs,
            weatherRepo = weatherRepo,
            installedAppsProvider = { allApps },
            currentDockPackagesProvider = { dockApps.map { it.packageName } },
            discoveredCalendarsProvider = { discoveredCalendars },
            onOpenCalendarFilter = { openCalendarFilterDialog() },
            onSyncRequested = {
                withContext(Dispatchers.Main) {
                    updateClockAndDate()
                    refreshApps(preserveFocus = false)
                    launch { performWeatherSync() }
                    performCalendarSync()
                }
            }
        ).show()
    }

    private fun openCalendarFilterDialog() {
        CalendarFilterDialog(
            context = this,
            calendars = discoveredCalendars,
            prefs = prefs,
            onFilterChanged = { applyCalendarFilterAndRender() }
        ).apply {
            setOnDismissListener {
                if (allAppsOverlay.visibility != View.VISIBLE) {
                    returnToDefaultDockState()
                }
            }
        }.show()
    }

    private fun filterVisibleEvents(events: List<CalendarEvent>): List<CalendarEvent> {
        val disabled = prefs.getDisabledCalendarIds()
        if (disabled.isEmpty()) return events
        return events.filterNot { ev ->
            (ev.calendarId.isNotBlank() && ev.calendarId in disabled) ||
                ev.sourceId in disabled
        }
    }

    private fun applyCalendarFilterAndRender() {
        visibleEvents = filterVisibleEvents(allEvents)
        calendarMonthView.setEvents(visibleEvents)
        renderAgendaForDate(calendarMonthView.getSelectedDate())
    }

    private fun showAppActions(app: TvAppInfo) {
        val currentDockPkgs = dockApps.map { it.packageName }.toMutableList()
        val idx = currentDockPkgs.indexOf(app.packageName)
        val inDock = idx >= 0
        val hidden = app.packageName in prefs.getHiddenPackages()

        AppActionDialog(
            context = this,
            app = app,
            inDock = inDock,
            dockIndex = idx,
            dockCount = currentDockPkgs.size,
            isHidden = hidden,
            onToggleDock = {
                if (inDock) {
                    currentDockPkgs.remove(app.packageName)
                } else {
                    if (currentDockPkgs.size >= 7) currentDockPkgs.removeAt(currentDockPkgs.lastIndex)
                    currentDockPkgs.add(app.packageName)
                }
                prefs.setDockPackages(currentDockPkgs)
                refreshApps(preserveFocus = allAppsOverlay.visibility != View.VISIBLE)
            },
            onMoveDockLeft = {
                if (idx > 0) {
                    val tmp = currentDockPkgs[idx - 1]
                    currentDockPkgs[idx - 1] = currentDockPkgs[idx]
                    currentDockPkgs[idx] = tmp
                    prefs.setDockPackages(currentDockPkgs)
                    lastFocusedDockIndex = idx - 1
                    refreshApps(preserveFocus = allAppsOverlay.visibility != View.VISIBLE)
                }
            },
            onMoveDockRight = {
                if (idx in 0 until currentDockPkgs.lastIndex) {
                    val tmp = currentDockPkgs[idx + 1]
                    currentDockPkgs[idx + 1] = currentDockPkgs[idx]
                    currentDockPkgs[idx] = tmp
                    prefs.setDockPackages(currentDockPkgs)
                    lastFocusedDockIndex = idx + 1
                    refreshApps(preserveFocus = allAppsOverlay.visibility != View.VISIBLE)
                }
            },
            onOpenDockEditor = {
                openDockEditorDialog()
            },
            onToggleHidden = {
                prefs.toggleHidden(app.packageName)
                refreshApps(preserveFocus = allAppsOverlay.visibility != View.VISIBLE)
            }
        ).show()
    }

    private fun openSystemSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    private suspend fun performCalendarSync(): Int {
        val sources = prefs.getCalendarSources()
        if (sources.none { it.enabled }) {
            allEvents = emptyList()
            visibleEvents = emptyList()
            discoveredCalendars = emptyList()
            calendarMonthView.setEvents(visibleEvents)
            renderAgendaForDate(calendarMonthView.getSelectedDate())
            renderSyncStatus(fromCache = false, errorMsg = null)
            return 0
        }
        tvSyncStatus.text = getString(R.string.label_syncing)
        val result = calendarRepo.sync(sources)
        allEvents = result.events
        discoveredCalendars = result.calendars
        lastSyncedMs = result.syncedAtEpochMs
        applyCalendarFilterAndRender()
        renderSyncStatus(fromCache = result.fromCache, errorMsg = result.errors.firstOrNull())
        return visibleEvents.size
    }

    private fun startPeriodicSync() {
        periodicSyncJob?.cancel()
        periodicSyncJob = scope.launch {
            while (isActive) {
                delay(prefs.syncIntervalMinutes * 60_000L)
                if (prefs.getCalendarSources().any { it.enabled }) {
                    performCalendarSync()
                }
                performWeatherSync()
            }
        }
    }

    private suspend fun performWeatherSync() {
        val snapshot = weatherRepo.sync(prefs.getWeatherLocation())
        if (snapshot != null) {
            lastWeatherSyncedMs = snapshot.updatedAtEpochMs
            renderWeather(snapshot)
        } else {
            tvWeatherLocation.text = "無法取得天氣"
            tvWeatherCondition.text = "離線"
        }
    }

    private fun renderWeather(snapshot: WeatherSnapshot) {
        applyWeatherCardAtmosphere(snapshot.weatherCode, snapshot.isDay)

        tvWeatherLocation.text = snapshot.locationName
        tvWeatherCondition.text = WmoWeather.labelOf(snapshot.weatherCode)
        ivWeatherIcon.setWeather(snapshot.weatherCode, snapshot.isDay)
        tvWeatherTemp.text = "${snapshot.currentTemp.roundToInt()}°"
        tvWeatherApparent.text = "體感 ${snapshot.apparentTemp.roundToInt()}°"

        val todayForecast = snapshot.daily.firstOrNull()
        if (todayForecast != null) {
            tvWeatherHiLo.text = "高 ${todayForecast.tempMax.roundToInt()}°  低 ${todayForecast.tempMin.roundToInt()}°"
            tvWeatherDetail.text = "濕度 ${snapshot.humidity}% · 降雨 ${todayForecast.rainProb}%"
        } else {
            tvWeatherHiLo.text = ""
            tvWeatherDetail.text = "濕度 ${snapshot.humidity}%"
        }

        weatherForecastContainer.removeAllViews()
        val days = snapshot.daily.take(7)
        if (days.isEmpty()) return

        val weekMin = days.minOf { it.tempMin }
        val weekMax = days.maxOf { it.tempMax }
        val today = LocalDate.now()

        for (day in days) {
            val isToday = day.date == today
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val tvDay = TextView(this).apply {
                text = if (isToday) "今天" else "週${chineseWeekday(day.date.dayOfWeek)}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = if (isToday) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.DEFAULT
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isToday) R.color.text_primary else R.color.text_secondary
                    )
                )
                layoutParams = LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            row.addView(tvDay)

            val icon = WeatherIconView(this).apply {
                setWeather(day.weatherCode, isDay = true)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    marginEnd = dp(4)
                }
            }
            row.addView(icon)

            val tvRain = TextView(this).apply {
                text = if (day.rainProb >= 15) "${day.rainProb}%" else ""
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(Color.parseColor("#6BA3D6"))
                layoutParams = LinearLayout.LayoutParams(dp(28), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
            }
            row.addView(tvRain)

            val tvMin = TextView(this).apply {
                text = "${day.tempMin.roundToInt()}°"
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(Color.parseColor("#8E95A0"))
                layoutParams = LinearLayout.LayoutParams(dp(25), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            row.addView(tvMin)

            val rangeBar = TempRangeBarView(this).apply {
                setRange(weekMin, weekMax, day.tempMin, day.tempMax)
                layoutParams = LinearLayout.LayoutParams(0, dp(5), 1f).apply {
                    marginStart = dp(7)
                    marginEnd = dp(7)
                }
            }
            row.addView(rangeBar)

            val tvMax = TextView(this).apply {
                text = "${day.tempMax.roundToInt()}°"
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(dp(25), LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            row.addView(tvMax)

            weatherForecastContainer.addView(row)
        }
    }

    private fun applyWeatherCardAtmosphere(weatherCode: Int, isDay: Boolean) {
        val colors = when (WmoWeather.kindOf(weatherCode)) {
            WeatherKind.CLEAR -> if (isDay) {
                intArrayOf(Color.parseColor("#CC1B2430"), Color.parseColor("#CC121720"), Color.parseColor("#CC0B0D11"))
            } else {
                intArrayOf(Color.parseColor("#CC111829"), Color.parseColor("#CC0C111E"), Color.parseColor("#CC090B10"))
            }
            WeatherKind.PARTLY_CLOUDY -> if (isDay) {
                intArrayOf(Color.parseColor("#CC18202B"), Color.parseColor("#CC11151D"), Color.parseColor("#CC0B0D11"))
            } else {
                intArrayOf(Color.parseColor("#CC121824"), Color.parseColor("#CC0D1119"), Color.parseColor("#CC090B10"))
            }
            WeatherKind.DRIZZLE, WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.THUNDER -> {
                intArrayOf(Color.parseColor("#CC101C28"), Color.parseColor("#CC0C141D"), Color.parseColor("#CC090C11"))
            }
            WeatherKind.SNOW -> {
                intArrayOf(Color.parseColor("#CC17202B"), Color.parseColor("#CC111720"), Color.parseColor("#CC0B0E12"))
            }
            WeatherKind.CLOUDY, WeatherKind.FOG -> {
                intArrayOf(Color.parseColor("#CC161920"), Color.parseColor("#CC111318"), Color.parseColor("#CC0B0C0F"))
            }
        }
        weatherCard.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor("#1EFFFFFF"))
        }
    }

    private fun renderSyncStatus(fromCache: Boolean, errorMsg: String?) {
        if (prefs.getCalendarSources().none { it.enabled }) {
            tvSyncStatus.text = "未連結"
            return
        }
        if (errorMsg != null) {
            tvSyncStatus.text = if (fromCache) "離線快取" else "部分同步失敗"
            return
        }
        if (lastSyncedMs <= 0L) {
            tvSyncStatus.text = ""
            return
        }
        val t = Instant.ofEpochMilli(lastSyncedMs).atZone(ZoneId.systemDefault()).toLocalTime()
        tvSyncStatus.text = "已同步 %02d:%02d".format(t.hour, t.minute)
    }

    private fun renderAgendaForDate(date: LocalDate) {
        val today = LocalDate.now()
        val dowStr = chineseWeekday(date.dayOfWeek)
        val suffix = when (date) {
            today -> " · 今天"
            today.plusDays(1) -> " · 明天"
            else -> ""
        }
        tvSelectedDateHeader.text = "${date.monthValue} 月 ${date.dayOfMonth} 日（$dowStr）$suffix"

        // 1. Selected day events
        selectedDayEventsContainer.removeAllViews()
        val dayEvents = visibleEvents.filter { it.spansDate(date) }
        val hasCalendarConfigured = prefs.getCalendarSources().any { it.enabled }
        val showMemberTag = discoveredCalendars.count { it.id !in prefs.getDisabledCalendarIds() } > 1

        if (dayEvents.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = if (hasCalendarConfigured) {
                    getString(R.string.label_no_events_today)
                } else {
                    getString(R.string.label_no_calendar_hint)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(4).toFloat(), 1f)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                setPadding(0, dp(10), 0, 0)
            }
            selectedDayEventsContainer.addView(emptyTv)
        } else {
            for (ev in dayEvents.take(5)) {
                selectedDayEventsContainer.addView(buildDayEventRow(ev, showMemberTag))
            }
            if (dayEvents.size > 5) {
                val more = TextView(this).apply {
                    text = "還有 ${dayEvents.size - 5} 筆行程"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                    setPadding(dp(12), dp(2), 0, 0)
                }
                selectedDayEventsContainer.addView(more)
            }
        }

        // 2. Upcoming events: always show earliest future events regardless of how far ahead they are
        upcomingEventsContainer.removeAllViews()
        val upcomingStart = if (date.isBefore(today)) today else date.plusDays(1)
        val upcoming = visibleEvents
            .filter { !it.startDate.isBefore(upcomingStart) }
            .take(4)

        if (upcoming.isEmpty()) {
            val none = TextView(this).apply {
                text = if (hasCalendarConfigured) "目前沒有未來排定行程" else "—"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_dim))
            }
            upcomingEventsContainer.addView(none)
        } else {
            for (ev in upcoming) {
                upcomingEventsContainer.addView(buildUpcomingRow(ev, today.year))
            }
        }
    }

    private fun buildDayEventRow(ev: CalendarEvent, showMemberTag: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val bar = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(safeColor(ev.colorHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(3), dp(30)).apply {
                marginEnd = dp(10)
            }
        }
        row.addView(bar)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val title = TextView(this).apply {
            text = ev.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(title)

        val metaParts = mutableListOf(ev.formattedTimeRange(prefs.is24Hour))
        if (ev.location.isNotBlank()) metaParts.add(ev.location)
        if (showMemberTag && ev.sourceName.isNotBlank()) metaParts.add(ev.sourceName)
        val meta = TextView(this).apply {
            text = metaParts.joinToString(" · ")
            fontFeatureSettings = "tnum"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(meta)
        row.addView(col)
        return row
    }

    private fun buildUpcomingRow(ev: CalendarEvent, currentYear: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(5)
            }
        }

        val dateText = if (ev.startDate.year != currentYear) {
            "${ev.startDate.year}/${ev.startDate.monthValue}/${ev.startDate.dayOfMonth}"
        } else {
            "${ev.startDate.monthValue}/${ev.startDate.dayOfMonth} (${chineseWeekday(ev.startDate.dayOfWeek)})"
        }
        val dateCol = TextView(this).apply {
            text = dateText
            fontFeatureSettings = "tnum"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            minWidth = dp(58)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
        }
        row.addView(dateCol)

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(safeColor(ev.colorHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(5), dp(5)).apply {
                marginEnd = dp(6)
            }
        }
        row.addView(dot)

        val title = TextView(this).apply {
            val timePrefix = if (ev.isAllDay || ev.startTime == null) "" else {
                "%02d:%02d ".format(ev.startTime.hour, ev.startTime.minute)
            }
            text = "$timePrefix${ev.title}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(title)
        return row
    }

    private fun updateClockAndDate() {
        val nowTime = LocalTime.now()
        val nowDate = LocalDate.now()
        tvClock.text = if (prefs.is24Hour) {
            nowTime.format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            nowTime.format(DateTimeFormatter.ofPattern("h:mm a"))
        }
        tvDate.text = "${nowDate.year} 年 ${nowDate.monthValue} 月 ${nowDate.dayOfMonth} 日 · 星期${chineseWeekday(nowDate.dayOfWeek)}"
    }

    private fun updateNetworkLabel() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        tvNetworkStatus.text = when {
            caps == null -> "未連線"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "有線網路"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            else -> "已連線"
        }
    }

    private fun chineseWeekday(dow: DayOfWeek): String = when (dow) {
        DayOfWeek.SUNDAY -> "日"
        DayOfWeek.MONDAY -> "一"
        DayOfWeek.TUESDAY -> "二"
        DayOfWeek.WEDNESDAY -> "三"
        DayOfWeek.THURSDAY -> "四"
        DayOfWeek.FRIDAY -> "五"
        DayOfWeek.SATURDAY -> "六"
    }

    private fun safeColor(hex: String): Int = try {
        Color.parseColor(hex)
    } catch (_: Exception) {
        Color.parseColor("#E5E5EA")
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
