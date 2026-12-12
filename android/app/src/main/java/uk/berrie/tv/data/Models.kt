package uk.berrie.tv.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// JSON shapes of the App API (docs/APP_API.md). Times are Unix seconds (UTC).

@Serializable
data class Account(val id: Long, val email: String, val name: String = "", val role: String) {
    val isManager get() = role == "owner" || role == "admin"
}

@Serializable
data class Viewer(
    val id: Long,
    val name: String = "",
    @SerialName("short_code") val shortCode: String = "",
    @SerialName("short_enabled") val shortEnabled: Boolean = true,
    val disabled: Boolean = false,
)

@Serializable
data class Device(
    val id: Long,
    val name: String = "",
    val platform: String = "",
    @SerialName("last_seen_at") val lastSeenAt: Double? = null,
    @SerialName("last_ip") val lastIp: String? = null,
    @SerialName("app_version") val appVersion: String? = null,
    val email: String? = null,
    val viewer: String? = null,
    val current: Boolean = false,
)

@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
    @SerialName("device_name") val deviceName: String,
    val platform: String,
    @SerialName("app_version") val appVersion: String,
    @SerialName("viewer_id") val viewerId: Long? = null,
)

@Serializable
data class LoginResponse(val token: String, val device: Device, val account: Account, val viewer: Viewer)

@Serializable
data class ServerInfo(
    val name: String = "",
    @SerialName("public_url") val publicUrl: String = "",
    @SerialName("api_version") val apiVersion: String = "1",
    @SerialName("time_zone") val timeZone: String = "Europe/Amsterdam",
    @SerialName("recording_time_zone") val recordingTimeZone: String = "Europe/Amsterdam",
    @SerialName("live_ts_relay") val liveTsRelay: Boolean = false,
    @SerialName("home_copies") val homeCopies: Boolean = false,
    @SerialName("max_recording_hours") val maxRecordingHours: Int = 4,
)

@Serializable
data class Me(val account: Account, val viewer: Viewer, val device: Device, val server: ServerInfo)

@Serializable
data class Streams(val ts: String = "", val direct: String = "")

@Serializable
data class Channel(
    val id: Long,
    val number: Int,
    val slug: String,
    val name: String,
    val group: String = "Other",
    val logo: String = "",
    @SerialName("base_name") val baseName: String = "",
    val quality: String = "",
    @SerialName("quality_rank") val qualityRank: Int = 9,
    val favorite: Boolean = false,
    val streams: Streams = Streams(),
    /** "local" (this server's provider) or "partner" (a second server's, docs/PARTNER.md; plays by a redirect to HLS). */
    val source: String = "local",
    /** The partner's name ("Turkey"), "" for the server's own channels. */
    @SerialName("source_name") val sourceName: String = "",
)

@Serializable
data class ChannelPage(val items: List<Channel>, val total: Int, val offset: Int = 0)

@Serializable
data class Favorites(@SerialName("channel_ids") val channelIds: List<Long>)

@Serializable
data class Programme(
    val id: Long,
    @SerialName("channel_id") val channelId: Long,
    val start: Double,
    val end: Double,
    val title: String,
    val description: String = "",
)

@Serializable
data class GuidePage(val items: List<Programme>, val from: Double = 0.0, val to: Double = 0.0)

@Serializable
data class NowNext(@SerialName("channel_id") val channelId: Long, val now: Programme? = null, val next: Programme? = null)

@Serializable
data class NowNextPage(val items: List<NowNext>, val at: Double = 0.0)

@Serializable
data class ProgrammeList(val items: List<Programme>)

@Serializable
data class ActiveStream(
    val kind: String,
    @SerialName("channel_id") val channelId: Long? = null,
    val channel: String = "",
    val since: Double = 0.0,
    val client: String = "",
    val mine: Boolean = false,
)

@Serializable
data class RecordingRef(
    val id: Long,
    val title: String = "",
    val channel: String? = null,
    val start: Double = 0.0,
    val end: Double = 0.0,
)

@Serializable
data class Disk(
    @SerialName("free_bytes") val freeBytes: Long? = null,
    @SerialName("reserve_bytes") val reserveBytes: Long? = null,
    @SerialName("recording_space_available") val recordingSpaceAvailable: Long? = null,   // bytes above the reserve
)

@Serializable
data class StreamStatus(
    val state: String = "free",
    val streams: List<ActiveStream> = emptyList(),
    val recording: RecordingRef? = null,
    @SerialName("next_recording") val nextRecording: RecordingRef? = null,
    @SerialName("starting_soon") val startingSoon: Boolean = false,
    val disk: Disk? = null,
    val at: Double = 0.0,
)

@Serializable
data class Source(
    val where: String,
    val url: String,
    val auth: Boolean = false,
    val size: Long? = null,
    val verified: Boolean = false,
)

