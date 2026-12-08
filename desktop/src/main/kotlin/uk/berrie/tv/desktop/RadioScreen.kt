@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package uk.berrie.tv.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import uk.berrie.tv.data.T
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.VisMode
import uk.berrie.tv.ui.common.Fmt
import kotlin.math.cos
import kotlin.math.sin

// The app's colours for the radio (as the webOS visualizer): red, blue and the dark background.
private val VRed = Color(0xFFE52521)
private val VRedLight = Color(0xFFFF6B5E)
private val VBlue = Color(0xFF049CD8)
internal val VBlueLight = Color(0xFF7FD3FF)
internal val VDark = Color(0xFF0D1220)

/** A station's logo, or its initials on the red-to-blue gradient when it has none. */
@Composable
fun StationLogo(st: RadioStation, size: Dp, corner: Dp = 16.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(if (st.logo.isBlank()) Brush.linearGradient(listOf(VRed, VBlue)) else Brush.linearGradient(listOf(Color.White, Color.White))),
        contentAlignment = Alignment.Center) {
        if (st.logo.isNotBlank()) AsyncImage(st.logo, st.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(size / 10))
        else Text(Radio.initials(st.name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value / 3).sp)
    }
}

// --- the stations ----------------------------------------------------------------------------------------

@Composable
fun RadioScreen(state: DesktopState) {
    val scope = rememberCoroutineScope()
    val stations = state.stations
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Radio")) { IconButton(onClick = { scope.launch { state.refreshRadio() } }) { Icon(Icons.Filled.Refresh, T("Refresh")) } }
        when {
            stations == null -> { Empty(Icons.Filled.Radio, T("Loading…")); return@Column }
            stations.isEmpty() -> { Empty(Icons.Filled.Radio, T("No stations. Add them on the website: Admin → Radio.")); return@Column }
        }
        val list = stations!!
        val countries = remember(list) { Radio.countries(list) }
        val tab = countries.firstOrNull { it == state.settings.radioTab } ?: countries.first()
        if (countries.size > 1) Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            countries.forEach { c -> Pill(c == tab, { state.updateSettings { it.copy(radioTab = c) } }) { Text(c) } }
        }
        val shown = remember(list, tab) { Radio.inCountry(list, tab) }
        LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(shown, key = { it.id }) { st ->
                val shape = RoundedCornerShape(18.dp)
                Column(Modifier.tappable(shape) { state.playRadio(st) }.glass(shape).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    StationLogo(st, 96.dp)
                    Text(st.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 10.dp))
                    // record the station: the Pi takes the stream, the recording stops after an hour
                    // (the user can stop it sooner)
                    val recording = Radio.recording(state.upcoming, st.id)
                    val stopAt = recording?.end
                    IconButton(onClick = { state.recordRadio(st) }, modifier = Modifier.size(30.dp)) {
                        Icon(if (recording != null) Icons.Filled.Stop else Icons.Filled.RadioButtonChecked,
                            if (recording != null) T("Stop recording") else T("Record this station (1 hour)"),
                            tint = VRedLight, modifier = Modifier.size(20.dp))
                    }
                    if (stopAt != null) Text(T("until %s", Fmt.time(stopAt)), style = MaterialTheme.typography.labelSmall,
                        color = VRedLight, maxLines = 1)
                }
            }
        }
    }
}

// --- the full-screen player ------------------------------------------------------------------------------

/**
 * The radio playing: the visualizer over the whole window with the station and the song. Keys as the TV apps:
 * Space / Enter pause / play (the relay keeps the last hour), ← → 30 s back / forward, ↑ ↓ the visualizer
 * (remembered), PageUp PageDown the station, Esc / Backspace stop (also with the mouse).
 */
