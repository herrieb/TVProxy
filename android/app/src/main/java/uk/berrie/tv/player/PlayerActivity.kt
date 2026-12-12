package uk.berrie.tv.player

import uk.berrie.tv.data.T
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uk.berrie.tv.appState
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.EarsOnly
import uk.berrie.tv.data.EqualVolume
import uk.berrie.tv.data.Channel
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.StartWatch
import uk.berrie.tv.data.Tabs
import uk.berrie.tv.data.Timeshift
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.key
import uk.berrie.tv.data.ProgressBody
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.RecordingRef
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Palette
import androidx.compose.ui.graphics.asImageBitmap

/**
 * One player for everything: live channels (zapping, busy screen), finished
 * recordings (jump points, resume) and running recordings (watch while it records).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val MODE = "mode"
        private const val KEY = "channel_key"
        private const val REC = "recording_id"
        private const val BYTE = "start_byte"
        private const val OFFSET = "start_offset"
        private const val RESUME = "resume"
        private const val FROM_START = "from_start"
        private const val TITLE = "title"
        private const val FILM = "film_id"
        private const val AT = "start_s"
        private const val FILM_JSON = "film_json"
        private const val SHOW = "show_id"
        private const val ADULT = "adult_json"

        private const val VARIANT = "variant_id"
        private const val PIP_TOGGLE = "uk.berrie.tv.PIP_TOGGLE"
        private const val FOLLOW = "follow_recording"
        /** The match on this channel (the match page's Watch): the info panel knows it at once. */
        private const val MATCH = "match_id"
        /** Open this channel as the second screen next to [KEY] (the match page's "Watch next to …"). */
        private const val SECOND = "second_channel"

        /** Show "who gets the stream?" this long before a recording starts. */
        private const val STREAM_WARNING_S = 10 * 60.0

        /** [variantId]: play this quality instead of the default choice. */
        fun live(ctx: Context, key: String, variantId: Long = -1, follow: Long = -1, match: String? = null, second: Long = -1) = ctx.startActivity(
            Intent(ctx, PlayerActivity::class.java).putExtra(MODE, "live").putExtra(KEY, key).putExtra(VARIANT, variantId)
                .putExtra(FOLLOW, follow).putExtra(MATCH, match).putExtra(SECOND, second))

        /** [byte]/[offset]: start at a jump point; [resume]: continue where the user stopped. */
        fun recording(ctx: Context, id: Long, byte: Long = 0, offset: Double = 0.0, resume: Boolean = false) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(MODE, "recording")
                .putExtra(REC, id).putExtra(BYTE, byte).putExtra(OFFSET, offset).putExtra(RESUME, resume))

        /** A film (or archived recording) from the home server, from second [startS]. */
        fun film(ctx: Context, id: String, startS: Double = 0.0) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(MODE, "film").putExtra(FILM, id).putExtra(AT, startS))

        /** A provider film not (necessarily) in the films list (the highlight, Continue watching), from second [startS]. */
        fun provider(ctx: Context, f: uk.berrie.tv.data.Film, startS: Double = 0.0, showId: String? = null) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(MODE, "film").putExtra(FILM, f.id)
                .putExtra(FILM_JSON, uk.berrie.tv.data.json.encodeToString(uk.berrie.tv.data.Film.serializer(), f))
                .putExtra(AT, startS).putExtra(SHOW, showId))

        /** An episode of a series (a provider film); at its end the next one starts after a 10 s countdown. [startS] null: resume. */
        fun episode(ctx: Context, show: uk.berrie.tv.data.SeriesShow, ep: uk.berrie.tv.data.SeriesEpisode, startS: Double? = null) =
            provider(ctx, uk.berrie.tv.data.Series.episodeFilm(show, ep), startS ?: uk.berrie.tv.data.Series.resumeAt(ep) ?: 0.0, show.id)

        /** A video of the Adult section (GET /adult/stream/<id>, with the Adult key). */
        fun adult(ctx: Context, item: uk.berrie.tv.data.AdultItem) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(MODE, "adult")
                .putExtra(ADULT, uk.berrie.tv.data.json.encodeToString(uk.berrie.tv.data.AdultItem.serializer(), item)))

        /** A running recording, a few seconds behind live (no provider stream needed). */
        fun recordingLive(ctx: Context, id: Long, title: String, fromStart: Boolean = false) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(MODE, "reclive")
                .putExtra(REC, id).putExtra(TITLE, title).putExtra(FROM_START, fromStart))
    }

    private val app: AppState by lazy { appState }
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var playerView: PlayerView? = null
    private val isTv by lazy { AppState.isTv(this) }

    private var mode by mutableStateOf("live")
    private var group by mutableStateOf<ChannelGroup?>(null)
    private var variant by mutableStateOf<Channel?>(null)
    private var previousKey: String? = null
    private var recording by mutableStateOf<Recording?>(null)
    private var film by mutableStateOf<uk.berrie.tv.data.Film?>(null)
    /** Finished recordings and films: seekable, with progress. */
    private val vod get() = mode == "recording" || mode == "film" || mode == "adult"
    /** The split screen can be on: live TV, or a recording (finished or still being recorded) in the first screen. */
    private val splitMode get() = mode == "live" || mode == "recording" || mode == "reclive"
    /** The show of the episode playing (the next one follows at the end), null for other films. */
    private var showId: String? = null
    /** The next episode, counting down [nextLeft] seconds before it starts (Back cancels). */
    private var nextUp by mutableStateOf<Pair<uk.berrie.tv.data.SeriesShow, uk.berrie.tv.data.SeriesEpisode>?>(null)
    private var nextLeft by mutableStateOf(10)
    private var nextJob: Job? = null
    private var liveRec by mutableStateOf<RecordingRef?>(null)
    private var title by mutableStateOf("")
    private var error by mutableStateOf<String?>(null)
    private var busyRec by mutableStateOf<RecordingRef?>(null)
    private var showList by mutableStateOf(false)
    private var showOptions by mutableStateOf(false)
    private var digits by mutableStateOf("")
    private var controllerVisible by mutableStateOf(false)
    /** Android TV: the buttons on the screen (▲), for remotes without ⏪ ⏩ ⏸ and CH+/CH−; hidden after 10 s unused. */
    private var tvButtons by mutableStateOf(false)
    private var tvButtonsJob: Job? = null
    private fun tvButtonsShow() {
        tvButtons = true
        playerView?.hideController()
        tvButtonsJob?.cancel()
        tvButtonsJob = lifecycleScope.launch { delay(10_000); if (!paused) tvButtons = false }
    }
    private var inPip by mutableStateOf(false)
    /** The live info panel (data/LiveMatch.kt) and the split screen's second player (SecondScreen.kt). */
    private val info by lazy { uk.berrie.tv.data.LiveInfo(lifecycleScope, { app.api }, { app.lang.value }) }
    private val second by lazy {
        SecondScreen(this, app, lifecycleScope, { player }, { playerView }) { msg -> splitFailed(msg) }
    }
    /** The match id of the intent, for the next live channel that starts. */
    private var pendingMatch: String? = null
    private var showSplitSettings by mutableStateOf(false)
    /** The split screen's buttons (phone: a tap shows them; TV: ▲). */
    private var splitBar by mutableStateOf(false)
    private var splitBarJob: Job? = null
    /** A message of the split screen with "Match info" as the way out (busy, one stream, the device). */
    private var splitMessage by mutableStateOf<String?>(null)
    private var blurShot by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    private var infoLongPress = false
    private var sleepAt by mutableStateOf<Long?>(null)
    private var buffering by mutableStateOf(false)
    private var letRecord by mutableStateOf(setOf<Long>())
    /** "Watch & record": when this recording starts, keep watching it from the recording (no provider stream). */
    private var followId = -1L
    /** Download to offer for deletion after watching. */
    private var askDelete by mutableStateOf<uk.berrie.tv.download.Downloads.Info?>(null)
    private var deleteAsked = false
    /** Rate after watching (data/Rate.kt): the question shown, and whether it came this time already. */
    private var askRate by mutableStateOf<uk.berrie.tv.data.RateAsk?>(null)
    private var rateAsked = false

    private fun currentDownload(): uk.berrie.tv.download.Downloads.Info? = when (mode) {
        "recording" -> recording?.let { uk.berrie.tv.download.Downloads.of(app, it) }
        "reclive" -> liveRec?.let { uk.berrie.tv.download.Downloads.ofId(app, it.id) }
        else -> null
    }?.takeIf { it.done }

    /** The film (not an episode) or recording playing, to ask "did you like it?" about. */
    private fun rateItem(): uk.berrie.tv.data.RateAsk? = when (mode) {
        "film" -> film?.let { uk.berrie.tv.data.Rate.ofFilm(it, episode = showId != null) }
        "recording" -> recording?.let { uk.berrie.tv.data.Rate.ofRecording(it) }
        else -> null
    }

    /** Watched to the end (or leaving after 95 %): "did you like it?", once per film or recording. */
    private fun offerRate(ended: Boolean = false): Boolean {
        if (rateAsked) return false
        val item = rateItem() ?: return false
        val dur = (film?.durationS ?: recording?.durationS)?.takeIf { it > 0 } ?: ((player?.duration?.takeIf { it > 0 } ?: 0L) / 1000.0)
        if (!uk.berrie.tv.data.Rate.finished(positionS(), dur, ended || player?.playbackState == Player.STATE_ENDED)) return false
        if (!app.ratings.shouldAsk(item)) return false
        rateAsked = true
        askRate = item
        player?.pause()
        return true
    }

    /** The question answered (or "not now"): on to what leaving does. */
    private fun rateDone() {
        askRate = null
        if (!offerDelete()) finish()
    }

    /** Leaving after watching (almost) all of a downloaded recording: offer to free the space. */
    private fun offerDelete(): Boolean {
        if (deleteAsked) return false
        val dl = currentDownload() ?: return false
        val r = recording
        val dur = r?.durationS?.takeIf { it > 0 } ?: ((player?.duration ?: 0L) / 1000.0)
        if (player?.playbackState != Player.STATE_ENDED && (dur <= 0 || positionS() < dur * 0.95)) return false
        deleteAsked = true
        askDelete = dl
        player?.pause()
        return true
    }
    private var nowS by mutableStateOf(Fmt.now())
    /** Paused by the viewer (films, recordings): the bar stays with "Paused". */
    private var paused by mutableStateOf(false)
    /** The subtitles of the film playing, and the one on (null: off). */
    private var subs by mutableStateOf(uk.berrie.tv.data.SubtitleList())
    private var subtitle by mutableStateOf<uk.berrie.tv.data.SubtitleItem?>(null)
    private var subtitleFile: java.io.File? = null
    private var subJob: Job? = null
    private var showCast by mutableStateOf(false)
    /** Playing a download of this film from the device. */
    private var filmDownload: uk.berrie.tv.download.Downloads.Info? = null
    private var showSubSettings by mutableStateOf(false)

    /** §8 Ears only (phone): sound only, also with the screen off (media notification). */
    private var ears by mutableStateOf(false)
    /** The server has no sound-only stream (or it failed): live plays the normal stream without its picture. */
    private var earsFallback by mutableStateOf(false)
    private var earsSaid = false
    /** Live plays `/audio/live/<id>` now. */
    private var earsAudio by mutableStateOf(false)

    /** §9 Equal volume (Android TV): off for this video after it failed. */
    private val equalFx = EqualVolumeFx()
    private var equalFailed = false

    private var triedDirect = false
    private var sources: List<Source> = emptyList()
    private var sourceIndex = 0
    private var baseOffset = 0.0
    private var startByte = 0L
    private var digitJob: Job? = null
    /** Live: watches the start of the quality playing (no data / too slow -> the next quality). */
    private var startWatch: StartWatch? = null
    /** Every bit of data of the live stream counts as "data arrives" for [startWatch]. */
    private val transfer = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) { startWatch?.data() }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) { startWatch?.data() }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme(forceDark = true) { Screen() } }
        handle(intent)
        lifecycleScope.launch { app.status.collect { onStatus(it) } }
        lifecycleScope.launch { progressLoop() }
        lifecycleScope.launch { sleepLoop() }
        lifecycleScope.launch { while (true) { nowS = Fmt.now(); delay(10_000) } }
        lifecycleScope.launch { startLoop() }
        lifecycleScope.launch { watchTimeLoop() }
        lifecycleScope.launch { tickLoop() }
        lifecycleScope.launch { blurLoop() }
        // a kids profile's time is up: stop and leave (the app's screen shows "Time's up", more time with the parent PIN)
        lifecycleScope.launch { app.timeUp.collect { up -> if (up) { saveProgress(); player?.stop(); finish() } } }
        RadioPlayer.stop(this)          // TV and the radio do not play at once
        if (!isTv) androidx.core.content.ContextCompat.registerReceiver(this, pipReceiver,
            android.content.IntentFilter(PIP_TOGGLE), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** The play/pause button of the picture-in-picture window. */
    private val pipReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { togglePlay() }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playWhenReady) p.pause() else {
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            p.play()
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val playing = player?.playWhenReady == true
        val action = android.app.RemoteAction(
            android.graphics.drawable.Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
            if (playing) T("Pause") else T("Play"), if (playing) T("Pause") else T("Play"),
            android.app.PendingIntent.getBroadcast(this, 7, Intent(PIP_TOGGLE).setPackage(packageName), android.app.PendingIntent.FLAG_IMMUTABLE),
        )
        return PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).setActions(listOf(action)).apply {
            if (android.os.Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(!isTv && playing && mode != "adult" && !ears)
        }.build()
    }

    private fun updatePip() { if (!isTv) runCatching { setPictureInPictureParams(pipParams()) } }

    private fun enterPip() { runCatching { enterPictureInPictureMode(pipParams()) } }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra(MODE) == null) return      // the ears-only notification: just back to the player
        saveProgress()
        handle(intent)
    }

    private fun handle(i: Intent) {
        // a kids profile whose time is up today: nothing starts
        if (app.blockedByTime()) { finish(); return }
        error = null
        subJob?.cancel(); subs = uk.berrie.tv.data.SubtitleList(); subtitle = null; subtitleFile = null; filmDownload = null
        cancelNext(); showId = null
        equalFailed = false
        if (i.getStringExtra(MODE) != "live") { tsDrop(); info.forget(); second.close() }   // not live TV any more: the Pi need not keep the channel
        when (i.getStringExtra(MODE)) {
            "recording" -> {
                val r = app.library.value?.firstOrNull { it.id == i.getLongExtra(REC, -1) } ?: return finish()
                startByte = i.getLongExtra(BYTE, 0)
                baseOffset = if (startByte > 0) i.getDoubleExtra(OFFSET, 0.0) else 0.0
                playRecording(r, resume = i.getBooleanExtra(RESUME, false))
            }
            "film" -> {
                val f = i.getStringExtra(FILM_JSON)?.let { runCatching { uk.berrie.tv.data.json.decodeFromString(uk.berrie.tv.data.Film.serializer(), it) }.getOrNull() }
                    ?: app.films.value?.items?.firstOrNull { it.id == i.getStringExtra(FILM) } ?: return finish()
                showId = i.getStringExtra(SHOW)
                playFilm(f, i.getDoubleExtra(AT, 0.0))
            }
            "adult" -> {
                val item = i.getStringExtra(ADULT)?.let { runCatching { uk.berrie.tv.data.json.decodeFromString(uk.berrie.tv.data.AdultItem.serializer(), it) }.getOrNull() }
                    ?: return finish()
                playAdult(item)
            }
            "reclive" -> playRecordingLive(
                RecordingRef(i.getLongExtra(REC, -1), i.getStringExtra(TITLE) ?: ""), i.getBooleanExtra(FROM_START, false))
            else -> app.groupByKey(i.getStringExtra(KEY) ?: "")?.let { g ->
                followId = i.getLongExtra(FOLLOW, -1)
                pendingMatch = i.getStringExtra(MATCH)
                playLive(g, g.variants.firstOrNull { it.id == i.getLongExtra(VARIANT, -1) })
                val sc = i.getLongExtra(SECOND, -1)
                if (sc > 0) app.groupOf(sc)?.let { sg -> openSecond(sg, sc, null) }
            } ?: finish()
        }
    }

    private fun ensurePlayer(live: Boolean): ExoPlayer {
        val buffer = app.settings.value.bufferSeconds
        val tag = (if (live) "live" else "vod") + buffer
        player?.let { p ->
            if (p.getTag() == tag) return p
            equalFx.release()
            p.release(); session?.release(); session = null
        }
        return Players.create(this, live, buffer).also { p ->
            p.setTag(tag)
            p.addListener(listener)
            player = p
            // ears only: the background service has the session (and the notification)
            if (ears) startEarsService(p) else session = MediaSession.Builder(this, p).setId("tvproxy-${System.nanoTime()}").build()
            playerView?.player = p
            videoTrack(p)
            applyEqualVolume()
        }
    }

    // --- §8 ears only (phone) ----------------------------------------------------------

    /** Films, recordings and live: a button on the player (not the Adult section). */
    private fun earsAllowed() = !isTv && mode != "adult" && partnerWhy() == null

    /**
     * A partner channel plays (docs/PARTNER.md 6): pause live TV, ears only and Cast are not there for it; the short
     * reason on those buttons ("Not for Turkey channels"), else null.
     */
    private fun partnerWhy(): String? = if (mode == "live") uk.berrie.tv.data.SourceLogic.unsupported(variant) else null

    private fun partnerToast() { partnerWhy()?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() } }

    private fun startEarsService(p: ExoPlayer) {
        val open = android.app.PendingIntent.getActivity(this, 3, Intent(this, PlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        RadioService.startEars(this, p, { title }, open) { runOnUiThread { saveProgress(); finish() } }
    }

    /** The picture off while ears only is on (live from the normal stream, films, recordings). */
    private fun videoTrack(p: ExoPlayer) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, ears).build()
    }

    /** Ears only on/off: live switches to the sound-only stream (and back); films and recordings turn the picture off. */
    private fun switchEars(on: Boolean) {
        if (on == ears || (on && !earsAllowed())) return
        ears = on
        val p = player
        if (on) {
            session?.release(); session = null
            if (p != null) startEarsService(p)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            RadioService.stopEars(this)
            if (p != null && session == null) session = MediaSession.Builder(this, p).setId("tvproxy-${System.nanoTime()}").build()
            if (p?.isPlaying == true) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        p?.let { videoTrack(it) }
        updatePip()
        if (mode == "live" && busyRec == null) group?.let { playLive(it, variant) }      // the sound-only stream, or back to the picture
        else if (on) Toast.makeText(this, EarsOnly.note(live = false, fallback = false), Toast.LENGTH_SHORT).show()
    }

    // --- §9 equal volume (Android TV) ------------------------------------------------------

    private fun applyEqualVolume() {
        if (!isTv) return
        val p = player ?: return
        val mode = if (equalFailed) EqualVolume.OFF else app.settings.value.equalVolume
        val ok = equalFx.apply(p.audioSessionId, mode, p.audioFormat?.channelCount ?: 2)
        if (!ok) {
            equalFailed = true
            equalFx.release()
            Toast.makeText(this, EqualVolume.FAILED, Toast.LENGTH_LONG).show()
        }
    }

    private fun setEqualVolume(mode: String) {
        equalFailed = false
        app.launch { app.sessions.update { it.copy(equalVolume = mode) } }
        // the setting is saved in the background: apply this mode now
        val p = player ?: return
        val ok = equalFx.apply(p.audioSessionId, mode, p.audioFormat?.channelCount ?: 2)
        if (!ok) { equalFailed = true; equalFx.release(); Toast.makeText(this, EqualVolume.FAILED, Toast.LENGTH_LONG).show() }
    }

    private val tags = HashMap<ExoPlayer, String>()
    private fun ExoPlayer.getTag() = tags[this]
    private fun ExoPlayer.setTag(t: String) { tags[this] = t }

    // --- live ------------------------------------------------------------------

    /** [tried]: the qualities of [g] that did not start (the fallback goes on with the next one). */
    private fun playLive(g: ChannelGroup, v: Channel? = null, tried: List<Long> = emptyList()) {
        if (group?.key != g.key) previousKey = group?.key
        mode = "live"; group = g; recording = null; film = null; liveRec = null; error = null; triedDirect = false
        startWatch = null
        tsPausedAt = null; tsShiftAt = null; tsSeekAt = null; tsSeekJob?.cancel()
        val chosen = v ?: g.pick(app.settings.value.preferQuality, app.isMetered())
        variant = chosen
        title = g.name
        info.find(g.ids, pendingMatch.also { pendingMatch = null })
        second.firstChanged()
        app.launch { app.sessions.update { it.copy(lastChannelKey = g.key) } }
        if (tried.isEmpty()) app.addRecent("live", g.key)          // Today: Last watched (this profile)
        // a recording on this same channel shares the one provider stream (server side): not busy
        val busy = app.status.value.takeIf { it.state == "recording" }?.recording?.takeIf { it.channel != chosen.name }
        if (busy != null && busy.id == followId) { playRecordingLive(busy, false); return }
        if (busy != null) { showBusy(busy); return }
        busyRec = null
        if (uk.berrie.tv.data.SourceLogic.isPartner(chosen.source)) tsDrop()      // no pause live TV for a partner channel
        else if (tsCid != chosen.id || tsJob?.isActive != true) tsKeep(chosen.id)     // pause & rewind: the Pi keeps this channel
        val url = chosen.streams.ts.ifBlank { chosen.streams.direct }
        val p = ensurePlayer(live = true)
        // L12: the audio language chosen earlier on this channel, else the device default
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setPreferredAudioLanguage(app.settings.value.audioByChannel[g.key])
            .build()
        startWatch = StartWatch(g, chosen, tried + chosen.id)
        val api = app.api
        earsAudio = ears && !earsFallback && api != null
        if (earsAudio && api != null) {
            // ears only: the channel's sound only (≈ 0.1 GB/hour)
            p.setMediaSource(Players.audio(api, api.audioLiveUrl(chosen.id), transfer))
            p.prepare(); p.play()
            return
        }
        p.setMediaSource(Players.live(app.api, url, uk.berrie.tv.data.SourceLogic.liveHls(chosen), transfer))
        p.prepare(); p.play()
    }

    /**
     * The next quality of the channel that was not tried yet, with a short message ("4K does
     * not run now · FHD instead"); false when there is none. Never once the picture runs.
     */
    private fun nextQuality(w: StartWatch, why: String): Boolean {
        if (startWatch !== w || mode != "live") return false
        val next = w.next() ?: return false
        app.reportError("player", "Quality ${w.variant.quality.ifBlank { "SD" }} of ${w.group.name} did not start ($why), " +
            "trying ${next.quality.ifBlank { "SD" }}", "", w.group.name)
        Toast.makeText(this, w.message(next), Toast.LENGTH_SHORT).show()
        playLive(w.group, next, w.tried)
        return true
    }

    /** Every second while a live channel starts: no data for 12 s or no picture after 45 s -> the next quality. */
    private suspend fun startLoop() {
        while (true) {
            delay(1000)
            val w = startWatch ?: continue
            if (w.started || mode != "live" || busyRec != null || error != null || player?.playWhenReady != true) continue
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !inPip) continue
            val why = w.verdict() ?: continue
            nextQuality(w, why)          // nothing left to try: keep waiting on this one
        }
    }

    /** Favourites "Most watched": +30 s every 30 s while live TV plays (not paused, picture running). */
    private suspend fun watchTimeLoop() {
        while (true) {
            delay(Favourites.TICK * 1000L)
            val g = group ?: continue
            if (mode == "live" && busyRec == null && player?.isPlaying == true && startWatch?.started == true) app.addWatch(g.key)
        }
    }

    private fun showBusy(r: RecordingRef) {
        startWatch = null
        tsDrop()                   // the recording has the connection
        busyRec = r
        player?.stop()
    }

    private fun zap(step: Int) {
        val list = visibleGroups()
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.key == group?.key }.coerceAtLeast(0)
        playLive(list[(i + step + list.size) % list.size])
    }

    private fun visibleGroups(): List<ChannelGroup> {
        val hidden = app.settings.value.hiddenGroups
        return app.groups.value.filter { it.group !in hidden || it.key == group?.key }
    }

    private fun lastChannel() {
        previousKey?.let { k -> app.groupByKey(k)?.let { playLive(it) } }
    }

    private fun digit(d: Int) {
        digits = (digits + d).takeLast(4)
        digitJob?.cancel()
        digitJob = lifecycleScope.launch {
            delay(1500)
            val n = digits.toIntOrNull()
            digits = ""
            val target = n?.let { num -> app.groups.value.firstOrNull { it.number == num } ?: app.groups.value.firstOrNull { it.number >= num } }
            target?.let { playLive(it) }
        }
    }

    private fun onStatus(s: StreamStatus) {
        if (mode != "live" || group == null) return
        val rec = s.recording.takeIf { s.state == "recording" && it?.channel != variant?.name }   // same channel: shared
        if (rec != null && rec.id == followId) playRecordingLive(rec, false)     // watch & record: switch over
        else if (rec != null && busyRec == null) showBusy(rec)
        else if (rec == null && busyRec != null) group?.let { playLive(it, variant) }   // stream free again
    }

    // --- pause & rewind live TV (app/timeshift.py; webOS tsKeep … tsProgrammeStart) ---------------------------
    // While a channel plays the device renews a lease every minute (POST /timeshift/<channel>); the Pi then keeps the
    // last part (up to 90 min) on disk. Pause = remember the moment on screen; play = the channel from that moment out
    // of the Pi's buffer (/timeshift/<channel>/stream?at=…); ◀ ▶ = 30 s back / forward; "Live" = back to live.

    /** The channel the lease is for (0: none), the oldest moment kept, the server clock minus the device clock. */
    private var tsCid = 0L
    private var tsSince = 0.0
    private var tsSkew = 0.0
    /** The Pi keeps this channel: pause and rewind can play from its buffer. */
    private var tsOk by mutableStateOf(false)
    private var tsJob: Job? = null
    /** Paused by the viewer: the moment on screen then (server time). */
    private var tsPausedAt by mutableStateOf<Double?>(null)
    /** Playing from the buffer: the moment the stream started at (null: live). */
    private var tsShiftAt by mutableStateOf<Double?>(null)
    /** ◀ ▶ pressed: where the picture will go (after a short wait for more presses). */
    private var tsSeekAt by mutableStateOf<Double?>(null)
    private var tsSeekJob: Job? = null
    /** Redraws the "behind live" count (every second while not live). */
    private var tsTick by mutableStateOf(0)

    private fun tsNow() = Timeshift.serverNow(System.currentTimeMillis() / 1000.0, tsSkew)
    private fun tsShifted() = mode == "live" && (tsShiftAt != null || tsPausedAt != null || tsSeekAt != null)
    private fun tsOnScreen() = Timeshift.onScreen(tsNow(), tsPausedAt, tsShiftAt, (player?.currentPosition ?: 0L) / 1000.0)

    /** Ask the Pi to keep channel (quality) [cid], now and every minute while it plays here. */
    private fun tsKeep(cid: Long) {
        if (tsCid != cid) { tsSince = 0.0; tsOk = false }
        tsCid = cid
        tsJob?.cancel()
        tsJob = lifecycleScope.launch {
            while (isActive && mode == "live" && variant?.id == cid) {
                val api = app.api ?: break
                runCatching { api.timeshiftKeep(cid) }.onSuccess { r ->
                    if (tsCid == cid) {
                        tsOk = r.buffering
                        if (r.buffering) { tsSince = r.since; tsSkew = Timeshift.skew(r, System.currentTimeMillis() / 1000.0) }
                    }
                }.onFailure { if (tsCid == cid) tsOk = false }      // 409: a recording on another channel needs the connection
                delay(Timeshift.RENEW_MS)
            }
        }
    }

    /** Leaving the channel: the Pi ends the buffer at once (frees the provider connection). */
    private fun tsDrop() {
        tsJob?.cancel(); tsJob = null
        tsSeekJob?.cancel(); tsSeekJob = null
        val cid = tsCid
        tsCid = 0; tsSince = 0.0; tsOk = false
        tsPausedAt = null; tsShiftAt = null; tsSeekAt = null
        if (cid > 0) app.api?.let { api -> app.launch { runCatching { api.timeshiftDrop(cid) } } }
    }

    /** Play the channel from moment [at] out of the Pi's buffer (or live, when [at] is about now). */
    private fun tsPlay(at: Double) {
        tsPausedAt = null; tsSeekAt = null
        val v = variant ?: return
        val api = app.api
        val start = Timeshift.startAt(tsNow(), tsSince, at, tsOk)
        if (start == null || api == null) { tsLive(); return }
        tsShiftAt = start
        startWatch = null              // no quality fallback for the buffer
        error = null
        val p = ensurePlayer(live = true)
        p.setMediaSource(Players.source(api, api.timeshiftUrl(v.id, start), live = true))
        p.prepare(); p.play()
    }

    /** Back to live. */
    private fun tsLive() {
        tsPausedAt = null; tsShiftAt = null; tsSeekAt = null; tsSeekJob?.cancel()
        group?.let { playLive(it, variant) }
    }

    private fun tsPause() {
        if (tsPausedAt != null || busyRec != null || error != null) return
        tsPausedAt = tsOnScreen()
        player?.pause()
    }

    private fun tsResume() {
        val at = tsPausedAt ?: tsOnScreen()
        tsPausedAt = null
        if (!tsOk) { tsLive(); return }
        tsPlay(at)
    }

    private fun tsToggle() { if (partnerWhy() != null) partnerToast() else if (tsPausedAt != null) tsResume() else tsPause() }

    /** The timeshift of a recording that is being recorded: the file grows while we watch it, so
     * we ask the server for the bytes at that moment. */
    private fun recLiveAt(at: Double) {
        val r = liveRec ?: return
        val api = app.api ?: return
        val p = ensurePlayer(live = true)
        p.setMediaSource(Players.source(api, api.liveUrl(r.id, false, at), live = true))
        p.prepare(); p.play()
    }

    /** A minute back in the recording that is being recorded. */
    private fun recLiveSeek(delta: Double) {
        recLiveAt(tsNow() + delta)
    }

    /** Back to the live edge of the recording that is being recorded. */
    private fun recLiveLive() {
        recLiveAt(tsNow())
    }

    /** ◀ ▶: [delta] seconds; the picture follows after 0.8 s without another press. */
    private fun tsSeek(delta: Double) {
        if (!tsOk) { Toast.makeText(this, T("Rewinding starts a moment after the channel starts"), Toast.LENGTH_SHORT).show(); return }
        val from = tsSeekAt ?: tsOnScreen()
        tsSeekAt = Timeshift.seek(tsNow(), tsSince, from, delta)
        tsSeekJob?.cancel()
        tsSeekJob = lifecycleScope.launch {
            delay(800)
            val at = tsSeekAt ?: return@launch
            if (mode == "live") tsPlay(at)
        }
    }

    /** The programme on now, when the buffer holds its start. */
    private fun tsProgramme(): uk.berrie.tv.data.Programme? {
        val prog = group?.let { app.nowFor(it) }?.now ?: return null
        return prog.takeIf { Timeshift.canStartProgramme(tsSince, it.start, tsOk) }
    }

    /** The every-second work: the "behind live" count and the "Skip ads" button. */
    private suspend fun tickLoop() {
        while (true) {
            delay(1000)
            if (tsShifted()) tsTick++
            adNow = adCheck()
        }
    }

    // --- skipping ads (app/adskip.py; webOS adNow, checkAds, skipAds) ------------------------------------------

    /** The ad break playing now (a recording the Pi found breaks in), shown as "⏭ Skip ads". */
    private var adNow by mutableStateOf<uk.berrie.tv.data.AdBreak?>(null)

    private fun adCheck(): uk.berrie.tv.data.AdBreak? {
        val r = recording ?: return null
        if (mode != "recording" || r.ads.isEmpty() || error != null) return null
        return uk.berrie.tv.data.AdSkip.at(r.ads, positionS())
    }

    /** Jump to the end of the break playing (false: none). */
    private fun skipAds(): Boolean {
        val a = adCheck() ?: return false
        Toast.makeText(this, uk.berrie.tv.data.AdSkip.skippedText(a, positionS()), Toast.LENGTH_SHORT).show()
        adNow = null
        jump(a.endByte, a.endS)
        return true
    }

    // --- recordings ---------------------------------------------------------------

    private fun playRecording(r: Recording, resume: Boolean) {
        firstEnded = false
        mode = "recording"; recording = r; film = null; liveRec = null; group = null; busyRec = null; error = null
        title = r.title
        sources = app.orderedSources(r)
        sourceIndex = 0
        if (sources.isEmpty() && uk.berrie.tv.download.Downloads.of(app, r)?.done != true) { error = T("This recording is not available from here"); return }
        val at = if (resume && startByte == 0L) ((r.resumeAt ?: 0.0) * 1000).toLong() else 0L
        startSource(at)
    }

    /**
     * A film from the home server, or a provider film through this server (/vod, with Range).
     * MP4/MKV/WebM/AVI: ExoPlayer seeks in the file itself; TS (archived recordings): as
     * recordings, by constant bitrate.
     */
    private fun playFilm(f: uk.berrie.tv.data.Film, startS: Double) {
        mode = "film"; film = f; recording = null; liveRec = null; group = null; busyRec = null; error = null
        title = f.title
        startByte = 0; baseOffset = 0.0
        sources = app.orderedSources(f)
        sourceIndex = 0
        filmDownload = uk.berrie.tv.download.Downloads.ofFilm(app, f)?.takeIf { !it.failed }
        if (subtitle != null && subs.items.none { it.id == subtitle?.id }) subtitle = null
        if (sources.isEmpty() && filmDownload?.done != true) {
            error = if (f.provider) T("Cannot play this film: not signed in to the server") else T("Only at home: this film is on srv01, which is not reachable from here")
            return
        }
        startSource((startS * 1000).toLong())
        loadSubtitles(f)
    }

    /** The film's subtitles; the language used last goes on by itself when this film has it. */
    private fun loadSubtitles(f: uk.berrie.tv.data.Film) {
        subJob?.cancel()
        subs = uk.berrie.tv.data.SubtitleList(); subtitle = null; subtitleFile = null
        if (!uk.berrie.tv.data.DetailsLogic.canAsk(f)) return
        subJob = lifecycleScope.launch {
            val l = app.guard(quiet = true) { if (f.vod != null) it.subtitles(vod = f.vod) else it.subtitles(film = f.id) } ?: return@launch
            if (film?.id != f.id) return@launch
            subs = l
            uk.berrie.tv.data.Subtitles.choose(l.items, app.subtitleLang(), app.settings.value.subtitles)?.let { setSubtitle(it, remember = false) }
        }
    }

    /** Turns subtitle [item] on (null: off): fetched to the device first, so a failure never stops the film. */
    private fun setSubtitle(item: uk.berrie.tv.data.SubtitleItem?, remember: Boolean = true) {
        if (remember) app.setSubtitleLang(item?.lang?.lowercase() ?: uk.berrie.tv.data.Subtitles.OFF)
        val f = film ?: return
        if (item == null) {
            subtitle = null; subtitleFile = null
            player?.let { p -> p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
            startSource(player?.currentPosition ?: 0)
            return
        }
        lifecycleScope.launch {
            val r = app.attempt { it.subtitleVtt(item.id) }
            val text = r.getOrNull()
            if (text == null || film?.id != f.id) {
                if (remember) Toast.makeText(this@PlayerActivity, T("Subtitles not available: %s", T(r.exceptionOrNull()?.message ?: "")), Toast.LENGTH_LONG).show()
                return@launch
            }
            val file = java.io.File(cacheDir, "subs").apply { mkdirs() }.resolve(item.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".vtt")
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { file.writeText(text) } }.onFailure { return@launch }
            subtitle = item; subtitleFile = file
            player?.let { p ->
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(item.lang).build()
            }
            startSource(player?.currentPosition ?: 0)
        }
    }

    private fun subtitleConfig(): androidx.media3.common.MediaItem.SubtitleConfiguration? {
        val s = subtitle ?: return null
        val file = subtitleFile ?: return null
        return androidx.media3.common.MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(file))
            .setMimeType(androidx.media3.common.MimeTypes.TEXT_VTT).setLanguage(s.lang).setLabel(s.name.ifBlank { s.lang })
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
    }

    /** A video of the Adult section: through this server, seekable (MP4), no progress. */
    private fun playAdult(item: uk.berrie.tv.data.AdultItem) {
        val api = app.api ?: return finish()
        mode = "adult"; recording = null; liveRec = null; group = null; busyRec = null; error = null
        film = uk.berrie.tv.data.Film(id = "a${item.id}", title = item.title, container = "mp4", durationS = item.durationS)
        title = item.title
        startByte = 0; baseOffset = 0.0
        // the video was downloaded to this device: play it from there (no connection needed)
        val dl = uk.berrie.tv.download.Downloads.ofId(app, item.id)?.takeIf { !it.failed && it.done }
        if (dl != null) {
            val p = ensurePlayer(live = false)
            p.setMediaSource(Players.cached(dl.uri, dl.key, 0))
            p.prepare(); p.play()
            return
        }
        sources = listOf(Source(where = "server", url = api.adultStreamUrl(item.id)))
        sourceIndex = 0
        startSource(0)
    }

    // --- series: the next episode -----------------------------------------------------

    /** At the end of an episode: the next one after a 10 s countdown (Play now, or Back / Cancel). */
    private fun offerNext(): Boolean {
        val sid = showId ?: return false
        val f = film ?: return false
        val show = app.series.value?.items?.firstOrNull { it.id == sid } ?: return false
        val next = uk.berrie.tv.data.Series.nextEpisode(show, f.id)
        if (next == null) { app.say(T("The end of ") + show.title); return false }
        nextUp = show to next; nextLeft = 10
        nextJob?.cancel()
        nextJob = lifecycleScope.launch {
            while (nextLeft > 0) { delay(1000); nextLeft-- }
            playNext()
        }
        return true
    }

    private fun playNext() {
        val (show, ep) = nextUp ?: return
        cancelNext()
        showId = show.id
        playFilm(uk.berrie.tv.data.Series.episodeFilm(show, ep), uk.berrie.tv.data.Series.resumeAt(ep) ?: 0.0)
    }

    private fun cancelNext() { nextJob?.cancel(); nextJob = null; nextUp = null }

    private fun startSource(positionMs: Long) {
        film?.let { f ->
            val dl = filmDownload?.takeIf { sourceIndex == 0 && mode == "film" }
            if (dl != null) {          // downloaded (or downloading): from the device, the network only for the rest
                val p = ensurePlayer(live = false)
                p.setMediaSource(Players.film(this, app.api, dl.uri, subtitleConfig(), dl.key), positionMs)
                p.prepare(); p.play()
                return
            }
            val src = sources.getOrNull(sourceIndex) ?: return
            val p = ensurePlayer(live = false)
            val sub = subtitleConfig()
            p.setMediaSource(when {
                f.nativeSeek && sub != null -> Players.film(this, app.api, src.url, sub)
                f.nativeSeek -> Players.file(app.api, src.url)
                else -> Players.source(app.api, src.url, live = false)
            }, positionMs)
            p.prepare(); p.play()
            return
        }
        val r = recording
        val dl = r?.let { uk.berrie.tv.download.Downloads.of(app, it) }?.takeIf { !it.failed && sourceIndex == 0 }
        if (dl != null) {             // downloaded (or downloading): from the device, the network only for the rest
            val p = ensurePlayer(live = false)
            p.setMediaSource(Players.cached(dl.uri, dl.key, startByte), positionMs)
            p.prepare(); p.play()
            return
        }
        val src = sources.getOrNull(sourceIndex) ?: return
        val p = ensurePlayer(live = false)
        p.setMediaSource(Players.source(app.api, Players.skipUrl(src, startByte), live = false), positionMs)
        p.prepare(); p.play()
    }

    private fun jump(byte: Long, offset: Double) {
        val r = recording ?: return
        saveProgress()
        startByte = byte; baseOffset = if (byte > 0) offset else 0.0
        sourceIndex = 0
        sources = app.orderedSources(r)
        startSource(0)
    }

    private fun playRecordingLive(r: RecordingRef, fromStart: Boolean) {
        tsDrop()
        firstEnded = false
        mode = "reclive"; liveRec = r; recording = null; film = null; group = null; busyRec = null; error = null
        title = r.title.ifBlank { T("Recording") } + " · " + T("live")
        val api = app.api ?: return
        val dl = uk.berrie.tv.download.Downloads.ofId(app, r.id)?.takeIf { !it.failed }
        if (dl != null && fromStart) {        // downloading while it records: a buffer of everything recorded so far
            val p = ensurePlayer(live = false)
            p.setMediaSource(Players.cached(dl.uri, dl.key, 0))
            p.prepare(); p.play()
            return
        }
        val p = ensurePlayer(live = true)
        p.setMediaSource(Players.source(api, api.liveUrl(r.id, fromStart), live = true))
        p.prepare(); p.play()
    }

    /** What "Play on…" sends: the channel, the film/episode or the recording playing (null: cannot be sent). */
    private fun castItem(): uk.berrie.tv.data.CastItem? = when (mode) {
        "live" -> variant?.takeIf { partnerWhy() == null }?.id?.let { uk.berrie.tv.data.CastLogic.live(it) }
        "film" -> film?.let { uk.berrie.tv.data.CastLogic.film(it, showId) }
        "recording" -> recording?.let { uk.berrie.tv.data.CastLogic.recording(it.id) }
        else -> null
    }

    private fun positionS(): Double = baseOffset + (player?.currentPosition ?: 0L) / 1000.0

    private fun saveProgress(ended: Boolean = false) {
        if (mode == "adult") return
        if (mode == "film") {
            val f = film ?: return
            val pos = positionS()
            val dur = f.durationS.takeIf { it > 0 } ?: ((player?.duration?.takeIf { it > 0 } ?: 0L) / 1000.0)
            val watched = ended || (dur > 0 && pos >= dur * 0.95)
            if (pos < 5 && !watched) return
            app.saveFilmProgress(f, pos, dur, watched)
            return
        }
        val r = recording ?: return
        if (mode != "recording") return
        val pos = positionS()
        val dur = r.durationS.takeIf { it > 0 } ?: ((player?.duration ?: 0L) / 1000.0)
        val watched = ended || (dur > 0 && pos >= dur * 0.95)
        if (pos < 5 && !watched) return
        app.launch {
            val res = app.attempt { it.saveProgress(r.id, ProgressBody(pos, startByte, dur, watched)) }
            // offline (a download): kept on the device, sent when online again
            if ((res.exceptionOrNull() as? uk.berrie.tv.data.ApiException)?.code == "NETWORK" && startByte == 0L)
                app.keepOfflineProgress("r:${r.id}", pos, dur, watched)
        }
    }

    private suspend fun progressLoop() {
        while (true) {
            delay(15_000)
            if (player?.isPlaying == true) saveProgress()
        }
    }

    private suspend fun sleepLoop() {
        while (true) {
            delay(10_000)
            val at = sleepAt ?: continue
            if (System.currentTimeMillis() >= at) { saveProgress(); finish() }
        }
    }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() { startWatch?.started = true }

        override fun onAudioSessionIdChanged(audioSessionId: Int) { applyEqualVolume() }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { applyEqualVolume() }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // live TV paused or played some other way (the bar's button, picture-in-picture, a media key via the
            // session): remember the moment / play from it out of the Pi's buffer
            if (mode == "live" && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && busyRec == null &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                if (!playWhenReady && tsPausedAt == null) tsPausedAt = tsOnScreen()
                else if (playWhenReady && tsPausedAt != null) playerView?.post { if (tsPausedAt != null) tsResume() }
            }
            paused = !playWhenReady
            // paused: the bar stays (with "Paused") until playing again; live TV shows its own line ("⏸ Paused ·
            // −01:00 behind live") and leaves the keys free for ◀ ▶
            val keepBar = !playWhenReady && mode != "live"
            playerView?.let { v ->
                v.controllerShowTimeoutMs = if (keepBar) 0 else 5000
                if (keepBar && !inPip) v.showController()
            }
            updatePip()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            app.videoPlaying = isPlaying        // a kids profile's time counts while something plays
            // a channel without video (radio in the channel list): playing counts as "the picture runs"
            if (isPlaying && player?.currentTracks?.isTypeSelected(C.TRACK_TYPE_VIDEO) != true) startWatch?.started = true
            // keep the screen on while playing; normal screensaver when paused
            if (isPlaying && !ears) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); saveProgress() }
        }

        override fun onPlaybackStateChanged(state: Int) {
            buffering = state == Player.STATE_BUFFERING
            if (state == Player.STATE_ENDED && second.active && (mode == "recording" || mode == "reclive")) {
                if (mode == "recording") saveProgress(ended = true)
                firstEnded = true                      // the split screen stays: "Ended" with Replay / Close
                return
            }
            if (state == Player.STATE_ENDED) {
                val rating = mode != "live" && offerRate(ended = true)
                if (mode != "live" && !rating) offerDelete()
                when (mode) {
                    "recording" -> saveProgress(ended = true)
                    "film" -> { saveProgress(ended = true); if (!rating) offerNext() }
                    "adult" -> error = T("The video has ended")
                    "reclive" -> error = T("The recording has ended")
                    "live" -> group?.let { playLive(it, variant) }      // stream closed: reconnect
                }
            }
            if (state == Player.STATE_READY) error = null
        }

        override fun onPlayerError(e: PlaybackException) {
            val code = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            when (mode) {
                "live" -> {
                    // the buffer is gone (the Pi stopped keeping it): live again
                    if (tsShiftAt != null) {
                        Toast.makeText(this@PlayerActivity, T("The paused part is not available"), Toast.LENGTH_SHORT).show()
                        tsLive()
                        return
                    }
                    // ears only: no sound-only stream on this server (404) or it failed: the normal stream without picture
                    if (earsAudio) {
                        earsAudio = false; earsFallback = true
                        if (!earsSaid) { earsSaid = true; Toast.makeText(this@PlayerActivity, EarsOnly.FALLBACK, Toast.LENGTH_LONG).show() }
                        group?.let { playLive(it, variant) }
                        return
                    }
                    // before the first picture: the next quality (a busy stream or a closed channel stays an error)
                    val w = startWatch
                    if (w != null && !w.started && code != 503 && code != 403 && nextQuality(w, "error ${code ?: e.errorCodeName}")) return
                    val v = variant
                    if (!triedDirect && v != null && v.streams.direct.isNotBlank() && v.streams.ts.isNotBlank()) {
                        triedDirect = true
                        player?.setMediaSource(Players.source(app.api, v.streams.direct, live = true, transfer = transfer))
                        player?.prepare(); player?.play()
                        return
                    }
                    // a partner channel (docs/PARTNER.md): its own server's stream; /streams/status says why
                    val pv = variant
                    if (pv != null && uk.berrie.tv.data.SourceLogic.isPartner(pv.source)) {
                        error = T("Cannot play this channel (%s)", e.errorCodeName)
                        lifecycleScope.launch {
                            val st = runCatching { app.api?.streamsStatus() }.getOrNull()
                            if (st != null && variant?.id == pv.id && uk.berrie.tv.data.StreamsLogic.refused(st, group?.ids ?: listOf(pv.id), pv.source))
                                error = uk.berrie.tv.data.StreamsLogic.refusedMessage(st, pv.source)
                        }
                        return
                    }
                    val other = app.status.value.streams.firstOrNull { it.kind == "viewer" && !it.mine }
                    error = when {
                        code == 503 || other != null -> T("The stream is in use") + (other?.let { " (" + T("%s on %s", it.channel, it.client.ifBlank { T("another device") }) + ")" } ?: "")
                        code == 403 -> T("This channel is not available")
                        else -> {
                            app.reportError("player", "Cannot play this channel (${e.errorCodeName})", e.toString(),
                                group?.name ?: variant?.name ?: "")
                            T("Cannot play this channel (%s)", e.errorCodeName)
                        }
                    }
                    lifecycleScope.launch { app.refreshStatus() }
                }
                "recording", "film", "adult" -> {
                    if (mode == "film" && filmDownload != null && sourceIndex == 0 && sources.isNotEmpty()) {
                        filmDownload = null            // the download did not play: the network
                        startSource(player?.currentPosition ?: 0L)
                        return
                    }
                    if (sourceIndex + 1 < sources.size) {
                        val pos = player?.currentPosition ?: 0L
                        sourceIndex++
                        startSource(pos)
                    } else {
                        val what = when (mode) { "film" -> "film"; "adult" -> "video"; else -> "recording" }
                        app.reportError("player", "Cannot play this $what (${code ?: e.errorCodeName})", e.toString(), recording?.title ?: film?.title ?: "")
                        error = when (mode) { "film" -> T("Cannot play this film (%s)", code ?: e.errorCodeName); "adult" -> T("Cannot play this video (%s)", code ?: e.errorCodeName); else -> T("Cannot play this recording (%s)", code ?: e.errorCodeName) }
                    }
                }
                else -> {
                    if (code != 409) app.reportError("player", "Cannot play (${code ?: e.errorCodeName})", e.toString(), "")
                    error = if (code == 409) T("This recording is not running any more") else T("Cannot play (%s)", code ?: e.errorCodeName)
                }
            }
        }
    }

    // --- keys (D-pad, remote, number keys) ------------------------------------------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // live TV: the info panel (blue key, a long press on Info) and the split screen (green: layout, yellow: sound)
        if (mode == "live" && !showList && !showOptions && !showSplitSettings && askRate == null) {
            val down = e.action == KeyEvent.ACTION_DOWN
            when (e.keyCode) {
                KeyEvent.KEYCODE_PROG_BLUE -> { if (down && e.repeatCount == 0) togglePanel(); return true }
                KeyEvent.KEYCODE_INFO -> {
                    if (down && e.repeatCount == 1) { infoLongPress = true; togglePanel() }
                    if (e.action == KeyEvent.ACTION_UP) { if (!infoLongPress) showOptions = true; infoLongPress = false }
                    return true
                }
            }
        }
        // the split screen (live TV or a recording first): green the layout, yellow the sound
        if (second.active && splitMode && !showList && !showOptions && !showSplitSettings && askRate == null) {
            val down = e.action == KeyEvent.ACTION_DOWN
            when (e.keyCode) {
                KeyEvent.KEYCODE_PROG_GREEN -> { if (down) second.update(uk.berrie.tv.data.SplitLogic.cycle(second.state)); return true }
                KeyEvent.KEYCODE_PROG_YELLOW -> { if (down) second.update(uk.berrie.tv.data.SplitLogic.switchSound(second.state)); return true }
            }
            // Android TV, two pictures: ◀ ▶ select the other picture (it gets the sound), ▲ the split screen's buttons
            if (isTv && down && !info.state.value.open && !splitBar && !tvButtons) when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { splitSelect(1 - second.state.main); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { splitBarShow(); return true }
            }
            // the seek keys act on the selected screen: the second one's recording when it has the sound
            if (second.state.main == 1) when (e.keyCode) {
                KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) splitSeek(-10.0); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) splitSeek(30.0); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (second.rec != null) { if (down) second.togglePlay(); return true }
            }
            if (isTv && splitBar && down) splitBarShow()
        }
        // the buttons on the screen have the keys while they show (any key keeps them up; Back hides them)
        if (tvButtons && askRate == null && askDelete == null && nextUp == null) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) tvButtons = false; return true }
            if (e.action == KeyEvent.ACTION_DOWN) tvButtonsShow()
            return super.dispatchKeyEvent(e)
        }
        val panelKeys = isTv && (info.state.value.open || splitBar) || showSplitSettings || splitMessage != null
        if (e.action == KeyEvent.ACTION_DOWN && !panelKeys && !showList && !showOptions && !showCast && !showSubSettings && app.reminderDue.value == null) {
            val live = mode == "live"
            // Android TV: ▲ the buttons on the screen (the remote's media keys keep working as well)
            if (isTv && e.keyCode == KeyEvent.KEYCODE_DPAD_UP && (live || vod) && liveOrVodOk() && !controllerVisible) { tvButtonsShow(); return true }
            when (e.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> if (live) { zap(1); return true }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> if (live) { zap(-1); return true }
                // live TV like films: ▲ the bar, ▼ the channel list (CH+ / CH− zap)
                KeyEvent.KEYCODE_DPAD_UP -> if (live && !controllerVisible) { playerView?.showController(); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> if (live && !controllerVisible && liveOk()) { showList = true; return true }
                // ◀ ▶: 30 s back / forward in the Pi's buffer (▶ only while behind live)
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (live && !controllerVisible && liveOk()) { tsSeek(-Timeshift.STEP); return true }
                    if (vod && !controllerVisible) { player?.seekBack(); return true }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (live && !controllerVisible && liveOk() && tsShifted()) { tsSeek(Timeshift.STEP); return true }
                    if (vod && !controllerVisible) { player?.seekForward(); return true }
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> if (live && liveOk()) { tsSeek(-Timeshift.STEP); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (live && liveOk() && tsShifted()) { tsSeek(Timeshift.STEP); return true }
                // OK pauses / plays (live TV, films, episodes, recordings); in an ad break it skips the ads
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (live && !controllerVisible && liveOk()) { tsToggle(); return true }
                    if (vod && !controllerVisible && nextUp == null && error == null) { if (!skipAds()) togglePlay(); return true }
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (live && liveOk()) { tsToggle(); return true }
                    if (vod) { togglePlay(); return true }
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> if (live && liveOk()) { tsPause(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> if (live && liveOk()) { if (tsPausedAt != null) tsResume(); return true }
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO -> { showOptions = true; return true }
                KeyEvent.KEYCODE_LAST_CHANNEL -> if (live) { lastChannel(); return true }
                KeyEvent.KEYCODE_GUIDE -> if (live) { showList = true; return true }
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (live) { digit(e.keyCode - KeyEvent.KEYCODE_0); return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun liveOrVodOk() = if (mode == "live") liveOk() else error == null && askRate == null && askDelete == null && nextUp == null

    /** Live TV keys apply: the picture plays (no busy screen, no error, no stream question). */
    private fun liveOk() = busyRec == null && error == null && !choiceShown

    /** The "Who gets the stream?" card is up (on Android TV it has the focus: OK presses its button). */
    private var choiceShown = false

    // --- the info panel and the split screen (data/LiveMatch.kt, data/Split.kt) ---------------

    /** The info panel (the button, the blue key, a long press on Info; desktop: I). */
    private fun togglePanel() {
        if (info.state.value.open) info.close() else if (info.current.value != null) info.open()
        else Toast.makeText(this, T("No match on this channel"), Toast.LENGTH_SHORT).show()
    }

    /** Opens [g] as the second screen (the status check first; a failure ends in [splitFailed]). */
    private fun openSecond(g: ChannelGroup, channelId: Long?, m: uk.berrie.tv.data.SportMatch?) {
        if (!splitMode) return
        if (g.key == group?.key) { Toast.makeText(this, T("This channel is playing already"), Toast.LENGTH_SHORT).show(); return }
        Toast.makeText(this, T("Opening the second screen…"), Toast.LENGTH_SHORT).show()
        second.open(g, channelId, m)
        lifecycleScope.launch {
            // the match on the second channel, for the scoreboard and the club colours
            if (m == null) {
                val d = runCatching { app.api?.sportDay(null, true) }.getOrNull()
                second.match = d?.let { uk.berrie.tv.data.LiveMatchLogic.findMatch(it.leagues, g.ids, Fmt.now()) }
            }
        }
    }

    /** Opens recording [r] as the second screen (no stream needed: it always works). */
    private fun openSecondRec(r: uk.berrie.tv.data.RecPick) {
        if (!splitMode) return
        if (r.id == recording?.id || r.id == liveRec?.id) { Toast.makeText(this, T("This recording is playing already"), Toast.LENGTH_SHORT).show(); return }
        second.openRecording(r)
    }

    /** The seek keys / buttons of the split screen: on the selected screen (the one with the sound). */
    private fun splitSeek(deltaS: Double) {
        val target = uk.berrie.tv.data.SplitRec.seekTarget(second.state) { i -> if (i == 1) second.rec != null else vod || mode == "reclive" }
        when (target) {
            1 -> second.seek(deltaS)
            0 -> player?.let { p -> if (mode == "reclive") recLiveSeek(deltaS) else p.seekTo((p.currentPosition + (deltaS * 1000).toLong()).coerceAtLeast(0)) }
            else -> if (second.state.main == 0 && mode == "live" && liveOk()) tsSeek(if (deltaS < 0) -Timeshift.STEP else Timeshift.STEP)
        }
    }

    /** No second screen: say why, and offer the info panel instead (when there is a match). */
    private fun splitFailed(msg: String) {
        splitMessage = msg
        if (info.current.value != null && !info.state.value.open) info.open()
    }

    private fun splitBarShow() {
        splitBar = true
        splitBarJob?.cancel()
        splitBarJob = lifecycleScope.launch { delay(6_000); splitBar = false }
    }

    private fun portraitPhone() = !isTv && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** A picture is selected: the sound (and the border) go to it; the small one swaps to big. */
    private fun splitSelect(stream: Int) {
        if (!second.active) return
        second.update(uk.berrie.tv.data.SplitLogic.select(second.state, stream, portraitPhone()))
    }

    /** Back: the second screen closes; the one with the sound stays (the second channel moves into the first player). */
    private fun closeSecond() {
        val keep = uk.berrie.tv.data.SplitLogic.keep(second.state)
        val g = second.group
        val cid = second.channelId
        val rec = second.rec
        val at = second.recState
        second.close()
        if (keep == 1 && g != null) playLive(g, g.variants.firstOrNull { it.id == cid })
        // a recording in the second screen moves into the first player (from where it was)
        if (keep == 1 && rec != null) {
            if (rec.live) playRecordingLive(uk.berrie.tv.data.RecordingRef(rec.id, rec.title), fromStart = true)
            else rec.recording?.let { r ->
                tsDrop()
                startByte = 0; baseOffset = 0.0
                playRecording(r.copy(progress = uk.berrie.tv.data.Progress(positionS = at?.positionS ?: 0.0)), resume = at?.ended != true)
            }
        }
    }

    /** About once a second while the blurred backdrop shows: a tiny copy of the picture with the sound. */
    private suspend fun blurLoop() {
        while (true) {
            delay(1000)
            if (!second.active || second.state.backdrop != uk.berrie.tv.data.Backdrop.BLUR) { blurShot = null; continue }
            val mainView = if ((second.state.main == second.state.first)) playerView else second.view
            snapshot(mainView)?.let { blurShot = it.asImageBitmap() }
        }
    }

    // --- picture-in-picture (phone) ------------------------------------------------

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        second.close()          // picture-in-picture shows one picture
        if (!isTv && player?.isPlaying == true && mode != "adult" && !ears) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        playerView?.useController = !isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        // the second screen never plays in the background or in picture-in-picture: its slot is given back
        second.close()
        // ears only: keeps playing with the screen off / in the background (the notification can stop it)
        if (ears && !isFinishing) { saveProgress(); return }
        if (!inPip) app.playingNow = ""
        saveProgress()
        if (!inPip) player?.pause()
        if (isFinishing || !inPip) {
            // live streams hold the provider connection: let it go when not visible (the Pi's buffer too)
            if (!vod && !inPip) { player?.stop(); if (mode == "live") tsDrop() }
        }
    }

    override fun onStart() {
        super.onStart()
        app.playingNow = title
        if (ears) return
        val p = player ?: return
        if (p.playbackState == Player.STATE_IDLE && busyRec == null) {
            when (mode) {
                "live" -> group?.let { playLive(it, variant) }
                "reclive" -> liveRec?.let { playRecordingLive(it, false) }
                else -> { p.prepare(); p.play() }
            }
        } else if (vod) p.play()
    }

    override fun onDestroy() {
        second.close()
        info.forget()
        tsDrop()
        app.videoPlaying = false
        if (!isTv) runCatching { unregisterReceiver(pipReceiver) }
        RadioService.stopEars(this)
        equalFx.release()
        session?.release(); session = null
        player?.release(); player = null
        super.onDestroy()
    }

    // --- UI ----------------------------------------------------------------------

    @Composable
    private fun Screen() {
        val status by app.status.collectAsState()
        val nowNext by app.nowNext.collectAsState()
        val settings by app.settings.collectAsState()
        // what plays here, for the other devices' Play on… list
        LaunchedEffect(title) { app.playingNow = title }
        val infoSt by info.state.collectAsState()
        val current by info.current.collectAsState()
        val show by app.showScores.collectAsState()
        val panelOn = infoSt.open && mode == "live" && !inPip
        val portrait = !isTv && androidx.compose.ui.platform.LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
        val split = second.active && splitMode && !inPip
        // the first picture: movable, so its PlayerView (and the picture) stays when the panel or the split screen opens
        val firstVideo = remember {
            androidx.compose.runtime.movableContentOf { m: Modifier ->
                val st by app.settings.collectAsState()
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            playerView = this
                            player = this@PlayerActivity.player
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            setShowNextButton(false); setShowPreviousButton(false)
                            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
                                controllerVisible = v == View.VISIBLE
                            })
                            keepScreenOn = false
                            second.bind()
                        }
                    },
                    update = { v ->
                        v.setShowRewindButton(vod); v.setShowFastForwardButton(vod)
                        styleSubtitles(v, st.subtitles)
                    },
                    modifier = m.pointerInput(mode) {
                        if (mode != "live") return@pointerInput
                        var total = 0f
                        detectVerticalDragGestures(
                            onDragStart = { total = 0f },
                            onDragEnd = { if (total < -120) zap(1) else if (total > 120) zap(-1) },
                        ) { _, dy -> total += dy }
                    },
                )
            }
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val fullW = maxWidth; val fullH = maxHeight
            // TV / landscape: the panel on the right (~30 %), the video beside it; a phone in portrait: the panel under the video
            val videoH = (fullW * 9f / 16f) * (if (split) 2f else 1f)
            val videoMod = when {
                !panelOn -> Modifier.fillMaxSize()
                portrait -> Modifier.fillMaxWidth().height(videoH)
                else -> Modifier.width(fullW * .7f).fillMaxHeight()
            }
            val panelMod = when {
                portrait -> Modifier.offset(y = videoH).fillMaxWidth().height((fullH - videoH).coerceAtLeast(120.dp))
                else -> Modifier.offset(x = fullW * .7f).width(fullW * .3f).fillMaxHeight()
            }
            if (split) {
                val others = uk.berrie.tv.data.LiveMatchLogic.others(infoSt.day?.leagues ?: emptyList(), current?.id, show) { app.groupOf(it) != null }
                val (mm, om) = if (second.state.main == 0) current to second.match else second.match to current
                SplitArea(second, portrait, show, mm, om, others, blurShot, { splitSelect(it); if (!isTv) splitBarShow() }, videoMod) { m -> firstVideo(m) }
            } else Box(videoMod) { firstVideo(Modifier.fillMaxSize()) }
            if (panelOn) MatchPanel(info, show, isTv, has = { app.groupOf(it) != null }, onShowScores = { app.toggleScores() },
                onSwitch = { cid -> app.groupOf(cid)?.let { g -> playLive(g, g.variants.firstOrNull { it.id == cid }) } },
                onSecond = if (split) null else { m, cid -> app.groupOf(cid)?.let { g -> pickSecond(g, cid, m, secondAvail(g)) } },
                onClose = { info.close() }, modifier = panelMod,
                avail = { cid -> app.groupOf(cid)?.let { g -> secondAvail(g) } })
            if (panelOn && !split) PickStatusLoop()
            if (inPip) return@BoxWithConstraints

            val g = group
            val nn = g?.let { app.nowFor(it) }
            if (controllerVisible || error != null || busyRec != null || tsShifted()) {
                TopBar(g, nn?.now?.title, nn?.next)
            }
            if (mode == "recording" && controllerVisible && !isTv) recording?.let { r -> JumpRow(r, Modifier.align(Alignment.BottomCenter)) }
            if (mode == "live" && controllerVisible && !isTv && busyRec == null && error == null) LiveRow(Modifier.align(Alignment.BottomCenter))
            if (mode == "reclive" && controllerVisible && !isTv && busyRec == null && error == null) RecLiveRow(Modifier.align(Alignment.BottomCenter))
            if (isTv && tvButtons && error == null && busyRec == null) TvButtons(Modifier.align(Alignment.BottomCenter))
            adNow?.let { a -> if (error == null && askDelete == null) SkipAds(a, Modifier.align(Alignment.BottomEnd)) }
            val choice = mode == "live" && busyRec == null && status.nextRecording?.let { n ->
                n.start - nowS in -30.0..STREAM_WARNING_S && n.channel != variant?.name && n.id !in letRecord } == true
            androidx.compose.runtime.SideEffect { choiceShown = choice }
            if (mode == "live" && busyRec == null) status.nextRecording?.let { n ->
                if (n.start - nowS in -30.0..STREAM_WARNING_S) {
                    if (n.channel == variant?.name) SubtitleLine(warningText(n) + T(" · same channel, you keep watching"), Modifier.align(Alignment.BottomCenter))
                    else if (n.id !in letRecord) StreamChoice(n, Modifier.align(Alignment.BottomCenter))
                    else SubtitleLine(warningText(n) + if (followId == n.id) T(" · you keep watching it") else "", Modifier.align(Alignment.BottomCenter))
                }
            }
            if (digits.isNotEmpty()) Text(digits, color = Palette.cyan, fontSize = 48.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(32.dp))
            if (ears && busyRec == null && error == null) EarsCard(Modifier.align(Alignment.Center))
            busyRec?.let { BusyScreen(it) }
            error?.let { ErrorScreen(it) }
            if (showList) ChannelListOverlay(nowNext.keys)
            if (showOptions) OptionsDialog()
            if (showSubSettings) SubtitleSettingsDialog()
            nextUp?.let { (show, ep) -> NextEpisode(show, ep, Modifier.align(Alignment.BottomEnd)) }
            androidx.activity.compose.BackHandler(enabled = nextUp != null) { cancelNext() }
            androidx.activity.compose.BackHandler(enabled = mode != "live" && !showList && !showOptions && askDelete == null && askRate == null && nextUp == null) {
                if (!offerRate() && !offerDelete()) finish()
            }
            askRate?.let { RateDialog(it) }
            askDelete?.let { dl -> DeleteDownloadDialog(dl) }
            if (showCast) castItem()?.let { item ->
                uk.berrie.tv.ui.common.CastDialog(app, item, { if (vod) positionS() else 0.0 }, onDismiss = { showCast = false },
                    onSent = { if (!isTv) { saveProgress(); finish() } })    // the phone stops playing
            }
            if (isTv) uk.berrie.tv.ui.common.ReminderDueDialog(app)
            // a goal while watching (docs/API_DEC12.md A): the banner at the top, a tap closes it
            uk.berrie.tv.ui.common.GoalBannerBar(app.follow, Modifier.align(Alignment.TopCenter), big = isTv)
            // the split screen's buttons; the info panel / second screen buttons of live TV
            if (split && (splitBar || (!isTv && controllerVisible))) SplitBar(Modifier.align(Alignment.TopCenter))
            else if (splitMode && !isTv && controllerVisible && busyRec == null && error == null) MatchButtons(current != null && mode == "live", Modifier.align(Alignment.TopEnd))
            // a recording screen at its end: "Ended" with Replay / Close (the split screen stays)
            if (split) {
                val r2 = second.recState
                if (r2?.ended == true) EndedCard(second.rec?.title ?: "", if (second.state.first == 1) Alignment.TopStart else Alignment.TopEnd,
                    onReplay = { second.replay() }, onClose = { second.update(second.state.copy(main = 0)); closeSecond() })
                if (firstEnded) EndedCard(title, if (second.state.first == 0) Alignment.TopStart else Alignment.TopEnd,
                    onReplay = { firstEnded = false; player?.seekTo(0); player?.play() },
                    onClose = { firstEnded = false; second.update(second.state.copy(main = 1)); closeSecond() })
            }
            if (showSecondPicker) SecondPicker(infoSt.day, current?.id, show)
            if (showSplitSettings) SplitSettingsDialog()
            splitMessage?.let { SplitMessage(it, current != null) }
            androidx.activity.compose.BackHandler(enabled = split && !panelOn && !showSplitSettings) { closeSecond() }
            androidx.activity.compose.BackHandler(enabled = panelOn && !showSplitSettings) { info.close() }
        }
    }

    private var showSecondPicker by mutableStateOf(false)
    /** The first screen's recording ended while the split screen is on. */
    private var firstEnded by mutableStateOf(false)

    /** "Ended" over a recording screen of the split screen: Replay / Close. */
    @Composable
    private fun androidx.compose.foundation.layout.BoxScope.EndedCard(what: String, at: Alignment, onReplay: () -> Unit, onClose: () -> Unit) {
        val focus = remember { FocusRequester() }
        Column(Modifier.align(at).padding(if (isTv) 32.dp else 12.dp).background(Palette.surface.copy(alpha = .94f), RoundedCornerShape(14.dp)).padding(14.dp)) {
            Text(T("Ended"), color = Palette.cyan, fontWeight = FontWeight.Bold)
            if (what.isNotBlank()) Text(what, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(220.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Button(onClick = onReplay, modifier = Modifier.focusRequester(focus)) { Text("↺ " + T("Replay")) }
                OutlinedButton(onClick = onClose) { Text("✕ " + T("Close"), color = Color.White) }
            }
        }
        LaunchedEffect(Unit) { if (isTv) runCatching { focus.requestFocus() } }
    }

    /** Phone, live TV with the controls up: "Match info" (when the channel has a match) and "Second screen". */
    @Composable
    private fun MatchButtons(hasMatch: Boolean, modifier: Modifier) {
        Row(modifier.padding(top = 56.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (hasMatch) OutlinedButton(onClick = { togglePanel() }) { Text("ℹ " + T("Match info"), color = Color.White) }
            OutlinedButton(onClick = { showSecondPicker = true }) { Text("⧉ " + T("Second screen"), color = Color.White) }
        }
    }

    /** The split screen's buttons: layout, sound, swap, settings, the info panel, close the second. */
    @Composable
    private fun SplitBar(modifier: Modifier) {
        val first = remember { FocusRequester() }
        val s = second.state
        @Composable fun B(label: String, focus: Boolean = false, onClick: () -> Unit) =
            OutlinedButton(onClick = { onClick(); splitBarShow() }, modifier = if (focus) Modifier.focusRequester(first) else Modifier) {
                Text(label, color = Color.White, fontSize = if (isTv) 16.sp else 13.sp)
            }
        androidx.compose.foundation.lazy.LazyRow(modifier.padding(top = if (isTv) 24.dp else 8.dp).background(Palette.surface.copy(alpha = .9f), RoundedCornerShape(16.dp))
            .padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { B("▦ " + uk.berrie.tv.data.SplitLogic.shown(s, portraitPhone()).label, focus = true) { second.update(uk.berrie.tv.data.SplitLogic.cycle(s)) } }
            item { B("🔊 " + uk.berrie.tv.data.SplitLogic.sound(s).label) { second.update(uk.berrie.tv.data.SplitLogic.switchSound(s)) } }
            item { B("⇄ " + T("Swap")) { second.update(s.copy(swapped = !s.swapped)) } }
            // the selected screen is a recording: seek it
            if ((s.main == 1 && second.rec != null) || (s.main == 0 && (vod || mode == "reclive"))) {
                item { B("⏪ 10 s") { splitSeek(-10.0) } }
                item { B("30 s ⏩") { splitSeek(30.0) } }
            }
            item { B("⚙ " + T("Split screen…")) { showSplitSettings = true } }
            if (info.current.value != null) item { B("ℹ " + T("Match info")) { togglePanel() } }
            item { B("✕ " + T("Close second screen")) { splitBar = false; closeSecond() } }
        }
        LaunchedEffect(isTv) { if (isTv) runCatching { first.requestFocus() } }
    }

    /** /streams/status while the second screen picker (or the channel list during split screen) is open. */
    private var pickStatus by mutableStateOf<uk.berrie.tv.data.StreamsStatus?>(null)

    /** Refreshes [pickStatus] now and every 15 s while the caller is shown. */
    @Composable
    private fun PickStatusLoop() {
        LaunchedEffect(Unit) {
            while (true) {
                app.api?.let { a -> runCatching { a.streamsStatus() }.onSuccess { pickStatus = it } }
                delay(uk.berrie.tv.data.SourceLogic.REFRESH_MS)
            }
        }
    }

    /** Can [g] open as the second screen now (per source)? */
    private fun secondAvail(g: ChannelGroup): uk.berrie.tv.data.Playable =
        uk.berrie.tv.data.SourceLogic.availability(pickStatus, g, second.deviceCannot(), group?.ids ?: emptyList())

    /** A row of the picker was selected: open it, or (not playable) say why and offer the info panel. */
    private fun pickSecond(g: ChannelGroup, cid: Long?, m: uk.berrie.tv.data.SportMatch?, p: uk.berrie.tv.data.Playable) {
        showSecondPicker = false
        if (p.ok) openSecond(g, cid, m) else splitFailed(p.reason)
    }

    /**
     * "Second screen": two parts. Live channels: the other live matches with a channel, then every channel; each says
     * whether it can open now (its own server has a free stream, docs/API_SPLIT.md 7) or why not, with its source
     * badge, the playable ones first, "Free now: Turkey (1) · Netherlands (0)" on top, refreshed every 15 s.
     * Recordings: today's matches first, then the most recent; always free (from disk, no stream needed). A live
     * channel that cannot open says "Choose a recording instead" and goes to the recordings.
     */
    @Composable
    private fun SecondPicker(day: uk.berrie.tv.data.SportDay?, currentId: String?, show: Boolean) {
        PickStatusLoop()
        val st = pickStatus
        val cannot = remember { second.deviceCannot() }
        val playing = if (mode == "live") group?.ids ?: emptyList() else emptyList()
        val lib by app.library.collectAsState()
        val upc by app.upcoming.collectAsState()
        val recs = remember(lib, upc, day) {
            uk.berrie.tv.data.SplitRec.picks(lib ?: emptyList(), upc ?: emptyList(), Fmt.now(),
                day?.leagues?.flatMap { it.matches }?.map { it.title } ?: emptyList(), excludeId = recording?.id ?: liveRec?.id)
        }
        val hasRecs = recs.isNotEmpty()
        fun avail(g: ChannelGroup) = uk.berrie.tv.data.SplitRec.hint(uk.berrie.tv.data.SourceLogic.availability(st, g, cannot, playing), hasRecs)
        val lines = uk.berrie.tv.data.LiveMatchLogic.others(day?.leagues ?: emptyList(), currentId, show) { app.groupOf(it) != null }
            .filter { it.channelId != null }
            .mapNotNull { o -> app.groupOf(o.channelId!!)?.let { g -> Triple(o, g, avail(g)) } }
            .sortedBy { if (it.third.ok) 0 else 1 }
        val hidden = app.settings.value.hiddenGroups
        val channels = uk.berrie.tv.data.SourceLogic.playableFirst(
            app.groups.collectAsState().value.filter { it.group !in hidden }.sortedBy { if (it.favorite) 0 else 1 }) { avail(it) }
        var chosenTab by remember { mutableStateOf<uk.berrie.tv.data.PickTab?>(null) }
        val tab = chosenTab ?: if (st == null) uk.berrie.tv.data.PickTab.LIVE
            else uk.berrie.tv.data.SplitRec.firstTab(channels.map { it.second }, hasRecs)
        val live = tab == uk.berrie.tv.data.PickTab.LIVE
        fun choose(g: ChannelGroup, cid: Long?, m: uk.berrie.tv.data.SportMatch?, p: uk.berrie.tv.data.Playable) {
            if (p.toRecordings) chosenTab = uk.berrie.tv.data.PickTab.RECORDINGS else pickSecond(g, cid, m, p)
        }
        val focus = remember { FocusRequester() }
        Dialog(onDismissRequest = { showSecondPicker = false }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                LazyColumn(Modifier.padding(20.dp).width(if (isTv) 560.dp else 340.dp).heightIn(max = if (isTv) 600.dp else 560.dp)) {
                    item {
                        Section(T("Second screen"))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = live, onClick = { chosenTab = uk.berrie.tv.data.PickTab.LIVE },
                                label = { Text(T("Live channels"), color = if (live) Palette.cyan else Color.White) },
                                modifier = if (live) Modifier.focusRequester(focus) else Modifier)
                            FilterChip(selected = !live, onClick = { chosenTab = uk.berrie.tv.data.PickTab.RECORDINGS },
                                label = { Text(T("Recordings") + " (${recs.size})", color = if (!live) Palette.cyan else Color.White) },
                                modifier = if (!live) Modifier.focusRequester(focus) else Modifier)
                        }
                        if (live) uk.berrie.tv.ui.common.FreeNowLine(st?.let { uk.berrie.tv.data.SourceLogic.freeLine(it) } ?: T("Checking the streams…"))
                        else uk.berrie.tv.ui.common.FreeNowLine(T("From the recording: no stream needed"))
                    }
                    if (live) {
                        if (lines.isEmpty() && mode == "live") item { Text(T("No other live matches on your channels"), color = Palette.muted, modifier = Modifier.padding(8.dp)) }
                        else items(lines.size) { i ->
                            val (o, g, p) = lines[i]
                            uk.berrie.tv.ui.common.PickRow(o.match.home.name + " " + o.score + " " + o.match.away.name + " · " + o.clock, g.name, p,
                                { choose(g, o.channelId, o.match, p) }, big = isTv)
                        }
                        item { Section(T("Channels")) }
                        items(channels.size, key = { "c" + channels[it].first.key }) { i ->
                            val (g, p) = channels[i]
                            uk.berrie.tv.ui.common.PickRow("${g.number}  ${g.name}", app.nowFor(g)?.now?.title, p,
                                { choose(g, null, null, p) }, big = isTv)
                        }
                    } else {
                        if (recs.isEmpty()) item { Text(T("No recordings yet"), color = Palette.muted, modifier = Modifier.padding(8.dp)) }
                        items(recs.size, key = { "r" + recs[it].id }) { i ->
                            val r = recs[i]
                            val p = uk.berrie.tv.data.SplitRec.playable(r)
                            uk.berrie.tv.ui.common.PickRow((if (r.live) "● " else "") + r.title,
                                listOf(Fmt.dayTime(r.start), r.channel).filter { it.isNotBlank() }.joinToString(" · "), p,
                                { showSecondPicker = false; openSecondRec(r) }, big = isTv)
                        }
                    }
                    item { Opt("⚙ " + T("Split screen…")) { showSecondPicker = false; showSplitSettings = true } }
                }
            }
        }
        LaunchedEffect(tab) { runCatching { focus.requestFocus() } }
    }

    /** The split screen settings (per profile), as in Settings. */
    @Composable
    private fun SplitSettingsDialog() {
        val p by app.splitPrefs.collectAsState()
        Dialog(onDismissRequest = { showSplitSettings = false }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                Column(Modifier.padding(20.dp).width(if (isTv) 640.dp else 340.dp)) {
                    Text(T("Split screen"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    uk.berrie.tv.ui.common.SplitSettings(p, { np ->
                        app.setSplitPrefs(np)
                        if (second.active) second.update(uk.berrie.tv.data.SplitLogic.applyPrefs(second.state, np))
                    }, Modifier.weight(1f, fill = false))
                    TextButton(onClick = { showSplitSettings = false }, modifier = Modifier.align(Alignment.End)) { Text(T("Close")) }
                }
            }
        }
    }

    /** No second screen (busy, one stream, this device): the reason, and the info panel instead. */
    @Composable
    private fun SplitMessage(msg: String, hasMatch: Boolean) {
        val focus = remember { FocusRequester() }
        Dialog(onDismissRequest = { splitMessage = null }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                Column(Modifier.padding(20.dp).width(if (isTv) 520.dp else 320.dp)) {
                    Text(T("Second screen"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(msg, color = Palette.muted, modifier = Modifier.padding(vertical = 10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasMatch) Button(onClick = { splitMessage = null; if (!info.state.value.open) info.open() }, modifier = Modifier.focusRequester(focus)) { Text("ℹ " + T("Match info")) }
                        TextButton(onClick = { splitMessage = null }, modifier = if (hasMatch) Modifier else Modifier.focusRequester(focus)) { Text(T("OK")) }
                    }
                }
            }
        }
        LaunchedEffect(msg) { runCatching { focus.requestFocus() } }
    }

    /** "Next episode in 10 s": Play now / Cancel (Back cancels too). */
    @Composable
    private fun NextEpisode(show: uk.berrie.tv.data.SeriesShow, ep: uk.berrie.tv.data.SeriesEpisode, modifier: Modifier) {
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        Column(modifier.padding(32.dp).background(Color(0xE60D1220), androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(20.dp)) {
            Text(T("Next episode in %s s", nextLeft), color = Palette.cyan, fontWeight = FontWeight.Bold)
            Text(show.title, color = Color.White.copy(alpha = .7f), modifier = Modifier.padding(top = 4.dp))
            Text(uk.berrie.tv.data.Series.episodeCode(ep) + (ep.title.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(top = 2.dp))
            Row(Modifier.padding(top = 14.dp)) {
                androidx.compose.material3.Button(onClick = { playNext() }, modifier = Modifier.focusRequester(focus)) { Text(T("▶ Play now")) }
                androidx.compose.material3.TextButton(onClick = { cancelNext() }, modifier = Modifier.padding(start = 8.dp)) { Text(T("Cancel")) }
            }
        }
        LaunchedEffect(ep.id) { runCatching { focus.requestFocus() } }
    }

    @Composable
    private fun TopBar(g: ChannelGroup?, now: String?, next: uk.berrie.tv.data.Programme?) {
        Row(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).safeDrawingPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isTv) IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back"), tint = Color.White) }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    (g?.let { "${it.number}  " } ?: "") + title + (variant?.takeIf { mode == "live" }?.quality?.takeIf { it.isNotBlank() }?.let { "  ·  $it" } ?: ""),
                    color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val sub = when (mode) {
                    "live" -> if (tsShifted()) tsBarText() else listOfNotNull(now, next?.let { T("Next %s", Fmt.time(it.start) + " " + it.title) }).joinToString("   ·   ")
                    "recording" -> recording?.let { "${it.channel} · ${Fmt.dayTime(it.start)} · ${Fmt.duration(it.durationS)}" } ?: ""
                    "film" -> film?.let { f -> listOf(f.group, f.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) } ?: "").filter { it.isNotBlank() }.joinToString(" · ") } ?: ""
                    else -> T("A few seconds behind live · no extra provider stream")
                }
                if (sub.isNotBlank()) Text(sub, color = Palette.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!isTv && mode == "live" && tsShifted() && busyRec == null)
                TextButton(onClick = { tsLive() }) { Text(T("● Live"), color = Palette.red, fontWeight = FontWeight.SemiBold) }
            if (paused && vod) Text(T("Paused"), color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
            // Android TV: the time, top right (only while the bar shows)
            if (isTv) Text(uk.berrie.tv.ui.common.rememberClock(), color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(horizontal = 12.dp))
            if (!isTv) {
                if (mode == "live") IconButton(onClick = { showList = true }) { Icon(Icons.Filled.List, T("Channels"), tint = Color.White) }
                if (mode == "live" && busyRec == null && error == null) IconButton(onClick = { tsToggle() }) {
                    val p = tsPausedAt != null
                    Icon(if (p) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (p) T("Play") else T("Pause"),
                        tint = if (partnerWhy() != null) Color.White.copy(alpha = .35f) else Color.White)
                }
                if (vod) IconButton(onClick = { togglePlay() }) {
                    Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (paused) T("Play") else T("Pause"), tint = Color.White)
                }
                if (castItem() != null) {
                    IconButton(onClick = { showCast = true }) { Icon(Icons.Filled.Devices, T("Play on…"), tint = Color.White) }
                    // §12 Google Cast (Nest Hub, Chromecast, speakers); the phone stops playing once it is there
                    uk.berrie.tv.cast.GoogleCastButton(app, { castItem() }, { if (vod) positionS() else 0.0 }, tint = Color.White) {
                        saveProgress(); finish()
                    }
                }
                if (earsAllowed()) IconButton(onClick = { switchEars(!ears) }) {
                    Icon(Icons.Filled.Headphones, if (ears) T("Back to the picture") else T("Ears only"), tint = if (ears) Palette.cyan else Color.White)
                }
                // a partner channel: Cast and ears only are not there, the dimmed buttons say why
                partnerWhy()?.let { why ->
                    IconButton(onClick = { partnerToast() }) { Icon(Icons.Filled.Devices, T("Play on…") + " · " + why, tint = Color.White.copy(alpha = .35f)) }
                    IconButton(onClick = { partnerToast() }) { Icon(Icons.Filled.Headphones, T("Ears only") + " · " + why, tint = Color.White.copy(alpha = .35f)) }
                }
                if (!ears) IconButton(onClick = { enterPip() }) { Icon(Icons.Filled.PictureInPictureAlt, T("Picture-in-picture"), tint = Color.White) }
                IconButton(onClick = { showOptions = true }) { Icon(Icons.Filled.Settings, T("Options"), tint = Color.White) }
            }
        }
    }

    /** "⏸ Paused · −02:00 behind live" (redrawn every second by [tsTick]). */
    private fun tsBarText(): String {
        @Suppress("UNUSED_VARIABLE") val t = tsTick
        val now = tsNow()
        val on = tsOnScreen()
        return Timeshift.barText(now, on, tsPausedAt != null, tsSeekAt, on) +
            if (isTv) T("   ◀ ▶ 30 s · OK play/pause") else ""
    }

    /** Phone, live TV: 30 s back / forward, the programme's start, back to live (out of the Pi's buffer). */
    @Composable
    private fun LiveRow(modifier: Modifier) {
        Row(modifier.padding(bottom = 96.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tsOk) {
                tsProgramme()?.let { prog -> OutlinedButton(onClick = { tsPlay(prog.start) }) { Text(T("⏮ Start"), color = Color.White) } }
                OutlinedButton(onClick = { tsSeek(-Timeshift.STEP) }) { Text("⏪ 30 s", color = Color.White) }
                if (tsShifted()) OutlinedButton(onClick = { tsSeek(Timeshift.STEP) }) { Text("30 s ⏩", color = Color.White) }
            }
            if (tsShifted()) Button(onClick = { tsLive() }) { Text(T("● Live")) }
        }
    }

    /** Phone, a recording that is being recorded: a minute back/forward and back to live. */
    @Composable
    private fun RecLiveRow(modifier: Modifier) {
        Row(modifier.padding(bottom = 96.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { recLiveSeek(-60.0) }) { Text(T("⏪ 1 min"), color = Color.White) }
            OutlinedButton(onClick = { togglePlay() }) { Text(if (paused) T("▶ Play") else T("⏸ Pause"), color = Color.White) }
            OutlinedButton(onClick = { recLiveSeek(60.0) }) { Text(T("1 min ⏩"), color = Color.White) }
            Button(onClick = { recLiveLive() }) { Text(T("● Live")) }
        }
    }

    /** Android TV: everything the media keys do, as buttons (◀ ▶ move, OK presses, Back hides them). */
    @Composable
    private fun TvButtons(modifier: Modifier) {
        val first = remember { FocusRequester() }
        val live = mode == "live"
        @Composable fun B(label: String, focus: Boolean = false, onClick: () -> Unit) =
            OutlinedButton(onClick = { onClick(); if (tvButtons) tvButtonsShow() },
                modifier = if (focus) Modifier.focusRequester(first) else Modifier) { Text(label, color = Color.White, fontSize = 18.sp) }
        Row(modifier.padding(bottom = 48.dp, start = 32.dp, end = 32.dp).background(Palette.surface.copy(alpha = 0.92f), RoundedCornerShape(20.dp))
            .padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (live) {
                if (tsOk) B("⏪ 30 s") { tsSeek(-Timeshift.STEP) }
                B(if (tsPausedAt != null) T("▶ Play") else T("⏸ Pause"), focus = true) { tsToggle() }
                if (tsOk && tsShifted()) B("30 s ⏩") { tsSeek(Timeshift.STEP) }
                if (tsShifted()) B(T("● Live")) { tsLive() }
                B("CH−") { zap(-1) }
                B("CH+") { zap(1) }
                B("☰ " + T("Channels")) { tvButtons = false; showList = true }
                if (info.current.value != null) B("ℹ " + T("Match info")) { tvButtons = false; togglePanel() }
                B("⧉ " + T("Second screen")) { tvButtons = false; showSecondPicker = true }
            } else if (mode == "reclive") {
                B(T("⏪ 1 min")) { recLiveSeek(-60.0) }
                B(if (paused) T("▶ Play") else T("⏸ Pause"), focus = true) { togglePlay() }
                B(T("1 min ⏩")) { recLiveSeek(60.0) }
                B(T("● Live")) { recLiveLive() }
                B("⧉ " + T("Second screen")) { tvButtons = false; showSecondPicker = true }
            } else {
                B("⏪") { player?.seekBack() }
                B(if (paused) T("▶ Play") else T("⏸ Pause"), focus = true) { togglePlay() }
                B("⏩") { player?.seekForward() }
                val show = showId?.let { sid -> app.series.value?.items?.firstOrNull { it.id == sid } }
                val next = show?.let { s -> film?.let { f -> uk.berrie.tv.data.Series.nextEpisode(s, f.id) } }
                if (show != null && next != null) B("⏭ " + T("Next episode")) {
                    saveProgress(); tvButtons = false; nextUp = show to next; playNext()
                }
                if (mode == "recording") recording?.markers?.forEach { m -> B("▶ ${m.label}") { jump(m.byte, Players.offsetOf(recording!!, m)) } }
                if (mode == "recording") B("⧉ " + if (second.active) T("Close second screen") else T("Second screen")) {
                    tvButtons = false; if (second.active) closeSecond() else showSecondPicker = true
                }
            }
            B("■ " + T("Stop")) { tvButtons = false; saveProgress(); if (!offerRate() && !offerDelete()) finish() }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }

    /** "⏭ Skip ads" while an ad break plays (Android TV: OK presses it; phone: tap). */
    @Composable
    private fun SkipAds(@Suppress("UNUSED_PARAMETER") a: uk.berrie.tv.data.AdBreak, modifier: Modifier) {
        Button(onClick = { skipAds() }, modifier = modifier.safeDrawingPadding().padding(end = 32.dp, bottom = if (isTv) 64.dp else 120.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.surface.copy(alpha = 0.92f))) {
            Text(if (isTv) T("⏭ Skip ads (OK)") else T("⏭ Skip ads"), color = Color.White, fontWeight = FontWeight.SemiBold,
                fontSize = if (isTv) 20.sp else 16.sp)
        }
    }

    @Composable
    private fun JumpRow(r: Recording, modifier: Modifier) {
        if (r.markers.isEmpty()) return
        Row(modifier.padding(bottom = 96.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { jump(0, 0.0) }) { Text(T("▶ Start"), color = Color.White) }
            r.markers.forEach { m ->
                Button(onClick = { jump(m.byte, Players.offsetOf(r, m)) }) { Text("▶ ${m.label}") }
            }
        }
    }

    /** "● Recording PSV – AZ on ESPN 1 starts in 7 min" (the same text the Pi puts in the stream for other players). */
    private fun warningText(n: RecordingRef): String {
        val min = kotlin.math.ceil((n.start - nowS) / 60).toInt()
        return when {
            n.channel != null && min <= 0 -> T("● Recording “%s” on %s is starting", n.title, n.channel)
            n.channel != null -> T("● Recording “%s” on %s starts in %s min", n.title, n.channel, min)
            min <= 0 -> T("● Recording “%s” is starting", n.title)
            else -> T("● Recording “%s” starts in %s min", n.title, min)
        }
    }

    /** Subtitle-style line at the bottom of the picture. */
    @Composable
    private fun SubtitleLine(text: String, modifier: Modifier) {
        Surface(modifier.padding(bottom = if (isTv) 48.dp else 32.dp, start = 24.dp, end = 24.dp).safeDrawingPadding(),
            color = Color.Black.copy(alpha = 0.72f), shape = RoundedCornerShape(6.dp)) {
            Text(text, color = Color.White, fontSize = if (isTv) 22.sp else 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }

    /**
     * #4 "Who gets the stream?": a recording is about to take the provider stream.
     * Keep watching cancels that recording (auto-record will not add it again);
     * Let it record hides this card and the busy screen follows at the start.
     */
    @Composable
    private fun StreamChoice(n: RecordingRef, modifier: Modifier) {
        val upcoming by app.upcoming.collectAsState()
        val item = upcoming?.firstOrNull { it.id == n.id }
        var busy by remember(n.id) { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        Surface(modifier.padding(24.dp).safeDrawingPadding(), color = Palette.surface.copy(alpha = 0.96f), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp).width(if (isTv) 620.dp else 460.dp)) {
                Text(warningText(n), color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(T("It takes the stream at %s; this channel stops then.", Fmt.time(n.start)), color = Palette.muted, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp))
                Text(if (item?.canCancel == true) T("Keep watching cancels this recording.") else T("Only an admin can cancel this recording."),
                    color = Palette.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                    if (item?.canCancel == true) Button(enabled = !busy, modifier = Modifier.focusRequester(focus), onClick = {
                        busy = true
                        lifecycleScope.launch {
                            val ok = runCatching { app.api!!.cancel(n.id) }.isSuccess
                            app.refreshStatus(); app.refreshUpcoming()
                            if (!ok) { busy = false; error = T("Could not cancel “%s”", n.title) }
                        }
                    }) { Text(T("Keep watching")) }
                    OutlinedButton(onClick = { followId = n.id; letRecord = letRecord + n.id }) { Text(T("Watch & record"), color = Color.White) }
                    TextButton(onClick = { letRecord = letRecord + n.id }) { Text(T("Let it record"), color = Color.White) }
                }
            }
        }
        LaunchedEffect(n.id) { if (isTv) runCatching { focus.requestFocus() } }
    }

    @Composable
    private fun BusyScreen(r: RecordingRef) {
        val focus = remember { FocusRequester() }
        Column(
            Modifier.fillMaxSize().background(Palette.bg.copy(alpha = 0.96f)).padding(32.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(T("● Recording"), color = Palette.red, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            Text(r.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Text((r.channel ?: "") + T(" · until ") + Fmt.time(r.end), color = Palette.muted)
            Spacer(Modifier.height(12.dp))
            Text(
                T("The provider allows one stream at a time and this recording has it.") + " " +
                    T("This channel starts again by itself when the recording ends."),
                color = Palette.text, modifier = Modifier.width(520.dp),
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { busyRec = null; playRecordingLive(r, false) }, modifier = Modifier.focusRequester(focus)) {
                    Text(T("Watch “%s” live from the recording", r.channel ?: T("the recording")))
                }
                OutlinedButton(onClick = { finish() }) { Text(T("Back"), color = Color.White) }
            }
        }
        LaunchedEffect(r.id) { runCatching { focus.requestFocus() } }
    }

    @Composable
    private fun ErrorScreen(msg: String) {
        val focus = remember { FocusRequester() }
        Column(
            Modifier.fillMaxSize().background(Palette.bg.copy(alpha = 0.92f)).padding(32.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(msg, color = Color.White, fontSize = 18.sp)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    error = null
                    when (mode) {
                        "live" -> group?.let { playLive(it, variant) }
                        "reclive" -> liveRec?.let { playRecordingLive(it, false) }
                        "film" -> film?.let { f ->
                            val at = positionS()
                            lifecycleScope.launch { app.probeHome(); playFilm(f, at) }   // home reachable again?
                        }
                        else -> { sourceIndex = 0; startSource(player?.currentPosition ?: 0) }
                    }
                }, modifier = Modifier.focusRequester(focus)) { Text(T("Try again")) }
                OutlinedButton(onClick = { finish() }) { Text(T("Back"), color = Color.White) }
            }
        }
        LaunchedEffect(msg) { runCatching { focus.requestFocus() } }
    }

    /** The channel list over the picture: the group tabs of Live TV, opening on the group of the channel playing. */
    @Composable
    private fun ChannelListOverlay(@Suppress("UNUSED_PARAMETER") guideIds: Set<Long>) {
        val splitOn = second.active
        if (splitOn) PickStatusLoop()
        val tabs = remember { Tabs.channelTabs(app.groups.value, app.watch.value, Fmt.now(), app.settings.value.hiddenGroups) }
        var shown by remember {
            mutableStateOf(tabs.firstOrNull { it.key == group?.group }?.key ?: Tabs.pick(tabs, app.settings.value.liveTab))
        }
        val tab = tabs.firstOrNull { it.key == shown }
        // the rows of the tab, with a heading before each section of the favourites
        val rows = remember(tab) {
            tab?.sections?.flatMap { sec -> sec.items.mapIndexed { i, g -> (if (i == 0 && tab.sections.size > 1) sec.title else null) to g } } ?: emptyList()
        }
        val focus = remember { FocusRequester() }
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxHeight().width(if (isTv) 460.dp else 340.dp).background(Palette.bg.copy(alpha = 0.95f))
                .safeDrawingPadding().padding(vertical = 12.dp)) {
                if (tabs.size > 1) LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.padding(bottom = 6.dp),
                ) {
                    items(tabs, key = { it.key }) { t ->
                        FilterChip(selected = t.key == shown, onClick = { shown = t.key },
                            label = { Text(t.label, maxLines = 1, color = if (t.key == shown) Palette.cyan else Color.White) })
                    }
                }
                key(shown) {
                    val start = rows.indexOfFirst { it.second.key == group?.key }
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
                    LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                        items(rows.size, key = { rows[it].second.key }) { i ->
                            val (heading, g) = rows[i]
                            val nn = app.nowFor(g)
                            val selected = g.key == group?.key
                            // split screen open: can this channel replace the first screen (its server's stream)?
                            val pa = if (splitOn) uk.berrie.tv.data.SourceLogic.availability(pickStatus, g, false, emptyList(), freeing = group?.source) else null
                            var mod = Modifier.fillMaxWidth().clickable {
                                showList = false
                                if (pa != null && !pa.ok && !selected) splitFailed(pa.reason) else playLive(g)
                            }
                                .background(if (selected) Palette.surface2 else Color.Transparent)
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                            if (i == start.coerceAtLeast(0)) mod = Modifier.focusRequester(focus).then(mod)
                            Column {
                                heading?.let {
                                    Text(it, color = Palette.cyan, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                                        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 2.dp))
                                }
                                Column(mod.alpha(if (pa == null || pa.ok || selected) 1f else .45f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        uk.berrie.tv.ui.common.SourceBadge(if (pa != null) pa.badge else uk.berrie.tv.data.SourceLogic.rowBadge(g), Modifier.padding(end = 6.dp))
                                        Text("${g.number}  ${g.name}", color = if (selected) Palette.cyan else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false))
                                        if (pa?.avail == uk.berrie.tv.data.Avail.FREE) Text("  ● " + T("Free"), color = Color(0xFF4CAF50), fontSize = 12.sp)
                                    }
                                    nn?.now?.let { Text("${Fmt.time(it.start)} ${it.title}", color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    if (pa != null && !pa.ok && !selected && pa.reason.isNotBlank())
                                        Text(pa.reason, color = Color(0xFFFFB74D), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().clickable { showList = false })
        }
        // the channel playing (or the first of the tab) gets the focus when the list opens
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        androidx.activity.compose.BackHandler { showList = false }
    }

    @Composable
    private fun OptionsDialog() {
        val p = player
        Dialog(onDismissRequest = { showOptions = false }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()).width(if (isTv) 520.dp else 320.dp)) {
                    recording?.let { r ->
                        Section(T("Jump to"))
                        Opt("▶ " + T("From the start")) { showOptions = false; jump(0, 0.0) }
                        r.markers.forEach { m -> Opt("▶ ${m.label}  (${Fmt.time(m.at)})") { showOptions = false; jump(m.byte, Players.offsetOf(r, m)) } }
                    }
                    if (mode == "film") {
                        Section(T("Jump to"))
                        Opt("▶ " + T("From the start")) { showOptions = false; player?.seekTo(0) }
                        Section(T("Subtitles"))
                        if (subs.items.isNotEmpty()) {
                            Opt((if (subtitle == null) "● " else "   ") + T("Off")) { showOptions = false; setSubtitle(null) }
                            uk.berrie.tv.data.Subtitles.perLanguage(subs.items, app.settings.value.subtitles.order).forEach { st ->
                                Opt((if (subtitle?.lang == st.lang) "● " else "   ") + uk.berrie.tv.data.Subtitles.label(st.lang) +
                                    (st.name.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")) { showOptions = false; setSubtitle(st) }
                            }
                        }
                        Opt("   " + T("Subtitle settings…")) { showOptions = false; showSubSettings = true }
                    }
                    if (earsAllowed()) {
                        Section(T("Sound"))
                        Opt((if (ears) "● " else "   ") + "🎧 " + T("Ears only")) { showOptions = false; switchEars(!ears) }
                    } else if (!isTv) partnerWhy()?.let { why ->
                        Section(T("Sound"))
                        Opt("   🎧 " + T("Ears only") + " · " + why) { partnerToast() }
                        Opt("   " + T("📺 Play on…") + " · " + why) { partnerToast() }
                    }
                    if (isTv) {
                        Section(T("Equal volume"))
                        val ev = app.settings.value.equalVolume
                        EqualVolume.MODES.forEach { (k, label) ->
                            Opt((if (ev == k && !(equalFailed && k != EqualVolume.OFF)) "● " else "   ") + label) { showOptions = false; setEqualVolume(k) }
                        }
                    }
                    if (castItem() != null) {
                        Section(T("Play on another device"))
                        Opt(T("📺 Play on…")) { showOptions = false; showCast = true }
                    }
                    // a recording first: the split screen too (live channels or another recording next to it)
                    if (mode == "recording" || mode == "reclive") {
                        Section(T("Split screen"))
                        if (second.active) Opt("✕ " + T("Close second screen")) { showOptions = false; closeSecond() }
                        else Opt("⧉ " + T("Second screen")) { showOptions = false; showSecondPicker = true }
                        Opt("⚙ " + T("Split screen…")) { showOptions = false; showSplitSettings = true }
                    }
                    if (mode == "live") group?.let { g ->
                        if (g.variants.size > 1) {
                            Section(T("Quality"))
                            g.variants.forEach { v ->
                                Opt((if (v.id == variant?.id) "● " else "   ") + v.name) { showOptions = false; playLive(g, v) }
                            }
                        }
                        if (previousKey != null) Opt(T("↩ Last channel")) { showOptions = false; lastChannel() }
                        Section(T("Sport"))
                        if (info.current.value != null) Opt("ℹ " + T("Match info")) { showOptions = false; togglePanel() }
                        if (second.active) Opt("✕ " + T("Close second screen")) { showOptions = false; closeSecond() }
                        else Opt("⧉ " + T("Second screen")) { showOptions = false; showSecondPicker = true }
                        Opt("⚙ " + T("Split screen…")) { showOptions = false; showSplitSettings = true }
                        if (tsShifted() || tsProgramme() != null) {
                            Section(T("Pause & rewind"))
                            if (tsShifted()) Opt(T("● Back to live")) { showOptions = false; tsLive() }
                            tsProgramme()?.let { prog -> Opt(T("⏮ From the start of ") + "“${prog.title}” (${Fmt.time(prog.start)})") { showOptions = false; tsPlay(prog.start) } }
                        }
                    }
                    if (p != null) {
                        val audio = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                        if (audio.size + audio.sumOf { it.length } > 2) {
                            Section(T("Audio"))
                            audio.forEach { tg ->
                                for (j in 0 until tg.length) {
                                    if (!tg.isTrackSupported(j)) continue
                                    val f = tg.getTrackFormat(j)
                                    val label = listOfNotNull(f.label, f.language?.uppercase(), f.sampleMimeType?.substringAfter('/'))
                                        .joinToString(" · ").ifBlank { T("Track ") + (j + 1) }
                                    Opt((if (tg.isTrackSelected(j)) "● " else "   ") + label) {
                                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                            .setOverrideForType(TrackSelectionOverride(tg.mediaTrackGroup, j)).build()
                                        if (mode == "live") group?.let { g -> app.rememberAudio(g.key, f.language) }
                                        showOptions = false
                                    }
                                }
                            }
                        }
                    }
                    Section(T("Sleep timer") + (sleepAt?.let { " (" + T("until ") + Fmt.time(it / 1000.0) + ")" } ?: ""))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(0, 30, 60, 90).forEach { m ->
                            TextButton(onClick = { sleepAt = if (m == 0) null else System.currentTimeMillis() + m * 60_000L; showOptions = false }) {
                                Text(if (m == 0) T("Off") else T("%s min", m))
                            }
                        }
                    }
                    if (p != null) {
                        Section(T("Stream"))
                        val vf = p.videoFormat
                        val af = p.audioFormat
                        Text(
                            listOfNotNull(
                                vf?.let { "${it.width}×${it.height} ${it.sampleMimeType?.substringAfter('/') ?: ""} ${if (it.frameRate > 0) "${it.frameRate.toInt()} fps" else ""}" },
                                af?.let { T("audio") + " ${it.sampleMimeType?.substringAfter('/')} ${it.channelCount} ch" },
                                T("buffer %s s", p.totalBufferedDuration / 1000),
                                variant?.takeIf { mode == "live" }?.let { if (triedDirect || it.streams.ts.isBlank()) T("via tv-proxy (direct)") else T("via media relay") },
                                (recording ?: film)?.let { sources.getOrNull(sourceIndex)?.where?.let { w -> if (w == "home") T("from srv01 (home)") else T("from the server") } },
                            ).joinToString("\n"),
                            color = Palette.muted, fontSize = 13.sp,
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    TextButton(onClick = { showOptions = false }) { Text(T("Close")) }
                }
            }
        }
    }

    /** "Did you like it?": like / don't like / not now; on the phone also a why (the TV has no keyboard for it). */
    @Composable
    private fun RateDialog(item: uk.berrie.tv.data.RateAsk) {
        val R = uk.berrie.tv.data.Rate
        var why by remember(item.key) { mutableStateOf("") }
        var like by remember(item.key) { mutableStateOf<Boolean?>(null) }
        val focus = remember { FocusRequester() }
        var sug by remember(item.key) { mutableStateOf<List<uk.berrie.tv.data.Suggestion>>(emptyList()) }
        LaunchedEffect(item.key) {                       // "maybe you like these"
            val api = app.api ?: return@LaunchedEffect
            sug = runCatching { api.suggestions(item.title, item.year).items }.getOrElse { emptyList() }
        }
        fun send(vote: String) { app.ratings.answer(item, vote, if (vote == "skip") "" else why); rateDone() }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { send("skip") },
            title = { Text(R.title()) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.title + if (item.year.isNotBlank()) " (${item.year})" else "", fontWeight = FontWeight.SemiBold)
                    if (isTv) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(modifier = Modifier.focusRequester(focus), onClick = { send("like") }) { Text(R.like()) }
                        Button(onClick = { send("dislike") }) { Text(R.dislike()) }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            androidx.compose.material3.FilterChip(selected = like == true, onClick = { like = true }, label = { Text(R.like()) })
                            androidx.compose.material3.FilterChip(selected = like == false, onClick = { like = false }, label = { Text(R.dislike()) })
                        }
                        androidx.compose.material3.OutlinedTextField(
                            value = why, onValueChange = { why = it.take(uk.berrie.tv.data.Picks.NOTE_MAX) },
                            placeholder = { Text(R.hint(like)) }, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
                        )
                    }
                    if (sug.isNotEmpty()) {
                        Text(T("Maybe you like these:"), color = Palette.muted, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            sug.take(4).forEach { s ->
                                val f = uk.berrie.tv.data.TodayFor.suggestionFilm(s, app.films.value?.items ?: emptyList())
                                Column(Modifier.width(84.dp).clickable {
                                    if (f.vod == null) app.say(T("\u201c%s\u201d cannot be played", s.title))
                                    else PlayerActivity.provider(this@PlayerActivity, f, 0.0)
                                }) {
                                    uk.berrie.tv.ui.common.FilmPoster(f, s.poster.ifBlank { null }, Modifier.fillMaxWidth(),
                                        corner = 8.dp, titleSize = 11.sp, badges = false)
                                    Text(s.title, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    Text(R.note(), color = Palette.muted, fontSize = 13.sp)
                }
            },
            confirmButton = {
                if (!isTv) Button(enabled = like != null, onClick = { send(if (like == true) "like" else "dislike") }) { Text(T("Save")) }
            },
            dismissButton = { OutlinedButton(onClick = { send("skip") }) { Text(R.notNow()) } },
        )
        LaunchedEffect(item.key) { if (isTv) runCatching { focus.requestFocus() } }
    }

    @Composable
    private fun DeleteDownloadDialog(dl: uk.berrie.tv.download.Downloads.Info) {
        // the server copy: only offered when it is there and on this server
        val onServer = dl.meta.server == app.api?.baseUrl &&
            app.library.value?.firstOrNull { it.id == dl.meta.recordingId }?.sources?.any { uk.berrie.tv.data.SourceLogic.onServer(it.where) } == true
        var alsoServer by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askDelete = null; finish() },
            title = { Text(T("Delete the download?")) },
            text = {
                Column {
                    Text(T("“%s” is on this device (%s). Delete it to free the space?", dl.meta.title, Fmt.bytes(dl.bytes)))
                    if (onServer) Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 12.dp).clickable { alsoServer = !alsoServer },
                    ) {
                        androidx.compose.material3.Checkbox(checked = alsoServer, onCheckedChange = { alsoServer = it })
                        Text(T("Also delete it from the Pi"))
                    }
                }
            },
            confirmButton = {
                Button(modifier = Modifier.focusRequester(focus), onClick = {
                    uk.berrie.tv.download.Downloads.remove(this, dl.id)
                    if (alsoServer) app.launch {
                        val msg = app.attempt { it.deleteRecording(dl.meta.recordingId) }
                            .fold({ T("Deleted from the Pi: %s", dl.meta.title) }, { T("Not deleted from the Pi: %s", T(it.message ?: "")) })
                        app.refreshLibrary(); app.say(msg)
                    }
                    askDelete = null; finish()
                }) { Text(T("Delete")) }
            },
            dismissButton = { OutlinedButton(onClick = { askDelete = null; finish() }) { Text(T("Keep")) } },
        )
        LaunchedEffect(dl.id) { if (isTv) runCatching { focus.requestFocus() } }
    }

    /** Ears only: what plays, what it saves, and back to the picture. */
    @Composable
    private fun EarsCard(modifier: Modifier) {
        Column(modifier.padding(24.dp).background(Palette.surface.copy(alpha = 0.96f), RoundedCornerShape(20.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Headphones, null, tint = Palette.cyan, modifier = Modifier.size(56.dp))
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp))
            Text(EarsOnly.note(live = mode == "live", fallback = !earsAudio), color = Palette.muted, fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp))
            Text(T("Keeps playing with the screen off · stop it in the notification"), color = Palette.muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 14.dp)) {
                Button(onClick = { switchEars(false) }) { Text(T("Back to the picture")) }
                OutlinedButton(onClick = { togglePlay() }) { Text(if (paused) T("Play") else T("Pause"), color = Color.White) }
            }
        }
    }

    @Composable
    private fun SubtitleSettingsDialog() {
        Dialog(onDismissRequest = { showSubSettings = false }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Palette.surface) {
                Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()).width(if (isTv) 620.dp else 340.dp)) {
                    Text(T("Subtitle settings"), color = Palette.cyan, fontWeight = FontWeight.SemiBold)
                    uk.berrie.tv.ui.common.SubtitleSettings(app, labelColor = Palette.muted) { sel, label, click ->
                        FilterChip(selected = sel, onClick = click, label = { Text(label, color = if (sel) Palette.cyan else Color.White) })
                    }
                    TextButton(onClick = { showSubSettings = false }, modifier = Modifier.padding(top = 8.dp)) { Text(T("Close")) }
                }
            }
        }
    }

    /** §10: size, colours and position of the subtitles (stored on this device). */
    private fun styleSubtitles(v: PlayerView, p: uk.berrie.tv.data.SubtitlePrefs) {
        val sv = v.subtitleView ?: return
        val shadow = uk.berrie.tv.data.SubtitleStyle.shadow(p)
        sv.setApplyEmbeddedStyles(false)
        sv.setApplyEmbeddedFontSizes(false)
        sv.setStyle(androidx.media3.ui.CaptionStyleCompat(
            uk.berrie.tv.data.SubtitleStyle.foreground(p).toInt(),
            uk.berrie.tv.data.SubtitleStyle.background(p).toInt(),
            android.graphics.Color.TRANSPARENT,
            if (shadow) androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW else androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE,
            android.graphics.Color.BLACK, null,
        ))
        sv.setFractionalTextSize(uk.berrie.tv.data.SubtitleStyle.fraction(p))
        sv.setBottomPaddingFraction(uk.berrie.tv.data.SubtitleStyle.bottomPadding(p))
    }

    @Composable
    private fun Section(t: String) {
        Text(t, color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
    }

    @Composable
    private fun Opt(t: String, onClick: () -> Unit) {
        TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
            Text(t, modifier = Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
