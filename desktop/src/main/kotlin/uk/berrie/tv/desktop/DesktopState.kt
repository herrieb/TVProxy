package uk.berrie.tv.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.ApiException
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.CreateRecording
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmList
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.LoginRequest
import uk.berrie.tv.data.Me
import uk.berrie.tv.data.NowNext
import uk.berrie.tv.data.ProgressBody
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.data.groupChannels
import uk.berrie.tv.ui.common.Fmt
import java.io.File
import java.net.InetAddress
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** What the player shows (null: nothing). */
data class Playing(
    val mode: String,                 // live | recording | reclive | film
    val title: String,
    val sub: String = "",
    val group: ChannelGroup? = null,
    val variantId: Long = 0,
    val recording: Recording? = null,
    val film: Film? = null,           // mode "film": a film or archived recording on the home server
    val recordingId: Long = 0,
    val startByte: Long = 0,
    val offset: Double = 0.0,
    val pos: Double = 0.0,
    val paused: Boolean = false,
    val buffering: Boolean = false,
    val cacheS: Double = 0.0,
    val duration: Double = 0.0,
)

@Serializable
data class DesktopRelease(val version: String, val file: String, val sha256: String, val url: String, val notes: String = "")

/**
 * The desktop app's state: session, channels, guide, stream status, library
 * and upcoming; the player (mpv inside the window); notifications.
 */
