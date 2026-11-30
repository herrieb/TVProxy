package uk.berrie.tv.desktop

import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmList
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Films section without a screen. */
class FilmsTest {
    private val sample = """
        {"available": true, "items": [
          {"id": "aaaaaaaaaaaa", "kind": "films", "title": "Hidden Figures (2016)", "group": "Films", "state": "ready", "container": "mp4",
           "duration_s": 7620, "sources": [{"where": "home", "url": "http://192.168.1.35:8090/T/files/films/hf.mp4", "auth": false, "size": 2000000000}],
           "progress": {"position_s": 720.5, "duration_s": 7620, "watched": 0, "updated_at": 1794000000}},
          {"id": "bbbbbbbbbbbb", "kind": "films", "title": "The Upside (2019)", "group": "Films", "state": "converting", "progress_convert": 0.42,
           "container": "", "duration_s": 7500, "sources": [], "progress": null},
          {"id": "dddddddddddd", "kind": "films", "title": "Kids film", "group": "Kids", "state": "queued", "sources": [], "progress": null, "extra": 1},
          {"id": "cccccccccccc", "kind": "recordings", "title": "Eredivisie SC Cambuur – PSV", "group": "Archive", "state": "ready", "container": "ts",
           "duration_s": 7200, "start": 1794000000, "sources": [{"where": "home", "url": "http://192.168.1.35:8090/T/files/archive/x-110.ts"}], "progress": null}
        ]}
    """.trimIndent()

    private fun film(id: String, group: String = "", kind: String = "films", progress: FilmProgress? = null) =
        Film(id = id, kind = kind, title = id, group = group, progress = progress)

    @Test
    fun `a films answer is read`() {
        val list = json.decodeFromString(FilmList.serializer(), sample)
        assertTrue(list.available)
        assertEquals(4, list.items.size)
        val hf = list.items[0]
        assertTrue(hf.ready); assertFalse(hf.archive); assertTrue(hf.nativeSeek)
        assertEquals("home", hf.sources.single().where)
        assertEquals(720.5, hf.progress?.positionS)
        val upside = list.items[1]
        assertFalse(upside.ready)
        assertEquals(0.42, upside.convertProgress)
        assertNull(upside.progress)
        val archive = list.items[3]
        assertTrue(archive.archive); assertFalse(archive.nativeSeek)
        assertEquals(1794000000.0, archive.start)

        val away = json.decodeFromString(FilmList.serializer(), """{"available": false, "reason": "home server unreachable", "items": []}""")
        assertFalse(away.available)
        assertEquals("home server unreachable", away.reason)
    }

    @Test
    fun `the archive tab only when asked for and there are archived recordings`() {
        val list = json.decodeFromString(FilmList.serializer(), sample).items
        assertEquals(Films.FILMS, Films.tab(list, Films.FILMS))
        assertEquals(Films.ARCHIVE, Films.tab(list, Films.ARCHIVE))
        val noArchive = list.filterNot { it.archive }
        assertEquals(Films.FILMS, Films.tab(noArchive, Films.ARCHIVE))
        assertEquals(listOf("cccccccccccc"), Films.shown(list, Films.ARCHIVE).map { it.id })
        assertEquals(listOf("aaaaaaaaaaaa", "bbbbbbbbbbbb", "dddddddddddd"), Films.shown(list, Films.FILMS).map { it.id })
    }

    @Test
    fun `grouped in the order the groups first appear`() {
        val g = Films.grouped(listOf(film("a", "Films"), film("b", "Kids"), film("c", "Films"), film("d", "")))
        assertEquals(listOf("Films", "Kids", ""), g.map { it.first })
        assertEquals(listOf("a", "c"), g[0].second.map { it.id })
        assertTrue(Films.grouped(emptyList()).isEmpty())
    }

