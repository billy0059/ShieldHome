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
 * Sunday-start 6x7 monthly calendar view designed specifically for Android TV D-Pad navigation.
 * Each cell displays tabular date numerals, up to 3 color dots, and a quiet 1-line event preview.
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

    private var displayedMonth: YearMonth = YearMonth.now()
    private var selectedDate: LocalDate = LocalDate.now()
    private var allEvents: List<CalendarEvent> = emptyList()
    private var showSelectedHighlight: Boolean = false

    private val cells = ArrayList<DayCellViews>(42)
    private val cellDates = arrayOfNulls<LocalDate>(42)

    private class DayCellViews(
        val container: LinearLayout,
        val dayNumber: TextView,
        val dotsRow: LinearLayout,
        val preview: TextView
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
        val idx = cellDates.indexOfFirst { it == target }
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
                bottomMargin = dp(6)
            }
        }
        val labels = arrayOf("日", "一", "二", "三", "四", "五", "六")
        for (i in labels.indices) {
            val tv = TextView(context).apply {
                text = labels[i]
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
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
            addView(rowLayout)
        }
    }

    private fun createDayCell(index: Int, row: Int): DayCellViews {
        val container = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            background = ContextCompat.getDrawable(context, R.drawable.bg_day_cell)
            setPadding(dp(4), dp(4), dp(4), dp(3))
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        }

        val dayNumber = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            val badgeSize = dp(22)
            layoutParams = LayoutParams(badgeSize, badgeSize)
        }

        val dotsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(5)).apply {
                topMargin = dp(2)
            }
        }

        val preview = TextView(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setTextColor(Color.parseColor("#B8B8BE"))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1)
            }
        }

        container.addView(dayNumber)
        container.addView(dotsRow)
        container.addView(preview)

        container.setOnFocusChangeListener { v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) 1.05f else 1.0f)
                .scaleY(if (hasFocus) 1.05f else 1.0f)
                .setDuration(120L)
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

        // Deterministic D-Pad navigation across the 6x7 grid and month boundaries
        container.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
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
                    if (row == 5) {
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
                    if (index < 41) {
                        cells[index + 1].container.requestFocus()
                    } else {
                        val nextDate = (cellDates[41] ?: displayedMonth.atEndOfMonth()).plusDays(1)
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

        return DayCellViews(container, dayNumber, dotsRow, preview)
    }

    private fun renderMonth() {
        val firstOfMonth = displayedMonth.atDay(1)
        // Sunday-start grid
        val gridStart = firstOfMonth.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val gridEnd = gridStart.plusDays(41)
        val today = LocalDate.now()

        // Pre-bucket events per day in this 42-day grid for O(1) cell rendering
        val eventsByDate = HashMap<LocalDate, MutableList<CalendarEvent>>(42)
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

        for (i in 0 until 42) {
            val date = gridStart.plusDays(i.toLong())
            cellDates[i] = date
            val cell = cells[i]
            val inCurrentMonth = YearMonth.from(date) == displayedMonth
            val isToday = date == today

            cell.dayNumber.text = date.dayOfMonth.toString()
            if (isToday) {
                cell.dayNumber.background = ContextCompat.getDrawable(context, R.drawable.bg_today_badge)
                cell.dayNumber.setTextColor(todayFg)
                cell.dayNumber.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            } else {
                cell.dayNumber.background = null
                cell.dayNumber.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                cell.dayNumber.setTextColor(
                    when {
                        !inCurrentMonth -> dimColor
                        date.dayOfWeek == DayOfWeek.SUNDAY -> sundayColor
                        date.dayOfWeek == DayOfWeek.SATURDAY -> saturdayColor
                        else -> primaryColor
                    }
                )
            }

            // Event dots + short 1-line title preview
            val dayEvents = eventsByDate[date].orEmpty()
            cell.dotsRow.removeAllViews()
            if (dayEvents.isNotEmpty()) {
                val dotColors = dayEvents.map { it.colorHex }.distinct().take(4)
                val dotSize = dp(4)
                for (hex in dotColors) {
                    val dot = View(context).apply {
                        val parsedColor = safeParseColor(hex)
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(if (inCurrentMonth) parsedColor else adjustAlpha(parsedColor, 0.35f))
                        }
                        layoutParams = LayoutParams(dotSize, dotSize).apply {
                            setMargins(dp(1), 0, dp(1), 0)
                        }
                    }
                    cell.dotsRow.addView(dot)
                }
                cell.preview.text = dayEvents.first().title
                cell.preview.alpha = if (inCurrentMonth) 0.86f else 0.3f
                cell.preview.visibility = VISIBLE
            } else {
                cell.preview.text = ""
                cell.preview.visibility = INVISIBLE
            }
        }
        updateSelectedStates()
    }

    private fun updateSelectedStates() {
        for (i in 0 until 42) {
            cells[i].container.isSelected = showSelectedHighlight && (cellDates[i] == selectedDate)
        }
    }

    private fun safeParseColor(hex: String): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            Color.parseColor("#E5E5EA")
        }
    }

    private fun adjustAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
