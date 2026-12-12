package uk.berrie.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.ClockKind
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.LineupPlayer
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.SportDay
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportTable
import uk.berrie.tv.data.TableRow
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.json

/** Sport (app/sport.py; webOS sport.test.js): the three endpoints, the table without the live matches, the lineups, the hidden score. */
class SportTest {
    @After fun english() { I18n.lang = "en" }

    private val day = """{"date": "2026-12-06", "today": "2026-12-06", "all": false,
      "days": [{"date": "2026-12-05", "count": 2}, {"date": "2026-12-06", "count": 2}, {"date": "2026-12-07", "count": 0}],
      "leagues": [{"id": "eredivisie", "name": "Eredivisie", "slug": "ned.1", "table": true, "live": 1, "logo": "",
        "matches": [
          {"id": "11", "kickoff": 1765040000.0, "state": "in", "status": "67'", "clock": "67'", "completed": false,
           "home": {"id": "1", "name": "Ajax", "short": "AJA", "logo": "https://x/img/1", "color": "#ff0000", "score": 2, "form": "WWDLW", "winner": false},
           "away": {"id": "2", "name": "FC Utrecht", "short": "UTR", "logo": "", "color": "", "score": 0, "form": "", "winner": false},
           "venue": "Johan Cruijff Arena", "note": "", "goals": [{"team": "home", "minute": "39'", "player": "Tolu", "own_goal": false, "penalty": false}],
           "reds": [], "league": "eredivisie", "slug": "ned.1",
           "channels": [{"channel_id": 3, "name": "NL: ESPN 1", "start": 1765039000, "end": 1765047000}], "program_id": 77, "recording": null},
          {"id": "12", "kickoff": 1765050000, "state": "pre", "status": "Scheduled", "clock": "", "completed": false,
           "home": {"id": "3", "name": "PSV", "short": "PSV", "logo": "", "color": "", "score": null, "form": "", "winner": false},
           "away": {"id": "4", "name": "Telstar", "short": "TEL", "logo": "", "color": "", "score": null, "form": "", "winner": false},
           "venue": "", "note": "", "goals": [], "reds": [], "league": "eredivisie", "slug": "ned.1", "channels": [], "program_id": null,
           "recording": {"id": 5, "state": "planned"}}]}]}"""

    private val table = """{"league": "eredivisie", "name": "Eredivisie", "season": "2026-27", "live": true, "live_matches": 1, "updated": 1765040000.5,
      "groups": [{"name": "", "rows": [
        {"team_id": "1", "team": "Ajax", "short": "AJA", "logo": "", "rank": 1, "move": 1, "played": 16, "won": 11, "drawn": 3, "lost": 2, "gf": 40, "ga": 15, "gd": 25, "points": 36,
         "zone": {"color": "#81D6AC", "label": "Champions League"}, "live": {"score": "2-0", "result": "W", "opponent": "UTR", "at": "vs", "clock": "67'"}},
        {"team_id": "5", "team": "PSV", "short": "PSV", "logo": "", "rank": 2, "move": -1, "played": 15, "won": 11, "drawn": 2, "lost": 2, "gf": 50, "ga": 17, "gd": 33, "points": 35,
         "zone": {"color": "#B0D0F0", "label": "Europa League"}, "live": null}]}]}"""