    @Test
    fun `resume from a position past 30 s of a film not watched yet`() {
        assertNull(Films.resumeAt(film("a")))
        assertNull(Films.resumeAt(film("a", progress = FilmProgress(positionS = 20.0))))
        assertEquals(720.0, Films.resumeAt(film("a", progress = FilmProgress(positionS = 720.0))))
        assertNull(Films.resumeAt(film("a", progress = FilmProgress(positionS = 720.0, watched = 1))))
        assertTrue(Films.watched(film("a", progress = FilmProgress(positionS = 720.0, watched = 1))))
        assertFalse(Films.watched(film("a")))
    }

    @Test
    fun `badges for films that are not ready, and a saved position replaces the old one`() {
        val list = json.decodeFromString(FilmList.serializer(), sample).items
        assertNull(Films.convertBadge(list[0]))
        assertEquals("converting 42%", Films.convertBadge(list[1]))
        assertEquals("waiting to convert", Films.convertBadge(list[2]))
        val after = Films.withProgress(list, "bbbbbbbbbbbb", FilmProgress(100.0, 7500.0))
        assertEquals(100.0, Films.resumeAt(after[1]))
        assertEquals(720.5, Films.resumeAt(after[0]))
    }

    // --- posters (server: "posters" per home address, plus overview / year / rating) ---

    private val withPosters = """
        {"available": true, "items": [
          {"id": "a1b2c3d4e5f6", "kind": "films", "title": "Hidden Figures", "group": "Films", "state": "ready", "container": "mp4", "duration_s": 7620,
           "sources": [{"where": "home", "url": "http://192.168.1.35:8090/T/files/films/hf.mp4"},
                       {"where": "home", "url": "http://100.64.0.5:8090/T/files/films/hf.mp4"}],
           "posters": ["http://192.168.1.35:8090/T/posters/0123456789ab.jpg", "http://100.64.0.5:8090/T/posters/0123456789ab.jpg"],
           "overview": "Three mathematicians at NASA.", "year": "2016", "rating": 8.1, "progress": null},
          {"id": "bbbbbbbbbbbb", "kind": "films", "title": "No Poster Yet", "state": "queued", "sources": [], "posters": [], "overview": "", "year": "", "rating": null}
        ]}
    """.trimIndent()

    @Test
    fun `posters, overview, year and rating are read`() {
        val list = json.decodeFromString(FilmList.serializer(), withPosters)
        val hf = list.items[0]
        assertEquals(2, hf.posters.size)
        assertEquals("2016", hf.year)
        assertEquals(8.1, hf.rating)
        assertEquals("Three mathematicians at NASA.", hf.overview)
        assertEquals("2016 · 2 h 7 min · ★ 8.1", Films.infoLine(hf))
        assertEquals("2016 · 2 h 7 min · ★ 8.1 · Films", Films.infoLine(hf, group = true))
        val none = list.items[1]
        assertTrue(none.posters.isEmpty()); assertNull(none.rating); assertEquals("", Films.infoLine(none))
    }

    @Test
    fun `an answer without the poster fields still reads`() {
        val hf = json.decodeFromString(FilmList.serializer(), sample).items[0]
        assertTrue(hf.posters.isEmpty())
        assertEquals("", hf.overview); assertEquals("", hf.year); assertNull(hf.rating)
        assertNull(Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to true)))
    }

    @Test
    fun `the poster comes from a home address that answers`() {
        val hf = json.decodeFromString(FilmList.serializer(), withPosters).items[0]
        val lan = "http://192.168.1.35:8090/T/posters/0123456789ab.jpg"
        val tailscale = "http://100.64.0.5:8090/T/posters/0123456789ab.jpg"
        assertEquals("http://192.168.1.35:8090", Films.origin(lan))
        assertEquals(lan, Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to true, "http://100.64.0.5:8090" to true)))
        assertEquals(tailscale, Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to false, "http://100.64.0.5:8090" to true)))
        assertNull(Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to false, "http://100.64.0.5:8090" to false)))
        assertNull(Films.posterUrl(hf, emptyMap()))
        assertNull(Films.posterUrl(hf, mapOf("http://192.168.1.35:80" to true)))
        assertEquals(lan, Films.posterUrl(hf, emptyMap(), forceHome = true))
    }
}
