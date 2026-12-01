package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.CastDeviceList
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.CastLogic
import uk.berrie.tv.data.CastNext
import uk.berrie.tv.data.CastRequest
import uk.berrie.tv.data.Clock
import uk.berrie.tv.data.Details
import uk.berrie.tv.data.DetailsLogic
import uk.berrie.tv.data.DownloadLogic
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.RadioHistory
import uk.berrie.tv.data.RadioSong
import uk.berrie.tv.data.ReminderLogic
import uk.berrie.tv.data.SearchLogic
import uk.berrie.tv.data.SearchResult
import uk.berrie.tv.data.ServerReminder
import uk.berrie.tv.data.ServerReminderList
import uk.berrie.tv.data.SongLogic
import uk.berrie.tv.data.SubtitleItem
import uk.berrie.tv.data.SubtitleList
import uk.berrie.tv.data.Subtitles
import uk.berrie.tv.data.json
import java.time.ZoneId

/** The contract of docs/MORE-FEATURES.md and the logic around it (shared with the desktop app). */
class MoreFeaturesTest {
    @Test
    fun `details parse and facts`() {
        val d = json.decodeFromString(Details.serializer(), """{"tmdb_id": 238, "kind": "movie", "title": "The Godfather", "year": "1972",
            "overview": "…", "rating": 8.7, "runtime_min": 175, "genres": ["Drama", "Crime"], "director": "Francis Ford Coppola",
            "cast": [{"name": "Marlon Brando", "character": "Don Vito Corleone", "photo": ""}],
            "trailer": {"youtube": "UaVTIH8mujA", "url": "https://www.youtube.com/watch?v=UaVTIH8mujA", "name": "Official Trailer"},
            "subtitles": true}""")
        assertEquals("1972 · 2 h 55 min · Drama, Crime · ★ 8.7", DetailsLogic.facts(d))
        assertEquals("https://www.youtube.com/watch?v=UaVTIH8mujA", DetailsLogic.trailerUrl(d))
        assertEquals("Marlon Brando", d.cast.single().name)
        val none = json.decodeFromString(Details.serializer(), """{"title": "X", "trailer": null}""")
        assertNull(DetailsLogic.trailerUrl(none))
        assertEquals("p.jpg", json.decodeFromString(Details.serializer(), """{"title": "X", "poster": "p.jpg"}""").poster)
        // with a key but no match: available, nothing to choose
        val nf = json.decodeFromString(SubtitleList.serializer(), """{"available": true, "reason": "NOT_FOUND", "items": []}""")
        assertTrue(nf.available && nf.items.isEmpty())
        assertEquals("https://www.youtube.com/watch?v=abc", DetailsLogic.trailerUrl(none.copy(trailer = uk.berrie.tv.data.Trailer(youtube = "abc"))))
        assertTrue(DetailsLogic.canAsk(Film(id = "p1", title = "x", kind = "provider", vod = 1)))
        assertFalse(DetailsLogic.canAsk(Film(id = "r1", title = "x", kind = "recordings")))
    }

    @Test
    fun `subtitles per language and the remembered one`() {
        val l = json.decodeFromString(SubtitleList.serializer(), """{"available": true, "items": [
            {"id": "3", "lang": "tr", "name": "Türkçe", "release": "a", "downloads": 10},
            {"id": "1", "lang": "en", "name": "English", "release": "a", "downloads": 50},
            {"id": "2", "lang": "en", "name": "English", "release": "b", "downloads": 90},
            {"id": "4", "lang": "nl", "name": "Nederlands", "release": "c", "downloads": 5}]}""")
        assertEquals(listOf("4", "2", "3"), Subtitles.perLanguage(l.items).map { it.id })
        assertEquals("2", Subtitles.auto(l.items, "en")?.id)
        assertNull(Subtitles.auto(l.items, "de"))
        assertNull(Subtitles.auto(l.items, Subtitles.OFF))
        val noKey = json.decodeFromString(SubtitleList.serializer(), """{"available": false, "reason": "NO_KEY", "items": []}""")
        assertFalse(noKey.available)
        assertEquals("NL", Subtitles.label("nl"))
    }

    @Test
    fun `search parses and marks`() {
        val r = json.decodeFromString(SearchResult.serializer(), """{"channels": [{"channel_id": 12, "name": "NL: ESPN 1"}],
            "programmes": [{"id": 7, "channel_id": 12, "start": 100, "end": 200, "title": "PSV", "recording": null, "reminder": false},
                           {"id": 8, "channel_id": 12, "start": 300, "end": 400, "title": "PSV 2", "recording": {"id": 5, "state": "planned"}, "reminder": true}],
            "films": [{"id": "p555", "vod": 555, "title": "T", "year": "1972", "poster": ""}, {"id": "abc", "vod": null, "title": "U"}],
            "series": [{"id": "s3f", "title": "S"}], "radio": [{"id": 4, "name": "Slow Türk", "logo": ""}]}""")
        assertFalse(r.empty)
        assertEquals("planned", r.programmes[1].recording?.state)
        assertTrue(SearchLogic.withReminder(r, 7, true).programmes[0].reminder)
        assertNull(r.films[1].vod)
        assertTrue(SearchResult().empty)
        assertFalse(SearchLogic.valid("a")); assertTrue(SearchLogic.valid("ps"))
    }