@Serializable
data class Marker(val label: String, val at: Double, val byte: Long)

/** An ad break the Pi found in a recording (app/adskip.py): seconds from the start, and the bytes of its key frames. */
@Serializable
data class AdBreak(
    @SerialName("start_s") val startS: Double = 0.0,
    @SerialName("end_s") val endS: Double = 0.0,
    @SerialName("start_byte") val startByte: Long = 0,
    @SerialName("end_byte") val endByte: Long = 0,
)

/** POST /timeshift/<channel> (app/timeshift.py _state): the Pi keeps the channel since [since] (server unix time). */
@Serializable
data class TimeshiftState(
    val buffering: Boolean = false,
    val since: Double = 0.0,
    val now: Double = 0.0,
    val seconds: Double = 0.0,
    @SerialName("keep_seconds") val keepSeconds: Double = 0.0,
    val why: String = "",
)

@Serializable
data class Progress(
    @SerialName("position_s") val positionS: Double = 0.0,
    @SerialName("position_byte") val positionByte: Long = 0,
    @SerialName("duration_s") val durationS: Double = 0.0,
    val watched: Int = 0,
    @SerialName("updated_at") val updatedAt: Double = 0.0,
)

@Serializable
data class Recording(
    val id: Long,
    val title: String,
    val channel: String = "",
    val start: Double,
    val end: Double,
    @SerialName("duration_s") val durationS: Double = 0.0,
    @SerialName("time_zone") val timeZone: String = "UTC",
    val badges: List<String> = emptyList(),
    val note: String = "",
    val sources: List<Source> = emptyList(),
    val markers: List<Marker> = emptyList(),
    val ads: List<AdBreak> = emptyList(),
    val progress: Progress? = null,
    /** "local" or "partner" (made on the partner server, docs/PARTNER.md). */
    val source: String = "local",
) {
    val watched get() = (progress?.watched ?: 0) != 0
    val resumeAt get() = progress?.takeIf { it.watched == 0 && it.positionS > 30 }?.positionS
}

@Serializable
data class Library(val items: List<Recording>)

/** A film or archived recording on the home server (GET /films, Media locations on the website). */
@Serializable
data class Film(
    val id: String,
    val kind: String = "films",                 // "films" | "recordings" (the recordings archive)
    val title: String,
    val group: String = "",
    val state: String = "ready",                // "ready" | "queued" | "converting"
    @SerialName("progress_convert") val convertProgress: Double = 0.0,
    @SerialName("duration_s") val durationS: Double = 0.0,
    val container: String = "",                 // "mp4" | "mkv" | "webm" | "ts" | "" (not converted yet)
    val start: Double? = null,
    val dvd: Boolean = false,
    val sources: List<Source> = emptyList(),    // only "home": srv01 on the LAN or Tailscale
    val progress: FilmProgress? = null,
    val posters: List<String> = emptyList(),    // one URL per home address, same order/origins as sources; empty: no poster yet
    val overview: String = "",
    val year: String = "",
    val rating: Double? = null,
    val vod: Long? = null,                      // a provider film (kind "provider"): play GET /vod/<vod> through the server
    val poster: String = "",                    // a provider film's cover (through the server), "" = none
) {
    val ready: Boolean get() = state == "ready"
    val archive: Boolean get() = kind == "recordings"
    val provider: Boolean get() = kind == "provider"
    /** MP4/MKV/WebM: the player seeks itself; TS (archived recordings) like recordings. */
    val nativeSeek: Boolean get() = container.isNotEmpty() && container != "ts"
}

@Serializable
data class FilmProgress(
    @SerialName("position_s") val positionS: Double = 0.0,
    @SerialName("duration_s") val durationS: Double = 0.0,
    val watched: Int = 0,
    @SerialName("updated_at") val updatedAt: Double = 0.0,
)

@Serializable
data class FilmList(val items: List<Film> = emptyList(), val available: Boolean = true, val reason: String = "")

@Serializable
data class FilmProgressBody(
    @SerialName("position_s") val positionS: Double,
    @SerialName("duration_s") val durationS: Double,
    val watched: Boolean,
)

/** PUT /leagues: the competitions this person wants to see. */
@Serializable
data class LeaguesBody(val leagues: List<String> = emptyList())

@Serializable
data class RuleRef(val id: Long, val name: String = "", val key: String = "")

@Serializable
data class Upcoming(
    val kind: String,
    val id: Long? = null,
    val title: String,
    val channel: String = "",
    @SerialName("channel_id") val channelId: Long? = null,
    @SerialName("radio_id") val radioId: Long? = null,
    val start: Double? = null,
    val end: Double? = null,
    val state: String = "scheduled",
    val note: String = "",
    val viewer: String = "",
    val badges: List<String> = emptyList(),
    val rule: RuleRef? = null,
    @SerialName("can_cancel") val canCancel: Boolean = false,
    @SerialName("can_edit") val canEdit: Boolean = false,
    /** "local" or "partner" (recorded on the partner server). */
    val source: String = "local",
)