@Composable
fun RadioPlayer(state: DesktopState, r: RadioPlaying) {
    val mode = state.visMode
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val (title, artist) = Radio.split(r.now)
    val shift = state.radioShift
    Box(Modifier.fillMaxSize().background(if (mode == VisMode.DIMMED) Color.Black else VDark).focusRequester(focus).focusable()
        .onKeyEvent { e -> e.type == KeyEventType.KeyDown && radioKey(state, e.key) }) {
        if (mode == VisMode.DIMMED) DimmedCard(r, title, artist)
        else {
            Visualizer(state, mode, Modifier.fillMaxSize())
            if (mode == VisMode.LYRICS) LyricsView(state, Modifier.align(Alignment.TopCenter).padding(top = 48.dp, start = 120.dp, end = 120.dp)
                .fillMaxWidth().height(320.dp).background(VDark.copy(alpha = 0.55f), RoundedCornerShape(24.dp)).padding(16.dp))
            Row(Modifier.align(Alignment.BottomStart).padding(40.dp).widthIn(max = 900.dp)
                .background(VDark.copy(alpha = 0.72f), RoundedCornerShape(24.dp)).padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                StationLogo(r.station, 112.dp, 20.dp)
                Column(Modifier.padding(start = 20.dp).weight(1f, fill = false)) {
                    val line = if (shift.seekBehind == null) shift.text else ""
                    Text(r.station.name + (if (!r.started && !shift.paused) "  ·  " + T("tuning in…") else "") + (if (line.isNotEmpty()) "  ·  $line" else ""),
                        color = VBlueLight, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(title.ifBlank { "Live" }, color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(artist.ifBlank { r.station.country }, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        val tint = Color.White.copy(alpha = 0.8f)
                        if (shift.can) IconButton(onClick = { state.radioSeek(-uk.berrie.tv.data.RadioShift.STEP) }) { Icon(Icons.Filled.Replay30, T("30 s back (←)"), tint = tint) }
                        IconButton(onClick = { state.radioToggle() }) {
                            Icon(if (shift.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (shift.paused) T("Play (Space)") else T("Pause (Space)"), tint = tint)
                        }
                        if (shift.can && shift.behind >= uk.berrie.tv.data.RadioShift.LIVE_SLACK) {
                            IconButton(onClick = { state.radioSeek(uk.berrie.tv.data.RadioShift.STEP) }) { Icon(Icons.Filled.Forward30, T("30 s forward (→)"), tint = tint) }
                            TextButton(onClick = { state.radioLive() }) { Text("● " + T("Live"), color = Color(0xFFFF6B6B)) }
                        }
                        IconButton(onClick = { state.stepRadio(-1) }) { Icon(Icons.Filled.SkipPrevious, T("Previous station (Page Down)"), tint = tint) }
                        IconButton(onClick = { state.stepRadio(1) }) { Icon(Icons.Filled.SkipNext, T("Next station (Page Up)"), tint = tint) }
                        IconButton(onClick = { state.recordRadio(r.station) }) {
                            val stopAt = Radio.stopAt(state.upcoming, r.station.id)
                            Icon(if (stopAt != null) Icons.Filled.Stop else Icons.Filled.RadioButtonChecked,
                                if (stopAt != null) T("Stop recording") else T("Record this station (1 hour)"),
                                tint = VRedLight)
                        }
                        IconButton(onClick = { state.stepVisMode(-1) }) { Icon(Icons.Filled.KeyboardArrowDown, T("Previous visualizer"), tint = tint) }
                        Text(T(mode.label), color = tint, style = MaterialTheme.typography.labelLarge)
                        IconButton(onClick = { state.stepVisMode(1) }) { Icon(Icons.Filled.KeyboardArrowUp, T("Next visualizer"), tint = tint) }
                    }
                    Text((if (shift.can) T("Space pause / play   ←→ 30 s") + "   " else "") + T("↑↓ visualizer   PgUp PgDn station   Esc stop"),
                        color = Color.White.copy(alpha = 0.45f), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        // ← → pressed: where it is going to
        if (shift.seekBehind != null) Text(shift.text, color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.TopStart).padding(40.dp).background(Color.Black.copy(alpha = .6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 18.dp, vertical = 10.dp))
        // what the station played before (not in Dimmed and Lyrics: only the logo and the song there, the room)
        if (mode != VisMode.DIMMED && mode != VisMode.LYRICS) PlayedBefore(state, r.station.id, r.now,
            Modifier.align(Alignment.TopEnd).padding(top = 72.dp, end = 40.dp, bottom = 40.dp))
        IconButton(onClick = { state.stopRadio() }, modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)) {
            Icon(Icons.Filled.Close, T("Stop"), tint = Color.White.copy(alpha = if (mode == VisMode.DIMMED) 0.25f else 0.8f))
        }
    }
}

/** The radio's keys; true when used. Also called from the window (whatever has the focus). */
fun radioKey(state: DesktopState, key: Key): Boolean = when (key) {
    Key.PageUp -> { state.stepRadio(1); true }
    Key.PageDown -> { state.stepRadio(-1); true }
    Key.DirectionUp -> { state.stepVisMode(1); true }
    Key.DirectionDown -> { state.stepVisMode(-1); true }
    Key.Spacebar, Key.Enter, Key.NumPadEnter -> { state.radioToggle(); true }
    Key.DirectionLeft -> { if (!state.radioSeek(-uk.berrie.tv.data.RadioShift.STEP)) state.say(T("Pause and rewind need the relay")); true }
    Key.DirectionRight -> { if (!state.radioSeek(uk.berrie.tv.data.RadioShift.STEP)) state.say(T("Pause and rewind need the relay")); true }
    Key.Escape, Key.Backspace -> { state.stopRadio(); true }
    else -> false
}

/**
 * The synced lyrics of the song at the moment playing (rewound too): the line sung now highlighted between the ones
 * before and after it; without times the words scroll along the song; else a note (webOS tickLyrics, Android LyricsView).
 */
@Composable
private fun LyricsView(state: DesktopState, modifier: Modifier, before: Int = 2, after: Int = 3) {
    var shown by remember { mutableStateOf(state.lyricsShown(before, after)) }
    LaunchedEffect(Unit) {
        while (true) {
            val s = state.lyricsShown(before, after)
            if (s.key != shown.key) shown = s
            delay(250)
        }
    }
    val s = shown
    val other = Color.White.copy(alpha = .5f)
    when {
        s.note != null -> Box(modifier, contentAlignment = Alignment.Center) {
            Text(T(s.note), color = other, fontSize = 22.sp, textAlign = TextAlign.Center)
        }
        s.plain != null -> {
            val scroll = rememberScrollState()
            LaunchedEffect(s.key) { scroll.animateScrollTo((s.frac * scroll.maxValue).toInt()) }
            Box(modifier.verticalScroll(scroll)) {
                Text(s.plain!!, color = other, fontSize = 22.sp, textAlign = TextAlign.Center, lineHeight = 32.sp, modifier = Modifier.fillMaxWidth())
            }
        }
        else -> Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            s.lines.forEachIndexed { i, line ->
                val cur = i == s.current
                Text(line.ifEmpty { " " }, color = if (cur) Color.White else other, fontSize = if (cur) 32.sp else 26.sp,
                    fontWeight = if (cur) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center,
                    maxLines = 2, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
        }
    }
}

/** Dimmed: black, only the logo and the song, at a new spot every 30 s (against burn-in). */
@Composable
private fun DimmedCard(r: RadioPlaying, title: String, artist: String) {
    var seed by remember { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); seed = System.nanoTime() } }
    var card by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val (fx, fy) = Viz.dimSpot(seed)
        val roomX = with(density) { (constraints.maxWidth - card.width).coerceAtLeast(0).toDp() }
        val roomY = with(density) { (constraints.maxHeight - card.height).coerceAtLeast(0).toDp() }
        Row(Modifier.offset(roomX * fx, roomY * fy).onSizeChanged { card = it }.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.alpha(0.6f)) { StationLogo(r.station, 88.dp) }
            Column(Modifier.padding(start = 18.dp).widthIn(max = 520.dp)) {
                Text(title.ifBlank { r.station.name }, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = artist.ifBlank { if (title.isNotBlank()) r.station.name else "" }
                if (sub.isNotBlank()) Text(sub, color = Color.White.copy(alpha = 0.35f), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// --- the visualizer -----------------------------------------------------------------------------------

/** What the visualizer keeps between frames. */
private class VizFrame {
    val shown = FloatArray(Viz.BARS)
    val peaks = FloatArray(Viz.BARS)
    val waves = ArrayDeque<FloatArray>()      // the last waves (trails)
    val rings = ArrayDeque<FloatArray>()      // the last spectra (plasma feedback)
}

@Composable
private fun Visualizer(state: DesktopState, mode: VisMode, modifier: Modifier) {
    var frameNs by remember { mutableLongStateOf(0L) }
    val t0 = remember { System.nanoTime() }
    val f = remember(mode) { VizFrame() }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frameNs = it } }
    Canvas(modifier) {
        frameNs                                         // read: a new frame redraws
        val t = (System.nanoTime() - t0) / 1e9
        val real = state.radioLevels
        Viz.smooth(f.shown, Viz.bands(t, real))
        when (mode) {
            VisMode.WAVE -> drawWave(f, Viz.wave(t, real))
            VisMode.PLASMA -> drawPlasma(f, t)
            else -> drawSpectrum(f)
        }
    }
}

private fun barColor(k: Float, bright: Boolean, alpha: Float = 1f): Color {
    val (r, g, b) = Viz.mix(k, bright)
    return Color(r, g, b, alpha)
}

/** Spectrum: bars red (bass) to blue (treble), brighter at the top, falling peak caps and a mirror on the floor. */
private fun DrawScope.drawSpectrum(f: VizFrame) {
    val n = Viz.BARS
    val w = size.width; val h = size.height
    val gap = 6f
    val bw = (w - 80f) / n - gap
    val base = h * 0.72f; val top = h * 0.08f
    for (b in 0 until n) {
        val k = b / (n - 1f)
        val bh = (f.shown[b] * (base - top)).coerceAtLeast(4f)
        val x = 40f + b * (bw + gap)
        drawRoundRect(Brush.verticalGradient(listOf(barColor(k, true), barColor(k, false, 0.35f)), startY = base - bh, endY = base),
            Offset(x, base - bh), Size(bw, bh), CornerRadius(6f, 6f))
        f.peaks[b] = maxOf(f.peaks[b] - 2.2f, bh)
        drawRect(Color(0xD9E6E9F0), Offset(x, base - f.peaks[b] - 9f), Size(bw, 3f))
        // the mirror
        val mh = (bh * 0.35f).coerceAtMost(h - base)
        drawRect(Brush.verticalGradient(listOf(barColor(k, true, 0.18f), Color.Transparent), startY = base + 4f, endY = base + 4f + mh),
            Offset(x, base + 4f), Size(bw, mh))
    }
}

/** Wave: the sound as a line, red to blue with a glow, leaving trails. */
private fun DrawScope.drawWave(f: VizFrame, wave: FloatArray) {
    val w = size.width; val h = size.height; val mid = h / 2
    for (g in 1 until 8) drawLine(VBlueLight.copy(alpha = 0.08f), Offset(0f, g * h / 8), Offset(w, g * h / 8), 1f)
    f.waves.addLast(wave)
    while (f.waves.size > 5) f.waves.removeFirst()
    val line = Brush.horizontalGradient(listOf(VRedLight, VBlueLight))
    f.waves.forEachIndexed { i, wv ->
        val path = Path()
        for (j in wv.indices) {
            val x = j * w / (wv.size - 1)
            val y = mid + wv[j] * h * 0.38f
            if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val newest = i == f.waves.size - 1
        if (newest) drawPath(path, VBlueLight.copy(alpha = 0.18f), style = Stroke(16f, cap = StrokeCap.Round))
        drawPath(path, line, alpha = if (newest) 1f else 0.12f * (i + 1), style = Stroke(if (newest) 4f else 2f, cap = StrokeCap.Round))
    }
}

/** Plasma: a ring of the spectrum that wanders, with its last frames growing and turning behind it (MilkDrop-like). */
private fun DrawScope.drawPlasma(f: VizFrame, t: Double) {
    val w = size.width; val h = size.height
    val bs = f.shown
    val bass = (bs[0] + bs[1] + bs[2]) / 3
    // the background: red and blue lights that swap places slowly
    val k = ((sin(t * 0.3) + 1) / 2).toFloat()
    drawRect(Brush.radialGradient(listOf(barColor(k, false, 0.30f + bass * 0.2f), Color.Transparent),
        center = Offset(w * (0.3f + 0.4f * k), h * 0.4f), radius = maxOf(w, h) * 0.6f))
    drawRect(Brush.radialGradient(listOf(barColor(1 - k, false, 0.25f), Color.Transparent),
        center = Offset(w * (0.7f - 0.4f * k), h * 0.65f), radius = maxOf(w, h) * 0.5f))
    f.rings.addLast(bs.copyOf())
    while (f.rings.size > 14) f.rings.removeFirst()
    val cx = w / 2 + (sin(t * 0.4) * w * 0.12).toFloat()
    val cy = h / 2 + (cos(t * 0.33) * h * 0.1).toFloat()
    val unit = minOf(w, h) / 720f
    val n = Viz.BARS
    f.rings.forEachIndexed { i, ring ->
        val age = f.rings.size - 1 - i                  // 0 = now
        val zoom = 1f + age * (0.07f + bass * 0.05f)
        val alpha = 0.9f * (1f - age / 14f)
        rotate(degrees = (age * (2.5f + bass * 4f)), pivot = Offset(cx, cy)) {
            val r0 = (60f + bass * 90f) * unit * zoom
            for (b in 0 until n) {
                val a = b.toFloat() / n * Viz.TWO_PI + (t * 0.5).toFloat()
                val len = (10f + ring[b] * 170f) * unit * zoom
                val kk = ((sin(b.toFloat() / n * Viz.TWO_PI + t * 0.6) + 1) / 2).toFloat()
                drawLine(barColor(kk, true, alpha), Offset(cx + cos(a) * r0, cy + sin(a) * r0),
                    Offset(cx + cos(a) * (r0 + len), cy + sin(a) * (r0 + len)), strokeWidth = (4f * unit).coerceAtLeast(2f), cap = StrokeCap.Round)
            }
        }
    }
    drawCircle(Color.White.copy(alpha = (0.15f + bass * 0.5f).coerceAtMost(1f)), radius = (6f + bass * 30f) * unit, center = Offset(cx, cy))
}
