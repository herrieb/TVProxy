package uk.berrie.tv.desktop

import kotlinx.serialization.json.Json
import uk.berrie.tv.data.Backdrop
import uk.berrie.tv.data.SplitLayout
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SplitPrefs
import uk.berrie.tv.data.SplitState
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The split screen and the info panel on the desktop: settings per profile, the keys in mpv, the 16:9 places. */
class SplitDesktopTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `split settings are per profile, the device failure is the computer's`() {
        val main = DesktopSettings(split = SplitPrefs(layout = "pip", backdrop = "clubs"))
        val v = Personal.view(main, 4)
        assertEquals(SplitPrefs(), v.split)                         // another profile: its own defaults
        val stored = Personal.merge(main, 4, v.copy(split = SplitPrefs(layout = "big", sound = "both"), cannotPlayTwo = true))
        assertEquals("pip", stored.split.layout)                    // the main profile's stays
        assertEquals("big", stored.personal["4"]?.split?.layout)
        assertTrue(stored.cannotPlayTwo)                            // a device setting
        assertEquals("both", Personal.view(stored, 4).split.sound)
        // saved and read back (old settings files without the fields still read)
        val back = json.decodeFromString(DesktopSettings.serializer(), json.encodeToString(DesktopSettings.serializer(), stored))
        assertEquals(stored.split, back.split)
        assertEquals(SplitPrefs(), json.decodeFromString(DesktopSettings.serializer(), "{}").split)
        assertFalse(json.decodeFromString(DesktopSettings.serializer(), "{}").cannotPlayTwo)
    }

    @Test
    fun `the keys of the panel and the split screen work in the video too`() {
        val dir = Files.createTempDirectory("conf").toFile()
        val conf = writeInputConf(dir).readText()
        for (k in listOf("i script-message tvproxy info", "l script-message tvproxy layout", "a script-message tvproxy audio", "TAB script-message tvproxy select"))
            assertTrue(k in conf, k)
        dir.deleteRecursively()
    }

    @Test
    fun `each picture is 16 by 9 inside its place`() {
        val s = SplitState(layout = SplitLayout.BIG)
        val big = SplitLogic.fit(SplitLogic.placeOf(s, SplitLayout.BIG, 0), 1600f, 900f)
        assertEquals(.7f, big.w, .001f)
        assertEquals(.7f, big.h, .001f)                             // 1120 × 630 of 1600 × 900
        val small = SplitLogic.fit(SplitLogic.placeOf(s, SplitLayout.BIG, 1), 1600f, 900f)
        assertTrue(small.x >= .7f)
        // swapped: the second channel in the big place
        assertEquals(big, SplitLogic.fit(SplitLogic.placeOf(s.copy(swapped = true), SplitLayout.BIG, 1), 1600f, 900f))
        assertEquals(Backdrop.THEME, SplitLogic.fromPrefs(SplitPrefs()).backdrop)
    }
}
