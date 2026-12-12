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
import uk.berrie.tv.data.Themes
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
import uk.berrie.tv.data.AdultInfo
import uk.berrie.tv.data.AdultItem
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Series
import uk.berrie.tv.data.SeriesEpisode
import uk.berrie.tv.data.SeriesList
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.FamilyAsk
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.Profile
import uk.berrie.tv.data.T
import uk.berrie.tv.data.Timeshift
import uk.berrie.tv.data.Assistant
import uk.berrie.tv.data.TodayFor
import uk.berrie.tv.data.RadioShift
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
    val showId: String? = null,       // mode "film": the show of the episode playing (the next one follows at its end)
)

/** The next episode, starting when [left] reaches 0 (Esc / Cancel stops it). */
data class NextUp(val show: SeriesShow, val episode: SeriesEpisode, val left: Int)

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
    val cacheDir = File(store.dir, "cache").apply { mkdirs() }

    var api: Api? by mutableStateOf(null); private set
    var me: Me? by mutableStateOf(null); private set
    var loading by mutableStateOf(true); private set
    /** The family profile watching on this computer (null: the main profile, the account itself). */
    var profile by mutableStateOf(store.settings.profile?.takeIf { !it.main }); private set
    /** The id of the profile watching (0: the main one): the X-Profile header, its own settings and list copies. */
    val profileId: Long get() = profile?.id ?: 0L
    /** The settings as the profile watching sees them (its own personal values, see [Personal]). */
    var settings by mutableStateOf(Personal.view(store.settings, profileId)); private set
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
    /** The series (Films → Series; null: not loaded yet, empty when the server has none). */
    var series by mutableStateOf<SeriesList?>(null); private set
    /** The Today page and Continue watching (null: not loaded yet). */
    var today by mutableStateOf<Today?>(null); private set
    var continueItems by mutableStateOf<List<ContinueItem>?>(null); private set
    private var todayAt = 0L
    /** The Adult section: in the navigation only when available; unlocked with the PIN for this app session. */
    var adult by mutableStateOf(AdultInfo()); private set
    /** Settings -> "Show Adult section": in memory only, so hidden again whenever the app starts. */
    var adultShown by mutableStateOf(false); private set

    /** Shows or hides the Adult section. Hiding also locks it again (the key is forgotten). */
    fun showAdult(on: Boolean) {
        adultShown = on
        if (!on) {
            api?.adultKey = null
            adult = adult.copy(unlocked = false, categories = emptyList())
        }
    }
    /** The next episode counting down after an episode ended. */
    var nextUp by mutableStateOf<NextUp?>(null); private set
    /** "Did you like it?" after a film or recording watched to the end (a bar under the picture). */
    var rateAsk by mutableStateOf<uk.berrie.tv.data.RateAsk?>(null); private set
    var message by mutableStateOf<String?>(null)
    var soon by mutableStateOf<Upcoming?>(null)
    var playing by mutableStateOf<Playing?>(null); private set
    var fullscreenToggle by mutableStateOf(0)   // keys in the video (F, double click): toggle full screen
    var fullscreenExit by mutableStateOf(0)     // Escape in the video: leave full screen
    var channelList by mutableStateOf(false)    // the channel list beside the playing picture
    var update by mutableStateOf<DesktopRelease?>(null)
    /** A newer version is on the server: the banner with "Update" (until it is closed). */
    var updateBanner by mutableStateOf<DesktopRelease?>(null)
    /** "Berrie server is not reachable since HH:MM" (ServerWatchDesktop.kt): the start of the outage, for the banner. */
    var serverDownSince by mutableStateOf<Double?>(null); private set
    private val serverWatch = DesktopServerWatch { title, body -> notify(title, body) }
    /** Berrie picks of the profile watching (GET /taste), kept while the app runs. */
    val picks = uk.berrie.tv.data.PicksModel(scope, { api }, { lang }, { say(it) })
    /** Sport (app/sport.py): the day, a table, a match page, kept while the app runs. */
    val sport = uk.berrie.tv.data.SportModel(scope, { api }, { lang }, { say(it) })
    /** The live info panel beside the picture (data/LiveMatch.kt; key I) and the split screen (SplitDesktop.kt). */
    val liveInfo = uk.berrie.tv.data.LiveInfo(scope, { api }, { lang })
    val split = DesktopSplit(this)
    /** The match of the match page's Watch, for the next live channel that starts. */
    private var pendingMatch: String? = null

    /** The match page's Watch: the channel, with the match known to the info panel. */
    fun playMatch(m: uk.berrie.tv.data.SportMatch) {
        val id = m.channelIds.firstOrNull { groupOf(it) != null } ?: run { say(T("This channel is not in your channel list")); return }
        val g = groupOf(id) ?: return
        pendingMatch = m.id
        playLive(g, g.variants.firstOrNull { it.id == id })
    }

    /** I / the button: the info panel of the match on the channel playing. */
    fun togglePanel() {
        if (liveInfo.state.value.open) liveInfo.close() else if (liveInfo.current.value != null) liveInfo.open()
        else say(T("No match on this channel"))
    }
    /** Followed teams and goal alerts (docs/API_DEC12.md A, B): the goal banner while the app runs. */
    val follow = uk.berrie.tv.data.SportFollow(scope, { api }, { settings.showScores }, { say(it) })
    /** Berrie's pick of the week after "Not for me", and the year in review. */
    val review = uk.berrie.tv.data.ReviewModel(scope, { api }, { lang }, { say(it) })
    /** Sport: Show scores / Hide scores (per profile, hidden by default). */
    fun toggleScores() = updateSettings { it.copy(showScores = !it.showScores) }

    /** Rate after watching (app/ratings.py): what this profile answered already. */
    val ratings = uk.berrie.tv.data.RatingsModel(scope, { api }, { say(it) })
    /** True while the app still has to ask whether to share error reports. */
    var askErrorReports by mutableStateOf(false)
        private set
    private var channelsRaw = emptyList<uk.berrie.tv.data.Channel>()
    private var lastKey: String? = null
    private var followId: Long? = null

    val isManager get() = me?.account?.isManager == true

    fun say(m: String) { message = m }

    fun updateSettings(f: (DesktopSettings) -> DesktopSettings) {
        val id = profileId
        settings = Personal.view(store.update { stored -> Personal.merge(stored, id, f(Personal.view(stored, id))) }, id)
    }

    // --- session -------------------------------------------------------------------------

    fun start() = scope.launch {
        installCrashHandler()
        val token = store.token
        val server = settings.server
        if (token != null && server.isNotBlank()) {
            val a = Api(server, token, cacheDir)
            a.profileId = profileId           // the profile chosen on this computer: its own lists from the start
            api = a
            updateLang()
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
            scope.launch { loadProfiles(atStart = true) }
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
        withContext(Dispatchers.IO) { a.cached("series", SeriesList.serializer()) }?.let { series = it }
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
        val base = try { Api.normalise(server) } catch (e: Exception) { return ApiException(0, "BAD_URL", T("That is not a valid server address")) }
        val a = Api(base, null, cacheDir)
        return try {
            val host = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("Computer")
            val r = a.login(LoginRequest(email.trim(), password, "$host (${if (Mpv.isWindows) "Windows" else "Ubuntu"})", "desktop", version, viewerId))
            a.token = r.token
            a.clearCache()
            store.token = r.token
            // a new sign-in starts as the main profile ("Who's watching?" follows when there are more)
            useProfile(a, null)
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
                scope.launch { hello(); refreshReminders() }
                scope.launch { loadProfiles(atStart = true) }
            }
            null
        } catch (e: ApiException) {
            e
        } catch (e: Exception) {
            ApiException(0, "NETWORK", T("Cannot reach %s (%s)", base, e.javaClass.simpleName))
        }
    }

    fun logout() = scope.launch {
        stop()
        runCatching { api?.logout() }
        store.token = null
        api?.clearCache()
        stopRadio()
        api = null; me = null; groups = emptyList(); library = null; upcoming = null; films = null; stations = null; nowNext = emptyMap()
        series = null; today = null; continueItems = null; adult = AdultInfo(); todayAt = 0
        reminders = emptyList(); remindersAvailable = false; castAvailable = false
        usageJob?.cancel(); usageJob = null
        profiles = null; timeLeft = null; timeUp = false; familyAsk = null
        picks.clear(); ratings.clear(); sport.clear(); follow.clear(); review.clear()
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
            if (e.status == 401) { store.token = null; api = null; me = null; say(T("Signed out: ") + e.message) } else if (!quiet) say(T(e.message))
            null
        } catch (e: java.io.IOException) {
            null
        } catch (e: kotlinx.serialization.SerializationException) {
            if (!quiet) say(T("Unexpected answer from the server; is the app up to date?"))
            reportError("server", e.message ?: "Unexpected answer from the server", e.toString())
            null
        }
    }

    fun refreshAll() = scope.launch {
        lastSync = System.currentTimeMillis()
        ratings.load()
        listOf(async { refreshChannels() }, async { refreshNowNext() }, async { refreshStatus() },
            async { refreshLibrary() }, async { refreshUpcoming() }, async { refreshFilms() }, async { refreshRadio() },
            async { refreshSeries() }, async { refreshAdult() }).awaitAll()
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

    /** The series: a server without /series (yet) gives an empty list, quietly. */
    suspend fun refreshSeries() {
        val s = guard(quiet = true) { it.series() }
        if (s != null) { if (s != series) series = s } else if (series == null) series = SeriesList()
    }

    /** Today (and Continue watching with [withContinue]); the page asks when it opens and every [TODAY_EVERY_MS]. */
    suspend fun refreshToday(withContinue: Boolean = true) {
        todayAt = System.currentTimeMillis()
        listOfNotNull(
            scope.async {
                if (today == null) {                            // the copy of today on the device
                    guard(quiet = true) { it.todayCached() }?.let { c -> today = c }
                }
                val t = guard(quiet = today != null) { it.today() }
                if (t != null) { if (t != today) today = t; noticeNewEpisodes(t); guard(quiet = true) { it.saveToday(t) } }
                else if (today == null) today = Today()
            },
            if (withContinue) scope.async { refreshContinue() } else null,
        ).awaitAll()
    }

    /** Continue watching only (each time Today opens). */
    suspend fun refreshContinue() {
        val c = guard(quiet = true) { it.continueWatching() }
        if (c != null) { if (c.items != continueItems) continueItems = c.items } else if (continueItems == null) continueItems = emptyList()
    }

    /** The competitions this person wants to see (the matches of Today): keep them and reload Today. */
    suspend fun setLeagues(ids: List<String>) {
        if (ids.isEmpty()) return
        guard { it.putLeagues(ids) }?.let { r -> today = (today ?: Today()).copy(leagues = r) }
        refreshToday(withContinue = false)
    }

    /** Due for the 5-minute refresh of Today. */
    fun todayDue() = System.currentTimeMillis() - todayAt >= TODAY_EVERY_MS - 1000

    suspend fun refreshAdult() { guard(quiet = true) { it.adult() }?.let { if (it != adult) adult = it } }

    /** Unlocks the Adult section with [pin]; null when it worked, else the message. */
    suspend fun unlockAdult(pin: String): String? {
        val a = api ?: return T("Not signed in")
        return try { a.adultUnlock(pin); refreshAdult(); null }
        catch (e: ApiException) { e.message } catch (e: Exception) { T("Cannot reach the server") }
    }

    /** Changes the Adult PIN; null when it worked, else the message. */
    suspend fun changeAdultPin(old: String, new: String): String? {
        val a = api ?: return T("Not signed in")
        return try { a.adultChangePin(old, new); null }
        catch (e: ApiException) { e.message } catch (e: Exception) { T("Cannot reach the server") }
    }

    /** The season chosen on a show's page (remembered per show). */
    fun rememberSeason(showId: String, season: Int) {
        if (settings.seriesSeasons[showId] != season) updateSettings { it.copy(seriesSeasons = it.seriesSeasons + (showId to season)) }
    }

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
        follow.start()          // goals every 30 s while the goal alerts are on
        scope.launch { while (isActive) { delay(60_000); if (api != null) refreshNowNext() } }
        scope.launch { while (isActive) { delay(300_000); if (api != null) refreshUpcoming() } }
        scope.launch {
            while (isActive) {
                delay(15 * 60_000L)
                if (api != null) { lastSync = System.currentTimeMillis(); refreshChannels(); refreshLibrary(); refreshFilms(); refreshRadio(); refreshSeries(); refreshAdult() }
            }
        }
        scope.launch { while (isActive) { delay(60_000); checkSoon() } }
        // a newer version: at the start (the dialog) and every 6 hours (the banner and, once per version, a notification)
        scope.launch {
            delay(8_000)
            var first = true
            while (isActive) { checkUpdate(false, atStart = first); first = false; delay(UPDATE_EVERY_MS) }
        }
        scope.launch { while (isActive) { delay(1_000); checkStart() } }
        // the server itself: two failed checks in a row (this computer online) = a banner and one notification
        scope.launch {
            delay(30_000)
            while (isActive) {
                api?.baseUrl?.let { url ->
                    val p = withContext(Dispatchers.IO) { serverWatch.probe(url) }
                    serverWatch.apply(p)
                    serverDownSince = serverWatch.downSince
                }
                delay(DesktopServerWatch.EVERY_MS)
            }
        }
        scope.launch { while (isActive) { delay(Favourites.TICK * 1000L); countWatch() } }
        moreLoops()
    }

    // --- family profiles (app/family.py; webOS loadProfiles … blockedByTime; Android AppState) -----------------

    /** GET /profiles: the main profile (id 0) first, then the others; null until loaded (or a server without profiles). */
    var profiles by mutableStateOf<uk.berrie.tv.data.ProfileList?>(null); private set
    /** The language of the UI (en | nl | tr): the profile's; the screens redraw when it changes. */
    var lang by mutableStateOf(I18n.lang); private set
    /** A kids profile with a daily limit: seconds of TV left today (null: no limit, or not known yet). */
    var timeLeft by mutableStateOf<Long?>(null); private set
    /** True while "Time's up for today" shows (the player and the radio stopped). */
    var timeUp by mutableStateOf(false); private set
    /** The family dialog to show ("Who's watching?", edit a profile, the parent PIN). */
    var familyAsk by mutableStateOf<FamilyAsk?>(null)
    private var usageJob: Job? = null
    private var timeWarned = false

    /** The profile watching, never null: the chosen one or the main profile. */
    fun currentProfile(): Profile = Family.current(profile, profiles, me?.account?.name?.ifBlank { me?.account?.email?.substringBefore('@') } ?: "")
    val isKid: Boolean get() = profile?.kid == true
    fun ask(a: FamilyAsk?) { familyAsk = a }

    /** Uses profile [p] (null: the main one) for the requests and the settings on this computer. */
    private fun useProfile(a: Api?, p: Profile?) {
        val chosen = p?.takeIf { !it.main }
        a?.profileId = chosen?.id ?: 0L
        profile = chosen
        store.update { it.copy(profile = chosen) }
        settings = Personal.view(store.settings, profileId)
    }

    /** The TV theme of the profile watching (data/Themes.kt), synced with the server (GET/PUT /theme). */
    var theme by mutableStateOf(Themes.parse(settings.tvTheme)); private set

    private fun showTheme(id: String) {
        val t = Themes.parse(id)
        theme = t
        if (settings.tvTheme != t) updateSettings { it.copy(tvTheme = t) }
    }

    /** The profile's theme: at once from this computer and the profile list, then as the server says (another device may have changed it). */
    private suspend fun updateTheme() {
        showTheme(Themes.current(null, currentProfile().theme, settings.tvTheme))
        val asked = profileId
        val server = guard(quiet = true) { it.theme() } ?: return
        if (profileId == asked) showTheme(Themes.of(server))
    }

    /** Settings → Theme: shows it at once and keeps it for this profile on the server; back to the old one when that fails. */
    fun chooseTheme(id: String) = scope.launch {
        val was = theme
        showTheme(id)
        val a = api ?: return@launch
        runCatching { a.setTheme(Themes.parse(id)) }.onSuccess { r ->
            val saved = Themes.of(r)
            showTheme(saved)
            val pid = currentProfile().id
            profiles = profiles?.let { l -> l.copy(items = l.items.map { if (it.id == pid) it.copy(theme = saved) else it }) }
            say(T("Theme: ") + Themes.name(saved))
        }.onFailure { showTheme(was); say(T("The theme could not be saved")) }
    }

    /** The profile's language; kept here too, so the app starts in it before the server answers. */
    private fun updateLang() {
        val stored = settings.lang
        val l = Family.lang(profile, profiles, stored)
        I18n.lang = l
        lang = l
        if (profiles != null && l != stored) updateSettings { it.copy(lang = l) }
    }

    /** GET /profiles; [atStart]: ask "Who's watching?" when there are more profiles (not on a kids profile). */
    suspend fun loadProfiles(atStart: Boolean = false) {
        val list = guard(quiet = true) { it.profiles() } ?: return
        profiles = list
        val chosen = profile
        if (chosen != null) {
            val fresh = Family.refreshed(chosen, list)
            if (fresh == null) { applyProfile(null).join(); return }      // deleted elsewhere: the main profile
            if (fresh != chosen) { profile = fresh; store.update { it.copy(profile = fresh) } }
        }
        updateLang()
        updateTheme()
        startUsage()
        if (atStart && Family.askAtStart(profile, list)) familyAsk = FamilyAsk.Who
    }

    /** Another profile on this computer ([p] null or id 0: the main one): its own lists and settings, the server answers for it. */
    fun applyProfile(p: Profile?) = scope.launch {
        val a = api ?: return@launch
        saveProgress()           // still as the profile that watched it
        stop(save = false)
        stopRadio()
        useProfile(a, p)
        if (familyAsk == FamilyAsk.Who) familyAsk = null
        askProfile = null; askLog = emptyList(); askChosen = false
        picks.clear(); ratings.clear(); sport.clear(); follow.clear(); review.clear()
        timeLeft = null; timeUp = false; timeWarned = false
        showAdult(false)
        library = null; upcoming = null; films = null; stations = null; series = null; today = null; continueItems = null; todayAt = 0
        channelsRaw = emptyList(); groups = emptyList(); nowNext = emptyMap()
        updateLang()
        theme = Themes.parse(settings.tvTheme)       // this profile's, as this computer knows it; the server's follows
        launch { updateTheme() }
        runCatching { loadCopies(a) }
        say(Family.Text.watchingAs(currentProfile().name))
        refreshAll().join()
        refreshToday()
        startUsage()
    }

    private suspend fun <T> attempt(block: suspend (Api) -> T): Result<T> {
        val a = api ?: return Result.failure(ApiException(0, "OFFLINE", T("Not signed in")))
        return try { Result.success(block(a)) }
        catch (e: ApiException) { Result.failure(e) }
        catch (e: Exception) { Result.failure(ApiException(0, "NETWORK", T("Cannot reach the server"))) }
    }

    /** Checks the parent PIN on the server: null when right, else the message (wrong, too many tries). */
    suspend fun checkParentPin(pin: String): String? =
        attempt { it.checkParentPin(pin) }.fold({ null }, { it.message?.let { m -> T(m) } ?: T("Wrong PIN") })

    /** Adds ([p] null) or saves a profile; null when it worked, else the message. */
    suspend fun saveProfile(p: Profile?, body: uk.berrie.tv.data.ProfileBody): String? =
        attempt { a -> if (p == null) a.addProfile(body) else a.editProfile(p.id, body) }.fold({
            val kidNoPin = body.kind == "kid" && profiles?.pinSet != true
            say((if (p == null) Family.Text.added(body.name) else Family.Text.saved(body.name)) + if (kidNoPin) Family.Text.SET_PIN_HINT else "")
            loadProfiles(); null
        }, { it.message?.let { m -> T(m) } ?: T("Could not save") })

    suspend fun deleteProfile(p: Profile, pin: String): String? =
        attempt { it.deleteProfile(p.id, pin) }.fold({
            store.update { Personal.forget(it, p.id) }
            say(Family.Text.deleted(p.name)); loadProfiles(); null
        }, { it.message?.let { m -> T(m) } ?: T("Could not delete") })

    /** Sets the parent PIN ([old]: the current one, "" when none is set yet); null when it worked. */
    suspend fun setParentPin(pin: String, old: String): String? =
        attempt { it.setParentPin(pin, old) }.fold({
            profiles = (profiles ?: uk.berrie.tv.data.ProfileList()).copy(pinSet = true)
            say(Family.Text.PIN_SET_DONE); null
        }, { it.message?.let { m -> T(m) } ?: T("Could not set the PIN") })

    /** Something plays now (video not paused, or the radio): a kids profile's time counts. */
    fun watchingNow(): Boolean = (playing?.let { !it.paused } ?: false) || (radio != null && !radioPausedNow)

    /** A kids profile with a daily limit: reports every minute while the app is open (the seconds played). */
    private fun startUsage() {
        usageJob?.cancel(); usageJob = null
        if (!Family.limited(profile)) { timeLeft = null; return }
        usageJob = scope.launch {
            reportUsage(0)
            while (isActive) {
                delay(Family.REPORT_EVERY_S * 1000L)
                reportUsage(Family.reportSeconds(watchingNow()))
            }
        }
    }

    private suspend fun reportUsage(seconds: Int) {
        val p = profile ?: return
        val r = guard(quiet = true) { it.reportUsage(seconds) } ?: return
        if (profile?.id != p.id) return
        timeLeft = r.leftS
        when (Family.usage(r.leftS, watchingNow(), timeWarned)) {
            Family.Usage.WARN -> { timeWarned = true; say(Family.Text.FIVE_MINUTES) }
            Family.Usage.TIME_UP -> timeIsUp()
            Family.Usage.NONE -> {}
        }
    }

    /** The time is up: the player and the radio stop, "Time's up" shows. */
    fun timeIsUp() {
        stop()
        stopRadio()
        timeUp = true
    }

    fun closeTimeUp() { timeUp = false }

    /** True (and "Time's up" shows) when a kids profile may not start playing now. */
    fun blockedByTime(): Boolean {
        if (!Family.blocked(profile, timeLeft)) return false
        timeIsUp()
        return true
    }

    /** [minutes] more today with the parent [pin]; null when it worked, else the message. */
    suspend fun moreTime(pin: String, minutes: Int): String? {
        val p = profile ?: return null
        return attempt { it.extraTime(p.id, pin, minutes) }.fold({
            timeLeft = it.leftS; timeWarned = false; timeUp = false
            say(Family.Text.extraGiven(minutes)); null
        }, { it.message?.let { m -> T(m) } ?: T("Could not give more time") })
    }

    // --- Today for the one watching: last watched, usually on now, new episodes told; following series ---------

    /** Last watched: empty. */
    fun clearRecent() {
        updateSettings { it.copy(recent = emptyList()) }
        say(T("Last watched is cleared"))
    }

    /** A message once per new episode of a followed show (when Today learns of it), remembered per profile. */
    private fun noticeNewEpisodes(t: Today) {
        if (t.newEpisodes.isEmpty()) return
        val (fresh, all) = TodayFor.untold(settings.toldEpisodes, t.newEpisodes)
        if (fresh.isEmpty()) return
        updateSettings { it.copy(toldEpisodes = all) }
        TodayFor.newEpisodesText(fresh)?.let { msg -> say(msg); notify("Berrie TV", msg) }
    }

    /** Follow / stop following [show] (PUT/DELETE /series/{id}/follow): new episodes of a followed show come on Today. */
    suspend fun toggleFollow(show: SeriesShow): String {
        val on = !show.following
        return attempt { if (on) it.followSeries(show.id) else it.unfollowSeries(show.id) }.fold(
            onSuccess = {
                series?.let { l -> series = l.copy(items = l.items.map { s -> if (s.id == show.id) s.copy(following = on, newEpisodes = emptyList()) else s }) }
                scope.launch { refreshToday(withContinue = false) }
                TodayFor.followText(on, show.title)
            },
            onFailure = { if (on) T("Could not follow: %s", it.message?.let { m -> T(m) } ?: "") else T("Could not unfollow: %s", it.message?.let { m -> T(m) } ?: "") },
        )
    }

    /** A followed show's page opened: its new episodes are seen (POST /series/{id}/seen); Today again. */
    fun seriesOpened(show: SeriesShow) {
        if (!show.following || show.newEpisodes.isEmpty()) return
        scope.launch { if (guard(quiet = true) { it.seriesSeen(show.id) } != null) refreshToday(withContinue = false) }
    }

    /** New episodes (Today): the first new one of the show. */
    fun playNewEpisode(n: uk.berrie.tv.data.NewEpisodes) {
        val (show, ep) = TodayFor.newEpisode(n, series?.items ?: emptyList())
        if (ep.vod == null) { say(T("“%s” cannot be played", n.title)); return }
        playEpisode(show, ep)
    }

    // --- Ask Berrie (POST /assistant; webOS askView … askBerrie; Android AppState) ------------------------------

    /** This profile's conversation with Berrie (the last [Assistant.KEEP]; kept on this computer per profile). */
    var askLog by mutableStateOf<List<uk.berrie.tv.data.AskEntry>>(emptyList()); private set
    /** "Continue" or "Start new" was chosen (or a question asked) since the screen opened. */
    var askChosen by mutableStateOf(false); private set
    /** The profile whose conversation [askLog] holds (null: not loaded yet). */
    private var askProfile: Long? = null

    /** The Ask screen opens: this profile's conversation; with one, it asks Continue / Start new. */
    fun askOpen() {
        if (askProfile != profileId) { askLog = settings.askLog.takeLast(Assistant.KEEP); askProfile = profileId }
        askChosen = askLog.any { it.busy }          // a question still on its way: carry on with it
    }

    fun askContinue() { askChosen = true }

    /** "Start a new conversation" / "New": the conversation is forgotten (on this computer too). */
    fun askNew() {
        askLog = emptyList(); askChosen = true; askProfile = profileId
        updateSettings { it.copy(askLog = emptyList()) }
    }

    /** Asks Berrie [q] with the last answered turns and the profile's language; the answer lands in [askLog]. */
    fun askBerrie(q: String) = scope.launch {
        val text = q.trim()
        if (text.isEmpty()) return@launch
        val id = profileId
        if (askProfile != id) { askLog = settings.askLog.takeLast(Assistant.KEEP); askProfile = id }
        askChosen = true
        val key = System.nanoTime()
        val req = Assistant.request(text, askLog, lang)
        askLog = Assistant.push(askLog, uk.berrie.tv.data.AskEntry(text, busy = true, key = key))
        val r = attempt { it.assistant(req) }
        if (askProfile != id || profileId != id) return@launch          // another profile watches now
        askLog = Assistant.update(askLog, key) { e -> r.fold({ Assistant.answered(e, it) }, { Assistant.failed(e, it) }) }
        val keep = askLog.filter { !it.busy }.takeLast(Assistant.KEEP).map { it.copy(key = 0) }
        updateSettings { it.copy(askLog = keep) }
    }

    /** One of Berrie's buttons: only a press records, reminds or plays (webOS askButton / askPlay). A series opens through [openSeries]. */
    suspend fun askPress(a: uk.berrie.tv.data.AskAction, openSeries: (SeriesShow) -> Unit) {
        when (a.kind) {
            "record" -> a.programId?.let { recordProgrammeId(it, a.title) }
            "remind" -> {
                val id = a.programId ?: return
                if (hasReminder(id)) say(T("A reminder for “%s” is already set", a.title))
                else toggleReminder(id, a.title, a.start ?: 0.0, a.end ?: 0.0, 0, a.channel)
            }
            "play" -> askPlay(a, openSeries)
        }
    }

    private suspend fun askPlay(a: uk.berrie.tv.data.AskAction, openSeries: (SeriesShow) -> Unit) {
        Assistant.seriesId(a)?.let { sid ->
            if (series == null) refreshSeries()
            series?.items?.firstOrNull { it.id == sid }?.let(openSeries) ?: say(T("This series is not in the list"))
            return
        }
        val item = Assistant.playItem(a) ?: run { say(T("“%s” cannot be played here", a.title)); return }
        when (item.kind) {
            "provider" -> {
                // a provider film: known or not, it plays (with the title Berrie gave)
                val vod = item.vod ?: return
                if (films == null) refreshFilms()
                val f = films?.items?.firstOrNull { it.vod == vod } ?: Film(id = "p$vod", kind = "provider", vod = vod, title = a.title.ifBlank { T("Film") })
                playFilm(f, Films.resumeAt(f) ?: 0.0)
                return
            }
            "film" -> {
                if (films == null) refreshFilms()
                val f = films?.items?.firstOrNull { it.id == item.filmId } ?: run { say(T("This film is not reachable from here")); return }
                playFilm(f, Films.resumeAt(f) ?: 0.0)
                return
            }
            "radio" -> {
                if (stations == null) refreshRadio()
                stations?.firstOrNull { it.id == item.stationId }?.let { playRadio(it) } ?: say(T("This station is not in the list"))
                return
            }
        }
        playCast(item, 0.0)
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
        val now = Fmt.now()
        updateSettings { it.copy(watch = Favourites.addWatch(it.watch, g.key, Favourites.TICK.toDouble(), now),
            watchHours = TodayFor.addHourWatch(it.watchHours, g.key, Favourites.TICK.toDouble(), now)) }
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
        val server = r.sources.filter { uk.berrie.tv.data.SourceLogic.onServer(it.where) }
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
            say(listOf(T("Scheduled: ") + p.title, it.note).filter { s -> s.isNotBlank() }.joinToString(" · ")); refreshUpcoming()
        }
    }

    /** Records a programme of the Today page (POST /recordings {program_id}); the mark shows at once. */
    fun recordProgramme(programId: Long, title: String) = scope.launch {
        guard { it.record(CreateRecording(programId = programId, timeZone = ZoneId.systemDefault().id)) }?.let { r ->
            today = today?.let { TodayEdit.mark(it, programId, ItemRecording(r.recording.id, "planned")) }
            sport.markRecording(programId, ItemRecording(r.recording.id, "planned"))
            say(listOf(T("Scheduled: ") + title, r.note).filter { s -> s.isNotBlank() }.joinToString(" · ")); refreshUpcoming()
        }
    }

    /** Cancels (or stops) the recording of a programme of the Today page. */
    fun cancelProgramme(programId: Long, rec: ItemRecording, title: String) = scope.launch {
        val id = rec.id ?: return@launch
        guard { it.cancel(id); true }?.let {
            today = today?.let { t -> TodayEdit.mark(t, programId, null) }
            sport.markRecording(programId, null)
            say(T("“%s” will not be recorded", title)); refreshUpcoming(); refreshStatus()
        }
    }

    /** Watches the best of [channelIds] that is in the viewer's channel list. */
    fun watchChannels(channelIds: List<Long>) {
        for (id in channelIds) {
            val g = groupOf(id) ?: continue
            playLive(g, g.variants.firstOrNull { it.id == id })
            return
        }
        say(T("This channel is not in your channel list"))
    }

    fun recordNow(g: ChannelGroup) = scope.launch {
        val now = System.currentTimeMillis() / 1000.0
        val prog = nowFor(g)?.now
        val end = (prog?.end ?: (now + 7200)) + 300
        guard { it.record(CreateRecording(channelId = g.pick(settings.quality).id, start = now, end = end, title = prog?.title ?: g.name, timeZone = ZoneId.systemDefault().id)) }
            ?.let { say(T("Recording %s until %s", g.name, Fmt.time(end))); refreshUpcoming() }
    }

    fun cancel(u: Upcoming) = scope.launch {
        val ok = guard { a -> if (u.id != null) a.cancel(u.id) else u.rule?.let { a.skip(it.id, it.key) }; true }
        if (ok == true) { say(T("“%s” will not be recorded", u.title)); refreshUpcoming(); refreshStatus() }
    }

    fun skip(u: Upcoming, undo: Boolean) = scope.launch {
        val rule = u.rule ?: return@launch
        guard { it.skip(rule.id, rule.key, undo) }?.let { say(if (undo) T("Will be planned again: %s", u.title) else T("Skipped: %s", u.title)); refreshUpcoming() }
    }

    fun delete(r: Recording) = scope.launch {
        guard { it.deleteRecording(r.id); true }?.let { say(T("Deleted: %s", r.title)); refreshLibrary() }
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
                applySubtitleStyle()
                pending?.let { p -> pending = null; p() }
            } catch (e: Exception) {
                mpvError = if (Mpv.isWindows) T("The player could not start (%s)", e.message) else T("mpv is not installed: sudo apt install mpv")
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
                "start-file" -> { startArmed = true; fileLoaded = false; startData() }     // what follows belongs to the file just loaded
                "file-loaded" -> fileLoaded = true
                "playback-restart" -> pictureRuns()
                "property-change" -> if (p != null) {
                    val v = o["data"]
                    when ((o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                        "video-params" -> if (v is JsonObject) pictureRuns()
                        "demuxer-cache-duration" -> if ((Mpv.double(v) ?: 0.0) > 0) startData()
                    }
                    playing = when ((o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                        "time-pos" -> p.copy(pos = Mpv.double(v) ?: p.pos)
                        "pause" -> p.copy(paused = Mpv.bool(v) ?: false).also { q -> if (q.mode == "live") livePauseChanged(q.paused) }
                        "paused-for-cache" -> p.copy(buffering = Mpv.bool(v) ?: false)
                        "demuxer-cache-duration" -> p.copy(cacheS = Mpv.double(v) ?: 0.0)
                        "duration" -> p.copy(duration = Mpv.double(v) ?: p.duration)
                        else -> p
                    }
                }
                "client-message" -> mpvMessage(Mpv.args(o))
                "end-file" -> {
                    val reason = (o["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    // playing from the Pi's buffer and it is gone (or ended): live again
                    if (p != null && p.mode == "live" && tsShiftAt != null && (reason == "error" || reason == "eof")) {
                        say(T("The paused part is not available")); tsLive(); return@launch
                    }
                    // a quality that fails before its first picture: the next quality of the channel
                    if (p != null && p.mode == "live" && (reason == "error" || reason == "eof") && startFailed("error")) return@launch
                    // a recording first in the split screen at its end: "Ended" with Replay / Close, the split stays
                    if (p != null && reason == "eof" && split.active && (p.mode == "recording" || p.mode == "reclive")) {
                        if (p.mode == "recording") saveProgress(ended = true)
                        split.firstEnded = true
                        return@launch
                    }
                    if (p != null && reason == "eof") {
                        if (p.mode == "recording" || p.mode == "film") { saveProgress(ended = true); offerRate(p, ended = true) }
                        if (p.mode == "film" && p.showId != null) offerNext(p)
                        if (p.mode == "live") p.group?.let { g -> delay(2000); if (playing?.group?.key == g.key) playLive(g, g.variants.firstOrNull { it.id == p.variantId }) }   // stream ended: reconnect
                    }
                    if (p != null && reason == "error") {
                        val why = mpv?.lastError?.takeIf { it.isNotBlank() }
                        // a partner channel (docs/PARTNER.md): its own server's stream; /streams/status says why
                        val g = p.group
                        if (p.mode == "live" && g != null && uk.berrie.tv.data.SourceLogic.isPartner(g.source)) {
                            val stt = runCatching { api?.streamsStatus() }.getOrNull()
                            if (stt != null && uk.berrie.tv.data.StreamsLogic.refused(stt, g.ids, g.source)) {
                                say(uk.berrie.tv.data.StreamsLogic.refusedMessage(stt, g.source)); return@launch
                            }
                        }
                        say(T("Cannot play %s", p.title) + (why?.let { ": $it" } ?: ""))
                        reportError("player", "Cannot play ${p.title}" + (why?.let { ": $it" } ?: ""), why ?: "", p.title)
                    }
                }
                "mpv-exit" -> { mpv = null; mpvWindow = 0 }
            }
        }
    }

    /** A key in a video (mpv's input.conf sends it as a script message; both mpvs of the split screen). */
    fun mpvMessage(args: List<String>) {
        if (args.firstOrNull() != "tvproxy") return
        when (args.getOrNull(1)) {
            "next" -> zap(1)
            "prev" -> zap(-1)
            "last" -> lastChannel()
            "fullscreen" -> fullscreenToggle++
            "channels" -> if (playing?.mode == "live") channelList = !channelList
            "escape" -> if (nextUp != null) cancelNext() else if (split.active) split.closeSecond() else fullscreenExit++
            "close" -> stop()
            "pause" -> pause()
            "back" -> stepKey(false)
            "forward" -> stepKey(true)
            "enter" -> enterKey()
            "down" -> downKey()
            "up" -> if (playing?.mode == "live") channelList = false
            "info" -> if (playing?.mode == "live") togglePanel()
            "layout" -> split.cycle()
            "audio" -> split.switchSound()
            "select" -> split.selectOther()
        }
    }

    /** The token (and the Adult key for /adult) for this server's URLs, as mpv's http-header-fields. */
    fun mediaHeaders(url: String): List<String> = headersFor(url)
    private fun headersFor(url: String): List<String> = api?.let { MpvHeaders.fields(it.mediaHeaders(url)) } ?: emptyList()

    /** Plays channel [g] in [variant] (else the quality setting); [tried]: qualities that did not start. */
    fun playLive(g: ChannelGroup, variant: uk.berrie.tv.data.Channel? = null, tried: List<Long> = emptyList()) = scope.launch {
        if (blockedByTime()) return@launch
        cancelNext()
        stopRadio()
        saveProgress()
        val v = variant ?: g.pick(settings.quality)
        val url = v.streams.ts.ifBlank { v.streams.direct }
        if (url.isBlank()) { say(T("This channel has no stream")); return@launch }
        if (playing?.group != null && playing?.group?.key != g.key) lastKey = playing?.group?.key
        clearSubtitles()
        playing = Playing("live", "${g.number}  ${g.name}", v.quality.ifBlank { "" }, group = g, variantId = v.id)
        startWatch = StartWatch(g, v, tried + v.id)
        startArmed = false; liveStarted = false; cacheBytes = -1
        updateSettings { it.copy(lastChannel = g.key, recent = TodayFor.addRecent(it.recent, "live", g.key, Fmt.now())) }
        tsPausedAt = null; tsShiftAt = null; tsSeekAt = null; tsSeekJob?.cancel()
        if (uk.berrie.tv.data.SourceLogic.isPartner(v.source)) tsDrop()      // no pause live TV for a partner channel
        else if (tsCid != v.id || tsJob?.isActive != true) tsKeep(v.id)        // pause & rewind: the Pi keeps this channel
        liveInfo.find(g.ids, pendingMatch.also { pendingMatch = null })
        split.firstChanged()
        withMpv { it.load(url, headersFor(url), 0.0, live = true, bufferS = settings.bufferS) }
        split.applyVolumes()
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

    fun playRecording(r: Recording, startByte: Long = 0, offset: Double = 0.0, resume: Boolean = false, atS: Double? = null) = scope.launch {
        if (blockedByTime()) return@launch
        cancelNext()
        stopRadio()
        saveProgress()
        tsDrop()                 // not live TV any more: the Pi need not keep the channel
        val src = orderedSources(r).firstOrNull()
        if (src == null) { say(T("This recording is not reachable from here (only on srv01 at home)")); return@launch }
        val url = skipUrl(src, startByte)
        val startS = atS ?: if (resume && startByte == 0L) (r.resumeAt ?: 0.0) else 0.0
        clearSubtitles()
        playing = Playing("recording", r.title, r.channel, recording = r, recordingId = r.id, startByte = startByte,
            offset = if (startByte > 0) offset else 0.0, duration = r.durationS)
        withMpv { it.load(url, headersFor(url), startS, live = false, bufferS = settings.bufferS) }
    }

    /**
     * A film from the home server or the provider, from [startS] seconds (mpv seeks itself in
     * every container; a provider film comes through the server with Range and the token as a header).
     */
    fun playFilm(f: Film, startS: Double = 0.0, showId: String? = null) = scope.launch {
        if (blockedByTime()) return@launch
        cancelNext()
        if (!f.ready) { say(T("%s is still being converted", f.title)); return@launch }
        val url = Films.playUrl(f, api?.let { a -> a::vodUrl }, filmSources(f))
        if (url == null) {
            say(if (f.provider) T("%s cannot be played: not signed in", f.title) else T("%s is only available at home (srv01 is not reachable from here)", f.title))
            return@launch
        }
        tsDrop()                 // not live TV any more: the Pi need not keep the channel
        stopRadio()
        saveProgress()
        playing = Playing("film", f.title, f.group, film = f, duration = Films.lengthOf(f), showId = showId)
        fileLoaded = false
        withMpv { it.load(url, headersFor(url), startS, live = false, bufferS = settings.bufferS) }
        loadSubtitles(f)
    }

    /** An episode of a series (a provider film), at [startS] (null: where it was left); the next one follows at its end. */
    fun playEpisode(show: SeriesShow, ep: SeriesEpisode, startS: Double? = null) =
        playFilm(Series.episodeFilm(show, ep), startS ?: Series.resumeAt(ep) ?: 0.0, show.id)

    /** A video of the Adult section: through this server with the token and the Adult key, no progress. */
    fun playAdult(item: AdultItem) = scope.launch {
        if (blockedByTime()) return@launch
        cancelNext()
        val a = api ?: return@launch
        stopRadio()
        saveProgress()
        tsDrop()                 // not live TV any more: the Pi need not keep the channel
        val url = a.adultStreamUrl(item.id)
        clearSubtitles()
        playing = Playing("adult", item.title, T("Adult"), duration = item.durationS)
        withMpv { it.load(url, headersFor(url), 0.0, live = false, bufferS = settings.bufferS) }
    }

    /** The best film of the day (a provider film), where it was left. */
    fun playHighlight(h: uk.berrie.tv.data.Highlight) {
        val f = uk.berrie.tv.data.TodayLogic.highlightFilm(h, films?.items ?: emptyList())
        if (f.vod == null) { say(T("“%s” cannot be played", h.title)); return }
        playFilm(f, Films.resumeAt(f) ?: 0.0)
    }

    /** A recording by id (Continue watching, new recordings): the library is loaded again when it is not in it. */
    fun playRecordingId(id: Long, title: String) = scope.launch {
        if (library?.any { it.id == id } != true) refreshLibrary()
        val r = library?.firstOrNull { it.id == id }
        if (r != null) playRecording(r, resume = true) else say(T("“%s” is not in the recordings (yet)", title))
    }

    /** Continue watching: at the saved position (an episode with the next one after it). */
    fun playContinue(c: ContinueItem) {
        when (val p = uk.berrie.tv.data.Continue.resolve(c, series?.items ?: emptyList(), films?.items ?: emptyList())) {
            is uk.berrie.tv.data.ContinuePlay.Episode -> playEpisode(p.show, p.episode, p.positionS)
            is uk.berrie.tv.data.ContinuePlay.Provider -> playFilm(p.film, p.positionS, c.showId)
            is uk.berrie.tv.data.ContinuePlay.HomeFilm ->
                if (filmSources(p.film).isEmpty()) say(T("“%s” is only reachable at home", c.title)) else playFilm(p.film, p.positionS)
            is uk.berrie.tv.data.ContinuePlay.Recording -> playRecordingId(p.recordingId, c.title)
            is uk.berrie.tv.data.ContinuePlay.Missing -> say(p.message)
        }
    }

    // --- series: the next episode ------------------------------------------------------------------------

    private var nextJob: Job? = null

    /** At the end of an episode: the next one after a 10 s countdown (Play now, or Esc / Cancel). */
    private fun offerNext(p: Playing) {
        val f = p.film ?: return
        val show = series?.items?.firstOrNull { it.id == p.showId } ?: return
        val next = Series.nextEpisode(show, f.id)
        if (next == null) { say(T("The end of %s", show.title)); return }
        nextUp = NextUp(show, next, NEXT_COUNTDOWN)
        nextJob?.cancel()
        nextJob = scope.launch {
            while (isActive) {
                delay(1000)
                val n = nextUp ?: return@launch
                if (n.left <= 1) { playNext(); return@launch }
                nextUp = n.copy(left = n.left - 1)
            }
        }
    }

    /** Plays the next episode now. */
    fun playNext() {
        val n = nextUp ?: return
        cancelNext()
        playEpisode(n.show, n.episode)
    }

    fun cancelNext() {
        // also from inside the countdown itself (playNext): it ends right after, the new episode runs on its own
        nextJob?.cancel()
        nextJob = null; nextUp = null
    }

    /** The timeshift of a recording that is being recorded: the file grows while we watch it, so we
     * ask the server for the bytes at that moment. */
    fun recLiveAt(at: Double) = scope.launch {
        val a = api ?: return@launch
        val id = playing?.recordingId ?: return@launch
        val url = a.liveUrl(id, false, at)
        withMpv { it.load(url, headersFor(url), 0.0, live = true, bufferS = settings.bufferS) }
    }

    /** A minute back in the recording that is being recorded. */
    fun recLiveSeek(delta: Double) = recLiveAt(tsNow() + delta)

    /** Back to the live edge of the recording that is being recorded. */
    fun recLiveLive() = recLiveAt(tsNow())

    fun playRecordingLive(id: Long, title: String, fromStart: Boolean = false) = scope.launch {
        if (blockedByTime()) return@launch
        cancelNext()
        stopRadio()
        val a = api ?: return@launch
        tsDrop()                 // not live TV any more: the Pi need not keep the channel
        val url = a.liveUrl(id, fromStart)
        clearSubtitles()
        playing = Playing("reclive", title + T(" · recording"), T("A few seconds behind live"), recordingId = id)
        withMpv { it.load(url, headersFor(url), 0.0, live = !fromStart, bufferS = settings.bufferS) }
    }


    // --- pause & rewind live TV (app/timeshift.py; webOS tsKeep … tsProgrammeStart; Android PlayerActivity) -----
    // While a channel plays this computer renews a lease every minute (POST /timeshift/<channel>); the Pi then keeps
    // the last part (up to 90 min) on disk. Pause = remember the moment on screen; play = the channel from that moment
    // out of the Pi's buffer (/timeshift/<channel>/stream?at=…); ← → = 30 s back / forward; "Live" = back to live.

    /** The channel the lease is for (0: none), the oldest moment kept, the server clock minus this computer's. */
    private var tsCid = 0L
    private var tsSince = 0.0
    private var tsSkew = 0.0
    /** The Pi keeps this channel: pause and rewind can play from its buffer. */
    var tsOk by mutableStateOf(false); private set
    private var tsJob: Job? = null
    /** Paused by the viewer: the moment on screen then (server time). */
    var tsPausedAt by mutableStateOf<Double?>(null); private set
    /** Playing from the buffer: the moment the stream started at (null: live). */
    var tsShiftAt by mutableStateOf<Double?>(null); private set
    /** ← → pressed: where the picture will go (after a short wait for more presses). */
    var tsSeekAt by mutableStateOf<Double?>(null); private set
    private var tsSeekJob: Job? = null
    /** Counts the seconds while not live: the bar's "behind live" redraws with it. */
    var tsTick by mutableStateOf(0); private set
    /** The pause / play is our own (mpv's pause property follows it): not taken as the viewer's. */
    private var tsOwnPause = false

    private fun tsNow() = Timeshift.serverNow(System.currentTimeMillis() / 1000.0, tsSkew)
    fun tsShifted() = playing?.mode == "live" && (tsShiftAt != null || tsPausedAt != null || tsSeekAt != null)
    private fun tsOnScreen() = Timeshift.onScreen(tsNow(), tsPausedAt, tsShiftAt, if (tsShiftAt != null) playing?.pos ?: 0.0 else 0.0)

    /** Ask the Pi to keep channel (quality) [cid], now and every minute while it plays here. */
    private fun tsKeep(cid: Long) {
        if (tsCid != 0L && tsCid != cid) tsDrop()
        if (tsCid != cid) { tsSince = 0.0; tsOk = false }
        tsCid = cid
        tsJob?.cancel()
        tsJob = scope.launch {
            while (isActive && playing?.mode == "live" && playing?.variantId == cid) {
                val a = api ?: break
                try {
                    val r = a.timeshiftKeep(cid)
                    if (tsCid == cid) {
                        tsOk = r.buffering
                        if (r.buffering) { tsSince = r.since; tsSkew = Timeshift.skew(r, System.currentTimeMillis() / 1000.0) }
                    }
                } catch (_: Exception) { if (tsCid == cid) tsOk = false }     // 409: a recording on another channel needs the connection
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
        if (cid > 0) api?.let { a -> scope.launch { runCatching { a.timeshiftDrop(cid) } } }
    }

    /** Play the channel from moment [at] out of the Pi's buffer (or live, when [at] is about now). */
    fun tsPlay(at: Double) {
        tsPausedAt = null; tsSeekAt = null
        val p = playing ?: return
        val a = api
        val start = Timeshift.startAt(tsNow(), tsSince, at, tsOk)
        if (start == null || a == null || p.mode != "live") { tsLive(); return }
        tsShiftAt = start
        startWatch = null              // no quality fallback for the buffer
        playing = p.copy(pos = 0.0, paused = false)
        val url = a.timeshiftUrl(p.variantId, start)
        tsOwnPause = true
        scope.launch { withMpv { it.load(url, headersFor(url), 0.0, live = true, bufferS = settings.bufferS) }; delay(500); tsOwnPause = false }
    }

    /** Back to live. */
    fun tsLive() {
        tsPausedAt = null; tsShiftAt = null; tsSeekAt = null; tsSeekJob?.cancel()
        val p = playing ?: return
        p.group?.let { g -> playLive(g, g.variants.firstOrNull { it.id == p.variantId }) }
    }

    private fun tsPause() {
        if (tsPausedAt != null) return
        tsPausedAt = tsOnScreen()
        tsOwnPause = true
        scope.launch { runCatching { mpv?.set("pause", true) }; delay(500); tsOwnPause = false }
        osd(tsBarText())
    }

    private fun tsResume() {
        val at = tsPausedAt ?: tsOnScreen()
        tsPausedAt = null
        if (!tsOk) { tsLive(); return }
        tsPlay(at)
    }

    fun tsToggle() { CastOf.partnerWhy(playing)?.let { say(it); return }; if (tsPausedAt != null) tsResume() else tsPause() }

    /** Live TV paused or played with mpv's own controls: remember the moment / play from it out of the Pi's buffer. */
    private fun livePauseChanged(paused: Boolean) {
        if (tsOwnPause) return
        if (paused && tsPausedAt == null) tsPausedAt = tsOnScreen()
        else if (!paused && tsPausedAt != null) tsResume()
    }

    /** ← →: [delta] seconds; the picture follows after 0.8 s without another press. */
    fun tsSeek(delta: Double) {
        if (!tsOk) { say(T("Rewinding starts a moment after the channel starts")); return }
        val from = tsSeekAt ?: tsOnScreen()
        tsSeekAt = Timeshift.seek(tsNow(), tsSince, from, delta)
        osd(tsBarText())
        tsSeekJob?.cancel()
        tsSeekJob = scope.launch {
            delay(800)
            val at = tsSeekAt ?: return@launch
            if (playing?.mode == "live") tsPlay(at)
        }
    }

    /** The programme on now, when the buffer holds its start (⏮ Start). */
    fun tsProgramme(): uk.berrie.tv.data.Programme? {
        val prog = playing?.group?.let { nowFor(it) }?.now ?: return null
        return prog.takeIf { Timeshift.canStartProgramme(tsSince, it.start, tsOk) }
    }

    /** "⏸ Paused · −02:00 behind live" (redrawn every second by [tsTick]). */
    fun tsBarText(): String {
        @Suppress("UNUSED_VARIABLE") val t = tsTick
        val now = tsNow()
        val on = tsOnScreen()
        return Timeshift.barText(now, on, tsPausedAt != null, tsSeekAt, on)
    }

    // --- skipping ads in recordings (app/adskip.py; webOS adNow, checkAds, skipAds) ----------------------------

    /** The ad break playing now (a recording the Pi found breaks in): "⏭ Skip ads" shows. */
    var adNow by mutableStateOf<uk.berrie.tv.data.AdBreak?>(null); private set

    private fun adCheck(): uk.berrie.tv.data.AdBreak? {
        val p = playing ?: return null
        val r = p.recording ?: return null
        if (p.mode != "recording" || r.ads.isEmpty()) return null
        return uk.berrie.tv.data.AdSkip.at(r.ads, p.offset + p.pos)
    }

    /** Jump to the end of the break playing (false: none). */
    fun skipAds(): Boolean {
        val a = adCheck() ?: return false
        val p = playing ?: return false
        say(uk.berrie.tv.data.AdSkip.skippedText(a, p.offset + p.pos))
        adNow = null
        scope.launch { runCatching { mpv?.command("seek", (a.endS - p.offset).coerceAtLeast(0.0), "absolute") } }
        return true
    }

    /** A line on the picture (mpv's own text: Compose cannot draw over mpv's window, also in full screen). */
    private fun osd(text: String, ms: Int = 1500) { scope.launch { runCatching { mpv?.takeIf { it.running }?.command("show-text", text, ms) } } }

    /** Every second: the "behind live" count and "Skip ads" (also on the picture). */
    private suspend fun playerTick() {
        while (true) {
            delay(1000)
            if (tsShifted()) { tsTick++; osd(tsBarText(), 1100) }
            val ad = adCheck()
            if (ad != adNow) adNow = ad
            if (ad != null) osd(T("⏭ Skip ads (Enter)"), 1100)
        }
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

    /** Space / the pause button: live TV pauses into the Pi's buffer, the rest pauses in mpv. */
    fun pause() { if (split.active && split.state.main == 1) { if (split.rec != null) split.togglePause() } else if (playing?.mode == "live") tsToggle() else scope.launch { runCatching { mpv?.command("cycle", "pause") } } }

    /** ← / →: live TV 30 s back / forward in the Pi's buffer; recordings and films 10 s back, 30 s forward. */
    fun stepKey(forward: Boolean) {
        val p = playing ?: return
        // split screen: the selected screen (the one with the sound)
        if (split.active && split.state.main == 1) { split.seekSelected(if (forward) 30.0 else -10.0); return }
        if (p.mode == "live") { if (!forward || tsShifted()) tsSeek(if (forward) Timeshift.STEP else -Timeshift.STEP) }
        else if (p.mode != "reclive" || !forward) seek(if (forward) 30 else -10)
    }

    /** Enter: in an ad break it skips the ads; else pause / play. */
    fun enterKey() { if (!skipAds()) pause() }

    /** ↓ while live TV plays: the channel list beside the picture. */
    fun downKey() { if (playing?.mode == "live") channelList = true }
    fun audioTrack() = scope.launch { runCatching { mpv?.command("cycle", "aid") } }
    fun seek(seconds: Int) = scope.launch { runCatching { mpv?.command("seek", seconds, "relative") } }

    /** Watched to the end (or stopped after 95 %): ask "did you like it?", once per film or recording. */
    private fun offerRate(p: Playing, ended: Boolean) {
        val item = when (p.mode) {
            "film" -> p.film?.let { uk.berrie.tv.data.Rate.ofFilm(it, episode = p.showId != null) }
            "recording" -> p.recording?.let { uk.berrie.tv.data.Rate.ofRecording(it) }
                ?: uk.berrie.tv.data.RateAsk("recording", p.recordingId.toString(), p.title)
            else -> null
        } ?: return
        val dur = (p.film?.durationS ?: p.recording?.durationS)?.takeIf { it > 0 } ?: p.duration
        val pos = if (p.mode == "recording") p.offset + p.pos else p.pos
        if (rateAsk?.key == item.key || !uk.berrie.tv.data.Rate.finished(pos, dur, ended) || !ratings.shouldAsk(item)) return
        rateAsk = item
    }

    /** [vote]: "like", "dislike" or "skip" (not now: not asked again). */
    fun answerRate(vote: String, note: String = "") {
        val a = rateAsk ?: return
        rateAsk = null
        ratings.answer(a, vote, note)
    }

    fun stop(save: Boolean = true) {
        val p = playing      // the coroutine runs after playing is cleared below
        cancelNext()
        p?.let { offerRate(it, ended = false) }
        if (save) scope.launch { saveProgress(current = p) }
        mpv?.stopPlayback()
        playing = null
        liveInfo.forget()
        split.close()
        tsDrop()
        adNow = null
        clearSubtitles()
    }

    fun shutdown() { split.close(); mpv?.stop(); radioMpv?.stop() }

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
        val fp = FilmProgress(pos, dur, if (watched) 1 else 0, System.currentTimeMillis() / 1000.0)
        films = films?.let { fl -> fl.copy(items = Films.withProgress(fl.items, f.id, fp)) }
        series = series?.let { Series.withProgress(it, f.id, fp) }
        guard { it.putFilmProgress(f.id, pos, dur, watched) }
    }

    init {
        scope.launch { while (isActive) { delay(15_000); if ((playing?.mode == "recording" || playing?.mode == "film") && playing?.paused == false) saveProgress() } }
        scope.launch { playerTick() }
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
        if (blockedByTime()) return@launch
        if (playing != null) stop()
        radioDrop()
        radio = RadioPlaying(st)
        updateSettings { it.copy(lastRadio = st.id, recent = TodayFor.addRecent(it.recent, "radio", st.id.toString(), Fmt.now())) }
        radioLevels = null
        val m = radioMpv?.takeIf { it.running } ?: try {
            Mpv(Mpv.findBinary(), ::onRadioEvent, "radio").also { radioMpv = it; meterOn = false; it.startAudio() }
        } catch (e: Exception) {
            radioMpv = null
            say(if (Mpv.isWindows) T("The player could not start (%s)", e.message) else T("mpv is not installed: sudo apt install mpv"))
            radio = null
            return@launch
        }
        rsRestarts = 0; rsLiveTitle = ""
        // through this server's relay with a buffer of its own on the Pi (pause & rewind); without a relay straight from the station
        val relay = guard(quiet = true) { a -> a.absolute(a.radioRelay(st.id).path) }?.takeIf { it.startsWith("http") }
        if (radio?.station?.id != st.id) return@launch
        if (relay != null) { rsRelay = relay; rsBufId = RadioShift.newId() }
        try {
            radioSource(st, rsBufId?.let { RadioShift.streamUrl(relay!!, it) })
        } catch (e: Exception) {
            say(T("Cannot play %s", st.name))
            return@launch
        }
        radioJob?.cancel()
        radioJob = scope.launch {
            launch { while (isActive && radio?.station?.id == st.id) { loadRadioNow(st); delay(15_000) } }
            launch { while (isActive && radio?.station?.id == st.id) { radioTick(st); delay(500) } }
            // the meter: 20 times a second; nothing for 2 s means no real sound (made-up movement)
            var lastReal = 0L
            while (isActive && radio?.station?.id == st.id) {
                val lv = if (meterOn && !radioPausedNow) runCatching { Viz.levels(m.command("get_property", "af-metadata/viz")) }.getOrNull() else null
                val now = System.currentTimeMillis()
                if (Viz.audible(lv)) { lastReal = now; radioLevels = lv } else if (now - lastReal > 2000) radioLevels = null
                delay(50)
            }
        }
    }

    /** Plays [url] (null: the station's own stream) in the radio's mpv. */
    private suspend fun radioSource(st: RadioStation, url: String?) {
        val m = radioMpv ?: return
        val u = url ?: st.streamUrl
        radioPlayed = 0.0
        radioPausedNow = false
        m.loadRadio(u, headersFor(u))
    }

    /** Records the radio station (the Pi takes the stream; the song is in the title; it stops after
     *  an hour) — or stops the recording that is running, when the station is already being recorded. */
    fun recordRadio(st: RadioStation) = scope.launch {
        val running = uk.berrie.tv.data.Radio.recording(upcoming, st.id)
        try {
            if (running?.id != null) {
                api?.stopRecording(running.id)
                say(T("Stopped recording %s", st.name))
            } else {
                val r = api?.radioRecord(st.id, System.currentTimeMillis() / 1000.0) ?: return@launch
                say(T("Recording %s until %s", r.recording.station.ifBlank { st.name }, Fmt.time(r.recording.end)))
            }
            refreshUpcoming()
        } catch (e: ApiException) {
            say(T("Could not record: %s", e.message ?: "?"))
        }
    }

    private suspend fun loadRadioNow(st: RadioStation) {
        val n = guard(quiet = true) { it.radioNow(st.id) } ?: return
        if (radio?.station?.id == st.id) rsLiveTitle = n.title
    }

    private fun onRadioEvent(event: String, o: JsonObject) {
        scope.launch {
            val r = radio ?: return@launch
            when (event) {
                "playback-restart" -> {
                    if (!r.started) radio = r.copy(started = true)
                    rsEverReady = true
                    if (!meterOn) radioMpv?.let { meterOn = it.meter() }
                }
                "property-change" -> if ((o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "time-pos")
                    Mpv.double(o["data"])?.let { radioPlayed = it }
                "end-file" -> {
                    val reason = (o["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (reason == "error" || reason == "eof") {
                        // through the buffer: once more from the same moment when it played before, else straight from the station
                        if (rsBufId != null) {
                            if (rsEverReady && rsRestarts < 2) { rsRestarts++; rsEverReady = false; radioPlayFrom(radioTime()); return@launch }
                            radioDrop()
                            runCatching { radioSource(r.station, null) }
                            return@launch
                        }
                        val why = radioMpv?.lastError?.takeIf { it.isNotBlank() }
                        say(T("Cannot play %s", r.station.name) + (why?.let { ": $it" } ?: ""))
                        reportError("player", "Cannot play radio ${r.station.name}", why ?: "", r.station.streamUrl.take(80))
                        radio = r.copy(started = false)
                    }
                }
            }
        }
    }

    // --- radio pause & rewind (app/radio_shift.py; webOS rsPos … rsSeek; Android RadioPlayer) ---------------------
    // The relay keeps the last hour of the station in a buffer on the Pi; this computer plays it from any stream
    // second (&from=<s>). Stream time = the second the current source started at + the seconds played of it.

    private var rsBufId: String? = null
    private var rsRelay: String? = null
    private var rsOffset = 0.0
    private var rsShifted = false
    private var rsPausedAt: Double? = null
    private var rsPausedWall = 0L
    private var rsResuming = false
    private var rsPos: uk.berrie.tv.data.RadioPos? = null
    private var rsPosAtMs = 0L
    private var rsLastPosAsk = 0L
    private var rsSongs: List<uk.berrie.tv.data.RadioSongAt>? = null
    private var rsSeekTo: Double? = null
    private var rsSeekJob: Job? = null
    private var rsRestarts = 0
    private var rsEverReady = false
    private var rsLiveTitle = ""
    /** The seconds played of the radio's current source (mpv's time-pos). */
    @Volatile private var radioPlayed = 0.0
    /** The radio's mpv is paused (by us). */
    @Volatile private var radioPausedNow = false
    /** Pause & rewind as the radio screen shows it. */
    var radioShift by mutableStateOf(RadioShiftView()); private set

    /** The stream second playing now. */
    private fun radioTime(): Double = RadioShift.time(rsOffset, radioPlayed)

    private fun radioLiveNow(): Double = RadioShift.liveNow(rsPos, (System.currentTimeMillis() - rsPosAtMs) / 1000.0, radioTime())

    private suspend fun radioAskPos(): uk.berrie.tv.data.RadioPos? {
        val r = rsRelay ?: return null
        val id = rsBufId ?: return null
        val a = api ?: return null
        rsLastPosAsk = System.currentTimeMillis()
        val p = runCatching { a.radioPos(RadioShift.vizUrl(r, id)) }.getOrNull() ?: return null
        if (rsBufId != id) return null
        rsPos = p; rsPosAtMs = System.currentTimeMillis(); rsSongs = p.songs
        return p
    }

    /** Every half second: the shown title (the song at the moment playing) and the pause/rewind line. */
    private suspend fun radioTick(st: RadioStation) {
        val since = System.currentTimeMillis() - rsLastPosAsk
        if (rsBufId != null && (since > 10_000 || (rsSongs == null && since > 2_000))) radioAskPos()
        if (radio?.station?.id != st.id) return
        radioPublish()
        val title = RadioShift.titleAt(rsSongs ?: emptyList(), radioTime(), radioShift.behind, rsLiveTitle)
        radio?.takeIf { it.station.id == st.id && it.now != title }?.let { radio = it.copy(now = title) }
    }

    private fun radioPublish() {
        val live = radioLiveNow()
        val v = RadioShiftView(rsBufId != null, rsPausedAt != null || radioPausedNow, RadioShift.behind(live, radioTime(), rsPausedAt, rsShifted),
            rsSeekTo?.let { (live - it).coerceAtLeast(0.0) })
        if (v != radioShift) radioShift = v
    }

    /** Play the buffer from stream second [at] (a new source). */
    private fun radioPlayFrom(at: Double) {
        val st = radio?.station ?: return
        val r = rsRelay ?: return
        val id = rsBufId ?: return
        rsOffset = maxOf(0.0, at); rsShifted = true; rsPausedAt = null; rsResuming = false
        scope.launch { runCatching { radioSource(st, RadioShift.streamUrl(r, id, rsOffset)) } }
        radioPublish()
    }

    private fun radioGoLive() {
        radioPlayFrom(radioLiveNow())
        rsShifted = false
        radioPublish()
    }

    /** ⏸: the moment is kept (through the buffer); straight from the station only the sound stops. */
    fun radioPause() {
        if (radio == null) return
        if (rsBufId != null && rsPausedAt == null) { rsPausedAt = radioTime(); rsPausedWall = System.currentTimeMillis() }
        rsSeekTo = null; rsSeekJob?.cancel()
        radioPausedNow = true
        scope.launch { runCatching { radioMpv?.set("pause", true) }; radioAskPos(); radioPublish() }
        radioPublish()
    }

    /** ⏵: a short pause plays on, a longer one plays the buffer from where it was paused. */
    fun radioResume() {
        if (radio == null) return
        val at = rsPausedAt
        if (at == null || rsBufId == null || RadioShift.shortPause(rsPausedWall, System.currentTimeMillis())) {
            rsPausedAt = null
            radioPausedNow = false
            scope.launch { runCatching { radioMpv?.set("pause", false) } }
            radioPublish()
            return
        }
        if (rsResuming) return
        rsResuming = true
        val id = rsBufId
        scope.launch {
            val got = radioAskPos()
            if (rsBufId != id || rsPausedAt == null) { rsResuming = false; return@launch }
            radioPlayFrom(RadioShift.resumeAt(at, got ?: rsPos))
        }
    }

    /** Space / Enter: pause or play. */
    fun radioToggle() { if (rsPausedAt != null || radioPausedNow) radioResume() else radioPause() }

    /** ← → [delta] seconds; presses add up, the jump comes 0.8 s after the last. Forward past live: live.
     *  False: no buffer (straight from the station). */
    fun radioSeek(delta: Double): Boolean {
        if (radio == null || rsBufId == null) return false
        rsSeekTo = (rsSeekTo ?: rsPausedAt ?: radioTime()) + delta
        radioPublish()
        rsSeekJob?.cancel()
        val id = rsBufId
        rsSeekJob = scope.launch {
            val got = radioAskPos() ?: rsPos
            if (rsBufId != id) return@launch
            if (got != null) rsSeekTo = rsSeekTo?.let { RadioShift.seek(it, 0.0, got.sinceS, radioLiveNow()) }
            radioPublish()
            delay(RadioShift.SEEK_DELAY_MS)
            val to = rsSeekTo ?: return@launch
            rsSeekTo = null
            if (RadioShift.isLive(radioLiveNow(), to)) radioGoLive() else radioPlayFrom(to)
        }
        return true
    }

    /** Back to live (from a pause or the buffer). */
    fun radioLive() {
        if (rsBufId == null) { radioResume(); return }
        rsSeekTo = null; rsSeekJob?.cancel()
        radioGoLive()
    }

    /** The buffer on the Pi can go (it would keep this computer's place); the pause & rewind state is reset. */
    private fun radioDrop() {
        val r = rsRelay; val id = rsBufId
        val a = api
        if (r != null && id != null && a != null) scope.launch { runCatching { a.radioEnd(RadioShift.vizUrl(r, id)) } }
        rsRelay = null; rsBufId = null
        rsOffset = 0.0; rsShifted = false; rsPausedAt = null; rsResuming = false
        rsPos = null; rsSongs = null; rsLastPosAsk = 0L
        rsSeekTo = null; rsSeekJob?.cancel(); rsSeekJob = null
        radioPausedNow = false
        radioShift = RadioShiftView()
    }

    // --- synced lyrics (app/lyrics.py; the "Lyrics" visualizer; webOS lyricsFor, tickLyrics) ----------------------

    private val lyricsCache = HashMap<String, Pair<uk.berrie.tv.data.LyricsLogic.Load, uk.berrie.tv.data.Lyrics?>>()

    private fun lyricsFor(title: String): Pair<uk.berrie.tv.data.LyricsLogic.Load, uk.berrie.tv.data.Lyrics?> {
        lyricsCache[title]?.let { return it }
        val loading = uk.berrie.tv.data.LyricsLogic.Load.LOADING to null
        lyricsCache[title] = loading
        val a = api
        scope.launch {
            val got = runCatching { a!!.lyrics(title) }.getOrNull()
            if (got != null) lyricsCache[title] = uk.berrie.tv.data.LyricsLogic.Load.DONE to got
            else {
                lyricsCache[title] = uk.berrie.tv.data.LyricsLogic.Load.ERROR to null
                delay(30_000)                                   // asked again later
                if (lyricsCache[title]?.first == uk.berrie.tv.data.LyricsLogic.Load.ERROR) lyricsCache.remove(title)
            }
        }
        if (lyricsCache.size > 60) lyricsCache.keys.firstOrNull { it != title }?.let { lyricsCache.remove(it) }
        return loading
    }

    /** What the lyrics view shows now: the song at the moment playing (rewound too) and its line. Main thread. */
    fun lyricsShown(before: Int = 2, after: Int = 3): uk.berrie.tv.data.LyricsShown {
        val t = radioTime()
        val known = rsSongs
        var song = known?.let { uk.berrie.tv.data.RadioShift.songAt(it, t) }
        var noStart = false
        if (song == null && rsBufId == null && rsLiveTitle.isNotBlank()) {   // straight from the station: no times
            song = uk.berrie.tv.data.RadioSongAt(0.0, rsLiveTitle, false); noStart = true
        }
        val (load, data) = song?.let { lyricsFor(it.title) } ?: (uk.berrie.tv.data.LyricsLogic.Load.LOADING to null)
        return uk.berrie.tv.data.LyricsLogic.shown(song, known != null, noStart, load, data, t, before, after)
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
        radioDrop()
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
                notify(T("Recording in %s min: %s", (left / 60).toInt().coerceAtLeast(1), u.title),
                    T("%s · starts %s. Open Berrie TV to cancel it, or to watch it while it records.", u.channel, Fmt.time(start)))
                soon = u
            }
        }
        updateSettings { it.copy(notified = seen.toList().takeLast(100)) }
    }


    // --- more features (docs/MORE-FEATURES.md): subtitles, reminders, cast, mini player ---------------

    /** True while the picture is on screen (Space then pauses). Set by the window. */
    var videoShown by mutableStateOf(false)
    /** The mini player: a small always-on-top window with only the picture (the window does the resizing). */
    var mini by mutableStateOf(false)

    fun toggleMini() { mini = !mini && playing != null }

    /** The subtitles of the film playing (empty: none / not available) and the language on ("" = off). */
    var subtitles by mutableStateOf<List<uk.berrie.tv.data.SubtitleItem>>(emptyList()); private set
    var subtitleOn by mutableStateOf(""); private set
    private val subtitleTracks = HashMap<String, Long>()
    /** mpv has opened the file playing (sub-add needs that). */
    @Volatile private var fileLoaded = false
    private var subtitlesFor: String? = null

    private val accountKey get() = AccountKey.of(api?.baseUrl ?: settings.server, me?.account?.id)

    private fun clearSubtitles() { subtitles = emptyList(); subtitleOn = ""; subtitleTracks.clear(); subtitlesFor = null }

    /** The subtitles of [f] (nl, en, tr); the language used last is turned on by itself when this film has it. */
    private suspend fun loadSubtitles(f: Film) {
        clearSubtitles()
        if (f.archive || mode(f) == null) return
        subtitlesFor = f.id
        val list = guard(quiet = true) { a -> if (f.vod != null) a.subtitles(vod = f.vod) else a.subtitles(film = f.id) }
        if (subtitlesFor != f.id || list == null || !list.available) return
        val prefs = settings.subtitleStyle
        subtitles = uk.berrie.tv.data.Subtitles.perLanguage(list.items, prefs.order)
        val auto = uk.berrie.tv.data.Subtitles.choose(list.items, settings.subtitleLang[accountKey], prefs) ?: return
        // a subtitle can only be added to a loaded file
        for (i in 0 until 120) { if (fileLoaded || subtitlesFor != f.id) break; delay(250) }
        if (subtitlesFor == f.id && fileLoaded) showSubtitle(auto, remember = false)
    }

    private fun mode(f: Film): String? = if (f.vod != null) "vod" else if (f.kind == "films") "film" else null

    /** Turns subtitle [item] on (null: off) and remembers the language for this account. */
    fun chooseSubtitle(item: uk.berrie.tv.data.SubtitleItem?) = scope.launch {
        if (item == null) {
            runCatching { mpv?.set("sid", "no") }
            subtitleOn = ""
            updateSettings { it.copy(subtitleLang = it.subtitleLang + (accountKey to uk.berrie.tv.data.Subtitles.OFF)) }
        } else showSubtitle(item, remember = true)
    }

    private suspend fun showSubtitle(item: uk.berrie.tv.data.SubtitleItem, remember: Boolean) {
        val a = api ?: return
        val m = mpv?.takeIf { it.running } ?: return
        try {
            val known = subtitleTracks[item.id]
            if (known != null) m.set("sid", known)
            else {
                // a signed link (no header needed); else the plain URL with the token in the header fields of the film
                val url = runCatching { a.mediaLink(a.subtitlePath(item.id)) }.getOrNull() ?: a.subtitleUrl(item.id)
                m.command("sub-add", url, "select", uk.berrie.tv.data.Subtitles.label(item.lang), item.lang)
                (Mpv.double(m.command("get_property", "sid")))?.toLong()?.let { subtitleTracks[item.id] = it }
            }
            subtitleOn = item.lang
            if (remember) updateSettings { it.copy(subtitleLang = it.subtitleLang + (accountKey to item.lang)) }
        } catch (e: Exception) {
            say(T("Subtitles not available now"))
        }
    }

    /** Settings → Subtitles (§10): kept on this computer; the languages chosen in the player before are forgotten. */
    fun setSubtitlePrefs(f: (uk.berrie.tv.data.SubtitlePrefs) -> uk.berrie.tv.data.SubtitlePrefs) {
        updateSettings { it.copy(subtitleStyle = f(it.subtitleStyle).let { p -> p.copy(order = uk.berrie.tv.data.SubtitleStyle.order(p.order)) }, subtitleLang = emptyMap()) }
        scope.launch { applySubtitleStyle() }
    }

    /** Size, colours and position of the subtitles in mpv (a property this mpv does not know is skipped). */
    private suspend fun applySubtitleStyle() {
        val m = mpv?.takeIf { it.running } ?: return
        for ((k, v) in uk.berrie.tv.data.SubtitleStyle.mpv(settings.subtitleStyle)) runCatching { m.set(k, v) }
    }

    /** The default language for films not playing yet (Details → Subtitles): remembered for this account. */
    fun preferSubtitle(lang: String) = updateSettings { it.copy(subtitleLang = it.subtitleLang + (accountKey to lang)) }
    fun preferredSubtitle(): String = settings.subtitleLang[accountKey] ?: ""

    // reminders (GET/POST/DELETE /reminders): 2 minutes before the start a dialog "Watch / Close"

    var reminders by mutableStateOf<List<uk.berrie.tv.data.ServerReminder>>(emptyList()); private set
    /** False when the server has no /reminders (the Remind me buttons are hidden). */
    var remindersAvailable by mutableStateOf(false); private set
    var reminderDue by mutableStateOf<uk.berrie.tv.data.ServerReminder?>(null)
    private val remindersShown = HashSet<Long>()

    suspend fun refreshReminders() {
        val a = api ?: return
        try {
            val l = a.reminders().items
            remindersAvailable = true
            if (l != reminders) reminders = l
        } catch (e: ApiException) {
            if (e.status == 404 || e.status == 405) remindersAvailable = false
        } catch (_: Exception) { }
    }

    fun hasReminder(programId: Long) = reminders.any { it.programId == programId }

    /** Remind me (or not any more); returns the new state, null when it did not work. */
    suspend fun toggleReminder(programId: Long, title: String, start: Double, end: Double, channelId: Long, channel: String): Boolean? {
        val on = !hasReminder(programId)
        guard { a -> if (on) a.addReminder(programId) else a.deleteReminder(programId); true } ?: return null
        reminders = if (on) reminders + uk.berrie.tv.data.ServerReminder(programId, channelId, channel, title, start, end)
            else reminders.filter { it.programId != programId }
        say(if (on) T("Reminder: 2 minutes before “%s” starts", title) else T("Reminder removed"))
        scope.launch { refreshReminders() }
        return on
    }

    private fun checkReminders() {
        if (reminderDue != null) return
        val due = uk.berrie.tv.data.ReminderLogic.due(reminders, Fmt.now(), remindersShown).firstOrNull() ?: return
        remindersShown += due.programId
        reminderDue = due
        notify(due.title, uk.berrie.tv.data.ReminderLogic.startsText(due, Fmt.now()) + (due.channel.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""))
    }

    /** Programmes of the search and Today: recorded at once (the mark shows straight away). */
    fun recordProgrammeId(programId: Long, title: String, done: (Long) -> Unit = {}) = scope.launch {
        guard { it.record(CreateRecording(programId = programId, timeZone = ZoneId.systemDefault().id)) }?.let { r ->
            done(r.recording.id)
            say(listOf(T("Scheduled: ") + title, r.note).filter { s -> s.isNotBlank() }.joinToString(" · ")); refreshUpcoming()
        }
    }

    // cast: "Play on…" another device of this account, and what others send to this computer

    /** False until the server answered /devices/hello (the Play on… buttons are hidden). */
    var castAvailable by mutableStateOf(false); private set

    val deviceId: String get() = settings.deviceId.ifBlank {
        val id = uk.berrie.tv.data.CastLogic.newDeviceId()
        updateSettings { it.copy(deviceId = id) }
        id
    }

    private fun deviceName(): String {
        val host = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("Computer")
        return "$host (${if (Mpv.isWindows) "Windows" else "Ubuntu"})"
    }

    private suspend fun hello() {
        val a = api ?: return
        castAvailable = try {
            a.hello(uk.berrie.tv.data.DeviceHello(deviceId, deviceName(), "desktop", true, playing?.title ?: "")); true
        } catch (_: Exception) { false }
    }

    suspend fun castDevices(): List<uk.berrie.tv.data.CastDevice> = guard(quiet = true) { it.castDevices(deviceId) } ?: emptyList()

    fun castTo(d: uk.berrie.tv.data.CastDevice, item: uk.berrie.tv.data.CastItem, positionS: Double) = scope.launch {
        guard { it.cast(uk.berrie.tv.data.CastRequest(d.deviceId, item, positionS, fromDeviceId = deviceId)) }?.let { say(T("Playing on %s", d.name)) }
    }

    /** What another device sent to this one: started at once, with "From …". */
    private suspend fun pollCast(): Long {
        val a = api ?: return CastLogic_POLL
        if (!castAvailable) return CastLogic_POLL
        val n = try { a.castNext(deviceId) } catch (e: ApiException) { return if (e.status == 404) 10 * 60_000L else CastLogic_POLL } catch (_: Exception) { return CastLogic_POLL }
        val item = n.item ?: return CastLogic_POLL
        say(T("From ") + n.from.ifBlank { T("another device") })
        playCast(item, n.positionS)
        return CastLogic_POLL
    }

    fun playCast(item: uk.berrie.tv.data.CastItem, pos: Double) {
        mini = false
        when (item.kind) {
            "live" -> item.channelId?.let { id -> groupOf(id)?.let { g -> playLive(g, g.variants.firstOrNull { it.id == id }) } } ?: say(T("This channel is not in your channel list"))
            "film" -> films?.items?.firstOrNull { it.id == item.filmId }?.let { playFilm(it, pos) } ?: say(T("This film is not reachable from here"))
            "provider", "episode" -> {
                val vod = item.vod ?: return
                val show = item.showId?.let { sid -> series?.items?.firstOrNull { it.id == sid } }
                val ep = show?.let { s -> Series.episodes(s).firstOrNull { it.vod == vod } }
                if (show != null && ep != null) playEpisode(show, ep, pos)
                else playFilm(films?.items?.firstOrNull { it.vod == vod } ?: Film(id = "p$vod", kind = "provider", title = "Film", vod = vod), pos, item.showId)
            }
            "recording" -> item.recordingId?.let { id ->
                scope.launch {
                    if (library?.any { it.id == id } != true) refreshLibrary()
                    library?.firstOrNull { it.id == id }?.let { playRecording(it, atS = pos) } ?: say(T("This recording is not here (yet)"))
                }
            }
            "radio" -> stations?.firstOrNull { it.id == item.stationId }?.let { playRadio(it) }
        }
    }

    private fun moreLoops() {
        scope.launch { while (isActive) { if (api != null) hello(); delay(uk.berrie.tv.data.CastLogic.HELLO_EVERY_MS) } }
        scope.launch { delay(3_000); while (isActive) { delay(pollCast()) } }
        scope.launch { while (isActive) { if (api != null) refreshReminders(); delay(5 * 60_000L) } }
        scope.launch { while (isActive) { delay(20_000); checkReminders() } }
    }

    /** What the radio station played before (newest first; empty when the server has no history). */
    suspend fun radioHistory(id: Long): List<uk.berrie.tv.data.RadioSong> = guard(quiet = true) { it.radioHistory(id) }?.items ?: emptyList()

    // --- updates -------------------------------------------------------------------------------------------

    suspend fun checkUpdate(manual: Boolean, atStart: Boolean = true) {
        val a = api ?: return
        val platform = if (Mpv.isWindows) "windows" else "linux"
        val rel = runCatching { a.call(a.request("/desktop/latest?platform=$platform").get().build(), DesktopRelease.serializer()) }.getOrNull()
        if (rel == null || !newer(rel.version, version)) {
            if (manual) say(T("Berrie TV is up to date (%s)", version))
            return
        }
        if (manual || atStart) update = rel
        updateBanner = rel
        // the system notification (notify-send / the tray): once per new version
        if (uk.berrie.tv.data.UpdateNotice.due(rel.version, version, store.settings.updateNotified)) {
            notify(T("New version available"), T("Berrie TV %s is ready to install.", rel.version))
            store.update { it.copy(updateNotified = rel.version) }
        }
    }

    companion object {
        private const val CastLogic_POLL = uk.berrie.tv.data.CastLogic.POLL_EVERY_MS
        /** Today is asked again this often while it is open. */
        const val TODAY_EVERY_MS = 5 * 60_000L
        /** How often to look for a newer version. */
        const val UPDATE_EVERY_MS = 6 * 3600_000L
        /** Seconds before the next episode starts. */
        const val NEXT_COUNTDOWN = 10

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

