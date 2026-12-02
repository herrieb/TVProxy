package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.AdBreak
import uk.berrie.tv.data.AdSkip
import uk.berrie.tv.data.Library
import uk.berrie.tv.data.Timeshift
import uk.berrie.tv.data.TimeshiftState
import uk.berrie.tv.data.json

/** Pause & rewind live TV (app/timeshift.py) and skipping ads (app/adskip.py), as webOS (features/adskip tests). */
class TimeshiftAdSkipTest {
    private val now = 1_800_000_000.0

    @Test
    fun leaseAnswerParsesAndGivesTheClockDifference() {
        val s = json.decodeFromString(TimeshiftState.serializer(),
            """{"buffering": true, "since": ${now - 600}, "now": $now, "seconds": 600.0, "keep_seconds": 5400, "why": ""}""")
        assertTrue(s.buffering)
        assertEquals(5400.0, s.keepSeconds, 0.0)
        assertEquals(2.5, Timeshift.skew(s, now - 2.5), 1e-6)
        assertEquals(0.0, Timeshift.skew(TimeshiftState(), now), 0.0)
        // not kept: only the flag (no keep_seconds)
        assertFalse(json.decodeFromString(TimeshiftState.serializer(), """{"buffering": false, "since": 1, "now": 1, "seconds": 0}""").buffering)
    }

    @Test
    fun theMomentOnScreen() {
        assertEquals(now, Timeshift.onScreen(now, null, null, 99.0), 0.0)                 // live
        assertEquals(now - 120, Timeshift.onScreen(now, now - 120, now - 300, 50.0), 0.0) // paused: the moment then
        assertEquals(now - 250, Timeshift.onScreen(now, null, now - 300, 50.0), 0.0)      // from the buffer + played
        assertEquals(now, Timeshift.onScreen(now, null, now - 10, 50.0), 0.0)             // never past live
    }

    @Test
    fun startFromTheBufferOrLive() {
        val since = now - 1800
        assertNull(Timeshift.startAt(now, since, now - 5, ok = true))          // nearly now: live
        assertNull(Timeshift.startAt(now, since, now - 600, ok = false))       // no buffer: live
        assertEquals(now - 600, Timeshift.startAt(now, since, now - 600, ok = true)!!, 0.0)
        assertEquals(since, Timeshift.startAt(now, since, now - 3600, ok = true)!!, 0.0)   // not before the oldest kept
    }

    @Test
    fun seekStaysBetweenTheBufferAndNow() {
        val since = now - 100
        assertEquals(now - 30, Timeshift.seek(now, since, now, -30.0), 0.0)
        assertEquals(since, Timeshift.seek(now, since, now - 90, -30.0), 0.0)
        assertEquals(now, Timeshift.seek(now, since, now - 10, 30.0), 0.0)
        assertEquals(now - 30, Timeshift.seek(now, 0.0, now, -30.0), 0.0)     // since unknown: no lower bound
    }

    @Test
    fun programmeStartOnlyWhenTheBufferHoldsIt() {
        assertTrue(Timeshift.canStartProgramme(now - 1800, now - 900, ok = true))
        assertFalse(Timeshift.canStartProgramme(now - 600, now - 900, ok = true))
        assertFalse(Timeshift.canStartProgramme(now - 1800, now - 900, ok = false))
        assertFalse(Timeshift.canStartProgramme(now - 1800, null, ok = true))
    }

    @Test
    fun behindLiveText() {
        assertEquals("Live", Timeshift.behindText(3.0))
        assertEquals("−01:23 behind live", Timeshift.behindText(83.4))
        assertEquals("−1:02:03 behind live", Timeshift.behindText(3723.0))
        assertEquals(120.0, Timeshift.behind(now, now - 120), 0.0)
        assertEquals(0.0, Timeshift.behind(now, now + 5), 0.0)
        assertEquals("⏸ Paused · −02:00 behind live", Timeshift.barText(now, now - 120, true, null, now - 120))
        assertEquals("⏪ −03:00 behind live", Timeshift.barText(now, now - 120, false, now - 180, now - 120))
        assertEquals("⏩ −01:30 behind live", Timeshift.barText(now, now - 120, false, now - 90, now - 120))
        assertEquals("⏵ −02:00 behind live", Timeshift.barText(now, now - 120, false, null, now - 120))
    }

    @Test
    fun adBreaksOfLibraryItems() {
        val lib = json.decodeFromString(Library.serializer(), """{"items": [
            {"id": 1, "title": "Match", "start": 1, "end": 7201, "ads": [
              {"start_s": 600.0, "end_s": 780.5, "start_byte": 1000, "end_byte": 2000},
              {"start_s": 1800.0, "end_s": 1920.0, "start_byte": 3000, "end_byte": 4000}]},
            {"id": 2, "title": "Old", "start": 1, "end": 2}]}""")
        val ads = lib.items[0].ads
        assertEquals(2, ads.size)
        assertEquals(AdBreak(600.0, 780.5, 1000, 2000), ads[0])
        assertTrue(lib.items[1].ads.isEmpty())                     // older servers / not analysed: none
        assertNull(AdSkip.at(ads, 599.0))
        assertEquals(ads[0], AdSkip.at(ads, 600.0))
        assertEquals(ads[0], AdSkip.at(ads, 777.0))
        assertNull(AdSkip.at(ads, 778.0))                          // its last 3 seconds: not offered any more
        assertEquals(ads[1], AdSkip.at(ads, 1850.0))
        assertNull(AdSkip.at(emptyList(), 650.0))
        assertEquals("Ads skipped (2:30)", AdSkip.skippedText(ads[0], 630.5))
        assertEquals("Ads skipped (3:00)", AdSkip.skippedText(ads[0], 500.0))
    }
}
