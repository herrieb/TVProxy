package uk.berrie.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.PickVote
import uk.berrie.tv.data.Picks
import uk.berrie.tv.data.PicksState
import uk.berrie.tv.data.SuggestionRow
import uk.berrie.tv.data.TasteAnswer
import uk.berrie.tv.data.TasteCard
import uk.berrie.tv.data.TasteCounts
import uk.berrie.tv.data.TastePage
import uk.berrie.tv.data.TasteVote
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.UpdateNotice
import uk.berrie.tv.data.json

/** Berrie picks (app/taste.py; webos/test/picks.test.js) and the update notice. */
class PicksTest {
    @After fun english() { I18n.lang = "en" }

    private val page = """
        {"cards": [
          {"id": 603, "title": "The Matrix", "original_title": "The Matrix", "year": "1999", "overview": "Neo …", "tagline": "Free your mind",
           "genres": ["Action", "Science Fiction"], "runtime": 136, "rating": 8.2, "age": 16, "director": "Lana Wachowski",
           "cast": ["Keanu Reeves", "Carrie-Anne Moss"], "poster": "https://tv/img/a.jpg", "backdrop": "https://tv/img/b.jpg",
           "trailer": "vKQi3bBA1y8", "trailer_url": "https://www.youtube.com/watch?v=vKQi3bBA1y8", "vod": 4411},
          {"id": 13, "title": "Forrest Gump", "year": "1994", "genres": [], "runtime": 0, "rating": 0, "age": null, "cast": [],
           "poster": "", "backdrop": "", "trailer": "", "trailer_url": "", "vod": null, "extra": 1}],
         "counts": {"like": 3, "dislike": 1, "unknown": 2, "total": 6, "ready": false},
         "taste": {"likes": ["Action"], "dislikes": ["Horror"]}, "round": 10, "ready_at": 20, "available": true}
    """.trimIndent()

    @Test fun parsesTheRound() {
        val p = json.decodeFromString(TastePage.serializer(), page)
        assertEquals(2, p.cards.size)
        val m = p.cards[0]
        assertEquals(603L, m.id); assertEquals(136, m.runtime); assertEquals(16, m.age); assertEquals(4411L, m.vod)
        assertEquals("https://www.youtube.com/watch?v=vKQi3bBA1y8", m.trailerUrl)
        assertEquals(listOf("Keanu Reeves", "Carrie-Anne Moss"), m.cast)
        assertNull(p.cards[1].age); assertNull(p.cards[1].vod)
        assertEquals(TasteCounts(like = 3, dislike = 1, unknown = 2, total = 6, ready = false), p.counts)
        assertEquals(listOf("Horror"), p.taste.dislikes)
        assertEquals(20, p.readyAt); assertTrue(p.available)
        assertEquals(TasteCounts(like = 1, total = 1), json.decodeFromString(TasteAnswer.serializer(), """{"counts": {"like": 1, "total": 1}}""").counts)
        assertEquals("""{"vote":"dislike"}""", json.encodeToString(TasteVote.serializer(), TasteVote(PickVote.DISLIKE.key)))
    }

    @Test fun swipeDecision() {
        assertEquals(PickVote.LIKE, Picks.swipe(150f, 20f))
        assertEquals(PickVote.DISLIKE, Picks.swipe(-150f, -40f))
        assertEquals(PickVote.UNKNOWN, Picks.swipe(30f, -150f))
        assertNull(Picks.swipe(60f, 0f))          // not far enough: the card goes back
        assertNull(Picks.swipe(10f, 200f))        // down is no vote
        assertEquals(PickVote.LIKE, Picks.swipe(50f, 0f, threshold = 40f))
        assertEquals(15f, Picks.tilt(1000f)); assertEquals(-15f, Picks.tilt(-1000f)); assertEquals(2f, Picks.tilt(40f))
        assertEquals(listOf("like", "superlike", "dislike", "unknown"), PickVote.entries.map { it.key })
    }

    @Test fun roundVoteAndUndo() {
        var s = PicksState.of(json.decodeFromString(TastePage.serializer(), page))
        assertEquals(603L, s.card?.id); assertEquals("1 / 2", Picks.counter(s))
        s = s.vote(PickVote.LIKE)
        assertEquals(13L, s.card?.id); assertEquals("2 / 2", Picks.counter(s))
        s = s.undo()
        assertEquals(603L, s.card?.id); assertTrue(s.done.isEmpty())
        s = s.vote(PickVote.UNKNOWN).vote(PickVote.DISLIKE)
        assertNull(s.card); assertTrue(s.roundDone)
        assertEquals(s, s.vote(PickVote.LIKE))       // nothing left to vote on
        assertEquals(listOf(603L to PickVote.UNKNOWN, 13L to PickVote.DISLIKE), s.done)
        assertEquals("👍 0   👎 1   🤷 1", Picks.roundScore(s))
        assertFalse(PicksState().roundDone); assertNull(PicksState().card)
        assertNull(PicksState(loading = false, available = false).card)
    }

