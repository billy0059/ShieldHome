package tw.shield.home.screensaver

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.service.dreams.DreamService
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tw.shield.home.R
import tw.shield.home.calendar.CalendarEvent
import tw.shield.home.calendar.CalendarRepository
import tw.shield.home.calendar.DiscoveredCalendar
import tw.shield.home.data.LauncherPrefs
import tw.shield.home.net.SetupHttpServer
import tw.shield.home.notes.FamilyNote
import tw.shield.home.notes.FamilyNoteRepository
import tw.shield.home.ui.CalendarMonthView
import tw.shield.home.ui.WeatherIconView
import tw.shield.home.weather.WeatherRepository
import tw.shield.home.weather.WeatherSnapshot
import tw.shield.home.weather.WmoWeather
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * Native Android TV / Google TV DreamService (Screensaver) displaying live Shield Home calendar
 * events and weather with OLED burn-in protection (cross-fading StandBy clock + Monthly board + pixel drift).
 */
class CalendarDreamService : DreamService() {

    private var dreamScope: CoroutineScope? = null
    private var tickJob: Job? = null
    private var rotateJob: Job? = null
    private var noteRotateJob: Job? = null

    private lateinit var prefs: LauncherPrefs
    private lateinit var calendarRepo: CalendarRepository
    private lateinit var weatherRepo: WeatherRepository
    private lateinit var familyNoteRepo: FamilyNoteRepository

    private lateinit var driftContainer: FrameLayout
    private lateinit var standbyPage: LinearLayout
    private lateinit var monthPage: LinearLayout

    // Page 1 (StandBy) views
    private lateinit var tvClockLarge: TextView
    private lateinit var tvDateLarge: TextView
    private lateinit var ivWeatherIcon: WeatherIconView
    private lateinit var tvWeatherTemp: TextView
    private lateinit var tvWeatherCityCond: TextView
    private lateinit var tvWeatherMeta: TextView
    private lateinit var dreamNoteCard: LinearLayout
    private lateinit var dreamNoteBar: View
    private lateinit var tvDreamNoteMeta: TextView
    private lateinit var tvDreamNoteText: TextView
    private lateinit var tvTodayHeader: TextView
    private lateinit var todayEventsContainer: LinearLayout
    private lateinit var upcomingContainer: LinearLayout

    // Page 2 (Monthly Calendar Board) views
    private lateinit var tvMonthTitle: TextView
    private lateinit var tvMonthTodaySub: TextView
    private lateinit var ivMiniWeatherIcon: WeatherIconView
    private lateinit var tvMiniWeatherText: TextView
    private lateinit var tvMiniClock: TextView
    private lateinit var monthCalendarView: CalendarMonthView

    private var visibleEvents: List<CalendarEvent> = emptyList()
    private var discoveredCalendars: List<DiscoveredCalendar> = emptyList()
    private var familyNotes: List<FamilyNote> = emptyList()
    private var dreamNoteIndex: Int = 0
    private var lastCalendarSyncedMs: Long = 0L
    private var lastWeatherSyncedMs: Long = 0L
    private var lastNotesSyncedMs: Long = 0L
    private var showingMonthPage: Boolean = false
    private var driftStep: Int = 0

    // Safe OLED pixel-drift path in dp (x, y)
    private val driftOffsetsDp = arrayOf(
        0f to 0f,
        10f to -6f,
        -12f to -4f,
        8f to 7f,
        -10f to 6f,
        14f to 2f,
        -6f to -8f,
        4f to 4f
    )

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true

        setContentView(R.layout.dream_calendar)

        prefs = LauncherPrefs(this)
        calendarRepo = CalendarRepository(this)
        weatherRepo = WeatherRepository(this)
        familyNoteRepo = FamilyNoteRepository(this)

        bindViews()
        renderClockAndDate()
        loadAndRenderCachedData()
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        dreamScope = scope

        // Refresh stale calendar & weather quietly in background
        scope.launch { refreshStaleDataIfNeeded() }

