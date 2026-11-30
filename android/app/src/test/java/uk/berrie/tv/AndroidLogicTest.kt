package uk.berrie.tv

import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Reports
import uk.berrie.tv.data.RuleRef
import uk.berrie.tv.data.Settings
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.download.Downloads
import uk.berrie.tv.notify.RecordingAlarms

/** Logic of the newer features that needs no Android device (the rest needs a phone). */
class AndroidLogicTest {
    private val now = 1_800_000_000.0

    private fun up(id: Long?, start: Double, state: String = "scheduled", rule: RuleRef? = null) =
        Upcoming(kind = if (id == null) "autorecord" else "recording", id = id, title = "Match $id", start = start, end = start + 7200,
            state = state, rule = rule)

    @Test
    fun alarmsOnlyForPlannedRecordingsWhoseAlarmTimeIsAhead() {
        val items = listOf(
            up(1, now + 3600),                                   // in an hour: alarm at -5 min
            up(2, now + 200),                                    // alarm time just past (starts in 3:20): no
            up(3, now + 3600, state = "recording"),              // already recording: no
            up(4, now + 7200, state = "skipped"),                // skipped: no
            up(null, now + 9000, state = "planned", rule = RuleRef(7, "PSV", "team:148:1")),   // auto-record, no id yet: yes
        )
        val wanted = RecordingAlarms.wanted(items, now)
        assertEquals(setOf(1L, null), wanted.values.map { it.id }.toSet())
        assertEquals(2, wanted.size)
        // the key is stable for the same recording and differs per start time (an edited recording gets a new alarm)
        assertEquals(RecordingAlarms.key(items[0]), RecordingAlarms.key(items[0].copy(title = "renamed")))
        assertTrue(RecordingAlarms.key(items[0]) != RecordingAlarms.key(items[0].copy(start = now + 4000)))
    }

    @Test
    fun aSavedCrashIsSplitIntoWhatWhereAndTheTrace() {
        val text = "2026.12.10 (10) Xiaomi MIBOX4 Android 9, thread main\n" +
            "android.os.NetworkOnMainThreadException\n\tat android.os.StrictMode.onNetwork(StrictMode.java:1)"
        val (message, details, where) = Reports.crashParts(text)
        assertEquals("android.os.NetworkOnMainThreadException", message)
        assertTrue(details.contains("StrictMode.onNetwork"))
        assertTrue(where.contains("MIBOX4"))
        assertEquals("crash", Reports.crashParts("only a header line").first)
    }

    @Test
    fun reportsOnlyWithConsent() {
        assertTrue(Reports.allowed(Settings(errorReports = "yes")))
        assertFalse(Reports.allowed(Settings(errorReports = "no")))
        assertFalse(Reports.allowed(Settings()))                     // not asked yet: nothing is sent
    }

    @Test
    fun downloadProgressText() {
        val meta = Downloads.Meta("PSV - AZ", "https://tv.berrie.uk", 1, "server", 4_000_000_000)
        val half = Downloads.Info("id", meta, Download.STATE_DOWNLOADING, 45.6f, 1_800_000_000, 4_000_000_000)
        assertEquals("45%", half.progress)
        assertTrue(half.active); assertFalse(half.done)
        // a running recording has no size yet: the amount so far
        val live = Downloads.Info("id", meta.copy(where = "live", size = null), Download.STATE_DOWNLOADING, -1f, 2_500_000_000, 0)
        assertEquals("2.5 GB", live.progress)
        val done = half.copy(state = Download.STATE_COMPLETED, percent = 100f)
        assertTrue(done.done); assertFalse(done.active)
    }
}
