package uk.berrie.tv

import android.media.AudioManager
import android.view.KeyEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.FollowedTeam
import uk.berrie.tv.data.GoalAlerts
import uk.berrie.tv.data.GoalList
import uk.berrie.tv.data.GoalLogic
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.RemoteCommand
import uk.berrie.tv.data.RemoteDevice
import uk.berrie.tv.data.RemoteDevices
import uk.berrie.tv.data.RemoteLogic
import uk.berrie.tv.data.RemoteQueued
import uk.berrie.tv.data.RemoteSend
import uk.berrie.tv.data.ReviewLogic
import uk.berrie.tv.data.ReviewPart
import uk.berrie.tv.data.SportDay
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportPrefs
import uk.berrie.tv.data.SportPrefsBody
import uk.berrie.tv.data.SportTable
import uk.berrie.tv.data.Swipe
import uk.berrie.tv.data.TeamHit
import uk.berrie.tv.data.TeamHits
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.WeeklyPick
import uk.berrie.tv.data.YearReview
import uk.berrie.tv.data.json
import uk.berrie.tv.remote.RemoteAction
import uk.berrie.tv.remote.RemoteKeys

/** The work of 12 Dec (docs/API_DEC12.md, docs/API_DEC12_PICK_REVIEW.md): goal alerts, my teams, no spoilers, the remote, the pick, the review. */
class Dec12Test {
    @After fun english() { I18n.lang = "en" }

    // --- A. goal alerts ---

    private val goals = """{"now": 1765560123.4, "goal_alerts": "teams", "goals": [
      {"id": 812, "match_id": "401875528", "at": 1765560100.2, "side": "home", "minute": "39'", "player": "Tolu Arokodare",
       "home": {"id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": "https://x/img/0f3c"},
       "away": {"id": "139", "name": "Ajax Amsterdam", "short": "AJA", "logo": "https://x/img/77ab"},
       "home_score": 1, "away_score": 0, "league": "Eredivisie", "league_id": "eredivisie", "mine": true, "spoiler": false},
      {"id": 813, "match_id": "401875529", "at": 1765560110.0, "side": "away", "minute": "", "player": "",
       "home": {"id": "1", "name": "Feyenoord", "short": "FEY", "logo": ""}, "away": {"id": "2", "name": "AZ", "short": "AZ", "logo": ""},
       "home_score": 0, "away_score": 2, "league": "Eredivisie", "league_id": "eredivisie", "mine": false, "spoiler": true}]}"""

    @Test fun goalsParse() {
        val g = json.decodeFromString<GoalList>(goals)
        assertEquals(1765560123.4, g.now, 0.001)
        assertEquals("teams", g.goalAlerts)
        assertEquals(2, g.goals.size)
        val a = g.goals[0]
        assertEquals(812L, a.id); assertEquals("401875528", a.matchId); assertEquals("home", a.side)
        assertEquals("PSV Eindhoven", a.home.name); assertEquals(1, a.homeScore); assertEquals(0, a.awayScore)
        assertEquals("eredivisie", a.leagueId); assertTrue(a.mine); assertFalse(a.spoiler)
        assertTrue(g.goals[1].spoiler)
        assertEquals(GoalAlerts.OFF, GoalAlerts.of(json.decodeFromString<GoalList>("""{"now": 1, "goals": []}""").goalAlerts))
    }

    @Test fun bannerHiddenSpoilerShown() {
        val g = json.decodeFromString<GoalList>(goals).goals
        // hidden scores: only the teams
        assertEquals("⚽ Goal in PSV Eindhoven – Ajax Amsterdam", GoalLogic.banner(g[0], showScores = false))
        // shown: score, minute, scorer, teams
        assertEquals("⚽ 1–0 · 39' Tolu Arokodare · PSV Eindhoven – Ajax Amsterdam", GoalLogic.banner(g[0], showScores = true))
        // a spoiler (recorded, not watched): as hidden, also with the scores shown
        assertEquals("⚽ Goal in Feyenoord – AZ", GoalLogic.banner(g[1], showScores = true))
        assertEquals("⚽ Goal in Feyenoord – AZ", GoalLogic.banner(g[1], showScores = false))
        // no minute and no player: left out
        assertEquals("⚽ 0–2 · Feyenoord – AZ", GoalLogic.banner(g[1].copy(spoiler = false), showScores = true))
        I18n.lang = "nl"
        assertTrue(GoalLogic.banner(g[0], showScores = false).startsWith("⚽ "))
    }

