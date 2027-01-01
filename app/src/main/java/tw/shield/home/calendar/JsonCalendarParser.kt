package tw.shield.home.calendar

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * JSON parser for the Google Apps Script Family Calendar Bridge (supports v2 { "calendars": [...], "events": [...] }
 * as well as legacy v1 { "events": [...] } or bare JSON array).
 */
object JsonCalendarParser {

    data class ParsedJsonFeed(
        val calendars: List<DiscoveredCalendar>,
        val events: List<CalendarEvent>
    )

    fun parse(
        jsonContent: String,
        source: CalendarSource,
        windowStart: LocalDate,
        @Suppress("UNUSED_PARAMETER") windowEnd: LocalDate,
        displayZone: ZoneId = ZoneId.systemDefault()
    ): List<CalendarEvent> = parseWithCalendars(jsonContent, source, windowStart, displayZone).events

    fun parseWithCalendars(
        jsonContent: String,
        source: CalendarSource,
        windowStart: LocalDate,
        displayZone: ZoneId = ZoneId.systemDefault()
    ): ParsedJsonFeed {
        val trimmed = jsonContent.trim()
        val rootObj = if (trimmed.startsWith("{")) JSONObject(trimmed) else null
        if (rootObj != null && rootObj.has("error")) {
            throw IllegalStateException(rootObj.optString("error", "Apps Script error"))
        }

        val discovered = LinkedHashMap<String, DiscoveredCalendar>()
        val calArr = rootObj?.optJSONArray("calendars")
        if (calArr != null) {
            for (i in 0 until calArr.length()) {
                val c = calArr.optJSONObject(i) ?: continue
                val cid = c.optString("id", "").trim()
                val cname = c.optString("name", "").trim()
                if (cid.isEmpty() && cname.isEmpty()) continue
                val key = cid.ifEmpty { "${source.id}:$cname" }
                val color = c.optString("color", "").ifBlank { source.colorHex }
                discovered[key] = DiscoveredCalendar(
                    id = key,
                    name = cname.ifBlank { source.name },
                    colorHex = color,
                    sourceId = source.id
                )
            }
        }

        val array = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            rootObj != null -> rootObj.optJSONArray("events") ?: JSONArray()
            else -> return ParsedJsonFeed(emptyList(), emptyList())
        }

        val out = mutableListOf<CalendarEvent>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val title = obj.optString("title", "").ifBlank { "(無標題)" }
            val location = obj.optString("location", "")
            val allDay = obj.optBoolean("allDay", false)
            val color = obj.optString("color", "").ifBlank { source.colorHex }
            val calName = obj.optString("calendarName", "").ifBlank { source.name }
            val calId = obj.optString("calendarId", "").ifBlank { "${source.id}:$calName" }
            val uid = obj.optString("id", "${source.id}_$i")

            if (!discovered.containsKey(calId)) {
                discovered[calId] = DiscoveredCalendar(
                    id = calId,
                    name = calName,
                    colorHex = color,
                    sourceId = source.id
                )
            }

            val startRaw = obj.optString("start", "")
            val endRaw = obj.optString("end", startRaw)
            if (startRaw.isBlank()) continue

            val (startDate, startTime) = parseIso(startRaw, allDay, displayZone) ?: continue
            val (rawEndDate, endTime) = parseIso(endRaw, allDay, displayZone) ?: (startDate to startTime)

            val endDate = when {
                allDay && rawEndDate.isAfter(startDate) -> rawEndDate.minusDays(1)
                !allDay && endTime == LocalTime.MIDNIGHT && rawEndDate.isAfter(startDate) -> rawEndDate.minusDays(1)
                else -> rawEndDate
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
                        colorHex = color,
                        calendarId = calId
                    )
                )
            }
        }
        return ParsedJsonFeed(discovered.values.toList(), out)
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
