package uk.berrie.tv.desktop

import uk.berrie.tv.data.Competition
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Leagues
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.TonightFilm
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The desktop side of Today, Series and the Adult section (DesktopLogic.kt, Films.withSeries). */
class TodaySeriesTest {
    private val dir: File = Files.createTempDirectory("tvproxy-today").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    @Test
    fun `a programme of Today is marked at once, only that one`() {
        val t = Today(
            matches = listOf(Match(title = "Ajax – PSV", programId = 1), Match(title = "AZ – Twente", programId = 2)),
            films = listOf(TonightFilm(title = "Meg 2", programId = 3)),
        )
        val planned = ItemRecording(9, "planned")
        val a = TodayEdit.mark(t, 2, planned)
        assertNull(a.matches[0].recording)
        assertEquals(planned, a.matches[1].recording)
        assertNull(a.films[0].recording)
        val b = TodayEdit.mark(TodayEdit.mark(t, 3, planned), 3, null)
        assertNull(b.films[0].recording)
        assertEquals(t.matches, TodayEdit.mark(t, 77, planned).matches)
    }

    @Test
    fun `the competitions of the matches and the national team highlights`() {
        val t = Today(
            matches = listOf(Match(competition = "Süper Lig", competitionId = "super lig", home = "Fenerbahçe",
                away = "Erzurumspor", homeGoals = 2, awayGoals = 1)),
            nationalHighlights = listOf(Match(competition = "National teams", home = "Nederland", away = "Slovenië")),
            leagues = Leagues(listOf("super lig"), listOf(Competition("super lig", "Süper Lig"))),
        )
        assertEquals("2 - 1", t.matches[0].score)
        assertEquals("super lig", t.matches[0].competitionId)
        assertEquals(1, t.nationalHighlights.size)
        assertEquals("Nederland – Slovenië", t.nationalHighlights[0].teams)
        assertEquals(listOf("super lig"), t.leagues.selected)
        assertEquals("Süper Lig", t.leagues.all[0].name)
    }

    @Test
    fun `media headers become mpv header fields, a comma is left out`() {
        assertEquals(listOf("Authorization: Bearer abc", "X-Adult-Key: k1"),
            MpvHeaders.fields(linkedMapOf("Authorization" to "Bearer abc", "X-Adult-Key" to "k1")))
        assertEquals(listOf("A: 1"), MpvHeaders.fields(linkedMapOf("A" to "1", "B" to "x,y")))
        assertEquals(emptyList(), MpvHeaders.fields(emptyMap()))
    }

    @Test
    fun `Today first, Adult only when available, Settings last`() {
        assertEquals(listOf("today", "search", "live", "guide", "recordings", "films", "radio", "ask", "picks", "sport", "settings"), Nav.sections(false))
        assertEquals(listOf("today", "search", "live", "guide", "recordings", "films", "radio", "ask", "picks", "sport", "adult", "settings"), Nav.sections(true))
        assertEquals(Nav.ADULT, Nav.shown(Nav.ADULT, true))
        assertEquals(Nav.TODAY, Nav.shown(Nav.ADULT, false))
        assertEquals(Nav.FILMS, Nav.shown(Nav.FILMS, false))
    }

    @Test
    fun `the PIN pad sends four digits, backspace and enter work`() {
        var s = PinPad.press("", "1")
        assertEquals(PinPad.Step("1", null), s)
        s = PinPad.press(s.pin, "x")                     // not a digit
        assertEquals("1", s.pin)
        s = PinPad.press(s.pin, PinPad.OK)               // too short
        assertEquals(PinPad.Step("1", null), s)
        s = PinPad.press(PinPad.press(s.pin, "2").pin, PinPad.BACK)
        assertEquals("1", s.pin)
        s = PinPad.press(PinPad.press(PinPad.press(s.pin, "2").pin, "3").pin, "4")
        assertEquals(PinPad.Step("", "1234"), s)         // the fourth digit sends it
        assertEquals(PinPad.Step("", null), PinPad.press("", PinPad.BACK))
        assertEquals("●  ●  ○  ○", PinPad.dots("12"))
        assertEquals(listOf("Current PIN", "New PIN", "New PIN again"), (0..2).map { PinPad.changeTitle(it) })
    }

    @Test
    fun `Series comes after Provider and stays chosen while there are series`() {
        val home = Film(id = "f1", title = "Home")
        val prov = Film(id = "p1", kind = "provider", title = "Prov", vod = 1)
        val tabs = Films.tabs(listOf(home, prov))
        assertEquals(listOf(Films.FILMS, Films.PROVIDER, Films.SERIES), Films.withSeries(tabs, true))
        assertEquals(tabs, Films.withSeries(tabs, false))
        assertEquals(listOf(Films.FILMS, Films.SERIES), Films.withSeries(listOf(Films.FILMS), true))
        assertEquals(listOf(Films.FILMS, Films.PROVIDER, Films.SERIES, Films.ARCHIVE),
            Films.withSeries(listOf(Films.FILMS, Films.PROVIDER, Films.ARCHIVE), true))
        assertEquals(Films.SERIES, Films.tabWithSeries(listOf(home, prov), Films.SERIES, true, hasSeries = true))
        assertEquals(Films.FILMS, Films.tabWithSeries(listOf(home, prov), Films.SERIES, true, hasSeries = false))
        assertEquals("Series", Films.label(Films.SERIES))
    }

    @Test
    fun `a continue card shows its progress bar past 30 s`() {
        val c = ContinueItem(kind = "episode", id = "p1", title = "Show", positionS = 600.0, durationS = 1200.0)
        val f = Posters.film(c)
        assertEquals("c-episode-p1", f.id)
        assertEquals(600.0, Films.resumeAt(f))
        assertNull(Films.resumeAt(Posters.film(c.copy(positionS = 10.0))))
    }

    @Test
    fun `the season per show and the last radio station are kept`() {
        val store = Store(dir)
        store.update { it.copy(seriesSeasons = mapOf("s1" to 3), lastRadio = 42) }
        val again = Store(dir).settings
        assertEquals(3, again.seriesSeasons["s1"])
        assertEquals(42L, again.lastRadio)
    }
}
