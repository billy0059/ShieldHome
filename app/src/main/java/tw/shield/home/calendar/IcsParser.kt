package tw.shield.home.calendar

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/**
 * Lightweight, zero-dependency RFC 5545 iCalendar (.ics) parser tailored for Google Calendar feeds.
 * Supports folded lines, TZID/UTC/all-day dates, EXDATE, RECURRENCE-ID overrides, and RRULE expansion.
 */
object IcsParser {

    private val DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    private val WINDOWS_TZ_MAP = mapOf(
        "Taipei Standard Time" to "Asia/Taipei",
        "China Standard Time" to "Asia/Shanghai",
        "Tokyo Standard Time" to "Asia/Tokyo",
        "Korea Standard Time" to "Asia/Seoul",
        "Singapore Standard Time" to "Asia/Singapore",
        "Pacific Standard Time" to "America/Los_Angeles",
        "Mountain Standard Time" to "America/Denver",
        "Central Standard Time" to "America/Chicago",
        "Eastern Standard Time" to "America/New_York",
        "GMT Standard Time" to "Europe/London",
        "W. Europe Standard Time" to "Europe/Berlin",
        "UTC" to "UTC"
    )

    private data class RawVEvent(
        val uid: String,
        val summary: String,
        val location: String,
        val status: String,
        val dtStartRaw: String,
        val dtStartParams: Map<String, String>,
        val dtEndRaw: String?,
        val dtEndParams: Map<String, String>,
        val durationRaw: String?,
        val rrule: String?,
        val exDates: List<LocalDate>,
        val recurrenceIdDate: LocalDate?
    )

    private data class ParsedDateTime(
        val date: LocalDate,
        val time: LocalTime?,
        val isAllDay: Boolean,
        val zonedDateTime: ZonedDateTime?
    )

    fun parse(
        icsContent: String,
        source: CalendarSource,
        windowStart: LocalDate,
        windowEnd: LocalDate,
        displayZone: ZoneId = ZoneId.systemDefault()
    ): List<CalendarEvent> {
        val unfolded = unfoldLines(icsContent)
        val rawEvents = extractRawEvents(unfolded, displayZone)

        // Track dates overridden by RECURRENCE-ID so master recurring events don't duplicate edited instances.
        val overriddenDatesByUid = mutableMapOf<String, MutableSet<LocalDate>>()
        for (raw in rawEvents) {
            if (raw.recurrenceIdDate != null) {
                overriddenDatesByUid.getOrPut(raw.uid) { mutableSetOf() }.add(raw.recurrenceIdDate)
            }
        }

        val results = mutableListOf<CalendarEvent>()
        for (raw in rawEvents) {
            if (raw.status.equals("CANCELLED", ignoreCase = true)) continue
            if (raw.dtStartRaw.isBlank()) continue

            val start = parseIcsDateTime(raw.dtStartRaw, raw.dtStartParams, displayZone) ?: continue
            val end = computeEnd(start, raw.dtEndRaw, raw.dtEndParams, raw.durationRaw, displayZone)

            val spanDays = java.time.temporal.ChronoUnit.DAYS.between(start.date, end.date).coerceAtLeast(0)

            if (raw.rrule.isNullOrBlank()) {
                // Keep all non-recurring events from windowStart onward regardless of how far in the future they are
                if (!end.date.isBefore(windowStart)) {
                    results.add(
                        CalendarEvent(
                            uid = raw.uid,
                            sourceId = source.id,
                            sourceName = source.name,
                            title = raw.summary.ifBlank { "(無標題)" },
                            location = raw.location,
                            startDate = start.date,
                            endDate = end.date,
                            startTime = start.time,
                            endTime = end.time,
                            isAllDay = start.isAllDay,
                            colorHex = source.colorHex
                        )
                    )
                }
            } else {
                val excluded = raw.exDates.toMutableSet()
                if (raw.recurrenceIdDate == null) {
                    overriddenDatesByUid[raw.uid]?.let { excluded.addAll(it) }
                }
                val effectiveWindowEnd = if (start.date.isAfter(windowEnd)) start.date else windowEnd
                val occurrences = expandRRule(
                    rrule = raw.rrule,
                    seriesStart = start.date,
                    windowStart = windowStart.minusDays(spanDays),
                    windowEnd = effectiveWindowEnd,
                    displayZone = displayZone
                )
                for (occStart in occurrences) {
                    if (occStart in excluded) continue
                    val occEnd = occStart.plusDays(spanDays)
                    if (!occEnd.isBefore(windowStart) && !occStart.isAfter(effectiveWindowEnd)) {
                        results.add(
                            CalendarEvent(
                                uid = "${raw.uid}_$occStart",
                                sourceId = source.id,
                                sourceName = source.name,
                                title = raw.summary.ifBlank { "(無標題)" },
                                location = raw.location,
                                startDate = occStart,
                                endDate = occEnd,
                                startTime = start.time,
                                endTime = end.time,
                                isAllDay = start.isAllDay,
                                colorHex = source.colorHex
                            )
                        )
                    }
                }
            }
        }

        return results.sortedWith(
            compareBy<CalendarEvent>({ it.startDate }, { !it.isAllDay }, { it.startTime ?: LocalTime.MIN }, { it.title })
        )
    }