        // Clock + date refresh every 15s (also handles midnight rollover, late-night dimness, and fresh note timestamps)
        tickJob = scope.launch {
            var lastDate = LocalDate.now()
            while (isActive) {
                renderClockAndDate()
                if (familyNotes.isNotEmpty()) {
                    renderDreamNote()
                }
                val nowDate = LocalDate.now()
                if (nowDate != lastDate) {
                    lastDate = nowDate
                    renderCalendarViews()
                }
                delay(15_000L)
            }
        }

        // Smooth OLED-safe cross-fade between StandBy page and Monthly Board every 35s + pixel drift
        rotateJob = scope.launch {
            while (isActive) {
                delay(35_000L)
                togglePageWithDrift()
                refreshStaleDataIfNeeded()
            }
        }

        // Smooth 12-second independent note rotation while on StandBy page when multiple notes exist
        noteRotateJob = scope.launch {
            while (isActive) {
                delay(12_000L)
                if (!showingMonthPage && familyNotes.size > 1) {
                    crossfadeNextDreamNote()
                }
            }
        }
    }

    override fun onDreamingStopped() {
        super.onDreamingStopped()
        tickJob?.cancel()
        rotateJob?.cancel()
        noteRotateJob?.cancel()
        dreamScope?.cancel()
        dreamScope = null
        if (::standbyPage.isInitialized) standbyPage.animate().cancel()
        if (::monthPage.isInitialized) monthPage.animate().cancel()
        if (::dreamNoteCard.isInitialized) dreamNoteCard.animate().cancel()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        dreamScope?.cancel()
        dreamScope = null
        visibleEvents = emptyList()
        discoveredCalendars = emptyList()
        familyNotes = emptyList()
        if (::todayEventsContainer.isInitialized) todayEventsContainer.removeAllViews()
        if (::upcomingContainer.isInitialized) upcomingContainer.removeAllViews()
        if (::monthCalendarView.isInitialized) monthCalendarView.setEvents(emptyList())
    }

    private fun bindViews() {
        driftContainer = findViewById(R.id.dreamDriftContainer)
        standbyPage = findViewById(R.id.dreamStandbyPage)
        monthPage = findViewById(R.id.dreamMonthPage)

        tvClockLarge = findViewById(R.id.dreamClockLarge)
        tvDateLarge = findViewById(R.id.dreamDateLarge)
        ivWeatherIcon = findViewById(R.id.dreamWeatherIcon)
        tvWeatherTemp = findViewById(R.id.dreamWeatherTemp)
        tvWeatherCityCond = findViewById(R.id.dreamWeatherCityCond)
        tvWeatherMeta = findViewById(R.id.dreamWeatherMeta)
        dreamNoteCard = findViewById(R.id.dreamNoteCard)
        dreamNoteBar = findViewById(R.id.dreamNoteBar)
        tvDreamNoteMeta = findViewById(R.id.dreamNoteMeta)
        tvDreamNoteText = findViewById(R.id.dreamNoteText)
        tvTodayHeader = findViewById(R.id.dreamTodayHeader)
        todayEventsContainer = findViewById(R.id.dreamTodayEventsContainer)
        upcomingContainer = findViewById(R.id.dreamUpcomingContainer)

        tvMonthTitle = findViewById(R.id.dreamMonthTitle)
        tvMonthTodaySub = findViewById(R.id.dreamMonthTodaySub)
        ivMiniWeatherIcon = findViewById(R.id.dreamMiniWeatherIcon)
        tvMiniWeatherText = findViewById(R.id.dreamMiniWeatherText)
        tvMiniClock = findViewById(R.id.dreamMiniClock)
        monthCalendarView = findViewById(R.id.dreamCalendarMonthView)

        monthCalendarView.setSelectionHighlightVisible(false)
    }

    private fun loadAndRenderCachedData() {
        val cachedCal = calendarRepo.loadCached()
        lastCalendarSyncedMs = cachedCal.syncedAtEpochMs
        discoveredCalendars = cachedCal.calendars
        visibleEvents = filterVisibleEvents(cachedCal.events)
        renderCalendarViews()

        val cachedWeather = weatherRepo.loadCached()
        if (cachedWeather != null) {
            lastWeatherSyncedMs = cachedWeather.updatedAtEpochMs
            renderWeather(cachedWeather)
        }

        familyNotes = familyNoteRepo.loadCached()
        renderDreamNote()
    }

    private fun findBridgeUrl(): String? {
        val sources = prefs.getCalendarSources()
        return sources.firstOrNull { it.enabled && it.id == SetupHttpServer.BRIDGE_SOURCE_ID }?.url
            ?: sources.firstOrNull { it.enabled && it.url.contains("script.google.com/macros/") }?.url
            ?: sources.firstOrNull { it.id == SetupHttpServer.BRIDGE_SOURCE_ID }?.url
    }

    private suspend fun refreshStaleDataIfNeeded() {
        val intervalMs = prefs.syncIntervalMinutes * 60_000L
        val now = System.currentTimeMillis()
        val sources = prefs.getCalendarSources()
        if (sources.any { it.enabled } && now - lastCalendarSyncedMs > intervalMs) {
            val res = calendarRepo.sync(sources)
            lastCalendarSyncedMs = res.syncedAtEpochMs
            discoveredCalendars = res.calendars
            visibleEvents = filterVisibleEvents(res.events)
            renderCalendarViews()
        }
        if (now - lastWeatherSyncedMs > intervalMs) {
            val w = weatherRepo.sync(prefs.getWeatherLocation())
            if (w != null) {
                lastWeatherSyncedMs = w.updatedAtEpochMs
                renderWeather(w)
            }
        }
        val bridgeUrl = findBridgeUrl()
        if (bridgeUrl != null && now - lastNotesSyncedMs > 120_000L) {
            val freshNotes = familyNoteRepo.syncFromBridge(bridgeUrl)
            if (freshNotes != null) {
                lastNotesSyncedMs = System.currentTimeMillis()
                familyNotes = freshNotes
                renderDreamNote()
            }
        }
    }

    private fun crossfadeNextDreamNote() {
        if (familyNotes.size <= 1) return
        dreamNoteCard.animate().cancel()
        dreamNoteCard.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction {
                dreamNoteIndex = (dreamNoteIndex + 1) % familyNotes.size
                renderDreamNote()
                dreamNoteCard.animate()
                    .alpha(1f)
                    .setDuration(300L)
                    .start()
            }
            .start()
    }

    private fun renderDreamNote() {
        if (familyNotes.isEmpty()) {
            dreamNoteCard.visibility = View.GONE
            return
        }
        val idx = dreamNoteIndex % familyNotes.size
        val note = familyNotes[idx]
        val accent = safeColor(note.colorHex)
        val now = System.currentTimeMillis()
        val fresh = note.isFresh(now)
        dreamNoteCard.visibility = View.VISIBLE
        dreamNoteCard.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.argb(if (fresh) 44 else 30, Color.red(accent), Color.green(accent), Color.blue(accent)))
            setStroke(dp(1), Color.argb(if (fresh) 108 else 60, Color.red(accent), Color.green(accent), Color.blue(accent)))
        }
        dreamNoteBar.background = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(accent)
        }
        val pinStr = if (note.pinned) "📌 " else ""
        val freshDot = if (fresh) "● " else ""
        val expiryStr = note.expiryLabel(now)
        val expirySuffix = if (expiryStr.isNotEmpty()) " · $expiryStr" else ""
        val countSuffix = if (familyNotes.size > 1) " · ${idx + 1}/${familyNotes.size}" else ""
        tvDreamNoteMeta.setTextColor(Color.parseColor(if (fresh) "#9CD2FF" else "#B8C7D9"))
        tvDreamNoteMeta.text = "$pinStr${note.icon} ${note.author} · $freshDot${note.relativeTimeLabel(now)}$expirySuffix$countSuffix"
        tvDreamNoteText.text = note.text
    }

    private fun filterVisibleEvents(events: List<CalendarEvent>): List<CalendarEvent> {
        val disabled = prefs.getDisabledCalendarIds()
        if (disabled.isEmpty()) return events
        return events.filterNot { ev ->
            (ev.calendarId.isNotBlank() && ev.calendarId in disabled) ||
                ev.sourceId in disabled
        }
    }

    private fun renderClockAndDate() {
        val nowTime = LocalTime.now()
        val nowDate = LocalDate.now()
        val timeStr = if (prefs.is24Hour) {
            nowTime.format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            nowTime.format(DateTimeFormatter.ofPattern("h:mm a"))
        }
        val dow = chineseWeekday(nowDate.dayOfWeek)
        tvClockLarge.text = timeStr
        tvMiniClock.text = timeStr
        tvDateLarge.text = "${nowDate.year} 年 ${nowDate.monthValue} 月 ${nowDate.dayOfMonth} 日 · 星期$dow"
        tvTodayHeader.text = "今天 · ${nowDate.monthValue} 月 ${nowDate.dayOfMonth} 日（$dow）"
        tvMonthTitle.text = "${nowDate.year} 年 ${nowDate.monthValue} 月"
        tvMonthTodaySub.text = "今天 ${nowDate.monthValue} 月 ${nowDate.dayOfMonth} 日 · 星期$dow"

        // Gently dim screensaver brightness late at night (23:00–06:59) for bedroom comfort
        val isLateNight = nowTime.hour >= 23 || nowTime.hour < 7
        driftContainer.alpha = if (isLateNight) 0.86f else 1.0f
    }

    private fun renderWeather(w: WeatherSnapshot) {
        val tempStr = "${w.currentTemp.roundToInt()}°"
        val cond = WmoWeather.labelOf(w.weatherCode)

        ivWeatherIcon.setWeather(w.weatherCode, w.isDay)
        tvWeatherTemp.text = tempStr
        tvWeatherCityCond.text = "${w.locationName} · $cond"

        val today = w.daily.firstOrNull()
        tvWeatherMeta.text = if (today != null) {
            "體感 ${w.apparentTemp.roundToInt()}° · 高 ${today.tempMax.roundToInt()}° 低 ${today.tempMin.roundToInt()}° · 降雨 ${today.rainProb}%"
        } else {
            "體感 ${w.apparentTemp.roundToInt()}° · 濕度 ${w.humidity}%"
        }

        ivMiniWeatherIcon.setWeather(w.weatherCode, w.isDay)
        tvMiniWeatherText.text = "${w.locationName} $tempStr $cond"
    }

    private fun renderCalendarViews() {
        val today = LocalDate.now()
        val showMemberTag = discoveredCalendars.count { it.id !in prefs.getDisabledCalendarIds() } > 1

        // 1. Monthly board (Page 2)
        monthCalendarView.setEvents(visibleEvents)
        monthCalendarView.showMonth(YearMonth.from(today), selectDate = today, requestCellFocus = false)
        monthCalendarView.setSelectionHighlightVisible(false)

        // 2. Today's events on StandBy (Page 1)
        todayEventsContainer.removeAllViews()
        val todayEvents = visibleEvents.filter { it.spansDate(today) }
        if (todayEvents.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.label_no_events_today)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_muted))
                setPadding(0, dp(4), 0, dp(4))
            }
            todayEventsContainer.addView(empty)
        } else {
            for (ev in todayEvents.take(3)) {
                todayEventsContainer.addView(buildStandbyTodayRow(ev, showMemberTag))
            }
            if (todayEvents.size > 3) {
                val more = TextView(this).apply {
                    text = "還有 ${todayEvents.size - 3} 筆行程"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_muted))
                    setPadding(dp(12), dp(2), 0, 0)
                }
                todayEventsContainer.addView(more)
            }
        }

        // 3. Upcoming events on StandBy (Page 1: up to 5)
        upcomingContainer.removeAllViews()
        val upcoming = visibleEvents
            .filter { !it.startDate.isBefore(today.plusDays(1)) }
            .take(5)

        if (upcoming.isEmpty()) {
            val none = TextView(this).apply {
                text = "目前沒有未來排定行程"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_dim))
            }
            upcomingContainer.addView(none)
        } else {
            for (ev in upcoming) {
                upcomingContainer.addView(buildStandbyUpcomingRow(ev, today.year))
            }
        }
    }

    private fun togglePageWithDrift() {
        showingMonthPage = !showingMonthPage
        if (!showingMonthPage && familyNotes.size > 1) {
            dreamNoteIndex = (dreamNoteIndex + 1) % familyNotes.size
            renderDreamNote()
        }
        val incoming = if (showingMonthPage) monthPage else standbyPage
        val outgoing = if (showingMonthPage) standbyPage else monthPage

        driftStep = (driftStep + 1) % driftOffsetsDp.size
        val (dxDp, dyDp) = driftOffsetsDp[driftStep]

        outgoing.animate()
            .alpha(0f)
            .setDuration(700L)
            .withEndAction {
                outgoing.visibility = View.GONE
                driftContainer.translationX = dp(dxDp).toFloat()
                driftContainer.translationY = dp(dyDp).toFloat()
                incoming.alpha = 0f
                incoming.visibility = View.VISIBLE
                incoming.animate()
                    .alpha(1f)
                    .setDuration(800L)
                    .start()
            }
            .start()
    }

    private fun buildStandbyTodayRow(ev: CalendarEvent, showMemberTag: Boolean): View {
        val accent = safeColor(ev.colorHex)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }
            setPadding(dp(12), dp(9), dp(14), dp(9))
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
                setColor(accent)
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

        val tvTitle = TextView(this).apply {
            text = ev.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(tvTitle)

        val metaParts = mutableListOf(ev.formattedTimeRange(prefs.is24Hour))
        if (ev.location.isNotBlank()) metaParts.add(ev.location)
        if (showMemberTag && ev.sourceName.isNotBlank()) metaParts.add(ev.sourceName)
        val tvMeta = TextView(this).apply {
            text = metaParts.joinToString(" · ")
            fontFeatureSettings = "tnum"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_secondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(tvMeta)
        row.addView(col)
        return row
    }

    private fun buildStandbyUpcomingRow(ev: CalendarEvent, currentYear: Int): View {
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

        val dateStr = if (ev.startDate.year != currentYear) {
            "${ev.startDate.year}/${ev.startDate.monthValue}/${ev.startDate.dayOfMonth}"
        } else {
            "${ev.startDate.monthValue}/${ev.startDate.dayOfMonth} (${chineseWeekday(ev.startDate.dayOfWeek)})"
        }
        val tvDate = TextView(this).apply {
            text = dateStr
            fontFeatureSettings = "tnum"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_secondary))
            minWidth = dp(78)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }
        row.addView(tvDate)

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(safeColor(ev.colorHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                marginEnd = dp(10)
            }
        }
        row.addView(dot)

        val tvTitle = TextView(this).apply {
            text = ev.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(ContextCompat.getColor(this@CalendarDreamService, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(tvTitle)
        return row
    }

    private fun chineseWeekday(dow: DayOfWeek?): String = when (dow) {
        DayOfWeek.SUNDAY -> "日"
        DayOfWeek.MONDAY -> "一"
        DayOfWeek.TUESDAY -> "二"
        DayOfWeek.WEDNESDAY -> "三"
        DayOfWeek.THURSDAY -> "四"
        DayOfWeek.FRIDAY -> "五"
        DayOfWeek.SATURDAY -> "六"
        else -> ""
    }

    private fun safeColor(hex: String): Int = try {
        Color.parseColor(hex)
    } catch (_: Exception) {
        Color.parseColor("#6BA3D6")
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()
}
