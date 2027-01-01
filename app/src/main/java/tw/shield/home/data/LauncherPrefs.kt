package tw.shield.home.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import tw.shield.home.calendar.CalendarSource
import tw.shield.home.weather.WeatherLocation

/**
 * Lightweight SharedPreferences wrapper storing calendar sources, dock order, hidden apps, and display options.
 */
class LauncherPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("shield_home_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_CALENDAR_SOURCES = "calendar_sources"
        private const val KEY_DOCK_PACKAGES = "dock_packages"
        private const val KEY_HIDDEN_PACKAGES = "hidden_packages"
        private const val KEY_IS_24_HOUR = "is_24_hour"
        private const val KEY_SHOW_MOBILE_APPS = "show_mobile_apps"
        private const val KEY_SYNC_MINUTES = "sync_minutes"
        private const val KEY_WEATHER_LOCATION = "weather_location"
        private const val KEY_DISABLED_CALENDAR_IDS = "disabled_calendar_ids"

        const val TAIWAN_HOLIDAYS_ICS =
            "https://calendar.google.com/calendar/ical/zh-tw.taiwan%23holiday%40group.v.calendar.google.com/public/basic.ics"

        val MUTED_PALETTE = listOf(
            "#E5E5EA", // Crisp Silver
            "#6BA3D6", // Slate Blue
            "#D97766", // Muted Terracotta
            "#78B894", // Sage Green
            "#C8A464", // Warm Sand
            "#A78EC9"  // Muted Lavender
        )
    }

    var is24Hour: Boolean
        get() = prefs.getBoolean(KEY_IS_24_HOUR, true)
        set(value) = prefs.edit().putBoolean(KEY_IS_24_HOUR, value).apply()

    var showMobileApps: Boolean
        get() = prefs.getBoolean(KEY_SHOW_MOBILE_APPS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_MOBILE_APPS, value).apply()

    var syncIntervalMinutes: Int
        get() = prefs.getInt(KEY_SYNC_MINUTES, 30).coerceIn(5, 360)
        set(value) = prefs.edit().putInt(KEY_SYNC_MINUTES, value.coerceIn(5, 360)).apply()

    fun getCalendarSources(): List<CalendarSource> {
        val raw = prefs.getString(KEY_CALENDAR_SOURCES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<CalendarSource>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    CalendarSource(
                        id = o.optString("id", "cal_$i"),
                        name = o.optString("name", "日曆"),
                        url = o.optString("url", ""),
                        colorHex = o.optString("colorHex", "#6BA3D6"),
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setCalendarSources(sources: List<CalendarSource>) {
        val arr = JSONArray()
        for (s in sources) {
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("url", s.url)
                    put("colorHex", s.colorHex)
                    put("enabled", s.enabled)
                }
            )
        }
        prefs.edit().putString(KEY_CALENDAR_SOURCES, arr.toString()).apply()
    }

    fun getDockPackages(): List<String> {
        val raw = prefs.getString(KEY_DOCK_PACKAGES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setDockPackages(packages: List<String>) {
        val arr = JSONArray()
        packages.distinct().take(7).forEach { arr.put(it) }
        prefs.edit().putString(KEY_DOCK_PACKAGES, arr.toString()).apply()
    }

    fun clearDockPackages() {
        prefs.edit().remove(KEY_DOCK_PACKAGES).apply()
    }

    fun getHiddenPackages(): Set<String> {
        return prefs.getStringSet(KEY_HIDDEN_PACKAGES, emptySet())?.toSet() ?: emptySet()
    }

    fun setHiddenPackages(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_HIDDEN_PACKAGES, packages).apply()
    }

    fun toggleHidden(packageName: String): Boolean {
        val current = getHiddenPackages().toMutableSet()
        val nowHidden = if (current.contains(packageName)) {
            current.remove(packageName)
            false
        } else {
            current.add(packageName)
            true
        }
        setHiddenPackages(current)
        return nowHidden
    }

    fun getWeatherLocation(): WeatherLocation? {
        val raw = prefs.getString(KEY_WEATHER_LOCATION, null) ?: return null
        return try {
            val o = JSONObject(raw)
            val isAuto = o.optBoolean("isAuto", true)
            if (isAuto) return null
            WeatherLocation(
                name = o.optString("name", "台北市"),
                latitude = o.getDouble("latitude"),
                longitude = o.getDouble("longitude"),
                isAuto = false
            )
        } catch (_: Exception) {
            null
        }
    }

    fun setWeatherLocation(location: WeatherLocation?) {
        if (location == null || location.isAuto) {
            prefs.edit().remove(KEY_WEATHER_LOCATION).apply()
            return
        }
        val o = JSONObject().apply {
            put("name", location.name)
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("isAuto", false)
        }
        prefs.edit().putString(KEY_WEATHER_LOCATION, o.toString()).apply()
    }

    fun getDisabledCalendarIds(): Set<String> {
        return prefs.getStringSet(KEY_DISABLED_CALENDAR_IDS, emptySet())?.toSet() ?: emptySet()
    }

    fun setDisabledCalendarIds(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_DISABLED_CALENDAR_IDS, ids).apply()
    }

    fun toggleDisabledCalendarId(id: String): Boolean {
        val cur = getDisabledCalendarIds().toMutableSet()
        val nowDisabled = if (cur.contains(id)) {
            cur.remove(id)
            false
        } else {
            cur.add(id)
            true
        }
        setDisabledCalendarIds(cur)
        return nowDisabled
    }
}
