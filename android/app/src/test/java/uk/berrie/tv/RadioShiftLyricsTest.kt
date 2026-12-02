package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Lyrics
import uk.berrie.tv.data.LyricsLogic
import uk.berrie.tv.data.RadioPos
import uk.berrie.tv.data.RadioShift
import uk.berrie.tv.data.RadioSongAt
import uk.berrie.tv.data.VisMode
import uk.berrie.tv.data.json

/** Radio pause & rewind (app/radio_shift.py) and synced lyrics (app/lyrics.py), as webOS (logic/more tests). */
class RadioShiftLyricsTest {
    private val songs = listOf(RadioSongAt(0.0, "A - x", true), RadioSongAt(30.0, "", true), RadioSongAt(60.0, "B - y", true))

    @Test
    fun songAtAndLyricLine() {
        assertEquals("A - x", RadioShift.songAt(songs, 10.0)?.title)
        assertNull("news: no song", RadioShift.songAt(songs, 40.0))
        assertEquals("B - y", RadioShift.songAt(songs, 61.0)?.title)
        assertEquals("B - y", RadioShift.songAt(songs, 59.995)?.title)
        assertNull(RadioShift.songAt(emptyList(), 5.0))
        val lines = listOf(1.0 to "a", 3.5 to "b", 9.0 to "c")
        assertEquals(-1, RadioShift.lyricLine(lines, 0.2))
        assertEquals(1, RadioShift.lyricLine(lines, 4.0))
        assertEquals(2, RadioShift.lyricLine(lines, 99.0))
    }

    @Test
    fun positionAndLyricsAnswersParse() {
        val p = json.decodeFromString(RadioPos.serializer(),
            """{"live_s": 120.5, "since_s": 3.0, "ended": false, "songs": [{"at_s": 0.0, "title": "A - x", "exact": false}, {"at_s": 61.2, "title": "B - y", "exact": true}]}""")
        assertEquals(120.5, p.liveS, 0.0)
        assertEquals(2, p.songs.size)
        assertTrue(p.songs[1].exact)
        val l = json.decodeFromString(Lyrics.serializer(),
            """{"found": true, "artist": "Queen", "title": "Bohemian Rhapsody", "lines": [[0.5, "Is this the real life?"], [4.2, ""]], "plain": "Is this", "duration_s": 354, "instrumental": false}""")
        assertTrue(l.found)
        assertEquals(listOf(0.5 to "Is this the real life?", 4.2 to ""), l.timed())
        assertEquals(354.0, l.durationS, 0.0)
        assertFalse(json.decodeFromString(Lyrics.serializer(), """{"found": false, "lines": [], "plain": ""}""").found)
    }

    @Test
    fun bufferUrlsAndIds() {
        val id = RadioShift.newId()
        assertTrue(Regex("^[a-z0-9]{6,32}$").matches(id))
        val relay = "https://tv.example/api/app/v1/cg/1-abc/radio/7"
        assertEquals("$relay?viz=$id&dim=1", RadioShift.streamUrl(relay, id))
        assertEquals("$relay?viz=$id&dim=1&from=90.50", RadioShift.streamUrl(relay, id, 90.5))
        assertEquals("$relay?viz=$id&dim=1&from=0.00", RadioShift.streamUrl(relay, id, -3.0))
        assertEquals("$relay/viz?s=$id", RadioShift.vizUrl(relay, id))
    }

    @Test
    fun behindLivePauseResumeAndSeek() {
        val pos = RadioPos(liveS = 600.0, sinceS = 10.0)
        assertEquals(605.0, RadioShift.liveNow(pos, 5.0, 0.0), 0.0)
        assertEquals(42.0, RadioShift.liveNow(null, 5.0, 42.0), 0.0)
        assertEquals(125.0, RadioShift.time(100.0, 25.0), 0.0)
        // live (not shifted): the connect lag is not shown
        assertEquals(0.0, RadioShift.behind(605.0, 580.0, null, false), 0.0)
        assertEquals(105.0, RadioShift.behind(605.0, 0.0, 500.0, false), 0.0)
        assertEquals(65.0, RadioShift.behind(605.0, 540.0, null, true), 0.0)
        // resume: not before the oldest second kept
        assertEquals(10.0, RadioShift.resumeAt(2.0, pos), 0.0)
        assertEquals(300.0, RadioShift.resumeAt(300.0, null), 0.0)
        assertTrue(RadioShift.shortPause(1_000, 5_000))
        assertFalse(RadioShift.shortPause(1_000, 12_000))
        // ±30 s within [since, live]
        assertEquals(570.0, RadioShift.seek(600.0, -30.0, 10.0, 605.0), 0.0)
        assertEquals(10.0, RadioShift.seek(20.0, -30.0, 10.0, 605.0), 0.0)
        assertEquals(605.0, RadioShift.seek(590.0, 30.0, 10.0, 605.0), 0.0)
        assertTrue(RadioShift.isLive(605.0, 603.0))
        assertFalse(RadioShift.isLive(605.0, 575.0))
        assertEquals(30.0, RadioShift.STEP, 0.0)
    }

