package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.FilmList
import uk.berrie.tv.data.FilmOrder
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

    // --- posters (server: "posters" per home address, plus overview / year / rating) ---

    private val withPosters = """
        {"available": true, "items": [
          {"id": "a1b2c3d4e5f6", "kind": "films", "title": "Hidden Figures", "group": "Films", "state": "ready", "container": "mp4", "duration_s": 7620,
           "sources": [{"where": "home", "url": "http://192.168.1.35:8090/TOKEN/files/films/hf.mp4"},
                       {"where": "home", "url": "http://100.64.0.5:8090/TOKEN/files/films/hf.mp4"}],
           "posters": ["http://192.168.1.35:8090/TOKEN/posters/0123456789ab.jpg", "http://100.64.0.5:8090/TOKEN/posters/0123456789ab.jpg"],
           "overview": "The story of a team of African-American women mathematicians.", "year": "2016", "rating": 8.1, "progress": null},
          {"id": "bbbbbbbbbbbb", "kind": "films", "title": "No Poster Yet", "state": "queued", "sources": [], "posters": [], "overview": "", "year": "", "rating": null}
        ]}
    """.trimIndent()

    @Test fun postersAndInfoDecode() {
        val l = json.decodeFromString<FilmList>(withPosters)
        val hf = l.items.first()
        assertEquals(2, hf.posters.size)
        assertEquals("2016", hf.year)
        assertEquals(8.1, hf.rating!!, 0.001)
        assertTrue(hf.overview.startsWith("The story"))
        assertEquals("2016 · 2 h 7 min · ★ 8.1", Films.infoLine(hf))
        assertEquals("2016 · 2 h 7 min · ★ 8.1 · Films", Films.infoLine(hf, group = true))
        val none = l.items.last()
        assertTrue(none.posters.isEmpty())
        assertNull(none.rating)
        assertEquals("", Films.infoLine(none))
    }

    @Test fun oldAnswerWithoutPostersDecodes() {
        val hf = list().items.first()                    // films.json predates the posters
        assertTrue(hf.posters.isEmpty())
        assertEquals("", hf.overview)
        assertEquals("", hf.year)
        assertNull(hf.rating)
        assertNull(Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to true)))
        assertEquals("2 h 7 min", Films.infoLine(hf))
    }

    @Test fun posterFromAReachableHomeAddress() {
        val hf = json.decodeFromString<FilmList>(withPosters).items.first()
        val lan = "http://192.168.1.35:8090/TOKEN/posters/0123456789ab.jpg"
        val tailscale = "http://100.64.0.5:8090/TOKEN/posters/0123456789ab.jpg"
        assertEquals("http://192.168.1.35:8090", Films.origin(lan))
        assertEquals(lan, Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to true, "http://100.64.0.5:8090" to true)))
        assertEquals(tailscale, Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to false, "http://100.64.0.5:8090" to true)))
        assertNull(Films.posterUrl(hf, mapOf("http://192.168.1.35:8090" to false, "http://100.64.0.5:8090" to false)))
        assertNull(Films.posterUrl(hf, emptyMap()))                       // not probed yet
        assertNull(Films.posterUrl(hf, mapOf("http://192.168.1.35:80" to true)))   // another port is another origin
        assertEquals(lan, Films.posterUrl(hf, emptyMap(), forceHome = true))     // "always home"
    }

    // --- provider films (kind "provider": the playlist's films, played through the server's /vod) ---

    private val withProvider = """
        {"available": false, "reason": "home server unreachable", "items": [
          {"id": "p101", "kind": "provider", "vod": 101, "title": "Zodiac", "year": "2007", "group": "Drama", "state": "ready",
           "container": "mkv", "duration_s": 0, "poster": "https://tv.example/api/app/v1/vod/101/poster", "sources": [], "posters": [],
           "progress": {"position_s": 600, "duration_s": 9480, "watched": 0, "updated_at": 1.0}},
          {"id": "p102", "kind": "provider", "vod": 102, "title": "Bir Başkadır", "year": "2020", "group": "Turkish", "state": "ready",
           "container": "mp4", "duration_s": 0, "poster": "", "sources": [], "posters": [], "progress": null},
          {"id": "p103", "kind": "provider", "vod": 103, "title": "Amélie", "year": "2001", "group": "Drama", "state": "ready",
           "container": "avi", "duration_s": 0, "poster": "", "sources": [], "posters": [], "progress": null},
          {"id": "p104", "kind": "provider", "vod": 104, "title": "Nijntje", "year": "", "group": "NL - Kids", "state": "ready",
           "container": "mp4", "duration_s": 0, "poster": "", "sources": [], "posters": [], "progress": null}
        ]}
    """.trimIndent()

    private fun provider() = json.decodeFromString<FilmList>(withProvider)

    @Test fun providerFilmsDecode() {
        val l = provider()
        assertFalse(l.available)                          // only about the home server
        val z = l.items.first()
        assertTrue(z.provider && !z.archive && z.ready && z.nativeSeek)
        assertEquals(101L, z.vod)
        assertEquals("Drama", z.group)
        assertTrue(l.items.all { it.nativeSeek })           // mkv, mp4, avi: the player seeks in the file
        assertEquals(600.0, Films.resumeAt(z)!!, 0.1)
        assertEquals(9480.0, Films.lengthS(z), 0.1)          // no duration_s: the one the progress knows
        assertEquals(0.0, Films.lengthS(l.items[1]), 0.1)
        assertEquals(600.0 / 9480, Films.fraction(z).toDouble(), 0.001)
    }

    @Test fun tabsAndTheDefault() {
        val home = list().items
        val prov = provider().items
        assertEquals(listOf(FilmTab.FILMS, FilmTab.ARCHIVE), Films.tabs(home))
        assertEquals(listOf(FilmTab.FILMS, FilmTab.PROVIDER), Films.tabs(prov))
        assertEquals(listOf(FilmTab.FILMS, FilmTab.PROVIDER, FilmTab.ARCHIVE), Films.tabs(home + prov))
        assertEquals(listOf(FilmTab.FILMS), Films.tabs(emptyList()))
        // Series after Provider, only when there are shows; a remembered Series tab without shows falls back
        assertEquals(listOf(FilmTab.FILMS, FilmTab.PROVIDER, FilmTab.SERIES, FilmTab.ARCHIVE), Films.tabs(home + prov, hasSeries = true))
        assertEquals(FilmTab.SERIES, Films.tabFor("SERIES", home, hasSeries = true))
        assertEquals(FilmTab.FILMS, Films.tabFor("SERIES", home, hasSeries = false))
        // no films at home: the provider's first; with films at home: Films
        assertEquals(FilmTab.PROVIDER, Films.defaultTab(prov))
        assertEquals(FilmTab.FILMS, Films.defaultTab(home + prov))
        assertEquals(FilmTab.FILMS, Films.defaultTab(emptyList()))
        assertEquals(FilmTab.PROVIDER, Films.tabFor(null as FilmTab?, prov))
        assertEquals(FilmTab.PROVIDER, Films.tabFor("", prov))                  // nothing remembered
        assertEquals(FilmTab.FILMS, Films.tabFor("FILMS", prov))               // chosen: stays, even when empty
        assertEquals(FilmTab.PROVIDER, Films.tabFor("ARCHIVE", prov))          // no archive: the default
        assertEquals(FilmTab.FILMS, Films.tabFor("PROVIDER", home))            // no provider films
        assertEquals(FilmTab.PROVIDER, Films.tabFor("PROVIDER", home + prov))
        assertEquals(FilmTab.FILMS, Films.tabFor("nonsense", home + prov))
        // each tab its own films
        assertEquals(4, Films.inTab(home + prov, FilmTab.PROVIDER).size)
        assertEquals(1, Films.inTab(home + prov, FilmTab.ARCHIVE).size)
        assertTrue(Films.inTab(home + prov, FilmTab.FILMS).none { it.provider || it.archive })
    }

    @Test fun genresInThePlaylistOrderWithCounts() {
        val prov = provider().items
        val g = Films.genres(prov)
        assertEquals(listOf("All (4)", "Drama (2)", "Turkish (1)", "NL - Kids (1)"), g.map { it.label })
        assertEquals(Films.ALL, g.first().key)
        assertEquals("Drama", Films.genreFor("Drama", g))
        assertEquals(Films.ALL, Films.genreFor("Western", g))     // gone from the playlist: All
        assertEquals(Films.ALL, Films.genreFor("", g))
        assertEquals(listOf("p101", "p103"), Films.inGenre(prov, "Drama").map { it.id })
        assertEquals(prov, Films.inGenre(prov, Films.ALL))
        assertEquals(listOf("All (1)", "Other (1)"), Films.genres(listOf(prov[0].copy(group = ""))).map { it.label })
        assertEquals(listOf("All (0)"), Films.genres(emptyList()).map { it.label })
    }

    @Test fun providerAToZAndSearch() {
        val prov = provider().items
        val sections = FilmOrder.aToZ(prov)
        assertEquals(listOf("A", "B", "N", "Z"), sections.map { it.title })     // "Amélie" under A
        assertEquals(listOf("p102"), FilmOrder.aToZ(prov, "baska").flatMap { s -> s.items.map { it.id } })   // accents and ş ignored
        assertEquals(listOf("p101"), FilmOrder.aToZ(prov, "2007").flatMap { s -> s.items.map { it.id } })
    }

    @Test fun providerPosterAndSource() {
        val z = provider().items.first()
        assertEquals("https://tv.example/api/app/v1/vod/101/poster", Films.posterUrl(z, emptyMap()))   // public, no probe needed
        assertNull(Films.posterUrl(provider().items[1], emptyMap()))
        val api = Api("https://tv.example", "TOKEN", java.io.File("build/tmp"))
        val src = Films.vodSource(z, api)
        assertEquals(listOf("https://tv.example/api/app/v1/vod/101"), src.map { it.url })
        assertEquals("server", src.single().where)
        assertTrue(api.ownsUrl(src.single().url))                 // so the player sends the token with it
        assertTrue(Films.vodSource(z, null).isEmpty())             // not signed in
        assertTrue(Films.vodSource(list().items.first(), api).isEmpty())   // a home film has no /vod
    }
}
