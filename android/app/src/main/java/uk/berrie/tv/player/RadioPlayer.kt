package uk.berrie.tv.player

import uk.berrie.tv.data.T
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uk.berrie.tv.appState
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.Lyrics
import uk.berrie.tv.data.LyricsLogic
import uk.berrie.tv.data.LyricsShown
import uk.berrie.tv.data.RadioPos
import uk.berrie.tv.data.RadioShift
import uk.berrie.tv.data.RadioSongAt
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioStation

/**
 * The radio: one player for the whole app (the phone's radio screen and play bar, the
 * notification of [RadioService], the full-screen player on Android TV).
 *
 * A station plays through this server's relay with a buffer of its own on the Pi (app/radio_shift.py, as the LG TV
 * app): pause keeps the moment, play goes on from there out of the buffer, ◀ ▶ jump 30 s, "Live" goes back. When the
 * relay does not work: straight from the station (no pause & rewind), and when that fails too, the plain relay.
 * What the station plays now is polled every 15 s; the buffer's title changes (with their stream times) every 10 s,
 * so a rewound radio shows - and sings the lyrics of - the song of that moment.
 * The samples played go to [tap] for the visualizer.
 */
@OptIn(UnstableApi::class)
object RadioPlayer {
    val tap = SampleTap()

    private val _station = MutableStateFlow<RadioStation?>(null)
    /** The station playing (null: the radio is off). */
    val station = _station.asStateFlow()
    private val _now = MutableStateFlow("")
    /** "Artist - Title" of the moment playing ("" when unknown); see [Radio.split]. Behind live: the song then. */
    val now = _now.asStateFlow()
    private val _playing = MutableStateFlow(false)
    val playing = _playing.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    /** Pause & rewind as the screens show it: [can] (through the buffer), [paused], seconds [behind] live, and the
     * moment ◀ ▶ are going to ([seekBehind]: seconds behind live, null when not seeking). */
    data class Shift(val can: Boolean = false, val paused: Boolean = false, val behind: Double = 0.0, val seekBehind: Double? = null) {
        /** "⏸ Paused · −01:23 behind live", "⏪ −02:00 behind live" (seeking), "" (live). */
        val text: String get() = when {
            seekBehind != null -> (if (seekBehind < behind) "⏩ " else "⏪ ") + RadioShift.behindText(seekBehind)
            else -> RadioShift.stateText(paused, behind)
        }
    }
    private val _shift = MutableStateFlow(Shift())
    val shift = _shift.asStateFlow()

    private var player: ExoPlayer? = null
    private var session: Player? = null
    private var poll: Job? = null
    private var ticker: Job? = null
    private var liveRetries = 0
    private var viaRelay = false
    private var appCtx: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val http = Api.defaultHttp.newBuilder().readTimeout(20, TimeUnit.SECONDS).build()

    // the buffer on the Pi (null: none, straight from the station)
    private var bufId: String? = null
    private var relay: String? = null          // the station's relay URL (absolute)
    private var srcUrl: String? = null         // what plays now (null: the station's own URL)
    private var offset = 0.0                   // the stream second the current source starts at
    private var shifted = false                // playing from the buffer, behind live
    private var pausedAt: Double? = null
    private var pausedWall = 0L
    private var resuming = false
    private var pos: RadioPos? = null
    private var posAtMs = 0L
    private var lastPosAsk = 0L
    private var songs: List<RadioSongAt>? = null
    private var seekTo: Double? = null
    private var seekJob: Job? = null
    private var restarts = 0
    private var everReady = false
    private var liveTitle = ""

    fun player(ctx: Context): ExoPlayer = player ?: build(ctx.applicationContext).also { player = it }

    /** The player for the media session (notification, headset, watch): play/pause pause into the buffer. */
    fun sessionPlayer(ctx: Context): Player = session ?: object : ForwardingPlayer(player(ctx)) {
        override fun play() = RadioPlayer.resume()
        override fun pause() = RadioPlayer.pause(fromSession = true)
        override fun setPlayWhenReady(playWhenReady: Boolean) =
            if (playWhenReady) RadioPlayer.resume() else RadioPlayer.pause(fromSession = true)
    }.also { session = it }