    internal fun unfoldLines(raw: String): List<String> {
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
        val lines = mutableListOf<String>()
        for (line in normalized.split('\n')) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && lines.isNotEmpty()) {
                lines[lines.lastIndex] = lines.last() + line.substring(1)
            } else if (line.isNotEmpty()) {
                lines.add(line)
            }
        }
        return lines
    }

    private fun extractRawEvents(lines: List<String>, displayZone: ZoneId): List<RawVEvent> {
        val events = mutableListOf<RawVEvent>()
        var inEvent = false
        var inAlarm = false

        var uid = ""
        var summary = ""
        var location = ""
        var status = ""
        var dtStartRaw = ""
        var dtStartParams = emptyMap<String, String>()
        var dtEndRaw: String? = null
        var dtEndParams = emptyMap<String, String>()
        var durationRaw: String? = null
        var rrule: String? = null
        val exDates = mutableListOf<LocalDate>()
        var recurrenceIdDate: LocalDate? = null

        for (line in lines) {
            when {
                line == "BEGIN:VEVENT" -> {
                    inEvent = true
                    inAlarm = false
                    uid = ""
                    summary = ""
                    location = ""
                    status = ""
                    dtStartRaw = ""
                    dtStartParams = emptyMap()
                    dtEndRaw = null
                    dtEndParams = emptyMap()
                    durationRaw = null
                    rrule = null
                    exDates.clear()
                    recurrenceIdDate = null
                }
                line == "END:VEVENT" -> {
                    if (inEvent) {
                        events.add(
                            RawVEvent(
                                uid = uid.ifBlank { "${dtStartRaw}_${summary.hashCode()}" },
                                summary = unescapeIcsText(summary),
                                location = unescapeIcsText(location),
                                status = status,
                                dtStartRaw = dtStartRaw,
                                dtStartParams = dtStartParams,
                                dtEndRaw = dtEndRaw,
                                dtEndParams = dtEndParams,
                                durationRaw = durationRaw,
                                rrule = rrule,
                                exDates = exDates.toList(),
                                recurrenceIdDate = recurrenceIdDate
                            )
                        )
                    }
                    inEvent = false
                    inAlarm = false
                }
                line == "BEGIN:VALARM" -> if (inEvent) inAlarm = true
                line == "END:VALARM" -> if (inEvent) inAlarm = false
                inEvent && !inAlarm -> {
                    val colonIdx = line.indexOf(':')
                    if (colonIdx <= 0) continue
                    val left = line.substring(0, colonIdx)
                    val value = line.substring(colonIdx + 1)

                    val parts = left.split(';')
                    val propName = parts[0].uppercase()
                    val params = mutableMapOf<String, String>()
                    for (i in 1 until parts.size) {
                        val eq = parts[i].indexOf('=')
                        if (eq > 0) {
                            params[parts[i].substring(0, eq).uppercase()] =
                                parts[i].substring(eq + 1).trim('"')
                        }
                    }

                    when (propName) {
                        "UID" -> uid = value.trim()
                        "SUMMARY" -> summary = value
                        "LOCATION" -> location = value
                        "STATUS" -> status = value.trim()
                        "DTSTART" -> {
                            dtStartRaw = value.trim()
                            dtStartParams = params
                        }
                        "DTEND" -> {
                            dtEndRaw = value.trim()
                            dtEndParams = params
                        }
                        "DURATION" -> durationRaw = value.trim()
                        "RRULE" -> rrule = value.trim()
                        "EXDATE" -> {
                            for (token in value.split(',')) {
                                parseIcsDateTime(token.trim(), params, displayZone)?.let {
                                    exDates.add(it.date)
                                }
                            }
                        }
                        "RECURRENCE-ID" -> {
                            recurrenceIdDate = parseIcsDateTime(value.trim(), params, displayZone)?.date
                        }
                    }
                }
            }
        }
        return events
    }

    private fun parseIcsDateTime(
        value: String,
        params: Map<String, String>,
        displayZone: ZoneId
    ): ParsedDateTime? {
        if (value.isBlank()) return null
        return try {
            if (params["VALUE"].equals("DATE", ignoreCase = true) || value.length == 8) {
                val d = LocalDate.parse(value.take(8), DATE_FMT)
                ParsedDateTime(date = d, time = null, isAllDay = true, zonedDateTime = null)
            } else if (value.endsWith("Z")) {
                val ldt = LocalDateTime.parse(value.dropLast(1), DATE_TIME_FMT)
                val zdt = ldt.atZone(ZoneId.of("UTC")).withZoneSameInstant(displayZone)
                ParsedDateTime(zdt.toLocalDate(), zdt.toLocalTime(), false, zdt)
            } else {
                val ldt = LocalDateTime.parse(value.take(15), DATE_TIME_FMT)
                val tzid = params["TZID"]
                val srcZone = resolveZone(tzid, displayZone)
                val zdt = ldt.atZone(srcZone).withZoneSameInstant(displayZone)
                ParsedDateTime(zdt.toLocalDate(), zdt.toLocalTime(), false, zdt)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun computeEnd(
        start: ParsedDateTime,
        dtEndRaw: String?,
        dtEndParams: Map<String, String>,
        durationRaw: String?,
        displayZone: ZoneId
    ): ParsedDateTime {
        if (!dtEndRaw.isNullOrBlank()) {
            val parsedEnd = parseIcsDateTime(dtEndRaw, dtEndParams, displayZone)
            if (parsedEnd != null) {
                return if (start.isAllDay || parsedEnd.isAllDay) {
                    // RFC 5545 all-day DTEND is exclusive (e.g., 20270101 -> 20270102 is a 1-day event)
                    val inclusiveEnd = if (parsedEnd.date.isAfter(start.date)) {
                        parsedEnd.date.minusDays(1)
                    } else {
                        start.date
                    }
                    ParsedDateTime(inclusiveEnd, null, true, null)
                } else {
                    // If event ends exactly at 00:00 next day, keep inclusive end date on previous day
                    if (parsedEnd.time == LocalTime.MIDNIGHT && parsedEnd.date.isAfter(start.date)) {
                        ParsedDateTime(parsedEnd.date.minusDays(1), LocalTime.of(23, 59), false, parsedEnd.zonedDateTime)
                    } else {
                        parsedEnd
                    }
                }
            }
        }
        if (!durationRaw.isNullOrBlank()) {
            val duration = parseIsoDuration(durationRaw)
            if (duration != null) {
                return if (start.isAllDay) {
                    val days = (duration.toDays() - 1).coerceAtLeast(0)
                    ParsedDateTime(start.date.plusDays(days), null, true, null)
                } else if (start.zonedDateTime != null) {
                    val endZdt = start.zonedDateTime.plus(duration)
                    ParsedDateTime(endZdt.toLocalDate(), endZdt.toLocalTime(), false, endZdt)
                } else {
                    start
                }
            }
        }
        return start
    }

    private fun parseIsoDuration(raw: String): Duration? {
        return try {
            // Convert RFC 5545 week notation like P1W to P7D for java.time.Duration
            val weekMatch = Regex("^P(\\d+)W$").matchEntire(raw)
            if (weekMatch != null) {
                Duration.ofDays(weekMatch.groupValues[1].toLong() * 7)
            } else {
                Duration.parse(raw)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveZone(tzid: String?, fallback: ZoneId): ZoneId {
        if (tzid.isNullOrBlank()) return fallback
        val mapped = WINDOWS_TZ_MAP[tzid] ?: tzid
        return try {
            ZoneId.of(mapped)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun expandRRule(
        rrule: String,
        seriesStart: LocalDate,
        windowStart: LocalDate,
        windowEnd: LocalDate,
        displayZone: ZoneId
    ): List<LocalDate> {
        val parts = rrule.split(';').mapNotNull {
            val idx = it.indexOf('=')
            if (idx > 0) it.substring(0, idx).uppercase() to it.substring(idx + 1).uppercase() else null
        }.toMap()

        val freq = parts["FREQ"] ?: return listOf(seriesStart)
        val interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val countLimit = parts["COUNT"]?.toIntOrNull()
        val untilDate = parts["UNTIL"]?.let { raw ->
            parseIcsDateTime(raw, emptyMap(), displayZone)?.date
                ?: try {
                    LocalDate.parse(raw.take(8), DATE_FMT)
                } catch (_: Exception) {
                    null
                }
        }
        val effectiveEnd = if (untilDate != null && untilDate.isBefore(windowEnd)) untilDate else windowEnd
        if (seriesStart.isAfter(effectiveEnd)) return emptyList()

        val byDays = parts["BYDAY"]?.split(',')?.mapNotNull { parseByDay(it) }.orEmpty()
        val byMonthDays = parts["BYMONTHDAY"]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        val byMonths = parts["BYMONTH"]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()

        val result = mutableListOf<LocalDate>()
        var producedCount = 0
        val maxIterations = 2500

        fun emit(date: LocalDate): Boolean {
            if (date.isBefore(seriesStart)) return true
            if (date.isAfter(effectiveEnd)) return false
            producedCount++
            if (countLimit != null && producedCount > countLimit) return false
            if (!date.isBefore(windowStart)) {
                result.add(date)
            }
            return true
        }

        when (freq) {
            "DAILY" -> {
                var cur = seriesStart
                // Fast-forward when no COUNT is set
                if (countLimit == null && cur.isBefore(windowStart)) {
                    val daysBetween = java.time.temporal.ChronoUnit.DAYS.between(cur, windowStart)
                    val steps = (daysBetween / interval).coerceAtLeast(0)
                    cur = cur.plusDays(steps * interval)
                }
                var iter = 0
                while (!cur.isAfter(effectiveEnd) && iter++ < maxIterations) {
                    if (!emit(cur)) break
                    cur = cur.plusDays(interval.toLong())
                }
            }
            "WEEKLY" -> {
                val targetDays = if (byDays.isNotEmpty()) {
                    byDays.map { it.second }.distinct()
                } else {
                    listOf(seriesStart.dayOfWeek)
                }
                // Sunday-aligned week start
                var weekStart = seriesStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
                if (countLimit == null && weekStart.plusDays(6).isBefore(windowStart)) {
                    val weeksBetween = java.time.temporal.ChronoUnit.WEEKS.between(weekStart, windowStart)
                    val steps = (weeksBetween / interval).coerceAtLeast(0)
                    weekStart = weekStart.plusWeeks(steps * interval)
                }
                var iter = 0
                outer@ while (!weekStart.isAfter(effectiveEnd) && iter++ < maxIterations) {
                    for (offset in 0..6) {
                        val candidate = weekStart.plusDays(offset.toLong())
                        if (candidate.dayOfWeek in targetDays) {
                            if (!emit(candidate)) break@outer
                        }
                    }
                    weekStart = weekStart.plusWeeks(interval.toLong())
                }
            }
            "MONTHLY" -> {
                var ym = YearMonth.from(seriesStart)
                if (countLimit == null && ym.atEndOfMonth().isBefore(windowStart)) {
                    val monthsBetween = java.time.temporal.ChronoUnit.MONTHS.between(ym, YearMonth.from(windowStart))
                    val steps = (monthsBetween / interval).coerceAtLeast(0)
                    ym = ym.plusMonths(steps * interval)
                }
                var iter = 0
                outer@ while (!ym.atDay(1).isAfter(effectiveEnd) && iter++ < maxIterations) {
                    val candidates = mutableListOf<LocalDate>()
                    when {
                        byDays.isNotEmpty() -> {
                            for ((ordinal, dow) in byDays) {
                                resolveMonthlyByDay(ym, ordinal, dow)?.let { candidates.add(it) }
                            }
                        }
                        byMonthDays.isNotEmpty() -> {
                            for (dom in byMonthDays) {
                                val actual = if (dom > 0) dom else ym.lengthOfMonth() + 1 + dom
                                if (actual in 1..ym.lengthOfMonth()) {
                                    candidates.add(ym.atDay(actual))
                                }
                            }
                        }
                        else -> {
                            val dom = seriesStart.dayOfMonth
                            if (dom <= ym.lengthOfMonth()) {
                                candidates.add(ym.atDay(dom))
                            }
                        }
                    }
                    for (c in candidates.distinct().sorted()) {
                        if (!emit(c)) break@outer
                    }
                    ym = ym.plusMonths(interval.toLong())
                }
            }
            "YEARLY" -> {
                var year = seriesStart.year
                if (countLimit == null && LocalDate.of(year, 12, 31).isBefore(windowStart)) {
                    val yearsBetween = (windowStart.year - year).toLong()
                    val steps = (yearsBetween / interval).coerceAtLeast(0)
                    year += (steps * interval).toInt()
                }
                var iter = 0
                outer@ while (year <= effectiveEnd.year && iter++ < maxIterations) {
                    val months = if (byMonths.isNotEmpty()) byMonths else listOf(seriesStart.monthValue)
                    val candidates = mutableListOf<LocalDate>()
                    for (m in months) {
                        if (m !in 1..12) continue
                        val ym = YearMonth.of(year, m)
                        if (byDays.isNotEmpty()) {
                            for ((ordinal, dow) in byDays) {
                                resolveMonthlyByDay(ym, ordinal, dow)?.let { candidates.add(it) }
                            }
                        } else {
                            val days = if (byMonthDays.isNotEmpty()) byMonthDays else listOf(seriesStart.dayOfMonth)
                            for (dom in days) {
                                val actual = if (dom > 0) dom else ym.lengthOfMonth() + 1 + dom
                                if (actual in 1..ym.lengthOfMonth()) {
                                    candidates.add(ym.atDay(actual))
                                }
                            }
                        }
                    }
                    for (c in candidates.distinct().sorted()) {
                        if (!emit(c)) break@outer
                    }
                    year += interval
                }
            }
            else -> emit(seriesStart)
        }

        return result
    }

    private fun parseByDay(token: String): Pair<Int?, DayOfWeek>? {
        val match = Regex("^([+-]?\\d+)?(SU|MO|TU|WE|TH|FR|SA)$").matchEntire(token.trim()) ?: return null
        val ordinal = match.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull()
        val dow = when (match.groupValues[2]) {
            "SU" -> DayOfWeek.SUNDAY
            "MO" -> DayOfWeek.MONDAY
            "TU" -> DayOfWeek.TUESDAY
            "WE" -> DayOfWeek.WEDNESDAY
            "TH" -> DayOfWeek.THURSDAY
            "FR" -> DayOfWeek.FRIDAY
            "SA" -> DayOfWeek.SATURDAY
            else -> return null
        }
        return ordinal to dow
    }

    private fun resolveMonthlyByDay(ym: YearMonth, ordinal: Int?, dow: DayOfWeek): LocalDate? {
        return when {
            ordinal == null -> ym.atDay(1).with(TemporalAdjusters.nextOrSame(dow))
            ordinal > 0 -> {
                val d = ym.atDay(1).with(TemporalAdjusters.dayOfWeekInMonth(ordinal, dow))
                if (d.monthValue == ym.monthValue) d else null
            }
            ordinal < 0 -> {
                val last = ym.atEndOfMonth().with(TemporalAdjusters.previousOrSame(dow))
                val d = last.plusWeeks((ordinal + 1).toLong())
                if (d.monthValue == ym.monthValue) d else null
            }
            else -> null
        }
    }

    private fun unescapeIcsText(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n', 'N' -> sb.append('\n')
                    ',' -> sb.append(',')
                    ';' -> sb.append(';')
                    '\\' -> sb.append('\\')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString().trim()
    }
}
