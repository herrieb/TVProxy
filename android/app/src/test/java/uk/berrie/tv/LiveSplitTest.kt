package uk.berrie.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Backdrop
import uk.berrie.tv.data.BackdropData
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.LiveMatchLogic
import uk.berrie.tv.data.MatchChannel
import uk.berrie.tv.data.MatchDetails
import uk.berrie.tv.data.MatchEvent
import uk.berrie.tv.data.MatchStat
import uk.berrie.tv.data.PanelTab
import uk.berrie.tv.data.ScoreGate
import uk.berrie.tv.data.SecondStart
import uk.berrie.tv.data.SplitCheck
import uk.berrie.tv.data.SplitCorner
import uk.berrie.tv.data.SplitLayout
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SplitPrefs
import uk.berrie.tv.data.SplitSound
import uk.berrie.tv.data.SplitState
import uk.berrie.tv.data.SportLeague
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportTable
import uk.berrie.tv.data.SportTeam
import uk.berrie.tv.data.StreamUse
import uk.berrie.tv.data.StreamsLogic
import uk.berrie.tv.data.StreamsStatus
import uk.berrie.tv.data.TableGroup
import uk.berrie.tv.data.TableLive
import uk.berrie.tv.data.TableRow
import uk.berrie.tv.data.json

/** The live info panel (data/LiveMatch.kt) and the split screen (data/Split.kt, docs/API_SPLIT.md). */
class LiveSplitTest {
    @After fun english() { I18n.lang = "en" }

    private val now = 1_765_560_000.0
    private fun m(id: String, state: String, kickoff: Double, vararg ch: MatchChannel, spoiler: Boolean = false, mine: Boolean = false) = SportMatch(
        id = id, kickoff = kickoff, state = state, clock = "67'",
        home = SportTeam("1", "PSV Eindhoven", "PSV", score = 2, color = "#ff0000"), away = SportTeam("2", "Ajax", "AJA", score = 1),
        channels = ch.toList(), league = "eredivisie", spoiler = spoiler, mine = mine,
        details = MatchDetails(events = listOf(MatchEvent("39'", "goal", "home", "Luuk de Jong")), stats = listOf(MatchStat("pos", "Possession", 60.0, 40.0, true))),
    )

    // --- finding the match of the channel playing ---

    @Test fun findsTheLiveMatchOnTheChannel() {
        val live = m("a", "in", now - 3000, MatchChannel(12, "ESPN 1", now - 3600, now + 3600))
        val later = m("b", "pre", now + 7200, MatchChannel(12, "ESPN 1", now + 6000, now + 14000))
        val other = m("c", "in", now - 1000, MatchChannel(13, "ESPN 2"))
        val lg = listOf(SportLeague("eredivisie", matches = listOf(later, other, live)))
        assertEquals("a", LiveMatchLogic.findMatch(lg, listOf(12L, 99L), now)?.id)
        assertEquals("c", LiveMatchLogic.findMatch(lg, listOf(13L), now)?.id)          // no programme times: kick-off window
        assertNull(LiveMatchLogic.findMatch(lg, listOf(14L), now))
        assertNull(LiveMatchLogic.findMatch(lg, emptyList(), now))
        // the evening match is not on the channel yet
        assertEquals("a", LiveMatchLogic.findMatch(listOf(SportLeague(matches = listOf(later, live))), listOf(12L), now)?.id)
        assertNull(LiveMatchLogic.findMatch(listOf(SportLeague(matches = listOf(later))), listOf(12L), now))
    }

    @Test fun beforeKickOffTheNextMatchAfterItTheLastOne() {
        val soon = m("s", "pre", now + 600, MatchChannel(5, "X"))
        val over = m("o", "post", now - 7000, MatchChannel(5, "X"))
        assertEquals("s", LiveMatchLogic.findMatch(listOf(SportLeague(matches = listOf(over, soon))), listOf(5L), now)?.id)
        assertEquals("o", LiveMatchLogic.findMatch(listOf(SportLeague(matches = listOf(over))), listOf(5L), now)?.id)
        assertNull(LiveMatchLogic.findMatch(listOf(SportLeague(matches = listOf(m("x", "post", now - 4 * 3600, MatchChannel(5, "X"))))), listOf(5L), now))
    }

