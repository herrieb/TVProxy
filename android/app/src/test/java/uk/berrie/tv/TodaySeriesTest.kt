package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.AdultInfo
import uk.berrie.tv.data.AdultItems
import uk.berrie.tv.data.AdultPin
import uk.berrie.tv.data.Continue
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.ContinueList
import uk.berrie.tv.data.ContinuePlay
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.Series
import uk.berrie.tv.data.SeriesList
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.WeatherKind
import uk.berrie.tv.data.json

class TodaySeriesTest {
    private val todayJson = """{"date": "2026-12-01", "generated_at": 1764612345,
 "weather": {"place": "Weert", "temp_c": 6.1, "min_c": 2.0, "max_c": 8.4, "code": 61, "text": "Light rain",
             "rain_mm": 3.2, "wind_kmh": 18, "hours": [{"t": 1764612000, "temp_c": 6, "code": 61}]},
 "tip": {"kind": "match", "title": "Ajax – PSV", "subtitle": "Eredivisie · 20:00 · ESPN 1",
         "reason": "Top match today", "poster": "" , "ref": {"match": 0}},
 "matches": [{"competition": "Eredivisie", "title": "Ajax – PSV", "home": "Ajax", "away": "PSV",
              "start": 1764615600, "end": 1764622800, "live": true,
              "channels": [{"channel_id": 12, "name": "NL: ESPN 1"}], "program_id": 99881,
              "recording": {"id": 5, "state": "planned"}}],
 "films": [{"title": "Meg 2: The Trench", "year": "2023", "genre": "Actie", "start": 1764615600, "end": 1764622800,
            "channel_id": 31, "channel": "NL: Veronica HD", "program_id": 4433, "poster": "x", "rating": 6.6,
            "overview": "o", "recording": null}],
 "highlight": {"id": "p555", "vod": 555, "title": "The Godfather", "year": "1972", "poster": "", "rating": 8.7,
               "overview": "", "reason": "Best films: one every day"},
 "new_recordings": [{"id": 45, "title": "F1: GP Qatar", "end": 1764570000}]}"""

    private val seriesJson = """{"items": [{"id": "s1", "title": "The Simpsons", "year": "1989", "poster": "", "overview": "",
  "rating": 8.7, "seasons": [
   {"season": 1, "episodes": [
     {"id": "p1", "vod": 1, "season": 1, "episode": 1, "title": "Roasting", "container": "mkv",
      "progress": {"position_s": 1300, "duration_s": 1320, "watched": 1, "updated_at": 0}},
     {"id": "p2", "vod": 2, "season": 1, "episode": 2, "title": "", "container": "mkv", "progress": null}]},
   {"season": 2, "episodes": [
     {"id": "p3", "vod": 3, "season": 2, "episode": 1, "title": "Bart Gets an F", "container": "mkv", "progress": null}]}]}]}"""

    @Test fun parsesToday() {
        val t = json.decodeFromString<Today>(todayJson)
        assertEquals("Weert", t.weather!!.place)
        assertEquals(WeatherKind.RAIN, WeatherKind.of(t.weather!!.code))
        assertEquals("Ajax – PSV", TodayLogic.tipMatch(t)!!.teams)
        assertEquals(listOf(12L), t.matches[0].channelIds)
        assertNull(TodayLogic.tipFilm(t))
        assertNull(t.films[0].recording)
        assertEquals(555L, t.highlight!!.vod)
        assertEquals(45L, t.newRecordings[0].id)
        assertEquals("Veronica HD", TodayLogic.channelLabel(t.films[0].channel))
        val empty = json.decodeFromString<Today>("""{"date":"2026-12-01","weather":null,"tip":null,"matches":[],"films":[],"highlight":null,"new_recordings":[]}""")
        assertNull(empty.weather)
    }

