package uk.berrie.tv.ui.tv

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import uk.berrie.tv.appState
import uk.berrie.tv.data.T
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioShift
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.VisMode
import uk.berrie.tv.player.RadioPlayer
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.LyricsView
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.StationLogo

/**
 * The radio on Android TV: full screen with a visualizer (Spectrum, Wave, Plasma, Lyrics, Dimmed). Keys as the LG TV
 * app: OK pause / play (the relay keeps the last hour: [RadioPlayer]), ◀ ▶ (⏪ ⏩) 30 s back / forward, ▲ ▼ the
 * visualizer (remembered per profile), CH+/CH− the station, Back stops. Plays only while it is on screen.
 */
class RadioActivity : ComponentActivity() {
    companion object {
        private const val STATION = "station_id"
        fun start(ctx: Context, id: Long) =
            ctx.startActivity(Intent(ctx, RadioActivity::class.java).putExtra(STATION, id))
    }

    private val app by lazy { appState }
    private var mode by mutableStateOf(VisMode.SPECTRUM)
    private var notice by mutableStateOf<String?>(null)
    private var noticeAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mode = VisMode.entries.firstOrNull { it.name == app.settings.value.visMode } ?: VisMode.SPECTRUM
        if (!play(intent)) { finish(); return }
        setContent { AppTheme(forceDark = true) { Screen() } }
        // a kids profile's time is up: the radio stops (RadioPlayer) and this screen goes
        lifecycleScope.launch { app.timeUp.collect { up -> if (up) finish() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        play(intent)
    }

    private fun play(i: Intent): Boolean {
        val id = i.getLongExtra(STATION, -1)
        val st = app.radio.value?.firstOrNull { it.id == id } ?: return false
        if (app.blockedByTime()) return false
        if (RadioPlayer.station.value?.id != st.id) RadioPlayer.play(this, st, background = false)
        return true
    }

    private fun stations(): List<RadioStation> = app.radio.value ?: emptyList()

    private fun say(t: String) { notice = t; noticeAt = System.currentTimeMillis() }

    private fun setMode(step: Int) {
        val all = VisMode.entries
        mode = all[((all.indexOf(mode) + step) % all.size + all.size) % all.size]
        val m = mode
        app.launch { app.sessions.update { it.copy(visMode = m.name) } }
        say(m.label)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { setMode(1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { setMode(-1); return true }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                RadioPlayer.step(this, stations(), 1, background = false); return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                RadioPlayer.step(this, stations(), -1, background = false); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { seek(-RadioShift.STEP); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seek(RadioShift.STEP); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { RadioPlayer.toggle(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { RadioPlayer.resume(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { RadioPlayer.pause(); return true }
            KeyEvent.KEYCODE_INFO -> { say(mode.label); return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { finish(); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun seek(delta: Double) {
        if (!RadioPlayer.seek(delta)) say(T("Pause and rewind need the relay"))
    }

    override fun onStop() {
        super.onStop()
        // the radio plays only while it is on screen (Back, Home or another app stop it)
        if (!isChangingConfigurations) { RadioPlayer.stop(this); finish() }
    }

    @Composable
    private fun Screen() {
        val st by RadioPlayer.station.collectAsState()
        val now by RadioPlayer.now.collectAsState()
        val loading by RadioPlayer.loading.collectAsState()
        val error by RadioPlayer.error.collectAsState()
        val shift by RadioPlayer.shift.collectAsState()
        val station = st
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Visualizer(mode, RadioPlayer.tap, Modifier.fillMaxSize())
            if (station != null) {
                val (title, artist) = Radio.split(now)
                if (mode == VisMode.DIMMED) DimCard(station, title.ifBlank { station.name }, artist.ifBlank { if (title.isNotBlank()) station.name else "" })
                else InfoCard(station, title, artist, loading, error, shift, Modifier.align(Alignment.BottomStart))
                if (mode == VisMode.LYRICS) LyricsView(
                    Modifier.align(Alignment.TopCenter).padding(top = 32.dp, start = 120.dp, end = 120.dp).fillMaxWidth().height(300.dp),
                    size = 26.sp, now = Color.White, other = Color.White.copy(alpha = .45f))
                // "Played before" (list only on the TV), not in the dimmed and lyrics modes (burn-in, room)
                val history = uk.berrie.tv.ui.common.rememberSongHistory(app, station.id, now)
                if (mode != VisMode.DIMMED && mode != VisMode.LYRICS && history.size > 1)
                    PlayedBefore(history.drop(1).take(8), Modifier.align(Alignment.CenterEnd))
            }
            // ◀ ▶ pressed: where it is going to
            if (shift.seekBehind != null) {
                Text(shift.text, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.TopStart).padding(40.dp)
                        .background(Color.Black.copy(alpha = .6f), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 10.dp))
            }
            notice?.let { t ->
                Text(t, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(40.dp)
                        .background(Color.Black.copy(alpha = .6f), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 10.dp))
                LaunchedEffect(noticeAt) { delay(1800); notice = null }
            }
        }
    }

    /** What the station played before: time, artist – song. */
    @Composable
    private fun PlayedBefore(items: List<uk.berrie.tv.data.RadioSong>, modifier: Modifier) {
        Column(modifier.padding(end = 56.dp).widthIn(max = 460.dp).background(Color(0xCC0D1220), RoundedCornerShape(20.dp)).padding(18.dp)) {
            Text(T("Played before"), color = Palette.cyan, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            items.forEach { s ->
                Row(Modifier.padding(top = 6.dp)) {
                    Text(uk.berrie.tv.ui.common.Fmt.time(s.at), color = Palette.muted, fontSize = 15.sp, modifier = Modifier.padding(end = 12.dp))
                    Text(uk.berrie.tv.data.SongLogic.line(s), color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    /** The station and the song, bottom left over the visualizer. */
    @Composable
    private fun InfoCard(st: RadioStation, title: String, artist: String, loading: Boolean, error: String?,
                         shift: RadioPlayer.Shift, modifier: Modifier) {
        Row(
            modifier.padding(start = 56.dp, bottom = 40.dp, end = 56.dp).widthIn(max = 1100.dp)
                .background(Color(0xCC0D1220), RoundedCornerShape(24.dp)).padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationLogo(st, 112.dp)
            Column(Modifier.padding(start = 22.dp)) {
                val state = if (shift.seekBehind == null) shift.text else ""
                Text(st.name + (if (loading && !shift.paused) T("  ·  tuning in…") else "") + (if (state.isNotEmpty()) "  ·  $state" else ""),
                    color = Palette.cyan, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(error ?: title.ifBlank { T("Live") }, color = if (error != null) Palette.red else Color.White, fontSize = 32.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = artist.ifBlank { st.country }
                if (sub.isNotBlank()) Text(sub, color = Palette.text, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(T("CH +/− station   ▲▼ ") + mode.label + (if (shift.can) T("    ◀▶ 30 s    OK %s", if (shift.paused) T("play") else T("pause")) else "") +
                    T("   Back stop"), color = Palette.muted.copy(alpha = .7f), fontSize = 14.sp,
                    modifier = Modifier.padding(top = 6.dp))
                // record the station: the Pi takes the stream, the recording stops after an hour
                // (the user can stop it sooner)
                val recording = uk.berrie.tv.data.Radio.recording(app.upcoming.value, st.id)
                val stopAt = recording?.end
                TvButton(TvStyle.Secondary, {
                    app.launch {
                        val a = app.api
                        if (a == null) return@launch
                        val running = recording?.id
                        runCatching {
                            if (running != null) { a.stopRecording(running); null }
                            else a.radioRecord(st.id, System.currentTimeMillis() / 1000.0).recording.end
                        }
                            .onSuccess { end ->
                                say(if (running != null) T("Stopped recording %s", st.name)
                                    else T("Recording %s until %s", st.name,
                                        uk.berrie.tv.ui.common.Fmt.time(end ?: 0.0)))
                                app.refreshUpcoming()
                            }
                            .onFailure { say(T("Could not record: %s", it.message ?: "?")) }
                    }
                }) {
                    if (stopAt != null) Text("⏹ " + T("Stop recording") + " · " + uk.berrie.tv.ui.common.Fmt.time(stopAt))
                    else Text("⏺ " + T("Record this station (1 hour)"))
                }
            }
        }
    }

    /** Dimmed: only the logo and the song on black, moving to a new spot every 30 s (no burn-in). */
    @Composable
    private fun DimCard(st: RadioStation, title: String, artist: String) {
        var fx by remember { mutableFloatStateOf(0.3f) }
        var fy by remember { mutableFloatStateOf(0.35f) }
        LaunchedEffect(Unit) {
            while (true) {
                fx = 0.05f + Math.random().toFloat() * 0.55f
                fy = 0.08f + Math.random().toFloat() * 0.6f
                delay(30_000)
            }
        }
        val x by animateFloatAsState(fx, tween(1500), label = "dimX")
        val y by animateFloatAsState(fy, tween(1500), label = "dimY")
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(Modifier.offset(maxWidth * x, maxHeight * y).widthIn(max = maxWidth * 0.4f)) {
                StationLogo(st, 80.dp, Modifier.padding(bottom = 14.dp))
                Text(title, color = Color.White.copy(alpha = .55f), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (artist.isNotBlank()) Text(artist, color = Color.White.copy(alpha = .4f), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