    // --- the panel and the hidden-score / spoiler rules ---

    @Test fun liveTabHidesEverythingUntilShowScores() {
        val x = m("a", "in", now)
        val hidden = LiveMatchLogic.live(x, show = false)
        assertEquals("? – ?", hidden.score)
        assertTrue(hidden.events.isEmpty())
        assertEquals(ScoreGate.SHOW_SCORES, hidden.gate)
        assertTrue(LiveMatchLogic.stats(x, false).isEmpty())
        val shown = LiveMatchLogic.live(x, show = true)
        assertEquals("2 – 1", shown.score)
        assertEquals(1, shown.events.size)
        assertEquals(ScoreGate.OPEN, shown.gate)
        assertEquals(1, LiveMatchLogic.stats(x, true).size)
        // the clock is no spoiler
        assertEquals("● 67'", hidden.clock.text)
    }

    @Test fun aSpoilerStaysHiddenWithShowScoresOnAndAsksToReveal() {
        val x = m("a", "in", now, spoiler = true)
        val v = LiveMatchLogic.live(x, show = true)
        assertEquals("? – ?", v.score)
        assertTrue(v.events.isEmpty())
        assertEquals(ScoreGate.REVEAL, v.gate)
        assertTrue(LiveMatchLogic.stats(x, true).isEmpty())
        assertEquals(ScoreGate.OPEN, LiveMatchLogic.gate(x.copy(state = "pre"), false))
    }

    @Test fun tableHighlightsBothTeamsAndIsLiveOnlyWhenShown() {
        val rows = listOf(
            TableRow(teamId = "1", team = "PSV", rank = 1, played = 15, won = 12, points = 38, gf = 40, ga = 10, live = TableLive("2-1", "W"), move = 0),
            TableRow(teamId = "9", team = "Feyenoord", rank = 2, played = 14, points = 36),
            TableRow(teamId = "2", team = "Ajax", rank = 3, played = 15, lost = 3, points = 30, gf = 30, ga = 20, live = TableLive("1-2", "L")),
        )
        val t = SportTable(league = "eredivisie", live = true, liveMatches = 1, groups = listOf(TableGroup("", rows), TableGroup("B", listOf(TableRow(teamId = "77")))))
        val x = m("a", "in", now)
        val shown = LiveMatchLogic.table(t, x, true)!!
        assertTrue(shown.live)
        assertEquals(setOf("1", "2"), shown.highlight)
        assertEquals(1, shown.groups.size)                    // only the group with the teams
        assertEquals(38, shown.groups[0].rows.first { it.teamId == "1" }.points)
        val hidden = LiveMatchLogic.table(t, x, false)!!
        assertFalse(hidden.live)
        assertEquals(35, hidden.groups[0].rows.first { it.teamId == "1" }.points)   // as before the match
        // a spoiler match: as before the matches, whatever the setting
        val sp = LiveMatchLogic.table(t, x.copy(spoiler = true), true)!!
        assertFalse(sp.live)
        assertTrue(sp.note!!.contains("recorded"))
        assertNull(LiveMatchLogic.table(null, x, true))
    }

    @Test fun otherMatchesAreLiveWithTheirOwnSpoilerAndAChannel() {
        val cur = m("a", "in", now, MatchChannel(12, "ESPN 1"))
        val o1 = m("b", "in", now, MatchChannel(20, "Ziggo"), MatchChannel(21, "Ziggo 2"))
        val o2 = m("c", "in", now, MatchChannel(30, "beIN"), spoiler = true, mine = true)
        val pre = m("d", "pre", now + 3600, MatchChannel(40, "X"))
        val lines = LiveMatchLogic.others(listOf(SportLeague(matches = listOf(cur, o1, o2, pre))), "a", show = true) { it == 21L }
        assertEquals(listOf("c", "b"), lines.map { it.match.id })   // the followed team's first
        assertEquals("? – ?", lines[0].score)
        assertNull(lines[0].channelId)
        assertEquals("2 – 1", lines[1].score)
        assertEquals(21L, lines[1].channelId)
    }