    @Test fun freshGoalsAndStub() {
        val g = json.decodeFromString<GoalList>(goals).goals
        assertEquals(listOf(813L), GoalLogic.fresh(g.reversed(), setOf(812L)).map { it.id })
        assertEquals(listOf(812L, 813L), GoalLogic.fresh(g.reversed(), emptySet()).map { it.id })
        val m = GoalLogic.stub(g[0])
        assertEquals("401875528", m.id); assertEquals("eredivisie", m.league); assertEquals("PSV Eindhoven", m.home.name)
    }

    // --- B. followed teams ---

    private val prefs = """{"goal_alerts": "teams", "can_record": true, "teams": [
      {"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": "https://x/0f3c", "league": "eredivisie", "league_name": "Eredivisie", "record": true, "rule_id": 41},
      {"team_id": "432", "name": "Galatasaray", "short": "GS", "logo": "https://x/91aa", "league": "super lig", "league_name": "Süper Lig", "record": false, "rule_id": null},
      {"team_id": "7", "name": "Ajax", "short": "AJA", "logo": "", "league": "eredivisie", "league_name": "Eredivisie", "record": false}]}"""

    @Test fun prefsParse() {
        val p = json.decodeFromString<SportPrefs>(prefs)
        assertEquals(GoalAlerts.TEAMS, GoalAlerts.of(p.goalAlerts))
        assertTrue(p.canRecord)
        assertEquals(listOf("148", "432", "7"), p.teams.map { it.teamId })
        assertEquals(41L, p.teams[0].ruleId); assertNull(p.teams[1].ruleId); assertEquals("Süper Lig", p.teams[1].leagueName)
        val hits = json.decodeFromString<TeamHits>("""{"items": [{"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": "", "league": "eredivisie", "league_name": "Eredivisie", "followed": true}]}""")
        assertTrue(hits.items.single().followed)
    }

    @Test fun teamReorderAddRemoveRecord() {
        val t = json.decodeFromString<SportPrefs>(prefs).teams
        assertEquals(listOf("432", "148", "7"), GoalLogic.move(t, 1, 0).map { it.teamId })
        assertEquals(listOf("148", "7", "432"), GoalLogic.move(t, 1, 2).map { it.teamId })
        assertEquals(listOf("7", "148", "432"), GoalLogic.move(t, 2, 0).map { it.teamId })
        assertEquals(t, GoalLogic.move(t, 0, -1))           // the first cannot go up
        assertEquals(t, GoalLogic.move(t, 2, 3))            // the last cannot go down
        val added = GoalLogic.add(t, TeamHit("99", "Fenerbahçe", "FB", "", "super lig", "Süper Lig"))
        assertEquals("99", added.last().teamId); assertFalse(added.last().record)
        assertEquals(t, GoalLogic.add(t, TeamHit("148", "PSV")))        // followed already
        val full = (1..GoalLogic.MAX_TEAMS).map { FollowedTeam("$it", "T$it") }
        assertEquals(full, GoalLogic.add(full, TeamHit("x", "X")))      // at most 20
        assertEquals(listOf("148", "7"), GoalLogic.remove(t, "432").map { it.teamId })
        assertTrue(GoalLogic.setRecord(t, "432", true)[1].record)
        assertEquals("1", GoalLogic.priorityLabel(0))
    }

    @Test fun prefsBodyKeepsTheOrderAndLeavesOutWhatDoesNotChange() {
        val t = GoalLogic.move(json.decodeFromString<SportPrefs>(prefs).teams, 2, 0)
        val body = json.encodeToString(SportPrefsBody.serializer(), SportPrefsBody(teams = GoalLogic.body(t)))
        assertFalse(body.contains("goal_alerts"))
        assertTrue(body.indexOf("\"7\"") < body.indexOf("\"148\""))
        assertTrue(body.contains("\"team_id\":\"148\"") && body.contains("\"record\":true"))
        assertEquals("""{"goal_alerts":"all"}""", json.encodeToString(SportPrefsBody.serializer(), SportPrefsBody(goalAlerts = "all")))
    }

    // --- B/C. mine and spoiler on matches and tables ---

