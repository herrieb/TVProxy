package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.CastDevice
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.EarsOnly
import uk.berrie.tv.data.EqualVolume
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.SearchChannel
import uk.berrie.tv.data.SearchFilm
import uk.berrie.tv.data.SearchProgramme
import uk.berrie.tv.data.SearchResult
import uk.berrie.tv.data.SearchShow
import uk.berrie.tv.data.SearchStation
import uk.berrie.tv.data.SeriesEpisode
import uk.berrie.tv.data.SeriesSeason
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.SubtitleItem
import uk.berrie.tv.data.SubtitlePrefs
import uk.berrie.tv.data.SubtitleStyle
import uk.berrie.tv.data.Subtitles
import uk.berrie.tv.data.Voice
import uk.berrie.tv.data.json

/** Round 3 of docs/MORE-FEATURES.md: ears only, equal volume, subtitle settings, voice (shared with the desktop app). */
class Round3Test {
    // --- §11 voice: parsing ---

    @Test
    fun `dutch commands and the tv`() {
        assertEquals(Voice.Ask("NPO 1", Voice.Target.TV), Voice.parse("Zet NPO 1 aan op de tv"))
        assertEquals(Voice.Ask("Studio Sport", Voice.Target.ANY), Voice.parse("ik wil Studio Sport kijken"))
        assertEquals(Voice.Ask("Studio Sport", Voice.Target.ANY), Voice.parse("Ik wil naar Studio Sport kijken."))
        assertEquals(Voice.Ask("ESPN 1", Voice.Target.HERE), Voice.parse("speel ESPN 1 hier"))
        assertEquals(Voice.Ask("NPO 1", Voice.Target.ANY), Voice.parse("zet de tv op NPO 1"))
    }

    @Test
    fun `english and turkish commands`() {
        assertEquals(Voice.Ask("BBC One", Voice.Target.TV), Voice.parse("put on BBC One on the TV"))
        assertEquals(Voice.Ask("the Godfather", Voice.Target.ANY), Voice.parse("Play the Godfather"))
        assertEquals(Voice.Ask("Slow Türk", Voice.Target.HERE), Voice.parse("play Slow Türk here"))
        assertEquals(Voice.Ask("TRT 1", Voice.Target.TV), Voice.parse("televizyonda TRT 1 aç"))
        assertEquals(Voice.Ask("Kurtlar Vadisi", Voice.Target.HERE), Voice.parse("Kurtlar Vadisi izle burada"))
        assertEquals(Voice.Ask("beIN Sports", Voice.Target.ANY), Voice.parse("beIN Sports koy"))
    }

    @Test
    fun `words inside a title stay`() {
        assertEquals("Op1", Voice.parse("zet Op1 aan").query)
        assertEquals("Boer zoekt vrouw", Voice.parse("Boer zoekt vrouw").query)
        assertEquals("play", Voice.parse("play").query)                // never cleaned to nothing
        assertEquals("", Voice.parse("  ").query)
    }

    // --- §11 voice: the best hit ---

    private val now = 1_000_000.0
    private fun prog(id: Long, ch: Long, title: String, start: Double, end: Double) =
        SearchProgramme(id, ch, start, end, title, channel = "Ch $ch")

    @Test
    fun `a programme on now wins over channels and films`() {
        val r = SearchResult(
            channels = listOf(SearchChannel(1, "NL: Studio Sport")),
            programmes = listOf(prog(9, 5, "Studio Sport", now + 3600, now + 7200), prog(10, 3, "Studio Sport", now - 60, now + 600)),
            films = listOf(SearchFilm("p1", 1, "Studio Sport: the film")),
        )
        assertEquals(Voice.Choice.One(Voice.Hit.Programme(r.programmes[1])), Voice.choose(r, "Studio Sport", now))
        assertEquals(CastItem("live", channelId = 3), Voice.item(Voice.Hit.Programme(r.programmes[1])))
    }

    @Test
    fun `channels without prefix and quality, exact name first`() {
        val r = SearchResult(channels = listOf(
            SearchChannel(1, "NL: ESPN 1 FHD"), SearchChannel(2, "NL: ESPN 1 HD"), SearchChannel(3, "NL: ESPN 2 FHD"), SearchChannel(4, "NL: ESPN 3")))
        assertEquals(Voice.Choice.One(Voice.Hit.Channel(r.channels[0])), Voice.choose(r, "ESPN 1", now))
        val pick = Voice.choose(r, "ESPN", now) as Voice.Choice.Pick
        assertEquals(listOf(1L, 3L, 4L), pick.hits.map { (it as Voice.Hit.Channel).c.channelId })
        assertEquals("espn 1", Voice.core("NL: ESPN 1 FHD"))
        assertEquals("npo 1", Voice.core("NPO 1 HD"))
    }