@Serializable
data class UpcomingList(val items: List<Upcoming>)

@Serializable
data class CreateRecording(
    @SerialName("program_id") val programId: Long? = null,
    @SerialName("channel_id") val channelId: Long? = null,
    val start: Double? = null,
    val end: Double? = null,
    val title: String? = null,
    @SerialName("time_zone") val timeZone: String? = null,
)

@Serializable
data class CreatedRecording(val recording: RecordingRef, val note: String = "")

/** POST /radio/<id>/record: a recording of a radio station (the song that was playing is in the title).
 *  An end of 0 means: keep recording until the user stops it. */
@Serializable
data class RadioRecordBody(val start: Double, val end: Double)

@Serializable
data class RadioRecording(
    val recording: RadioRecordingRef = RadioRecordingRef(),
    val song: String = "",
    @SerialName("until_stopped") val untilStopped: Boolean = false,
)

@Serializable
data class RadioRecordingRef(
    val id: Long = 0,
    val title: String = "",
    val start: Double = 0.0,
    val end: Double = 0.0,
    @SerialName("radio_id") val radioId: Long = 0,
    val station: String = "",
)

/** POST /recordings/<id>/stop: end a running recording and keep the file. */
@Serializable
data class StopRecording(val stopped: Long = 0, val kept: Boolean = false)

@Serializable
data class PatchRecording(val start: Double? = null, val end: Double? = null, val title: String? = null)

@Serializable
data class NoteResult(val ok: Boolean = true, val note: String = "")

@Serializable
data class ProgressBody(
    @SerialName("position_s") val positionS: Double,
    @SerialName("position_byte") val positionByte: Long = 0,
    @SerialName("duration_s") val durationS: Double,
    val watched: Boolean,
)

@Serializable
data class Rule(
    val id: Long,
    val name: String,
    val kind: String = "",
    val priority: Int = 0,
    val enabled: Int = 1,
    @SerialName("before_min") val beforeMin: Int? = null,
    @SerialName("after_min") val afterMin: Int? = null,
    @SerialName("viewer_id") val viewerId: Long? = null,
    val description: String = "",
)

@Serializable
data class RuleList(val items: List<Rule>)

@Serializable
data class RulePatch(val enabled: Boolean? = null, val priority: Int? = null)

@Serializable
data class SkipBody(@SerialName("rule_id") val ruleId: Long, val key: String)

@Serializable
data class DeviceList(val items: List<Device>)

@Serializable
data class ViewerList(val items: List<Viewer>)

@Serializable
data class ViewerChoice(@SerialName("viewer_id") val viewerId: Long)

@Serializable
data class HomeCheck(val url: String, val reachable: Boolean)

@Serializable
data class ProviderInfo(
    val connection: String = "",
    val status: String? = null,
    val expires: Double? = null,
    @SerialName("max_connections") val maxConnections: Int? = null,
    @SerialName("active_connections") val activeConnections: Int? = null,
)

@Serializable
data class SystemInfo(
    val load: List<Double> = emptyList(),
    @SerialName("cpu_temp_c") val cpuTempC: Double? = null,
    val memory: MemInfo? = null,
    val disk: DiskInfo? = null,
    val services: Map<String, String> = emptyMap(),
    val home: List<HomeCheck> = emptyList(),
    val provider: List<ProviderInfo> = emptyList(),
    @SerialName("uptime_s") val uptimeS: Double? = null,
)

@Serializable
data class MemInfo(val total: Long? = null, val available: Long? = null)

@Serializable
data class DiskInfo(val total: Long? = null, val free: Long? = null, val used: Long? = null)

@Serializable
data class AppRelease(
    val version: String,
    val code: Int,
    val file: String,
    val sha256: String,
    @SerialName("min_code") val minCode: Int = 0,
    val notes: String = "",
    val url: String,
)

@Serializable
data class CrashReport(val report: String)

/** An error the app may report to the server; only sent with the user's consent. */
@Serializable
data class ErrorReport(
    val kind: String,                            // crash | player | network | server | app
    val message: String,
    val details: String = "",
    val context: String = "",
    val at: Double = 0.0,
    val platform: String = "",
    val os: String = "",
    @SerialName("app_version") val appVersion: String = "",
)

@Serializable
data class ErrorReports(val items: List<ErrorReport>)

@Serializable
data class ApiErrorBody(val error: ApiErrorDetail)

@Serializable
data class ApiErrorDetail(val code: String, val message: String, val viewers: List<Viewer> = emptyList())

