package uk.berrie.tv.ui.tv

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import uk.berrie.tv.data.VisMode
import uk.berrie.tv.player.Analyser
import uk.berrie.tv.player.SampleTap
import uk.berrie.tv.player.Spectrum
import androidx.compose.ui.graphics.Canvas as BitmapCanvas

// The radio visualizer of webos/app/js/visualizer.js in Compose, in the app's colours: the red
// (#e52521 / #ff6b5e) and the blue (#049cd8 / #7fd3ff) on the dark background (#0d1220).

private val Dark = Color(0xFF0D1220)
private val Red = Color(0xFFE52521)
private val RedLight = Color(0xFFFF6B5E)
private val Blue = Color(0xFF049CD8)
private val BlueLight = Color(0xFF7FD3FF)
private val Cap = Color(0xD9E6E9F0)

/** Everything a mode keeps from frame to frame. */
private class VisState {
    val analyser = Analyser()
    val bands = FloatArray(Spectrum.BARS)
    val peaks = FloatArray(Spectrum.BARS)
    /** Wave: the last few waves, drawn fainter (the trails). */
    val trail = ArrayDeque<FloatArray>()
    /** Plasma: the feedback picture, drawn small and scaled up. */
    var front: ImageBitmap? = null
    var back: ImageBitmap? = null
    val t0 = System.currentTimeMillis()
    fun t() = (System.currentTimeMillis() - t0) / 1000.0
}

/**
 * The visualizer for [mode] (Lyrics: a darker plasma under the words; Dimmed draws only black: the player puts the logo and the song on
 * it). [tap] has the samples played: real sound when it has some, else made-up movement.
 */
