package uk.berrie.tv.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// The sound of the radio visualizer (Android TV), the same as webos/app/js/visualizer.js: the
// samples the player sends to the speaker (a TeeAudioProcessor in the audio sink, so no
// microphone or "record audio" permission), an FFT like the Web Audio AnalyserNode, 48 bands
// on a log scale, and a made-up "dance" when there is no sound data. No Android in here.

/** The last [SIZE] samples played (mono, -1..1), written on the audio thread, read per frame. */
class SampleTap {
    private val ring = FloatArray(SIZE)
    private var pos = 0
    private var channels = 2
    private var encoding = PCM_16BIT
    @Volatile private var lastAt = 0L

    /** The format of the buffers that follow (TeeAudioProcessor.AudioBufferSink.flush). */
    fun format(channelCount: Int, encoding: Int) = synchronized(ring) {
        channels = channelCount.coerceAtLeast(1)
        this.encoding = encoding
    }

    /** Takes the samples of [buffer] (16-bit or float PCM, interleaved) without moving its position. */
    fun write(buffer: ByteBuffer, now: Long = System.currentTimeMillis()) {
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        synchronized(ring) {
            val bytes = when (encoding) { PCM_16BIT -> 2; PCM_FLOAT -> 4; else -> return }
            val frame = bytes * channels
            var i = b.position()
            while (i + frame <= b.limit()) {
                var sum = 0f
                for (c in 0 until channels) {
                    sum += if (bytes == 2) b.getShort(i + c * 2) / 32768f else b.getFloat(i + c * 4)
                }
                ring[pos] = sum / channels
                pos = (pos + 1) % SIZE
                i += frame
            }
            lastAt = now
        }
    }

    /** The newest samples in order into [out] (its size ≤ [SIZE]); false when no sound came for a second. */
    fun snapshot(out: FloatArray, now: Long = System.currentTimeMillis()): Boolean {
        if (now - lastAt > 1000) return false
        synchronized(ring) {
            val n = min(out.size, SIZE)
            var j = (pos - n + SIZE) % SIZE
            for (i in 0 until n) { out[i] = ring[j]; j = (j + 1) % SIZE }
        }
        return true
    }

    fun clear() = synchronized(ring) { ring.fill(0f); lastAt = 0L }

    companion object {
        const val SIZE = 2048
        /** androidx.media3.common.C.ENCODING_PCM_16BIT / ENCODING_PCM_FLOAT. */
        const val PCM_16BIT = 2
        const val PCM_FLOAT = 4
    }
}

/**
 * The spectrum and the wave of the sound now, like the Web Audio AnalyserNode (fftSize 2048,
 * smoothing 0.78, -100..-30 dB): [freq] 0..1 per FFT bin, [wave] -1..1; made up when the
 * tap has no sound (the screen is never dead).
 */
class Analyser(val size: Int = SampleTap.SIZE) {
    val freq = FloatArray(size / 2)
    val wave = FloatArray(size)
    /** True while [freq]/[wave] come from the real sound. */
    var real = false
        private set
    private val smooth = FloatArray(size / 2)
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }

    /** [t] is the time in seconds (for the made-up movement). */
    fun update(tap: SampleTap?, t: Double, now: Long = System.currentTimeMillis()) {
        real = tap != null && tap.snapshot(wave, now)
        if (real) analyse() else Spectrum.fake(t, freq, wave)
    }

    private fun analyse() {
        for (i in 0 until size) { re[i] = wave[i] * window[i]; im[i] = 0f }
        Spectrum.fft(re, im)
        for (k in 0 until size / 2) {
            val mag = sqrt(re[k] * re[k] + im[k] * im[k]) / size
            smooth[k] = SMOOTHING * smooth[k] + (1 - SMOOTHING) * mag
            val db = if (smooth[k] > 0f) 20 * log10(smooth[k]) else MIN_DB
            freq[k] = ((db - MIN_DB) / (MAX_DB - MIN_DB)).coerceIn(0f, 1f)
        }
    }

    companion object {
        const val SMOOTHING = 0.78f
        const val MIN_DB = -100f
        const val MAX_DB = -30f
    }
}

object Spectrum {
    const val BARS = 48

    /** In-place radix-2 FFT; the size must be a power of two. */
    fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        require(n == im.size && n > 0 && n and (n - 1) == 0) { "FFT size must be a power of two" }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** [bars] bands on a log scale (bass on the left, like Winamp): the loudest bin of each, 0..1. */
    fun bands(freq: FloatArray, bars: Int = BARS, out: FloatArray = FloatArray(bars)): FloatArray {
        val n = freq.size
        for (b in 0 until bars) {
            val lo = floor((n * 0.7).pow(b.toDouble() / bars)).toInt()
            val hi = max(lo + 1, floor((n * 0.7).pow((b + 1).toDouble() / bars)).toInt())
            var m = 0f
            var i = lo
            while (i < hi && i < n) { if (freq[i] > m) m = freq[i]; i++ }
            out[b] = m
        }
        return out
    }

    /** The made-up sound of visualizer.js: smooth noise that still "dances" (~120 bpm). */
    fun fake(t: Double, freq: FloatArray, wave: FloatArray) {
        val beat = max(0.0, sin(t * 7.5)).pow(6)
        for (i in freq.indices) {
            val x = i.toDouble() / freq.size
            val v = 170 * exp(-x * 3.2) * (0.55 + 0.45 * sin(t * 2.1 + i * 0.09) * sin(t * 0.7 + i * 0.013))
            freq[i] = ((v + beat * 80 * exp(-x * 8) + 20 * sin(t * 9 + i)).coerceIn(0.0, 255.0) / 255).toFloat()
        }
        for (i in wave.indices) {
            wave[i] = ((60 * sin(i * 0.02 + t * 6) * sin(i * 0.0031 + t) + 25 * beat * sin(i * 0.11)) / 128).toFloat()
        }
    }
}
