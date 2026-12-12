package uk.berrie.tv.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.SecondStart
import uk.berrie.tv.data.SplitCheck
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SplitState
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.StreamsLogic
import uk.berrie.tv.data.T
import java.io.File

/**
 * The split screen of the desktop app (docs/API_SPLIT.md 4; the rules in data/Split.kt): a second mpv in a second video
 * area next to the first. Before it opens: GET /streams/status. No picture within 10 s (or an error before it): the
 * computer cannot play two videos (remembered, reported, the info panel instead). Swapping moves the two areas (mpv
 * stays in its own window).
 */
class DesktopSplit(private val st: DesktopState) {
    var group by mutableStateOf<ChannelGroup?>(null); private set
    var channelId by mutableStateOf<Long?>(null); private set
    var match by mutableStateOf<SportMatch?>(null); private set
    var state by mutableStateOf(SplitState()); private set
    /** Why there is no second screen (busy, one stream, this computer); the dialog offers the info panel. */
    var message by mutableStateOf<String?>(null)
    var showSettings by mutableStateOf(false)
    var picker by mutableStateOf(false)
    private var checking = false
    private var mpv: Mpv? = null
    private var wid = 0L
    private var url: String? = null
    private var start: SecondStart? = null
    private var watchJob: Job? = null
    private var retried = false

    /** A recording as the second screen (no provider stream; SplitRec in data/Split.kt), and its position. */
    var rec by mutableStateOf<uk.berrie.tv.data.RecPick?>(null); private set
    var recState by mutableStateOf<uk.berrie.tv.data.RecScreen?>(null); private set
    /** The first screen's recording ended while the split screen is on: "Ended" with Replay / Close. */
    var firstEnded by mutableStateOf(false)

    val active get() = group != null || rec != null

    /** The split screen can be on: live TV, or a recording first. */
    fun allowed(): Boolean = st.playing?.mode.let { it == "live" || it == "recording" || it == "reclive" }

    /** /streams/status while the picker, the info panel's Other matches or the channel list (split open) shows. */
    var pickStatus by mutableStateOf<uk.berrie.tv.data.StreamsStatus?>(null)

    /** Refreshes [pickStatus] (the callers' loop, every 15 s while shown). */
    suspend fun refreshStatus() { st.api?.let { a -> runCatching { a.streamsStatus() }.onSuccess { pickStatus = it } } }

    /** Can [g] open as the second screen now (its own server's streams, data/Sources.kt)? */
    fun avail(g: ChannelGroup): uk.berrie.tv.data.Playable =
        uk.berrie.tv.data.SourceLogic.availability(pickStatus, g, st.settings.cannotPlayTwo, st.playing?.group?.ids ?: emptyList())

    /** A picker row was selected: open it, or (not playable) say why and offer the info panel. */
    fun pick(g: ChannelGroup, cid: Long?, m: SportMatch?, p: uk.berrie.tv.data.Playable) {
        picker = false
        if (p.ok) open(g, cid, m) else failed(p.reason)
    }

    /** Opens [g] (quality [cid]) as the second screen next to the live channel playing. */
    fun open(g: ChannelGroup, cid: Long?, m: SportMatch?) {
        if (checking || !allowed()) return
        if (st.playing?.group?.key == g.key) { st.say(T("This channel is playing already")); return }
        checking = true
        st.scope.launch {
            try {
                val a = st.api ?: return@launch
                val s = runCatching { a.streamsStatus() }.getOrElse { e -> message = e.message ?: T("Could not reach the server"); return@launch }
                when (val c = StreamsLogic.check(s, g.ids, st.settings.cannotPlayTwo, g.source)) {
                    SplitCheck.Ok -> begin(g, cid, m)
                    is SplitCheck.OneStream -> failed(c.message)
                    is SplitCheck.Busy -> failed(c.message)
                    is SplitCheck.Device -> failed(c.message)
                }
            } finally { checking = false }
        }
    }

    /** Opens recording [r] as the second screen: from disk, no stream check (it always works). */
    fun openRecording(r: uk.berrie.tv.data.RecPick) {
        if (!allowed()) return
        val p = st.playing
        if (p != null && p.recordingId == r.id && p.mode != "live") { st.say(T("This recording is playing already")); return }
        val a = st.api ?: return
        val u = if (r.live) a.liveUrl(r.id, true) else r.recording?.let { st.orderedSources(it).firstOrNull()?.url }
        if (u == null) { failed(T("This recording is not available from here")); return }
        close()
        state = SplitLogic.fromPrefs(st.settings.split)
        url = u; retried = false
        val resume = if (r.live) 0.0 else r.recording?.resumeAt ?: 0.0
        recState = uk.berrie.tv.data.RecScreen(r.id, resume, r.recording?.durationS ?: 0.0)
        rec = r                                         // the second video area appears: attach() starts mpv in it
    }