// --- Today, Series, Continue watching (docs/TODAY-SERIES.md) --------------------------------------

@Serializable
data class WeatherHour(val t: Double = 0.0, @SerialName("temp_c") val tempC: Double? = null, val code: Int? = null)

@Serializable
data class Weather(
    val place: String = "",
    @SerialName("temp_c") val tempC: Double? = null,
    @SerialName("min_c") val minC: Double? = null,
    @SerialName("max_c") val maxC: Double? = null,
    val code: Int? = null,
    val text: String = "",
    @SerialName("rain_mm") val rainMm: Double? = null,
    @SerialName("wind_kmh") val windKmh: Double? = null,
    val hours: List<WeatherHour> = emptyList(),
)

/** What the tip points at: an index in [Today.matches] or [Today.films], or the highlight. */
@Serializable
data class TipRef(val match: Int? = null, val film: Int? = null, val highlight: Boolean? = null)

@Serializable
data class Tip(
    val kind: String = "",                       // "match" | "film" | "highlight"
    val title: String = "",
    val subtitle: String = "",
    val reason: String = "",
    val poster: String = "",
    val ref: TipRef = TipRef(),
)

/** A channel a match is on: the name and the time it is on there (a rerun is on another channel later). */
@Serializable
data class MatchChannel(@SerialName("channel_id") val channelId: Long, val name: String = "",
                         val start: Double = 0.0, val end: Double = 0.0,
                         /** "local" or "partner" (a partner channel is its own entry, docs/API_SPLIT.md). */
                         val source: String = "local")

/** A planned/running/finished recording of a programme on the Today page. */
@Serializable
data class ItemRecording(val id: Long? = null, val state: String = "planned", val watchable: Boolean = false)   // "planned" | "recording" | "completed"; watchable: can be played now

@Serializable
data class Match(
    val competition: String = "",
    @SerialName("competition_id") val competitionId: String = "",
    val title: String = "",
    val home: String = "",
    val away: String = "",
    val start: Double = 0.0,
    val end: Double = 0.0,
    val live: Boolean = false,
    val channels: List<MatchChannel> = emptyList(),
    @SerialName("program_id") val programId: Long? = null,
    @SerialName("home_goals") val homeGoals: Int? = null,
    @SerialName("away_goals") val awayGoals: Int? = null,
    val recording: ItemRecording? = null,
) {
    val channelIds get() = channels.map { it.channelId }
    /** "Ajax – PSV" */
    val teams get() = if (home.isNotBlank() && away.isNotBlank()) "$home – $away" else title
    /** "2 - 1" when the score is known. */
    val score get() = if (homeGoals != null && awayGoals != null) "$homeGoals - $awayGoals" else ""
}

/** One competition of the matches (GET /leagues). */
@Serializable
data class Competition(val id: String = "", val name: String = "")

/** The competitions the person wants to see and the ones there are (GET/PUT /leagues). */
@Serializable
data class Leagues(val selected: List<String> = emptyList(), val all: List<Competition> = emptyList())

@Serializable
data class TonightFilm(
    val title: String = "",
    val year: String = "",
    val genre: String = "",
    val start: Double = 0.0,
    val end: Double = 0.0,
    @SerialName("channel_id") val channelId: Long? = null,
    val channel: String = "",
    @SerialName("program_id") val programId: Long? = null,
    val poster: String = "",
    val rating: Double? = null,
    val overview: String = "",
    val recording: ItemRecording? = null,
    // a recording tip (Today "record_tips", app/rec_tips.py): "again" (recorded before) or "alike" (like [because])
    val reason: String = "",
    val because: String = "",
)

/** The best film of the day: a provider film ("p555", play /vod/<vod>). */
@Serializable
data class Highlight(
    val id: String = "",
    val vod: Long? = null,
    val title: String = "",
    val year: String = "",
    val poster: String = "",
    val rating: Double? = null,
    val overview: String = "",
    val reason: String = "",
    val day: String = "",                         // "2026-12-03": the day it is the best film of (highlights)
)

@Serializable
data class NewRecording(
    val id: Long,
    val title: String = "",
    val start: Double = 0.0,                     // 0 from an older server
    val end: Double = 0.0,
    val channel: String = "",                    // "NL: SBS 9 HD"
)

/** The first new episode of a followed show (play it like a provider film: /vod/<vod>). */
@Serializable
data class NewEpisodeRef(
    val id: String = "",                         // "p123"
    val vod: Long? = null,
    val season: Int = 0,
    val episode: Int = 0,
    val title: String = "",
)

/** Today: a followed show with new episodes (app/follow.py new_episodes). */
@Serializable
data class NewEpisodes(
    @SerialName("show_id") val showId: String = "",
    val title: String = "",
    val count: Int = 0,
    val poster: String = "",
    val episode: NewEpisodeRef = NewEpisodeRef(),
)

