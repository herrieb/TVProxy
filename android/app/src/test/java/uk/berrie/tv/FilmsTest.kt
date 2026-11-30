package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmList
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.FilmTab
import uk.berrie.tv.data.Films
import uk.berrie.tv.data.json

/** GET /films (films.json, the shape of app/app_api.py app_films) and the logic of the Films screens. */
class FilmsTest {
    private fun list() = json.decodeFromString<FilmList>(javaClass.getResource("/api/films.json")!!.readText())

    @Test fun filmsDecode() {
        val l = list()
        assertTrue(l.available)
        assertEquals(5, l.items.size)
        val hf = l.items.first()
        assertEquals("a1b2c3d4e5f6", hf.id)
        assertEquals("mp4", hf.container)
        assertTrue(hf.ready && hf.nativeSeek && !hf.archive)
        assertEquals(listOf("home"), hf.sources.map { it.where })
        assertEquals(2013265920L, hf.sources.first().size)
        assertEquals(1830.5, hf.progress!!.positionS, 0.01)
        assertNull(hf.start)
        val upside = l.items[1]
        assertEquals("converting", upside.state)
        assertEquals(0.42, upside.convertProgress, 0.001)
        assertTrue(upside.dvd)
        assertFalse(upside.nativeSeek)                    // not converted yet: no container
        val archive = l.items.last()
        assertTrue(archive.archive)
        assertFalse(archive.nativeSeek)                   // TS: seeks like a recording
        assertEquals(1794000000.0, archive.start!!, 0.1)
    }

    @Test fun unavailableDecodes() {
        val l = json.decodeFromString<FilmList>("""{"available": false, "reason": "home server unreachable", "items": []}""")
        assertFalse(l.available)
        assertEquals("The home server cannot be reached (home server unreachable).", Films.unavailableText(l.reason))
        assertEquals("The home server cannot be reached.", Films.unavailableText(""))
    }

    @Test fun groupedByGroupInServerOrderPerTab() {
        val items = list().items
        val films = Films.grouped(items, FilmTab.FILMS)
        assertEquals(listOf("Films", "Series"), films.map { it.first })
        assertEquals(listOf("Hidden Figures (2016)", "The Upside (2019)", "Arrival (2016)"), films.first().second.map { it.title })
        val archive = Films.grouped(items, FilmTab.ARCHIVE)
        assertEquals(listOf("Archive"), archive.map { it.first })
        assertEquals(1, archive.single().second.size)
        // no group name: a heading all the same
        assertEquals("Films", Films.grouped(listOf(Film(id = "x", title = "X")), FilmTab.FILMS).single().first)
    }

    @Test fun archiveTabOnlyWhenThereAreArchivedRecordings() {
        val items = list().items
        assertTrue(Films.hasArchive(items))
        assertEquals(FilmTab.ARCHIVE, Films.tabFor(FilmTab.ARCHIVE, items))
        val onlyFilms = items.filter { !it.archive }
        assertFalse(Films.hasArchive(onlyFilms))
        assertEquals(FilmTab.FILMS, Films.tabFor(FilmTab.ARCHIVE, onlyFilms))
        assertEquals(FilmTab.FILMS, Films.tabFor(FilmTab.FILMS, items))
    }

    @Test fun badgesResumeAndWatched() {
        val (hf, upside, planet, arrival) = list().items
        assertNull(Films.stateLabel(hf))
        assertEquals("converting 42%", Films.stateLabel(upside))
        assertEquals("waiting to convert", Films.stateLabel(planet))
        assertEquals("“The Upside (2019)” is still being converted", Films.notReadyMessage(upside))
        assertEquals("“Planet Earth II” is waiting to be converted", Films.notReadyMessage(planet))
        assertEquals(1830.5, Films.resumeAt(hf)!!, 0.01)
        assertEquals(0.24f, Films.fraction(hf), 0.01f)
        assertFalse(Films.watched(hf))
        assertTrue(Films.watched(arrival))
        assertNull(Films.resumeAt(arrival))               // watched: start again from the beginning
        assertNull(Films.resumeAt(upside))
        assertNull(Films.resumeAt(hf.copy(progress = FilmProgress(positionS = 20.0))))   // the first 30 s do not count
    }

    @Test fun savedProgressShowsAtOnce() {
        val l = list()
        val updated = Films.withProgress(l, "abcdefabcdef", FilmProgress(600.0, 6960.0, 0, 1.0))
        assertEquals(600.0, Films.resumeAt(updated.items.first { it.id == "abcdefabcdef" })!!, 0.1)
        assertEquals(l.items.first(), updated.items.first())
    }
}
