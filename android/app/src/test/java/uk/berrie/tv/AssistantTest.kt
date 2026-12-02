package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.ApiException
import uk.berrie.tv.data.AskAction
import uk.berrie.tv.data.AskAnswer
import uk.berrie.tv.data.AskEntry
import uk.berrie.tv.data.AskRequest
import uk.berrie.tv.data.AskTurn
import uk.berrie.tv.data.Assistant
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.json

class AssistantTest {
    private val answer = """{"reply": "PSV - Ajax is om 20:00 op ESPN 1.", "model": "gemma4:31b", "actions": [
        {"kind": "record", "program_id": 701, "title": "PSV - Ajax", "channel": "NL: ESPN 1", "start": 1764615600, "end": 1764622800},
        {"kind": "remind", "program_id": 701, "title": "PSV - Ajax", "channel": "NL: ESPN 1", "start": 1764615600.5, "end": 1764622800},
        {"kind": "play", "what": "channel", "id": "12", "title": "NL: NPO 1"},
        {"kind": "play", "what": "film", "id": "p555", "title": "The Godfather", "vod": 555},
        {"kind": "play", "what": "film", "id": "f-9", "title": "Home film"},
        {"kind": "play", "what": "series", "id": "s77", "title": "Baantjer"},
        {"kind": "play", "what": "recording", "id": "31", "title": "Journaal"},
        {"kind": "play", "what": "radio", "id": "4", "title": "Qmusic"},
        {"kind": "future", "title": "?"}]}"""

    @Test fun `the server's answer is read`() {
        val a = json.decodeFromString(AskAnswer.serializer(), answer)
        assertEquals("PSV - Ajax is om 20:00 op ESPN 1.", a.reply)
        assertEquals(9, a.actions.size)
        assertEquals(701L, a.actions[0].programId)
        assertEquals(1764615600.0, a.actions[0].start!!, 0.0)
        assertEquals("12", a.actions[2].id)
        assertEquals(555L, a.actions[3].vod)
    }

    @Test fun `the request carries message, history and lang`() {
        val body = json.encodeToString(AskRequest.serializer(), Assistant.request("  wanneer speelt psv ", emptyList(), "nl"))
        assertEquals("""{"message":"wanneer speelt psv","history":[],"lang":"nl"}""", body)
        assertEquals("en", Assistant.request("x", emptyList(), "de").lang)
    }

    @Test fun `history is the last 4 answered entries as user and assistant pairs`() {
        val log = (1..6).map { AskEntry("q$it", reply = "a$it") } +
            AskEntry("failed", error = "The assistant could not answer right now") + AskEntry("waiting", busy = true)
        // the last 4 entries: q5, q6, failed, waiting -> only q5 and q6 have an answer
        assertEquals(listOf(AskTurn("user", "q5"), AskTurn("assistant", "a5"), AskTurn("user", "q6"), AskTurn("assistant", "a6")),
            Assistant.history(log))
        assertEquals(8, Assistant.history((1..9).map { AskEntry("q$it", reply = "a$it") }).size)
        assertEquals(emptyList<AskTurn>(), Assistant.history(emptyList()))
    }

    @Test fun `the log keeps the last 10 and updates the waiting entry`() {
        var log = (1..10).map { AskEntry("q$it", reply = "a$it") }
        log = Assistant.push(log, AskEntry("new", busy = true, key = 42))
        assertEquals(10, log.size)
        assertEquals("q2", log.first().q)
        log = Assistant.update(log, 42) { Assistant.answered(it, AskAnswer(reply = " Hallo! ")) }
        assertEquals(AskEntry("new", reply = "Hallo!", key = 42), log.last())
        assertFalse(log.last().busy)
    }