/** A film or series of a "Because you watched" / "Because you liked" row (app/recommend.py). */
@Serializable
data class Suggestion(
    val type: String = "film",                   // "film" | "series"
    val id: String = "",                         // "p555" (film) or "s…" (series)
    val vod: Long? = null,
    val title: String = "",
    val year: String = "",
    val poster: String = "",
    val rating: Double? = null,
    val overview: String = "",
)

/** [liked]: the row comes from a film liked in Berrie picks ("Because you liked X"), else one watched. */
@Serializable
data class SuggestionRow(val because: String = "", val items: List<Suggestion> = emptyList(), val liked: Boolean = false)

/** GET /suggestions: the films that fit with the one that just ended (app/recommend.py). */
@Serializable
data class SuggestionList(val items: List<Suggestion> = emptyList())

@Serializable
data class Today(
    val date: String = "",
    @SerialName("generated_at") val generatedAt: Double = 0.0,
    val weather: Weather? = null,
    val tip: Tip? = null,
    val matches: List<Match> = emptyList(),
    /** The highlights of the matches of the Dutch and Turkish national teams (app/today.py). */
    @SerialName("national_highlights") val nationalHighlights: List<Match> = emptyList(),
    val films: List<TonightFilm> = emptyList(),
    val highlight: Highlight? = null,
    val highlights: List<Highlight> = emptyList(),      // today and the next 2 days (to download ahead)
    @SerialName("new_recordings") val newRecordings: List<NewRecording> = emptyList(),
    @SerialName("new_episodes") val newEpisodes: List<NewEpisodes> = emptyList(),
    val suggestions: List<SuggestionRow> = emptyList(),
    /** Berrie's recording tips from what was recorded before (made at 05:00). */
    @SerialName("record_tips") val recordTips: List<TonightFilm> = emptyList(),
    /** The competitions the person wants to see and the ones there are (GET/PUT /leagues). */
    val leagues: Leagues = Leagues(),
    /** Sport: the leagues with matches today (as GET /sport/day "leagues"); null from an older server. */
    val games: List<SportLeague>? = null,
    /** Berrie's pick of the week (docs/API_DEC12_PICK_REVIEW.md); null from an older server or when there is none. */
    @SerialName("weekly_pick") val weeklyPick: WeeklyPick? = null,
    /** The year in review card (1 Dec to 31 Jan), else null. */
    val review: ReviewOffer? = null,
)

@Serializable
data class SeriesEpisode(
    val id: String,                              // "p123": progress PUT /films/p123/progress
    val vod: Long? = null,
    val season: Int = 0,
    val episode: Int = 0,
    val title: String = "",
    val container: String = "",
    val progress: FilmProgress? = null,
) {
    val watched get() = (progress?.watched ?: 0) != 0
}

@Serializable
data class SeriesSeason(val season: Int, val episodes: List<SeriesEpisode> = emptyList())

@Serializable
data class SeriesShow(
    val id: String,
    val title: String = "",
    val year: String = "",
    val poster: String = "",
    val overview: String = "",
    val rating: Double? = null,
    val seasons: List<SeriesSeason> = emptyList(),
    val following: Boolean = false,
    @SerialName("new_episodes") val newEpisodes: List<String> = emptyList(),   // episode ids, followed shows only
)

@Serializable
data class SeriesList(val items: List<SeriesShow> = emptyList())

@Serializable
data class ContinueItem(
    val kind: String = "",                       // "episode" | "provider" | "film" | "recording"
    val id: String = "",
    val title: String = "",
    val subtitle: String = "",
    val poster: String = "",
    @SerialName("position_s") val positionS: Double = 0.0,
    @SerialName("duration_s") val durationS: Double = 0.0,
    @SerialName("updated_at") val updatedAt: Double = 0.0,
    val vod: Long? = null,
    @SerialName("film_id") val filmId: String? = null,
    @SerialName("recording_id") val recordingId: Long? = null,
    @SerialName("show_id") val showId: String? = null,
) {
    /** 0..1 for the progress bar. */
    val fraction get() = if (durationS > 0) (positionS / durationS).coerceIn(0.0, 1.0) else 0.0
}

@Serializable
data class ContinueList(val items: List<ContinueItem> = emptyList())

// --- the locked Adult section --------------------------------------------------------------------

@Serializable
data class AdultCategory(val id: String, val name: String = "", val count: Int = 0)

@Serializable
data class AdultInfo(val available: Boolean = false, val unlocked: Boolean = false, val categories: List<AdultCategory> = emptyList())