    private val day = """{"date": "2026-12-12", "today": "2026-12-12", "leagues": [{"id": "eredivisie", "name": "Eredivisie", "table": true, "live": 0, "matches": [
      {"id": "1", "kickoff": 1765546200, "state": "post", "status": "FT", "home": {"id": "1915", "name": "FC Utrecht", "score": 1}, "away": {"id": "5", "name": "NEC", "score": 1},
       "recording": null, "mine": false, "spoiler": false},
      {"id": "401875528", "kickoff": 1765546200, "state": "post", "status": "FT", "home": {"id": "139", "name": "Ajax Amsterdam", "score": 4, "winner": true},
       "away": {"id": "1915", "name": "FC Utrecht", "score": 0}, "reds": [], "program_id": 99812,
       "recording": {"id": 512, "state": "completed", "watchable": true}, "mine": true, "spoiler": true}]}]}"""

    @Test fun spoilerMatchIsHiddenEvenWithScoresShown() {
        val d = json.decodeFromString<SportDay>(day)
        val (plain, spoiler) = d.leagues[0].matches
        assertEquals("1 – 1", SportLogic.scoreText(plain, show = true))
        assertEquals("? – ?", SportLogic.scoreText(spoiler, show = true))
        assertTrue(SportLogic.hidden(spoiler, show = true))
        assertFalse(SportLogic.hidden(plain, show = true))
        assertEquals("🎞 recorded – no spoilers", SportLogic.spoilerMark(spoiler))
        assertNull(SportLogic.spoilerMark(plain))
        // no timeline, stats or commentary: the match page hides them when hidden() (and there is no note to press Show scores away)
        assertEquals(512L, SportLogic.watchableRecording(spoiler)?.id)
        assertNull(SportLogic.watchableRecording(plain))
        assertNull(SportLogic.watchableRecording(spoiler.copy(recording = spoiler.recording!!.copy(state = "planned", watchable = false))))
    }

    @Test fun mineFirstInTheLeague() {
        val d = json.decodeFromString<SportDay>(day)
        assertEquals(listOf("401875528", "1"), SportLogic.mineFirst(d.leagues)[0].matches.map { it.id })
        assertEquals("★ ", SportLogic.mineMark(d.leagues[0].matches[1]))
    }

    @Test fun matchPageReveal() {
        val m = json.decodeFromString<SportMatch>("""{"id": "401875528", "state": "post", "home": {"name": "Ajax", "score": 4}, "away": {"name": "Utrecht", "score": 0},
          "spoiler": false, "was_spoiler": true, "recording": {"id": 512, "state": "recording", "watchable": true}}""")
        assertTrue(m.wasSpoiler); assertFalse(m.spoiler)
        assertEquals("4 – 0", SportLogic.scoreText(m, show = true))
        assertEquals("recording", SportLogic.watchableRecording(m)?.state)
    }

    @Test fun spoilerTableAsBeforeTheMatches() {
        val t = json.decodeFromString<SportTable>("""{"league": "eredivisie", "name": "Eredivisie", "live": true, "live_matches": 2,
          "spoiler": true, "spoiler_matches": ["401875528"], "groups": [{"name": "", "rows": [{"team_id": "148", "team": "PSV", "rank": 1, "move": 0, "live": null}]}]}""")
        assertTrue(t.spoiler); assertEquals(listOf("401875528"), t.spoilerMatches)
        assertFalse(SportLogic.showLiveTable(t, show = true))
        assertEquals("You recorded a match in this table and have not watched it yet", SportLogic.tableNote(t, show = true))
        assertTrue(SportLogic.showLiveTable(t.copy(spoiler = false), show = true))
        assertNull(SportLogic.tableNote(t.copy(spoiler = false), show = true))
        assertTrue(SportLogic.tableNote(t.copy(spoiler = false), show = false)!!.startsWith("Matches are being played"))
    }

    // --- E. the remote ---