    /** Saves the recording screen's progress (not for one still being recorded). */
    private fun saveRec() {
        val r = rec ?: return
        if (r.live) return
        val body = recState?.let { uk.berrie.tv.data.SplitRec.progress(it) } ?: return
        st.scope.launch { runCatching { st.api?.saveProgress(r.id, body) } }
    }

    /** The seek keys on the recording screen. */
    fun seek(deltaS: Double) {
        val r = recState ?: return
        val to = uk.berrie.tv.data.SplitRec.seekTo(r.positionS, deltaS, r.durationS)
        if (r.ended) recState = r.copy(ended = false)
        st.scope.launch { runCatching { mpv?.command("seek", to, "absolute"); mpv?.set("pause", false) } }
    }

    fun togglePause() { st.scope.launch { runCatching { mpv?.command("cycle", "pause") } } }

    /** "Ended" → Replay. */
    fun replay() {
        recState = recState?.let { uk.berrie.tv.data.SplitRec.replay(it) }
        st.scope.launch { runCatching { mpv?.command("seek", 0, "absolute"); mpv?.set("pause", false) } }
    }

    /** The seek keys / buttons while split: the selected screen (with the sound) when it is a recording. */
    fun seekSelected(deltaS: Double): Boolean {
        val p = st.playing ?: return false
        return when (uk.berrie.tv.data.SplitRec.seekTarget(state) { i -> if (i == 1) rec != null else p.mode == "recording" || p.mode == "reclive" }) {
            1 -> { seek(deltaS); true }
            0 -> { st.seek(deltaS.toInt()); true }
            else -> state.main == 1           // the second one is live: nothing to seek
        }
    }

    private fun failed(msg: String) {
        message = msg
        if (st.liveInfo.current.value != null && !st.liveInfo.state.value.open) st.liveInfo.open()
    }

    private suspend fun begin(g: ChannelGroup, cid: Long?, m: SportMatch?) {
        close()
        val v = g.variants.firstOrNull { it.id == cid } ?: g.pick(st.settings.quality)
        val u = v.streams.ts.ifBlank { v.streams.direct }
        if (u.isBlank()) { failed(T("This channel has no stream")); return }
        state = SplitLogic.fromPrefs(st.settings.split)
        url = u; retried = false
        match = m ?: st.api?.let { a -> runCatching { a.sportDay(null, true) }.getOrNull() }?.let { d ->
            uk.berrie.tv.data.LiveMatchLogic.findMatch(d.leagues, g.ids, uk.berrie.tv.ui.common.Fmt.now())
        }
        group = g; channelId = v.id                    // the second video area appears: attach() starts mpv in it
    }

    /** The second video area's native window exists: mpv in it, then the channel. */
    fun attach(w: Long) {
        if (!active || (w == wid && mpv?.running == true)) return
        wid = w
        // the 10 s start from the moment the second video area exists
        val s = SecondStart(System.currentTimeMillis())
        start = s
        watchJob?.cancel()
        watchJob = st.scope.launch {
            while (true) {
                delay(1000)
                val why = s.verdict(System.currentTimeMillis()) ?: if (s.started) return@launch else continue
                fail(why); return@launch
            }
        }
        st.scope.launch {
            try {
                val m = mpv ?: Mpv(Mpv.findBinary(), ::onEvent, "split").also { mpv = it }
                m.start(w, File(st.cacheDir, "player2").apply { mkdirs() }, writeInputConf(st.store.dir))
                val u = url ?: return@launch
                val r = rec
                m.load(u, st.mediaHeaders(u), if (r != null && !r.live) recState?.positionS ?: 0.0 else 0.0, live = r == null || r.live, bufferS = st.settings.bufferS)
                applyVolumes()
            } catch (e: Exception) { start?.error(e.message ?: "mpv") }
        }
    }