    @Test fun `no words and no buttons is no answer, a failure shows the server's message`() {
        val e = AskEntry("hoi", busy = true)
        assertEquals(Assistant.NO_ANSWER, Assistant.answered(e, AskAnswer()).error)
        assertEquals("", Assistant.answered(e, AskAnswer(actions = listOf(AskAction("play", what = "radio", id = "4")))).error)
        val off = ApiException(503, "ASSISTANT_OFF", "The assistant is not set up (website: Admin → Viewers, Ollama Cloud key)")
        assertEquals(off.message, Assistant.failed(e, off).error)
        assertFalse(Assistant.failed(e, off).busy)
        assertEquals(Assistant.FAILED, Assistant.failed(e, IllegalStateException("x")).error)
    }

    @Test fun `stored without the waiting ones and read back`() {
        val acts = listOf(AskAction("record", programId = 701, title = "PSV - Ajax", channel = "ESPN 1", start = 1.0, end = 2.0))
        val log = listOf(AskEntry("hoi", reply = "Hallo!", actions = acts, key = 7), AskEntry("err", error = "nope"), AskEntry("busy", busy = true, key = 9))
        val s = Assistant.serialise(log)
        assertFalse(s.contains("busy"))
        val back = Assistant.parse(s)
        assertEquals(listOf(AskEntry("hoi", reply = "Hallo!", actions = acts), AskEntry("err", error = "nope")), back)
        assertEquals(emptyList<AskEntry>(), Assistant.parse(null))
        assertEquals(emptyList<AskEntry>(), Assistant.parse("not json"))
        // the webOS shape ({q, reply, error, actions}) reads the same
        assertEquals(listOf(AskEntry("x", reply = "y")), Assistant.parse("""[{"q":"x","reply":"y","error":"","actions":[]}]"""))
        assertEquals(10, Assistant.parse(Assistant.serialise((1..15).map { AskEntry("q$it", reply = "a") }))
            .size)
    }

    @Test fun `continue or start new only with an earlier conversation`() {
        val log = listOf(AskEntry("hoi", reply = "Hallo!"), AskEntry("wat is er op tv", reply = "…"))
        assertTrue(Assistant.mustChoose(log, chosen = false))
        assertFalse(Assistant.mustChoose(log, chosen = true))
        assertFalse(Assistant.mustChoose(emptyList(), chosen = false))
        assertEquals("Last question: “wat is er op tv”", Assistant.lastQuestion(log))
    }

    @Test fun `button labels`() {
        val a = json.decodeFromString(AskAnswer.serializer(), answer).actions
        val day = { t: Double -> "Today " + t.toLong() }
        assertEquals("● Record: PSV - Ajax · Today 1764615600", Assistant.label(a[0], day))
        assertEquals("🔔 Remind me: PSV - Ajax · Today 1764615600", Assistant.label(a[1], day))
        assertEquals("▶ NL: NPO 1", Assistant.label(a[2], day))
        assertEquals("▶ Baantjer", Assistant.label(a[5], day))
        assertNull(Assistant.label(a[8], day))
        assertEquals("● Record: X", Assistant.label(AskAction("record", programId = 1, title = "X"), day))
        assertNull(Assistant.label(AskAction("record", title = "no id"), day))
        assertNull(Assistant.label(AskAction("play", what = "podcast", id = "1", title = "?"), day))
    }

    @Test fun `play buttons map to what the player starts`() {
        val a = json.decodeFromString(AskAnswer.serializer(), answer).actions
        assertEquals(CastItem("live", channelId = 12), Assistant.playItem(a[2]))
        assertEquals(CastItem("provider", vod = 555), Assistant.playItem(a[3]))
        assertEquals(CastItem("film", filmId = "f-9"), Assistant.playItem(a[4]))
        assertNull(Assistant.playItem(a[5]))
        assertEquals("s77", Assistant.seriesId(a[5]))
        assertNull(Assistant.seriesId(a[2]))
        assertEquals(CastItem("recording", recordingId = 31), Assistant.playItem(a[6]))
        assertEquals(CastItem("radio", stationId = 4), Assistant.playItem(a[7]))
        assertNull(Assistant.playItem(a[0]))
        assertNull(Assistant.playItem(AskAction("play", what = "channel", id = "abc")))
    }
}