    @Test fun remoteParse() {
        val d = json.decodeFromString<RemoteDevices>("""{"items": [{"device_id": "webos-5c1a9e", "name": "LG TV living room", "kind": "webos", "seen_at": 1765560120.1}]}""")
        assertEquals("webos-5c1a9e", d.items[0].deviceId)
        assertEquals("LG TV living room · webOS", RemoteLogic.label(d.items[0]))
        val c = json.decodeFromString<RemoteCommand>("""{"keys": ["down", "down", "ok"], "text": null, "from": "Twan's phone", "more": false}""")
        assertEquals(listOf("down", "down", "ok"), c.keys); assertNull(c.text); assertFalse(c.empty)
        assertTrue(json.decodeFromString<RemoteCommand>("""{"keys": [], "text": null, "from": "", "more": false}""").empty)
        assertFalse(json.decodeFromString<RemoteCommand>("""{"keys": [], "text": "", "more": true}""").empty)   // "" empties the field
        assertEquals(1, json.decodeFromString<RemoteQueued>("""{"ok": true, "queued": 1}""").queued)
        val body = json.encodeToString(RemoteSend.serializer(), RemoteSend("webos-5c1a9e", listOf("up"), null, "phone-77ab"))
        assertEquals("""{"device_id":"webos-5c1a9e","keys":["up"],"from_device_id":"phone-77ab"}""", body)
    }

    @Test fun remoteKeysAndSwipes() {
        assertEquals(32, RemoteLogic.KEYS.size)
        assertTrue(RemoteLogic.valid("play_pause")); assertFalse(RemoteLogic.valid("power"))
        assertEquals(Swipe.TAP, RemoteLogic.swipe(5f, -8f))
        assertEquals(Swipe.RIGHT, RemoteLogic.swipe(80f, 20f))
        assertEquals(Swipe.LEFT, RemoteLogic.swipe(-80f, 30f))
        assertEquals(Swipe.UP, RemoteLogic.swipe(10f, -60f))
        assertEquals(Swipe.DOWN, RemoteLogic.swipe(-20f, 90f))
        assertEquals("ok", RemoteLogic.key(Swipe.TAP)); assertEquals("left", RemoteLogic.key(Swipe.LEFT))
        val ds = listOf(RemoteDevice("a", "A"), RemoteDevice("b", "B"))
        assertEquals("b", RemoteLogic.pick(ds, "b")?.deviceId)
        assertEquals("a", RemoteLogic.pick(ds, "gone")?.deviceId)
        assertNull(RemoteLogic.pick(emptyList(), "a"))
    }