    private val match = """{"id": "11", "kickoff": 1765040000, "state": "in", "status": "67'", "clock": "67'", "completed": false,
      "home": {"id": "1", "name": "Ajax", "short": "AJA", "logo": "", "color": "", "score": 2, "form": "", "winner": false},
      "away": {"id": "2", "name": "FC Utrecht", "short": "UTR", "logo": "", "color": "", "score": 0, "form": "", "winner": false},
      "venue": "", "note": "", "goals": [], "reds": [], "league": "eredivisie", "slug": "ned.1",
      "channels": [{"channel_id": 3, "name": "NL: ESPN 1", "start": 1765039000, "end": 1765047000}], "program_id": 77, "recording": null,
      "league_name": "Eredivisie", "has_table": true, "table_rows": {"home": {"team_id": "1", "team": "Ajax", "rank": 1, "played": 16}, "away": {"team_id": "2", "rank": 9}},
      "prediction": {"home": 61, "draw": 22, "away": 17, "score": "2-0", "goals": 2.7},
      "facts": ["Ajax won their last 3 matches"],
      "details": {"events": [{"minute": "39'", "kind": "goal", "team": "home", "player": "Tolu Arokodare", "other": "Youri Baas"},
                             {"minute": "45'+2'", "kind": "halftime", "team": "", "player": "", "other": ""},
                             {"minute": "60'", "kind": "sub", "team": "away", "player": "A", "other": "B"},
                             {"minute": "62'", "kind": "own_goal", "team": "away", "player": "C", "other": ""}],
        "stats": [{"key": "possessionPct", "label": "Possession", "home": 62.5, "away": 37.5, "pct": true}, {"key": "wonCorners", "label": "Corners", "home": 4, "away": 0, "pct": false}],
        "lineups": [{"team": "home", "formation": "4-3-3", "starters": [{"name": "Remko Pasveer", "number": "1", "pos": "G", "place": 1, "starter": true, "subbed_in": false}], "subs": []}],
        "form": {"home": [{"result": "W", "at": "vs", "opponent": "NEC", "score": "3-0", "date": "2026-11-30"}]},
        "h2h": {"summary": "UTR leads series 3-1-1", "games": [{"date": "2025-12-07", "home": "Ajax", "away": "FC Utrecht", "score": "1-1"}]},
        "odds": {"home": 70, "draw": 18, "away": 12, "source": "DraftKings"},
        "leaders": [{"team": "home", "label": "Goals", "player": "X", "value": "7"}],
        "commentary": [{"minute": "66'", "text": "Goal! Ajax 3, FC Utrecht 0."}],
        "venue": "Johan Cruijff Arena", "city": "Amsterdam", "attendance": 53426, "referee": "Danny Makkelie", "state": "in"}}"""

    @Test fun `the day, the table and the match parse`() {
        val d = json.decodeFromString(SportDay.serializer(), day)
        assertEquals(3, d.days.size)
        val lg = d.leagues.single()
        assertTrue(lg.table); assertEquals(1, lg.live)
        val m = lg.matches[0]
        assertEquals(2, m.home.score); assertEquals(77L, m.programId); assertEquals(3L, m.channels.single().channelId)
        assertTrue(m.live); assertEquals("Ajax – FC Utrecht", m.title)
        assertNull(lg.matches[1].home.score); assertEquals("planned", lg.matches[1].recording?.state)

        val t = json.decodeFromString(SportTable.serializer(), table)
        assertEquals(1, t.liveMatches); assertEquals("W", t.groups[0].rows[0].live?.result); assertNull(t.groups[0].rows[1].live)

        val p = json.decodeFromString(SportMatch.serializer(), match)
        assertEquals("Eredivisie", p.leagueName); assertTrue(p.hasTable)
        assertEquals(1, p.tableRows.home?.rank); assertEquals(9, p.tableRows.away?.rank)
        assertEquals("2-0", p.prediction?.score)
        assertEquals("DraftKings", p.details?.odds?.source)
        assertEquals(62.5, p.details!!.stats[0].home, 0.0)
        assertEquals(53426, p.details!!.attendance)
        assertEquals(1, p.details!!.form.home.size); assertTrue(p.details!!.form.away.isEmpty())
        // an empty details object (ESPN did not answer) and no prediction
        val bare = json.decodeFromString(SportMatch.serializer(), """{"id": "1", "kickoff": 1, "state": "pre", "home": {"name": "A"}, "away": {"name": "B"}, "details": {}, "prediction": null, "table_rows": {}}""")
        assertTrue(bare.details!!.events.isEmpty()); assertNull(bare.details!!.h2h); assertNull(bare.prediction)
    }

    @Test fun `Today has games, only the Formula 1 is left of the matches`() {
        val t = json.decodeFromString(Today.serializer(), """{"date": "2026-12-06", "games": [{"id": "eredivisie", "name": "Eredivisie", "matches": []}],
            "matches": [{"competition_id": "f1", "title": "F1: Race", "end": 0}, {"competition_id": "eredivisie", "title": "Ajax - PSV", "end": 0}]}""")
        assertEquals(1, t.games!!.size)
        assertEquals(listOf("F1: Race"), SportLogic.f1(t, 0.0).map(Match::title))
        assertNull(json.decodeFromString(Today.serializer(), """{"date": "2026-12-06"}""").games)
        // Record marks a match of the games at once
        val marked = SportLogic.markGames(json.decodeFromString(SportDay.serializer(), day).leagues, 77, ItemRecording(9, "planned"))
        assertEquals(9L, marked[0].matches[0].recording?.id)
    }

