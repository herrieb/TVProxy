package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.ServerWatch
import uk.berrie.tv.data.ServerWatch.Event
import uk.berrie.tv.data.ServerWatch.Probe
import uk.berrie.tv.data.ServerWatch.State

/** "Berrie server is not reachable" (data/ServerWatch.kt): the state machine of the 15-minute check. */
class ServerWatchTest {
    private fun run(vararg checks: Pair<Probe, Double>): List<Event?> {
        var s = State()
        return checks.map { (p, t) -> ServerWatch.step(s, p, t).also { s = it.first }.second }
    }

    @Test fun `up stays quiet`() {
        assertEquals(listOf(null, null, null), run(Probe.UP to 0.0, Probe.UP to 900.0, Probe.UP to 1800.0))
    }

    @Test fun `two down checks in a row alert once, then back with the minutes`() {
        val ev = run(Probe.UP to 0.0, Probe.DOWN to 900.0, Probe.DOWN to 1800.0, Probe.DOWN to 2700.0, Probe.DOWN to 3600.0, Probe.UP to 4500.0)
        assertEquals(listOf(null, null, Event.Down(900.0), null, null, Event.Back(60)), ev)
    }

    @Test fun `one failed check is not an outage`() {
        assertEquals(listOf(null, null, null, null), run(Probe.DOWN to 0.0, Probe.UP to 900.0, Probe.DOWN to 1800.0, Probe.UP to 2700.0))
    }

    @Test fun `the phone offline counts for nothing`() {
        // offline between two failures: still in a row; offline alone never alerts
        assertEquals(listOf(null, null, Event.Down(0.0)), run(Probe.DOWN to 0.0, Probe.OFFLINE to 900.0, Probe.DOWN to 1800.0))
        assertEquals(listOf(null, null, null), run(Probe.OFFLINE to 0.0, Probe.OFFLINE to 900.0, Probe.OFFLINE to 1800.0))
        // offline during an outage: no second alert, and no "back" until the server answers
        assertEquals(listOf(null, Event.Down(0.0), null, null, Event.Back(45)),
            run(Probe.DOWN to 0.0, Probe.DOWN to 900.0, Probe.OFFLINE to 1800.0, Probe.DOWN to 2000.0, Probe.UP to 2700.0))
    }

    @Test fun `a new outage alerts again`() {
        val ev = run(Probe.DOWN to 0.0, Probe.DOWN to 900.0, Probe.UP to 1800.0, Probe.DOWN to 2700.0, Probe.DOWN to 3600.0)
        assertEquals(listOf(null, Event.Down(0.0), Event.Back(30), null, Event.Down(2700.0)), ev)
    }

    @Test fun `the state after up is clean, minutes at least one, http codes`() {
        val (s, e) = ServerWatch.step(State(3, 10.0, true), Probe.UP, 20.0)
        assertEquals(State(), s)
        assertEquals(Event.Back(1), e)
        assertNull(ServerWatch.step(State(), Probe.UP, 0.0).second)
        assertTrue(ServerWatch.upByStatus(200) && ServerWatch.upByStatus(401) && ServerWatch.upByStatus(404))
        assertTrue(!ServerWatch.upByStatus(502) && !ServerWatch.upByStatus(530) && !ServerWatch.upByStatus(503))
        assertEquals("Berrie server is not reachable since 14:05", ServerWatch.downText("14:05"))
        assertEquals("Berrie server is back (down for 12 min)", ServerWatch.backText(12))
    }
}