    @Test
    fun `reminders are due two minutes before`() {
        val l = json.decodeFromString(ServerReminderList.serializer(), """{"items": [
            {"program_id": 1, "channel_id": 12, "channel": "NL: ESPN 1", "title": "A", "start": 1000, "end": 2000},
            {"program_id": 2, "channel_id": 12, "channel": "NL: ESPN 1", "title": "B", "start": 5000, "end": 6000}]}""")
        assertEquals(listOf(1L), ReminderLogic.due(l.items, 890.0, emptySet()).map { it.programId })
        assertTrue(ReminderLogic.due(l.items, 890.0, setOf(1L)).isEmpty())
        assertTrue(ReminderLogic.due(l.items, 800.0, emptySet()).isEmpty())
        assertTrue(ReminderLogic.due(l.items, 1100.0, emptySet()).isEmpty())
        assertEquals("Starts in 2 min", ReminderLogic.startsText(l.items[0], 880.0))
        assertEquals("Starts now", ReminderLogic.startsText(l.items[0], 1000.0))
        assertEquals(880.0, ReminderLogic.alarmAt(l.items[0]), 0.0)
        assertEquals("""{"program_id":5}""", json.encodeToString(uk.berrie.tv.data.ReminderBody.serializer(), uk.berrie.tv.data.ReminderBody(5)))
    }

    @Test
    fun `cast items are the contract's shapes`() {
        fun enc(i: CastItem) = json.encodeToString(CastItem.serializer(), i)
        assertEquals("""{"kind":"live","channel_id":12}""", enc(CastLogic.live(12)))
        assertEquals("""{"kind":"provider","vod":555}""", enc(CastLogic.film(Film(id = "p555", title = "x", kind = "provider", vod = 555))!!))
        assertEquals("""{"kind":"episode","vod":556,"show_id":"s3f"}""", enc(CastLogic.film(Film(id = "p556", title = "x", kind = "provider", vod = 556), "s3f")!!))
        assertEquals("""{"kind":"film","film_id":"aaa"}""", enc(CastLogic.film(Film(id = "aaa", title = "x"))!!))
        assertNull(CastLogic.film(Film(id = "r", title = "x", kind = "recordings")))
        assertEquals("""{"kind":"recording","recording_id":45}""", enc(CastLogic.recording(45)))
        assertEquals("""{"kind":"radio","station_id":4}""", enc(CastLogic.radio(4)))
        assertEquals("""{"device_id":"d1","item":{"kind":"live","channel_id":1},"position_s":812.0}""",
            json.encodeToString(CastRequest.serializer(), CastRequest("d1", CastLogic.live(1), 812.0)))
        assertEquals("""{"device_id":"d1","item":{"kind":"radio","station_id":4},"from_device_id":"me"}""",
            json.encodeToString(CastRequest.serializer(), CastRequest("d1", CastLogic.radio(4), fromDeviceId = "me")))
        assertEquals("""{"device_id":"abc","name":"TV","kind":"androidtv","can_play":true,"playing":"NL: ESPN 1"}""",
            json.encodeToString(uk.berrie.tv.data.DeviceHello.serializer(), uk.berrie.tv.data.DeviceHello("abc", "TV", "androidtv", true, "NL: ESPN 1")))
        val n = json.decodeFromString(CastNext.serializer(), """{"item": {"kind": "radio", "station_id": 4}, "position_s": 0, "from": "Twan's phone"}""")
        assertEquals(4L, n.item?.stationId)
        assertNull(json.decodeFromString(CastNext.serializer(), """{"item": null, "position_s": 0, "from": ""}""").item)
        // the old /devices answer (account devices with a numeric id) gives no cast devices
        val old = json.decodeFromString(CastDeviceList.serializer(), """{"items": [{"id": 4, "name": "Xiaomi MIBOX4", "platform": "tv"}]}""")
        assertTrue(old.items.all { it.deviceId.isBlank() })
        assertEquals(20, CastLogic.newDeviceId().length)
    }

    @Test
    fun `song history lines and links`() {
        val h = json.decodeFromString(RadioHistory.serializer(), """{"items": [{"title": "Song", "artist": "Artist", "raw": "Artist - Song", "at": 1764612345},
            {"title": "", "artist": "", "raw": "Tarkan - Şımarık", "at": 1}]}""")
        assertEquals("Artist – Song", SongLogic.line(h.items[0]))
        assertEquals("Tarkan – Şımarık", SongLogic.line(h.items[1]))
        assertEquals("https://open.spotify.com/search/Artist%20Song", SongLogic.spotifyUrl(h.items[0]))
        assertEquals("https://www.youtube.com/results?search_query=Artist+Song", SongLogic.youtubeUrl(h.items[0]))
        assertEquals("Just a title", SongLogic.line(RadioSong(raw = "Just a title")))
    }

    @Test
    fun `downloads need the size plus 500 MB`() {
        val mb = 1024L * 1024
        assertTrue(DownloadLogic.enoughSpace(1500 * mb, 1000 * mb))
        assertFalse(DownloadLogic.enoughSpace(1499 * mb, 1000 * mb))
        assertFalse(DownloadLogic.enoughSpace(100 * mb, null))
        val a = DownloadLogic.PendingProgress("p1", 10.0, 100.0, false, 5.0)
        val b = DownloadLogic.PendingProgress("p1", 20.0, 100.0, false, 6.0)
        assertEquals(listOf(b), DownloadLogic.merge(listOf(a), b))
        assertEquals(listOf(b), DownloadLogic.merge(listOf(b), a))
    }

    @Test
    fun `clock is 24 h local time`() {
        val utc = ZoneId.of("UTC")
        assertEquals("20:05", Clock.text(1764619500_000L, utc))
        assertEquals(30_000L, Clock.msToNextMinute(1764619530_000L))
    }
}
