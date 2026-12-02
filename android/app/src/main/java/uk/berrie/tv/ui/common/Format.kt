package uk.berrie.tv.ui.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.T

object Fmt {
    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    // day and month names in the profile's language (G6)
    private val dayHm get() = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", I18n.locale())
    private val day get() = DateTimeFormatter.ofPattern("EEE d MMM", I18n.locale())

    fun zone(): ZoneId = ZoneId.systemDefault()

    fun time(t: Double, zone: ZoneId = zone()): String = hm.format(Instant.ofEpochSecond(t.toLong()).atZone(zone))

    /** "Today 20:00", "Tomorrow 14:30", "Sat 6 Dec 20:00". */
    fun dayTime(t: Double, zone: ZoneId = zone()): String {
        val at = Instant.ofEpochSecond(t.toLong()).atZone(zone)
        val today = Instant.now().atZone(zone).toLocalDate()
        return when (ChronoUnit.DAYS.between(today, at.toLocalDate())) {
            0L -> T("Today") + " " + hm.format(at)
            1L -> T("Tomorrow") + " " + hm.format(at)
            -1L -> T("Yesterday") + " " + hm.format(at)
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
        return if (m >= 60) T("%s h %s min", m / 60, m % 60) else T("%s min", m)
    }

    fun bytes(b: Long?): String {
        if (b == null) return "?"
        val gb = b / 1e9
        return if (gb >= 1) String.format(Locale.US, "%.1f GB", gb) else String.format(Locale.US, "%.0f MB", b / 1e6)
    }

    fun now(): Double = System.currentTimeMillis() / 1000.0
}
