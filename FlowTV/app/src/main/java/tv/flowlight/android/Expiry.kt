package tv.flowlight.android

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal data class Expiry(val millis: Long, val expired: Boolean) {
    companion object {
        fun parse(raw: String, status: String, zone:ZoneId = ZoneId.systemDefault()): Expiry {
            val value = raw.trim()
            val epoch = value.toLongOrNull()
            val ms = when {
                epoch != null -> when (epoch) {
                    in 1..9999999999L -> epoch * 1000L
                    in 10000000000L..253402300799999L -> epoch
                    else -> 0L
                }
                else -> runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
                    ?: runCatching { LocalDateTime.parse(value.replace(' ','T')).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
                    ?: runCatching { LocalDate.parse(value).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()-1 }.getOrDefault(0L)
            }
            return Expiry(ms,status.equals("Expired",true))
        }
    }
    fun isExpired(now:Long = System.currentTimeMillis()) = expired || (millis > 0 && millis <= now)

    fun label(now:Long = System.currentTimeMillis(), zone:ZoneId = ZoneId.systemDefault()): String {
        if (millis <= 0) return if (expired) "已过期 · 日期未知" else "到期日未提供"
        val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(),date)
        return when {
            isExpired(now) -> "已过期  $date"
            days == 0L -> "今天到期  $date"
            days in 1L..7L -> "剩 $days 天  $date"
            else -> "到期  $date"
        }
    }
}
