package uk.berrie.tv.desktop

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.berrie.tv.data.VisMode
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * The radio visualizer's sound, without a screen (tested in VizTest). Like the webOS app
 * (webos/app/js/visualizer.js): real sound when there is some, else made-up movement, so the
 * screen is never dead.
 *
 * The real sound comes from mpv: an audio filter ([GRAPH]) splits the sound into 5 bands (bass
 * to treble), measures each with FFmpeg's astats and passes the sound on unchanged; mpv shows the
 * measurements in the property `af-metadata/viz`, which the app reads 20 times a second.
 */
object Viz {
    /** Bands measured by [GRAPH], bass to treble. */
    const val BANDS = 5
    const val BARS = 48

    /**
     * stereo -> the sound + 5 filtered copies side by side (12 channels) -> astats (per channel,
     * per audio frame) -> the first 2 channels again. Channels 3/4 = bass ... 11/12 = treble.
     */
    const val GRAPH = "aformat=channel_layouts=stereo,asplit=6[a][b0][b1][b2][b3][b4];" +
        "[b0]lowpass=f=150[l0];[b1]bandpass=f=400:width_type=o:w=1.5[l1];[b2]bandpass=f=1500:width_type=o:w=1.5[l2];" +
        "[b3]bandpass=f=4000:width_type=o:w=1.5[l3];[b4]highpass=f=8000[l4];" +
        "[a][l0][l1][l2][l3][l4]amerge=inputs=6,astats=metadata=1:reset=1,pan=stereo|c0=c0|c1=c1"

    /** mpv's `af` value: the graph quoted by its length in bytes (it holds ':', ',', '[' and '|'). */
    fun afOption(): String = "@viz:lavfi=graph=%${GRAPH.toByteArray(Charsets.UTF_8).size}%$GRAPH"

    /** A level in dB ("-23.9", "-inf") as 0..1: [floor] dB and below is 0, [floor] + 45 dB is 1. */
    fun level(db: String?, floor: Double = -55.0): Float {
        val d = db?.trim()?.toDoubleOrNull() ?: return 0f
        if (d.isNaN()) return 0f
        return ((d - floor) / 45.0).coerceIn(0.0, 1.0).toFloat()
    }

    /** The 5 band levels (0..1) from mpv's `af-metadata/viz`; null when the meter gives nothing. */
    fun levels(meta: JsonElement?): FloatArray? {
        val o = meta as? JsonObject ?: return null
        fun db(ch: Int) = (o["lavfi.astats.$ch.RMS_level"] as? JsonPrimitive)?.content
        if (db(3) == null) return null
        // the band-pass copies carry less energy than the whole sound: a lower floor for them
        return FloatArray(BANDS) { b -> level(db(3 + b * 2), if (b == 0) -55.0 else -62.0) }
    }

    /** True when [levels] hold sound (not silence or a station that has not started yet). */
    fun audible(levels: FloatArray?): Boolean = levels != null && levels.any { it > 0.02f }

    private fun beat(t: Double) = max(0.0, sin(t * 7.5)).pow(6)      // ~ 120 bpm

    /**
     * [n] bars 0..1, bass on the left: from the measured band levels ([real], interpolated, with
     * a little ripple so neighbouring bars differ), or made up from the time [t] in seconds.
     */
    fun bands(t: Double, real: FloatArray?, n: Int = BARS): FloatArray = FloatArray(n) { b ->
        val x = b.toDouble() / (n - 1).coerceAtLeast(1)
        if (real != null && real.size >= 2) {
            val pos = x * (real.size - 1)
            val i = pos.toInt().coerceAtMost(real.size - 2)
            val f = pos - i
            val v = real[i] * (1 - f) + real[i + 1] * f
            (v * (0.86 + 0.14 * sin(t * 9 + b * 1.7))).toFloat().coerceIn(0f, 1f)
        } else {
            val v = 170 * exp(-x * 3.2) * (0.55 + 0.45 * sin(t * 2.1 + b * 1.9) * sin(t * 0.7 + b * 0.3)) +
                beat(t) * 80 * exp(-x * 8) + 20 * sin(t * 9 + b)
            (v / 255).toFloat().coerceIn(0f, 1f)
        }
    }

    /** A wave of [n] points -1..1: sines weighted by the band levels, or made up. */
    fun wave(t: Double, real: FloatArray?, n: Int = 256): FloatArray = FloatArray(n) { i ->
        val x = i.toDouble()
        if (real != null && real.isNotEmpty()) {
            var y = 0.0
            for (k in real.indices) y += real[k] * sin(x * (0.025 * (k + 1).toDouble().pow(1.6)) + t * (4 + k * 3)) / (1 + k * 0.35)
            (y / 2.2).toFloat().coerceIn(-1f, 1f)
        } else {
            ((60 * sin(x * 0.04 + t * 6) * sin(x * 0.0062 + t) + 25 * beat(t) * sin(x * 0.22)) / 128).toFloat().coerceIn(-1f, 1f)
        }
    }

    /** Bars that rise at once and fall slowly (as a meter does): [shown] is updated in place. */
    fun smooth(shown: FloatArray, target: FloatArray, fall: Float = 0.06f) {
        for (i in shown.indices) {
            val t = target.getOrElse(i) { 0f }
            shown[i] = if (t >= shown[i]) t else max(t, shown[i] - fall)
        }
    }

    /** The mode left (-1) or right (+1) of [mode], round. */
    fun step(mode: VisMode, step: Int): VisMode {
        val all = VisMode.entries.filter { it != VisMode.LYRICS }     // (lyrics: not on the desktop yet)
        return all[((all.indexOf(mode) + step) % all.size + all.size) % all.size]
    }

    /** The remembered mode (a name from the settings); Spectrum when unknown. */
    fun modeOf(name: String): VisMode = VisMode.entries.firstOrNull { it.name == name } ?: VisMode.SPECTRUM

    /** The colour between red (0) and blue (1) as r, g, b 0..1: [bright] the light tints. */
    fun mix(k: Float, bright: Boolean): Triple<Float, Float, Float> {
        val (r1, g1, b1) = if (bright) Triple(0xff, 0x6b, 0x5e) else Triple(0xe5, 0x25, 0x21)
        val (r2, g2, b2) = if (bright) Triple(0x7f, 0xd3, 0xff) else Triple(0x04, 0x9c, 0xd8)
        val c = k.coerceIn(0f, 1f)
        return Triple((r1 * (1 - c) + r2 * c) / 255f, (g1 * (1 - c) + g2 * c) / 255f, (b1 * (1 - c) + b2 * c) / 255f)
    }

    /** Dimmed: a new spot (fractions 0..1 of the free room) every 30 s, against burn-in. */
    fun dimSpot(seed: Long): Pair<Float, Float> {
        val r = java.util.Random(seed)
        return r.nextFloat() to r.nextFloat()
    }

    const val TWO_PI = (2 * PI).toFloat()
}
