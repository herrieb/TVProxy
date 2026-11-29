package uk.berrie.tv.ui.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

object Fmt {
    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    private val dayHm = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.getDefault())
    private val day = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

    fun zone(): ZoneId = ZoneId.systemDefault()

    fun time(t: Double, zone: ZoneId = zone()): String = hm.format(Instant.ofEpochSecond(t.toLong()).atZone(zone))

    /** "Today 20:00", "Tomorrow 14:30", "Sat 6 Dec 20:00". */
    fun dayTime(t: Double, zone: ZoneId = zone()): String {
        val at = Instant.ofEpochSecond(t.toLong()).atZone(zone)
        val today = Instant.now().atZone(zone).toLocalDate()
        return when (ChronoUnit.DAYS.between(today, at.toLocalDate())) {
            0L -> "Today " + hm.format(at)
            1L -> "Tomorrow " + hm.format(at)
            -1L -> "Yesterday " + hm.format(at)
            else -> dayHm.format(at)
        }
    }

    fun day(t: Double, zone: ZoneId = zone()): String = day.format(Instant.ofEpochSecond(t.toLong()).atZone(zone))

    fun range(start: Double?, end: Double?): String =
        if (start == null) "" else dayTime(start) + (end?.let { "–" + time(it) } ?: "")

    /** Shows the household's time as well when it differs from the phone's. */
    fun withServerTime(t: Double, serverZone: String?): String {
        val local = time(t)
        val z = runCatching { ZoneId.of(serverZone ?: "") }.getOrNull() ?: return local
        val other = time(t, z)
        return if (other == local) local else "$local ($other ${z.id.substringAfter('/')})"
    }

    fun duration(seconds: Double): String {
        val m = (seconds / 60).toLong()
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    fun bytes(b: Long?): String {
        if (b == null) return "?"
        val gb = b / 1e9
        return if (gb >= 1) String.format(Locale.US, "%.1f GB", gb) else String.format(Locale.US, "%.0f MB", b / 1e6)
    }

    fun now(): Double = System.currentTimeMillis() / 1000.0
}