    @Test
    fun texts() {
        assertEquals("Live", RadioShift.behindText(1.0))
        assertEquals("−01:23 behind live", RadioShift.behindText(83.4))
        assertEquals("", RadioShift.stateText(false, 0.0))
        assertEquals("⏸ Paused", RadioShift.stateText(true, 1.0))
        assertEquals("⏸ Paused · −02:00 behind live", RadioShift.stateText(true, 120.0))
        assertEquals("−00:30 behind live", RadioShift.stateText(false, 30.0))
    }

    @Test
    fun titleOfTheMomentPlaying() {
        assertEquals("C - live", RadioShift.titleAt(songs, 10.0, 0.0, "C - live"))
        assertEquals("A - x", RadioShift.titleAt(songs, 10.0, 600.0, "C - live"))
        assertEquals("", RadioShift.titleAt(songs, 40.0, 600.0, "C - live"))
        assertEquals("C - live", RadioShift.titleAt(emptyList(), 10.0, 600.0, "C - live"))
    }

    @Test
    fun lyricsView() {
        val d = Lyrics(found = true, lines = listOf(
            kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(1.0), kotlinx.serialization.json.JsonPrimitive("one"))),
            kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(5.0), kotlinx.serialization.json.JsonPrimitive(""))),
            kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(9.0), kotlinx.serialization.json.JsonPrimitive("three"))),
        ), plain = "one\nthree", durationS = 100.0)
        val song = RadioSongAt(60.0, "B - y", true)
        assertEquals("Looking for the song…", LyricsLogic.shown(null, false, false, LyricsLogic.Load.LOADING, null, 0.0).note)
        assertEquals("Lyrics come with the next song", LyricsLogic.shown(null, true, false, LyricsLogic.Load.LOADING, null, 0.0).note)
        assertEquals("Looking up the lyrics of B - y…", LyricsLogic.shown(song, true, false, LyricsLogic.Load.LOADING, null, 61.0).note)
        assertEquals("No lyrics found for B - y", LyricsLogic.shown(song, true, false, LyricsLogic.Load.DONE, Lyrics(), 61.0).note)
        assertEquals("No lyrics found for B - y", LyricsLogic.shown(song, true, false, LyricsLogic.Load.ERROR, null, 61.0).note)
        assertEquals("♪ B - y — instrumental", LyricsLogic.shown(song, true, false, LyricsLogic.Load.DONE, d.copy(instrumental = true), 61.0).note)
        // 6 s into the song: line 1 (empty: ♪), between "one" and "three"
        val s = LyricsLogic.shown(song, true, false, LyricsLogic.Load.DONE, d, 66.0)
        assertEquals(listOf("", "one", "♪", "three", "", ""), s.lines)
        assertEquals(2, s.current)
        // before the first line: nothing highlighted
        assertEquals(-1, LyricsLogic.shown(song, true, false, LyricsLogic.Load.DONE, d, 60.5).current)
        // rewound to the song before (same data here): its own start counts
        val a = LyricsLogic.shown(RadioSongAt(0.0, "A - x", true), true, false, LyricsLogic.Load.DONE, d, 9.5)
        assertEquals("three", a.lines[a.current])
        // start not exact: the plain words scroll along the song; no start at all: from the top
        val p = LyricsLogic.shown(song.copy(exact = false), true, false, LyricsLogic.Load.DONE, d, 110.0)
        assertEquals("one\nthree", p.plain)
        assertEquals(0.5, p.frac, 1e-9)
        assertEquals(0.0, LyricsLogic.shown(song.copy(exact = false), false, true, LyricsLogic.Load.DONE, d, 110.0).frac, 0.0)
    }

    @Test
    fun lyricsIsAVisualizerMode() {
        assertEquals(listOf("SPECTRUM", "WAVE", "PLASMA", "LYRICS", "DIMMED"), VisMode.entries.map { it.name })
        assertEquals("Lyrics", VisMode.LYRICS.label)
    }
}