class DesktopState(val store: Store, val version: String, private val notify: (String, String) -> Unit) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cacheDir = File(store.dir, "cache").apply { mkdirs() }

    var api: Api? by mutableStateOf(null); private set
    var me: Me? by mutableStateOf(null); private set
    var loading by mutableStateOf(true); private set
    var settings by mutableStateOf(store.settings); private set
    var groups by mutableStateOf<List<ChannelGroup>>(emptyList()); private set
    var nowNext by mutableStateOf<Map<Long, NowNext>>(emptyMap()); private set
    var status by mutableStateOf(StreamStatus()); private set
    var library by mutableStateOf<List<Recording>?>(null); private set
    var upcoming by mutableStateOf<List<Upcoming>?>(null); private set
    /** Films and archived recordings on the home server (null: not loaded yet). */
    var films by mutableStateOf<FilmList?>(null); private set
    var homeOk by mutableStateOf<Map<String, Boolean>>(emptyMap()); private set
    var message by mutableStateOf<String?>(null)
    var soon by mutableStateOf<Upcoming?>(null)
    var playing by mutableStateOf<Playing?>(null); private set
    var fullscreenToggle by mutableStateOf(0)   // keys in the video (F, double click): toggle full screen
    var fullscreenExit by mutableStateOf(0)     // Escape in the video: leave full screen
    var update by mutableStateOf<DesktopRelease?>(null)
    /** True while the app still has to ask whether to share error reports. */
    var askErrorReports by mutableStateOf(false)
        private set
    private var channelsRaw = emptyList<uk.berrie.tv.data.Channel>()
    private var lastKey: String? = null
    private var followId: Long? = null

    val isManager get() = me?.account?.isManager == true

    fun say(m: String) { message = m }

    fun updateSettings(f: (DesktopSettings) -> DesktopSettings) { settings = store.update(f) }

    // --- session -------------------------------------------------------------------------

    fun start() = scope.launch {
        installCrashHandler()
        val token = store.token
        val server = settings.server
        if (token != null && server.isNotBlank()) {
            val a = Api(server, token, cacheDir)
            api = a
            try {
                me = a.me()
            } catch (e: ApiException) {
                if (e.status == 401) { store.token = null; api = null }
            } catch (_: Exception) { /* offline: keep the session */ }
        }
        loading = false
        if (api != null) {
            refreshAll()
            sendPending()
            askErrorReports = settings.errorReports.isEmpty()
        }
        loops()
    }

    /** Keeps the stack trace of a crash; it is sent to the server on the next start. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                File(store.dir, "last-crash.txt").writeText(
                    "$version ${System.getProperty("os.name")} thread ${thread.name}\n" + e.stackTraceToString().take(12_000))
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** The user's answer to "Send error reports automatically?". */
    fun setErrorReports(yes: Boolean) {
        updateSettings { it.copy(errorReports = if (yes) "yes" else "no") }
        askErrorReports = false
    }

    /** Keeps an error for the server; nothing is sent without the user's consent. */
    fun reportError(kind: String, message: String, details: String = "", where: String = "") = scope.launch {
        if (settings.errorReports != "yes") return@launch
        Reports.queue(store.dir, kind, message, details, where, version)
        api?.let { runCatching { Reports.send(store.dir, it) } }
    }

    /** The pending reports (and a crash from last time) go to the server. */
    private suspend fun sendPending() {
        val a = api ?: return
        if (settings.errorReports != "yes") return
        val crash = File(store.dir, "last-crash.txt")
        if (crash.exists()) {
            val lines = crash.readText().lines()
            val head = lines.firstOrNull { it.isNotBlank() } ?: ""
            val message = lines.drop(1).firstOrNull { it.isNotBlank() } ?: "crash"
            Reports.queue(store.dir, "crash", message, lines.drop(1).joinToString("\n"), head, version)
            crash.delete()
        }
        runCatching { Reports.send(store.dir, a) }
    }

    suspend fun login(server: String, email: String, password: String, viewerId: Long?): ApiException? {
        val base = try { Api.normalise(server) } catch (e: Exception) { return ApiException(0, "BAD_URL", "That is not a valid server address") }
        val a = Api(base, null, cacheDir)
        return try {
            val host = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("Computer")
            val r = a.login(LoginRequest(email.trim(), password, "$host (${if (Mpv.isWindows) "Windows" else "Ubuntu"})", "desktop", version, viewerId))
            a.token = r.token
            a.clearCache()
            store.token = r.token
            updateSettings { it.copy(server = base, email = email.trim()) }
            api = a
            // The sign-in window goes away as soon as the session changes, and
            // that cancels this coroutine: the work after it must not be cut
            // short, or the app shows no channels and no guide.
            withContext(NonCancellable) {
                me = a.me()
                refreshAll()
                sendPending()
                askErrorReports = settings.errorReports.isEmpty()
            }
            null
        } catch (e: ApiException) {
            e
        } catch (e: Exception) {
            ApiException(0, "NETWORK", "Cannot reach $base (${e.javaClass.simpleName})")
        }
    }

    fun logout() = scope.launch {
        stop()
        runCatching { api?.logout() }
        store.token = null
        api?.clearCache()
        api = null; me = null; groups = emptyList(); library = null; upcoming = null; films = null
    }

    /** Runs [block]; a 401 signs out, other errors become a message. */
    suspend fun <T> guard(block: suspend (Api) -> T): T? {
        val a = api ?: return null
        return try {
            block(a)
        } catch (e: ApiException) {
            if (e.status == 401) { store.token = null; api = null; me = null; say("Signed out: ${e.message}") } else say(e.message)
            null
        } catch (e: java.io.IOException) {
            null
        } catch (e: kotlinx.serialization.SerializationException) {
            say("Unexpected answer from the server; is the app up to date?")
            reportError("server", e.message ?: "Unexpected answer from the server", e.toString())
            null
        }
    }

    fun refreshAll() = scope.launch {
        listOf(async { refreshChannels() }, async { refreshNowNext() }, async { refreshStatus() },
            async { refreshLibrary() }, async { refreshUpcoming() }, async { refreshFilms() }).awaitAll()
    }

    suspend fun refreshChannels() {
        guard { it.channels() }?.let { channelsRaw = it.items; groups = groupChannels(it.items) }
    }
    suspend fun refreshNowNext() { guard { it.guideNow() }?.let { p -> nowNext = p.items.associateBy { it.channelId } } }
    suspend fun refreshStatus() { guard { it.status() }?.let { status = it } }
    suspend fun refreshLibrary() {
        guard { it.library() }?.let { library = it.items; probeHome() }
    }
    suspend fun refreshFilms() {
        guard { it.films() }?.let { films = it; probeHome() }
    }
    suspend fun refreshUpcoming() { guard { it.upcoming(all = isManager) }?.let { upcoming = it.items } }

    private fun loops() {
        scope.launch { while (isActive) { delay(15_000); if (api != null) { refreshStatus(); checkFollow() } } }
        scope.launch { while (isActive) { delay(300_000); if (api != null) { refreshNowNext(); refreshUpcoming() } } }
        scope.launch { while (isActive) { delay(60_000); checkSoon() } }
        scope.launch { delay(8_000); checkUpdate(false) }
    }

    fun nowFor(g: ChannelGroup): NowNext? = g.variants.firstNotNullOfOrNull { nowNext[it.id] }
    fun groupOf(channelId: Long): ChannelGroup? = groups.firstOrNull { it.contains(channelId) }
    fun visibleGroups() = groups.filter { it.group !in settings.hiddenGroups }

    fun toggleFavorite(g: ChannelGroup) = scope.launch {
        val current = channelsRaw.filter { it.favorite }.map { it.id }.toMutableSet()
        if (g.favorite) current.removeAll(g.ids.toSet()) else current.add(g.pick().id)
        guard { it.setFavorites(current.toList()) }?.let { fav ->
            val ids = fav.channelIds.toSet()
            channelsRaw = channelsRaw.map { it.copy(favorite = it.id in ids) }
            groups = groupChannels(channelsRaw)
        }
    }

    // --- home (srv01) -------------------------------------------------------------------------

    private fun origin(url: String) = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    private suspend fun probeHome() {
        val sources = (library ?: emptyList()).flatMap { it.sources } + (films?.items ?: emptyList()).flatMap { it.sources }
        val origins = sources.filter { it.where == "home" }.mapNotNull { origin(it.url) }.distinct()
        if (origins.isEmpty()) return
        val quick = Api.defaultHttp.newBuilder().connectTimeout(1500, TimeUnit.MILLISECONDS).readTimeout(1500, TimeUnit.MILLISECONDS).build()
        homeOk = withContext(Dispatchers.IO) {
            origins.associateWith { o -> runCatching { quick.newCall(Request.Builder().url("$o/health").build()).execute().use { it.isSuccessful } }.getOrDefault(false) }
        }
    }

    fun orderedSources(r: Recording): List<Source> {
        val mode = settings.homeMode
        val home = r.sources.filter { it.where == "home" && (mode == "home" || homeOk[origin(it.url)] == true) }
        val server = r.sources.filter { it.where == "server" }
        return if (mode == "server") server.ifEmpty { home } else home + server
    }

    /** A film's sources: only home (srv01), and only when it answers (or the setting says "srv01"). */
    fun filmSources(f: Film): List<Source> =
        f.sources.filter { it.where == "home" && (settings.homeMode == "home" || homeOk[origin(it.url)] == true) }

    /** A film's poster from a home address that answers (null: none, the gradient card). */
    fun posterOf(f: Film): String? = Films.posterUrl(f, homeOk, settings.homeMode == "home")

    // --- actions -------------------------------------------------------------------------------------

    fun record(p: uk.berrie.tv.data.Programme) = scope.launch {
        guard { it.record(CreateRecording(programId = p.id, timeZone = ZoneId.systemDefault().id)) }?.let {
            say(listOf("Scheduled: ${p.title}", it.note).filter { s -> s.isNotBlank() }.joinToString(" · ")); refreshUpcoming()
        }
    }

    fun recordNow(g: ChannelGroup) = scope.launch {
        val now = System.currentTimeMillis() / 1000.0
        val prog = nowFor(g)?.now
        val end = (prog?.end ?: (now + 7200)) + 300
        guard { it.record(CreateRecording(channelId = g.pick(settings.quality).id, start = now, end = end, title = prog?.title ?: g.name, timeZone = ZoneId.systemDefault().id)) }
            ?.let { say("Recording ${g.name} until ${Fmt.time(end)}"); refreshUpcoming() }
    }

    fun cancel(u: Upcoming) = scope.launch {
        val ok = guard { a -> if (u.id != null) a.cancel(u.id) else u.rule?.let { a.skip(it.id, it.key) }; true }
        if (ok == true) { say("“${u.title}” will not be recorded"); refreshUpcoming(); refreshStatus() }
    }

    fun skip(u: Upcoming, undo: Boolean) = scope.launch {
        val rule = u.rule ?: return@launch
        guard { it.skip(rule.id, rule.key, undo) }?.let { say(if (undo) "Will be planned again: ${u.title}" else "Skipped: ${u.title}"); refreshUpcoming() }
    }

    fun delete(r: Recording) = scope.launch {
        guard { it.deleteRecording(r.id); true }?.let { say("Deleted: ${r.title}"); refreshLibrary() }
    }

    fun setWatched(r: Recording, watched: Boolean) = scope.launch {
        guard { it.saveProgress(r.id, ProgressBody(if (watched) r.durationS else 0.0, 0, r.durationS, watched)) }
        refreshLibrary()
    }

    // --- player ---------------------------------------------------------------------------------------

    var mpv: Mpv? = null
        private set
    var mpvWindow: Long = 0
    var mpvError by mutableStateOf<String?>(null); private set

    /** Called by the video area once its native window exists. */
    fun attachVideo(wid: Long) {
        if (mpvWindow == wid && mpv?.running == true) return
        mpvWindow = wid
        scope.launch {
            val m = mpv ?: Mpv(Mpv.findBinary(), ::onMpvEvent).also { mpv = it }
            try {
                m.start(wid, File(cacheDir, "player").apply { mkdirs() }, writeInputConf(store.dir))
                mpvError = null
                pending?.let { p -> pending = null; p() }
            } catch (e: Exception) {
                mpvError = if (Mpv.isWindows) "The player could not start (${e.message})" else "mpv is not installed: sudo apt install mpv"
            }
        }
    }

    private var pending: (suspend () -> Unit)? = null

    /** Runs [block] now if mpv is ready, else once the video area has started it. */
    private suspend fun withMpv(block: suspend (Mpv) -> Unit) {
        val m = mpv
        if (m != null && m.running) block(m) else pending = { mpv?.let { block(it) } }
    }

    private fun onMpvEvent(event: String, o: JsonObject) {
        scope.launch {
            val p = playing
            when (event) {
                "property-change" -> if (p != null) {
                    val v = o["data"]
                    playing = when ((o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                        "time-pos" -> p.copy(pos = Mpv.double(v) ?: p.pos)
                        "pause" -> p.copy(paused = Mpv.bool(v) ?: false)
                        "paused-for-cache" -> p.copy(buffering = Mpv.bool(v) ?: false)
                        "demuxer-cache-duration" -> p.copy(cacheS = Mpv.double(v) ?: 0.0)
                        "duration" -> p.copy(duration = Mpv.double(v) ?: p.duration)
                        else -> p
                    }
                }
                "client-message" -> {
                    val args = Mpv.args(o)
                    if (args.firstOrNull() == "tvproxy") when (args.getOrNull(1)) {
                        "next" -> zap(1)
                        "prev" -> zap(-1)
                        "last" -> lastChannel()
                        "fullscreen" -> fullscreenToggle++
                        "escape" -> fullscreenExit++
                        "close" -> stop()
                    }
                }
                "end-file" -> {
                    val reason = (o["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (p != null && reason == "eof") {
                        if (p.mode == "recording" || p.mode == "film") saveProgress(ended = true)
                        if (p.mode == "live") p.group?.let { g -> delay(2000); if (playing?.group?.key == g.key) playLive(g) }   // stream ended: reconnect
                    }
                    if (p != null && reason == "error") {
                        val why = mpv?.lastError?.takeIf { it.isNotBlank() }
                        say("Cannot play ${p.title}" + (why?.let { ": $it" } ?: ""))
                        reportError("player", "Cannot play ${p.title}" + (why?.let { ": $it" } ?: ""), why ?: "", p.title)
                    }
                }
                "mpv-exit" -> { mpv = null; mpvWindow = 0 }
            }
        }
    }

    private fun headersFor(url: String): List<String> = api?.takeIf { it.ownsUrl(url) }?.token?.let { listOf("Authorization: Bearer $it") } ?: emptyList()

    fun playLive(g: ChannelGroup, variant: uk.berrie.tv.data.Channel? = null) = scope.launch {
        saveProgress()
        val v = variant ?: g.pick(settings.quality)
        val url = v.streams.ts.ifBlank { v.streams.direct }
        if (playing?.group != null && playing?.group?.key != g.key) lastKey = playing?.group?.key
        playing = Playing("live", "${g.number}  ${g.name}", v.quality.ifBlank { "" }, group = g, variantId = v.id)
        updateSettings { it.copy(lastChannel = g.key) }
        withMpv { it.load(url, headersFor(url), 0.0, live = true, bufferS = settings.bufferS) }
    }

    fun zap(step: Int) {
        val p = playing ?: return
        if (p.mode != "live") return
        val list = visibleGroups().ifEmpty { groups }
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.key == p.group?.key }.coerceAtLeast(0)
        playLive(list[(i + step + list.size) % list.size])
    }

    fun lastChannel() { lastKey?.let { k -> groups.firstOrNull { it.key == k }?.let { playLive(it) } } }

    fun playRecording(r: Recording, startByte: Long = 0, offset: Double = 0.0, resume: Boolean = false) = scope.launch {
        saveProgress()
        val src = orderedSources(r).firstOrNull()
        if (src == null) { say("This recording is not reachable from here (only on srv01 at home)"); return@launch }
        val url = skipUrl(src, startByte)
        val startS = if (resume && startByte == 0L) (r.resumeAt ?: 0.0) else 0.0
        playing = Playing("recording", r.title, r.channel, recording = r, recordingId = r.id, startByte = startByte,
            offset = if (startByte > 0) offset else 0.0, duration = r.durationS)
        withMpv { it.load(url, headersFor(url), startS, live = false, bufferS = settings.bufferS) }
    }

    /** A film from the home server, from [startS] seconds (mpv seeks itself in every container). */
    fun playFilm(f: Film, startS: Double = 0.0) = scope.launch {
        if (!f.ready) { say("${f.title} is still being converted"); return@launch }
        val src = filmSources(f).firstOrNull()
        if (src == null) { say("${f.title} is only available at home (srv01 is not reachable from here)"); return@launch }
        saveProgress()
        playing = Playing("film", f.title, f.group, film = f, duration = f.durationS)
        withMpv { it.load(src.url, headersFor(src.url), startS, live = false, bufferS = settings.bufferS) }
    }

    fun playRecordingLive(id: Long, title: String, fromStart: Boolean = false) = scope.launch {
        val a = api ?: return@launch
        val url = a.liveUrl(id, fromStart)
        playing = Playing("reclive", "$title · recording", "A few seconds behind live", recordingId = id)
        withMpv { it.load(url, headersFor(url), 0.0, live = !fromStart, bufferS = settings.bufferS) }
    }

    fun follow(id: Long) { followId = id }

    private suspend fun checkFollow() {
        val id = followId ?: return
        if (playing?.mode != "live") return
        val rec = status.recording
        if (status.state == "recording" && rec != null && rec.id == id) {
            followId = null
            playRecordingLive(id, rec.title)
        }
    }

    fun pause() = scope.launch { runCatching { mpv?.command("cycle", "pause") } }
    fun audioTrack() = scope.launch { runCatching { mpv?.command("cycle", "aid") } }
    fun seek(seconds: Int) = scope.launch { runCatching { mpv?.command("seek", seconds, "relative") } }

    fun stop() {
        val p = playing      // the coroutine runs after playing is cleared below
        scope.launch { saveProgress(current = p) }
        mpv?.stopPlayback()
        playing = null
    }

    fun shutdown() { mpv?.stop() }

    suspend fun saveProgress(ended: Boolean = false, current: Playing? = playing) {
        val p = current ?: return
        if (p.mode == "film") return saveFilmProgress(p, ended)
        if (p.mode != "recording") return
        val pos = p.offset + p.pos
        val dur = p.recording?.durationS?.takeIf { it > 0 } ?: p.duration
        val watched = ended || (dur > 0 && pos >= dur * 0.95)
        if (pos < 5 && !watched) return
        guard { it.saveProgress(p.recordingId, ProgressBody(pos, p.startByte, dur, watched)) }
    }

    private suspend fun saveFilmProgress(p: Playing, ended: Boolean) {
        val f = p.film ?: return
        val dur = f.durationS.takeIf { it > 0 } ?: p.duration
        val pos = p.pos
        val watched = ended || (dur > 0 && pos >= dur * 0.95)
        if (pos < 5 && !watched) return
        // remembered here too, so "Resume" is offered straight away (the list is not loaded again)
        films = films?.let { fl -> fl.copy(items = Films.withProgress(fl.items, f.id, FilmProgress(pos, dur, if (watched) 1 else 0, System.currentTimeMillis() / 1000.0))) }
        guard { it.putFilmProgress(f.id, pos, dur, watched) }
    }

    init {
        scope.launch { while (isActive) { delay(15_000); if ((playing?.mode == "recording" || playing?.mode == "film") && playing?.paused == false) saveProgress() } }
    }

    // --- "recording in 5 minutes" ------------------------------------------------------------------------

    private suspend fun checkSoon() {
        if (api == null || !settings.notifySoon) return
        val items = guard { it.upcoming(all = isManager) }?.items ?: return
        upcoming = items
        val now = System.currentTimeMillis() / 1000.0
        val seen = settings.notified.toMutableSet()
        for (u in items) {
            val start = u.start ?: continue
            if (u.state !in setOf("scheduled", "planned")) continue
            val left = start - now
            val key = "${u.id ?: 0}|${u.title}|${start.toLong()}"
            if (left in 0.0..330.0 && key !in seen) {
                seen += key
                notify("Recording in ${(left / 60).toInt().coerceAtLeast(1)} min: ${u.title}",
                    "${u.channel} · starts ${Fmt.time(start)}. Open TVProxy to cancel it, or to watch it while it records.")
                soon = u
            }
        }
        updateSettings { it.copy(notified = seen.toList().takeLast(100)) }
    }

    // --- updates -------------------------------------------------------------------------------------------

    suspend fun checkUpdate(manual: Boolean) {
        val a = api ?: return
        val platform = if (Mpv.isWindows) "windows" else "linux"
        val rel = runCatching { a.call(a.request("/desktop/latest?platform=$platform").get().build(), DesktopRelease.serializer()) }.getOrNull()
        if (rel != null && newer(rel.version, version)) update = rel else if (manual) say("TVProxy is up to date ($version)")
    }

    companion object {
        fun newer(a: String, b: String): Boolean {
            val pa = a.split('.').map { it.toIntOrNull() ?: 0 }; val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val x = pa.getOrElse(i) { 0 }; val y = pb.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        /** URL of a source starting at a jump point: server `?skip=N`, home `/skip/N/`. */
        fun skipUrl(src: Source, byte: Long): String {
            if (byte <= 0) return src.url
            return if (src.where == "home") src.url.replaceFirst("/files/", "/skip/$byte/")
            else src.url + (if ('?' in src.url) "&" else "?") + "skip=$byte"
        }
    }
}