    @Test fun whyGoesWithTheVote() {
        var s = PicksState.of(json.decodeFromString(TastePage.serializer(), page))
        s = s.type("  Great cast ")
        assertEquals("Great cast", s.noteFor(PickVote.LIKE))
        assertNull(s.noteFor(PickVote.UNKNOWN))                           // no why for "don't know"
        s = s.vote(PickVote.LIKE)
        assertEquals("Great cast", s.notes[603]); assertEquals("", s.draft)  // the next card: an empty field
        assertEquals(Picks.NOTE_MAX, s.type("x".repeat(900)).draft.length)
        s = s.undo()
        assertEquals("Great cast", s.draft); assertNull(s.notes[603])     // undo: the why back in the field
        assertNull(s.type("   ").noteFor(PickVote.DISLIKE))
        assertEquals("""{"vote":"like","note":"Great cast"}""", json.encodeToString(TasteVote.serializer(), TasteVote("like", "Great cast")))
        assertEquals("""{"vote":"like"}""", json.encodeToString(TasteVote.serializer(), TasteVote("like")))
    }

    @Test fun questionRounds() {
        val q = """{"cards": [{"id": -1, "ask": "actor", "key": "31", "title": "Tom Hanks", "overview": "Known for: Big", "poster": ""}],
            "theme": {"kind": "ask", "ask": "actor", "name": "actor", "label": "Which actors do you like?"},
            "steer": {"more": ["Comedy"], "people": ["A", "B", "C", "D", "E"], "languages": ["Korean"], "decades": ["1990s"], "on": true},
            "available": true}"""
        var s = PicksState.of(json.decodeFromString(TastePage.serializer(), q))
        assertEquals("Which actors do you like?", Picks.themeTitle(s.theme))
        assertEquals("actor", s.card?.ask)
        assertNull(s.type("because").noteFor(PickVote.LIKE))                // no why for a question card
        assertEquals("You told Berrie: more Comedy · A, B, C, D +1 · Korean · 1990s", Picks.steerLine(s.steer))
        assertEquals("👍 Yes, more of this", Picks.label(PickVote.LIKE, question = true))
        assertNull(Picks.themeTitle(null))
    }

    @Test fun texts() {
        val p = json.decodeFromString(TastePage.serializer(), page)
        assertEquals("1999 · 2 h 16 min · ★ 8.2 · 16+ · Action, Science Fiction", Picks.facts(p.cards[0]))
        assertEquals("1994", Picks.facts(p.cards[1]))
        assertEquals("⭐ 0  👍 3  👎 1  🤷 2", Picks.soFar(p.counts))
        assertEquals("Berrie knows your taste after 20 likes or dislikes. So far: 4", Picks.known(p.counts, 20))
        assertEquals("Berrie knows your taste: your suggestions on Today use it.", Picks.known(TasteCounts(ready = true), 20))
        assertEquals("Berrie thinks you like: Action", Picks.likesLine(p.taste))
        assertNull(Picks.likesLine(uk.berrie.tv.data.TasteSummary()))
        assertEquals("👍 Like it", Picks.label(PickVote.LIKE))
        I18n.lang = "nl"
        assertEquals("👎 Niet leuk", Picks.label(PickVote.DISLIKE))
        assertEquals("p4411", Picks.film(p.cards[0])?.id); assertEquals(4411L, Picks.film(p.cards[0])?.vod)
        assertNull(Picks.film(p.cards[1]))
    }

    @Test fun theRowOfAdviceHasOneTitle() {
        val t = json.decodeFromString(Today.serializer(),
            """{"suggestions": [{"because": "Dune", "items": []}, {"because": "Arrival", "liked": true, "items": []}]}""")
        assertFalse(t.suggestions[0].liked)
        assertEquals("Berrie advises to watch this", Picks.rowTitle(t.suggestions[0]))
        assertEquals("Berrie advises to watch this", Picks.rowTitle(t.suggestions[1]))
        I18n.lang = "nl"
        assertEquals("Berrie raadt aan om dit te kijken", Picks.rowTitle(SuggestionRow("Arrival", liked = true)))
    }

    @Test fun updateNoticeOncePerVersion() {
        assertTrue(UpdateNotice.due(24, 23, 0))
        assertFalse(UpdateNotice.due(24, 23, 24))     // told already
        assertTrue(UpdateNotice.due(25, 23, 24))      // a newer one again
        assertFalse(UpdateNotice.due(23, 23, 0))      // installed
        assertTrue(UpdateNotice.due("2026.12.24", "2026.12.23", ""))
        assertFalse(UpdateNotice.due("2026.12.24", "2026.12.23", "2026.12.24"))
        assertTrue(UpdateNotice.due("2026.12.25", "2026.12.23", "2026.12.24"))
        assertFalse(UpdateNotice.due("2026.12.23", "2026.12.23", null))
        assertTrue(UpdateNotice.newer("2026.12.10", "2026.12.9"))
    }
}
