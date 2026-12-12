package uk.berrie.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; encodeDefaults = false }

/** An error answer from the server: show [message] to the user as is. */
class ApiException(
    val status: Int,
    val code: String,
    override val message: String,
    val viewers: List<Viewer> = emptyList(),
) : IOException(message)

private val JSON_TYPE = "application/json".toMediaType()

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/**
 * Client for /api/app/v1. [baseUrl] is the server's public URL
 * (e.g. https://tv.berrie.uk); [token] is the device token (never logged).
 */
class Api(
    val baseUrl: String,
    @Volatile var token: String?,
    private val cacheDir: File,
    val http: OkHttpClient = defaultHttp,
) {
    val apiRoot = baseUrl.trimEnd('/') + "/api/app/v1"

    companion object {
        val defaultHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /** The remote's long poll (GET /remote/next?wait=25): the read waits the poll and 10 s more. */
        val longPollHttp: OkHttpClient by lazy { defaultHttp.newBuilder().readTimeout(RemoteLogic.WAIT_S + 10L, TimeUnit.SECONDS).build() }

        /** Long-lived connections (/events). */
        val streamingHttp: OkHttpClient = defaultHttp.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()

        /** For a value in a URL path: a space is %20 ("+" is a plus there; the server gave 404 for "super+lig"). */
        fun encPath(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        fun sportTablePath(league: String) = "/sport/table/" + encPath(league)

        fun normalise(url: String): String {
            var u = url.trim().trimEnd('/')
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u.toHttpUrl().toString().trimEnd('/')
        }
    }

    /** True for URLs on this server's App API: only those get the token. */
    fun ownsUrl(url: String) = url.startsWith("$apiRoot/")

    /**
     * The key of the unlocked Adult section (POST /adult/unlock), kept in memory only: for this app
     * session. Sent as [ADULT_KEY_HEADER] with every /adult request (and by the player for the stream).
     */
    @Volatile var adultKey: String? = null

    /**
     * The family profile watching (GET /profiles; 0 = the main profile, the account itself). Any other
     * goes as [PROFILE_HEADER] with every request, and has its own copies of the lists on the device.
     */
    @Volatile var profileId: Long = 0

    fun request(path: String): Request.Builder {
        val b = Request.Builder().url(apiRoot + path).header("Accept", "application/json")
        token?.let { b.header("Authorization", "Bearer $it") }
        profileHeader(profileId)?.let { b.header(PROFILE_HEADER, it) }
        // the Adult key goes with every request of that section, also when it is asked for
        // through another path ("/media-link?path=/adult/file/...", the path is encoded there)
        val decoded = java.net.URLDecoder.decode(path, "UTF-8")
        if (path.startsWith("/adult") || decoded.startsWith("/adult/") || decoded.contains("/adult/")) {
            adultKey?.let { b.header(ADULT_KEY_HEADER, it) }
        }
        return b
    }

    /** The headers a player sends for [url] of this server (the token, and the Adult key for /adult). */
    fun mediaHeaders(url: String): Map<String, String> {
        if (!ownsUrl(url)) return emptyMap()
        val h = LinkedHashMap<String, String>()
        token?.let { h["Authorization"] = "Bearer $it" }
        if (url.startsWith("$apiRoot/adult/")) adultKey?.let { h[ADULT_KEY_HEADER] = it }
        return h
    }

    /** The copies of the lists of this profile: the main profile's in api/, another's in api/p<id>/. */
    private fun cacheRoot(): File = profileCacheDir(File(cacheDir, "api"), profileId)

    private suspend fun execute(req: Request): Response = withContext(Dispatchers.IO) { http.newCall(req).await() }

    private fun fail(resp: Response, body: String): Nothing {
        val err = runCatching { json.decodeFromString<ApiErrorBody>(body).error }.getOrNull()
        throw ApiException(resp.code, err?.code ?: "HTTP_${resp.code}",
            err?.message?.let { T(it) } ?: (T("The server answered ") + resp.code), err?.viewers ?: emptyList())
    }

    /**
     * The whole exchange runs off the calling thread, closing the answer too:
     * closing an https response writes to the socket, and on the main thread
     * Android throws NetworkOnMainThreadException for it.
     */
    suspend fun <T> call(req: Request, ser: KSerializer<T>, client: OkHttpClient = http): T = withContext(Dispatchers.IO) {
        client.newCall(req).await().use { resp ->
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) fail(resp, body)
            json.decodeFromString(ser, body)
        }
    }

    suspend fun callNoBody(req: Request): Unit = withContext(Dispatchers.IO) {
        http.newCall(req).await().use { resp ->
            if (!resp.isSuccessful) fail(resp, resp.body?.string() ?: "")
        }
    }

    suspend inline fun <reified T> get(path: String): T = call(request(path).get().build(), serializer())

    suspend inline fun <reified B, reified T> send(method: String, path: String, body: B): T =
        call(request(path).method(method, bodyOf(body)).build(), serializer())

    inline fun <reified B> bodyOf(body: B) = json.encodeToString(serializer<B>(), body).toRequestBody(JSON_TYPE_PUBLIC)

    /**
     * GET with an ETag cache on disk: the last copy is returned at once when the
     * server answers 304, and also when the network fails (offline start).
     */
    suspend fun <T> getCached(path: String, name: String, ser: KSerializer<T>, offlineOk: Boolean = true): T {
        val dir = cacheRoot().apply { mkdirs() }
        val bodyFile = File(dir, "$name.json")
        val tagFile = File(dir, "$name.etag")
        val b = request(path).get()
        if (bodyFile.exists() && tagFile.exists()) b.header("If-None-Match", tagFile.readText())
        val resp = try {
            execute(b.build())
        } catch (e: IOException) {
            if (offlineOk && bodyFile.exists()) return json.decodeFromString(ser, bodyFile.readText())
            throw e
        }
        // the answer is read and closed off the calling thread (see call)
        return withContext(Dispatchers.IO) {
            resp.use {
                if (it.code == 304 && bodyFile.exists()) return@withContext json.decodeFromString(ser, bodyFile.readText())
                val text = it.body?.string() ?: ""
                if (!it.isSuccessful) fail(it, text)
                bodyFile.writeText(text)
                it.header("ETag")?.let { tag -> tagFile.writeText(tag) } ?: tagFile.delete()
                json.decodeFromString(ser, text)
            }
        }
    }

    /**
     * GET of a list kept on the device and synced by changes: the server answers 304, or only the
     * changed items ({"delta": true, changed, removed, order}), or the whole list. The copy is
     * shown when the network fails. [idKey] is the field that names an item.
     */
    suspend fun <T> getSynced(path: String, name: String, ser: KSerializer<T>, idKey: String = "id"): T {
        val dir = cacheRoot().apply { mkdirs() }
        val bodyFile = File(dir, "$name.json")
        val tagFile = File(dir, "$name.etag")
        val have = bodyFile.exists() && tagFile.exists()
        val b = request(if (have) path + (if ('?' in path) "&" else "?") + "delta=1" else path).get()
        if (have) b.header("If-None-Match", tagFile.readText())
        val resp = try {
            execute(b.build())
        } catch (e: IOException) {
            if (bodyFile.exists()) return json.decodeFromString(ser, bodyFile.readText())
            throw e
        }
        val full: String? = withContext(Dispatchers.IO) {
            resp.use {
                if (it.code == 304 && bodyFile.exists()) return@withContext bodyFile.readText()
                val text = it.body?.string() ?: ""
                if (!it.isSuccessful) fail(it, text)
                val merged = Delta.apply(if (bodyFile.exists()) bodyFile.readText() else null, text, idKey)
                    ?: return@withContext null
                bodyFile.writeText(merged)
                it.header("ETag")?.let { tag -> tagFile.writeText(tag) } ?: tagFile.delete()
                merged
            }
        }
        if (full == null) {          // the copy misses an item: fetch the whole list once
            tagFile.delete(); bodyFile.delete()
            return getSynced(path, name, ser, idKey)
        }
        return json.decodeFromString(ser, full)
    }

    /** The copy on the device of list [name] (null when there is none), to show before the sync. */
    fun <T> cached(name: String, ser: KSerializer<T>): T? = runCatching {
        File(cacheRoot(), "$name.json").takeIf { it.exists() }?.readText()?.let { json.decodeFromString(ser, it) }
    }.getOrNull()

    /** Forgets the copies of every profile (a sign-in, another viewer). */
    fun clearCache() = File(cacheDir, "api").deleteRecursively()

    // --- endpoints -----------------------------------------------------------

    suspend fun login(body: LoginRequest): LoginResponse = send("POST", "/login", body)
    suspend fun logout() = callNoBody(request("/logout").post(ByteArray(0).toRequestBody()).build())
    suspend fun me(): Me = get("/me")
    /** The theme of the profile watching (X-Profile), and choosing it (no PIN: a kid may pick their own colours). */
    suspend fun theme(): ThemeReply = get("/theme")
    suspend fun setTheme(id: String): ThemeReply = send("PUT", "/theme", Themes.body(id))
    suspend fun reportCrash(report: String) = callNoBody(request("/crash").post(bodyOf(CrashReport(report))).build())
    suspend fun reportErrors(items: List<ErrorReport>) = callNoBody(request("/errors").post(bodyOf(ErrorReports(items))).build())
    suspend fun viewers(): ViewerList = get("/viewers")
    suspend fun switchViewer(id: Long): Map<String, Viewer> = send("PUT", "/me/viewer", ViewerChoice(id))
    suspend fun devices(): DeviceList = get("/devices")
    suspend fun deleteDevice(id: Long) = callNoBody(request("/devices/$id").delete().build())

    suspend fun channels(): ChannelPage = getSynced("/channels?limit=5000", "channels", serializer())
    suspend fun setFavorites(ids: List<Long>): Favorites = send("PUT", "/favorites", Favorites(ids))
    suspend fun guide(from: Double, to: Double, channelIds: List<Long>? = null): GuidePage {
        val ids = channelIds?.joinToString(",")?.let { "&channel_ids=$it" } ?: ""
        // one cache file per channel set and time window (ids hashed: a prefix of the list could collide)
        val set = channelIds?.sorted()?.let { "${it.size}x" + Integer.toHexString(it.joinToString(",").hashCode()) } ?: "all"
        val name = "guide_${set}_${from.toLong() / 60}_${to.toLong() / 60}"
        return getCached("/guide?from=${from.toLong()}&to=${to.toLong()}$ids", name, serializer())
    }
    suspend fun guideNow(): NowNextPage = getSynced("/guide/now", "guide_now", serializer(), "channel_id")
    suspend fun search(q: String): ProgrammeList =
        get("/guide/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"))

    suspend fun status(): StreamStatus = get("/status")
    /** docs/API_SPLIT.md: the provider streams open now and how many are free. */
    suspend fun streamsStatus(): StreamsStatus = get("/streams/status")
    suspend fun library(): Library = getSynced("/library", "library", serializer())
    suspend fun upcoming(all: Boolean = false): UpcomingList = get("/upcoming" + if (all) "?all=1" else "")
    suspend fun record(body: CreateRecording): CreatedRecording = send("POST", "/recordings", body)
    suspend fun editRecording(id: Long, body: PatchRecording): NoteResult = send("PATCH", "/recordings/$id", body)
    suspend fun cancel(id: Long) = callNoBody(request("/recordings/$id/cancel").post(ByteArray(0).toRequestBody()).build())
    suspend fun deleteRecording(id: Long) = callNoBody(request("/recordings/$id").delete().build())
    suspend fun saveProgress(id: Long, body: ProgressBody) {
        callNoBody(request("/progress/$id").put(bodyOf(body)).build())
    }
    /** Films and the recordings archive on the home server. */
    suspend fun films(): FilmList = getSynced("/films", "films", serializer())
    suspend fun putFilmProgress(id: String, positionS: Double, durationS: Double, watched: Boolean) {
        callNoBody(request("/films/$id/progress").put(bodyOf(FilmProgressBody(positionS, durationS, watched))).build())
    }

    /** The radio stations (Admin → Radio on the website) and what one plays now. */
    suspend fun radio(): RadioList = getSynced("/radio", "radio", serializer())
    suspend fun radioNow(id: Long): RadioNow = get("/radio/$id/now")
    /** Record the station (the Pi takes the stream, the song is in the title).
     *  An [end] of 0 means: keep recording until the user stops it. */
    suspend fun radioRecord(id: Long, start: Double, end: Double = 0.0): RadioRecording =
        send("POST", "/radio/$id/record", RadioRecordBody(start, end))
    /** End a running recording now and keep the file. */
    suspend fun stopRecording(id: Long): StopRecording =
        send("POST", "/recordings/$id/stop", NoteResult())
    suspend fun radioRelay(id: Long): RadioRelay = get("/radio/$id/relay")
    /** A path of this server ("/api/app/v1/...") as a full URL. */
    fun absolute(path: String) = baseUrl.trimEnd('/') + path

    /** Radio pause & rewind (app/radio_shift.py): where live is in this device's buffer ([vizUrl]: RadioShift.vizUrl). */
    suspend fun radioPos(vizUrl: String): RadioPos =
        call(Request.Builder().url("$vizUrl&pos=1").header("Cache-Control", "no-store").get().build(), serializer())

    /** The buffer (and its meter) on the Pi can go: the radio stopped or changed station. */
    suspend fun radioEnd(vizUrl: String) =
        callNoBody(Request.Builder().url("$vizUrl&stop=1&end=1").header("Cache-Control", "no-store").get().build())

    /** GET /lyrics?title=Artist - Title (app/lyrics.py: LRCLIB, kept on the Pi). */
    suspend fun lyrics(title: String): Lyrics = get("/lyrics?title=" + enc(title))

    suspend fun rules(): RuleList = get("/autorecord/rules")
    suspend fun patchRule(id: Long, body: RulePatch) {
        callNoBody(request("/autorecord/rules/$id").patch(bodyOf(body)).build())
    }
    suspend fun skip(ruleId: Long, key: String, undo: Boolean = false) {
        callNoBody(request(if (undo) "/autorecord/unskip" else "/autorecord/skip").post(bodyOf(SkipBody(ruleId, key))).build())
    }
    suspend fun runPlanner() = callNoBody(request("/autorecord/run").post(ByteArray(0).toRequestBody()).build())
    suspend fun system(): SystemInfo = get("/system")
    suspend fun latestApp(): AppRelease = get("/app/latest")

    /** The films that fit with this one (shown when a film ends): GET /suggestions?title=&year=. */
    suspend fun suggestions(title: String, year: String): SuggestionList =
        get("/suggestions?title=" + enc(title) + "&year=" + enc(year))

    // --- Today, Series, Continue watching (docs/TODAY-SERIES.md) ---
    /** The Today page (no delta): ask when Today opens and every 5 minutes while it is open. */
    suspend fun today(): Today = get("/today")

    /** The Today page of today on the device: the app shows it at once (the server can be slow). */
    suspend fun todayCached(): Today? = withContext(Dispatchers.IO) {
        val f = todayFile()
        if (!f.exists()) return@withContext null
        runCatching { json.decodeFromString<Today>(f.readText()) }.getOrNull()
    }

    /** Keeps the Today page on the device (per day). */
    suspend fun saveToday(t: Today) = withContext(Dispatchers.IO) {
        runCatching {
            val f = todayFile()
            f.parentFile?.mkdirs()
            f.writeText(json.encodeToString(Today.serializer(), t))
        }
        Unit
    }

    private fun todayFile(): File = File(File(cacheDir, "today"), "today-${java.time.LocalDate.now()}.json")
    /** The series (provider episodes grouped by show), synced by changes like /films. */
    suspend fun series(): SeriesList = getSynced("/series", "series", serializer())
    /** Follow a series (new episodes come on Today) / stop following / its new episodes are seen (app/follow.py). */
    suspend fun followSeries(id: String) = callNoBody(request("/series/" + encPath(id) + "/follow").put(ByteArray(0).toRequestBody()).build())
    suspend fun unfollowSeries(id: String) = callNoBody(request("/series/" + encPath(id) + "/follow").delete().build())
    suspend fun seriesSeen(id: String) = callNoBody(request("/series/" + encPath(id) + "/seen").post(ByteArray(0).toRequestBody()).build())
    /** The last 20 things this account started and did not finish, newest first. */
    suspend fun continueWatching(): ContinueList = get("/continue")
    /** The competitions this person wants to see (the matches of Today). */
    suspend fun leagues(): Leagues = get("/leagues")
    /** Sport (app/sport.py): the matches of a day per league ([date] null: today), the table, a match. */
    suspend fun sportDay(date: String?, all: Boolean): SportDay =
        get("/sport/day?" + (if (date != null) "date=" + enc(date) + "&" else "") + "all=" + (if (all) "1" else "0"))
    suspend fun sportTable(league: String): SportTable = get(sportTablePath(league))
    /** [reveal] false: the page without ending a spoiler (the info panel next to the player, prefetching). */
    suspend fun sportMatch(id: String, lang: String, reveal: Boolean = true): SportMatch =
        get("/sport/match/" + encPath(id) + "?lang=" + enc(lang) + if (reveal) "" else "&reveal=0")
    /** docs/API_DEC12.md A/B: the goals after [since] (null: only the server's time is wanted), the followed teams. */
    suspend fun sportGoals(since: Double?): GoalList = get("/sport/goals" + if (since != null && since > 0) "?since=" + since else "")
    suspend fun sportPrefs(): SportPrefs = get("/sport/prefs")
    suspend fun putSportPrefs(body: SportPrefsBody): SportPrefs = send("PUT", "/sport/prefs", body)
    suspend fun sportTeams(q: String): TeamHits = get("/sport/teams/search?q=" + enc(q))
    /** docs/API_DEC12_PICK_REVIEW.md: Berrie's pick of the week, "Not for me", the year in review. */
    suspend fun weeklyPick(lang: String): WeeklyPick = get("/weekly-pick?lang=" + enc(lang))
    suspend fun skipWeeklyPick(lang: String): WeeklyPick = call(request("/weekly-pick/skip?lang=" + enc(lang)).post(ByteArray(0).toRequestBody()).build(), serializer())
    suspend fun review(year: Int, lang: String): YearReview = get("/review?year=$year&lang=" + enc(lang))
    /** docs/API_DEC12.md E: the phone as a remote (the TVs online now, a key press or text) and the TV's long poll. */
    suspend fun remoteDevices(): RemoteDevices = get("/remote/devices")
    suspend fun remoteSend(body: RemoteSend): RemoteQueued = send("POST", "/remote/send", body)
    suspend fun remoteNext(deviceId: String, name: String, kind: String, wait: Int = RemoteLogic.WAIT_S): RemoteCommand =
        call(request("/remote/next?device_id=" + enc(deviceId) + "&wait=$wait&name=" + enc(name) + "&kind=" + enc(kind)).get().build(), serializer(), longPollHttp)
    suspend fun putLeagues(ids: List<String>): Leagues = send("PUT", "/leagues", LeaguesBody(ids))

    // --- Berrie picks (app/taste.py) ---
    /** The next 10 films to vote on, in [lang] (nl, en, tr), and what Berrie knows so far. */
    suspend fun taste(lang: String): TastePage = get("/taste?lang=" + enc(lang))
    /** [vote]: "like", "dislike" or "unknown"; [note]: why (null keeps the note there is). */
    suspend fun tasteVote(id: Long, vote: String, note: String? = null): TasteAnswer = send("PUT", "/taste/$id", TasteVote(vote, note))
    /** Takes the vote on film [id] back (undo). */
    suspend fun tasteUndo(id: Long): TasteAnswer = call(request("/taste/$id").delete().build(), serializer())
    /** Talk to Berrie: what the person wants, in their own words; Berrie answers and steers the next rounds. */
    suspend fun tasteTalk(message: String, lang: String): TasteTalkAnswer = send("POST", "/taste/talk", TasteTalkBody(message, lang))
    /** A question card answered (app/taste_ask.py): [kind] actor / genre / language / decade. */
    suspend fun tasteAsk(kind: String, key: String, vote: String, title: String): TasteAskAnswer =
        send("PUT", "/taste/ask/$kind/" + encPath(key), TasteAskVote(vote, title))
    suspend fun tasteAskUndo(kind: String, key: String): TasteAskAnswer = call(request("/taste/ask/$kind/" + encPath(key)).delete().build(), serializer())
    /** Forgets what was told to Berrie (the votes stay). */
    suspend fun tasteSteerClear(lang: String): TasteSteerAnswer = call(request("/taste/steer?lang=" + enc(lang)).delete().build(), serializer())
    /** Forgets every vote: start again. */
    suspend fun tasteReset(): TasteAnswer = call(request("/taste").delete().build(), serializer())

    // --- rate after watching (app/ratings.py) ---
    suspend fun ratings(): RatingList = get("/ratings")
    /** [kind]: "film" or "recording". */
    suspend fun rate(kind: String, item: String, body: RatingBody): RatingAnswer = send("PUT", "/ratings/$kind/" + encPath(item), body)

    // --- family profiles (app/family.py) ---
    suspend fun profiles(): ProfileList = get("/profiles")
    suspend fun addProfile(body: ProfileBody): Profile = send("POST", "/profiles", body)
    /** Id 0 is the main profile: only name and language (see [ProfileBody]). */
    suspend fun editProfile(id: Long, body: ProfileBody): Profile = send("PUT", "/profiles/$id", body)
    suspend fun deleteProfile(id: Long, pin: String): Deleted =
        call(request("/profiles/$id?pin=" + java.net.URLEncoder.encode(pin, "UTF-8")).delete().build(), serializer())
    /** Sets the parent PIN (4-8 digits); [old] is the current one ("" when none is set yet). */
    suspend fun setParentPin(pin: String, old: String): PinSet = send("PUT", "/profiles/pin", ParentPinChange(pin, old))
    /** A wrong PIN throws ApiException 403 PIN_WRONG (429 PIN_LOCKED after 5 wrong ones in 10 minutes). */
    suspend fun checkParentPin(pin: String): PinCheck = send("POST", "/profiles/pin-check", ParentPinBody(pin))
    /** A kids profile watching: [seconds] since the last report (0: only ask how much time is left). */
    suspend fun reportUsage(seconds: Int): TimeLeft = send("POST", "/profiles/usage", UsageBody(seconds))
    suspend fun extraTime(id: Long, pin: String, minutes: Int): TimeLeft = send("POST", "/profiles/$id/extra", ExtraTimeBody(pin, minutes))

    // --- the locked Adult section (the key goes with every call, see adultKey) ---
    suspend fun adult(): AdultInfo = get("/adult")
    /** Unlocks with [pin]; the key is kept in [adultKey]. A wrong PIN throws ApiException WRONG_PIN. */
    suspend fun adultUnlock(pin: String): AdultUnlock =
        send<AdultPinBody, AdultUnlock>("POST", "/adult/unlock", AdultPinBody(pin)).also { adultKey = it.key }
    suspend fun adultChangePin(old: String, new: String) =
        callNoBody(request("/adult/pin").post(bodyOf(AdultPinChange(old, new))).build())
    suspend fun adultItems(category: String, page: Int = 1): AdultItems =
        get("/adult/items?category=" + java.net.URLEncoder.encode(category, "UTF-8") + "&page=$page")
    suspend fun adultSearch(q: String): AdultItems =
        get("/adult/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"))
    suspend fun adultRefresh(category: String): AdultRefreshReport = send("POST", "/adult/refresh", AdultRefreshBody(category))
    /** The video itself (Range); needs the token and the Adult key as headers (mediaHeaders). */
    fun adultStreamUrl(id: Long) = "$apiRoot/adult/stream/$id"
    /** Fetch the video to the Pi; the device downloads it from there afterwards. */
    suspend fun adultDownload(id: Long) =
        callNoBody(request("/adult/download/$id").post(ByteArray(0).toRequestBody()).build())
    /** How far that is: "downloading", "done" (with the size), "failed". */
    suspend fun adultDownloadState(id: Long): AdultDownloadState = get("/adult/download/$id")

    // --- details, subtitles, search, reminders, cast, song history (docs/MORE-FEATURES.md) ---
    /** For a query value (form encoding: a space is "+"). */
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** TMDB details of a home film ([film]), a provider film ([vod]) or a show ([show]); null when unknown (404). */
    suspend fun details(film: String? = null, vod: Long? = null, show: String? = null): Details? {
        val q = when {
            vod != null -> "vod=$vod"
            show != null -> "show=" + enc(show)
            film != null -> "film=" + enc(film)
            else -> return null
        }
        return try { get<Details>("/details?$q") } catch (e: ApiException) { if (e.status == 404) null else throw e }
    }

    /** The subtitles of a film (nl, en, tr); a server without the feature gives an empty list. */
    suspend fun subtitles(film: String? = null, vod: Long? = null): SubtitleList {
        val q = when {
            vod != null -> "vod=$vod"
            film != null -> "film=" + enc(film)
            else -> return SubtitleList()
        }
        return get("/subtitles?$q")
    }

    fun subtitlePath(id: String) = "/subtitles/" + encPath(id) + ".vtt"
    fun subtitleUrl(id: String) = apiRoot + subtitlePath(id)

    /** The WebVTT text of subtitle [id] (503 SUBTITLE_LIMIT when OpenSubtitles' daily limit is reached). */
    suspend fun subtitleVtt(id: String): String = withContext(Dispatchers.IO) {
        http.newCall(request(subtitlePath(id)).header("Accept", "text/vtt").get().build()).await().use { r ->
            val body = r.body?.string() ?: ""
            if (!r.isSuccessful) fail(r, body)
            body
        }
    }

    /** A signed link for a media [path] (players that cannot send headers): `/vod/1`, `/subtitles/1.vtt`, … */
    suspend fun mediaLink(path: String): String = get<MediaLink>("/media-link?path=" + enc(path)).url

    /** One search over channels, guide, films, series and radio (at least 2 letters). */
    suspend fun searchAll(q: String): SearchResult = get("/search?q=" + enc(q))

    /** Ask Berrie: the server asks the model (up to 90 s), so this one waits longer than other requests. */
    suspend fun assistant(body: AskRequest): AskAnswer =
        call(request("/assistant").post(bodyOf(body)).build(), serializer(), slowHttp)
    private val slowHttp: OkHttpClient by lazy { http.newBuilder().readTimeout(120, TimeUnit.SECONDS).callTimeout(130, TimeUnit.SECONDS).build() }

    suspend fun reminders(): ServerReminderList = get("/reminders")
    suspend fun addReminder(programId: Long) = callNoBody(request("/reminders").post(bodyOf(ReminderBody(programId))).build())
    suspend fun deleteReminder(programId: Long) = callNoBody(request("/reminders/$programId").delete().build())

    /** "This device can play": every minute while the app is open. */
    suspend fun hello(body: DeviceHello) = callNoBody(request("/devices/hello").post(bodyOf(body)).build())
    /** The other devices of this account that can play (an older server's device list gives none: no device_id). */
    suspend fun castDevices(self: String): List<CastDevice> =
        get<CastDeviceList>("/devices?self=" + enc(self)).items.filter { it.deviceId.isNotBlank() && it.deviceId != self }
    suspend fun cast(body: CastRequest) = callNoBody(request("/cast").post(bodyOf(body)).build())
    suspend fun castNext(deviceId: String): CastNext = get("/cast/next?device_id=" + enc(deviceId))

    /** What a radio station played before, newest first. */
    suspend fun radioHistory(id: Long): RadioHistory = get("/radio/$id/history")

    /** A provider film, with Range (the token goes as a header; players that cannot send one use mediaLink). */
    fun vodUrl(channelId: Long) = "$apiRoot/vod/$channelId"

    fun liveUrl(recordingId: Long, fromStart: Boolean = false, at: Double? = null) =
        "$apiRoot/recordings/$recordingId/live" + when {
            at != null -> "?at=$at"
            fromStart -> "?from=start"
            else -> ""
        }

    /** §12 Google Cast: a signed https url for [GoogleCastRequest.item] (422 NOT_CASTABLE with the reason). */
    suspend fun castGoogle(req: GoogleCastRequest): GoogleCastAnswer = send("POST", "/cast/google", req)

    /** Pause & rewind live TV (app/timeshift.py): this device watches [channelId], keep buffering it (a lease, renew every minute). */
    suspend fun timeshiftKeep(channelId: Long): TimeshiftState =
        call(request("/timeshift/$channelId").post(ByteArray(0).toRequestBody()).build(), serializer())
    /** This device left the channel: the Pi ends the buffer (and frees the provider connection) at once. */
    suspend fun timeshiftDrop(channelId: Long) = callNoBody(request("/timeshift/$channelId").delete().build())
    /** The channel from moment [at] (server unix time) out of the Pi's buffer, on into live (MPEG-TS, the token header). */
    fun timeshiftUrl(channelId: Long, at: Double) =
        "$apiRoot/timeshift/$channelId/stream?at=" + String.format(java.util.Locale.US, "%.1f", at)

    /** Ears only: the channel's sound only (MPEG-TS audio or ADTS; the token header like the other media). */
    fun audioLiveUrl(channelId: Long) = "$apiRoot/audio/live/$channelId"
}

val JSON_TYPE_PUBLIC = JSON_TYPE

/** The header that names the family profile watching (app/family.py; none = the main profile). */
const val PROFILE_HEADER = "X-Profile"

/** The [PROFILE_HEADER] value for profile [id]: none for the main profile (0). */
fun profileHeader(id: Long): String? = if (id > 0) id.toString() else null

/** Where the list copies of profile [id] are kept under [root]: the main profile in [root] itself. */
fun profileCacheDir(root: File, id: Long): File = if (id > 0) File(root, "p$id") else root

/** The header that carries the Adult key (app/adult.py ADULT_KEY_HEADER). */
const val ADULT_KEY_HEADER = "X-Adult-Key"
