package uk.berrie.tv.desktop

import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.LineupPlayer
import uk.berrie.tv.data.SportDay
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportTable
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sport on the desktop: the shared data (android data/Sport.kt) and Show scores per profile. */
class SportDesktopTest {
    @Test
    fun `Show scores is kept per profile, hidden by default`() {
        val main = DesktopSettings()
        assertFalse(main.showScores)
        val stored = Personal.merge(main, 7, Personal.view(main, 7).copy(showScores = true))
        assertTrue(Personal.view(stored, 7).showScores)
        assertFalse(Personal.view(stored, 0).showScores)
        assertFalse(Personal.view(stored, 8).showScores)
    }

    @Test
    fun `the endpoints parse and the score stays hidden`() {
        val d = json.decodeFromString(SportDay.serializer(), """{"date": "2026-12-06", "today": "2026-12-06", "days": [{"date": "2026-12-06", "count": 1}],
            "leagues": [{"id": "eredivisie", "name": "Eredivisie", "table": true, "live": 1, "matches": [{"id": "11", "kickoff": 1765040000, "state": "in",
            "clock": "67'", "home": {"name": "Ajax", "score": 2}, "away": {"name": "PSV", "score": 1}, "channels": [], "program_id": 7, "recording": null}]}]}""")
        val m = d.leagues[0].matches[0]
        assertEquals("? – ?", SportLogic.scoreText(m, false)); assertEquals("2 – 1", SportLogic.scoreText(m, true))
        assertEquals("Today · 1", SportLogic.dayChip(d.days[0], d.today))
        val t = json.decodeFromString(SportTable.serializer(), """{"league": "eredivisie", "live": true, "live_matches": 1, "groups": [{"name": "", "rows": [
            {"team": "Ajax", "rank": 1, "move": 1, "played": 2, "won": 2, "points": 6, "gf": 4, "ga": 1, "live": {"score": "2-1", "result": "W"}},
            {"team": "PSV", "rank": 2, "move": -1, "played": 2, "won": 2, "points": 6, "gf": 5, "ga": 0}]}]}""")
        assertEquals(listOf("PSV", "Ajax"), SportLogic.tableAsShown(t.groups[0].rows, false).map { it.team })
        val p = json.decodeFromString(SportMatch.serializer(), """{"id": "11", "state": "post", "home": {"name": "Ajax", "score": 2}, "away": {"name": "PSV", "score": 1},
            "has_table": true, "details": {"events": [{"minute": "9'", "kind": "goal", "team": "home", "player": "X"}]}}""")
        assertTrue(p.hasTable); assertTrue(SportLogic.hiddenNote(p, false)!!.startsWith("Hidden"))
        assertEquals(listOf(1, 4, 4, 2), SportLogic.formationRows("", (1..11).map { LineupPlayer(name = "P$it", place = it) }).map { it.size })
        // Record marks the match of Today's games at once
        val today = Today(games = d.leagues)
        assertEquals(5L, TodayEdit.mark(today, 7, ItemRecording(5, "planned")).games!![0].matches[0].recording?.id)
        assertNull(TodayEdit.mark(Today(), 7, null).games)
    }
}
