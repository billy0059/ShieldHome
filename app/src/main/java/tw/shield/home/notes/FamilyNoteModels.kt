package tw.shield.home.notes

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class FamilyNote(
    val id: String,
    val author: String,
    val colorHex: String = "#6BA3D6",
    val icon: String = "💬",
    val text: String,
    val createdAtMs: Long,
    val expiresAtMs: Long = 0L,
    val pinned: Boolean = false
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtMs > 0L && nowMs > expiresAtMs

    fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean =
        createdAtMs > 0L && (nowMs - createdAtMs) in 0L until 30 * 60_000L

    fun isExpiringToday(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (pinned || expiresAtMs <= 0L) return false
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val expireDate = Instant.ofEpochMilli(expiresAtMs).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(today, expireDate) <= 0L
    }

    fun expiryLabel(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        if (pinned || expiresAtMs <= 0L) return ""
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val expireDate = Instant.ofEpochMilli(expiresAtMs).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(today, expireDate)
        return when {
            days <= 0L -> "今日止"
            days == 1L -> "明日止"
            else -> "剩 ${days} 天"
        }
    }

    fun relativeTimeLabel(nowMs: Long = System.currentTimeMillis()): String {
        if (createdAtMs <= 0L) return ""
        val diffMin = ((nowMs - createdAtMs) / 60_000L).coerceAtLeast(0L)
        return when {
            diffMin < 1L -> "剛剛"
            diffMin < 60L -> "${diffMin} 分前"
            diffMin < 24 * 60L -> {
                val zdt = Instant.ofEpochMilli(createdAtMs).atZone(ZoneId.systemDefault())
                "%02d:%02d".format(zdt.hour, zdt.minute)
            }
            else -> {
                val zdt = Instant.ofEpochMilli(createdAtMs).atZone(ZoneId.systemDefault())
                "${zdt.monthValue}/${zdt.dayOfMonth}"
            }
        }
    }
}
