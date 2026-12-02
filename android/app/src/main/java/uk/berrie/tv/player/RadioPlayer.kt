package uk.berrie.tv.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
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
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioStation

/**
 * The radio: one player for the whole app (the phone's radio screen and play bar, the
 * notification of [RadioService], the full-screen player on Android TV). The stream URL is
 * played directly (mp3/aac, or HLS). What it plays now is polled every 15 s while it plays.
 * The samples played go to [tap] for the visualizer.
 */
@OptIn(UnstableApi::class)
object RadioPlayer {
    val tap = SampleTap()

    private val _station = MutableStateFlow<RadioStation?>(null)
    /** The station playing (null: the radio is off). */
    val station = _station.asStateFlow()
    private val _now = MutableStateFlow("")
    /** "Artist - Title" as the station sends it ("" when unknown); see [Radio.split]. */
    val now = _now.asStateFlow()
    private val _playing = MutableStateFlow(false)
    val playing = _playing.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private var player: ExoPlayer? = null
    private var poll: Job? = null
    private var liveRetries = 0
    private var viaRelay = false
    private var appCtx: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val http = Api.defaultHttp.newBuilder().readTimeout(20, TimeUnit.SECONDS).build()

    fun player(ctx: Context): ExoPlayer = player ?: build(ctx.applicationContext).also { player = it }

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
            if (state == Player.STATE_READY) _error.value = null
        }
        override fun onPlayerError(error: PlaybackException) {
            val st = _station.value ?: return
            val p = player ?: return
            val behind = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            when (Radio.recover(behind, liveRetries, viaRelay)) {
                Radio.Recover.LIVE -> { liveRetries++; p.seekToDefaultPosition(); p.prepare(); p.play() }
                Radio.Recover.RELAY -> playRelay(st, error.errorCodeName)
                Radio.Recover.FAIL -> {
                    _error.value = "Cannot play ${st.name} (${error.errorCodeName})"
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
            .setArtist(if (title.isBlank()) st.country.ifBlank { "Radio" } else artist.ifBlank { st.name })
            .setStation(st.name)
            .setArtworkUri(st.logo.takeIf { it.isNotBlank() }?.let(Uri::parse))
            .build()
    }

    private var relayUrl: String? = null

    private fun item(st: RadioStation, now: String) = MediaItem.Builder()
        .setUri(relayUrl ?: st.streamUrl)
        .setMediaId("radio-${st.id}")
        .setMimeType(if (relayUrl == null && isHls(st)) MimeTypes.APPLICATION_M3U8 else null)
        .setMediaMetadata(metadata(st, now))
        .build()

    /** Plays [st]; [background] (phone): also in the background, with a media notification. */
    fun play(ctx: Context, st: RadioStation, background: Boolean) {
        if (ctx.appState.blockedByTime()) return          // a kids profile's time is up today
        val p = player(ctx)
        _station.value = st; _now.value = ""; _error.value = null; _loading.value = true
        tap.clear()
        appCtx = ctx.applicationContext
        liveRetries = 0; viaRelay = false; relayUrl = null
        start(p, st)
        if (background) runCatching { ctx.startService(Intent(ctx, RadioService::class.java).setAction(RadioService.ACTION_RADIO)) }
        val app = ctx.appState
        poll?.cancel()
        poll = scope.launch {
            while (isActive && _station.value?.id == st.id) {
                if (player?.playWhenReady == true) {
                    val title = runCatching { app.api?.radioNow(st.id)?.title }.getOrNull()
                    if (title != null && title != _now.value && _station.value?.id == st.id) {
                        _now.value = title
                        // the notification (and the TV's media session) show the song too
                        runCatching { player?.takeIf { it.mediaItemCount > 0 }?.replaceMediaItem(0, item(st, title)) }
                    }
                }
                delay(15_000)
            }
        }
    }

    private fun start(p: ExoPlayer, st: RadioStation) {
        val ds = OkHttpDataSource.Factory(http).setUserAgent("TVProxy-Android")
        val item = item(st, _now.value)
        val source = if (relayUrl == null && isHls(st)) HlsMediaSource.Factory(ds).createMediaSource(item)
        else ProgressiveMediaSource.Factory(ds).createMediaSource(item)
        p.setMediaSource(source)
        p.prepare(); p.play()
    }

    /** The station does not play directly: through this server's relay (as the LG TV app does). */
    private fun playRelay(st: RadioStation, why: String) {
        viaRelay = true
        val api = appCtx?.appState?.api
        if (api == null) { _error.value = "Cannot play ${st.name} ($why)"; _loading.value = false; return }
        _loading.value = true
        scope.launch {
            val url = runCatching { api.absolute(api.radioRelay(st.id).path) }.getOrNull()
            val p = player
            if (_station.value?.id != st.id || p == null) return@launch
            if (url.isNullOrBlank() || !url.startsWith("http")) {
                _error.value = "Cannot play ${st.name} ($why)"; _loading.value = false; return@launch
            }
            relayUrl = url
            tap.clear()
            start(p, st)
        }
    }

    /** The next/previous station of [list] (up/down, CH+/CH−). */
    fun step(ctx: Context, list: List<RadioStation>, step: Int, background: Boolean) {
        val cur = _station.value ?: return
        val next = Radio.step(list, cur, step)
        if (next.id != cur.id) play(ctx, next, background)
    }

    fun toggle() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
        else {
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            p.play()
        }
    }

    fun stop(ctx: Context) {
        if (_station.value == null && player?.isPlaying != true) return
        poll?.cancel(); poll = null
        _station.value = null; _now.value = ""; _error.value = null; _loading.value = false
        relayUrl = null; viaRelay = false; liveRetries = 0
        player?.run { stop(); clearMediaItems() }
        tap.clear()
        runCatching { ctx.stopService(Intent(ctx, RadioService::class.java)) }
    }
}
