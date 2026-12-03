package uk.berrie.tv.desktop

import androidx.compose.ui.input.key.Key
import uk.berrie.tv.data.PickVote
import uk.berrie.tv.data.Picks
import uk.berrie.tv.data.PicksState
import uk.berrie.tv.data.TastePage
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.UpdateNotice
import uk.berrie.tv.data.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Berrie picks on the desktop: the keys, the shared round logic, "Because you liked" and the update notice. */
class PicksDesktopTest {
    @Test
    fun `arrows vote and backspace takes back`() {
        assertEquals(PickVote.LIKE, PicksKeys.vote(Key.DirectionRight))
        assertEquals(PickVote.DISLIKE, PicksKeys.vote(Key.DirectionLeft))
        assertEquals(PickVote.UNKNOWN, PicksKeys.vote(Key.DirectionUp))
        assertEquals(PickVote.UNKNOWN, PicksKeys.vote(Key.DirectionDown))
        assertNull(PicksKeys.vote(Key.Enter))
        assertTrue(PicksKeys.undo(Key.Backspace)); assertFalse(PicksKeys.undo(Key.Delete))
    }

    @Test
    fun `a round of two`() {
        val p = json.decodeFromString(TastePage.serializer(), """{"cards": [{"id": 1, "title": "A", "year": "2001", "runtime": 95, "vod": 7},
            {"id": 2, "title": "B"}], "counts": {"like": 0}, "available": true}""")
        var s = PicksState.of(p)
        assertEquals("1 / 2", Picks.counter(s))
        assertEquals("2001 · 1 h 35 min", Picks.facts(s.card!!))
        s = s.vote(PickVote.LIKE).vote(PickVote.UNKNOWN)
        assertTrue(s.roundDone)
        assertEquals(2L, s.undo().card?.id)
        assertEquals(7L, Picks.film(p.cards[0])?.vod)
    }

    @Test
    fun `the row of advice has one title`() {
        val t = json.decodeFromString(Today.serializer(), """{"suggestions": [{"because": "Up", "liked": true, "items": []}]}""")
        assertEquals("Berrie advises to watch this", Picks.rowTitle(t.suggestions[0]))
    }

    @Test
    fun `the update notice comes once per version`() {
        assertTrue(UpdateNotice.due("2026.12.24", "2026.12.23", ""))
        assertFalse(UpdateNotice.due("2026.12.24", "2026.12.23", "2026.12.24"))
        assertFalse(UpdateNotice.due("2026.12.23", "2026.12.24", ""))
    }
}