    @Test fun tabsStepAround() {
        assertEquals(PanelTab.STATS, PanelTab.step(PanelTab.LIVE, 1))
        assertEquals(PanelTab.LINEUPS, PanelTab.step(PanelTab.LIVE, -1))
        assertTrue(PanelTab.TABLE in LiveMatchLogic.tabs(m("a", "in", now)))
        assertFalse(PanelTab.TABLE in LiveMatchLogic.tabs(m("a", "in", now).copy(league = "")))
    }

    // --- the split screen: layouts, selection, sound ---

    @Test fun layoutCyclesThroughTheFourCorners() {
        var s = SplitState()
        val seen = mutableListOf<String>()
        repeat(7) { seen += s.layout.key + (if (s.layout == SplitLayout.PIP) ":" + s.corner.key else ""); s = SplitLogic.cycle(s) }
        assertEquals(listOf("side", "pip:br", "pip:bl", "pip:tl", "pip:tr", "big", "stack"), seen)
        assertEquals(SplitLayout.SIDE, s.layout)
        assertEquals(SplitLayout.STACK, SplitLogic.shown(SplitState(layout = SplitLayout.BIG), portraitPhone = true))
    }

    @Test fun selectingTheSmallOneSwapsAndTakesTheSound() {
        val s = SplitState(layout = SplitLayout.PIP)
        assertEquals(0, s.first)
        val t = SplitLogic.select(s, 1)
        assertTrue(t.swapped)
        assertEquals(1, t.main)
        assertEquals(1, t.first)
        assertEquals(0f to 1f, SplitLogic.volumes(t))
        // side by side: no swap
        val u = SplitLogic.select(SplitState(), 1)
        assertFalse(u.swapped)
        assertEquals(1, u.main)
        // the big one selected: nothing moves
        assertFalse(SplitLogic.select(s, 0).swapped)
        // a phone in portrait shows them stacked: no swap there either
        assertFalse(SplitLogic.select(s, 1, portraitPhone = true).swapped)
        // Back keeps the one with the sound
        assertEquals(1, SplitLogic.keep(t))
    }

    @Test fun soundOneOrBoth() {
        var s = SplitLogic.setSound(SplitState(), SplitSound.SECOND)
        assertEquals(0f to 1f, SplitLogic.volumes(s))
        s = SplitLogic.setSound(s, SplitSound.BOTH)
        assertEquals(.4f to 1f, SplitLogic.volumes(s))
        assertEquals(SplitSound.BOTH, SplitLogic.sound(s))
        s = SplitLogic.switchSound(s)
        assertEquals(1f to .4f, SplitLogic.volumes(s))
        assertEquals(SplitSound.BOTH, SplitLogic.sound(s))
        assertEquals(1f to .1f, SplitLogic.volumes(s.copy(other = 0)))     // never silent with Both
        s = SplitLogic.setSound(s, SplitSound.FIRST)
        assertEquals(1f to 0f, SplitLogic.volumes(s))
    }

    @Test fun settingsPersistPerProfile() {
        val p = SplitPrefs(layout = "pip", corner = "tl", backdrop = "scoreboard", sound = "both", other = 30)
        assertEquals(p, SplitLogic.decode(SplitLogic.encode(p)))
        assertEquals(SplitPrefs(), SplitLogic.decode("not json"))
        assertEquals(SplitPrefs(), SplitLogic.decode(null))
        val s = SplitLogic.fromPrefs(p)
        assertEquals(SplitLayout.PIP, s.layout)
        assertEquals(SplitCorner.TOP_LEFT, s.corner)
        assertEquals(Backdrop.SCOREBOARD, s.backdrop)
        assertTrue(s.both)
        assertEquals(p, SplitLogic.toPrefs(s))
        assertEquals(1, SplitLogic.fromPrefs(SplitPrefs(sound = "2")).main)
        // the sheet changes the running split screen; the places stay
        val running = SplitState(swapped = true, main = 1)
        val after = SplitLogic.applyPrefs(running, SplitPrefs(layout = "big", sound = "both"))
        assertTrue(after.swapped); assertEquals(1, after.main); assertEquals(SplitLayout.BIG, after.layout)
        // a personal setting: another profile has its own
        assertTrue("split_prefs" in Family.PERSONAL)
        assertEquals("p3.split_prefs", Family.key("split_prefs", 3))
        // unknown keys fall back
        assertEquals(SplitLayout.SIDE, SplitLayout.of("zigzag"))
        assertEquals(Backdrop.THEME, Backdrop.of(null))
    }