@Serializable
data class AdultItem(
    val id: Long,
    val title: String = "",
    @SerialName("duration_s") val durationS: Double = 0.0,
    val category: String = "",
    val poster: String = "",
)

@Serializable
data class AdultItems(val category: AdultCategory? = null, val items: List<AdultItem> = emptyList(), val total: Int = 0)

@Serializable
data class AdultUnlock(val key: String, val expires: Double = 0.0)

@Serializable
data class AdultPinBody(val pin: String)

@Serializable
data class AdultPinChange(val old: String, val new: String)

@Serializable
data class AdultRefreshBody(val category: String)

@Serializable
data class AdultRefreshReport(val categories: Int = 0, val videos: Int = 0, val failed: List<String> = emptyList())

// --- more features (docs/MORE-FEATURES.md): details, subtitles, search, reminders, cast, song history ---

@Serializable
data class CastMember(val name: String = "", val character: String = "", val photo: String = "")

@Serializable
data class Trailer(val youtube: String = "", val url: String = "", val name: String = "")

/** GET /details?film=|vod=|show= (TMDB, cached on the Pi). */
@Serializable
data class Details(
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    val kind: String = "movie",                  // "movie" | "tv"
    val title: String = "",
    val year: String = "",
    val overview: String = "",
    val rating: Double? = null,
    @SerialName("runtime_min") val runtimeMin: Int? = null,
    val genres: List<String> = emptyList(),
    val director: String = "",
    val cast: List<CastMember> = emptyList(),
    val trailer: Trailer? = null,
    val subtitles: Boolean = false,
    val poster: String = "",
)

@Serializable
data class SubtitleItem(val id: String, val lang: String = "", val name: String = "", val release: String = "", val downloads: Long = 0)

/** GET /subtitles?film=|vod= : `available` false with reason NO_KEY when the Pi has no OpenSubtitles key. */
@Serializable
data class SubtitleList(val available: Boolean = false, val reason: String = "", val items: List<SubtitleItem> = emptyList())

@Serializable
data class MediaLink(val url: String, val expires: Double = 0.0)

@Serializable
data class SearchChannel(@SerialName("channel_id") val channelId: Long, val name: String = "")

/** A programme of GET /search: as /guide/search items, plus its recording and whether a reminder is set. */
@Serializable
data class SearchProgramme(
    val id: Long,
    @SerialName("channel_id") val channelId: Long,
    val start: Double,
    val end: Double,
    val title: String,
    val description: String = "",
    val channel: String = "",
    val recording: ItemRecording? = null,
    val reminder: Boolean = false,
) {
    fun programme() = Programme(id, channelId, start, end, title, description)
}

@Serializable
data class SearchFilm(val id: String, val vod: Long? = null, val title: String = "", val year: String = "", val poster: String = "")

@Serializable
data class SearchShow(val id: String, val title: String = "", val year: String = "", val poster: String = "")

@Serializable
data class SearchStation(val id: Long, val name: String = "", val logo: String = "")

/** GET /search?q= : one search over channels, guide, films, series and radio. */
@Serializable
data class SearchResult(
    val channels: List<SearchChannel> = emptyList(),
    val programmes: List<SearchProgramme> = emptyList(),
    val films: List<SearchFilm> = emptyList(),
    val series: List<SearchShow> = emptyList(),
    val radio: List<SearchStation> = emptyList(),
) {
    val empty get() = channels.isEmpty() && programmes.isEmpty() && films.isEmpty() && series.isEmpty() && radio.isEmpty()
}

/** A reminder kept on the Pi (per viewer, future only). */
@Serializable
data class ServerReminder(
    @SerialName("program_id") val programId: Long,
    @SerialName("channel_id") val channelId: Long = 0,
    val channel: String = "",
    val title: String = "",
    val start: Double = 0.0,
    val end: Double = 0.0,
)

@Serializable
data class ServerReminderList(val items: List<ServerReminder> = emptyList())

@Serializable
data class ReminderBody(@SerialName("program_id") val programId: Long)

/** POST /devices/hello, every minute while the app is open. */
@Serializable
data class DeviceHello(
    @SerialName("device_id") val deviceId: String,
    val name: String,
    val kind: String,                            // "webos" | "androidtv" | "phone" | "desktop"
    @SerialName("can_play") val canPlay: Boolean,
    /** What it plays now ("NL: ESPN 1"), shown in the others' Play on… list. */
    val playing: String = "",
)

@Serializable
data class CastDevice(
    @SerialName("device_id") val deviceId: String = "",
    val name: String = "",
    val kind: String = "",
    @SerialName("seen_at") val seenAt: Double = 0.0,
    val playing: String = "",
)

@Serializable
data class CastDeviceList(val items: List<CastDevice> = emptyList())