    @Test
    fun `films then series then radio`() {
        assertEquals(Voice.Choice.None, Voice.choose(SearchResult(), "x", now))
        val films = SearchResult(films = listOf(SearchFilm("p5", 5, "The Godfather", "1972"), SearchFilm("p6", 6, "The Godfather Part II", "1974")),
            series = listOf(SearchShow("s1", "The Godfather Saga")))
        assertEquals(Voice.Choice.One(Voice.Hit.Film(films.films[0])), Voice.choose(films, "the godfather", now))
        assertEquals(CastItem("provider", vod = 5), Voice.item(Voice.Hit.Film(films.films[0])))
        assertEquals(CastItem("film", filmId = "abc"), Voice.item(Voice.Hit.Film(SearchFilm("abc", null, "Home film"))))
        val shows = SearchResult(series = listOf(SearchShow("s1", "The Simpsons")), radio = listOf(SearchStation(4, "Simpsons FM")))
        assertTrue(Voice.choose(shows, "simpsons", now) is Voice.Choice.One)
        val radio = SearchResult(radio = listOf(SearchStation(4, "Slow Türk")))
        assertEquals(CastItem("radio", stationId = 4), Voice.item((Voice.choose(radio, "slow turk", now) as Voice.Choice.One).hit))
    }

    @Test
    fun `a series plays the first episode not watched`() {
        val watched = FilmProgress(watched = 1)
        val show = SeriesShow(id = "s1", title = "X", seasons = listOf(SeriesSeason(1, listOf(
            SeriesEpisode("p1", vod = 1, season = 1, episode = 1, progress = watched),
            SeriesEpisode("p2", vod = 2, season = 1, episode = 2)))))
        assertEquals("p2", Voice.upNext(show)?.id)
        assertEquals(CastItem("episode", vod = 2, showId = "s1"), Voice.item(Voice.Hit.Show(SearchShow("s1", "X")), Voice.upNext(show)))
        assertNull(Voice.item(Voice.Hit.Show(SearchShow("s1", "X")), null))
    }

    @Test
    fun `where to play`() {
        val tv = CastDevice("tv1", "Living room TV", "webos")
        val box = CastDevice("tv2", "Mi Box", "androidtv")
        val pc = CastDevice("pc", "PC", "desktop")
        assertEquals(Voice.Where.Here, Voice.where(Voice.Target.HERE, listOf(tv), "tv1"))
        assertEquals(Voice.Where.Device(pc), Voice.where(Voice.Target.ANY, listOf(tv, pc), "pc"))
        assertEquals(Voice.Where.Device(tv), Voice.where(Voice.Target.ANY, listOf(tv, pc), null))
        assertEquals(Voice.Where.Ask(listOf(tv, box, pc)), Voice.where(Voice.Target.ANY, listOf(tv, box, pc), "gone"))
        assertEquals(Voice.Where.Here, Voice.where(Voice.Target.ANY, emptyList(), null))
        // "on the TV": the PC cast to last does not count
        assertEquals(Voice.Where.Device(tv), Voice.where(Voice.Target.TV, listOf(tv, pc), "pc"))
        assertEquals(Voice.Where.Device(box), Voice.where(Voice.Target.TV, listOf(tv, box), "tv2"))
        assertEquals(Voice.Where.Ask(listOf(tv, box)), Voice.where(Voice.Target.TV, listOf(tv, box, pc), null))
        assertEquals(Voice.Where.Ask(emptyList()), Voice.where(Voice.Target.TV, listOf(pc), null))
    }

    // --- §10 subtitle settings ---

    private val subs = listOf(SubtitleItem("1", "en", downloads = 10), SubtitleItem("2", "tr", downloads = 5), SubtitleItem("3", "nl", downloads = 1))

    @Test
    fun `the language order and off by default`() {
        val on = SubtitlePrefs(order = listOf("en", "nl", "tr"), offByDefault = false)
        assertEquals("1", Subtitles.choose(subs, null, on)?.id)
        assertEquals("3", Subtitles.choose(subs, null, on.copy(order = listOf("nl", "en", "tr")))?.id)
        assertEquals("2", Subtitles.choose(subs.filter { it.lang == "tr" }, null, on)?.id)
        assertNull(Subtitles.choose(subs, null, SubtitlePrefs()))                  // off by default (the default)
        // the choice made in the player wins while the film has that language
        assertSub("2", Subtitles.choose(subs, "tr", SubtitlePrefs()))
        assertNull(Subtitles.choose(subs, Subtitles.OFF, on))
        assertEquals("1", Subtitles.choose(subs.filter { it.lang != "tr" }, "tr", on)?.id)
        assertEquals(listOf("en", "nl", "tr"), Subtitles.perLanguage(subs, on.order).map { it.lang })
    }

    private fun assertSub(id: String, item: SubtitleItem?) = assertEquals(id, item?.id)

    @Test
    fun `the order is repaired and moved`() {
        assertEquals(listOf("tr", "nl", "en"), SubtitleStyle.order(listOf("TR", "xx", "tr")))
        assertEquals(listOf("en", "nl", "tr"), SubtitleStyle.moveUp(listOf("nl", "en", "tr"), "en"))
        assertEquals(listOf("nl", "en", "tr"), SubtitleStyle.moveUp(listOf("nl", "en", "tr"), "nl"))
        val p = json.decodeFromString(SubtitlePrefs.serializer(), """{"size": "large"}""")
        assertEquals(listOf("nl", "en", "tr"), p.order)
        assertTrue(p.offByDefault)
    }

