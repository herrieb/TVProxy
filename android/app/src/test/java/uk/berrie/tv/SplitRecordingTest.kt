package uk.berrie.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Avail
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.PickTab
import uk.berrie.tv.data.Playable
import uk.berrie.tv.data.RecScreen
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.SplitRec
import uk.berrie.tv.data.SplitState
import uk.berrie.tv.data.Upcoming
import java.time.ZoneId

/** A recording as a screen of the split screen: the picker's sections, no stream, the selected screen, progress, end. */
class SplitRecordingTest {
    @After fun english() { I18n.lang = "en" }

    private val zone = ZoneId.of("Europe/Amsterdam")
    private val now = 1_765_544_400.0                       // 12 Dec 2025 13:00 in Amsterdam
    private val src = listOf(Source("server", "https://tv/recordings/1/file", auth = true))

    private fun rec(id: Long, title: String, start: Double, source: String = "local") =
        Recording(id, title, start = start, end = start + 3600, sources = src, source = source)

    @Test fun `recordings section, today's matches first, then still recording, then the most recent`() {
        val lib = listOf(
            rec(1, "Journaal", now - 3 * 3600),
            rec(2, "PSV – Ajax", now - 2 * 3600),
            rec(3, "Feyenoord – AZ", now - 3 * 86400),               // a match, but not today
            rec(4, "Galatasaray - Fenerbahçe", now - 3600, "partner"),
            Recording(5, "No copy", start = now - 600, end = now),   // nowhere to play it from
        )
        val running = listOf(Upcoming("recording", 6, "Studio Sport", start = now - 900, end = now + 900, state = "recording"),
            Upcoming("recording", 7, "Later", start = now + 3600, state = "scheduled"))
        val picks = SplitRec.picks(lib, running, now, zone = zone)
        assertEquals(listOf(4L, 2L, 6L, 1L, 3L), picks.map { it.id })
        assertTrue(picks.first { it.id == 6L }.live)
        assertEquals("partner", picks.first().source)
        // the one playing in the other screen is not offered
        assertFalse(SplitRec.picks(lib, running, now, excludeId = 2, zone = zone).any { it.id == 2L })
        // a match title from today's sport data counts too
        assertTrue(SplitRec.picks(listOf(rec(8, "Eredivisie: Twente Heracles", now - 60)), emptyList(), now, listOf("Twente Heracles"), zone = zone).single().match)
    }

    @Test fun `a recording needs no stream, always free, with the reason line`() {
        val r = SplitRec.picks(listOf(rec(1, "x", now - 60, "partner")), emptyList(), now, zone = zone).single()
        val p = SplitRec.playable(r)
        assertEquals(Avail.FREE, p.avail); assertTrue(p.ok)
        assertEquals("From the recording: no stream needed", p.reason)
        assertTrue(p.badge.isNotBlank())                           // a partner recording has its badge
    }

    @Test fun `no free stream, choose a recording instead, and the picker opens on the recordings`() {
        val busy = Playable(Avail.BUSY, "Netherlands stream in use: NPO 1 (watching)")
        val h = SplitRec.hint(busy, hasRecordings = true)
        assertTrue(h.toRecordings)
        assertEquals("Netherlands stream in use: NPO 1 (watching) · Choose a recording instead", h.reason)
        assertFalse(SplitRec.hint(busy, hasRecordings = false).toRecordings)
        assertFalse(SplitRec.hint(Playable(Avail.FREE), true).toRecordings)
        assertFalse(SplitRec.hint(Playable(Avail.DEVICE, "x"), true).toRecordings)
        assertEquals(PickTab.RECORDINGS, SplitRec.firstTab(listOf(busy, busy), true))
        assertEquals(PickTab.LIVE, SplitRec.firstTab(listOf(busy, Playable(Avail.FREE)), true))
        assertEquals(PickTab.LIVE, SplitRec.firstTab(listOf(busy), false))
        I18n.lang = "nl"
        assertTrue(SplitRec.hint(busy, true).reason.endsWith(I18n.t("Choose a recording instead")))
    }

    @Test fun `seek acts on the selected screen`() {
        val s = SplitState(main = 1)
        assertEquals(1, SplitRec.seekTarget(s) { it == 1 })
        assertNull(SplitRec.seekTarget(s) { it == 0 })                // the selected one is live
        assertEquals(0, SplitRec.seekTarget(SplitState(main = 0)) { true })
        assertEquals(40.0, SplitRec.seekTo(10.0, 30.0, 3600.0), 0.0)
        assertEquals(0.0, SplitRec.seekTo(5.0, -10.0, 3600.0), 0.0)
        assertEquals(3599.0, SplitRec.seekTo(3590.0, 30.0, 3600.0), 0.0)
        assertEquals(4000.0, SplitRec.seekTo(3970.0, 30.0, 0.0), 0.0)   // length not known yet
    }

    @Test fun `progress is saved every 30 s like normal playback, and as watched at the end`() {
        var r = RecScreen(1, durationS = 3600.0)
        val (a, due1) = SplitRec.tick(r, 3.0, 3600.0, 10_000)
        assertFalse(due1)                                          // under 5 s: nothing worth saving
        val (b, due2) = SplitRec.tick(a, 60.0, 3600.0, 40_000)
        assertTrue(due2); assertEquals(40_000, b.savedAtMs)
        val (c, due3) = SplitRec.tick(b, 70.0, 3600.0, 50_000)
        assertFalse(due3)
        val (_, due4) = SplitRec.tick(c, 100.0, 3600.0, 70_000)
        assertTrue(due4)
        assertEquals(60.0, SplitRec.progress(b)!!.positionS, 0.0)
        assertFalse(SplitRec.progress(b)!!.watched)
        assertNull(SplitRec.progress(RecScreen(1, positionS = 2.0)))
        r = SplitRec.end(c)
        assertTrue(r.ended); assertTrue(SplitRec.watched(r)); assertTrue(SplitRec.progress(r)!!.watched)
        assertEquals(3600.0, r.positionS, 0.0)
        val again = SplitRec.replay(r)
        assertFalse(again.ended); assertEquals(0.0, again.positionS, 0.0)
        assertTrue(SplitRec.watched(RecScreen(1, positionS = 3500.0, durationS = 3600.0)))
    }
}
