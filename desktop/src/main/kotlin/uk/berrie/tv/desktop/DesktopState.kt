package uk.berrie.tv.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
import uk.berrie.tv.data.ChannelPage
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.Library
import uk.berrie.tv.data.NowNextPage
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioList
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.StartWatch
import uk.berrie.tv.data.Tabs
import uk.berrie.tv.data.VisMode
import uk.berrie.tv.data.Watched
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

/** The radio station playing (the full-screen player): [now] is "Artist - Title" from the server. */
data class RadioPlaying(val station: RadioStation, val now: String = "", val started: Boolean = false)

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
    /** The radio stations (null: not loaded yet) and the one playing. */
    var stations by mutableStateOf<List<RadioStation>?>(null); private set
    var radio by mutableStateOf<RadioPlaying?>(null); private set
    var message by mutableStateOf<String?>(null)
    var soon by mutableStateOf<Upcoming?>(null)
    var playing by mutableStateOf<Playing?>(null); private set
    var fullscreenToggle by mutableStateOf(0)   // keys in the video (F, double click): toggle full screen
    var fullscreenExit by mutableStateOf(0)     // Escape in the video: leave full screen
    var channelList by mutableStateOf(false)    // the channel list beside the playing picture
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
            loadCopies(a)
            loading = false          // the copies show at once; the sign-in check and the sync follow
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

    /** The lists kept on this computer, shown before the sync (guide now only when < 10 min old). */
    private suspend fun loadCopies(a: Api) {
        val ch = withContext(Dispatchers.IO) { a.cached("channels", ChannelPage.serializer())?.items?.let { it to groupChannels(it) } }
        ch?.let { (raw, g) -> channelsRaw = raw; groups = g }
        withContext(Dispatchers.IO) { a.cached("guide_now", NowNextPage.serializer()) }
            ?.takeIf { Fmt.now() - it.at < 600 }?.let { p -> nowNext = p.items.associateBy { it.channelId } }
        withContext(Dispatchers.IO) { a.cached("library", Library.serializer()) }?.let { library = it.items }
        withContext(Dispatchers.IO) { a.cached("films", FilmList.serializer()) }?.let { films = it }
        withContext(Dispatchers.IO) { a.cached("radio", RadioList.serializer()) }?.let { stations = it.items }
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
        stopRadio()
        api = null; me = null; groups = emptyList(); library = null; upcoming = null; films = null; stations = null; nowNext = emptyMap()
    }

    /**
     * Runs [block]; a 401 signs out, other errors become a message ([quiet]: not shown, for a
     * sync while a copy of the list is on the screen).
     */
    suspend fun <T> guard(quiet: Boolean = false, block: suspend (Api) -> T): T? {
        val a = api ?: return null
        return try {
            block(a)
        } catch (e: ApiException) {
            if (e.status == 401) { store.token = null; api = null; me = null; say("Signed out: ${e.message}") } else if (!quiet) say(e.message)
            null
        } catch (e: java.io.IOException) {
            null
        } catch (e: kotlinx.serialization.SerializationException) {
            if (!quiet) say("Unexpected answer from the server; is the app up to date?")
            reportError("server", e.message ?: "Unexpected answer from the server", e.toString())
            null
        }
    }

    fun refreshAll() = scope.launch {
        lastSync = System.currentTimeMillis()
        listOf(async { refreshChannels() }, async { refreshNowNext() }, async { refreshStatus() },
            async { refreshLibrary() }, async { refreshUpcoming() }, async { refreshFilms() }, async { refreshRadio() }).awaitAll()
    }

    // The lists are synced by changes (Api.getSynced): mostly "304, nothing changed". A list
    // only becomes new state when it changed, so Compose redraws only what changed.
    suspend fun refreshChannels() {
        guard(quiet = groups.isNotEmpty()) { it.channels() }?.let { if (it.items != channelsRaw) { channelsRaw = it.items; groups = groupChannels(it.items) } }
    }
    suspend fun refreshNowNext() {
        guard(quiet = nowNext.isNotEmpty()) { it.guideNow() }?.let { p -> p.items.associateBy { it.channelId }.let { if (it != nowNext) nowNext = it } }
    }
    suspend fun refreshStatus() { guard(quiet = true) { it.status() }?.let { status = it } }
    suspend fun refreshLibrary() {
        guard(quiet = library != null) { it.library() }?.let { if (it.items != library) library = it.items; probeHome() }
    }
    suspend fun refreshFilms() {
        guard(quiet = films != null) { it.films() }?.let { if (it != films) films = it; probeHome() }
    }
    suspend fun refreshUpcoming() { guard(quiet = upcoming != null) { it.upcoming(all = isManager) }?.let { if (it.items != upcoming) upcoming = it.items } }
    suspend fun refreshRadio() { guard(quiet = stations != null) { it.radio() }?.let { if (it.items != stations) stations = it.items } }

    private var lastSync = 0L

    /** The window has the focus again: sync the lists (not more than once a minute). */
    fun onFocus() {
        if (api == null || System.currentTimeMillis() - lastSync < 60_000) return
        lastSync = System.currentTimeMillis()
        scope.launch {
            listOf(async { refreshChannels() }, async { refreshNowNext() }, async { refreshStatus() }, async { refreshLibrary() },
                async { refreshFilms() }, async { refreshRadio() }).awaitAll()
        }
    }

    private fun loops() {
        scope.launch { while (isActive) { delay(15_000); if (api != null) { refreshStatus(); checkFollow() } } }
        scope.launch { while (isActive) { delay(60_000); if (api != null) refreshNowNext() } }
        scope.launch { while (isActive) { delay(300_000); if (api != null) refreshUpcoming() } }
        scope.launch {
            while (isActive) {
                delay(15 * 60_000L)
                if (api != null) { lastSync = System.currentTimeMillis(); refreshChannels(); refreshLibrary(); refreshFilms(); refreshRadio() }
            }
        }
        scope.launch { while (isActive) { delay(60_000); checkSoon() } }
        scope.launch { delay(8_000); checkUpdate(false) }
        scope.launch { while (isActive) { delay(1_000); checkStart() } }
        scope.launch { while (isActive) { delay(Favourites.TICK * 1000L); countWatch() } }
    }

    // --- group tabs and watch time ----------------------------------------------------------------

    /** Watch time per channel (for "Most watched" in the favourites). */
    val watch: Map<String, Watched> get() = settings.watch

    /** The tabs of Live TV and of the channel list over the picture. */
    fun channelTabs() = Tabs.channelTabs(groups, settings.watch, Fmt.now(), settings.hiddenGroups)

    fun chooseLiveTab(key: String) { if (key != settings.liveTab) updateSettings { it.copy(liveTab = key) } }

    /** +30 s for the channel playing while live TV plays (not paused, the picture running). */
    private fun countWatch() {
        val p = playing ?: return
        val g = p.group ?: return
        if (p.mode != "live" || p.paused || p.buffering || !liveStarted) return
        updateSettings { it.copy(watch = Favourites.addWatch(it.watch, g.key, Favourites.TICK.toDouble(), Fmt.now())) }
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

    /** Whether [f] can be played from here: a provider film always (through the server), a home film when srv01 answers. */
    fun filmPlayable(f: Film): Boolean = if (f.provider) f.vod != null && api != null else filmSources(f).isNotEmpty()

    /** A film's poster: a provider film's cover, else one from a home address that answers (null: none, the gradient card). */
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
                "start-file" -> { startArmed = true; startData() }     // what follows belongs to the file just loaded
                "playback-restart" -> pictureRuns()
                "property-change" -> if (p != null) {
                    val v = o["data"]
                    when ((o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                        "video-params" -> if (v is JsonObject) pictureRuns()
                        "demuxer-cache-duration" -> if ((Mpv.double(v) ?: 0.0) > 0) startData()
                    }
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
                        "channels" -> if (playing?.mode == "live") channelList = !channelList
                        "escape" -> fullscreenExit++
                        "close" -> stop()
                    }
                }
                "end-file" -> {
                    val reason = (o["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    // a quality that fails before its first picture: the next quality of the channel
                    if (p != null && p.mode == "live" && (reason == "error" || reason == "eof") && startFailed("error")) return@launch
                    if (p != null && reason == "eof") {
                        if (p.mode == "recording" || p.mode == "film") saveProgress(ended = true)
                        if (p.mode == "live") p.group?.let { g -> delay(2000); if (playing?.group?.key == g.key) playLive(g, g.variants.firstOrNull { it.id == p.variantId }) }   // stream ended: reconnect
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

    /** Plays channel [g] in [variant] (else the quality setting); [tried]: qualities that did not start. */
    fun playLive(g: ChannelGroup, variant: uk.berrie.tv.data.Channel? = null, tried: List<Long> = emptyList()) = scope.launch {
        stopRadio()
        saveProgress()
        val v = variant ?: g.pick(settings.quality)
        val url = v.streams.ts.ifBlank { v.streams.direct }
        if (url.isBlank()) { say("This channel has no stream"); return@launch }
        if (playing?.group != null && playing?.group?.key != g.key) lastKey = playing?.group?.key
        playing = Playing("live", "${g.number}  ${g.name}", v.quality.ifBlank { "" }, group = g, variantId = v.id)
        startWatch = StartWatch(g, v, tried + v.id)
        startArmed = false; liveStarted = false; cacheBytes = -1
        updateSettings { it.copy(lastChannel = g.key) }
        withMpv { it.load(url, headersFor(url), 0.0, live = true, bufferS = settings.bufferS) }
    }

    // --- quality: the next one when a quality does not start (StartWatch, like webOS watchStart) ---

    private var startWatch: StartWatch? = null
    /** True once mpv started the file of the current [startWatch] (events before it are the old file's). */
    private var startArmed = false
    /** The picture of the live channel runs (for the watch time). */
    private var liveStarted = false
    private var cacheBytes = -1L

    private fun currentWatch(): StartWatch? = startWatch?.takeIf { w -> playing?.let { it.mode == "live" && it.variantId == w.variant.id } == true }

    private fun pictureRuns() {
        if (!startArmed) return
        currentWatch()?.started = true
        if (playing?.mode == "live") liveStarted = true
    }

    private fun startData() { if (startArmed) currentWatch()?.data() }

    /** Every second until the picture runs: data arriving (bytes in mpv's buffer growing), or a verdict. */
    private suspend fun checkStart() {
        val w = currentWatch() ?: return
        if (w.started) { startWatch = null; return }
        if (!startArmed) return          // mpv has not started the file yet (the video area is still starting)
        mpv?.takeIf { it.running }?.let { m ->
            val st = runCatching { m.command("get_property", "demuxer-cache-state") }.getOrNull()
            val bytes = StartData.bytes(st)
            if (bytes != null && bytes != cacheBytes) { if (cacheBytes >= 0 || bytes > 0) w.data(); cacheBytes = bytes }
            if (StartData.receiving(st)) w.data()
        }
        w.verdict()?.let { startFailed(it) }
    }

    /** Plays the next quality not tried yet, with a short message; false when there is none (or the picture runs). */
    private fun startFailed(why: String): Boolean {
        val w = currentWatch() ?: return false
        if (!startArmed && why == "error") return false
        val next = w.next()
        startWatch = null
        if (next == null) return false
        reportError("player", "Quality ${w.variant.quality.ifBlank { "SD" }} of ${w.group.name} did not start ($why), trying ${next.quality.ifBlank { "SD" }}")
        say(w.message(next))
        playLive(w.group, next, w.tried)
        return true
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
        stopRadio()
        saveProgress()
        val src = orderedSources(r).firstOrNull()
        if (src == null) { say("This recording is not reachable from here (only on srv01 at home)"); return@launch }
        val url = skipUrl(src, startByte)
        val startS = if (resume && startByte == 0L) (r.resumeAt ?: 0.0) else 0.0
        playing = Playing("recording", r.title, r.channel, recording = r, recordingId = r.id, startByte = startByte,
            offset = if (startByte > 0) offset else 0.0, duration = r.durationS)
        withMpv { it.load(url, headersFor(url), startS, live = false, bufferS = settings.bufferS) }
    }

    /**
     * A film from the home server or the provider, from [startS] seconds (mpv seeks itself in
     * every container; a provider film comes through the server with Range and the token as a header).
     */
    fun playFilm(f: Film, startS: Double = 0.0) = scope.launch {
        if (!f.ready) { say("${f.title} is still being converted"); return@launch }
        val url = Films.playUrl(f, api?.let { a -> a::vodUrl }, filmSources(f))
        if (url == null) {
            say(if (f.provider) "${f.title} cannot be played: not signed in" else "${f.title} is only available at home (srv01 is not reachable from here)")
            return@launch
        }
        stopRadio()
        saveProgress()
        playing = Playing("film", f.title, f.group, film = f, duration = Films.lengthOf(f))
        withMpv { it.load(url, headersFor(url), startS, live = false, bufferS = settings.bufferS) }
    }

    fun playRecordingLive(id: Long, title: String, fromStart: Boolean = false) = scope.launch {
        stopRadio()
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

    fun shutdown() { mpv?.stop(); radioMpv?.stop() }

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

    // --- radio ----------------------------------------------------------------------------------------
    // Its own mpv, for sound only (no window): the TV's mpv stays in the video area. The station
    // plays straight from its stream URL (mp3/aac, or HLS); "now playing" comes from the server.

    private var radioMpv: Mpv? = null
    private var radioJob: Job? = null
    private var meterOn = false
    /** The band levels of the sound now (null: no real sound, the visualizer makes up its movement). */
    @Volatile var radioLevels: FloatArray? = null
        private set

    val visMode: VisMode get() = Viz.modeOf(settings.visMode)

    fun playRadio(st: RadioStation) = scope.launch {
        if (playing != null) stop()
        radio = RadioPlaying(st)
        radioLevels = null
        val m = radioMpv?.takeIf { it.running } ?: try {
            Mpv(Mpv.findBinary(), ::onRadioEvent, "radio").also { radioMpv = it; meterOn = false; it.startAudio() }
        } catch (e: Exception) {
            radioMpv = null
            say(if (Mpv.isWindows) "The player could not start (${e.message})" else "mpv is not installed: sudo apt install mpv")
            radio = null
            return@launch
        }
        try {
            m.loadRadio(st.streamUrl)
        } catch (e: Exception) {
            say("Cannot play ${st.name}")
            return@launch
        }
        radioJob?.cancel()
        radioJob = scope.launch {
            launch { while (isActive && radio?.station?.id == st.id) { loadRadioNow(st); delay(15_000) } }
            // the meter: 20 times a second; nothing for 2 s means no real sound (made-up movement)
            var lastReal = 0L
            while (isActive && radio?.station?.id == st.id) {
                val lv = if (meterOn) runCatching { Viz.levels(m.command("get_property", "af-metadata/viz")) }.getOrNull() else null
                val now = System.currentTimeMillis()
                if (Viz.audible(lv)) { lastReal = now; radioLevels = lv } else if (now - lastReal > 2000) radioLevels = null
                delay(50)
            }
        }
    }

    private suspend fun loadRadioNow(st: RadioStation) {
        val n = guard(quiet = true) { it.radioNow(st.id) } ?: return
        radio?.takeIf { it.station.id == st.id && it.now != n.title }?.let { radio = it.copy(now = n.title) }
    }

    private fun onRadioEvent(event: String, o: JsonObject) {
        scope.launch {
            val r = radio ?: return@launch
            when (event) {
                "playback-restart" -> {
                    if (!r.started) radio = r.copy(started = true)
                    if (!meterOn) radioMpv?.let { meterOn = it.meter() }
                }
                "end-file" -> {
                    val reason = (o["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (reason == "error" || reason == "eof") {
                        val why = radioMpv?.lastError?.takeIf { it.isNotBlank() }
                        say("Cannot play ${r.station.name}" + (why?.let { ": $it" } ?: ""))
                        reportError("player", "Cannot play radio ${r.station.name}", why ?: "", r.station.streamUrl.take(80))
                        radio = r.copy(started = false)
                    }
                }
            }
        }
    }

    /** Up/down, PageUp/PageDown: the next or previous station of the list. */
    fun stepRadio(step: Int) {
        val r = radio ?: return
        val list = stations ?: return
        playRadio(Radio.step(list, r.station, step))
    }

    /** Left/right: the next visualizer mode (remembered). */
    fun stepVisMode(step: Int) {
        val m = Viz.step(visMode, step)
        updateSettings { it.copy(visMode = m.name) }
    }

    fun stopRadio() {
        if (radio == null && radioMpv == null) return
        radio = null
        radioJob?.cancel(); radioJob = null
        radioLevels = null
        radioMpv?.stop(); radioMpv = null
        meterOn = false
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
                    "${u.channel} · starts ${Fmt.time(start)}. Open Berrie TV to cancel it, or to watch it while it records.")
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
        if (rel != null && newer(rel.version, version)) update = rel else if (manual) say("Berrie TV is up to date ($version)")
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