    @Test fun placesFitTheArea() {
        for (l in SplitLayout.entries) for (c in SplitCorner.entries) {
            val (a, b) = SplitLogic.places(l, c)
            for (p in listOf(a, b)) { assertTrue(p.x >= 0 && p.y >= 0 && p.x + p.w <= 1.0001f && p.y + p.h <= 1.0001f) }
        }
        // side by side on a 16:9 screen: each picture 16:9, bands above and below
        val left = SplitLogic.fit(SplitLogic.places(SplitLayout.SIDE, SplitCorner.TOP_LEFT).first, 1600f, 900f)
        assertEquals(.5f, left.w, .001f)
        assertEquals(.5f, left.h, .001f)
        assertEquals(.25f, left.y, .001f)
        val (_, small) = SplitLogic.places(SplitLayout.PIP, SplitCorner.TOP_LEFT)
        assertTrue(small.x < .1f && small.y < .1f)
        assertFalse(SplitLogic.hasFreeSpace(SplitLayout.PIP, true))
        assertTrue(SplitLogic.hasFreeSpace(SplitLayout.SIDE, true))
        assertFalse(SplitLogic.hasFreeSpace(SplitLayout.STACK, false))
    }

    @Test fun backdropFallsBackToTheTheme() {
        val none = BackdropData(blurSupported = true, hasPicture = false, hasClubs = false, hasScores = false, hasInfo = false)
        assertEquals(Backdrop.THEME, SplitLogic.backdrop(Backdrop.BLUR, none))
        assertEquals(Backdrop.THEME, SplitLogic.backdrop(Backdrop.CLUBS, none))
        assertEquals(Backdrop.THEME, SplitLogic.backdrop(Backdrop.SCOREBOARD, none))
        assertEquals(Backdrop.THEME, SplitLogic.backdrop(Backdrop.INFO, none))
        assertEquals(Backdrop.BLACK, SplitLogic.backdrop(Backdrop.BLACK, none))
        val x = m("a", "in", now)
        val d = SplitLogic.backdropData(x, null, blurSupported = true, hasPicture = true, hasInfo = true)
        for (b in Backdrop.entries) assertEquals(b, SplitLogic.backdrop(b, d))
        assertEquals(Backdrop.THEME, SplitLogic.backdrop(Backdrop.BLUR, d.copy(blurSupported = false)))
        assertEquals(0xFFFF0000L, SplitLogic.clubColours(x).first)
    }

    @Test fun scoreboardAndTickerKeepScoresHidden() {
        val a = m("a", "in", now)
        val b = m("b", "in", now, spoiler = true)
        val hidden = SplitLogic.scoreboard(a, b, show = false)
        assertEquals(2, hidden.size)
        assertTrue(hidden.all { "? – ?" in it })
        val shown = SplitLogic.scoreboard(a, b, show = true)
        assertTrue("2 – 1" in shown[0])
        assertTrue("? – ?" in shown[1])                       // the spoiler stays hidden
        assertTrue(SplitLogic.ticker(a.copy(goals = listOf(uk.berrie.tv.data.SportGoal("home", "39'", "Luuk"))), b, emptyList(), show = false).none { "⚽" in it })
        assertTrue(SplitLogic.ticker(a.copy(goals = listOf(uk.berrie.tv.data.SportGoal("home", "39'", "Luuk"))), null, emptyList(), show = true).any { "Luuk" in it })
        assertEquals(1, SplitLogic.scoreboard(a, a, true).size)
    }

