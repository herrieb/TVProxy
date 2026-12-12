package uk.berrie.tv.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import uk.berrie.tv.data.ServerWatch.Probe

/** The desktop's server watch: the banner and one notification per outage (data/ServerWatch.kt). */
class ServerWatchDesktopTest {
    @Test fun `banner and notifications follow the outage`() {
        val told = mutableListOf<String>()
        val w = DesktopServerWatch { title, _ -> told += title }
        assertFalse(w.apply(Probe.DOWN, 0.0))
        assertFalse(w.apply(Probe.OFFLINE, 100.0))                 // this computer offline: nothing
        assertTrue(w.apply(Probe.DOWN, 180.0))                      // the second failure: banner + notification
        assertEquals(0.0, w.downSince)
        assertFalse(w.apply(Probe.DOWN, 360.0))                     // still down: no second notification
        assertTrue(w.apply(Probe.UP, 600.0))
        assertNull(w.downSince)
        assertEquals(listOf("Berrie server is not reachable", "Berrie server is back"), told)
    }
}
