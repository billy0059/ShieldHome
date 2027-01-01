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
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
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
import tw.shield.home.net.SetupHttpServer
import tw.shield.home.notes.FamilyNote
import tw.shield.home.notes.FamilyNoteRepository
import tw.shield.home.ui.AllAppsAdapter
import tw.shield.home.ui.AmbientBackdropView
import tw.shield.home.ui.AppActionDialog
import tw.shield.home.ui.AppTileFactory
import tw.shield.home.ui.CalendarFilterDialog
import tw.shield.home.ui.CalendarMonthView
import tw.shield.home.ui.CalendarSetupDialog
import tw.shield.home.ui.DayEventsDialog
import tw.shield.home.ui.DockEditorDialog
import tw.shield.home.ui.FamilyBoardDialog
import tw.shield.home.ui.NetworkStatusIconView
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
    private lateinit var familyNoteRepo: FamilyNoteRepository

    // Views
    private lateinit var ambientBackdrop: AmbientBackdropView
    private lateinit var homeContent: LinearLayout
    private lateinit var calendarCard: LinearLayout
    private lateinit var tvClock: TextView
    private lateinit var tvDate: TextView
    private lateinit var ivNetworkStatus: NetworkStatusIconView
    private lateinit var btnCalendarSetup: TextView
    private lateinit var btnSystemSettings: ImageView

    private lateinit var tvMonthTitle: TextView
    private lateinit var btnPrevMonth: TextView
    private lateinit var btnToday: TextView
    private lateinit var btnNextMonth: TextView
    private lateinit var calendarMonthView: CalendarMonthView

    private lateinit var tvSyncStatus: TextView

    private lateinit var weatherCard: LinearLayout
    private lateinit var tvWeatherLocation: TextView
    private lateinit var tvWeatherCondition: TextView
    private lateinit var ivWeatherIcon: WeatherIconView
    private lateinit var tvWeatherTemp: TextView
    private lateinit var tvWeatherApparent: TextView
    private lateinit var tvWeatherHiLo: TextView
    private lateinit var tvWeatherDetail: TextView
    private lateinit var weatherForecastContainer: LinearLayout

    private lateinit var tvBoardPage: TextView
    private lateinit var familyBoardContainer: LinearLayout

    private lateinit var dockBand: LinearLayout
    private lateinit var tvFocusedAppLabel: TextView

    private lateinit var allAppsOverlay: LinearLayout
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
    private var lastNotesSyncedMs: Long = 0L
    private var familyNotes: List<FamilyNote> = emptyList()
    private var boardPageIndex: Int = 0
    private var lastRenderedToday: LocalDate = LocalDate.now()
    private var lastFocusedDockIndex: Int = 0
    private var periodicSyncJob: Job? = null
    private var noteSyncJob: Job? = null
    private var boardRotateJob: Job? = null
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
            val nowDate = LocalDate.now()
            if (nowDate != lastRenderedToday) {
                lastRenderedToday = nowDate
                if (!isDescendantOf(currentFocus, calendarCard)) {
                    calendarMonthView.jumpToToday(requestCellFocus = false)
                } else {
                    calendarMonthView.setEvents(visibleEvents)
                }
                scope.launch { performWeatherSync() }
            }
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            appRepo.invalidateCache()
            refreshApps(preserveFocus = false)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread { updateNetworkLabel() }
        }

        override fun onLost(network: Network) {
            runOnUiThread { updateNetworkLabel() }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            runOnUiThread { updateNetworkLabel() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = LauncherPrefs(this)
        appRepo = AppRepository(this)
        calendarRepo = CalendarRepository(this)
        weatherRepo = WeatherRepository(this)
        familyNoteRepo = FamilyNoteRepository(this)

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

        // Render empty current month immediately so first frame draws with zero main-thread disk I/O
        calendarMonthView.setSelectionHighlightVisible(false)
        calendarMonthView.jumpToToday(requestCellFocus = false)

        // Load apps and land initial focus on Dock #0 so pressing OK opens favorite app immediately
        refreshApps(preserveFocus = false, requestInitialDockFocus = true)

        // Load disk caches off the main thread, then kick off fresh background sync
        scope.launch {
            val cached = withContext(Dispatchers.IO) { calendarRepo.loadCached() }
            allEvents = cached.events
            discoveredCalendars = cached.calendars
            lastSyncedMs = cached.syncedAtEpochMs
            applyCalendarFilterAndRender()
            renderSyncStatus(fromCache = true, errorMsg = null)
            performCalendarSync()
        }
        scope.launch {
            val cachedWeather = withContext(Dispatchers.IO) { weatherRepo.loadCached() }
            if (cachedWeather != null) {
                lastWeatherSyncedMs = cachedWeather.updatedAtEpochMs
                renderWeather(cachedWeather)
            }
            performWeatherSync()
        }
        scope.launch {
            val cachedNotes = withContext(Dispatchers.IO) { familyNoteRepo.loadCached() }
            familyNotes = cachedNotes
            renderFamilyBoard()
            performNotesSync()
        }
        startPeriodicSync()
        startNoteSync()
        startBoardRotation()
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

        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.registerDefaultNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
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
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(networkCallback)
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
        if (findBridgeUrl() != null && System.currentTimeMillis() - lastNotesSyncedMs > 90_000L) {
            scope.launch { performNotesSync() }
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
        noteSyncJob?.cancel()
        boardRotateJob?.cancel()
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
        ivNetworkStatus = findViewById(R.id.ivNetworkStatus)
        btnCalendarSetup = findViewById(R.id.btnCalendarSetup)
        btnSystemSettings = findViewById(R.id.btnSystemSettings)

        tvMonthTitle = findViewById(R.id.tvMonthTitle)
        btnPrevMonth = findViewById(R.id.btnPrevMonth)
        btnToday = findViewById(R.id.btnToday)
        btnNextMonth = findViewById(R.id.btnNextMonth)
        calendarMonthView = findViewById(R.id.calendarMonthView)

        tvSyncStatus = findViewById(R.id.tvSyncStatus)

        weatherCard = findViewById(R.id.weatherCard)
        tvWeatherLocation = findViewById(R.id.tvWeatherLocation)
        tvWeatherCondition = findViewById(R.id.tvWeatherCondition)
        ivWeatherIcon = findViewById(R.id.ivWeatherIcon)
        tvWeatherTemp = findViewById(R.id.tvWeatherTemp)
        tvWeatherApparent = findViewById(R.id.tvWeatherApparent)
        tvWeatherHiLo = findViewById(R.id.tvWeatherHiLo)
        tvWeatherDetail = findViewById(R.id.tvWeatherDetail)
        weatherForecastContainer = findViewById(R.id.weatherForecastContainer)

        tvBoardPage = findViewById(R.id.tvBoardPage)
        familyBoardContainer = findViewById(R.id.familyBoardContainer)

        val pinDrawable = ContextCompat.getDrawable(this, R.drawable.ic_location_pin)
        pinDrawable?.setBounds(0, 0, dp(13), dp(13))
        tvWeatherLocation.setCompoundDrawables(pinDrawable, null, null, null)
        tvWeatherLocation.compoundDrawablePadding = dp(5)

        dockBand = findViewById(R.id.dockBand)
        tvFocusedAppLabel = findViewById(R.id.tvFocusedAppLabel)

        allAppsOverlay = findViewById(R.id.allAppsOverlay)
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
        // Top bar deterministic navigation (clean: Calendar/Weather pill + native Gear icon)
        btnCalendarSetup.nextFocusLeftId = R.id.btnCalendarSetup
        btnCalendarSetup.nextFocusRightId = R.id.btnSystemSettings
        btnCalendarSetup.nextFocusDownId = R.id.btnToday

        btnSystemSettings.nextFocusLeftId = R.id.btnCalendarSetup
        btnSystemSettings.nextFocusRightId = R.id.btnSystemSettings
        btnSystemSettings.nextFocusDownId = R.id.btnNextMonth

        // Reset ambient backdrop to calm charcoal when navigating top controls or calendar
        val neutralFocusListener = View.OnFocusChangeListener { v, hasFocus ->
            if (v === btnSystemSettings) {
                v.animate()
                    .scaleX(if (hasFocus) 1.08f else 1.0f)
                    .scaleY(if (hasFocus) 1.08f else 1.0f)
                    .setDuration(110L)
                    .start()
            }
            if (hasFocus) {
                ambientBackdrop.resetToNeutral()
                tvFocusedAppLabel.text = ""
                if (!isDescendantOf(v, calendarCard)) {
                    resetCalendarToTodayIfNeeded()
                }
            }
        }
        listOf(btnCalendarSetup, btnSystemSettings, btnPrevMonth, btnToday, btnNextMonth).forEach {
            it.onFocusChangeListener = neutralFocusListener
        }

        btnCalendarSetup.setOnClickListener { openCalendarSetupDialog() }
        btnSystemSettings.setOnClickListener { openSystemSettings() }

        // Month header controls
        btnPrevMonth.nextFocusUpId = R.id.btnCalendarSetup
        btnPrevMonth.nextFocusRightId = R.id.btnToday
        btnPrevMonth.nextFocusLeftId = R.id.btnPrevMonth

        btnToday.nextFocusUpId = R.id.btnCalendarSetup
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
        calendarMonthView.onDateSelected = { _ ->
            if (isDescendantOf(currentFocus, calendarCard)) {
                ambientBackdrop.resetToNeutral()
                tvFocusedAppLabel.text = ""
            }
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
                val dayEvents = visibleEvents.filter { it.spansDate(date) }
                val showMemberTag = discoveredCalendars.count { it.id !in prefs.getDisabledCalendarIds() } > 1
                DayEventsDialog(
                    context = this,
                    date = date,
                    events = dayEvents,
                    is24Hour = prefs.is24Hour,
                    showMemberTag = showMemberTag
                ).show()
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
        val tileW = if (count >= 7) 104 else 116
        val tileH = if (count >= 7) 58 else 64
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

            tile.setOnKeyListener { v, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_UP)
                        calendarMonthView.focusSelectedDate()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN)
                        openAllApps()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (i > 0) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT)
                            dockBand.getChildAt(i - 1)?.requestFocus()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (i < dockApps.lastIndex) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT)
                            dockBand.getChildAt(i + 1)?.requestFocus()
                        }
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
            btnCalendarSetup.requestFocus()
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
            onOpenFamilyBoard = { openFamilyBoardDialog() },
            onSyncRequested = {
                withContext(Dispatchers.Main) {
                    updateClockAndDate()
                    refreshApps(preserveFocus = false)
                    launch { performWeatherSync() }
                    launch { performNotesSync() }
                    performCalendarSync()
                }
            }
        ).show()
    }

    private fun openFamilyBoardDialog() {
        FamilyBoardDialog(
            context = this,
            scope = scope,
            bridgeUrl = findBridgeUrl(),
            initialNotes = familyNotes,
            onDeleteNote = { noteId ->
                val url = findBridgeUrl() ?: return@FamilyBoardDialog null
                val updated = familyNoteRepo.deleteNoteFromBridge(url, noteId)
                if (updated != null) {
                    familyNotes = updated
                    boardPageIndex = 0
                    lastNotesSyncedMs = System.currentTimeMillis()
                    renderFamilyBoard()
                }
                updated
            },
            onRefreshNotes = {
                val url = findBridgeUrl() ?: return@FamilyBoardDialog null
                val fresh = familyNoteRepo.syncFromBridge(url)
                if (fresh != null) {
                    familyNotes = fresh
                    boardPageIndex = 0
                    lastNotesSyncedMs = System.currentTimeMillis()
                    renderFamilyBoard()
                }
                fresh
            }
        ).apply {
            setOnDismissListener {
                if (allAppsOverlay.visibility != View.VISIBLE) {
                    returnToDefaultDockState()
                }
            }
        }.show()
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
            renderSyncStatus(fromCache = false, errorMsg = null)
            return 0
        }
        tvSyncStatus.text = getString(R.string.label_syncing)
        val result = calendarRepo.sync(sources)
        val changed = result.events != allEvents || result.calendars != discoveredCalendars
        allEvents = result.events
        discoveredCalendars = result.calendars
        lastSyncedMs = result.syncedAtEpochMs
        if (changed) {
            applyCalendarFilterAndRender()
        }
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
        val days = snapshot.daily.take(3)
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
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    marginEnd = dp(4)
                }
            }
            row.addView(icon)

            val tvRain = TextView(this).apply {
                text = "${day.rainProb}%"
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(
                    Color.parseColor(if (day.rainProb >= 15) "#6BA3D6" else "#6E7887")
                )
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

    private fun findBridgeUrl(): String? {
        val sources = prefs.getCalendarSources()
        return sources.firstOrNull { it.enabled && it.id == SetupHttpServer.BRIDGE_SOURCE_ID }?.url
            ?: sources.firstOrNull { it.enabled && it.url.contains("script.google.com/macros/") }?.url
            ?: sources.firstOrNull { it.id == SetupHttpServer.BRIDGE_SOURCE_ID }?.url
    }

    private suspend fun performNotesSync() {
        val url = findBridgeUrl() ?: return
        val fresh = familyNoteRepo.syncFromBridge(url) ?: return
        lastNotesSyncedMs = System.currentTimeMillis()
        if (fresh != familyNotes) {
            familyNotes = fresh
            boardPageIndex = 0
            renderFamilyBoard()
        }
    }

    private fun startNoteSync() {
        noteSyncJob?.cancel()
        noteSyncJob = scope.launch {
            while (isActive) {
                delay(120_000L) // Ultra-lightweight <1 KB poll every 2 minutes
                performNotesSync()
            }
        }
    }

    private fun startBoardRotation() {
        boardRotateJob?.cancel()
        boardRotateJob = scope.launch {
            while (isActive) {
                delay(10_000L)
                if (familyNotes.size > 3) {
                    val totalPages = (familyNotes.size + 2) / 3
                    boardPageIndex = (boardPageIndex + 1) % totalPages
                    renderFamilyBoard()
                }
            }
        }
    }

    private fun renderFamilyBoard() {
        familyBoardContainer.removeAllViews()
        if (familyNotes.isEmpty()) {
            tvBoardPage.text = "掃碼留言"
            val empty = TextView(this).apply {
                text = "尚無留言\n按右上角「日曆／天氣」→「留言板 QR」\n用手機掃碼即可留言"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setLineSpacing(dp(4).toFloat(), 1f)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            }
            familyBoardContainer.addView(empty)
            return
        }

        val pageSize = 3
        val totalPages = (familyNotes.size + pageSize - 1) / pageSize
        if (boardPageIndex >= totalPages) boardPageIndex = 0
        tvBoardPage.text = if (totalPages > 1) {
            "${boardPageIndex + 1} / $totalPages"
        } else {
            "${familyNotes.size} 則"
        }

        val start = boardPageIndex * pageSize
        val pageItems = familyNotes.subList(start, (start + pageSize).coerceAtMost(familyNotes.size))
        val now = System.currentTimeMillis()

        for ((idx, note) in pageItems.withIndex()) {
            val accent = safeColor(note.colorHex)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    setStroke(dp(1), Color.argb(56, Color.red(accent), Color.green(accent), Color.blue(accent)))
                }
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply {
                    if (idx < pageSize - 1) bottomMargin = dp(6)
                }
            }

            val bar = View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(accent)
                }
                layoutParams = LinearLayout.LayoutParams(dp(3), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                    marginEnd = dp(8)
                    topMargin = dp(1)
                    bottomMargin = dp(1)
                }
            }
            card.addView(bar)

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val metaRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val pinMark = if (note.pinned) "📌 " else ""
            val tvAuthor = TextView(this).apply {
                text = "$pinMark${note.icon} ${note.author}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(Color.parseColor("#D4DAE3"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTime = TextView(this).apply {
                text = note.relativeTimeLabel(now)
                fontFeatureSettings = "tnum"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                setTextColor(Color.parseColor("#8A94A3"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(6)
                }
            }
            metaRow.addView(tvAuthor)
            metaRow.addView(tvTime)
            col.addView(metaRow)

            val tvText = TextView(this).apply {
                text = note.text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setLineSpacing(dp(1).toFloat(), 1f)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            col.addView(tvText)

            card.addView(col)
            familyBoardContainer.addView(card)
        }
        // Fill remaining slots with transparent spacers so 1–2 notes keep crisp uniform card height
        val remainingSlots = pageSize - pageItems.size
        for (s in 0 until remainingSlots) {
            val spacer = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    if (pageItems.size + s < pageSize - 1) bottomMargin = dp(6)
                }
            }
            familyBoardContainer.addView(spacer)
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
        tvSyncStatus.text = "上次同步 %02d:%02d".format(t.hour, t.minute)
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

    @Suppress("DEPRECATION")
    private fun updateNetworkLabel() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        when {
            caps == null -> ivNetworkStatus.setNetworkState(NetworkStatusIconView.NetworkType.OFFLINE, 0)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                ivNetworkStatus.setNetworkState(NetworkStatusIconView.NetworkType.ETHERNET, 4)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                val rssi = resolveWifiRssi(caps)
                ivNetworkStatus.setNetworkState(NetworkStatusIconView.NetworkType.WIFI, rssiToSignalLevel(rssi))
            }
            else -> ivNetworkStatus.setNetworkState(NetworkStatusIconView.NetworkType.WIFI, 4)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveWifiRssi(caps: NetworkCapabilities): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val s = caps.signalStrength
            if (s != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && s > -127) {
                return s
            }
        }
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.connectionInfo?.rssi ?: -60
        } catch (_: Exception) {
            -60
        }
    }

    private fun rssiToSignalLevel(rssi: Int): Int = when {
        rssi <= -100 -> 1
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -78 -> 2
        else -> 1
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