    private fun onEvent(event: String, o: JsonObject) {
        st.scope.launch {
            when (event) {
                "playback-restart" -> start?.picture()
                "property-change" -> when ((o["name"] as? JsonPrimitive)?.content) {
                    "video-params" -> if (o["data"] is JsonObject) start?.picture()
                    // a recording screen: its position (progress every 30 s like normal playback)
                    "time-pos", "duration" -> {
                        val cur = recState ?: return@launch
                        if (cur.ended) return@launch
                        val v = (o["data"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return@launch
                        if ((o["name"] as JsonPrimitive).content == "duration") { recState = cur.copy(durationS = v); return@launch }
                        val (n, due) = uk.berrie.tv.data.SplitRec.tick(cur, v, cur.durationS, System.currentTimeMillis())
                        recState = n
                        if (due) saveRec()
                    }
                }
                "client-message" -> st.mpvMessage(Mpv.args(o))
                "end-file" -> {
                    val reason = (o["reason"] as? JsonPrimitive)?.content
                    if (reason != "error" && reason != "eof") return@launch
                    // a recording screen at its end: "Ended" with Replay / Close
                    if (reason == "eof" && rec != null) { recState = recState?.let { uk.berrie.tv.data.SplitRec.end(it) }; saveRec(); return@launch }
                    val s = start ?: return@launch
                    if (!s.started) { s.error(mpv?.lastError?.takeIf { it.isNotBlank() } ?: "end-file $reason"); return@launch }
                    // it ran and stopped (a recording took the slot): reconnect once, then say why
                    if (!retried) { retried = true; url?.let { u -> runCatching { mpv?.load(u, st.mediaHeaders(u), 0.0, true, st.settings.bufferS) } }; return@launch }
                    val g = group
                    val status = runCatching { st.api?.streamsStatus() }.getOrNull()
                    close()
                    failed(if (status != null && g != null && StreamsLogic.refused(status, g.ids, g.source)) StreamsLogic.refusedMessage(status, g.source) else T("The second screen stopped"))
                }
                "mpv-exit" -> { mpv = null; wid = 0 }
            }
        }
    }

    private suspend fun fail(why: String) {
        val g = group
        val status = runCatching { st.api?.streamsStatus() }.getOrNull()
        close()
        if (status != null && g != null && StreamsLogic.refused(status, g.ids, g.source)) { failed(StreamsLogic.refusedMessage(status, g.source)); return }
        // it did not come in time: the stream was slow or the server was busy. This computer may still be able to play
        // two videos (it often did before), so it is not remembered as a computer that cannot.
        if (SecondStart.timedOut(why)) {
            failed(T("The second screen did not start in time") + " ($why)")
            return
        }
        if (!SecondStart.deviceError(why)) { failed(T("The second screen did not start") + " ($why)"); return }
        st.updateSettings { it.copy(cannotPlayTwo = true) }
        st.reportError("player", "Split screen: the second video did not start ($why)", "os=${System.getProperty("os.name")} ${System.getProperty("os.version")}", g?.name ?: "")
        failed(T("This device cannot play two videos at the same time"))
    }

    /** A layout, a selection, the sound: shown and remembered for the profile. */
    fun update(s: SplitState) {
        state = s
        applyVolumes()
        st.updateSettings { it.copy(split = SplitLogic.toPrefs(s)) }
    }

    fun cycle() { if (active) update(SplitLogic.cycle(state)) }
    fun switchSound() { if (active) update(SplitLogic.switchSound(state)) }
    fun select(stream: Int) { if (active) update(SplitLogic.select(state, stream)) }
    /** Tab: the other picture gets the sound (the small one swaps to big). */
    fun selectOther() = select(1 - state.main)

    /** The settings sheet changed: the running split screen follows (and Settings remembers it). */
    fun prefsChanged(p: uk.berrie.tv.data.SplitPrefs) {
        st.updateSettings { it.copy(split = p) }
        if (active) { state = SplitLogic.applyPrefs(state, p); applyVolumes() }
    }

    fun applyVolumes() {
        val (a, b) = if (active) SplitLogic.volumes(state) else 1f to 0f
        st.scope.launch {
            runCatching { st.mpv?.takeIf { it.running }?.set("volume", (a * 100).toDouble()) }
            runCatching { mpv?.takeIf { it.running }?.set("volume", (b * 100).toDouble()) }
        }
    }

    /** The first channel changed (a zap, another quality): its place stays first. */
    fun firstChanged() { if (active) { state = state.copy(swapped = false); applyVolumes() } }

    /** Closes the second screen (its provider stream is given back). */
    fun close() {
        if (rec != null) saveRec()
        watchJob?.cancel(); watchJob = null
        start = null
        mpv?.stop(); mpv = null; wid = 0
        url = null
        group = null; channelId = null; match = null; rec = null; recState = null; firstEnded = false
        state = state.copy(swapped = false)
        st.scope.launch { runCatching { st.mpv?.takeIf { it.running }?.set("volume", 100.0) } }
    }

    /** Esc / ✕: the second closes; the one with the sound stays (the second channel moves into the first player). */
    fun closeSecond() {
        val keep = SplitLogic.keep(state)
        val g = group
        val cid = channelId
        val r = rec
        val at = recState
        close()
        if (keep == 1 && g != null) st.playLive(g, g.variants.firstOrNull { it.id == cid })
        // a recording in the second screen moves into the first player (from where it was)
        if (keep == 1 && r != null) {
            if (r.live) st.playRecordingLive(r.id, r.title, fromStart = true)
            else r.recording?.let { st.playRecording(it, atS = if (at?.ended == true) 0.0 else at?.positionS) }
        }
    }
}
