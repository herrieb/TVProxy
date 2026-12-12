package uk.berrie.tv.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import uk.berrie.tv.data.GoalList
import uk.berrie.tv.data.GoalLogic
import uk.berrie.tv.data.ReviewLogic
import uk.berrie.tv.data.ReviewModel
import uk.berrie.tv.data.ReviewPart
import uk.berrie.tv.data.SportPrefs
import uk.berrie.tv.data.SportTable
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.WeeklyPick
import uk.berrie.tv.data.YearReview
import uk.berrie.tv.data.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 12 Dec on the desktop: the shared goal alerts, my teams, no spoilers, the pick of the week and the review. */
class Dec12DesktopTest {
    @Test
    fun `goal banner follows the hidden, spoiler and shown rules`() {
        val g = json.decodeFromString<GoalList>("""{"now": 10, "goal_alerts": "all", "goals": [{"id": 1, "match_id": "9", "minute": "63'", "player": "Luuk de Jong",
            "home": {"name": "PSV"}, "away": {"name": "Ajax"}, "home_score": 2, "away_score": 1, "spoiler": false}]}""").goals.single()
        assertEquals("⚽ Goal in PSV – Ajax", GoalLogic.banner(g, showScores = false))
        assertEquals("⚽ 2–1 · 63' Luuk de Jong · PSV – Ajax", GoalLogic.banner(g, showScores = true))
        assertEquals("⚽ Goal in PSV – Ajax", GoalLogic.banner(g.copy(spoiler = true), showScores = true))
    }

    @Test
    fun `my teams reorder is the recording priority`() {
        val p = json.decodeFromString<SportPrefs>("""{"goal_alerts": "teams", "can_record": true, "teams": [{"team_id": "1", "name": "A", "record": true}, {"team_id": "2", "name": "B"}]}""")
        val moved = GoalLogic.move(p.teams, 1, 0)
        assertEquals(listOf("2", "1"), GoalLogic.body(moved).map { it.teamId })
        assertTrue(GoalLogic.body(moved)[1].record)
    }

    @Test
    fun `a spoiler table is shown as before the matches`() {
        val t = json.decodeFromString<SportTable>("""{"league": "x", "live": true, "live_matches": 1, "spoiler": true, "groups": []}""")
        assertFalse(uk.berrie.tv.data.SportLogic.showLiveTable(t, show = true))
        assertEquals("You recorded a match in this table and have not watched it yet", uk.berrie.tv.data.SportLogic.tableNote(t, true))
    }

    @Test
    fun `the weekly pick after Not for me replaces Today's of the same week`() {
        val model = ReviewModel(CoroutineScope(Dispatchers.Unconfined), { null }, { "en" }, {})
        val today = json.decodeFromString<Today>("""{"date": "2026-12-12", "weekly_pick": {"week": "2026-W50", "film": {"title": "Heat", "year": "1995", "vod_id": 5}}}""")
        assertEquals("Heat", model.pick(today.weeklyPick)?.film?.title)
        assertNull(model.pick(WeeklyPick("2026-W50", null)))
        assertEquals("p5", ReviewLogic.film(today.weeklyPick!!.film!!)?.id)
    }

    @Test
    fun `the review leaves out the missing sections`() {
        val r = json.decodeFromString<YearReview>("""{"year": 2026, "hours_total": 3.5, "by_month": [0,0,0,0,0,0,0,0,0,0,1.5,2], "films": {"count": 1, "hours": 2},
            "tv": null, "series": null, "recordings": null, "radio": null, "sport": null, "berrie": null, "facts": []}""")
        assertEquals(listOf(ReviewPart.HEADLINE, ReviewPart.FILMS), ReviewLogic.parts(r))
        assertEquals(1f, ReviewLogic.monthBars(r.byMonth)[11])
    }
}
