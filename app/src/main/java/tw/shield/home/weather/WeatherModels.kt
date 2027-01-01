package tw.shield.home.weather

import java.time.LocalDate

enum class WeatherKind {
    CLEAR,
    PARTLY_CLOUDY,
    CLOUDY,
    FOG,
    DRIZZLE,
    RAIN,
    HEAVY_RAIN,
    THUNDER,
    SNOW
}

data class WeatherLocation(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val isAuto: Boolean = true
)

data class DailyForecast(
    val date: LocalDate,
    val weatherCode: Int,
    val tempMax: Double,
    val tempMin: Double,
    val rainProb: Int
)

data class WeatherSnapshot(
    val locationName: String,
    val currentTemp: Double,
    val apparentTemp: Double,
    val humidity: Int,
    val weatherCode: Int,
    val isDay: Boolean,
    val daily: List<DailyForecast>,
    val updatedAtEpochMs: Long
)

object WmoWeather {

    fun kindOf(code: Int): WeatherKind = when (code) {
        0 -> WeatherKind.CLEAR
        1, 2 -> WeatherKind.PARTLY_CLOUDY
        3 -> WeatherKind.CLOUDY
        45, 48 -> WeatherKind.FOG
        51, 53, 55, 56, 57 -> WeatherKind.DRIZZLE
        61, 63, 66, 80, 81 -> WeatherKind.RAIN
        65, 67, 82 -> WeatherKind.HEAVY_RAIN
        71, 73, 75, 77, 85, 86 -> WeatherKind.SNOW
        95, 96, 99 -> WeatherKind.THUNDER
        else -> WeatherKind.CLOUDY
    }

    fun labelOf(code: Int): String = when (code) {
        0 -> "晴朗"
        1 -> "大致晴朗"
        2 -> "多雲時晴"
        3 -> "陰天"
        45, 48 -> "有霧"
        51, 53 -> "毛毛雨"
        55, 56, 57 -> "細雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "凍雨"
        71, 73, 75, 77, 85, 86 -> "降雪"
        80 -> "局部陣雨"
        81 -> "陣雨"
        82 -> "強陣雨"
        95, 96, 99 -> "雷陣雨"
        else -> "多雲"
    }

    private val CITY_ZH_MAP = mapOf(
        "taipei" to "台北市",
        "taipei city" to "台北市",
        "new taipei" to "新北市",
        "new taipei city" to "新北市",
        "banqiao" to "新北市",
        "banqiao district" to "新北市",
        "taoyuan" to "桃園市",
        "taoyuan city" to "桃園市",
        "hsinchu" to "新竹市",
        "hsinchu city" to "新竹市",
        "zhubei" to "新竹縣",
        "taichung" to "台中市",
        "taichung city" to "台中市",
        "tainan" to "台南市",
        "tainan city" to "台南市",
        "kaohsiung" to "高雄市",
        "kaohsiung city" to "高雄市",
        "keelung" to "基隆市",
        "yilan" to "宜蘭縣",
        "hualien" to "花蓮縣",
        "taitung" to "台東縣",
        "chiayi" to "嘉義市",
        "changhua" to "彰化縣",
        "pingtung" to "屏東縣",
        "nantou" to "南投縣",
        "miaoli" to "苗栗縣",
        "yunlin" to "雲林縣",
        "tokyo" to "東京",
        "osaka" to "大阪",
        "seoul" to "首爾",
        "hong kong" to "香港",
        "singapore" to "新加坡"
    )

    fun localizeCityName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "台北市"
        return CITY_ZH_MAP[trimmed.lowercase()] ?: trimmed
    }
}
