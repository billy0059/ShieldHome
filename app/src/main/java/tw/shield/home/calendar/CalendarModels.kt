package tw.shield.home.calendar

import java.time.LocalDate
import java.time.LocalTime

/**
 * User-configured calendar feed (Google Calendar private .ics URL or Apps Script JSON URL).
 */
data class CalendarSource(
    val id: String,
    val name: String,
    val url: String,
    val colorHex: String = "#E5E5EA",
    val enabled: Boolean = true
)

/**
 * Calendar discovered inside a multi-calendar JSON bridge feed (e.g., family members' shared Gmail calendars)
 * or representing a standalone ICS source.
 */
data class DiscoveredCalendar(
    val id: String,
    val name: String,
    val colorHex: String = "#6BA3D6",
    val sourceId: String = ""
)

/**
 * Expanded concrete occurrence ready for monthly grid & agenda rendering.
 */
data class CalendarEvent(
    val uid: String,
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val location: String = "",
    val startDate: LocalDate,
    val endDate: LocalDate,
    val startTime: LocalTime? = null,
    val endTime: LocalTime? = null,
    val isAllDay: Boolean = false,
    val colorHex: String = "#E5E5EA",
    val calendarId: String = ""
) {
    fun spansDate(date: LocalDate): Boolean = !date.isBefore(startDate) && !date.isAfter(endDate)

    fun formattedTimeRange(is24Hour: Boolean = true): String {
        if (isAllDay || startTime == null) return "全天"
        val start = formatTime(startTime, is24Hour)
        return if (endTime != null && endTime != startTime) {
            "$start – ${formatTime(endTime, is24Hour)}"
        } else {
            start
        }
    }

    private fun formatTime(t: LocalTime, is24Hour: Boolean): String {
        return if (is24Hour) {
            "%02d:%02d".format(t.hour, t.minute)
        } else {
            val h = when {
                t.hour == 0 -> 12
                t.hour > 12 -> t.hour - 12
                else -> t.hour
            }
            val ampm = if (t.hour < 12) "AM" else "PM"
            "%d:%02d %s".format(h, t.minute, ampm)
        }
    }
}

data class SyncResult(
    val events: List<CalendarEvent>,
    val syncedAtEpochMs: Long,
    val errors: List<String> = emptyList(),
    val fromCache: Boolean = false,
    val calendars: List<DiscoveredCalendar> = emptyList()
)
