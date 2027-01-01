package tw.shield.home.calendar

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Fetches all enabled calendar feeds concurrently, parses ICS/JSON, and persists a local disk cache
 * so the home screen renders instantaneously on boot even before Wi-Fi reconnects.
 */
class CalendarRepository(private val context: Context) {

    private val cacheFile: File
        get() = File(context.filesDir, "calendar_events_cache.json")

    fun loadCached(): SyncResult {
        if (!cacheFile.exists()) {
            return SyncResult(emptyList(), 0L, fromCache = true)
        }
        return try {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val syncedAt = root.optLong("syncedAt", 0L)
            val arr = root.optJSONArray("events") ?: JSONArray()
            val events = mutableListOf<CalendarEvent>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                events.add(
                    CalendarEvent(
                        uid = o.optString("uid"),
                        sourceId = o.optString("sourceId"),
                        sourceName = o.optString("sourceName"),
                        title = o.optString("title"),
                        location = o.optString("location"),
                        startDate = LocalDate.parse(o.getString("startDate")),
                        endDate = LocalDate.parse(o.getString("endDate")),
                        startTime = o.optString("startTime").takeIf { it.isNotBlank() }?.let { LocalTime.parse(it) },
                        endTime = o.optString("endTime").takeIf { it.isNotBlank() }?.let { LocalTime.parse(it) },
                        isAllDay = o.optBoolean("isAllDay", false),
                        colorHex = o.optString("colorHex", "#E5E5EA")
                    )
                )
            }
            SyncResult(events, syncedAt, fromCache = true)
        } catch (_: Exception) {
            SyncResult(emptyList(), 0L, fromCache = true)
        }
    }

    suspend fun sync(sources: List<CalendarSource>): SyncResult = withContext(Dispatchers.IO) {
        val enabled = sources.filter { it.enabled && it.url.isNotBlank() }
        if (enabled.isEmpty()) {
            saveCache(emptyList(), System.currentTimeMillis())
            return@withContext SyncResult(emptyList(), System.currentTimeMillis())
        }

        val today = LocalDate.now()
        val windowStart = today.minusMonths(2).withDayOfMonth(1)
        // Expand recurring events 2+ years ahead so "接下來" always has the earliest future events
        val windowEnd = today.plusYears(2).withDayOfMonth(1).plusMonths(1).minusDays(1)
        val zone = ZoneId.systemDefault()

        val errors = mutableListOf<String>()
        val results = enabled.map { source ->
            async {
                try {
                    val body = downloadUrl(source.url)
                    val trimmed = body.trimStart()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        JsonCalendarParser.parse(body, source, windowStart, windowEnd, zone)
                    } else {
                        IcsParser.parse(body, source, windowStart, windowEnd, zone)
                    }
                } catch (e: Exception) {
                    synchronized(errors) {
                        errors.add("${source.name}: ${e.message ?: "連線失敗"}")
                    }
                    emptyList()
                }
            }
        }.awaitAll().flatten()

        // If every single source failed, keep existing cached events rather than wiping the screen
        if (results.isEmpty() && errors.size == enabled.size) {
            val cached = loadCached()
            return@withContext cached.copy(errors = errors, fromCache = true)
        }

        val sorted = results.sortedWith(
            compareBy<CalendarEvent>({ it.startDate }, { !it.isAllDay }, { it.startTime ?: LocalTime.MIN }, { it.title })
        )
        val now = System.currentTimeMillis()
        saveCache(sorted, now)
        SyncResult(sorted, now, errors = errors, fromCache = false)
    }

    private fun downloadUrl(rawUrl: String): String {
        var currentUrl = rawUrl.trim()
        var redirects = 0
        while (redirects < 5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ShieldCalendarHome/1.0")
            }
            try {
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun saveCache(events: List<CalendarEvent>, syncedAt: Long) {
        try {
            val arr = JSONArray()
            for (e in events) {
                arr.put(
                    JSONObject().apply {
                        put("uid", e.uid)
                        put("sourceId", e.sourceId)
                        put("sourceName", e.sourceName)
                        put("title", e.title)
                        put("location", e.location)
                        put("startDate", e.startDate.toString())
                        put("endDate", e.endDate.toString())
                        put("startTime", e.startTime?.toString() ?: "")
                        put("endTime", e.endTime?.toString() ?: "")
                        put("isAllDay", e.isAllDay)
                        put("colorHex", e.colorHex)
                    }
                )
            }
            val root = JSONObject().apply {
                put("syncedAt", syncedAt)
                put("events", arr)
            }
            cacheFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
            // Ignore cache write errors
        }
    }
}