    @Test fun `the score is hidden until Show scores, the clock is no spoiler`() {
        val d = json.decodeFromString(SportDay.serializer(), day)
        val live = d.leagues[0].matches[0]; val pre = d.leagues[0].matches[1]
        assertEquals("? – ?", SportLogic.scoreText(live, false))
        assertEquals("2 – 0", SportLogic.scoreText(live, true))
        assertEquals("vs", SportLogic.scoreText(pre, false))
        assertTrue(SportLogic.hidden(live, false)); assertFalse(SportLogic.hidden(pre, false)); assertFalse(SportLogic.hidden(live, true))
        assertEquals(ClockKind.LIVE, SportLogic.clock(live).kind); assertEquals("● 67'", SportLogic.clock(live).text)
        assertEquals("FT", SportLogic.clock(live.copy(state = "post", status = "")).text)
        assertEquals(ClockKind.OVER, SportLogic.clock(pre.copy(status = "Postponed")).kind)
        assertEquals(ClockKind.KICKOFF, SportLogic.clock(pre).kind)
        assertEquals("NL: ESPN 1", SportLogic.channelLine(live)); assertEquals("Not in your channels", SportLogic.channelLine(pre))
        assertEquals("Watch · ESPN 1", SportLogic.watchLabel(live))

        val p = json.decodeFromString(SportMatch.serializer(), match)
        assertEquals("Hidden, so the score is not spoiled. Press “Show scores”.", SportLogic.hiddenNote(p, false))
        assertNull(SportLogic.hiddenNote(p, true))
        I18n.lang = "nl"
        assertEquals("Verborgen, zodat de uitslag niet verklapt wordt. Druk op “Uitslagen tonen”.", SportLogic.hiddenNote(p, false))
        I18n.lang = "en"
        // the crowd and this match in head to head only with the scores shown
        assertFalse(SportLogic.infoLine(p.details, true).contains("53426"))
        assertTrue(SportLogic.infoLine(p.details, false).contains("👥 53426"))
        assertTrue(SportLogic.infoLine(p.details, true).contains("Referee: Danny Makkelie"))
        val today = p.copy(kickoff = 1765065600.0 + 3600)       // 2025-12-07 01:00 UTC
        assertTrue(SportLogic.h2hGames(today, true).isEmpty()); assertEquals(1, SportLogic.h2hGames(today, false).size)
    }

    @Test fun `the timeline, the stats, the chances`() {
        val p = json.decodeFromString(SportMatch.serializer(), match)
        val tl = SportLogic.timeline(p.details)
        assertEquals(3, tl.size)                                               // no half time line
        assertEquals("⚽", tl[0].icon); assertEquals("Tolu Arokodare (Youri Baas)", tl[0].text)
        assertEquals("🔁", tl[1].icon); assertEquals("A ⇄ B", tl[1].text)
        assertEquals("C (own goal)", tl[2].text)
        val st = p.details!!.stats
        assertEquals("62.5%", SportLogic.statValue(st[0].home, st[0].pct)); assertEquals("4", SportLogic.statValue(st[1].home, false))
        assertEquals(63, SportLogic.statHomePct(st[0])); assertEquals(100, SportLogic.statHomePct(st[1]))
        assertEquals("Berrie thinks: 2-0 · AJA / draw / UTR", SportLogic.predictionLabel(p, p.prediction!!))
        assertEquals("The bookmakers (DraftKings)", SportLogic.oddsLabel(p.details!!.odds!!))
        assertEquals("NEC 3-0", SportLogic.formLine(p.details!!.form.home))
    }