/** What to play on another device (one of the kinds of POST /cast). */
@Serializable
data class CastItem(
    val kind: String,                            // live | film | provider | episode | recording | radio
    @SerialName("channel_id") val channelId: Long? = null,
    @SerialName("film_id") val filmId: String? = null,
    val vod: Long? = null,
    @SerialName("show_id") val showId: String? = null,
    @SerialName("recording_id") val recordingId: Long? = null,
    @SerialName("station_id") val stationId: Long? = null,
)

@Serializable
data class CastRequest(
    @SerialName("device_id") val deviceId: String,
    val item: CastItem,
    @SerialName("position_s") val positionS: Double = 0.0,
    /** This device (its hello name becomes "from" on the other one). */
    @SerialName("from_device_id") val fromDeviceId: String? = null,
)

/** GET /cast/next: what another device sent to this one (taken once). */
@Serializable
data class CastNext(val item: CastItem? = null, @SerialName("position_s") val positionS: Double = 0.0, val from: String = "")

@Serializable
data class RadioSong(val title: String = "", val artist: String = "", val raw: String = "", val at: Double = 0.0)

@Serializable
data class RadioHistory(val items: List<RadioSong> = emptyList())

/** §12 POST /cast/google: what a Google Cast device (Nest Hub, Chromecast, speaker) should play. */
@Serializable
data class GoogleCastRequest(
    val item: CastItem,
    @SerialName("position_s") val positionS: Double = 0.0,
)

/** The answer: a signed https url the Cast device fetches itself, and what to show on its screen. */
@Serializable
data class GoogleCastAnswer(
    val url: String,
    @SerialName("content_type") val contentType: String = "",
    @SerialName("stream_type") val streamType: String = "BUFFERED",     // LIVE | BUFFERED
    val title: String = "",
    val subtitle: String = "",
    val image: String = "",
)

// --- family profiles (app/family.py): who is watching, kids with a parent PIN and a daily time ---

/**
 * One profile of GET /profiles (id 0: the main profile, the account itself). A kids profile ([kind] "kid")
 * sees only kids content (the server filters by the X-Profile header); [leftS] is null without a daily limit.
 */
@Serializable
data class Profile(
    val id: Long = 0,
    val name: String = "",
    val kind: String = "adult",                                   // adult | kid
    val lang: String = "",                                        // en | nl | tr ("" = not chosen)
    val theme: String = "",                                       // the TV theme (data/Themes.kt; "" = berrie)
    @SerialName("max_age") val maxAge: Int? = null,
    @SerialName("minutes_per_day") val minutesPerDay: Int = 0,    // 0 = no limit
    @SerialName("used_s") val usedS: Long = 0,
    @SerialName("limit_s") val limitS: Long = 0,
    @SerialName("left_s") val leftS: Long? = null,
) {
    val kid get() = kind == "kid"
    val main get() = id == 0L
}

/** GET /profiles: every profile (the main one first) and whether the parent PIN is set. */
@Serializable
data class ProfileList(
    val items: List<Profile> = emptyList(),
    @SerialName("pin_set") val pinSet: Boolean = false,
)

/**
 * POST /profiles, PUT /profiles/<id>. The main profile (id 0) takes only [name], [lang] and [pin]:
 * leave [kind], [maxAge] and [minutesPerDay] null (null fields are not sent).
 */
@Serializable
data class ProfileBody(
    val name: String,
    val lang: String,
    val pin: String,
    val kind: String? = null,
    @SerialName("max_age") val maxAge: Int? = null,
    @SerialName("minutes_per_day") val minutesPerDay: Int? = null,
)

@Serializable
data class ParentPinBody(val pin: String)

/** PUT /profiles/pin: the new parent PIN and the current one ("" when none is set yet). */
@Serializable
data class ParentPinChange(val pin: String, val old: String)

@Serializable
data class PinCheck(val ok: Boolean = false)

@Serializable
data class PinSet(@SerialName("pin_set") val pinSet: Boolean = false)

/** POST /profiles/usage: seconds watched since the last report (0: just ask). */
@Serializable
data class UsageBody(val seconds: Int)

/** POST /profiles/<id>/extra: more time today, with the parent PIN. */
@Serializable
data class ExtraTimeBody(val pin: String, val minutes: Int)

/** The kids profile's time today (POST /profiles/usage, /extra); [leftS] null: no limit. */
@Serializable
data class TimeLeft(
    @SerialName("used_s") val usedS: Long = 0,
    @SerialName("limit_s") val limitS: Long = 0,
    @SerialName("left_s") val leftS: Long? = null,
)

@Serializable
data class Deleted(val deleted: Long = 0)

// --- Ask Berrie (POST /assistant, app/assistant.py) ---

/** One earlier turn sent along with a question. */
@Serializable
data class AskTurn(val role: String, val content: String)