    private fun build(ctx: Context): ExoPlayer {
        val sink = object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = tap.format(channelCount, encoding)
            override fun handleBuffer(buffer: ByteBuffer) = tap.write(buffer)
        }
        // the decoded sound passes a TeeAudioProcessor on its way to the speaker: the visualizer
        // gets the real samples without any permission
        val renderers = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf<AudioProcessor>(TeeAudioProcessor(sink)))
                    .build()
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(ctx, renderers)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply { addListener(listener) }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) { _playing.value = isPlaying }
        override fun onPlaybackStateChanged(state: Int) {
            _loading.value = state == Player.STATE_BUFFERING
            if (state == Player.STATE_READY) { _error.value = null; everReady = true }
            // the buffer ended (the station hung up, or the Pi let it go): a new one, a couple of times
            if (state == Player.STATE_ENDED && bufId != null && restarts < 2) _station.value?.let { st ->
                restarts++
                appCtx?.let { restart(it, st) }
            }
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // paused some other way (headphones out, another app took the sound): remember the moment
            if (_station.value == null || bufId == null || resuming) return
            if (!playWhenReady && pausedAt == null) { pausedAt = time(); pausedWall = System.currentTimeMillis(); publish() }
            else if (playWhenReady && pausedAt != null) scope.launch { if (pausedAt != null) resume() }
        }
        override fun onPlayerError(error: PlaybackException) {
            val st = _station.value ?: return
            val p = player ?: return
            if (bufId != null) {
                // through the buffer: once more from the same moment when it played before, else straight from the station
                if (everReady && restarts < 2) { restarts++; everReady = false; playFrom(time()); return }
                dropBuffer(); viaRelay = true; srcUrl = null
                start(p, st); return
            }
            val behind = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            when (Radio.recover(behind, liveRetries, viaRelay)) {
                Radio.Recover.LIVE -> { liveRetries++; p.seekToDefaultPosition(); p.prepare(); p.play() }
                Radio.Recover.RELAY -> playRelay(st, error.errorCodeName)
                Radio.Recover.FAIL -> {
                    _error.value = T("Cannot play radio ") + st.name + " (" + error.errorCodeName + ")"
                    _loading.value = false
                }
            }
        }
    }

    private fun isHls(st: RadioStation) = st.hls || st.streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    private fun metadata(st: RadioStation, now: String): MediaMetadata {
        val (title, artist) = Radio.split(now)
        return MediaMetadata.Builder()
            .setTitle(title.ifBlank { st.name })
            .setArtist(if (title.isBlank()) st.country.ifBlank { T("Radio") } else artist.ifBlank { st.name })
            .setStation(st.name)
            .setArtworkUri(st.logo.takeIf { it.isNotBlank() }?.let(Uri::parse))
            .build()
    }

    private fun item(st: RadioStation, now: String) = MediaItem.Builder()
        .setUri(srcUrl ?: st.streamUrl)
        .setMediaId("radio-${st.id}")
        .setMimeType(if (srcUrl == null && isHls(st)) MimeTypes.APPLICATION_M3U8 else null)
        .setMediaMetadata(metadata(st, now))
        .build()

    /** Plays [st]; [background] (phone): also in the background, with a media notification. */
    fun play(ctx: Context, st: RadioStation, background: Boolean) {
        if (ctx.appState.blockedByTime()) return          // a kids profile's time is up today
        player(ctx)
        _station.value = st; _now.value = ""; _error.value = null; _loading.value = true
        appCtx = ctx.applicationContext
        liveRetries = 0; viaRelay = false; restarts = 0
        restart(ctx, st)
        if (background) runCatching { ctx.startService(Intent(ctx, RadioService::class.java).setAction(RadioService.ACTION_RADIO)) }
        val app = ctx.appState
        poll?.cancel()
        poll = scope.launch {
            while (isActive && _station.value?.id == st.id) {
                val title = runCatching { app.api?.radioNow(st.id)?.title }.getOrNull()
                if (title != null && _station.value?.id == st.id) liveTitle = title
                delay(15_000)
            }
        }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive && _station.value?.id == st.id) { tick(st); delay(500) }
        }
    }

    /** A new buffer for [st] on the Pi, played from live (straight from the station when there is no relay). */
    private fun restart(ctx: Context, st: RadioStation) {
        dropBuffer()
        srcUrl = null; liveTitle = ""; everReady = false
        tap.clear()
        player?.stop()
        val api = ctx.appState.api
        scope.launch {
            val url = runCatching { api?.let { it.absolute(it.radioRelay(st.id).path) } }.getOrNull()
            val p = player
            if (_station.value?.id != st.id || p == null) return@launch
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                val id = RadioShift.newId()
                relay = url; bufId = id
                srcUrl = RadioShift.streamUrl(url, id)
            }
            start(p, st)
        }
    }

    private fun start(p: ExoPlayer, st: RadioStation) {
        val ds = OkHttpDataSource.Factory(http).setUserAgent("TVProxy-Android")
        val item = item(st, _now.value)
        val source = if (srcUrl == null && isHls(st)) HlsMediaSource.Factory(ds).createMediaSource(item)
        else ProgressiveMediaSource.Factory(ds).createMediaSource(item)
        p.setMediaSource(source)
        p.prepare(); p.play()
    }

    /** The station does not play directly: through this server's relay (as the LG TV app does). */
    private fun playRelay(st: RadioStation, why: String) {
        viaRelay = true
        val api = appCtx?.appState?.api
        if (api == null) { _error.value = T("Cannot play radio ") + st.name + " ($why)"; _loading.value = false; return }
        _loading.value = true
        scope.launch {
            val url = runCatching { api.absolute(api.radioRelay(st.id).path) }.getOrNull()
            val p = player
            if (_station.value?.id != st.id || p == null) return@launch
            if (url.isNullOrBlank() || !url.startsWith("http")) {
                _error.value = T("Cannot play radio ") + st.name + " ($why)"; _loading.value = false; return@launch
            }
            srcUrl = url
            tap.clear()
            start(p, st)
        }
    }

    /** The buffer on the Pi can go (MAX_RADIO there: it would keep another device's place). */
    private fun dropBuffer() {
        val r = relay; val id = bufId
        val api = appCtx?.appState?.api
        if (r != null && id != null && api != null) scope.launch { runCatching { api.radioEnd(RadioShift.vizUrl(r, id)) } }
        relay = null; bufId = null
        offset = 0.0; shifted = false; pausedAt = null; resuming = false
        pos = null; songs = null; lastPosAsk = 0L
        seekTo = null; seekJob?.cancel(); seekJob = null
        _shift.value = Shift()
    }

    // ---- pause & rewind ------------------------------------------------------------------------------------------

    /** The stream second playing now (main thread). */
    fun time(): Double = RadioShift.time(offset, (player?.currentPosition ?: 0L) / 1000.0)

    private fun liveNow(): Double = RadioShift.liveNow(pos, (System.currentTimeMillis() - posAtMs) / 1000.0, time())

    private suspend fun askPos(): RadioPos? {
        val r = relay ?: return null
        val id = bufId ?: return null
        val api = appCtx?.appState?.api ?: return null
        lastPosAsk = System.currentTimeMillis()
        val p = runCatching { api.radioPos(RadioShift.vizUrl(r, id)) }.getOrNull() ?: return null
        if (bufId != id) return null
        pos = p; posAtMs = System.currentTimeMillis(); songs = p.songs
        return p
    }

    /** Every half second: the shown title (the song at the moment playing) and the pause/rewind line. */
    private suspend fun tick(st: RadioStation) {
        val since = System.currentTimeMillis() - lastPosAsk
        if (bufId != null && (since > 10_000 || (songs == null && since > 2_000))) askPos()
        if (_station.value?.id != st.id) return
        publish()
        val t = time()
        val title = RadioShift.titleAt(songs ?: emptyList(), t, _shift.value.behind, liveTitle)
        if (title != _now.value) {
            _now.value = title
            // the notification (and the TV's media session) show the song too
            runCatching { player?.takeIf { it.mediaItemCount > 0 }?.replaceMediaItem(0, item(st, title)) }
        }
    }

    private fun publish() {
        val can = bufId != null
        val live = liveNow()
        _shift.value = Shift(can, pausedAt != null, RadioShift.behind(live, time(), pausedAt, shifted),
            seekTo?.let { (live - it).coerceAtLeast(0.0) })
    }

    /** Play the buffer from stream second [at] (a new source). */
    private fun playFrom(at: Double) {
        val st = _station.value ?: return
        val p = player ?: return
        val r = relay ?: return
        val id = bufId ?: return
        offset = maxOf(0.0, at); shifted = true; pausedAt = null; resuming = false
        srcUrl = RadioShift.streamUrl(r, id, offset)
        tap.clear()
        start(p, st)
        publish()
    }

    private fun goLive() {
        playFrom(liveNow())
        shifted = false
        publish()
    }

    /** ⏸: the moment is kept (through the buffer); straight from the station only the sound stops. */
    fun pause(fromSession: Boolean = false) {
        val p = player ?: return
        if (_station.value == null) { if (fromSession) p.pause(); return }
        if (bufId != null && pausedAt == null) { pausedAt = time(); pausedWall = System.currentTimeMillis() }
        seekTo = null; seekJob?.cancel()
        p.pause()
        scope.launch { askPos(); publish() }
        publish()
    }

    /** ⏵: a short pause plays on, a longer one plays the buffer from where it was paused. */
    fun resume() {
        val p = player ?: return
        val at = pausedAt
        if (at == null || bufId == null || RadioShift.shortPause(pausedWall, System.currentTimeMillis())) {
            pausedAt = null
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            p.play()
            publish()
            return
        }
        if (resuming) return
        resuming = true
        val id = bufId
        scope.launch {
            val got = askPos()
            if (bufId != id || pausedAt == null) { resuming = false; return@launch }
            playFrom(RadioShift.resumeAt(at, got ?: pos))
        }
    }

    fun toggle() {
        val p = player ?: return
        if (pausedAt != null || !p.playWhenReady) resume() else pause()
    }

    /** ⏪ ⏩ [delta] seconds; presses add up, the jump comes 0.8 s after the last. Forward past live: live.
     *  False: no buffer (straight from the station). */
    fun seek(delta: Double): Boolean {
        if (_station.value == null || bufId == null) return false
        seekTo = (seekTo ?: pausedAt ?: time()) + delta
        publish()
        seekJob?.cancel()
        val id = bufId
        seekJob = scope.launch {
            val got = askPos() ?: pos
            if (bufId != id) return@launch
            if (got != null) seekTo = seekTo?.let { RadioShift.seek(it, 0.0, got.sinceS, liveNow()) }
            publish()
            delay(RadioShift.SEEK_DELAY_MS)
            val to = seekTo ?: return@launch
            seekTo = null
            if (RadioShift.isLive(liveNow(), to)) goLive() else playFrom(to)
        }
        return true
    }

    /** Back to live (from a pause or the buffer). */
    fun live() {
        if (bufId == null) { resume(); return }
        seekTo = null; seekJob?.cancel()
        goLive()
    }

    // ---- lyrics (the "Lyrics" visualizer on Android TV, the lyrics sheet on the phone) ------------------------------

    private val lyricsCache = HashMap<String, Pair<LyricsLogic.Load, Lyrics?>>()

    private fun lyricsFor(title: String): Pair<LyricsLogic.Load, Lyrics?> {
        lyricsCache[title]?.let { return it }
        val loading = LyricsLogic.Load.LOADING to null
        lyricsCache[title] = loading
        val api = appCtx?.appState?.api
        scope.launch {
            val got = runCatching { api!!.lyrics(title) }.getOrNull()
            if (got != null) lyricsCache[title] = LyricsLogic.Load.DONE to got
            else {
                lyricsCache[title] = LyricsLogic.Load.ERROR to null
                delay(30_000)                                   // asked again later
                if (lyricsCache[title]?.first == LyricsLogic.Load.ERROR) lyricsCache.remove(title)
            }
        }
        if (lyricsCache.size > 60) lyricsCache.keys.firstOrNull { it != title }?.let { lyricsCache.remove(it) }
        return loading
    }

    /** What the lyrics view shows now: the song at the moment playing (rewound too) and its line. Main thread. */
    fun lyricsShown(before: Int = 2, after: Int = 3): LyricsShown {
        val t = time()
        val known = songs
        var song = known?.let { RadioShift.songAt(it, t) }
        var noStart = false
        if (song == null && bufId == null && liveTitle.isNotBlank()) {   // straight from the station: no times
            song = RadioSongAt(0.0, liveTitle, false); noStart = true
        }
        val (load, data) = song?.let { lyricsFor(it.title) } ?: (LyricsLogic.Load.LOADING to null)
        return LyricsLogic.shown(song, known != null, noStart, load, data, t, before, after)
    }

    /** The next/previous station of [list] (up/down, CH+/CH−). */
    fun step(ctx: Context, list: List<RadioStation>, step: Int, background: Boolean) {
        val cur = _station.value ?: return
        val next = Radio.step(list, cur, step)
        if (next.id != cur.id) play(ctx, next, background)
    }

    fun stop(ctx: Context) {
        if (_station.value == null && player?.isPlaying != true) return
        poll?.cancel(); poll = null
        ticker?.cancel(); ticker = null
        dropBuffer()
        _station.value = null; _now.value = ""; _error.value = null; _loading.value = false
        srcUrl = null; viaRelay = false; liveRetries = 0; liveTitle = ""
        player?.run { stop(); clearMediaItems() }
        tap.clear()
        runCatching { ctx.stopService(Intent(ctx, RadioService::class.java)) }
    }
}
