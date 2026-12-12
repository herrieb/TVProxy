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

    val active get() = group != null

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
        if (checking || st.playing?.mode != "live") return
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
                m.load(u, st.mediaHeaders(u), 0.0, live = true, bufferS = st.settings.bufferS)
                applyVolumes()
            } catch (e: Exception) { start?.error(e.message ?: "mpv") }
        }
    }

    private fun onEvent(event: String, o: JsonObject) {
        st.scope.launch {
            when (event) {
                "playback-restart" -> start?.picture()
                "property-change" -> if ((o["name"] as? JsonPrimitive)?.content == "video-params" && o["data"] is JsonObject) start?.picture()
                "client-message" -> st.mpvMessage(Mpv.args(o))
                "end-file" -> {
                    val reason = (o["reason"] as? JsonPrimitive)?.content
                    if (reason != "error" && reason != "eof") return@launch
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
        if (!SecondStart.deviceError(why) && !why.startsWith("no picture")) { failed(T("The second screen did not start") + " ($why)"); return }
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
        watchJob?.cancel(); watchJob = null
        start = null
        mpv?.stop(); mpv = null; wid = 0
        url = null
        group = null; channelId = null; match = null
        state = state.copy(swapped = false)
        st.scope.launch { runCatching { st.mpv?.takeIf { it.running }?.set("volume", 100.0) } }
    }

    /** Esc / ✕: the second closes; the one with the sound stays (the second channel moves into the first player). */
    fun closeSecond() {
        val keep = SplitLogic.keep(state)
        val g = group
        val cid = channelId
        close()
        if (keep == 1 && g != null) st.playLive(g, g.variants.firstOrNull { it.id == cid })
    }
}
