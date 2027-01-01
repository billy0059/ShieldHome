package tw.shield.home.weather

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate

/**
 * Fetches current weather and 7-day forecast from Open-Meteo (zero API key required),
 * auto-detecting city via IP geolocation unless the user sets a custom city,
 * and caches the latest snapshot to disk for instant home screen rendering.
 */
class WeatherRepository(private val context: Context) {

    private val cacheFile: File
        get() = File(context.filesDir, "weather_cache.json")

    fun loadCached(): WeatherSnapshot? {
        if (!cacheFile.exists()) return null
        return try {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("daily") ?: JSONArray()
            val daily = mutableListOf<DailyForecast>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                daily.add(
                    DailyForecast(
                        date = LocalDate.parse(o.getString("date")),
                        weatherCode = o.optInt("weatherCode", 3),
                        tempMax = o.optDouble("tempMax", 0.0),
                        tempMin = o.optDouble("tempMin", 0.0),
                        rainProb = o.optInt("rainProb", 0)
                    )
                )
            }
            WeatherSnapshot(
                locationName = root.optString("locationName", "台北市"),
                currentTemp = root.optDouble("currentTemp", 0.0),
                apparentTemp = root.optDouble("apparentTemp", 0.0),
                humidity = root.optInt("humidity", 0),
                weatherCode = root.optInt("weatherCode", 3),
                isDay = root.optBoolean("isDay", true),
                daily = daily,
                updatedAtEpochMs = root.optLong("updatedAt", 0L)
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun sync(customLocation: WeatherLocation?): WeatherSnapshot? = withContext(Dispatchers.IO) {
        try {
            val loc = if (customLocation != null && !customLocation.isAuto) {
                customLocation
            } else {
                detectLocationByIp() ?: WeatherLocation("台北市", 25.0330, 121.5654, isAuto = true)
            }

            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=${loc.latitude}&longitude=${loc.longitude}" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto&forecast_days=7"

            val body = httpGet(url)
            val root = JSONObject(body)
            val cur = root.getJSONObject("current")
            val dailyObj = root.getJSONObject("daily")
            val times = dailyObj.getJSONArray("time")
            val codes = dailyObj.getJSONArray("weather_code")
            val maxs = dailyObj.getJSONArray("temperature_2m_max")
            val mins = dailyObj.getJSONArray("temperature_2m_min")
            val rains = dailyObj.optJSONArray("precipitation_probability_max")

            val daily = mutableListOf<DailyForecast>()
            for (i in 0 until times.length()) {
                daily.add(
                    DailyForecast(
                        date = LocalDate.parse(times.getString(i)),
                        weatherCode = codes.optInt(i, 3),
                        tempMax = maxs.optDouble(i, 0.0),
                        tempMin = mins.optDouble(i, 0.0),
                        rainProb = rains?.optInt(i, 0) ?: 0
                    )
                )
            }

            val snapshot = WeatherSnapshot(
                locationName = WmoWeather.localizeCityName(loc.name),
                currentTemp = cur.optDouble("temperature_2m", 0.0),
                apparentTemp = cur.optDouble("apparent_temperature", 0.0),
                humidity = cur.optInt("relative_humidity_2m", 0),
                weatherCode = cur.optInt("weather_code", 3),
                isDay = cur.optInt("is_day", 1) == 1,
                daily = daily,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            saveCache(snapshot)
            snapshot
        } catch (_: Exception) {
            loadCached()
        }
    }

    suspend fun geocodeCity(query: String): WeatherLocation? = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext null

        // 1. Try OpenStreetMap Nominatim first (accurate down to Taiwan districts like "台北市 中正區")
        try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val body = httpGet(
                "https://nominatim.openstreetmap.org/search?format=jsonv2&q=$encoded&limit=1&accept-language=zh-TW&addressdetails=1"
            )
            val arr = JSONArray(body)
            if (arr.length() > 0) {
                val first = arr.getJSONObject(0)
                val lat = first.getDouble("lat")
                val lon = first.getDouble("lon")
                val addr = first.optJSONObject("address")
                val label = formatDistrictFromAddress(addr) ?: trimmed.replace('臺', '台')
                return@withContext WeatherLocation(
                    name = label,
                    latitude = lat,
                    longitude = lon,
                    isAuto = false
                )
            }
        } catch (_: Exception) {
        }

        // 2. Fallback: Open-Meteo Geocoding
        try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val body = httpGet(
                "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=zh&format=json"
            )
            val arr = JSONObject(body).optJSONArray("results") ?: return@withContext null
            if (arr.length() == 0) return@withContext null
            val first = arr.getJSONObject(0)
            val name = first.optString("name", trimmed)
            val lat = first.getDouble("latitude")
            val lon = first.getDouble("longitude")
            WeatherLocation(
                name = WmoWeather.localizeCityName(name),
                latitude = lat,
                longitude = lon,
                isAuto = false
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun detectLocationByIp(): WeatherLocation? {
        var baseLoc: WeatherLocation? = null
        // 1. Primary: ipwho.is (HTTPS, fast, no key)
        try {
            val json = JSONObject(httpGet("https://ipwho.is/"))
            if (json.optBoolean("success", false)) {
                val city = json.optString("city").ifBlank { json.optString("region") }
                val lat = json.optDouble("latitude", Double.NaN)
                val lon = json.optDouble("longitude", Double.NaN)
                if (!lat.isNaN() && !lon.isNaN() && city.isNotBlank()) {
                    baseLoc = WeatherLocation(WmoWeather.localizeCityName(city), lat, lon, isAuto = true)
                }
            }
        } catch (_: Exception) {
        }
        // 2. Fallback: ip-api.com
        if (baseLoc == null) {
            try {
                val json = JSONObject(httpGet("http://ip-api.com/json/?fields=status,city,regionName,lat,lon"))
                if (json.optString("status") == "success") {
                    val city = json.optString("city").ifBlank { json.optString("regionName") }
                    val lat = json.optDouble("lat", Double.NaN)
                    val lon = json.optDouble("lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN() && city.isNotBlank()) {
                        baseLoc = WeatherLocation(WmoWeather.localizeCityName(city), lat, lon, isAuto = true)
                    }
                }
            } catch (_: Exception) {
            }
        }
        if (baseLoc == null) return null

        // Enrich city name with district (e.g., "台北市 中正區") via free reverse geocoding
        val detailed = reverseGeocodeDistrict(baseLoc.latitude, baseLoc.longitude)
        return if (!detailed.isNullOrBlank()) baseLoc.copy(name = detailed) else baseLoc
    }

    private fun reverseGeocodeDistrict(lat: Double, lon: Double): String? {
        // 1. BigDataCloud free reverse geocode (fast, Traditional Chinese district support)
        try {
            val url = "https://api.bigdatacloud.net/data/reverse-geocode-client" +
                "?latitude=$lat&longitude=$lon&localityLanguage=zh-Hant"
            val o = JSONObject(httpGet(url))
            val city = o.optString("city").ifBlank { o.optString("principalSubdivision") }.trim().replace('臺', '台')
            val district = o.optString("locality").trim().replace('臺', '台')
            if (city.isNotBlank() && district.isNotBlank() && district != city) {
                return "$city $district"
            }
            if (city.isNotBlank()) return city
        } catch (_: Exception) {
        }
        // 2. Fallback: OpenStreetMap Nominatim
        try {
            val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lon&accept-language=zh-TW"
            val o = JSONObject(httpGet(url))
            return formatDistrictFromAddress(o.optJSONObject("address"))
        } catch (_: Exception) {
        }
        return null
    }

    private fun formatDistrictFromAddress(addr: JSONObject?): String? {
        if (addr == null) return null
        val city = addr.optString("city")
            .ifBlank { addr.optString("county") }
            .ifBlank { addr.optString("state") }
            .trim()
            .replace('臺', '台')
        val district = addr.optString("suburb")
            .ifBlank { addr.optString("city_district") }
            .ifBlank { addr.optString("town") }
            .ifBlank { addr.optString("district") }
            .trim()
            .replace('臺', '台')
        return when {
            city.isNotBlank() && district.isNotBlank() && district != city -> "$city $district"
            city.isNotBlank() -> city
            district.isNotBlank() -> district
            else -> null
        }
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ShieldHome/1.2")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun saveCache(s: WeatherSnapshot) {
        try {
            val arr = JSONArray()
            for (d in s.daily) {
                arr.put(
                    JSONObject().apply {
                        put("date", d.date.toString())
                        put("weatherCode", d.weatherCode)
                        put("tempMax", d.tempMax)
                        put("tempMin", d.tempMin)
                        put("rainProb", d.rainProb)
                    }
                )
            }
            val root = JSONObject().apply {
                put("locationName", s.locationName)
                put("currentTemp", s.currentTemp)
                put("apparentTemp", s.apparentTemp)
                put("humidity", s.humidity)
                put("weatherCode", s.weatherCode)
                put("isDay", s.isDay)
                put("updatedAt", s.updatedAtEpochMs)
                put("daily", arr)
            }
            cacheFile.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }
}
