package uk.berrie.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.Rate
import uk.berrie.tv.data.RateAsk
import uk.berrie.tv.data.RatingBody
import uk.berrie.tv.data.RatingList
import uk.berrie.tv.data.RatingsModel
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.json

/** Rate after watching (app/ratings.py). */
class RateTest {
    @Test fun whatIsAskedAbout() {
        val f = Film(id = "p12", kind = "provider", title = "Heat", year = "1995")
        assertEquals(RateAsk("film", "p12", "Heat", "1995"), Rate.ofFilm(f, episode = false))
        assertNull(Rate.ofFilm(f, episode = true))                       // episodes are not asked about
        assertEquals("recording:7", Rate.ofRecording(Recording(id = 7, title = "Journaal", start = 0.0, end = 1.0)).key)
    }

    @Test fun finished() {
        assertTrue(Rate.finished(10.0, 0.0, ended = true))
        assertTrue(Rate.finished(95.0, 100.0, ended = false))
        assertFalse(Rate.finished(90.0, 100.0, ended = false))
        assertFalse(Rate.finished(90.0, 0.0, ended = false))
    }

    @Test fun body() {
        assertEquals("""{"vote":"like","note":"Great","title":"Heat","year":"1995"}""",
            json.encodeToString(RatingBody.serializer(), RatingBody("like", "Great", "Heat", "1995")))
        val l = json.decodeFromString(RatingList.serializer(), """{"items":[{"kind":"film","item":"p12","vote":"skip","at":1.5}]}""")
        assertEquals("skip", l.items[0].vote)
    }

    @Test fun notAskedBeforeTheAnswersAreKnown() {
        val m = RatingsModel(CoroutineScope(Dispatchers.Unconfined), { null }, {})
        assertFalse(m.shouldAsk(RateAsk("film", "p1", "X")))
        assertFalse(m.shouldAsk(null))
    }
}
