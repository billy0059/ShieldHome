package tw.shield.home.notes

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lightweight repository for Family Board notes backed by the user's existing Google Apps Script bridge.
 * Uses a tiny ?mode=notes endpoint (<1 KB) for 2-minute background sync and local disk caching.
 */
class FamilyNoteRepository(private val context: Context) {

    private val cacheFile: File
        get() = File(context.filesDir, "family_notes_cache.json")

    private var lastSavedJson: String? = null

    fun loadCached(): List<FamilyNote> {
        if (!cacheFile.exists()) return emptyList()
        return try {
            val raw = cacheFile.readText(Charsets.UTF_8)
            parseNotesJson(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun syncFromBridge(bridgeUrl: String): List<FamilyNote>? = withContext(Dispatchers.IO) {
        val notesUrl = appendQueryParam(bridgeUrl, "mode", "notes") ?: return@withContext null
        try {
            val body = httpGet(notesUrl)
            val trimmed = body.trimStart()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return@withContext null
            val notes = parseNotesJson(trimmed)
            saveCache(notes)
            notes
        } catch (_: Exception) {
            null
        }
    }

    suspend fun deleteNoteFromBridge(bridgeUrl: String, noteId: String): List<FamilyNote>? =
        withContext(Dispatchers.IO) {
            val step1 = appendQueryParam(bridgeUrl, "mode", "deleteNote") ?: return@withContext null
            val delUrl = appendQueryParam(step1, "id", noteId) ?: return@withContext null
            try {
                val body = httpGet(delUrl)
                val trimmed = body.trimStart()
                if (!trimmed.startsWith("{")) return@withContext null
                val obj = JSONObject(trimmed)
                if (!obj.optBoolean("ok", false)) return@withContext null
                val notes = parseNotesJson(trimmed)
                saveCache(notes)
                notes
            } catch (_: Exception) {
                null
            }
        }

    suspend fun togglePinOnBridge(bridgeUrl: String, noteId: String): List<FamilyNote>? =
        withContext(Dispatchers.IO) {
            val step1 = appendQueryParam(bridgeUrl, "mode", "togglePin") ?: return@withContext null
            val pinUrl = appendQueryParam(step1, "id", noteId) ?: return@withContext null
            try {
                val body = httpGet(pinUrl)
                val trimmed = body.trimStart()
                if (!trimmed.startsWith("{")) return@withContext null
                val obj = JSONObject(trimmed)
                if (!obj.optBoolean("ok", false)) return@withContext null
                val notes = parseNotesJson(trimmed)
                saveCache(notes)
                notes
            } catch (_: Exception) {
                null
            }
        }

    fun saveCache(notes: List<FamilyNote>) {
        try {
            val arr = JSONArray()
            for (n in notes) {
                arr.put(
                    JSONObject().apply {
                        put("id", n.id)
                        put("author", n.author)
                        put("color", n.colorHex)
                        put("icon", n.icon)
                        put("text", n.text)
                        put("createdAtMs", n.createdAtMs)
                        put("expiresAtMs", n.expiresAtMs)
                        put("pinned", n.pinned)
                    }
                )
            }
            val json = JSONObject().apply { put("notes", arr) }.toString()
            if (json == lastSavedJson && cacheFile.exists()) return
            cacheFile.writeText(json, Charsets.UTF_8)
            lastSavedJson = json
        } catch (_: Exception) {
        }
    }

    private fun httpGet(rawUrl: String): String {
        var currentUrl = rawUrl.trim()
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ShieldHome/1.8")
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    companion object {
        fun buildMobileBoardUrl(bridgeUrl: String): String? =
            appendQueryParam(bridgeUrl, "page", "board")

        fun appendQueryParam(rawUrl: String, name: String, value: String): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val sep = if (trimmed.contains("?")) "&" else "?"
            val encodedVal = URLEncoder.encode(value, "UTF-8")
            return "$trimmed$sep$name=$encodedVal"
        }

        fun parseNotesJson(jsonContent: String, nowMs: Long = System.currentTimeMillis()): List<FamilyNote> {
            val trimmed = jsonContent.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("notes") ?: JSONArray()
                else -> return emptyList()
            }
            val list = mutableListOf<FamilyNote>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("text", "").trim()
                if (text.isEmpty()) continue
                val note = FamilyNote(
                    id = o.optString("id", "n_$i"),
                    author = o.optString("author", "不知誰").ifBlank { "不知誰" },
                    colorHex = o.optString("color", "#6BA3D6").ifBlank { "#6BA3D6" },
                    icon = o.optString("icon", "💬").ifBlank { "💬" },
                    text = text,
                    createdAtMs = o.optLong("createdAtMs", 0L),
                    expiresAtMs = o.optLong("expiresAtMs", 0L),
                    pinned = o.optBoolean("pinned", false)
                )
                if (!note.isExpired(nowMs)) {
                    list.add(note)
                }
            }
            return list.sortedWith(
                compareByDescending<FamilyNote> { it.pinned }
                    .thenByDescending { it.createdAtMs }
            )
        }
    }
}