    @Test fun `the table before the live matches`() {
        val rows = json.decodeFromString(SportTable.serializer(), table).groups[0].rows
        val before = SportLogic.tableAsShown(rows, false)
        assertEquals(listOf("PSV" to 1, "Ajax" to 2), before.map { it.team to it.rank })
        val ajax = before[1]
        assertEquals(listOf(33, 15, 38, 15, 10, 23), listOf(ajax.points, ajax.played, ajax.gf, ajax.ga, ajax.won, ajax.gd))
        assertNull(ajax.live); assertEquals(0, ajax.move)
        assertEquals("Champions League", before[0].zone?.label)              // the zone goes with the place
        assertTrue(SportLogic.tableAsShown(rows, true) === rows)
        // a draw and a loss
        val r = TableRow(team = "X", rank = 3, played = 5, drawn = 2, lost = 1, points = 7, gf = 5, ga = 5,
            live = uk.berrie.tv.data.TableLive(score = "1-1", result = "D"))
        assertEquals(listOf(4, 1, 6), SportLogic.tableAsShown(listOf(r), false)[0].let { listOf(it.played, it.drawn, it.points) })
        val l = r.copy(live = uk.berrie.tv.data.TableLive(score = "0-2", result = "L"))
        assertEquals(listOf(4, 0, 7, 5, 3), SportLogic.tableAsShown(listOf(l), false)[0].let { listOf(it.played, it.lost, it.points, it.gf, it.ga) })
        assertEquals("▲1", SportLogic.moveText(1)); assertEquals("▼2", SportLogic.moveText(-2)); assertEquals("", SportLogic.moveText(0))
        assertEquals("+25", SportLogic.goalDiff(25)); assertEquals(0xFF81D6ACL, SportLogic.argb("#81D6AC"))
        assertEquals(listOf("Champions League", "Europa League"), SportLogic.zones(rows).map { it.label })
        assertEquals(11, SportLogic.tableHeads(true).size); assertEquals("Now", SportLogic.tableHeads(true)[10])
    }

    @Test fun `the lineup in lines`() {
        val ps = (1..11).map { LineupPlayer(name = "Player $it", number = "$it", place = it) }
        assertEquals(listOf(1, 4, 3, 3), SportLogic.formationRows("4-3-3", ps).map { it.size })
        assertEquals(listOf(1, 4, 2, 3, 1), SportLogic.formationRows("4-2-3-1", ps).map { it.size })
        assertEquals(listOf(1, 4, 4, 2), SportLogic.formationRows("", ps).map { it.size })
        assertEquals(listOf(1, 4, 4, 2), SportLogic.formationRows("4-4-3", ps).map { it.size })    // does not add up
        assertEquals("Player 1", SportLogic.formationRows("4-3-3", ps.reversed())[0][0].name)          // the keeper first
        assertTrue(SportLogic.formationRows("4-3-3", emptyList()).isEmpty())
        assertEquals("Pasveer", SportLogic.surname("Remko Pasveer"))
    }

    @Test fun `day names and the show scores setting per profile`() {
        assertEquals("Today", SportLogic.dayName("2026-12-06", "2026-12-06"))
        assertEquals("Yesterday", SportLogic.dayName("2026-12-05", "2026-12-06"))
        assertEquals("Tomorrow", SportLogic.dayName("2026-12-07", "2026-12-06"))
        assertEquals("Wed 9", SportLogic.dayName("2026-12-09", "2026-12-06"))
        assertEquals("Today · 4", SportLogic.dayChip(uk.berrie.tv.data.SportDayCount("2026-12-06", 4), "2026-12-06"))
        assertEquals("Tomorrow", SportLogic.dayChip(uk.berrie.tv.data.SportDayCount("2026-12-07", 0), "2026-12-06"))
        I18n.lang = "nl"
        assertEquals("Gisteren", SportLogic.dayName("2026-12-05", "2026-12-06"))
        assertEquals("wo 9", SportLogic.dayName("2026-12-09", "2026-12-06"))
        I18n.lang = "en"
        assertEquals("p3.show_scores", Family.key("show_scores", 3))
    }

    @Test fun `the 30 s refresh only while something is live`() {
        val d = json.decodeFromString(SportDay.serializer(), day)
        assertTrue(SportLogic.dayLive(d)); assertFalse(SportLogic.dayLive(d.copy(leagues = d.leagues.map { it.copy(live = 0) })))
        assertTrue(SportLogic.matchLive(d.leagues[0].matches[0])); assertFalse(SportLogic.matchLive(d.leagues[0].matches[1]))
        assertTrue(SportLogic.tableLive(SportTable(liveMatches = 2))); assertFalse(SportLogic.tableLive(SportTable()))
    }

    @Test fun aPathValueUsesPercent20NotPlus() {
        // "super+lig" gave 404 for every competition with a space: a space in a URL path is %20
        assertEquals("/sport/table/super%20lig", uk.berrie.tv.data.Api.sportTablePath("super lig"))
        assertEquals("a%20b%2Fc%C3%BC", uk.berrie.tv.data.Api.encPath("a b/cü"))
        assertEquals("eredivisie", uk.berrie.tv.data.Api.encPath("eredivisie"))
    }
}