    @Test fun remoteKeysOnAndroidTv() {
        // every key the server sends means something on Android TV
        RemoteLogic.KEYS.forEach { k -> assertTrue(k, RemoteKeys.action(k) != null) }
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_DPAD_UP), RemoteKeys.action("up"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_DPAD_CENTER), RemoteKeys.action("ok"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_BACK), RemoteKeys.action("back"))
        assertEquals(RemoteAction.Home, RemoteKeys.action("home"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), RemoteKeys.action("play_pause"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_CHANNEL_DOWN), RemoteKeys.action("ch_down"))
        assertEquals(RemoteAction.Volume(AudioManager.ADJUST_TOGGLE_MUTE), RemoteKeys.action("mute"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_GUIDE), RemoteKeys.action("guide"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_PROG_YELLOW), RemoteKeys.action("yellow"))
        assertEquals(RemoteAction.Key(KeyEvent.KEYCODE_7), RemoteKeys.action("7"))
        assertNull(RemoteKeys.action("power"))
        assertNull(RemoteKeys.action("10"))
    }

    // --- D. the weekly pick ---

    private val pick = """{"week": "2026-W50", "film": {"tmdb_id": 11216, "title": "Cinema Paradiso", "year": "1988", "overview": "A filmmaker…",
      "poster": "https://x/p", "backdrop": "https://x/b", "rating": 8.4, "runtime": 155, "genres": ["Drama", "Romance"], "trailer": "C2-GX0Tltgw", "vod_id": 412345},
      "reason": "Because you liked The Shawshank Redemption.", "reasons": {"en": "Because you liked X.", "nl": "Omdat je X leuk vond.", "tr": "X beğendiğin için."}, "kind": "foreign"}"""

    @Test fun weeklyPickParse() {
        val p = json.decodeFromString<WeeklyPick>(pick)
        val f = p.film!!
        assertEquals("Cinema Paradiso", f.title); assertEquals(412345L, f.vodId); assertEquals(155, f.runtime)
        assertEquals("1988 · ★ 8.4 · 2 h 35 min · Drama, Romance", ReviewLogic.meta(f))
        assertEquals("https://www.youtube.com/watch?v=C2-GX0Tltgw", ReviewLogic.trailerUrl(f))
        assertEquals("p412345", ReviewLogic.film(f)?.id)
        assertEquals(412345L, ReviewLogic.film(f)?.vod)
        assertEquals("Omdat je X leuk vond.", ReviewLogic.reason(p, "nl"))
        assertEquals("Because you liked The Shawshank Redemption.", ReviewLogic.reason(p.copy(reasons = emptyMap()), "nl"))
        // no film, no trailer, no vod
        val none = json.decodeFromString<WeeklyPick>("""{"week": "2026-W50", "film": null, "pending": true}""")
        assertNull(ReviewLogic.shown(none)); assertTrue(none.pending)
        val bare = f.copy(trailer = null, vodId = null, rating = 0.0, runtime = 0, genres = emptyList())
        assertNull(ReviewLogic.trailerUrl(bare)); assertNull(ReviewLogic.film(bare)); assertEquals("1988", ReviewLogic.meta(bare))
        // in Today
        val t = json.decodeFromString<Today>("""{"date": "2026-12-12", "weekly_pick": $pick, "review": {"year": 2026, "available": true}}""")
        assertEquals("2026-W50", t.weeklyPick?.week); assertEquals(2026, t.review?.year)
        assertNull(json.decodeFromString<Today>("""{"date": "2026-12-12"}""").weeklyPick)
    }

    // --- F. the year in review ---

    private val review = """{"year": 2026, "lang": "en", "hours_total": 312.5,
      "by_month": [10.5, 8.0, 12.0, 20.1, 25.0, 30.2, 18.0, 22.4, 31.0, 40.0, 45.3, 50.0],
      "busiest_day": {"date": "2026-12-05", "hours": 7.5},
      "tv": {"hours": 41.0, "since": "2026-12-12", "shared": true, "top_channels": [{"id": 12, "name": "NPO 1 HD", "logo": "https://x", "hours": 12.5}]},
      "films": {"count": 42, "hours": 88.0, "top": [{"title": "Heat", "year": "1995", "poster": "https://x", "hours": 2.8}]},
      "series": {"episodes": 120, "hours": 95.0, "top": [{"title": "Severance", "year": "2022", "poster": "", "episodes": 19, "hours": 15.2}]},
      "recordings": {"watched": 30, "hours": 70.0, "recorded": 64, "top": [{"title": "Studio Voetbal", "count": 9}]},
      "radio": null,
      "sport": {"matches_recorded": 14, "matches_watched": 9, "hours": 18.0, "top_teams": ["Fenerbahçe", "Ajax"]},
      "berrie": {"votes": 230, "liked": 80, "superliked": 6, "disliked": 120, "ratings": 15, "top_genre": "Thriller"},
      "facts": ["You watched 42 films, 88 hours in all."]}"""

    @Test fun reviewParseAndSections() {
        val r = json.decodeFromString<YearReview>(review)
        assertEquals(312.5, r.hoursTotal, 0.001)
        assertEquals(12, r.byMonth.size)
        assertEquals("NPO 1 HD", r.tv?.topChannels?.single()?.name)
        assertEquals(19, r.series?.top?.single()?.episodes)
        assertEquals(9, r.recordings?.top?.single()?.count)
        assertEquals("Thriller", r.berrie?.topGenre)
        assertNull(r.radio)
        // the missing sections are left out, in the order of the doc
        assertEquals(listOf(ReviewPart.HEADLINE, ReviewPart.FILMS, ReviewPart.SERIES, ReviewPart.TV, ReviewPart.RECORDINGS, ReviewPart.SPORT,
            ReviewPart.BERRIE, ReviewPart.FACTS), ReviewLogic.parts(r))
        assertFalse(ReviewLogic.empty(r))
        assertTrue(ReviewLogic.empty(json.decodeFromString<YearReview>("""{"year": 2026, "hours_total": 0, "by_month": [], "busiest_day": null}""")))
        val bars = ReviewLogic.monthBars(r.byMonth)
        assertEquals(12, bars.size); assertEquals(1f, bars[11], 0.001f); assertEquals(0.21f, bars[0], 0.001f)
        assertEquals(List(12) { 0f }, ReviewLogic.monthBars(emptyList()))
        assertEquals("312.5", ReviewLogic.hours(312.5)); assertEquals("41", ReviewLogic.hours(41.0))
        assertEquals("Your 2026 on Berrie", ReviewLogic.cardTitle(2026))
        assertTrue(ReviewLogic.busiest(r.busiestDay!!).endsWith("7.5 hours"))
    }
}