/** POST /assistant: the question, the last answered turns, the profile's language. */
@Serializable
data class AskRequest(val message: String, val history: List<AskTurn>, val lang: String)

/**
 * A button the assistant offers; nothing happens until it is pressed.
 * kind record|remind: [programId], [title], [channel], [start], [end] (unix seconds).
 * kind play: [what] channel|film|series|recording|radio, [id] (a string), [title], [vod] for a provider film.
 */
@Serializable
data class AskAction(
    val kind: String = "",
    @SerialName("program_id") val programId: Long? = null,
    val title: String = "",
    val channel: String = "",
    val start: Double? = null,
    val end: Double? = null,
    val what: String = "",
    val id: String = "",
    val vod: Long? = null,
)

/** The answer of POST /assistant. */
@Serializable
data class AskAnswer(val reply: String = "", val actions: List<AskAction> = emptyList(), val model: String = "")

// --- Berrie picks (app/taste.py): 10 films a round, like / don't like / don't know ---

/** A film to vote on; [id] is the TMDB id, [vod] the provider film (channel id) when it is in the catalogue. */
@Serializable
data class TasteCard(
    val id: Long,
    val title: String = "",
    @SerialName("original_title") val originalTitle: String = "",
    val year: String = "",
    val overview: String = "",
    val tagline: String = "",
    val genres: List<String> = emptyList(),
    val runtime: Int = 0,                        // minutes
    val rating: Double = 0.0,
    val age: Int? = null,
    val director: String = "",
    val cast: List<String> = emptyList(),
    val poster: String = "",
    val backdrop: String = "",
    val trailer: String = "",                    // YouTube key
    @SerialName("trailer_url") val trailerUrl: String = "",
    val vod: Long? = null,
    /** A question card (app/taste_ask.py): "actor", "genre", "language" or "decade", and what it asks about. */
    val ask: String = "",
    val key: String = "",
)

@Serializable
data class TasteCounts(
    val like: Int = 0,
    val superlike: Int = 0,
    val dislike: Int = 0,
    val unknown: Int = 0,
    val total: Int = 0,
    val ready: Boolean = false,
)

/** How far the download of a video of the Adult section is (the Pi fetches it first). */
@Serializable
data class AdultDownloadState(
    val state: String = "",
    val size: Long = 0,
    val bytes: Long = 0,
    val total: Long = 0,
    val title: String = "",
    val error: String = "",
)

/** What Berrie thinks so far: genre names. */
@Serializable
data class TasteSummary(val likes: List<String> = emptyList(), val dislikes: List<String> = emptyList())

/** GET /taste?lang=. */
@Serializable
data class TastePage(
    val cards: List<TasteCard> = emptyList(),
    val counts: TasteCounts = TasteCounts(),
    val taste: TasteSummary = TasteSummary(),
    val round: Int = 10,
    @SerialName("ready_at") val readyAt: Int = 20,
    val available: Boolean = false,
    /** A question round (app/taste_ask.py): actors, genres, languages or decades; [TasteTheme.label] its title. */
    val theme: TasteTheme? = null,
    /** What the person told Berrie (Talk to Berrie, app/taste_talk.py). */
    val steer: TasteSteer = TasteSteer(),
)

@Serializable
data class TasteTheme(val kind: String = "", val name: String = "", val photo: String = "", val ask: String = "", val label: String = "")

/** The steering in short: genres "more" / "less", years "1990–2010", people, the wishes in one line each. */
@Serializable
data class TasteSteer(
    val more: List<String> = emptyList(),
    val less: List<String> = emptyList(),
    val years: String = "",
    val people: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val decades: List<String> = emptyList(),
    val on: Boolean = false,
)

@Serializable
data class TasteAskVote(val vote: String, val title: String = "")

@Serializable
data class TasteAskAnswer(val steer: TasteSteer = TasteSteer(), val counts: TasteCounts = TasteCounts())

@Serializable
data class TasteTalkBody(val message: String, val lang: String)

@Serializable
data class TasteAdded(val id: Long, val title: String = "", val year: String = "", val vote: String = "")

/** POST /taste/talk: Berrie's answer and the steering now. */
@Serializable
data class TasteTalkAnswer(
    val reply: String = "",
    val steer: TasteSteer = TasteSteer(),
    val added: List<TasteAdded> = emptyList(),
    val counts: TasteCounts = TasteCounts(),
)

@Serializable
data class TasteSteerAnswer(val steer: TasteSteer = TasteSteer())

/** [note]: why, in the person's own words (phone and desktop); null leaves the note there is. */
@Serializable
data class TasteVote(val vote: String, val note: String? = null)

/** The answer of PUT/DELETE /taste/{id} and DELETE /taste. */
@Serializable
data class TasteAnswer(val counts: TasteCounts = TasteCounts())