    @Test fun theCompetitionsAndTheNationalHighlights() {
        val t = json.decodeFromString<Today>("""{"date":"2026-12-01",
  "matches": [{"competition":"Süper Lig", "competition_id":"super lig", "title":"Fenerbahçe – Erzurumspor",
               "home":"Fenerbahçe", "away":"Erzurumspor", "start": 1764615600, "end": 1764622800, "live": true,
               "home_goals": 2, "away_goals": 1, "channels": []}],
  "national_highlights": [{"competition":"National teams", "title":"Nederland – Slovenië",
               "home":"Nederland", "away":"Slovenië", "start": 1764615600, "end": 1764622800, "channels": []}],
  "leagues": {"selected": ["super lig", "eredivisie"],
              "all": [{"id":"eredivisie","name":"Eredivisie"},{"id":"super lig","name":"Süper Lig"}]}}""")
        assertEquals(listOf("super lig", "eredivisie"), t.leagues.selected)
        assertEquals(listOf("Eredivisie", "Süper Lig"), t.leagues.all.map { it.name })
        assertEquals("2 - 1", t.matches[0].score)
        assertEquals("super lig", t.matches[0].competitionId)
        assertEquals(1, t.nationalHighlights.size)
        assertEquals("Nederland – Slovenië", t.nationalHighlights[0].teams)
    }

    @Test fun weatherKinds() {        assertEquals(WeatherKind.SUN, WeatherKind.of(0))
        assertEquals(WeatherKind.PARTLY, WeatherKind.of(2))
        assertEquals(WeatherKind.CLOUD, WeatherKind.of(3))
        assertEquals(WeatherKind.FOG, WeatherKind.of(48))
        assertEquals(WeatherKind.SNOW, WeatherKind.of(75))
        assertEquals(WeatherKind.SNOW, WeatherKind.of(86))
        assertEquals(WeatherKind.RAIN, WeatherKind.of(81))
        assertEquals(WeatherKind.THUNDER, WeatherKind.of(95))
        assertEquals(WeatherKind.CLOUD, WeatherKind.of(null))
    }

    @Test fun recordActions() {
        assertEquals(RecordAction.RECORD, TodayLogic.recordAction(1, 200.0, null, 100.0))
        assertEquals(RecordAction.NONE, TodayLogic.recordAction(1, 50.0, null, 100.0))
        assertEquals(RecordAction.NONE, TodayLogic.recordAction(null, 200.0, null, 100.0))
        assertEquals(RecordAction.CANCEL, TodayLogic.recordAction(1, 200.0, ItemRecording(5, "planned"), 100.0))
        assertEquals(RecordAction.STOP, TodayLogic.recordAction(1, 200.0, ItemRecording(5, "recording"), 100.0))
        assertEquals(RecordAction.NONE, TodayLogic.recordAction(1, 200.0, ItemRecording(5, "completed"), 100.0))
        assertEquals("⏺ planned", TodayLogic.recordMark(ItemRecording(5, "planned")))
    }

    @Test fun radioRowPutsLastFirst() {
        val st = (1L..12L).map { RadioStation(it, "R$it", streamUrl = "u") }
        val row = TodayLogic.radioRow(st, 7)
        assertEquals(7L, row[0].id); assertEquals(10, row.size); assertEquals(1L, row[1].id)
    }

    @Test fun seriesLogic() {
        val show = json.decodeFromString<SeriesList>(seriesJson).items[0]
        assertEquals("S01 E03", Series.episodeCode(1, 3))
        assertEquals("S12 E10", Series.episodeCode(12, 10))
        assertEquals("p2", Series.nextEpisode(show, "p1")!!.id)
        assertEquals("p3", Series.nextEpisode(show, "p2")!!.id)       // the first of the next season
        assertNull(Series.nextEpisode(show, "p3"))
        assertEquals(1, Series.seasonFor(show, null))
        assertEquals(2, Series.seasonFor(show, 2))
        assertEquals(1, Series.seasonFor(show, 9))
        assertEquals("p2", Series.firstUnwatched(Series.episodesOf(show, 1))!!.id)
        assertEquals("The Simpsons · S01 E02", Series.episodeTitle(show, Series.episodeById(show, "p2")!!))
        val f = Series.episodeFilm(show, Series.episodeById(show, "p3")!!)
        assertTrue(f.provider); assertEquals(3L, f.vod)
        assertEquals("1989 · 2 seasons · ★ 8.7", Series.infoLine(show))
        assertEquals(listOf("T"), Series.aToZ(listOf(show)).map { it.title })
        assertTrue(Series.aToZ(listOf(show), "bart").isEmpty())
        val upd = Series.withProgress(SeriesList(listOf(show)), "p2", FilmProgress(10.0, 20.0, 1))
        assertTrue(Series.episodeById(upd.items[0], "p2")!!.watched)
    }

