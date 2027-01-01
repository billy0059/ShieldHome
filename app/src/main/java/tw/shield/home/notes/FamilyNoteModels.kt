package tw.shield.home.notes

import java.time.Instant
import java.time.ZoneId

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
