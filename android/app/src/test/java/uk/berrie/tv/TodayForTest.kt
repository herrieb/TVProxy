package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.HourWatch
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.MatchChannel
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.NewEpisodeRef
import uk.berrie.tv.data.NewEpisodes
import uk.berrie.tv.data.NewRecording
import uk.berrie.tv.data.RecentItem
import uk.berrie.tv.data.SeriesList
import uk.berrie.tv.data.Suggestion
import uk.berrie.tv.data.Tip
import uk.berrie.tv.data.TipRef
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.TodayFor
import uk.berrie.tv.data.TonightFilm
import uk.berrie.tv.data.json
import java.time.ZoneId
import java.time.ZonedDateTime

/** Today for the one watching (webOS logic.js greeting/addRecent/addHourWatch/usualNow; webos/test/today.test.js, round3.test.js). */
class TodayForTest {
    private val ams = ZoneId.of("Europe/Amsterdam")
    private fun at(day: Int, hour: Int, min: Int = 0) = ZonedDateTime.of(2026, 12, day, hour, min, 0, 0, ams).toEpochSecond().toDouble()

    @Test fun greetingByHour() {
        assertEquals("Good night", TodayFor.greeting(0))
        assertEquals("Good night", TodayFor.greeting(4))
        assertEquals("Good morning", TodayFor.greeting(5))
        assertEquals("Good morning", TodayFor.greeting(11))
        assertEquals("Good afternoon", TodayFor.greeting(12))
        assertEquals("Good afternoon", TodayFor.greeting(17))
        assertEquals("Good evening", TodayFor.greeting(18))
        assertEquals("Good evening", TodayFor.greeting(23))
        assertEquals("Good evening, Tuğçe", TodayFor.hello("Tuğçe", 20))
        assertEquals("Today", TodayFor.hello("", 20))
    }

