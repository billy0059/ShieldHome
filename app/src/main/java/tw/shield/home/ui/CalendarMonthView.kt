package tw.shield.home.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import tw.shield.home.R
import tw.shield.home.calendar.CalendarEvent
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/**
 * Full-grid Sunday-start Calendar Widget view for Android TV.
 * Dynamically adapts between 5 and 6 week rows and displays up to 2 frosted-glow title pills
 * directly inside each date cell, with "+N" overflow badge and deterministic D-Pad navigation.
 */
class CalendarMonthView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    var onDateSelected: ((LocalDate) -> Unit)? = null
    var onMonthChanged: ((YearMonth) -> Unit)? = null
    var onNavigateUpOut: (() -> Unit)? = null
    var onNavigateDownOut: (() -> Unit)? = null
    var onDateActivated: ((LocalDate) -> Unit)? = null

    companion object {
        private val TF_MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val TF_BOLD: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        private val TF_REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private var displayedMonth: YearMonth = YearMonth.now()
    private var selectedDate: LocalDate = LocalDate.now()
    private var allEvents: List<CalendarEvent> = emptyList()
    private var showSelectedHighlight: Boolean = false
    private var activeRowCount: Int = 6
    private var hasRenderedOnce: Boolean = false

    private val rowLayouts = ArrayList<LinearLayout>(6)
    private val cells = ArrayList<DayCellViews>(42)
    private val cellDates = arrayOfNulls<LocalDate>(42)

    private class DayCellViews(
        val container: LinearLayout,
        val dayNumber: TextView,
        val eventsContainer: LinearLayout,
        val ellipsisView: TextView
    )

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        buildWeekdayHeader()
        buildGridRows()
    }

    fun getDisplayedMonth(): YearMonth = displayedMonth

    fun getSelectedDate(): LocalDate = selectedDate

    fun setSelectionHighlightVisible(visible: Boolean) {
        if (showSelectedHighlight != visible) {
            showSelectedHighlight = visible
            updateSelectedStates()
        }
    }

    fun setEvents(events: List<CalendarEvent>) {
        if (hasRenderedOnce && events == allEvents) return
        allEvents = events
        renderMonth()
    }

    fun showMonth(month: YearMonth, selectDate: LocalDate? = null, requestCellFocus: Boolean = false) {
        displayedMonth = month
        selectedDate = selectDate ?: if (YearMonth.from(selectedDate) == month) {
            selectedDate
        } else if (month == YearMonth.now()) {
            LocalDate.now()
        } else {
            month.atDay(1)
        }
        renderMonth()
        onMonthChanged?.invoke(displayedMonth)
        onDateSelected?.invoke(selectedDate)
        if (requestCellFocus) {
            focusDate(selectedDate)
        }
    }

    fun jumpToToday(requestCellFocus: Boolean = false) {
        val today = LocalDate.now()
        showMonth(YearMonth.from(today), selectDate = today, requestCellFocus = requestCellFocus)
    }

    fun focusSelectedDate() {
        focusDate(selectedDate)
    }

    private fun focusDate(target: LocalDate) {
        val activeCellCount = activeRowCount * 7
        val idx = (0 until activeCellCount).firstOrNull { cellDates[it] == target } ?: -1
        if (idx >= 0) {
            cells[idx].container.requestFocus()
        } else {
            cells.firstOrNull()?.container?.requestFocus()
        }
    }

    private fun buildWeekdayHeader() {
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(2)
            }
        }
        val labels = arrayOf("日", "一", "二", "三", "四", "五", "六")
        for (i in labels.indices) {
            val tv = TextView(context).apply {
                text = labels[i]
                gravity = Gravity.START
                setPadding(dp(5), 0, 0, 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = TF_MEDIUM
                setTextColor(
                    when (i) {
                        0 -> ContextCompat.getColor(context, R.color.text_sunday)
                        6 -> ContextCompat.getColor(context, R.color.text_saturday)
                        else -> ContextCompat.getColor(context, R.color.text_secondary)
                    }
                )
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
            header.addView(tv)
        }
        addView(header)
    }

    private fun buildGridRows() {
        for (row in 0 until 6) {
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            }
            for (col in 0 until 7) {
                val index = row * 7 + col
                val cell = createDayCell(index, row)
                cells.add(cell)
                rowLayout.addView(cell.container)
            }
            rowLayouts.add(rowLayout)
            addView(rowLayout)
        }
    }

    private fun createDayCell(index: Int, row: Int): DayCellViews {
        val container = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.TOP
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            background = ContextCompat.getDrawable(context, R.drawable.bg_day_cell)
            setPadding(dp(3.5f), dp(1.5f), dp(3.5f), dp(1.0f))
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                val m = dp(1.0f)
                setMargins(m, m, m, m)
            }
        }

        val dayNumber = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            val badgeSize = dp(14f)
            layoutParams = LayoutParams(badgeSize, badgeSize)
        }

        val eventsContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(1.0f)
            }
        }

        val ellipsisView = TextView(context).apply {
            text = "…"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            includeFontPadding = false
            setTextColor(Color.parseColor("#9AA4B2"))
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(7f))
        }

        container.addView(dayNumber)
        container.addView(eventsContainer)
        container.addView(ellipsisView)

        container.setOnFocusChangeListener { v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) 1.03f else 1.0f)
                .scaleY(if (hasFocus) 1.03f else 1.0f)
                .setDuration(110L)
                .start()
            if (hasFocus) {
                v.elevation = dp(4).toFloat()
                val d = cellDates[index] ?: return@setOnFocusChangeListener
                if (d != selectedDate) {
                    selectedDate = d
                    updateSelectedStates()
                    onDateSelected?.invoke(d)
                }
            } else {
                v.elevation = 0f
            }
        }

        container.setOnClickListener {
            val d = cellDates[index] ?: return@setOnClickListener
            if (YearMonth.from(d) != displayedMonth) {
                showMonth(YearMonth.from(d), selectDate = d, requestCellFocus = true)
            } else {
                onDateActivated?.invoke(d)
            }
        }

        // Deterministic D-Pad navigation across the dynamic 5x7 or 6x7 grid and month boundaries
        container.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val maxActiveIndex = activeRowCount * 7 - 1
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (row == 0) {
                        onNavigateUpOut?.invoke()
                        true
                    } else {
                        cells[index - 7].container.requestFocus()
                        true
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (row >= activeRowCount - 1) {
                        onNavigateDownOut?.invoke()
                        true
                    } else {
                        cells[index + 7].container.requestFocus()
                        true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (index > 0) {
                        cells[index - 1].container.requestFocus()
                    } else {
                        val prevDate = (cellDates[0] ?: displayedMonth.atDay(1)).minusDays(1)
                        showMonth(YearMonth.from(prevDate), selectDate = prevDate, requestCellFocus = true)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (index < maxActiveIndex) {
                        cells[index + 1].container.requestFocus()
                    } else {
                        val nextDate = (cellDates[maxActiveIndex] ?: displayedMonth.atEndOfMonth()).plusDays(1)
                        showMonth(YearMonth.from(nextDate), selectDate = nextDate, requestCellFocus = true)
                    }
                    true
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    showMonth(displayedMonth.minusMonths(1), requestCellFocus = true)
                    true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    showMonth(displayedMonth.plusMonths(1), requestCellFocus = true)
                    true
                }
                else -> false
            }
        }

        return DayCellViews(container, dayNumber, eventsContainer, ellipsisView)
    }

    private fun renderMonth() {
        hasRenderedOnce = true
        val firstOfMonth = displayedMonth.atDay(1)
        val lastOfMonth = displayedMonth.atEndOfMonth()
        val gridStart = firstOfMonth.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))

        // Dynamically show 5 rows when the month fits in 5 weeks, 6 rows only when needed
        val daysCovered = java.time.temporal.ChronoUnit.DAYS.between(gridStart, lastOfMonth).toInt() + 1
        activeRowCount = if (daysCovered <= 35) 5 else 6
        for (r in 0 until 6) {
            rowLayouts[r].visibility = if (r < activeRowCount) VISIBLE else GONE
        }

        val activeCells = activeRowCount * 7
        val gridEnd = gridStart.plusDays((activeCells - 1).toLong())
        val today = LocalDate.now()

        // Pre-bucket events per day for O(1) cell rendering
        val eventsByDate = HashMap<LocalDate, MutableList<CalendarEvent>>(activeCells)
        for (ev in allEvents) {
            if (ev.endDate.isBefore(gridStart) || ev.startDate.isAfter(gridEnd)) continue
            var cur = if (ev.startDate.isBefore(gridStart)) gridStart else ev.startDate
            val stop = if (ev.endDate.isAfter(gridEnd)) gridEnd else ev.endDate
            while (!cur.isAfter(stop)) {
                eventsByDate.getOrPut(cur) { mutableListOf() }.add(ev)
                cur = cur.plusDays(1)
            }
        }

        val primaryColor = ContextCompat.getColor(context, R.color.text_primary)
        val dimColor = ContextCompat.getColor(context, R.color.text_dim)
        val sundayColor = ContextCompat.getColor(context, R.color.text_sunday)
        val saturdayColor = ContextCompat.getColor(context, R.color.text_saturday)
        val todayFg = ContextCompat.getColor(context, R.color.today_fg)
        val isCompact6Rows = activeRowCount >= 6

        for (i in 0 until 42) {
            val date = gridStart.plusDays(i.toLong())
            cellDates[i] = date
            if (i >= activeCells) continue

            val cell = cells[i]
            val inCurrentMonth = YearMonth.from(date) == displayedMonth
            val isToday = date == today
            val dayEvents = eventsByDate[date].orEmpty()
            val hasThreeOrMore = dayEvents.size >= 3
            val hasOverflow = dayEvents.size > 3

            val badgeDp = when {
                isCompact6Rows && hasOverflow -> 12.5f
                isCompact6Rows -> 14.0f
                else -> 16.0f
            }
            val badgePx = dp(badgeDp)
            if (cell.dayNumber.layoutParams.height != badgePx) {
                cell.dayNumber.layoutParams = LayoutParams(badgePx, badgePx)
            }
            cell.dayNumber.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                when {
                    isCompact6Rows && hasOverflow -> 9.2f
                    isCompact6Rows -> 9.8f
                    else -> 10.6f
                }
            )
            cell.dayNumber.text = date.dayOfMonth.toString()
            if (isToday) {
                cell.dayNumber.background = ContextCompat.getDrawable(context, R.drawable.bg_today_badge)
                cell.dayNumber.setTextColor(todayFg)
                cell.dayNumber.typeface = TF_BOLD
            } else {
                cell.dayNumber.background = null
                cell.dayNumber.typeface = TF_REGULAR
                cell.dayNumber.setTextColor(
                    when {
                        !inCurrentMonth -> dimColor
                        date.dayOfWeek == DayOfWeek.SUNDAY -> sundayColor
                        date.dayOfWeek == DayOfWeek.SATURDAY -> saturdayColor
                        else -> primaryColor
                    }
                )
            }

            // Inline frosted-glow event pills (title only, up to 3 per day; "..." row at bottom when > 3)
            cell.eventsContainer.removeAllViews()
            val maxPills = 3
            val shown = dayEvents.take(maxPills)
            val dense = isCompact6Rows && hasThreeOrMore
            for (ev in shown) {
                cell.eventsContainer.addView(
                    buildEventPill(
                        ev = ev,
                        inCurrentMonth = inCurrentMonth,
                        compact6Rows = isCompact6Rows,
                        dense = dense,
                        withEllipsisRow = hasOverflow
                    )
                )
            }

            if (hasOverflow) {
                cell.ellipsisView.text = "..."
                cell.ellipsisView.alpha = if (inCurrentMonth) 0.9f else 0.4f
                cell.ellipsisView.visibility = VISIBLE
            } else {
                cell.ellipsisView.visibility = GONE
            }
        }
        updateSelectedStates()
    }

    private fun buildEventPill(
        ev: CalendarEvent,
        inCurrentMonth: Boolean,
        compact6Rows: Boolean,
        dense: Boolean,
        withEllipsisRow: Boolean
    ): View {
        val accent = safeParseColor(ev.colorHex)
        val pillHeight = dp(
            when {
                compact6Rows && withEllipsisRow -> 9.8f
                dense -> 11.0f
                compact6Rows -> 12.0f
                withEllipsisRow -> 12.0f
                else -> 13.8f
            }
        )
        val textSp = when {
            compact6Rows && withEllipsisRow -> 7.6f
            dense -> 8.2f
            compact6Rows -> 8.6f
            withEllipsisRow -> 8.6f
            else -> 9.4f
        }
        val gapBottom = dp(if (dense || withEllipsisRow) 1.0f else 1.5f)

        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = if (inCurrentMonth) 1f else 0.38f
            background = GradientDrawable().apply {
                cornerRadius = dp(3.0f).toFloat()
                setColor(adjustAlpha(accent, 0.22f))
            }
            setPadding(0, 0, dp(3), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, pillHeight).apply {
                bottomMargin = gapBottom
            }
        }

        val leftBar = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(
                    dp(3.5f).toFloat(), dp(3.5f).toFloat(),
                    0f, 0f,
                    0f, 0f,
                    dp(3.5f).toFloat(), dp(3.5f).toFloat()
                )
                setColor(accent)
            }
            layoutParams = LayoutParams(dp(2.5f), LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(3.5f)
            }
        }
        pill.addView(leftBar)

        val title = TextView(context).apply {
            text = ev.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
            includeFontPadding = false
            setTextColor(Color.parseColor("#F0F2F7"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        pill.addView(title)

        return pill
    }

    private fun updateSelectedStates() {
        val activeCells = activeRowCount * 7
        for (i in 0 until 42) {
            cells[i].container.isSelected = showSelectedHighlight && i < activeCells && (cellDates[i] == selectedDate)
        }
    }

    private fun safeParseColor(hex: String): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            Color.parseColor("#6BA3D6")
        }
    }

    private fun adjustAlpha(color: Int, factor: Float): Int {
        val alpha = (255 * factor).toInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt().coerceAtLeast(1)
}
