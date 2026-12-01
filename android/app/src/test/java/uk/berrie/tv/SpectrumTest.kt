package uk.berrie.tv

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.player.Analyser
import uk.berrie.tv.player.SampleTap
import uk.berrie.tv.player.Spectrum

/** The radio visualizer's sound: the sample tap, the FFT and the bands (player/Spectrum.kt). */
class SpectrumTest {
    private fun sine(bin: Int, n: Int = 2048, amp: Double = 0.8) = FloatArray(n) { (amp * sin(2 * PI * bin * it / n)).toFloat() }

    private fun pcm16(samples: FloatArray, channels: Int): ByteBuffer {
        val b = ByteBuffer.allocate(samples.size * 2 * channels).order(ByteOrder.nativeOrder())
        for (s in samples) repeat(channels) { b.putShort((s * 32767).toInt().toShort()) }
        b.flip()
        return b
    }

    @Test fun fftFindsTheFrequency() {
        val re = sine(64); val im = FloatArray(re.size)
        Spectrum.fft(re, im)
        val mags = FloatArray(re.size / 2) { re[it] * re[it] + im[it] * im[it] }
        assertEquals(64, mags.indices.maxBy { mags[it] })
    }

    @Test fun analyserPeaksAtTheToneAndBandsFollow() {
        val tap = SampleTap()
        tap.format(2, SampleTap.PCM_16BIT)
        val now = 1_000_000L
        tap.write(pcm16(sine(200), 2), now)
        val a = Analyser()
        a.update(tap, 0.0, now)
        assertTrue(a.real)
        assertEquals(200, a.freq.indices.maxBy { a.freq[it] })
        assertTrue(a.freq[200] > 0.5f)
        assertTrue(a.freq[900] < 0.2f)
        val bands = Spectrum.bands(a.freq)
        assertEquals(Spectrum.BARS, bands.size)
        // the loud band is somewhere in the middle (log scale), the treble end stays quiet
        val loud = bands.indices.maxBy { bands[it] }
        assertTrue(loud in 30..47)
        assertTrue(bands[5] < 0.2f)
    }

    @Test fun tapMixesToMonoAndKeepsTheNewest() {
        val tap = SampleTap()
        tap.format(1, SampleTap.PCM_FLOAT)
        val b = ByteBuffer.allocate(3000 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until 3000) b.putFloat(i / 3000f)
        b.flip()
        val pos = b.position()
        tap.write(b, 5000)
        assertEquals(pos, b.position())                 // the buffer goes on to the speaker untouched
        val out = FloatArray(SampleTap.SIZE)
        assertTrue(tap.snapshot(out, 5000))
        assertEquals(2999 / 3000f, out.last(), 1e-6f)
        assertEquals((3000 - SampleTap.SIZE) / 3000f, out.first(), 1e-6f)
        // stereo 16-bit: the two channels are averaged
        tap.format(2, SampleTap.PCM_16BIT)
        val st = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder())
        st.putShort(16384).putShort(0).flip()
        tap.write(st, 5000)
        tap.snapshot(out, 5000)
        assertEquals(0.25f, out.last(), 1e-3f)
    }

    @Test fun noSoundForASecondMeansMadeUpMovement() {
        val tap = SampleTap()
        val out = FloatArray(16)
        assertFalse(tap.snapshot(out, 10_000))           // nothing came yet
        tap.format(1, SampleTap.PCM_16BIT)
        tap.write(pcm16(sine(4, 64), 1), 10_000)
        assertTrue(tap.snapshot(out, 10_500))
        assertFalse(tap.snapshot(out, 11_500))
        val a = Analyser()
        a.update(tap, 3.0, 11_500)
        assertFalse(a.real)
        assertTrue(a.freq.any { it > 0.1f })             // the screen is never dead
        assertTrue(a.freq.all { it in 0f..1f } && a.wave.all { it in -1f..1f })
    }
}