    @Test fun addRecentNewestFirstOnceAtMost12() {
        var list = emptyList<RecentItem>()
        list = TodayFor.addRecent(list, "live", "npo1", 1.0)
        list = TodayFor.addRecent(list, "radio", "7", 2.0)
        list = TodayFor.addRecent(list, "live", "npo1", 3.0)
        assertEquals(listOf("live:npo1", "radio:7"), list.map { "${it.kind}:${it.id}" })
        assertEquals(3.0, list[0].at, 0.0)
        // a channel and a station with the same id are different
        list = TodayFor.addRecent(list, "radio", "npo1", 4.0)
        assertEquals(3, list.size)
        for (i in 0 until 20) list = TodayFor.addRecent(list, "live", "c$i", 10.0 + i)
        assertEquals(TodayFor.RECENT_MAX, list.size)
        assertEquals("c19", list[0].id)
        // the stored form is the webOS one: [{kind, id, at}]
        val text = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(RecentItem.serializer()), list.take(1))
        assertTrue(text, text.contains("\"kind\":\"live\"") && text.contains("\"id\":\"c19\""))
    }

    @Test fun lastWatchedOnlyWhatIsStillThereAtMost10() {
        val list = (0 until 12).map { RecentItem("live", "c$it", it.toDouble()) }
        val shown = TodayFor.lastWatched(list) { r -> r.id.takeIf { it != "c1" } }
        assertEquals(10, shown.size)
        assertEquals("c0", shown[0])
        assertTrue("c1" !in shown)
    }

    @Test fun hourWatchAndUsualNow() {
        var h = emptyMap<String, HourWatch>()
        // 25 minutes of NPO 1 at 20:xx, 10 minutes of RTL 4 at 20:xx, 30 minutes of SBS 6 at 08:xx
        repeat(50) { h = TodayFor.addHourWatch(h, "npo1", 30.0, at(1, 20, 5) + it * 30, ams) }
        repeat(20) { h = TodayFor.addHourWatch(h, "rtl4", 30.0, at(1, 20, 5) + it * 30, ams) }
        repeat(60) { h = TodayFor.addHourWatch(h, "sbs6", 30.0, at(1, 8, 0) + it * 30, ams) }
        assertEquals(24, h["npo1"]!!.h.size)
        assertEquals(1500.0, h["npo1"]!!.h[20], 1.0)
        // the next day at 20:30: NPO 1 (25 min, a day of decay) yes, RTL 4 (10 min) no, SBS 6 (morning) no
        assertEquals(listOf("npo1"), TodayFor.usualNow(h, at(2, 20, 30), 8, ams))
        // the hour before and after count half: 21:10 -> 750 s for NPO 1, under the 20 minutes
        assertEquals(emptyList<String>(), TodayFor.usualNow(h, at(2, 21, 10), 8, ams))
        repeat(40) { h = TodayFor.addHourWatch(h, "rtl4", 30.0, at(2, 21, 0) + it * 30, ams) }
        // at 21:xx RTL 4 has 20 min + half of 10 min; NPO 1 half of 25 min
        assertEquals(listOf("rtl4"), TodayFor.usualNow(h, at(2, 21, 40), 8, ams))
        // three weeks later half is forgotten: NPO 1 at 20:xx 1500 s -> 750 s
        assertEquals(emptyList<String>(), TodayFor.usualNow(h, at(1, 20, 0) + 21 * 86400 + 600, 8, ams))
        // best first, at most max
        var b = emptyMap<String, HourWatch>()
        b = TodayFor.addHourWatch(b, "a", 1300.0, at(3, 19), ams)
        b = TodayFor.addHourWatch(b, "b", 3000.0, at(3, 19), ams)
        b = TodayFor.addHourWatch(b, "c", 2000.0, at(3, 19), ams)
        assertEquals(listOf("b", "c", "a"), TodayFor.usualNow(b, at(3, 19, 30), 8, ams))
        assertEquals(listOf("b", "c"), TodayFor.usualNow(b, at(3, 19, 30), 2, ams))
    }

    @Test fun notOverHidesWhatEnded() {
        val now = 1000.0
        val t = Today(
            matches = listOf(Match(title = "over", start = 100.0, end = 900.0), Match(title = "live", start = 500.0, end = 2000.0), Match(title = "no end")),
            films = listOf(TonightFilm(title = "over", end = 1000.0), TonightFilm(title = "later", start = 3000.0, end = 9000.0)),
            tip = Tip(kind = "match", title = "over", ref = TipRef(match = 0)),
        )
        assertEquals(listOf("live", "no end"), TodayFor.matches(t, now).map { it.title })
        assertEquals(listOf("later"), TodayFor.films(t, now).map { it.title })
        assertNull(TodayFor.tip(t, now))
        assertNotNull(TodayFor.tip(t.copy(tip = Tip(kind = "film", ref = TipRef(film = 1))), now))
        assertNotNull(TodayFor.tip(t.copy(tip = Tip(kind = "highlight", ref = TipRef(highlight = true))), now))
    }

    @Test fun recordingLine() {
        val now = at(2, 21)
        assertEquals("Today 20:25–22:17 · NL: SBS 9 HD", TodayFor.recordingLine(NewRecording(1, "x", at(2, 20, 25), at(2, 22, 17), "NL: SBS 9 HD"), now, ams))
        assertEquals("Yesterday 20:25–22:17", TodayFor.recordingLine(NewRecording(1, "x", at(1, 20, 25), at(1, 22, 17)), now, ams))
        assertEquals("Recorded today until 22:17", TodayFor.recordingLine(NewRecording(1, "x", end = at(2, 22, 17)), now, ams))
    }

    @Test fun todayParsesTheNewFields() {
        val t = json.decodeFromString<Today>("""{"date": "2026-12-02", "matches": [], "films": [],
            "new_recordings": [{"id": 5, "title": "Journaal", "start": 1764700000, "end": 1764701800, "channel": "NL: NPO 1"}],
            "new_episodes": [{"show_id": "s0123456789ab", "title": "Slow Horses", "count": 2, "poster": "/img/x",
                              "episode": {"id": "p77", "vod": 77, "season": 4, "episode": 2, "title": "Hello"}}],
            "suggestions": [{"because": "Dune", "items": [{"type": "film", "id": "p5", "vod": 5, "title": "Arrival", "year": "2016", "poster": "", "rating": 7.9, "overview": ""},
                                                       {"type": "series", "id": "s0123456789ac", "title": "Severance", "year": "2022", "poster": "", "rating": null, "overview": ""}]}]}""")
        assertEquals("NL: NPO 1", t.newRecordings[0].channel)
        assertEquals("p77", t.newEpisodes[0].episode.id)
        assertEquals("S04 E02 · Hello", TodayFor.newEpisodeLine(t.newEpisodes[0]))
        assertEquals("2 new", TodayFor.newBadge(t.newEpisodes[0]))
        assertEquals("Dune", t.suggestions[0].because)
        assertEquals("2016 · ★ 7.9", TodayFor.suggestionLine(t.suggestions[0].items[0]))
        assertEquals("2022 · Series", TodayFor.suggestionLine(t.suggestions[0].items[1]))
        // an older server: no new fields
        val old = json.decodeFromString<Today>("""{"date": "2026-12-02", "new_recordings": [{"id": 5, "title": "x", "end": 1}]}""")
        assertTrue(old.newEpisodes.isEmpty() && old.suggestions.isEmpty() && old.newRecordings[0].start == 0.0)
        // the series list knows following and its new episodes
        val s = json.decodeFromString<SeriesList>("""{"items": [{"id": "s0123456789ab", "title": "Slow Horses", "following": true, "new_episodes": ["p77"], "seasons": []}]}""")
        assertTrue(s.items[0].following)
        assertEquals(listOf("p77"), s.items[0].newEpisodes)
    }

    @Test fun newEpisodesToldOnce() {
        fun n(show: String, ep: String) = NewEpisodes(show, "Show $show", 1, "", NewEpisodeRef(ep, 1, 1, 3, ""))
        val (fresh, told) = TodayFor.untold(emptyList(), listOf(n("a", "p1"), n("b", "p2")))
        assertEquals(2, fresh.size)
        assertEquals("2 new episodes of series you follow (Today)", TodayFor.newEpisodesText(fresh))
        val (again, told2) = TodayFor.untold(told, listOf(n("a", "p1"), n("b", "p2")))
        assertTrue(again.isEmpty())
        assertNull(TodayFor.newEpisodesText(again))
        assertEquals(told, told2)
        val (one, _) = TodayFor.untold(told2, listOf(n("a", "p1"), n("b", "p9")))
        assertEquals("New episode: Show b S01 E03", TodayFor.newEpisodesText(one))
        // only the last 300 are kept
        val many = (0 until 400).map { "p$it" }
        assertEquals(TodayFor.TOLD_MAX, TodayFor.untold(many, listOf(n("c", "x"))).second.size)
    }

    @Test fun newEpisodeAndSuggestionFilms() {
        val n = NewEpisodes("s1", "Slow Horses", 1, "/p", NewEpisodeRef("p77", 77, 4, 2, "Hello"))
        val (show, ep) = TodayFor.newEpisode(n, emptyList())
        assertEquals("s1", show.id); assertEquals(77L, ep.vod); assertEquals(4, ep.season)
        val f = TodayFor.suggestionFilm(Suggestion("film", "p5", 5, "Arrival", "2016"), emptyList())
        assertEquals("provider", f.kind); assertEquals(5L, f.vod)
        assertEquals("Following X: new episodes come on Today", TodayFor.followText(true, "X"))
        assertEquals("Not following X any more", TodayFor.followText(false, "X"))
    }

    @Test fun `best film of the day for today and the next 2 days`() {
        val t = json.decodeFromString(Today.serializer(), """{"highlight":{"id":"p1","title":"A"},
            "highlights":[{"id":"p1","title":"A","day":"2026-12-03"},{"id":"p2","title":"B","day":"2026-12-04"},
            {"id":"p3","title":"C","day":"2026-12-05"}]}""")
        assertEquals(listOf("A", "B", "C"), TodayFor.highlights(t).map { it.title })
        val old = json.decodeFromString(Today.serializer(), """{"highlight":{"id":"p1","title":"A"}}""")
        assertEquals(listOf("A"), TodayFor.highlights(old).map { it.title })      // an older server
        val zone = ZoneId.of("Europe/Amsterdam")
        val now = java.time.ZonedDateTime.of(2026, 12, 3, 20, 0, 0, 0, zone).toEpochSecond().toDouble()
        assertEquals("Today", TodayFor.highlightDay("2026-12-03", now, zone))
        assertEquals("Tomorrow", TodayFor.highlightDay("2026-12-04", now, zone))
        assertTrue(TodayFor.highlightDay("2026-12-05", now, zone).startsWith("Sat"))
        assertEquals("", TodayFor.highlightDay("", now, zone))
    }

    @Test fun theChannelsOfAMatch() {
        val start = at(3, 20)
        val one = Match(title = "Ajax - PSV", start = start, end = start + 7200,
            channels = listOf(MatchChannel(channelId = 1, name = "NL: ESPN 1 4K", start = start, end = start + 7200)))
        assertEquals("NL: ESPN 1 4K", TodayLogic.matchChannels(one))
        val two = one.copy(channels = one.channels + MatchChannel(channelId = 9, name = "NL: ESPN 3 4K", start = start + 3600, end = start + 10800))
        assertEquals("NL: ESPN 1 4K +1", TodayLogic.matchChannels(two))
        assertEquals("", TodayLogic.matchChannels(Match(title = "x")))
        assertTrue(TodayLogic.matchChannelsWithTime(two).contains("NL: ESPN 1 4K "))
        assertTrue(TodayLogic.matchChannelsWithTime(two).contains("NL: ESPN 3 4K "))
    }
}