    @Test
    fun `how subtitles look`() {
        val normal = SubtitlePrefs()
        assertEquals(0.0533f, SubtitleStyle.fraction(normal), 1e-6f)
        assertEquals(0.0533f * 1.6f, SubtitleStyle.fraction(normal.copy(size = "xlarge")), 1e-6f)
        assertTrue(SubtitleStyle.bottomPadding(normal.copy(position = "higher")) > SubtitleStyle.bottomPadding(normal))
        assertFalse(SubtitleStyle.shadow(normal))
        assertEquals(0xFFFFE14DL, SubtitleStyle.foreground(normal.copy(style = "yellow")))
        assertEquals(0L, SubtitleStyle.background(normal.copy(style = "shadow")))
        val mpv = SubtitleStyle.mpv(normal.copy(size = "large", style = "yellow", position = "higher")).toMap()
        assertEquals(72, mpv["sub-font-size"])
        assertEquals("#FFFFE14D", mpv["sub-color"])
        assertEquals(88, mpv["sub-pos"])
        assertEquals("#B3000000", SubtitleStyle.mpv(normal).toMap()["sub-back-color"])
        assertEquals(100, SubtitleStyle.mpv(normal).toMap()["sub-pos"])
    }

    // --- §9 equal volume, §8 ears only ---

    @Test
    fun `equal volume modes`() {
        assertNull(EqualVolume.params("off"))
        assertNull(EqualVolume.params(null))
        assertEquals("off", EqualVolume.of("loud"))
        val even = EqualVolume.params("even")!!
        assertEquals(-24f, even.thresholdDb); assertEquals(4f, even.ratio); assertTrue(even.makeupDb > 0); assertFalse(even.limiter)
        val night = EqualVolume.params("NIGHT")!!
        assertEquals(-36f, night.thresholdDb); assertEquals(12f, night.ratio)
        assertTrue(night.makeupDb > even.makeupDb); assertTrue(night.limiter); assertTrue(night.limiterThresholdDb < 0)
        assertEquals("Night", EqualVolume.label("night"))
    }

    @Test
    fun `ears only says what it saves`() {
        assertTrue(EarsOnly.note(live = true, fallback = false).contains("0.1 GB/hour"))
        assertFalse(EarsOnly.note(live = true, fallback = true).contains("0.1 GB"))
        assertFalse(EarsOnly.note(live = false, fallback = false).contains("0.1 GB"))
    }

    // --- §12 Google Cast ---

    @Test
    fun `google cast request and answer`() {
        val film = CastItem("provider", vod = 5)
        assertEquals("""{"item":{"kind":"provider","vod":5},"position_s":812.0}""",
            json.encodeToString(uk.berrie.tv.data.GoogleCastRequest.serializer(), uk.berrie.tv.data.GoogleCastLogic.request(film, 812.0)))
        assertEquals(0.0, uk.berrie.tv.data.GoogleCastLogic.request(CastItem("live", channelId = 12), 50.0).positionS, 0.0)
        val hls = json.decodeFromString(uk.berrie.tv.data.GoogleCastAnswer.serializer(), """{"url": "https://tv.berrie.uk/api/app/v1/cg/sig/s1/index.m3u8",
            "content_type": "application/x-mpegURL", "stream_type": "LIVE", "title": "NL: NPO 1", "subtitle": "Journaal", "image": "https://x/logo.png"}""")
        assertTrue(uk.berrie.tv.data.GoogleCastLogic.live(hls)); assertTrue(uk.berrie.tv.data.GoogleCastLogic.hls(hls))
        assertFalse(uk.berrie.tv.data.GoogleCastLogic.audio(hls))
        assertEquals(0.0, uk.berrie.tv.data.GoogleCastLogic.startAt(hls, 100.0), 0.0)
        val mp4 = uk.berrie.tv.data.GoogleCastAnswer("https://x/f.mp4", "video/mp4", "BUFFERED")
        assertEquals(100.0, uk.berrie.tv.data.GoogleCastLogic.startAt(mp4, 100.0), 0.0)
        val mp3 = json.decodeFromString(uk.berrie.tv.data.GoogleCastAnswer.serializer(), """{"url": "https://x/s.mp3", "content_type": "audio/mpeg", "stream_type": "LIVE"}""")
        assertTrue(uk.berrie.tv.data.GoogleCastLogic.audio(mp3)); assertFalse(uk.berrie.tv.data.GoogleCastLogic.hls(mp3))
        assertEquals("This film is HEVC; a Nest Hub cannot play it",
            uk.berrie.tv.data.GoogleCastLogic.error("NOT_CASTABLE", "This film is HEVC; a Nest Hub cannot play it"))
        assertTrue(uk.berrie.tv.data.GoogleCastLogic.error("NETWORK", "timeout").contains("timeout"))
        assertEquals("CC1AD845", uk.berrie.tv.data.GoogleCastLogic.RECEIVER)
    }
}
