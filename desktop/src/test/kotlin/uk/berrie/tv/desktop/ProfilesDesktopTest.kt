package uk.berrie.tv.desktop

import uk.berrie.tv.data.RecentItem
import uk.berrie.tv.data.Watched
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Family profiles on the desktop: each profile its own personal settings (Store.kt Personal), the kids navigation. */
class ProfilesDesktopTest {
    private val main = DesktopSettings(theme = "dark", lastChannel = "npo1", visMode = "WAVE", recent = listOf(RecentItem("live", "npo1", 1.0)))

    @Test
    fun `the main profile sees the settings as they are`() {
        assertEquals(main, Personal.view(main, 0))
        val changed = main.copy(lastChannel = "rtl4")
        assertEquals(changed, Personal.merge(main, 0, changed))
    }

    @Test
    fun `another profile starts with its own defaults and the device settings`() {
        val v = Personal.view(main, 7)
        assertEquals("dark", v.theme)                 // the device's
        assertEquals("", v.lastChannel)               // its own (nothing yet)
        assertEquals("SPECTRUM", v.visMode)
        assertTrue(v.recent.isEmpty())
    }

    @Test
    fun `a change of another profile stays its own, a device change is everyone's`() {
        val v = Personal.view(main, 7)
        val stored = Personal.merge(main, 7, v.copy(lastChannel = "kika", theme = "light", watch = mapOf("kika" to Watched(5.0, 1.0))))
        assertEquals("npo1", stored.lastChannel)       // the main profile's is kept
        assertEquals("WAVE", stored.visMode)
        assertEquals("light", stored.theme)            // the device setting changed
        assertEquals("kika", stored.personal["7"]?.lastChannel)
        val again = Personal.view(stored, 7)
        assertEquals("kika", again.lastChannel)
        assertEquals(5.0, again.watch["kika"]?.s)
        assertEquals("npo1", Personal.view(stored, 0).lastChannel)
        assertEquals("light", Personal.view(stored, 0).theme)
        assertFalse("7" in Personal.forget(stored, 7).personal)
    }

    @Test
    fun `the settings file keeps every profile's own lists`() {
        val dir = java.nio.file.Files.createTempDirectory("tvproxy-store").toFile()
        try {
            val store = Store(dir)
            store.update { Personal.merge(it, 0, it.copy(recent = listOf(RecentItem("radio", "5", 2.0)), toldEpisodes = listOf("p1"))) }
            store.update { s -> Personal.merge(s, 3, Personal.view(s, 3).copy(
                watchHours = uk.berrie.tv.data.TodayFor.addHourWatch(emptyMap(), "kika", 600.0, 1_000_000.0),
                askLog = listOf(uk.berrie.tv.data.AskEntry("What is on?", reply = "Nijntje", busy = false)), lang = "nl")) }
            val again = Store(dir).settings
            assertEquals("5", again.recent.single().id)
            assertEquals(listOf("p1"), again.toldEpisodes)
            val kid = Personal.view(again, 3)
            assertTrue(kid.recent.isEmpty())
            assertEquals("Nijntje", kid.askLog.single().reply)
            assertEquals("nl", kid.lang)
            assertEquals(600.0, kid.watchHours["kika"]?.h?.sum())
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `a kids profile has no recordings, adult or settings`() {
        assertEquals(listOf("today", "search", "live", "guide", "films", "radio", "ask", "picks", "sport"), Nav.sections(true, kid = true))
        assertEquals(Nav.TODAY, Nav.shown(Nav.SETTINGS, true, kid = true))
        assertEquals(Nav.SETTINGS, Nav.shown(Nav.SETTINGS, true, kid = false))
    }
}
