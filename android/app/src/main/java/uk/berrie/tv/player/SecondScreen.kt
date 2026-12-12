package uk.berrie.tv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.SecondStart
import uk.berrie.tv.data.SplitCheck
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SplitState
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.StreamsLogic
import uk.berrie.tv.data.T

/**
 * The second player of the split screen (docs/API_SPLIT.md 4): a second ExoPlayer for a second live channel next to
 * the first. Before it opens: GET /streams/status (a free slot, or the channel open already). When it shows no
 * picture within 10 s, or its decoder fails, the device cannot play two videos: it is closed, the reason is told
 * ([onFail]), remembered on this device and reported. [close] releases it (also on leaving the player).
 */
@OptIn(UnstableApi::class)
class SecondScreen(
    private val ctx: Context,
    private val app: AppState,
    private val scope: CoroutineScope,
    /** The first player (its volume follows the sound choice). */
    private val first: () -> ExoPlayer?,
    /** The first picture's view (the player's own PlayerView). */
    private val firstView: () -> PlayerView?,
    /** The check refused, or the second player failed: the message (the player then offers the info panel). */
    private val onFail: (String) -> Unit,
) {
    var group by mutableStateOf<ChannelGroup?>(null); private set
    var channelId by mutableStateOf<Long?>(null); private set
    /** The match on the second channel (for the scoreboard and the club colours). */
    var match by mutableStateOf<SportMatch?>(null)
    var state by mutableStateOf(SplitState()); private set
    var checking by mutableStateOf(false); private set
    var player: ExoPlayer? = null; private set
    var view: PlayerView? = null
        set(v) { field = v; bind() }
    private var start: SecondStart? = null
    private var watchJob: Job? = null
    private var retried = false

    /** A recording as the second screen (no provider stream; SplitRec in data/Split.kt), and its position. */
    var rec by mutableStateOf<uk.berrie.tv.data.RecPick?>(null); private set
    var recState by mutableStateOf<uk.berrie.tv.data.RecScreen?>(null); private set
    private var recJob: Job? = null

    val active get() = group != null || rec != null

    private val prefs get() = ctx.getSharedPreferences("split", Context.MODE_PRIVATE)

    /** This device failed to play two videos before (Settings → "Try split screen again on this device" forgets it). */
    fun deviceCannot(): Boolean = prefs.getBoolean(KEY, false)
    private fun rememberCannot() = prefs.edit().putBoolean(KEY, true).apply()

    /** Opens [g] (quality [channelId], else the usual choice) as the second screen, after the status check. */
    fun open(g: ChannelGroup, channelId: Long?, m: SportMatch?) {
        if (checking) return
        checking = true
        scope.launch {
            try {
                val a = app.api ?: return@launch
                val ids = g.ids
                val st = runCatching { a.streamsStatus() }.getOrElse { e -> onFail(e.message ?: T("Could not reach the server")); return@launch }
                when (val c = StreamsLogic.check(st, ids, deviceCannot(), g.source)) {
                    SplitCheck.Ok -> start(g, channelId, m)
                    is SplitCheck.OneStream -> onFail(c.message)
                    is SplitCheck.Busy -> onFail(c.message)
                    is SplitCheck.Device -> onFail(c.message)
                }
            } finally { checking = false }
        }
    }

    /**
     * Opens recording [r] as the second screen: from disk, no stream check needed (it always works). A finished one
     * from where it was left, one still being recorded from its start.
     */
    fun openRecording(r: uk.berrie.tv.data.RecPick) {
        val a = app.api ?: return
        release()
        group = null; channelId = null; match = null
        val src = if (r.live) a.liveUrl(r.id, true) else r.recording?.let { app.orderedSources(it).firstOrNull()?.url }
        if (src == null) { onFail(T("This recording is not available from here")); return }
        state = SplitLogic.fromPrefs(app.splitPrefs.value)
        rec = r
        val resume = if (r.live) 0.0 else r.recording?.resumeAt ?: 0.0
        recState = uk.berrie.tv.data.RecScreen(r.id, resume, r.recording?.durationS ?: 0.0)
        val p = Players.create(ctx, live = r.live, bufferS = app.settings.value.bufferSeconds)
        player = p
        bind()
        val s = SecondStart(System.currentTimeMillis())
        start = s
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { s.picture() }
            override fun onPlayerError(error: PlaybackException) { if (!s.started) s.error(error.errorCodeName + ": " + (error.message ?: "")) else onFail(T("The second screen stopped")) }
            override fun onPlaybackStateChanged(st: Int) {
                if (st == Player.STATE_ENDED) recState?.let { recState = uk.berrie.tv.data.SplitRec.end(it); saveRec() }
            }
        })
        p.setMediaSource(Players.source(app.api, src, live = r.live), (resume * 1000).toLong())
        applyVolumes()
        p.prepare(); p.play()
        watchJob = scope.launch {
            while (true) {
                delay(1000)
                val why = s.verdict(System.currentTimeMillis()) ?: if (s.started) return@launch else continue
                fail(why)
                return@launch
            }
        }
        // the position (for the seek keys and the progress, saved every 30 s like normal playback)
        recJob = scope.launch {
            while (true) {
                delay(1000)
                val pl = player ?: break
                val cur = recState ?: break
                if (cur.ended) continue
                val dur = pl.duration.takeIf { it > 0 }?.div(1000.0) ?: 0.0
                val (n, due) = uk.berrie.tv.data.SplitRec.tick(cur, pl.currentPosition / 1000.0, dur, System.currentTimeMillis())
                recState = n
                if (due) saveRec()
            }
        }
    }

    /** Saves the recording screen's progress (not for one still being recorded). */
    private fun saveRec() {
        val r = rec ?: return
        if (r.live) return
        val body = recState?.let { uk.berrie.tv.data.SplitRec.progress(it) } ?: return
        app.launch { app.attempt { it.saveProgress(r.id, body) } }
    }

    /** The seek keys on the recording screen: [deltaS] seconds. */
    fun seek(deltaS: Double) {
        val p = player ?: return
        val r = recState ?: return
        val to = uk.berrie.tv.data.SplitRec.seekTo(p.currentPosition / 1000.0, deltaS, r.durationS)
        if (r.ended) { recState = r.copy(ended = false); p.play() }
        p.seekTo((to * 1000).toLong())
    }

    /** Play / pause the recording screen. */
    fun togglePlay() { player?.let { it.playWhenReady = !it.playWhenReady } }

    /** "Ended" → Replay: the recording from its start. */
    fun replay() {
        val p = player ?: return
        recState = recState?.let { uk.berrie.tv.data.SplitRec.replay(it) }
        p.seekTo(0); p.play()
    }

    private fun start(g: ChannelGroup, cid: Long?, m: SportMatch?) {
        release()
        rec = null; recState = null
        val v = g.variants.firstOrNull { it.id == cid } ?: g.pick(app.settings.value.preferQuality, app.isMetered())
        val url = v.streams.ts.ifBlank { v.streams.direct }
        if (url.isBlank()) { onFail(T("This channel has no stream")); return }
        state = SplitLogic.fromPrefs(app.splitPrefs.value)
        group = g; channelId = v.id; match = m; retried = false
        val p = Players.create(ctx, live = true, bufferS = app.settings.value.bufferSeconds)
        player = p
        bind()
        val s = SecondStart(System.currentTimeMillis())
        start = s
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { s.picture() }
            override fun onPlayerError(error: PlaybackException) {
                val why = error.errorCodeName + ": " + (error.message ?: "")
                if (!s.started) { s.error(why); return }
                // it ran and stopped (a recording took the slot, the stream ended): reconnect once, then say why
                if (!retried) { retried = true; p.prepare(); p.play(); return }
                scope.launch {
                    val st = runCatching { app.api?.streamsStatus() }.getOrNull()
                    close()
                    onFail(if (st != null && StreamsLogic.refused(st, g.ids, g.source)) StreamsLogic.refusedMessage(st, g.source) else T("The second screen stopped"))
                }
            }
        })
        p.setMediaSource(Players.live(app.api, url, uk.berrie.tv.data.SourceLogic.liveHls(v)))
        applyVolumes()
        p.prepare(); p.play()
        watchJob = scope.launch {
            while (true) {
                delay(1000)
                val why = s.verdict(System.currentTimeMillis()) ?: if (s.started) return@launch else continue
                fail(why)
                return@launch
            }
        }
    }

    /** No picture in time, or an error before the first picture. */
    private suspend fun fail(why: String) {
        val g = group
        val st = runCatching { app.api?.streamsStatus() }.getOrNull()
        close()
        // refused for want of a slot: not the device
        if (st != null && g != null && StreamsLogic.refused(st, g.ids, g.source)) { onFail(StreamsLogic.refusedMessage(st, g.source)); return }
        // it did not come in time: the stream was slow or the server was busy. The device may still be able to play
        // two videos (it often did before), so this is not remembered as a device that cannot.
        if (SecondStart.timedOut(why)) {
            onFail(T("The second screen did not start in time") + " ($why)")
            return
        }
        if (!SecondStart.deviceError(why)) { onFail(T("The second screen did not start") + " ($why)"); return }
        rememberCannot()
        app.reportError("player", "Split screen: the second video did not start ($why)",
            "device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT}", g?.name ?: "")
        onFail(T("This device cannot play two videos at the same time"))
    }

    /** [s] (a layout, a selection, a swap, the sound): shown and remembered for the profile. */
    fun update(s: SplitState) { state = s; applyVolumes(); bind(); app.setSplitPrefs(SplitLogic.toPrefs(s)) }

    /** The first player changed (another quality, a zap): back in the first place. */
    fun firstChanged() { if (active) { state = state.copy(swapped = false); bind(); applyVolumes() } }

    /**
     * The players in their views: the first view (first place) shows stream [SplitState.first], the second view the
     * other. Swapping moves the players, never the views (a SurfaceView under a TextureView keeps its order).
     */
    fun bind() {
        val a = firstView()
        val p0 = first()
        val p1 = player
        val (forA, forB) = if (active && state.swapped) p1 to p0 else p0 to p1
        if (a?.player === forA && view?.player === forB) return
        a?.player = null; view?.player = null
        a?.player = forA; view?.player = forB
    }

    /** Sets the two volumes (the main one full, the other muted or lower). */
    fun applyVolumes() {
        val (a, b) = if (active) SplitLogic.volumes(state) else 1f to 0f
        first()?.volume = a
        player?.volume = b
    }

    private fun release() {
        // a recording screen: its progress saved where it is now
        if (rec != null) { recState = recState?.let { if (it.ended) it else it.copy(positionS = (player?.currentPosition ?: 0L) / 1000.0) }; saveRec() }
        recJob?.cancel(); recJob = null
        watchJob?.cancel(); watchJob = null
        start = null
        view?.player = null
        state = state.copy(swapped = false)
        firstView()?.let { v -> if (v.player !== first()) { v.player = null; v.player = first() } }
        player?.release(); player = null
    }

    /** Closes the second screen (Back, leaving the player, the app to the background): the slot is given back. */
    fun close() {
        release()
        group = null; channelId = null; match = null; rec = null; recState = null
        first()?.volume = 1f
    }

    companion object {
        private const val KEY = "cannot_play_two"
        /** Settings: this device was found not to play two videos ("Try split screen again" forgets it). */
        fun cannot(ctx: Context) = ctx.getSharedPreferences("split", Context.MODE_PRIVATE).getBoolean(KEY, false)
        fun forget(ctx: Context) = ctx.getSharedPreferences("split", Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
