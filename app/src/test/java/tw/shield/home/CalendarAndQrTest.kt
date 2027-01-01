package tw.shield.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.shield.home.calendar.CalendarSource
import tw.shield.home.calendar.IcsParser
import tw.shield.home.calendar.JsonCalendarParser
import tw.shield.home.net.QrCodeGenerator
import tw.shield.home.notes.FamilyNoteRepository
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class CalendarAndQrTest {

    private val taipei = ZoneId.of("Asia/Taipei")
    private val source = CalendarSource("test", "個人", "https://example.com/basic.ics", "#6BA3D6")

    @Test
    fun parsesAllDayUtcAndTzidEventsWithFolding() {
        val ics = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:allday-1
            DTSTART;VALUE=DATE:20270101
            DTEND;VALUE=DATE:20270102
            SUMMARY:元旦\, 放假
            END:VEVENT
            BEGIN:VEVENT
            UID:multiday-1
            DTSTART;VALUE=DATE:20270110
            DTEND;VALUE=DATE:20270113
            SUMMARY:花東三天
             兩夜旅行
            LOCATION:台東市
            END:VEVENT
            BEGIN:VEVENT
            UID:utc-1
            DTSTART:20270105T060000Z
            DTEND:20270105T073000Z
            SUMMARY:牙醫回診
            END:VEVENT
            BEGIN:VEVENT
            UID:cancelled-1
            STATUS:CANCELLED
            DTSTART;VALUE=DATE:20270106
            DTEND;VALUE=DATE:20270107
            SUMMARY:已取消會議
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()

        val events = IcsParser.parse(
            icsContent = ics,
            source = source,
            windowStart = LocalDate.of(2027, 1, 1),
            windowEnd = LocalDate.of(2027, 1, 31),
            displayZone = taipei
        )

        assertEquals(3, events.size)

        val newYear = events.first { it.uid == "allday-1" }
        assertTrue(newYear.isAllDay)
        assertEquals("元旦, 放假", newYear.title)
        assertEquals(LocalDate.of(2027, 1, 1), newYear.startDate)
        assertEquals(LocalDate.of(2027, 1, 1), newYear.endDate)
        assertNull(newYear.startTime)

        val trip = events.first { it.uid == "multiday-1" }
        assertEquals("花東三天兩夜旅行", trip.title)
        assertEquals("台東市", trip.location)
        assertEquals(LocalDate.of(2027, 1, 10), trip.startDate)
        assertEquals(LocalDate.of(2027, 1, 12), trip.endDate)
        assertTrue(trip.spansDate(LocalDate.of(2027, 1, 11)))
        assertFalse(trip.spansDate(LocalDate.of(2027, 1, 13)))

        val dentist = events.first { it.uid == "utc-1" }
        assertFalse(dentist.isAllDay)
        // 06:00Z = 14:00 Asia/Taipei
        assertEquals(LocalTime.of(14, 0), dentist.startTime)
        assertEquals(LocalTime.of(15, 30), dentist.endTime)
    }

    @Test
    fun expandsWeeklyRRuleWithExdateAndRecurrenceOverride() {
        val ics = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:badminton
            DTSTART;TZID=Asia/Taipei:20270104T193000
            DTEND;TZID=Asia/Taipei:20270104T213000
            RRULE:FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20270118T235959Z
            EXDATE;TZID=Asia/Taipei:20270106T193000
            SUMMARY:羽球
            END:VEVENT
            BEGIN:VEVENT
            UID:badminton
            RECURRENCE-ID;TZID=Asia/Taipei:20270111T193000
            DTSTART;TZID=Asia/Taipei:20270112T200000
            DTEND;TZID=Asia/Taipei:20270112T220000
            SUMMARY:羽球（改期）
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()

        val events = IcsParser.parse(
            icsContent = ics,
            source = source,
            windowStart = LocalDate.of(2027, 1, 1),
            windowEnd = LocalDate.of(2027, 1, 31),
            displayZone = taipei
        )

        // Jan 4 (Mon), Jan 6 excluded, Jan 11 overridden -> Jan 12 (Tue), Jan 13 (Wed), Jan 18 (Mon)
        val dates = events.map { it.startDate }
        assertEquals(
            listOf(
                LocalDate.of(2027, 1, 4),
                LocalDate.of(2027, 1, 12),
                LocalDate.of(2027, 1, 13),
                LocalDate.of(2027, 1, 18)
            ),
            dates
        )
        assertEquals("羽球（改期）", events[1].title)
        assertEquals(LocalTime.of(20, 0), events[1].startTime)
    }

    @Test
    fun parsesAppsScriptJsonFeed() {
        val json = """
            {
              "events": [
                {
                  "id": "e1",
                  "title": "家庭聚餐",
                  "start": "2027-01-15T18:30:00+08:00",
                  "end": "2027-01-15T20:30:00+08:00",
                  "allDay": false,
                  "location": "台北"
                }
              ]
            }
        """.trimIndent()

        val events = JsonCalendarParser.parse(
            jsonContent = json,
            source = source,
            windowStart = LocalDate.of(2027, 1, 1),
            windowEnd = LocalDate.of(2027, 1, 31),
            displayZone = taipei
        )

        assertEquals(1, events.size)
        assertEquals("家庭聚餐", events[0].title)
        assertEquals(LocalDate.of(2027, 1, 15), events[0].startDate)
        assertEquals(LocalTime.of(18, 30), events[0].startTime)
    }

    @Test
    fun retainsFarFutureNonRecurringAndRecurringEventsForUpcoming() {
        val ics = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:far-future-1
            DTSTART;VALUE=DATE:20290815
            DTEND;VALUE=DATE:20290816
            SUMMARY:兩年後的重要行程
            END:VEVENT
            BEGIN:VEVENT
            UID:far-recurring-1
            DTSTART;VALUE=DATE:20280301
            DTEND;VALUE=DATE:20280302
            RRULE:FREQ=YEARLY
            SUMMARY:年度檢修
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()

        val events = IcsParser.parse(
            icsContent = ics,
            source = source,
            windowStart = LocalDate.of(2027, 1, 1),
            windowEnd = LocalDate.of(2027, 12, 31),
            displayZone = taipei
        )

        assertEquals(2, events.size)
        assertEquals(LocalDate.of(2028, 3, 1), events[0].startDate)
        assertEquals("年度檢修", events[0].title)
        assertEquals(LocalDate.of(2029, 8, 15), events[1].startDate)
        assertEquals("兩年後的重要行程", events[1].title)
    }

    @Test
    fun parsesV2FamilyBridgeMultiMemberJsonWithColors() {
        val json = """
            {
              "version": 2,
              "calendars": [
                { "id": "billy@gmail.com", "name": "Billy", "color": "#6BA3D6" },
                { "id": "partner@gmail.com", "name": "Partner", "color": "#D97766" }
              ],
              "events": [
                {
                  "id": "e1",
                  "calendarId": "billy@gmail.com",
                  "calendarName": "Billy",
                  "color": "#6BA3D6",
                  "title": "牙醫回診",
                  "start": "2027-01-15T14:00:00+08:00",
                  "end": "2027-01-15T15:30:00+08:00",
                  "allDay": false,
                  "location": "台北"
                },
                {
                  "id": "e2",
                  "calendarId": "partner@gmail.com",
                  "calendarName": "Partner",
                  "color": "#D97766",
                  "title": "京都旅行",
                  "start": "2027-05-01",
                  "end": "2027-05-04",
                  "allDay": true
                }
              ]
            }
        """.trimIndent()

        val parsed = JsonCalendarParser.parseWithCalendars(
            jsonContent = json,
            source = source,
            windowStart = LocalDate.of(2027, 1, 1),
            displayZone = taipei
        )

        assertEquals(2, parsed.calendars.size)
        assertEquals("billy@gmail.com", parsed.calendars[0].id)
        assertEquals("Partner", parsed.calendars[1].name)
        assertEquals("#D97766", parsed.calendars[1].colorHex)

        assertEquals(2, parsed.events.size)
        assertEquals("billy@gmail.com", parsed.events[0].calendarId)
        assertEquals("Billy", parsed.events[0].sourceName)
        assertEquals("#6BA3D6", parsed.events[0].colorHex)

        assertEquals("partner@gmail.com", parsed.events[1].calendarId)
        assertEquals("Partner", parsed.events[1].sourceName)
        assertTrue(parsed.events[1].isAllDay)
        assertEquals(LocalDate.of(2027, 5, 1), parsed.events[1].startDate)
        assertEquals(LocalDate.of(2027, 5, 3), parsed.events[1].endDate)
    }

    @Test
    fun timedEventEndingAtMidnightDoesNotSpillIntoNextDay() {
        val json = """
            {
              "version": 2,
              "events": [
                {
                  "id": "late-1",
                  "calendarId": "me@gmail.com",
                  "calendarName": "Me",
                  "title": "Test",
                  "start": "2027-01-10T23:00:00+08:00",
                  "end": "2027-01-11T00:00:00+08:00",
                  "allDay": false
                }
              ]
            }
        """.trimIndent()

        val events = JsonCalendarParser.parse(
            jsonContent = json,
            source = source,
            windowStart = LocalDate.of(2027, 1, 1),
            windowEnd = LocalDate.of(2027, 1, 31),
            displayZone = taipei
        )

        assertEquals(1, events.size)
        assertEquals(LocalDate.of(2027, 1, 10), events[0].startDate)
        assertEquals(LocalDate.of(2027, 1, 10), events[0].endDate)
        assertTrue(events[0].spansDate(LocalDate.of(2027, 1, 10)))
        assertFalse(events[0].spansDate(LocalDate.of(2027, 1, 11)))
    }

    @Test
    fun generatesValidQrMatrixForLanUrl() {
        val matrix = QrCodeGenerator.encodeMatrix("http://192.168.1.105:8787")
        val n = matrix.size
        // Version 2 = 25x25
        assertEquals(25, n)
        // Top-left finder pattern center (3,3) is dark, outer ring (0,0) is dark, separator (0,7) is light
        assertTrue(matrix[0][0])
        assertTrue(matrix[3][3])
        assertFalse(matrix[0][7])
        // Dark module at (4*version + 9, 8) = (17, 8)
        assertTrue(matrix[n - 8][8])
    }

    @Test
    fun generatesValidQrMatrixForLongAppsScriptBoardUrl() {
        val longUrl = "https://script.google.com/macros/s/AKfycbx1234567890abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_0123456789/exec?key=home1234&page=board"
        assertTrue(longUrl.toByteArray(Charsets.UTF_8).size > 134)
        val matrix = QrCodeGenerator.encodeMatrix(longUrl)
        val n = matrix.size
        // Version 7 (45x45) or Version 8 (49x49)
        assertTrue(n == 45 || n == 49)
        assertTrue(matrix[0][0])
        assertTrue(matrix[3][3])
        assertFalse(matrix[0][7])
        assertTrue(matrix[n - 8][8])
    }

    @Test
    fun parsesAndSortsFamilyNotesWithExpiryFiltering() {
        val now = 1_800_000_000_000L
        val json = """
            {
              "notes": [
                {
                  "id": "expired",
                  "author": "過期",
                  "text": "不應出現",
                  "createdAtMs": ${now - 7200_000L},
                  "expiresAtMs": ${now - 1000L},
                  "pinned": false
                },
                {
                  "id": "normal_new",
                  "author": "媽媽",
                  "color": "#D97766",
                  "icon": "🍲",
                  "text": "冰箱有湯記得熱",
                  "createdAtMs": ${now - 300_000L},
                  "expiresAtMs": ${now + 3600_000L},
                  "pinned": false
                },
                {
                  "id": "pinned_old",
                  "author": "爸爸",
                  "color": "#6BA3D6",
                  "icon": "📌",
                  "text": "週五晚上聚餐",
                  "createdAtMs": ${now - 3600_000L},
                  "expiresAtMs": 0,
                  "pinned": true
                }
              ]
            }
        """.trimIndent()

        val notes = FamilyNoteRepository.parseNotesJson(json, nowMs = now)
        assertEquals(2, notes.size)
        // Pinned note comes first regardless of older timestamp
        assertEquals("pinned_old", notes[0].id)
        assertTrue(notes[0].pinned)
        assertFalse(notes[0].isFresh(now))
        assertEquals("", notes[0].expiryLabel(now, taipei))
        assertEquals("normal_new", notes[1].id)
        assertEquals("媽媽", notes[1].author)
        assertTrue(notes[1].isFresh(now))
        assertEquals("今日止", notes[1].expiryLabel(now, taipei))
        assertTrue(notes[1].isExpiringToday(now, taipei))
        val threeDayNote = notes[1].copy(expiresAtMs = now + 3L * 24 * 3600_000L)
        assertEquals("剩 3 天", threeDayNote.expiryLabel(now, taipei))
        assertFalse(threeDayNote.isExpiringToday(now, taipei))
        val tomorrowNote = notes[1].copy(expiresAtMs = now + 24L * 3600_000L)
        assertEquals("明日止", tomorrowNote.expiryLabel(now, taipei))

        assertEquals(
            "https://script.google.com/macros/s/ABC/exec?page=board",
            FamilyNoteRepository.buildMobileBoardUrl("https://script.google.com/macros/s/ABC/exec")
        )
        assertEquals(
            "https://script.google.com/macros/s/ABC/exec?key=999&page=board",
            FamilyNoteRepository.buildMobileBoardUrl("https://script.google.com/macros/s/ABC/exec?key=999")
        )
    }
}