    // --- the status check and the fallback ---

    @Test fun statusCheckBeforeTheSecondScreen() {
        val busy = json.decodeFromString(StreamsStatus.serializer(), """{"total": 2, "in_use": 2, "free": 0, "uses": [
            {"kind": "recording", "channel_id": 31, "channel": "ESPN 1 FHD", "title": "PSV – Ajax", "who": "Twan", "mine": true, "viewers": 1, "since": 1765558800.0},
            {"kind": "live", "channel_id": 12, "channel": "NPO 1", "title": null, "who": null, "mine": false, "viewers": 2, "since": 1765560012.5}]}""")
        val c = StreamsLogic.check(busy, listOf(50L), deviceCannot = false)
        assertTrue(c is SplitCheck.Busy)
        assertEquals("Both streams are in use: ESPN 1 FHD (recording 'PSV – Ajax', Twan), NPO 1 (watching).", (c as SplitCheck.Busy).message)
        // the channel is open already: shared, no slot needed
        assertEquals(SplitCheck.Ok, StreamsLogic.check(busy, listOf(12L), false))
        assertEquals(SplitCheck.Ok, StreamsLogic.check(busy.copy(free = 1, inUse = 1), listOf(50L), false))
        assertTrue(StreamsLogic.check(StreamsStatus(total = 1, inUse = 1), listOf(50L), false) is SplitCheck.OneStream)
        assertTrue(StreamsLogic.check(busy.copy(free = 1), listOf(50L), deviceCannot = true) is SplitCheck.Device)
        assertTrue(StreamsLogic.busyMessage(StreamsStatus(total = 3, uses = listOf(StreamUse("film", 1, "X")))).startsWith("All 3 streams are in use: X (a film)"))
        assertTrue(StreamsLogic.busyMessage(StreamsStatus(total = 1)).startsWith("The stream is in use"))
        assertTrue(StreamsLogic.refused(busy, listOf(50L)))
        assertFalse(StreamsLogic.refused(busy, listOf(12L)))
    }

    @Test fun secondPlayerGivesUpAfterTenSecondsWithoutAPicture() {
        val s = SecondStart(1000)
        assertNull(s.verdict(5000))
        assertTrue(s.verdict(11_000)!!.startsWith("no picture"))
        val ok = SecondStart(1000)
        ok.picture()
        assertNull(ok.verdict(60_000))
        ok.error("late")                                      // an error after the picture is not a start failure
        assertNull(ok.verdict(60_000))
        val bad = SecondStart(1000)
        bad.error("ERROR_CODE_DECODER_INIT_FAILED: MediaCodec")
        assertEquals("ERROR_CODE_DECODER_INIT_FAILED: MediaCodec", bad.verdict(2000))
        assertTrue(SecondStart.deviceError("ERROR_CODE_DECODER_INIT_FAILED: MediaCodec"))
        assertFalse(SecondStart.deviceError("ERROR_CODE_IO_BAD_HTTP_STATUS: 503"))
    }

    @Test fun aTimeoutIsNotRememberedAsADeviceThatCannotPlayTwoVideos() {
        // 12 Dec: the phone played two videos, and after that a slow start was remembered as "this device cannot play
        // two videos" (for ever). A timeout is not the device's fault.
        assertTrue(SecondStart.timedOut("no picture after 10 s"))
        assertFalse(SecondStart.timedOut("ERROR_CODE_DECODER_INIT_FAILED: MediaCodec"))
        assertFalse(SecondStart.timedOut("error 4"))
    }

    @Test fun texts() {
        I18n.lang = "nl"
        assertEquals("Wedstrijdinfo", uk.berrie.tv.data.T("Match info"))
        I18n.lang = "tr"
        assertEquals("Bu cihaz aynı anda iki video oynatamıyor", uk.berrie.tv.data.T("This device cannot play two videos at the same time"))
    }
}