@Composable
fun Visualizer(mode: VisMode, tap: SampleTap, modifier: Modifier = Modifier) {
    val vs = remember { VisState() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(mode) {
        vs.peaks.fill(0f); vs.trail.clear(); vs.front = null; vs.back = null
        if (mode == VisMode.DIMMED) return@LaunchedEffect
        while (true) {
            withFrameMillis { ms ->
                vs.analyser.update(tap, vs.t())
                Spectrum.bands(vs.analyser.freq, Spectrum.BARS, vs.bands)
                frame = ms
            }
        }
    }
    Canvas(modifier) {
        @Suppress("UNUSED_VARIABLE") val f = frame          // read: a new frame redraws
        when (mode) {
            VisMode.SPECTRUM -> drawBars(vs)
            VisMode.WAVE -> drawWave(vs)
            VisMode.PLASMA -> drawPlasma(vs)
            VisMode.LYRICS -> { drawPlasma(vs); drawRect(Color.Black.copy(alpha = .45f)) }   // the words go over it (RadioActivity)
            VisMode.DIMMED -> drawRect(Color.Black)
        }
    }
}

private fun mix(k: Float, a: Color, b: Color) = lerp(a, b, k.coerceIn(0f, 1f))

/** Spectrum: 48 bars, red (bass) to blue (treble), falling peak caps and a mirror on the floor. */
private fun DrawScope.drawBars(vs: VisState) {
    drawRect(Dark)
    val w = size.width; val h = size.height
    val n = Spectrum.BARS
    val gap = w * 0.004f
    val bw = (w * 0.92f) / n - gap
    val left = w * 0.04f
    val base = h * 0.66f; val top = h * 0.08f
    val radius = CornerRadius(bw * 0.25f)
    for (b in 0 until n) {
        val bh = max(4f, vs.bands[b] * (base - top))
        val x = left + b * (bw + gap)
        val k = b / (n - 1f)
        val brush = Brush.verticalGradient(listOf(mix(k, RedLight, BlueLight), mix(k, Red, Blue).copy(alpha = .35f)), startY = base - bh, endY = base)
        drawRoundRect(brush, Offset(x, base - bh), Size(bw, bh), radius)
        // the mirror on the floor
        val mh = bh * 0.35f
        drawRect(Brush.verticalGradient(listOf(mix(k, Red, Blue).copy(alpha = .22f), Color.Transparent), startY = base + 4, endY = base + 4 + mh),
            Offset(x, base + 4), Size(bw, mh))
        // the peak caps fall slowly
        vs.peaks[b] = max(vs.peaks[b] - h * 0.002f, bh)
        drawRect(Cap, Offset(x, base - vs.peaks[b] - h * 0.009f), Size(bw, h * 0.003f))
    }
}

/** Wave: the sound wave, red to blue, with a glow and fading trails over faint lines. */
private fun DrawScope.drawWave(vs: VisState) {
    drawRect(Dark)
    val w = size.width; val h = size.height
    for (g in 1 until 8) drawLine(BlueLight.copy(alpha = .08f), Offset(0f, g * h / 8), Offset(w, g * h / 8), 1f)
    val wave = vs.analyser.wave
    val points = 512
    val copy = FloatArray(points) { wave[it * wave.size / points] }
    vs.trail.addFirst(copy)
    while (vs.trail.size > 4) vs.trail.removeLast()
    val brush = Brush.horizontalGradient(listOf(RedLight, BlueLight))
    vs.trail.forEachIndexed { i, ws ->
        val path = Path()
        for (p in 0 until points) {
            val x = p * w / (points - 1)
            val y = h / 2 + ws[p] * h * 0.42f
            if (p == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val alpha = if (i == 0) 1f else 0.35f / i
        if (i == 0) drawPath(path, brush, alpha = .25f, style = Stroke(h * 0.016f, cap = StrokeCap.Round))
        drawPath(path, brush, alpha = alpha, style = Stroke(h * 0.004f, cap = StrokeCap.Round))
    }
}

/**
 * Plasma (MilkDrop style): the last picture zoomed and turned a little and fading, with a ring
 * of the spectrum on it that wanders about. Drawn on a small bitmap (fast on a TV box) and
 * scaled up: the softness suits it.
 */
private fun DrawScope.drawPlasma(vs: VisState) {
    val bw = 480; val bh = 270
    val front = vs.front ?: ImageBitmap(bw, bh).also { vs.front = it; BitmapCanvas(it).drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), Paint().apply { color = Dark }) }
    val back = vs.back ?: ImageBitmap(bw, bh).also { vs.back = it }
    val t = vs.t()
    val bs = vs.bands
    val bass = (bs[0] + bs[1] + bs[2]) / 3
    val c = BitmapCanvas(back)
    c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), Paint().apply { color = Color(0xFF080A12) })
    c.save()
    c.translate(bw / 2f, bh / 2f)
    c.rotate(((0.004 + bass * 0.01) * 180 / PI).toFloat())
    val z = 1.012f + bass * 0.03f
    c.scale(z, z)
    c.drawImage(front, Offset(-bw / 2f, -bh / 2f), Paint().apply { alpha = 0.92f })
    c.restore()
    val cx = bw / 2f + sin(t * 0.4).toFloat() * bw * 0.12f
    val cy = bh / 2f + cos(t * 0.33).toFloat() * bh * 0.1f
    val r0 = bh * (0.11f + bass * 0.17f)
    val line = Paint().apply { strokeWidth = 2f; strokeCap = StrokeCap.Round }
    val n = Spectrum.BARS
    for (b in 0 until n) {
        val a = b.toDouble() / n * PI * 2 + t * 0.5
        val len = bh * (0.02f + bs[b] * 0.32f)
        // the theme's red and blue, swapping places slowly
        val k = ((sin(b.toDouble() / n * PI * 2 + t * 0.6) + 1) / 2).toFloat()
        line.color = mix(k, BlueLight, RedLight).copy(alpha = .9f)
        val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
        c.drawLine(Offset(cx + ca * r0, cy + sa * r0), Offset(cx + ca * (r0 + len), cy + sa * (r0 + len)), line)
    }
    c.drawCircle(Offset(cx, cy), 3f + bass * 16f, Paint().apply { color = Color.White.copy(alpha = (0.15f + bass * 0.5f).coerceAtMost(1f)) })
    vs.front = back; vs.back = front
    drawImage(back, IntOffset.Zero, IntSize(bw, bh), IntOffset.Zero, IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low)
}
