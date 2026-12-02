package uk.berrie.tv.desktop

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.VisMode
import uk.berrie.tv.data.Watched
import uk.berrie.tv.data.json
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The radio visualizer's sound, the quality start check and the new settings, without a screen. */
class VizTest {
    private val dir: File = Files.createTempDirectory("tvproxy-viz").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    @Test
    fun `the meter filter is quoted by its length for mpv`() {
        val af = Viz.afOption()
        val len = Regex("^@viz:lavfi=graph=%(\\d+)%").find(af)!!.groupValues[1].toInt()
        assertEquals(Viz.GRAPH, af.substringAfter("%$len%"))
        assertEquals(Viz.GRAPH.toByteArray().size, len)
        assertTrue("astats=metadata=1:reset=1" in Viz.GRAPH)
    }

    @Test
    fun `levels are read from mpv's af-metadata`() {
        assertEquals(0f, Viz.level("-inf"))
        assertEquals(0f, Viz.level(null))
        assertEquals(0f, Viz.level("-80"))
        assertEquals(1f, Viz.level("0"))
        assertEquals(0.5f, Viz.level("-32.5"), 0.001f)
        val meta = JsonObject((1..12).associate { "lavfi.astats.$it.RMS_level" to JsonPrimitive(if (it in 3..4) "-10.0" else "-inf") } +
            ("lavfi.astats.Overall.RMS_level" to JsonPrimitive("-20.0")))
        val lv = Viz.levels(meta)!!
        assertEquals(Viz.BANDS, lv.size)
        assertEquals(1f, lv[0])
        assertEquals(0f, lv[4])
        assertTrue(Viz.audible(lv))
        assertNull(Viz.levels(JsonObject(emptyMap())))
        assertNull(Viz.levels(JsonPrimitive("x")))
        assertFalse(Viz.audible(FloatArray(5)))
        assertFalse(Viz.audible(null))
    }

    @Test
    fun `bars follow the real bands, and move by themselves without sound`() {
        val real = floatArrayOf(1f, 0.5f, 0.2f, 0.1f, 0f)
        val bars = Viz.bands(1.0, real)
        assertEquals(Viz.BARS, bars.size)
        assertTrue(bars.all { it in 0f..1f })
        assertTrue(bars.first() > bars.last(), "bass on the left")
        assertTrue(bars.last() < 0.05f)
        val a = Viz.bands(1.0, null); val b = Viz.bands(1.5, null)
        assertTrue(a.all { it in 0f..1f })
        assertFalse(a.contentEquals(b), "the made-up bars move")
        assertTrue(Viz.wave(2.0, real).all { it in -1f..1f })
        assertTrue(Viz.wave(2.0, null).any { it != 0f })
        assertTrue(Viz.wave(2.0, FloatArray(5)).all { it == 0f }, "silence is a flat line")
    }

    @Test
    fun `bars rise at once and fall slowly`() {
        val shown = floatArrayOf(0f, 1f)
        Viz.smooth(shown, floatArrayOf(0.8f, 0f), fall = 0.1f)
        assertEquals(0.8f, shown[0]); assertEquals(0.9f, shown[1], 0.0001f)
        Viz.smooth(shown, floatArrayOf(0.8f))                 // a shorter target: the rest falls to 0
        assertTrue(shown[1] < 0.9f)
    }

    @Test
    fun `left and right step through the modes round, the remembered mode is read back`() {
        assertEquals(VisMode.WAVE, Viz.step(VisMode.SPECTRUM, 1))
        assertEquals(VisMode.DIMMED, Viz.step(VisMode.SPECTRUM, -1))
        assertEquals(VisMode.SPECTRUM, Viz.step(VisMode.DIMMED, 1))
        assertEquals(VisMode.LYRICS, Viz.step(VisMode.PLASMA, 1))          // the synced lyrics are a mode too
        assertEquals(VisMode.PLASMA, Viz.modeOf("PLASMA"))
        assertEquals(VisMode.SPECTRUM, Viz.modeOf("bars"))
        val (x, y) = Viz.dimSpot(42)
        assertTrue(x in 0f..1f && y in 0f..1f)
        assertEquals(Viz.dimSpot(42), Viz.dimSpot(42))
    }

    @Test
    fun `the colours run from the app's red to its blue`() {
        val (r, g, b) = Viz.mix(0f, bright = false)
        assertEquals(0xe5 / 255f, r, 0.001f); assertEquals(0x25 / 255f, g, 0.001f); assertEquals(0x21 / 255f, b, 0.001f)
        val (r2, g2, b2) = Viz.mix(1f, bright = true)
        assertEquals(0x7f / 255f, r2, 0.001f); assertEquals(0xd3 / 255f, g2, 0.001f); assertEquals(1f, b2, 0.001f)
    }

    @Test
    fun `data before the picture is read from mpv's demuxer cache state`() {
        val st = json.parseToJsonElement("""{"total-bytes": 123456, "fw-bytes": 1000, "raw-input-rate": 50000, "cache-end": 3.2}""")
        assertEquals(123456L, StartData.bytes(st))
        assertTrue(StartData.receiving(st))
        val idle = json.parseToJsonElement("""{"fw-bytes": 0, "raw-input-rate": 0}""")
        assertEquals(0L, StartData.bytes(idle))
        assertFalse(StartData.receiving(idle))
        assertNull(StartData.bytes(null))
        assertFalse(StartData.receiving(null))
    }

    @Test
    fun `the live tab, the watch time and the radio choices are saved`() {
        val store = Store(dir)
        val now = 1_800_000_000.0
        store.update { it.copy(liveTab = "Netherland - Sport", radioTab = "Türkiye", visMode = VisMode.DIMMED.name,
            watch = Favourites.addWatch(emptyMap(), "npo1", 30.0, now)) }
        val back = Store(dir).settings
        assertEquals("Netherland - Sport", back.liveTab)
        assertEquals("Türkiye", back.radioTab)
        assertEquals(VisMode.DIMMED, Viz.modeOf(back.visMode))
        assertEquals(Watched(30.0, now), back.watch["npo1"])
        assertNotNull(back.window)
    }
}
