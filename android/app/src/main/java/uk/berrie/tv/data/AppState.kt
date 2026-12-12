package uk.berrie.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import uk.berrie.tv.BuildConfig
import java.util.concurrent.TimeUnit

sealed interface SessionState {
    data object Loading : SessionState
    data class SignedOut(val server: String = "", val email: String = "") : SessionState
    data class SignedIn(val me: Me) : SessionState
}

/** Known servers: the Pi and srv01 run the same product with their own accounts. */
val KNOWN_SERVERS = listOf("https://tv.berrie.uk" to "Pi (tv.berrie.uk)", "https://tv2.berrie.uk" to "srv01 (tv2.berrie.uk)")

/**
 * The app's shared state: session, channels, guide, stream status, library and
 * upcoming, kept live with /events while the app is in the foreground.
 */
class AppState(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val sessions = SessionStore(context)

    @Volatile var api: Api? = null
        private set

    /** The download of a video of the Adult section (the Pi fetches it, then the device takes it). */
    data class AdultDownload(val itemId: Long, val title: String, val step: Int, val bytes: Long,
                              val total: Long, val error: String = "")

    private val _adultDownload = MutableStateFlow<AdultDownload?>(null)
    val adultDownload = _adultDownload.asStateFlow()

    /** Forget the download (the dialog is closed). */
    fun clearAdultDownload() { _adultDownload.value = null }

    /**
     * Fetch the video to the Pi and then download it to this device. The job lives here, not in the
     * screen, so it keeps going when you leave the screen. [step] 1 = the Pi fetches it, 2 = the
     * device takes it, -1 = it failed.
     */
    fun startAdultDownload(item: uk.berrie.tv.data.AdultItem) {
        val api = api ?: return
        _adultDownload.value = AdultDownload(item.id, item.title, 1, 0, 0)
        scope.launch {
            try {
                api.adultDownload(item.id)
                var st = api.adultDownloadState(item.id)
                while (st.state == "downloading") {
                    _adultDownload.value = AdultDownload(item.id, item.title, 1, st.bytes, st.total)
                    delay(1500)
                    st = api.adultDownloadState(item.id)
                }
                if (st.state != "done") {
                    _adultDownload.value = AdultDownload(item.id, item.title, -1, st.bytes, st.total,
                        st.error.ifBlank { st.state })
                    say(T("The video could not be fetched: %s", st.error.ifBlank { st.state }))
                    return@launch
                }
                _adultDownload.value = AdultDownload(item.id, item.title, 1, st.bytes, st.total)
                val url = api.mediaLink("/adult/file/${item.id}")
                say(uk.berrie.tv.download.Downloads.startAdult(context, this@AppState, item.id, item.title, url, st.size))
                _adultDownload.value = AdultDownload(item.id, item.title, 2, st.size, st.size)
            } catch (e: Exception) {
                val msg = e.message ?: e::class.java.simpleName
                _adultDownload.value = AdultDownload(item.id, item.title, -1, 0, 0, msg)
                say(T("The video could not be fetched: %s", msg))
            }
        }
    }

    private val _session = MutableStateFlow<SessionState>(SessionState.Loading)
    val session = _session.asStateFlow()

    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    private val _groups = MutableStateFlow<List<ChannelGroup>>(emptyList())
    val groups = _groups.asStateFlow()
    private val _nowNext = MutableStateFlow<Map<Long, NowNext>>(emptyMap())
    val nowNext = _nowNext.asStateFlow()
    private val _status = MutableStateFlow(StreamStatus())
    val status = _status.asStateFlow()
    private val _library = MutableStateFlow<List<Recording>?>(null)
    val library = _library.asStateFlow()
    private val _upcoming = MutableStateFlow<List<Upcoming>?>(null)
    val upcoming = _upcoming.asStateFlow()
    /** Films and the recordings archive on the home server (null until loaded). */
    private val _films = MutableStateFlow<FilmList?>(null)
    val films = _films.asStateFlow()
    /** The radio stations (null until loaded). */
    private val _radio = MutableStateFlow<List<RadioStation>?>(null)
    val radio = _radio.asStateFlow()
    /** Watch time per channel on this device, for "Most watched" in the favourites. */
    private val _series = MutableStateFlow<SeriesList?>(null)
    /** The series (Films → Series); empty when the server has none (or no /series yet). */
    val series = _series.asStateFlow()

    private val _today = MutableStateFlow<Today?>(null)
    val today = _today.asStateFlow()
    private val _continue = MutableStateFlow<List<ContinueItem>?>(null)
    val continueItems = _continue.asStateFlow()
    @Volatile private var todayAt = 0L

    private val _adult = MutableStateFlow(AdultInfo())
    /** The Adult section: shown only when available; unlocked once the PIN was entered in this app session. */
    val adult = _adult.asStateFlow()

    private val _adultShown = MutableStateFlow(false)
    /** Settings -> "Adult section": in memory only, so the section is hidden again whenever the app starts. */
    val adultShown = _adultShown.asStateFlow()

    /** Shows or hides the Adult section (in the menu). Hiding also locks it again (the key is forgotten). */
    fun showAdult(on: Boolean) {
        _adultShown.value = on
        if (!on) {
            api?.adultKey = null
            _adult.value = _adult.value.copy(unlocked = false, categories = emptyList())
        }
    }

    private val _watch = MutableStateFlow<Map<String, Watched>>(emptyMap())
    val watch = _watch.asStateFlow()
    private val _homeOk = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val homeOk = _homeOk.asStateFlow()
    private val _online = MutableStateFlow(true)
    val online = _online.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    /** One-line messages for a snackbar/toast. */
    val message = _message.asStateFlow()

    /** True when the user agreed to share error reports with the server. */
    private val _errorReportsAllowed = MutableStateFlow(false)
    val errorReportsAllowed = _errorReportsAllowed.asStateFlow()
    /** True while the app still has to ask whether to share error reports. */
    private val _askErrorReports = MutableStateFlow(false)
    val askErrorReports = _askErrorReports.asStateFlow()

    val settings: StateFlow<Settings> = sessions.settings.stateIn(scope, SharingStarted.Eagerly, Settings())

    val me get() = (session.value as? SessionState.SignedIn)?.me

    val reminders: StateFlow<List<Reminder>> = sessions.reminders.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Remind me 2 minutes before [p] (kept on the Pi too, when it has /reminders); a second call removes the reminder. Returns the message to show. */
    suspend fun toggleReminder(p: Programme): String {
        val g = groupOf(p.channelId)
        val list = sessions.reminders.first()
        val existing = list.firstOrNull { it.programmeId == p.id }
        return if (existing != null) {
            sessions.setReminders(list - existing)
            uk.berrie.tv.notify.Reminders.unschedule(context, existing)
            launch { guard(quiet = true) { it.deleteReminder(p.id) } }
            T("Reminder removed")
        } else {
            val r = Reminder(p.id, g?.key ?: "", p.start, p.title, g?.name ?: "")
            sessions.setReminders(list + r)
            uk.berrie.tv.notify.Reminders.schedule(context, r)
            launch { guard(quiet = true) { it.addReminder(p.id) } }
            if (isTv(context)) T("A reminder shows 2 minutes before the start")
            else if (uk.berrie.tv.notify.Notify.allowed(context)) T("You get a notification 2 minutes before the start")
            else T("Reminder saved, but notifications are off for Berrie TV in the phone settings")
        }
    }

    /**
     * Ask Berrie's "Remind me": a reminder for [programId] (never removes one). Kept on the Pi; the device's list
     * then follows the Pi's (with the channel to tune to). Returns the message to show.
     */
    suspend fun remindProgramme(programId: Long, title: String, channel: String, start: Double): String {
        if (sessions.reminders.first().any { it.programmeId == programId }) return T("A reminder for “%s” is already set", title)
        val onPi = guard(quiet = true) { it.addReminder(programId) } != null
        if (onPi) refreshReminders()
        if (sessions.reminders.first().none { it.programmeId == programId }) {
            val g = _groups.value.firstOrNull { it.name == channel || it.variants.any { v -> v.name == channel } }
            val r = Reminder(programId, g?.key ?: "", start, title, channel)
            sessions.setReminders(sessions.reminders.first() + r)
            uk.berrie.tv.notify.Reminders.schedule(context, r)
        }
        return T("Berrie TV reminds you 2 minutes before ") + title + T(" starts")
    }

    // --- Ask Berrie (POST /assistant; webOS askView … askBerrie) -------------------------------------------

    private val _askLog = MutableStateFlow<List<AskEntry>>(emptyList())
    /** This profile's conversation with Berrie (the last [Assistant.KEEP]; kept on the device per profile). */
    val askLog = _askLog.asStateFlow()
    private val _askChosen = MutableStateFlow(false)
    /** "Continue" or "Start new" was chosen (or a question asked) since the screen opened. */
    val askChosen = _askChosen.asStateFlow()
    /** The profile whose conversation [askLog] holds (null: not loaded yet). */
    private var askProfile: Long? = null

    /** The Ask screen opens: this profile's conversation from the device; with one, ask Continue / Start new. */
    suspend fun askOpen() {
        val id = sessions.profile.value
        if (askProfile != id) {
            _askLog.value = Assistant.parse(runCatching { sessions.personal(Assistant.STORE) }.getOrNull())
            askProfile = id
        }
        // a question still on its way: carry on with it
        _askChosen.value = _askLog.value.any { it.busy }
    }

    fun askContinue() { _askChosen.value = true }

    /** "Start a new conversation" / "New": the conversation is forgotten (on the device too). */
    fun askNew() {
        _askLog.value = emptyList(); _askChosen.value = true
        val id = sessions.profile.value
        askProfile = id
        scope.launch { runCatching { sessions.setPersonal(Assistant.STORE, null) } }
    }

    /** Asks Berrie [q] with the last answered turns and the profile's language; the answer lands in [askLog]. */
    fun askBerrie(q: String) = scope.launch {
        val text = q.trim()
        if (text.isEmpty()) return@launch
        val id = sessions.profile.value
        if (askProfile != id) {
            // asked before the screen loaded (the voice button): this profile's conversation first
            _askLog.value = Assistant.parse(runCatching { sessions.personal(Assistant.STORE) }.getOrNull())
            askProfile = id
        }
        _askChosen.value = true
        val key = System.nanoTime()
        val req = Assistant.request(text, _askLog.value, _lang.value)
        _askLog.value = Assistant.push(_askLog.value, AskEntry(text, busy = true, key = key))
        val r = attempt { it.assistant(req) }
        if (askProfile != id || sessions.profile.value != id) return@launch      // another profile watches now
        _askLog.value = Assistant.update(_askLog.value, key) { e ->
            r.fold({ Assistant.answered(e, it) }, { Assistant.failed(e, it) })
        }
        runCatching { sessions.setPersonal(Assistant.STORE, Assistant.serialise(_askLog.value)) }
    }

    // --- Berrie picks (GET /taste; webOS loadPicks … pickUndo) ------------------------------------------------

    /** The round of Berrie picks of the profile watching, kept while the app runs. */
    val picks = PicksModel(scope, { api }, { _lang.value }, { say(it) })

    // --- Sport (app/sport.py; webOS loadSport … sportMatchView) -------------------------------------------------
    /** The Sport screen: the day, a table, a match page (kept while the app runs). */
    val sport = SportModel(scope, { api }, { _lang.value }, { say(it) })
    /** "Show scores" of the profile watching (hidden by default, kept per profile). */
    val showScores: StateFlow<Boolean> = sessions.personalFlow("show_scores").map { it == "1" }.stateIn(scope, SharingStarted.Eagerly, false)
    /** Split screen: the layout, the backdrop and the sound of the profile watching (data/Split.kt). */
    val splitPrefs: StateFlow<SplitPrefs> = sessions.personalFlow("split_prefs").map { SplitLogic.decode(it) }.stateIn(scope, SharingStarted.Eagerly, SplitPrefs())
    fun setSplitPrefs(p: SplitPrefs) { launch { sessions.setPersonal("split_prefs", SplitLogic.encode(p)) } }
    fun toggleScores() { val on = !showScores.value; launch { sessions.setPersonal("show_scores", if (on) "1" else null) } }
    /** Followed teams and goal alerts (docs/API_DEC12.md A, B): the goal banner while the app is in the foreground. */
    val follow = SportFollow(scope, { api }, { showScores.value }, { say(it) })
    /** Berrie's pick of the week after "Not for me", and the year in review. */
    val review = ReviewModel(scope, { api }, { _lang.value }, { say(it) })
    /** The remote's TV chosen last on this phone (per profile). */
    val lastRemoteDevice: StateFlow<String?> = sessions.personalFlow("remote_device").stateIn(scope, SharingStarted.Eagerly, null)
    fun setLastRemoteDevice(id: String) { launch { sessions.setPersonal("remote_device", id) } }

    /** Rate after watching (app/ratings.py): what this profile answered already. */
    val ratings = RatingsModel(scope, { api }, { say(it) })

    /** L12: the audio language chosen on a channel is used again next time. */
    fun rememberAudio(channelKey: String, language: String?) = scope.launch {
        sessions.update { s -> s.copy(audioByChannel = if (language.isNullOrBlank()) s.audioByChannel - channelKey else s.audioByChannel + (channelKey to language)) }
    }

    init {
        scope.launch { restore() }
        scope.launch { sessions.settings.collect { _errorReportsAllowed.value = Reports.allowed(it) } }
    }

    // --- family profiles (app/family.py; webOS loadProfiles … blockedByTime) ----------------------------

    private val _profiles = MutableStateFlow<ProfileList?>(null)
    /** GET /profiles: the main profile (id 0) first, then the others; null until loaded (or a server without profiles). */
    val profiles = _profiles.asStateFlow()
    private val _profile = MutableStateFlow<Profile?>(null)
    /** The profile watching on this device; null = the main profile (the account itself, no X-Profile header). */
    val profile = _profile.asStateFlow()
    // the last language on this device, so the first frame is already in it (G6)
    private val langPrefs = context.getSharedPreferences("i18n", Context.MODE_PRIVATE)
    private val _lang = MutableStateFlow(langPrefs.getString("lang", null).let { I18n.lang = it ?: "en"; I18n.lang })
    /** The language of the profile watching: en | nl | tr (G6 shows the UI in it). */
    val lang = _lang.asStateFlow()

    private val themePrefs = context.getSharedPreferences("theme", Context.MODE_PRIVATE)
    private val _theme = MutableStateFlow(Themes.parse(themePrefs.getString("theme", null)))
    /** The TV theme of the profile watching (data/Themes.kt), synced with the server (GET/PUT /theme). */
    val theme = _theme.asStateFlow()

    private suspend fun showTheme(id: String) {
        val t = Themes.parse(id)
        _theme.value = t
        themePrefs.edit().putString("theme", t).apply()
        runCatching { if (sessions.personal("tv_theme") != t) sessions.setPersonal("tv_theme", t) }
    }

    /** The profile's theme: at once from the device and the profile list, then as the server says (another device may have changed it). */
    private suspend fun updateTheme() {
        val stored = runCatching { sessions.personal("tv_theme") }.getOrNull()
        val listed = currentProfile().theme
        showTheme(Themes.current(null, listed, stored))
        val profileAsked = sessions.profile.value
        val server = guard(quiet = true) { it.theme() } ?: return
        if (sessions.profile.value == profileAsked) showTheme(Themes.of(server))
    }

    /** Settings → Theme: shows it at once and keeps it for this profile on the server; back to the old one when that fails. */
    fun chooseTheme(id: String) = scope.launch {
        val was = _theme.value
        val t = Themes.parse(id)
        showTheme(t)
        val a = api ?: return@launch
        runCatching { a.setTheme(t) }.onSuccess { r ->
            val saved = Themes.of(r)
            showTheme(saved)
            val pid = currentProfile().id
            _profiles.value = _profiles.value?.let { l -> l.copy(items = l.items.map { if (it.id == pid) it.copy(theme = saved) else it }) }
            say(T("Theme: ") + Themes.name(saved))
        }.onFailure { showTheme(was); say(T("The theme could not be saved")) }
    }
    private val _timeLeft = MutableStateFlow<Long?>(null)
    /** A kids profile with a daily limit: seconds of TV left today (null: no limit, or not known yet). */
    val timeLeft = _timeLeft.asStateFlow()
    private val _timeUp = MutableStateFlow(false)
    /** True while "Time's up for today" shows: the player and the radio stop. */
    val timeUp = _timeUp.asStateFlow()
    private val _familyAsk = MutableStateFlow<FamilyAsk?>(null)
    /** The family dialog to show ("Who's watching?", edit a profile, the parent PIN). */
    val familyAsk = _familyAsk.asStateFlow()
    /** Set by the player: a video plays now (a kids profile's time counts). */
    @Volatile var videoPlaying = false
    private var usageJob: Job? = null
    private var timeWarned = false

    /** The profile watching, never null: the chosen one or the main profile. */
    fun currentProfile(): Profile = Family.current(_profile.value, _profiles.value, me?.account?.name?.ifBlank { me?.account?.email?.substringBefore('@') } ?: "")
    fun isKid(): Boolean = _profile.value?.kid == true
    fun ask(a: FamilyAsk?) { _familyAsk.value = a }

    /** Uses profile [p] (null: the main one) for the requests and the settings on this device. */
    private fun useProfile(a: Api?, p: Profile?) {
        val id = p?.takeIf { !it.main }?.id ?: 0L
        a?.profileId = id
        sessions.profile.value = id
        _profile.value = p?.takeIf { !it.main }
    }

    /** The profile's language; kept on the device too, so the app starts in it before the server answers. */
    private suspend fun updateLang() {
        val stored = runCatching { sessions.personal("lang") }.getOrNull() ?: ""
        val l = Family.lang(_profile.value, _profiles.value, stored)
        if (l != I18n.lang) { I18n.lang = l; langPrefs.edit().putString("lang", l).apply() }
        _lang.value = l
        if (_profiles.value != null && l != stored) runCatching { sessions.setPersonal("lang", l) }
    }

    /** GET /profiles; [atStart]: ask "Who's watching?" when there are more profiles (not on a kids profile). */
    suspend fun loadProfiles(atStart: Boolean = false) {
        val list = guard(quiet = true) { it.profiles() } ?: return
        _profiles.value = list
        val chosen = _profile.value
        if (chosen != null) {
            val fresh = Family.refreshed(chosen, list)
            if (fresh == null) { applyProfile(null).join(); return }       // deleted elsewhere: the main profile
            if (fresh != chosen) { _profile.value = fresh; runCatching { sessions.saveProfile(fresh) } }
        }
        updateLang()
        updateTheme()
        startUsage()
        if (atStart && Family.askAtStart(_profile.value, list)) _familyAsk.value = FamilyAsk.Who
    }

    /** Another profile on this device ([p] null or id 0: the main one): its own lists and settings, the server answers for it. */
    fun applyProfile(p: Profile?) = scope.launch {
        val a = api ?: return@launch
        uk.berrie.tv.player.RadioPlayer.stop(context)
        useProfile(a, p)
        runCatching { sessions.saveProfile(_profile.value) }
        if (_familyAsk.value == FamilyAsk.Who) _familyAsk.value = null
        _timeLeft.value = null; _timeUp.value = false; timeWarned = false
        showAdult(false)
        _library.value = null; _upcoming.value = null; _films.value = null; _radio.value = null
        _series.value = null; _today.value = null; _continue.value = null; todayAt = 0
        picks.clear(); ratings.clear(); sport.clear(); follow.clear(); review.clear()
        _channels.value = emptyList(); _groups.value = emptyList(); _nowNext.value = emptyMap()
        _watch.value = runCatching { sessions.watch() }.getOrDefault(emptyMap())
        updateLang()
        launch { updateTheme() }
        runCatching { loadCopies(a) }
        say(Family.Text.watchingAs(currentProfile().name))
        refreshAll()
        refreshToday()
        startUsage()
    }

    /** Checks the parent PIN on the server: null when right, else the message (wrong, too many tries). */
    suspend fun checkParentPin(pin: String): String? =
        attempt { it.checkParentPin(pin) }.fold({ null }, { serverText(it.message) ?: T("Wrong PIN") })

    /** Adds ([p] null) or saves a profile; null when it worked, else the message. */
    suspend fun saveProfile(p: Profile?, body: ProfileBody): String? =
        attempt { a -> if (p == null) a.addProfile(body) else a.editProfile(p.id, body) }.fold({
            val kidNoPin = body.kind == "kid" && _profiles.value?.pinSet != true
            say((if (p == null) Family.Text.added(body.name) else Family.Text.saved(body.name)) + if (kidNoPin) Family.Text.SET_PIN_HINT else "")
            loadProfiles(); null
        }, { serverText(it.message) ?: T("Could not save") })

    suspend fun deleteProfile(p: Profile, pin: String): String? =
        attempt { it.deleteProfile(p.id, pin) }.fold({ say(Family.Text.deleted(p.name)); loadProfiles(); null }, { serverText(it.message) ?: T("Could not delete") })

    /** Sets the parent PIN ([old]: the current one, "" when none is set yet); null when it worked. */
    suspend fun setParentPin(pin: String, old: String): String? =
        attempt { it.setParentPin(pin, old) }.fold({
            _profiles.value = (_profiles.value ?: ProfileList()).copy(pinSet = true)
            say(Family.Text.PIN_SET_DONE); null
        }, { serverText(it.message) ?: T("Could not set the PIN") })

    /** Something plays now (video or radio): a kids profile's time counts. */
    fun watchingNow(): Boolean = videoPlaying || uk.berrie.tv.player.RadioPlayer.playing.value

    /** A kids profile with a daily limit: reports every minute while it is open (the seconds played). */
    private fun startUsage() {
        usageJob?.cancel(); usageJob = null
        if (!Family.limited(_profile.value)) { _timeLeft.value = null; return }
        usageJob = scope.launch {
            reportUsage(0)
            while (isActive) {
                delay(Family.REPORT_EVERY_S * 1000L)
                val watching = watchingNow()
                if (watching || foreground) reportUsage(Family.reportSeconds(watching))
            }
        }
    }

    private suspend fun reportUsage(seconds: Int) {
        val p = _profile.value ?: return
        val r = guard(quiet = true) { it.reportUsage(seconds) } ?: return
        if (_profile.value?.id != p.id) return
        _timeLeft.value = r.leftS
        when (Family.usage(r.leftS, watchingNow(), timeWarned)) {
            Family.Usage.WARN -> { timeWarned = true; say(Family.Text.FIVE_MINUTES) }
            Family.Usage.TIME_UP -> timeIsUp()
            Family.Usage.NONE -> {}
        }
    }

    /** The time is up: the radio stops, the player leaves (it watches [timeUp]), "Time's up" shows. */
    fun timeIsUp() {
        uk.berrie.tv.player.RadioPlayer.stop(context)
        _timeUp.value = true
    }

    fun closeTimeUp() { _timeUp.value = false }

    /** True (and "Time's up" shows) when a kids profile may not start playing now. */
    fun blockedByTime(): Boolean {
        if (!Family.blocked(_profile.value, _timeLeft.value)) return false
        timeIsUp()
        return true
    }

    /** [minutes] more today with the parent [pin]; null when it worked, else the message. */
    suspend fun moreTime(pin: String, minutes: Int): String? {
        val p = _profile.value ?: return null
        return attempt { it.extraTime(p.id, pin, minutes) }.fold({
            _timeLeft.value = it.leftS; timeWarned = false; _timeUp.value = false
            say(Family.Text.extraGiven(minutes)); null
        }, { serverText(it.message) ?: T("Could not give more time") })
    }

    /** +[seconds] of watch time for channel [key] (live TV plays), kept on the device; also per hour of the day ("Usually on now"). */
    fun addWatch(key: String, seconds: Double = Favourites.TICK.toDouble()) {
        val now = System.currentTimeMillis() / 1000.0
        val w = Favourites.addWatch(_watch.value, key, seconds, now)
        _watch.value = w
        scope.launch { runCatching { sessions.setWatch(w) } }
        scope.launch {
            runCatching { personalEdit("watch_hours") { TodayFor.addHourWatch(hoursOf(it), key, seconds, now).let { h -> json.encodeToString(hoursSer, h) } } }
        }
    }

    // --- Today for the one watching: last watched, usually on now, new episodes told (per profile) ---

    private val personalLock = Mutex()
    private val recentSer = kotlinx.serialization.serializer<List<RecentItem>>()
    private val hoursSer = kotlinx.serialization.serializer<Map<String, HourWatch>>()
    private val toldSer = kotlinx.serialization.serializer<List<String>>()
    private fun recentOf(text: String?): List<RecentItem> = text?.let { runCatching { json.decodeFromString(recentSer, it) }.getOrNull() } ?: emptyList()
    private fun hoursOf(text: String?): Map<String, HourWatch> = text?.let { runCatching { json.decodeFromString(hoursSer, it) }.getOrNull() } ?: emptyMap()

    /** Changes a personal value of the profile watching (one at a time). */
    private suspend fun personalEdit(name: String, change: (String?) -> String?) = personalLock.withLock {
        sessions.setPersonal(name, change(sessions.personal(name)))
    }

    /** The channels and stations this profile played last, newest first (Today: Last watched). */
    val recent: StateFlow<List<RecentItem>> = sessions.personalFlow("recent").map { recentOf(it) }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    /** This profile's viewing per channel per hour of the day (Today: Usually on now). */
    val watchHours: StateFlow<Map<String, HourWatch>> = sessions.personalFlow("watch_hours").map { hoursOf(it) }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** A live channel ("live", group key) or a radio station ("radio", id) started playing. */
    fun addRecent(kind: String, id: String) = scope.launch {
        runCatching { personalEdit("recent") { json.encodeToString(recentSer, TodayFor.addRecent(recentOf(it), kind, id, System.currentTimeMillis() / 1000.0)) } }
    }

    /** Last watched: empty. */
    fun clearRecent() = scope.launch {
        runCatching { personalEdit("recent") { null } }
        say(T("Last watched is cleared"))
    }

    /** A message once per new episode of a followed show (when Today learns of it), remembered per profile. */
    private suspend fun noticeNewEpisodes(t: Today) {
        if (t.newEpisodes.isEmpty()) return
        var fresh: List<NewEpisodes> = emptyList()
        runCatching {
            personalEdit("told_episodes") { text ->
                val told = text?.let { runCatching { json.decodeFromString(toldSer, it) }.getOrNull() } ?: emptyList()
                val (f, all) = TodayFor.untold(told, t.newEpisodes)
                fresh = f
                if (f.isEmpty()) text else json.encodeToString(toldSer, all)
            }
        }
        TodayFor.newEpisodesText(fresh)?.let { say(it) }
    }

    /** Follow / stop following [show] (PUT/DELETE /series/{id}/follow): new episodes of a followed show come on Today. */
    suspend fun toggleFollow(show: SeriesShow): String {
        val on = !show.following
        return attempt { if (on) it.followSeries(show.id) else it.unfollowSeries(show.id) }.fold(
            onSuccess = {
                _series.value?.let { l -> _series.value = l.copy(items = l.items.map { s -> if (s.id == show.id) s.copy(following = on, newEpisodes = emptyList()) else s }) }
                scope.launch { refreshToday(withContinue = false) }
                TodayFor.followText(on, show.title)
            },
            onFailure = { (if (on) T("Could not follow: %s", serverText(it.message) ?: "") else T("Could not unfollow: %s", serverText(it.message) ?: "")) },
        )
    }

    /** A followed show's page opened: its new episodes are seen (POST /series/{id}/seen); Today again. */
    fun seriesOpened(show: SeriesShow) {
        if (!show.following || show.newEpisodes.isEmpty()) return
        scope.launch { if (guard(quiet = true) { it.seriesSeen(show.id) } != null) refreshToday(withContinue = false) }
    }

    /**
     * The copies of the lists on the device, shown at once before the sync (the guide's
     * "now" only when it is less than 10 minutes old). The copies belong to this account:
     * they are cleared on sign-out and on every sign-in.
     */
    private suspend fun loadCopies(a: Api) {
        val now = System.currentTimeMillis() / 1000.0
        suspend fun <T> copy(name: String, ser: kotlinx.serialization.KSerializer<T>) = withContext(Dispatchers.IO) { a.cached(name, ser) }
        copy("channels", ChannelPage.serializer())?.let { setChannels(it.items) }
        copy("guide_now", NowNextPage.serializer())?.takeIf { now - it.at < 600 }?.let { p -> _nowNext.value = p.items.associateBy { it.channelId } }
        copy("library", Library.serializer())?.let { _library.value = it.items }
        copy("films", FilmList.serializer())?.let { _films.value = it }
        copy("radio", RadioList.serializer())?.let { _radio.value = it.items }
        copy("series", SeriesList.serializer())?.let { _series.value = it }
    }

    private fun setChannels(items: List<Channel>) {
        _channels.value = items
        _groups.value = groupChannels(items)
    }

    /** Shows [msg] (a server's message too: translated when there is a row for it). */
    fun say(msg: String?) { _message.value = msg?.let { T(it) } }

    /** A server's message in the profile's language when it is known. */
    fun serverText(msg: String?): String? = msg?.let { T(it) }

    private suspend fun restore() {
        val saved = runCatching { sessions.load() }.getOrNull()
        if (saved == null) {
            _session.value = SessionState.SignedOut(sessions.lastServer() ?: "", sessions.lastEmail() ?: "")
            return
        }
        val a = Api(saved.server, saved.token, context.cacheDir)
        api = a
        // the profile chosen on this device: its own lists and settings from the start
        useProfile(a, runCatching { sessions.savedProfile() }.getOrNull())
        updateLang()
        _watch.value = runCatching { sessions.watch() }.getOrDefault(emptyMap())
        runCatching { loadCopies(a) }
        try {
            _session.value = SessionState.SignedIn(a.me())
            _online.value = true
        } catch (e: ApiException) {
            if (e.status == 401) {
                signedOut(saved.server, saved.email, T("Signed out: ") + (serverText(e.message) ?: ""))
                return
            }
            _session.value = SessionState.SignedOut(saved.server, saved.email)
            say(e.message)
            return
        } catch (e: Exception) {
            // offline: keep the session, show cached data, retry later
            _online.value = false
            val cached = Me(Account(0, saved.email, "", "viewer"), Viewer(0), Device(0), ServerInfo(publicUrl = saved.server))
            _session.value = SessionState.SignedIn(cached)
            scope.launch { while (isActive && !_online.value) { delay(10_000); retryMe() } }
        }
        refreshAll()
        maybeAskErrorReports()
        loadProfiles(atStart = true)
    }

    private suspend fun retryMe() {
        val a = api ?: return
        runCatching { a.me() }.onSuccess {
            _session.value = SessionState.SignedIn(it); _online.value = true; refreshAll()
            loadProfiles(atStart = _profiles.value == null)
        }
    }

    private suspend fun signedOut(server: String, email: String, why: String? = null) {
        stopEvents()
        sessions.clearToken()
        api?.clearCache()
        api = null
        _library.value = null; _upcoming.value = null; _films.value = null; _radio.value = null
        _series.value = null; _today.value = null; _continue.value = null; _adult.value = AdultInfo(); todayAt = 0
        picks.clear(); ratings.clear(); sport.clear(); follow.clear(); review.clear()
        _channels.value = emptyList(); _groups.value = emptyList(); _nowNext.value = emptyMap()
        usageJob?.cancel(); usageJob = null
        _profiles.value = null; _timeLeft.value = null; _timeUp.value = false; _familyAsk.value = null
        _session.value = SessionState.SignedOut(server, email)
        why?.let { say(it) }
    }

    /** Returns null on success, or the server's error (with viewers for CHOOSE_VIEWER). */
    suspend fun login(server: String, email: String, password: String, viewerId: Long? = null): ApiException? {
        val base = try { Api.normalise(server) } catch (e: Exception) {
            return ApiException(0, "BAD_URL", T("That is not a valid server address"))
        }
        val a = Api(base, null, context.cacheDir)
        val tv = isTv(context)
        val device = (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL).trim()
        return try {
            val r = a.login(LoginRequest(email.trim(), password, device, if (tv) "tv" else "phone", BuildConfig.VERSION_NAME, viewerId))
            a.token = r.token
            a.clearCache()
            sessions.save(SavedSession(base, r.token, email.trim()))
            // a new sign-in starts as the main profile ("Who's watching?" follows when there are more)
            useProfile(a, null)
            runCatching { sessions.saveProfile(null) }
            _watch.value = runCatching { sessions.watch() }.getOrDefault(emptyMap())
            api = a
            // The sign-in screen leaves the composition as soon as the session
            // changes, and that cancels this coroutine: the work after it must
            // not be cut short, or the app shows no channels and no guide.
            withContext(NonCancellable) {
                _session.value = SessionState.SignedIn(a.me())
                _online.value = true
                refreshAll()
                maybeAskErrorReports()
                loadProfiles(atStart = true)
            }
            null
        } catch (e: ApiException) {
            e
        } catch (e: Exception) {
            ApiException(0, "NETWORK", T("Cannot reach %s (%s)", base, e.javaClass.simpleName))
        }
    }

    fun logout() = scope.launch {
        val s = (session.value as? SessionState.SignedIn)?.me
        runCatching { api?.logout() }
        signedOut(api?.baseUrl ?: "", s?.account?.email ?: "")
    }

    /**
     * Runs [block]; a 401 signs the device out, other errors become a message ([quiet]: no
     * message, for a list sync while its copy is on screen).
     */
    suspend fun <T> guard(quiet: Boolean = false, block: suspend (Api) -> T): T? {
        val a = api ?: return null
        return try {
            block(a).also { _online.value = true }
        } catch (e: ApiException) {
            if (e.status == 401) signedOut(a.baseUrl, me?.account?.email ?: "", uk.berrie.tv.data.T("Signed out: ") + (serverText(e.message) ?: ""))
            else if (!quiet) say(e.message)
            null
        } catch (e: java.io.IOException) {
            _online.value = false
            null
        } catch (e: kotlinx.serialization.SerializationException) {
            // a server newer or older than this app: report, never crash
            if (!quiet) say(uk.berrie.tv.data.T("Unexpected answer from the server; is the app up to date?"))
            reportError("server", e.message ?: "Unexpected answer from the server", e.toString())
            null
        }
    }

    /** Like [guard] but hands the error back (for dialogs that show it in place). */
    suspend fun <T> attempt(block: suspend (Api) -> T): Result<T> {
        val a = api ?: return Result.failure(IllegalStateException(uk.berrie.tv.data.T("Not signed in")))
        return try {
            Result.success(block(a))
        } catch (e: ApiException) {
            if (e.status == 401) signedOut(a.baseUrl, me?.account?.email ?: "", uk.berrie.tv.data.T("Signed out: ") + (serverText(e.message) ?: ""))
            Result.failure(e)
        } catch (e: java.io.IOException) {
            Result.failure(ApiException(0, "NETWORK", uk.berrie.tv.data.T("No connection to the server")))
        } catch (e: kotlinx.serialization.SerializationException) {
            Result.failure(ApiException(0, "BAD_RESPONSE", uk.berrie.tv.data.T("Unexpected answer from the server; is the app up to date?")))
        }
    }

    /** A crash saved by TvApp and the other pending reports go to the server, but only
     * when the user agreed to share them. */
    private suspend fun sendReports() {
        val a = api ?: return
        if (sessions.errorReports() != "yes") return
        val f = context.filesDir.resolve(uk.berrie.tv.CRASH_FILE)
        if (f.exists()) {
            runCatching { Reports.queueCrash(context, f.readText()) }
            f.delete()
        }
        runCatching { Reports.send(context, a) }
    }

    /** Keeps an error for the server; nothing is sent without the user's consent. */
    fun reportError(kind: String, message: String, details: String = "", where: String = "") = scope.launch {
        if (sessions.errorReports() != "yes") return@launch
        Reports.queue(context, kind, message, details, where)
    }

    /** The user's answer to "Send error reports automatically?". */
    fun setErrorReports(yes: Boolean) = scope.launch {
        sessions.update { it.copy(errorReports = if (yes) "yes" else "no") }
        _errorReportsAllowed.value = yes
        _askErrorReports.value = false
    }

    /** The app asks once, after the first sign-in. */
    private suspend fun maybeAskErrorReports() {
        _askErrorReports.value = sessions.errorReports().isEmpty()
    }

    fun refreshAll() = scope.launch {
        launch { sendReports() }
        ratings.load()
        lastLists = System.currentTimeMillis()
        listOf(
            async { refreshChannels() }, async { refreshNowNext() }, async { refreshStatus() },
            async { refreshLibrary() }, async { refreshUpcoming() }, async { refreshFilms() }, async { refreshRadio() },
            async { refreshSeries() }, async { refreshAdult() }, async { sendPendingProgress() },
        ).awaitAll()
        refreshReminders()
        probeHome()
    }

    /** The lists that change seldom (channels, library, films, radio): synced by changes, mostly "304". */
    suspend fun refreshLists() {
        lastLists = System.currentTimeMillis()
        listOf(scope.async { refreshChannels() }, scope.async { refreshLibrary() }, scope.async { refreshFilms() }, scope.async { refreshRadio() },
            scope.async { refreshSeries() }).awaitAll()
    }

    // a sync while the copy is on screen fails quietly: the copy stays
    suspend fun refreshChannels() {
        guard(quiet = _groups.value.isNotEmpty()) { it.channels() }?.let { page -> if (page.items != _channels.value) setChannels(page.items) }
    }

    suspend fun refreshNowNext() {
        guard(quiet = true) { it.guideNow() }?.let { p ->
            val m = p.items.associateBy { it.channelId }
            if (m != _nowNext.value) _nowNext.value = m
        }
    }

    suspend fun refreshStatus() { guard { it.status() }?.let { _status.value = it } }
    suspend fun refreshLibrary() { guard(quiet = _library.value != null) { it.library() }?.let { _library.value = it.items } }
    suspend fun refreshFilms() { guard(quiet = _films.value != null) { it.films() }?.let { _films.value = it } }
    suspend fun refreshRadio() { guard(quiet = _radio.value != null) { it.radio() }?.let { _radio.value = it.items } }

    /** The series: a server without /series (yet) gives an empty list, quietly. */
    suspend fun refreshSeries() { guard(quiet = true) { it.series() }?.let { _series.value = it } ?: run { if (_series.value == null) _series.value = SeriesList() } }

    /** Today (and Continue watching with [withContinue]); the page asks when it opens and every [TODAY_EVERY_MS]. */
    suspend fun refreshToday(withContinue: Boolean = true) {
        todayAt = System.currentTimeMillis()
        listOf(
            scope.async {
                if (_today.value == null) {                       // the copy of today on the device
                    guard(quiet = true) { it.todayCached() }?.let { c -> _today.value = c }
                }
                guard(quiet = _today.value != null) { it.today() }.let { t ->
                    if (t != null) { _today.value = t; noticeNewEpisodes(t); guard(quiet = true) { it.saveToday(t) } }
                    else if (_today.value == null) _today.value = Today()
                }
            },
            if (withContinue) scope.async { guard(quiet = true) { it.continueWatching() }.let { c -> if (c != null) _continue.value = c.items else if (_continue.value == null) _continue.value = emptyList() } } else null,
        ).filterNotNull().awaitAll()
    }

    /** Continue watching only (Today shows again, back from the player). */
    suspend fun refreshContinue() {
        guard(quiet = true) { it.continueWatching() }?.let { _continue.value = it.items }
    }

    /** The competitions this person wants to see (the matches of Today): keep them and reload Today. */
    suspend fun setLeagues(ids: List<String>) {
        if (ids.isEmpty()) return
        guard { it.putLeagues(ids) }?.let { r ->
            _today.value = (_today.value ?: Today()).copy(leagues = r)
        }
        refreshToday(withContinue = false)
    }

    /** Due for the 5-minute refresh of Today. */
    fun todayDue() = System.currentTimeMillis() - todayAt >= TODAY_EVERY_MS - 1000

    /** Marks programme [programId] of the Today page as planned/cancelled at once (before the next /today). */
    fun markTodayRecording(programId: Long, rec: ItemRecording?) {
        sport.markRecording(programId, rec)
        val t = _today.value ?: return
        _today.value = t.copy(
            matches = t.matches.map { if (it.programId == programId) it.copy(recording = rec) else it },
            games = t.games?.let { SportLogic.markGames(it, programId, rec) },
            films = t.films.map { if (it.programId == programId) it.copy(recording = rec) else it },
            recordTips = t.recordTips.map { if (it.programId == programId) it.copy(recording = rec) else it },
        )
    }

    suspend fun refreshAdult() {
        guard(quiet = true) { it.adult() }?.let { _adult.value = it }
    }

    /** Unlocks the Adult section with [pin]; null when it worked, else the message. */
    suspend fun unlockAdult(pin: String): String? =
        attempt { it.adultUnlock(pin) }.fold({ refreshAdult(); null }, { serverText(it.message) ?: T("Could not unlock") })

    /** Remembers the progress of a film here too, so "Resume" is offered at once (no reload). */
    fun rememberFilmProgress(id: String, p: FilmProgress) {
        _films.value?.let { _films.value = Films.withProgress(it, id, p) }
        _series.value?.let { _series.value = Series.withProgress(it, id, p) }
    }

    /** Saves where the user is in film [f] (PUT /films/{id}/progress). */
    fun saveFilmProgress(f: Film, positionS: Double, durationS: Double, watched: Boolean) {
        rememberFilmProgress(f.id, FilmProgress(positionS, durationS, if (watched) 1 else 0, System.currentTimeMillis() / 1000.0))
        launch {
            val r = attempt { it.putFilmProgress(f.id, positionS, durationS, watched) }
            // offline (a downloaded film): kept on the device, sent when online again
            if ((r.exceptionOrNull() as? ApiException)?.code == "NETWORK") keepOfflineProgress(f.id, positionS, durationS, watched)
        }
    }

    suspend fun refreshUpcoming() {
        guard { it.upcoming(all = me?.account?.isManager == true) }?.let {
            _upcoming.value = it.items
            if (!isTv(context)) runCatching { uk.berrie.tv.notify.RecordingAlarms.sync(context, it.items, settings.value.notifyStream) }
        }
    }

    fun nowFor(group: ChannelGroup): NowNext? = group.variants.firstNotNullOfOrNull { _nowNext.value[it.id] }

    fun groupOf(channelId: Long): ChannelGroup? = _groups.value.firstOrNull { it.contains(channelId) }
    fun groupByKey(key: String): ChannelGroup? = _groups.value.firstOrNull { it.key == key }

    fun toggleFavorite(g: ChannelGroup) = scope.launch {
        val current = _channels.value.filter { it.favorite }.map { it.id }.toMutableSet()
        val on = !g.favorite
        if (on) current.add(g.pick().id) else current.removeAll(g.ids.toSet())
        guard { it.setFavorites(current.toList()) }?.let { fav ->
            val ids = fav.channelIds.toSet()
            _channels.value = _channels.value.map { it.copy(favorite = it.id in ids) }
            _groups.value = groupChannels(_channels.value)
        }
    }

    fun isMetered(): Boolean =
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    // --- home (srv01) reachability ------------------------------------------

    /** Probes srv01's media service (LAN, then Tailscale) with a 1 s timeout. */
    suspend fun probeHome() {
        val sources = (_library.value ?: emptyList()).flatMap { it.sources } + (_films.value?.items ?: emptyList()).flatMap { it.sources }
        val origins = sources.filter { it.where == "home" }.mapNotNull { origin(it.url) }.distinct()
        if (origins.isEmpty()) return
        val quick = Api.defaultHttp.newBuilder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
        val result = withContext(Dispatchers.IO) {
            origins.associateWith { o ->
                runCatching { quick.newCall(Request.Builder().url("$o/health").build()).execute().use { it.isSuccessful } }.getOrDefault(false)
            }
        }
        _homeOk.value = result
    }

    private fun origin(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    /** Sources in the order to try: home first when reachable (or forced), then this server. */
    fun orderedSources(r: Recording): List<Source> {
        val mode = settings.value.homeMode
        val home = r.sources.filter { it.where == "home" && (mode == "home" || _homeOk.value[origin(it.url)] == true) }
        val server = r.sources.filter { uk.berrie.tv.data.SourceLogic.onServer(it.where) }
        return when (mode) {
            "server" -> server.ifEmpty { home }
            else -> home + server
        }
    }

    /**
     * A film's sources to try: a provider film through this server (/vod, with Range);
     * else the home ones that answered the probe (or all, with "always home").
     */
    fun orderedSources(f: Film): List<Source> {
        if (f.provider || f.vod != null) return Films.vodSource(f, api)
        val mode = settings.value.homeMode
        return f.sources.filter { it.where == "home" && (mode == "home" || _homeOk.value[origin(it.url)] == true) }
    }

    /** A film's poster from a home address that answered the probe (null: none, show the gradient card). */
    fun posterOf(f: Film, homeOk: Map<String, Boolean> = _homeOk.value): String? =
        Films.posterUrl(f, homeOk, settings.value.homeMode == "home")

    // --- live updates (/events) ---------------------------------------------

    private var events: EventSource? = null
    private var eventsJob: Job? = null
    private var foreground = false
    private var syncJob: Job? = null
    @Volatile private var lastLists = 0L

    /** True while an activity of the app shows (the background checks leave the goals to the banner then). */
    val inForeground: Boolean get() = foreground

    fun onForeground() {
        foreground = true
        startSync()
        startCast()
        follow.start()
        if (isTv(context)) startRemote()
        if (api != null && session.value is SessionState.SignedIn) {
            startEvents()
            scope.launch { refreshStatus(); refreshNowNext() }
            // back in the foreground: the lists may have changed meanwhile
            if (lastLists > 0) scope.launch { refreshLists(); refreshReminders(); sendPendingProgress() }
        }
    }

    fun onBackground() {
        foreground = false
        castJob?.cancel(); castJob = null
        follow.stop()
        remoteJob?.cancel(); remoteJob = null
        stopEvents()
        syncJob?.cancel(); syncJob = null
    }

    /** While in the foreground: the guide's "now" every 60 s, the other lists every 15 min. */
    private fun startSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            while (isActive && foreground) {
                delay(60_000)
                if (api == null || session.value !is SessionState.SignedIn) continue
                refreshNowNext()
                if (System.currentTimeMillis() - lastLists >= 15 * 60_000L) refreshLists()
            }
        }
    }

    private fun startEvents() {
        if (eventsJob?.isActive == true) return
        eventsJob = scope.launch {
            while (isActive && foreground) {
                val a = api ?: break
                val connected = MutableStateFlow(true)
                val req = a.request("/events").header("Accept", "text/event-stream").build()
                events = EventSources.createFactory(Api.streamingHttp).newEventSource(req, object : EventSourceListener() {
                    override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                        scope.launch {
                            when (type) {
                                "status" -> runCatching { json.decodeFromString<StreamStatus>(data) }.onSuccess { _status.value = it }
                                "library" -> refreshLibrary()
                                "upcoming" -> refreshUpcoming()
                            }
                        }
                    }
                    override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                        if (response?.code == 401) scope.launch { guard { it.me() } }
                        connected.value = false
                    }
                    override fun onClosed(eventSource: EventSource) { connected.value = false }
                })
                // while connected: wait (now/next is synced by startSync); otherwise poll status and reconnect
                while (isActive && connected.value) delay(5_000)
                events?.cancel()
                refreshStatus()
                delay(5_000)
            }
        }
    }

    private fun stopEvents() {
        eventsJob?.cancel(); eventsJob = null
        events?.cancel(); events = null
    }

    fun launch(block: suspend CoroutineScope.() -> Unit) = scope.launch(block = block)

    /** The radio station playing is remembered (Today's radio row starts with the last one). */
    private val stationWatch = scope.launch {
        uk.berrie.tv.player.RadioPlayer.station.collect { st ->
            if (st != null) addRecent("radio", st.id.toString())
            if (st != null && st.id != settings.value.lastStationId) runCatching { sessions.update { it.copy(lastStationId = st.id) } }
        }
    }

    /** The season chosen on a show's page (remembered per show). */
    fun rememberSeason(showId: String, season: Int) = scope.launch {
        runCatching { sessions.update { it.copy(seriesSeasons = it.seriesSeasons + (showId to season)) } }
    }


    // --- more features (docs/MORE-FEATURES.md): reminders, cast, subtitles, offline progress ---

    /**
     * The reminders kept on the Pi (per viewer): when the server has /reminders, the device's list
     * follows it (so a reminder set on the TV rings on the phone too); without it, only the device's.
     */
    suspend fun refreshReminders() {
        val list = guard(quiet = true) { it.reminders() }?.items ?: return
        val local = sessions.reminders.first()
        val wanted = list.map { r -> Reminder(r.programId, groupOf(r.channelId)?.key ?: local.firstOrNull { it.programmeId == r.programId }?.channelKey ?: "",
            r.start, r.title, r.channel.ifBlank { groupOf(r.channelId)?.name ?: "" }) }
        if (wanted == local) return
        local.filter { l -> wanted.none { it.programmeId == l.programmeId } }.forEach { uk.berrie.tv.notify.Reminders.unschedule(context, it) }
        sessions.setReminders(wanted)
        if (!isTv(context)) wanted.forEach { uk.berrie.tv.notify.Reminders.schedule(context, it) }
    }

    private val _reminderDue = MutableStateFlow<Reminder?>(null)
    /** Android TV: the reminder to show as a dialog now ("Starts in 2 min — Watch / Close"). */
    val reminderDue = _reminderDue.asStateFlow()
    private val remindersShown = HashSet<Long>()
    fun closeReminder() { _reminderDue.value = null }

    private suspend fun checkReminders() {
        if (!isTv(context) || _reminderDue.value != null) return
        val list = sessions.reminders.first()
        val due = ReminderLogic.due(list.map { ServerReminder(it.programmeId, 0, it.channel, it.title, it.start) }, System.currentTimeMillis() / 1000.0, remindersShown)
            .firstOrNull() ?: return
        remindersShown += due.programId
        _reminderDue.value = list.firstOrNull { it.programmeId == due.programId }
    }

    /** This device for Play on… (null until read). */
    @Volatile var deviceId: String? = null
        private set
    private val _castIncoming = MutableStateFlow<CastNext?>(null)
    /** Something another device sent to play here (handled by [uk.berrie.tv.ui.common.CastPlay]). */
    val castIncoming = _castIncoming.asStateFlow()
    fun castHandled() { _castIncoming.value = null }
    /** Play on…: what another device sent here starts at once (declared after [_castIncoming]: init order). */
    @Suppress("unused")
    private val castWatch = scope.launch {
        _castIncoming.collect { n -> if (n != null) { castHandled(); uk.berrie.tv.ui.common.CastPlay.play(context, this@AppState, n) } }
    }
    private var castJob: Job? = null
    /** What the player shows now ("" when nothing): sent with the hello, shown in the others' Play on… list. */
    @Volatile var playingNow: String = ""

    private fun deviceName() = (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL).trim()

    /** While the app is open: "I can play" every minute, and every 4 s: is there something for me? */
    private fun startCast() {
        if (castJob?.isActive == true) return
        castJob = scope.launch {
            val id = runCatching { sessions.deviceId() }.getOrNull() ?: return@launch
            deviceId = id
            var helloAt = 0L
            var supported = false
            var tick = 0
            while (isActive && foreground) {
                if (api != null && session.value is SessionState.SignedIn) {
                    if (System.currentTimeMillis() - helloAt >= CastLogic.HELLO_EVERY_MS) {
                        helloAt = System.currentTimeMillis()
                        supported = guard(quiet = true) { it.hello(DeviceHello(id, deviceName(), if (isTv(context)) "androidtv" else "phone", true, playingNow)) } != null
                    }
                    // a server without /cast: nothing to ask
                    if (supported) guard(quiet = true) { it.castNext(id) }?.takeIf { it.item != null }?.let { _castIncoming.value = it }
                    if (tick++ % 5 == 0) checkReminders()
                }
                delay(CastLogic.POLL_EVERY_MS)
            }
        }
    }

    private var remoteJob: Job? = null

    /**
     * Android TV as a remote target (docs/API_DEC12.md E): one long poll of GET /remote/next open while the app is in
     * the foreground; each command's keys are pressed in the activity on screen, ~80 ms apart, then its text.
     */
    private fun startRemote() {
        if (remoteJob?.isActive == true) return
        remoteJob = scope.launch {
            val id = runCatching { sessions.deviceId() }.getOrNull() ?: return@launch
            deviceId = id
            while (isActive && foreground) {
                val a = api
                if (a == null || session.value !is SessionState.SignedIn) { delay(RemoteLogic.ERROR_PAUSE_MS); continue }
                val cmd = try { a.remoteNext(id, deviceName(), "androidtv") }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { null }
                if (cmd == null) { delay(RemoteLogic.ERROR_PAUSE_MS); continue }
                if (!cmd.empty) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { uk.berrie.tv.remote.RemoteTarget.run(context, cmd) }
            }
        }
    }

    /** The phone's remote: the TVs online now (empty when none, or an older server). */
    suspend fun remoteDevices(): List<RemoteDevice> = guard(quiet = true) { it.remoteDevices().items } ?: emptyList()

    /** The phone's remote: one key press or the text to [device]; null when sent, else the message to show. */
    suspend fun remoteSend(device: RemoteDevice, keys: List<String>, text: String? = null): String? {
        if (deviceId == null) deviceId = runCatching { sessions.deviceId() }.getOrNull()
        return try {
            api?.remoteSend(RemoteSend(device.deviceId, keys, text, deviceId)) ?: return T("Not signed in")
            null
        } catch (e: ApiException) {
            if (e.status == 404) T("The TV is not open") else e.message
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    /** The other devices of this account that can play (empty when the server has no /devices/hello yet). */
    suspend fun castDevices(): List<CastDevice> {
        val id = deviceId ?: runCatching { sessions.deviceId() }.getOrNull()?.also { deviceId = it } ?: return emptyList()
        return guard(quiet = true) { it.castDevices(id) } ?: emptyList()
    }

    /** Sends [item] to [device] (at [positionS]); returns the message to show. */
    suspend fun castTo(device: CastDevice, item: CastItem, positionS: Double = 0.0): String {
        if (deviceId == null) deviceId = runCatching { sessions.deviceId() }.getOrNull()
        return attempt { it.cast(CastRequest(device.deviceId, item, positionS, fromDeviceId = deviceId)) }
            .fold({
                // voice (§11) plays on the device cast to last
                runCatching { sessions.update { s -> s.copy(lastCastDevice = device.deviceId) } }
                T("Playing on ") + device.name
            }, { T("Could not send it to %s: %s", device.name, serverText(it.message) ?: "") })
    }

    /** The key of the subtitle language memory: per account on this device. */
    fun subtitleAccount(): String = "${api?.baseUrl ?: ""}|${me?.account?.id ?: 0}"
    suspend fun subtitleLang(): String? = sessions.subtitleLang(subtitleAccount())
    fun setSubtitleLang(lang: String) = scope.launch { runCatching { sessions.setSubtitleLang(subtitleAccount(), lang) } }

    /** Settings → Subtitles (§10): saved on this device; the languages chosen in the player before are forgotten. */
    fun setSubtitlePrefs(f: (SubtitlePrefs) -> SubtitlePrefs) = scope.launch {
        runCatching {
            sessions.update { it.copy(subtitles = f(it.subtitles)) }
            sessions.clearSubtitleLangs()
        }
    }

    /** Progress of a downloaded film/recording watched offline: kept here, sent when online again. */
    fun keepOfflineProgress(key: String, positionS: Double, durationS: Double, watched: Boolean) = scope.launch {
        val p = DownloadLogic.PendingProgress(key, positionS, durationS, watched, System.currentTimeMillis() / 1000.0)
        runCatching { sessions.setPendingProgress(DownloadLogic.merge(sessions.pendingProgress(), p)) }
    }

    /** Sends the progress kept offline ("p123"/film id: /films/<id>/progress, "r45": /progress/45). */
    private suspend fun sendPendingProgress() {
        val list = runCatching { sessions.pendingProgress() }.getOrDefault(emptyList())
        if (list.isEmpty()) return
        val left = list.filter { p ->
            val sent = guard(quiet = true) { a ->
                if (p.key.startsWith("r:")) a.saveProgress(p.key.removePrefix("r:").toLong(), ProgressBody(p.positionS, 0, p.durationS, p.watched))
                else a.putFilmProgress(p.key, p.positionS, p.durationS, p.watched)
            }
            sent == null
        }
        runCatching { sessions.setPendingProgress(left) }
    }

    companion object {
        /** Today is asked again this often while it is open. */
        const val TODAY_EVERY_MS = 5 * 60_000L
        fun isTv(context: Context): Boolean =
            context.packageManager.hasSystemFeature("android.software.leanback")
        const val TAG = "Berrie TV"
        fun log(msg: String) = Log.d(TAG, msg)
    }
}
