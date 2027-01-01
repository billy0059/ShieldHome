package tw.shield.home.calendar

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * Optional JSON parser for Google Apps Script bridge endpoints (supports either a JSON array
 * or { "events": [...] }).
 */
object JsonCalendarParser {

    fun parse(
        jsonContent: String,
        source: CalendarSource,
        windowStart: LocalDate,
        @Suppress("UNUSED_PARAMETER") windowEnd: LocalDate,
        displayZone: ZoneId = ZoneId.systemDefault()
    ): List<CalendarEvent> {
        val trimmed = jsonContent.trim()
        val array = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("events") ?: JSONArray()
            else -> return emptyList()
        }

        val out = mutableListOf<CalendarEvent>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val title = obj.optString("title", "").ifBlank { "(無標題)" }
            val location = obj.optString("location", "")
            val allDay = obj.optBoolean("allDay", false)
            val color = obj.optString("color", "").ifBlank { source.colorHex }
            val calName = obj.optString("calendarName", "").ifBlank { source.name }
            val uid = obj.optString("id", "${source.id}_$i")

            val startRaw = obj.optString("start", "")
            val endRaw = obj.optString("end", startRaw)
            if (startRaw.isBlank()) continue

            val (startDate, startTime) = parseIso(startRaw, allDay, displayZone) ?: continue
            val (rawEndDate, endTime) = parseIso(endRaw, allDay, displayZone) ?: (startDate to startTime)

            val endDate = if (allDay && rawEndDate.isAfter(startDate)) {
                rawEndDate.minusDays(1)
            } else {
                rawEndDate
            }

            if (!endDate.isBefore(windowStart)) {
                out.add(
                    CalendarEvent(
                        uid = uid,
                        sourceId = source.id,
                        sourceName = calName,
                        title = title,
                        location = location,
                        startDate = startDate,
                        endDate = endDate,
                        startTime = if (allDay) null else startTime,
                        endTime = if (allDay) null else endTime,
                        isAllDay = allDay,
                        colorHex = color
                    )
                )
            }
        }
        return out
    }

    private fun parseIso(raw: String, allDay: Boolean, zone: ZoneId): Pair<LocalDate, LocalTime?>? {
        return try {
            if (allDay || raw.length == 10) {
                LocalDate.parse(raw.take(10)) to null
            } else {
                val zdt = try {
                    OffsetDateTime.parse(raw).atZoneSameInstant(zone)
                } catch (_: Exception) {
                    Instant.parse(raw).atZone(zone)
                }
                zdt.toLocalDate() to zdt.toLocalTime()
            }
        } catch (_: Exception) {
            null
        }
    }
}