    @Test fun continueResolves() {
        val shows = json.decodeFromString<SeriesList>(seriesJson).items
        val list = json.decodeFromString<ContinueList>("""{"items": [
          {"kind": "episode", "id": "p2", "title": "The Simpsons", "subtitle": "S01 E02", "poster": "", "position_s": 0, "duration_s": 0, "updated_at": 1, "vod": 2, "film_id": null, "recording_id": null, "show_id": "s1"},
          {"kind": "provider", "id": "p9", "title": "Heat", "subtitle": "", "poster": "", "position_s": 812, "duration_s": 1320, "updated_at": 1, "vod": 9, "film_id": null, "recording_id": null, "show_id": null},
          {"kind": "film", "id": "aaa", "title": "Home", "position_s": 100, "duration_s": 200, "updated_at": 1, "vod": null, "film_id": "aaa"},
          {"kind": "recording", "id": "r45", "title": "F1", "position_s": 100, "duration_s": 200, "updated_at": 1, "recording_id": 45}]}""").items
        val ep = Continue.resolve(list[0], shows, emptyList()) as ContinuePlay.Episode
        assertEquals("p2", ep.episode.id)
        val pr = Continue.resolve(list[1], shows, emptyList()) as ContinuePlay.Provider
        assertEquals(9L, pr.film.vod); assertEquals(812.0, pr.positionS, 0.0)
        assertTrue(Continue.resolve(list[2], shows, emptyList()) is ContinuePlay.Missing)
        val home = Film(id = "aaa", title = "Home")
        assertEquals(home, (Continue.resolve(list[2], shows, listOf(home)) as ContinuePlay.HomeFilm).film)
        assertEquals(45L, (Continue.resolve(list[3], shows, emptyList()) as ContinuePlay.Recording).recordingId)
        assertEquals("13:32 of 22:00", Continue.subtitle(list[1]))
        assertEquals("1:02:03", Continue.clock(3723.0))
        // an episode whose show is gone: played as a provider film
        assertTrue(Continue.resolve(list[0], emptyList(), emptyList()) is ContinuePlay.Provider)
        assertEquals(0.615, list[1].fraction, 0.001)
        assertTrue(Continue.resolve(ContinueItem(kind = "provider", id = "p1", title = "x"), shows, emptyList()) is ContinuePlay.Missing)
    }

    @Test fun adult() {
        val info = json.decodeFromString<AdultInfo>("""{"available": true, "unlocked": true, "categories": [{"id": "28", "name": "Cat", "count": 100}]}""")
        assertEquals("28", info.categories[0].id)
        val items = json.decodeFromString<AdultItems>("""{"category": {"id": "28", "name": "Cat"}, "items": [{"id": 7, "title": "t", "duration_s": 754, "category": "28", "poster": ""}], "total": 1}""")
        assertEquals(7L, items.items[0].id)
        assertEquals("12:34", AdultPin.duration(754.0))
        assertTrue(AdultPin.valid("0123")); assertTrue(!AdultPin.valid("12a4")); assertTrue(!AdultPin.valid("123"))
        assertNull(AdultPin.changeProblem("1111", "2222", "2222"))
        assertEquals("The new PINs are not the same", AdultPin.changeProblem("1111", "2222", "2223"))
    }
}
