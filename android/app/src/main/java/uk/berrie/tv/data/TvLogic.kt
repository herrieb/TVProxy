package uk.berrie.tv.data

import java.text.Normalizer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import uk.berrie.tv.ui.common.Fmt
import kotlin.math.max
import kotlin.math.pow

// Logic shared by the Android and the desktop app (no Android in here), the same rules as the
// webOS app (webos/app/js/logic.js, app.js): the reference is there.

// --- radio ------------------------------------------------------------------------------------

@Serializable
data class RadioStation(
    val id: Long,
    val name: String,
    val country: String = "",
    @SerialName("stream_url") val streamUrl: String,
    val logo: String = "",
    val homepage: String = "",
    val hls: Boolean = false,
)

@Serializable
data class RadioList(val items: List<RadioStation> = emptyList())

@Serializable
data class RadioNow(val title: String = "")

/** GET /radio/<id>/relay: the station through this server ([path] is signed, no login header needed). */
@Serializable
data class RadioRelay(val id: Long = 0, val path: String = "")

object Radio {
    enum class Recover { LIVE, RELAY, FAIL }

    /**
     * What to do when a station does not play. Behind the live window (a short HLS window, Slow Türk keeps only 9 s):
     * jump back to live, a few times. Otherwise, or after that: once through this server's relay (it reads the
     * station and sends one plain stream). Through the relay too: give up.
     */
    fun recover(behindLiveWindow: Boolean, liveRetries: Int, viaRelay: Boolean): Recover = when {
        behindLiveWindow && liveRetries < 3 -> Recover.LIVE
        !viaRelay -> Recover.RELAY
        else -> Recover.FAIL
    }

    /** "Artist - Title" -> (title, artist); without " - " the whole text is the title. */
    fun split(now: String): Pair<String, String> {
        val t = now.trim()
        val i = t.indexOf(" - ")
        return if (i > 0) t.substring(i + 3).trim() to t.substring(0, i).trim() else t to ""
    }

    /** "Radio 538" -> "R5" for a tile without a logo. */
    fun initials(name: String): String =
        name.split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

    /** The country tabs in the order of the list (Nederland, België, Türkiye ...). */
    fun countries(items: List<RadioStation>): List<String> = items.map { it.country.ifBlank { "Other" } }.distinct()

    fun inCountry(items: List<RadioStation>, country: String) = items.filter { it.country.ifBlank { "Other" } == country }

    /** The running recording of the radio station [stationId] (null: it is not being recorded). */
    fun recording(upcoming: List<Upcoming>?, stationId: Long): Upcoming? =
        upcoming?.firstOrNull { it.kind == "recording" && it.radioId == stationId &&
            it.state != "skipped" && it.state != "conflict" }

    /** The stop time of the recording of the radio station [stationId] (null: it is not recording). */
    fun stopAt(upcoming: List<Upcoming>?, stationId: Long): Double? = recording(upcoming, stationId)?.end

    /** The station [step] places on from [current] (wraps round), for up/down and CH+/CH−. */
    fun step(items: List<RadioStation>, current: RadioStation, step: Int): RadioStation {
        if (items.isEmpty()) return current
        val i = items.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
        return items[((i + step) % items.size + items.size) % items.size]
    }
}

/** The visualizer modes of the full-screen radio player, in the order left/right steps through them. */
enum class VisMode {
    SPECTRUM, WAVE, PLASMA, LYRICS, DIMMED;
    val label: String get() = when (this) { SPECTRUM -> T("Spectrum"); WAVE -> T("Wave"); PLASMA -> T("Plasma"); LYRICS -> T("Lyrics"); DIMMED -> T("Dimmed") }
}

// --- lists synced by changes ------------------------------------------------------------------

object Delta {
    /**
     * The new body of a list from the copy on the device ([old], may be null) and the server's
     * answer [text]: a whole list is kept as is; a delta ({"delta": true, changed, removed, order,
     * ...extra}) becomes {"items": order mapped to changed/old items, ...extra}. Null when the copy
     * misses an item (then fetch the whole list).
     */
    fun apply(old: String?, text: String, idKey: String = "id"): String? {
        val ans = json.parseToJsonElement(text).jsonObject
        if (ans["delta"] != JsonPrimitive(true)) return text
        if (old == null) return null
        val by = HashMap<String, JsonElement>()
        (json.parseToJsonElement(old).jsonObject["items"] as? JsonArray)?.forEach { by[keyOf(it, idKey) ?: return@forEach] = it }
        (ans["changed"] as? JsonArray)?.forEach { by[keyOf(it, idKey) ?: return@forEach] = it }
        val items = (ans["order"] as? JsonArray ?: return null).map { by[it.jsonPrimitive.contentOrNull] ?: return null }
        val out = LinkedHashMap<String, JsonElement>()
        out["items"] = JsonArray(items)
        for ((k, v) in ans) if (k !in DELTA_KEYS) out[k] = v
        return JsonObject(out).toString()
    }

    private val DELTA_KEYS = setOf("delta", "base", "changed", "removed", "order", "items")
    private fun keyOf(e: JsonElement, idKey: String) = (e as? JsonObject)?.get(idKey)?.jsonPrimitive?.contentOrNull
}

// --- favourites in order ----------------------------------------------------------------------

/** Watch time of one channel: seconds [s] as of [at] (Unix seconds); it halves every 14 days. */
@Serializable
data class Watched(val s: Double, val at: Double)

data class Section<T>(val title: String, val items: List<T>)

object Favourites {
    // NL: the order of KPN Digitenne (1 NPO 1 ... 10 RTL 8), then RTL Z, SBS9 and the sports channels.
    val NL_ORDER = listOf("npo1", "npo2", "npo3", "rtl4", "rtl5", "sbs6", "rtl7", "net5", "veronica", "rtl8", "rtlz", "sbs9",
        "npopolitiekennieuws", "npo1extra", "npo2extra", "espn", "espn1", "espn2", "espn3", "espn4", "ziggosport", "ziggosport1",
        "ziggosport2", "ziggosport3", "ziggosport4", "ziggosport5", "ziggosport6", "viaplay", "viaplaytv")
    // TR: no fixed numbering; the usual order of the big national channels, then news and sports.
    val TR_ORDER = listOf("trt1", "atv", "showtv", "startv", "kanald", "now", "nowtv", "foxtv", "tv8", "kanal7", "beyaztv", "teve2", "tv360",
        "trthaber", "cnnturk", "ntv", "haberturk", "trtspor", "trtsporyildiz", "aspor", "beinsports1", "beinsports2", "beinsports3",
        "beinsports4", "beinsports5", "beinsportsmax1", "beinsportsmax2", "ssport", "ssport2", "tivibuspor", "tivibuspor1", "tivibuspor2")
    const val HALF_LIFE = 14 * 86400.0
    /** Seconds added every [TICK] seconds while live TV plays. */
    const val TICK = 30

    /** "NL: NPO 1 HD" -> "npo1", "TR: Show TV" -> "showtv". */
    fun orderKey(name: String): String =
        Text.fold(cleanName(name)).replace(Regex("^(nl|tr|be|uk)\\s*[:|]\\s*"), "").replace(Regex("[^a-z0-9]"), "")

    fun countryOf(g: ChannelGroup): String = when {
        Regex("^NL\\s*[:|]", RegexOption.IGNORE_CASE).containsMatchIn(g.name) || (g.group.startsWith("netherland", true) || g.group.startsWith("nederland", true)) -> "nl"
        Regex("^TR\\s*[:|]", RegexOption.IGNORE_CASE).containsMatchIn(g.name) ||
            Regex("^t(ü|u)rk", RegexOption.IGNORE_CASE).containsMatchIn(g.group) -> "tr"
        else -> ""
    }

    fun score(watch: Map<String, Watched>, key: String, at: Double): Double {
        val w = watch[key] ?: return 0.0
        return w.s * 0.5.pow(max(0.0, at - w.at) / HALF_LIFE)
    }

    fun addWatch(watch: Map<String, Watched>, key: String, seconds: Double, at: Double): Map<String, Watched> =
        watch + (key to Watched(score(watch, key, at) + seconds, at))

    /** Most watched (5, at least 5 min), Nederland, Türkiye, Other: the sections that have channels. */
    fun order(favs: List<ChannelGroup>, watch: Map<String, Watched>, at: Double): List<Section<ChannelGroup>> {
        val top = favs.filter { score(watch, it.key, at) >= 300 }.sortedByDescending { score(watch, it.key, at) }.take(5)
        val rest = favs.filter { it !in top }
        fun byOrder(list: List<ChannelGroup>, order: List<String>) = list.sortedWith(compareBy(
            { order.indexOf(orderKey(it.name)).let { i -> if (i < 0) 9999 else i } }, { it.number }))
        return listOf(
            Section(T("Most watched"), top),
            Section("Nederland", byOrder(rest.filter { countryOf(it) == "nl" }, NL_ORDER)),
            Section("Türkiye", byOrder(rest.filter { countryOf(it) == "tr" }, TR_ORDER)),
            Section(T("Other"), rest.filter { countryOf(it).isEmpty() }.sortedBy { it.number }),
        ).filter { it.items.isNotEmpty() }
    }
}

// --- group tabs -------------------------------------------------------------------------------

/** One tab of Live TV: [key] "★" for the favourites, else the group name. */
data class ChannelTab(val key: String, val label: String, val sections: List<Section<ChannelGroup>>) {
    val channels: List<ChannelGroup> get() = sections.flatMap { it.items }
}

object Tabs {
    const val FAVOURITES = "★"
    private val FIRST = listOf(
        Regex("^(netherland|nederland)\\s*-\\s*algemeen$", RegexOption.IGNORE_CASE),
        Regex("^(netherland|nederland)\\s*-\\s*sport$", RegexOption.IGNORE_CASE),
        Regex("^t(ü|u)rkiye\\s*-\\s*sport$", RegexOption.IGNORE_CASE),
    )

    private fun prio(group: String) = FIRST.indexOfFirst { it.matches(group.trim()) }.let { if (it < 0) FIRST.size else it }

    /**
     * Favourites (when there are any, in sections), then NL Algemeen, NL Sport, TR Sport, then the
     * other groups in their usual order (first channel number). [hidden] groups are left out.
     */
    fun channelTabs(groups: List<ChannelGroup>, watch: Map<String, Watched>, at: Double,
                    hidden: Set<String> = emptySet()): List<ChannelTab> {
        val out = mutableListOf<ChannelTab>()
        val favs = groups.filter { it.favorite }
        if (favs.isNotEmpty()) out += ChannelTab(FAVOURITES, T("★ Favourites"), Favourites.order(favs, watch, at))
        val byGroup = LinkedHashMap<String, MutableList<ChannelGroup>>()
        groups.sortedBy { it.number }.filter { it.group !in hidden }.forEach { byGroup.getOrPut(it.group) { mutableListOf() }.add(it) }
        byGroup.entries.withIndex().sortedWith(compareBy({ prio(it.value.key) }, { it.index }))
            .forEach { (_, e) -> out += ChannelTab(e.key, e.key, listOf(Section("", e.value))) }
        return out
    }

    /** The tab to show: [wanted] while it exists (also when a new tab appears), else the first. */
    fun pick(tabs: List<ChannelTab>, wanted: String?): String? =
        tabs.firstOrNull { it.key == wanted }?.key ?: tabs.firstOrNull()?.key
}

// --- text: search and A–Z ---------------------------------------------------------------------

object Text {
    // compiled once: these run for every film of a list of thousands, on every key typed
    private val marks = Regex("\\p{M}+")
    private val spaces = Regex("\\s+")
    private val nonWord = Regex("[^a-z0-9]+")
    private val leadingNonWord = Regex("^[^a-z0-9]+")

    /** Lower case without accents ("é" = "e", Turkish "ı" = "i"). */
    fun fold(t: String): String =
        Normalizer.normalize(t.lowercase(), Normalizer.Form.NFD).replace(marks, "").replace('ı', 'i')

    /** The heading a title sorts under: "A".."Z", "0–9" or "#". */
    fun letterOf(title: String): String = headingOf(sortKey(title))

    /** What a title sorts by: folded, without leading punctuation. */
    internal fun sortKey(title: String): String = fold(title).replace(leadingNonWord, "")

    internal fun headingOf(key: String): String {
        val c = key.firstOrNull() ?: return "#"
        return if (c.isDigit()) "0–9" else if (c in 'a'..'z') c.uppercase() else "#"
    }

    /** Every typed word matches the start of a word in [text] ("ro" finds Rocky, not Pirates). */
    fun matches(text: String, query: String): Boolean {
        val words = fold(query).split(spaces).map { it.replace(nonWord, " ").trim() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val t = " " + fold(text).replace(nonWord, " ")
        return words.all { " $it" in t }
    }
}

/** Films A–Z with a heading per letter; the recordings archive newest first; both filtered by [query]. */
object FilmOrder {
    fun matches(f: Film, query: String) = Text.matches(f.title + " " + f.year, query)

    fun aToZ(items: List<Film>, query: String = ""): List<Section<Film>> =
        items.filter { matches(it, query) }
            .map { it to Text.sortKey(it.title) }       // the sort key once per film, not per comparison
            .sortedWith(compareBy({ it.second }, { it.first.year }))
            .groupBy({ Text.headingOf(it.second) }, { it.first })
            .map { (l, fs) -> Section(l, fs) }

    fun newestFirst(items: List<Film>, query: String = ""): List<Film> =
        items.filter { matches(it, query) }.sortedByDescending { it.start ?: 0.0 }
}

// --- quality: the next one when a quality does not start ---------------------------------------

/**
 * Watches the start of a live channel: [START_NO_DATA_MS] without any data, or [START_MAX_MS]
 * without a picture, or an error before the first frame -> try the next quality not tried yet.
 * Once the picture runs it never switches.
 */
class StartWatch(val group: ChannelGroup, val variant: Channel, val tried: List<Long>, private val now: () -> Long = System::currentTimeMillis) {
    val since = now()
    @Volatile var lastData = since
    @Volatile var started = false

    fun data() { lastData = now() }

    /** Why to give up now ("no data" / "too slow"), or null to keep waiting. */
    fun verdict(): String? = when {
        started -> null
        now() - lastData > START_NO_DATA_MS -> "no data"
        now() - since > START_MAX_MS -> "too slow"
        else -> null
    }

    /** The next quality to try, null when all were tried (or the picture runs). */
    fun next(): Channel? = if (started) null else group.variants.firstOrNull { it.id !in tried }

    /** "4K does not run now · FHD instead". */
    fun message(next: Channel) = variant.quality.ifBlank { T("This quality") } + T(" does not run now · ") + next.quality.ifBlank { "SD" } + T(" instead")

    companion object {
        const val START_NO_DATA_MS = 12_000L
        const val START_MAX_MS = 45_000L
    }
}

// --- Today, Series, Continue watching (docs/TODAY-SERIES.md; webOS app.js todayView, showView) -------

/** The weather picture for a WMO weather code (Open-Meteo), like Logic.weatherKind in logic.js. */
enum class WeatherKind { SUN, PARTLY, CLOUD, FOG, RAIN, SNOW, THUNDER;
    companion object {
        fun of(code: Int?): WeatherKind {
            val c = code ?: return CLOUD
            return when {
                c == 0 -> SUN
                c == 1 || c == 2 -> PARTLY
                c == 3 -> CLOUD
                c == 45 || c == 48 -> FOG
                c in 71..77 || c == 85 || c == 86 -> SNOW
                c >= 95 -> THUNDER
                c in 51..67 || c in 80..82 -> RAIN
                else -> CLOUD
            }
        }
    }
}

/** What the record button of a programme on the Today page does. */
enum class RecordAction { NONE, RECORD, CANCEL, STOP }

object TodayLogic {
    /** On the air at [now] (Unix seconds). */
    fun isOn(start: Double, end: Double, now: Double) = start <= now && end > now

    /** Record / Cancel recording / Stop recording / nothing (no programme, over, or recorded already). */
    fun recordAction(programId: Long?, end: Double, recording: ItemRecording?, now: Double): RecordAction = when {
        programId == null || end <= now -> RecordAction.NONE
        recording == null -> RecordAction.RECORD
        recording.id == null || recording.state == "completed" -> RecordAction.NONE
        recording.state == "recording" -> RecordAction.STOP
        else -> RecordAction.CANCEL
    }

    /** "⏺ planned" / "⏺ recording" / "⏺ recorded", null without a recording. */
    fun recordMark(recording: ItemRecording?): String? = when (recording?.state) {
        null -> null
        "recording" -> T("⏺ recording")
        "processing" -> T("⏺ saving")     // the recording is done, the file is being joined
        "completed" -> T("⏺ recorded")
        else -> T("⏺ planned")
    }

    /** The match the tip points at (null when it is no match tip or the index is gone). */
    fun tipMatch(t: Today): Match? = t.tip?.ref?.match?.let { t.matches.getOrNull(it) }

    /** The film tonight the tip points at. */
    fun tipFilm(t: Today): TonightFilm? = t.tip?.ref?.film?.let { t.films.getOrNull(it) }

    /** The tip is the best film of the day. */
    fun tipHighlight(t: Today): Highlight? = t.highlight?.takeIf { t.tip?.ref?.highlight == true }

    /** "NL: Veronica HD" -> "Veronica HD" (the country prefix off). */
    fun channelLabel(name: String) = name.replace(Regex("^[A-Z]{2}:\\s*"), "")

    /** The channel line of a match: the first channel and how many others there are. */
    fun matchChannels(m: Match): String {
        val cs = m.channels
        if (cs.isEmpty()) return ""
        val first = SourceLogic.matchChannel(cs.first())
        return if (cs.size > 1) "$first +${cs.size - 1}" else first
    }

    /** The channels of a match with the time they are on: "ESPN 1 20:00, ESPN 3 21:00" (a partner one with its badge). */
    fun matchChannelsWithTime(m: Match): String =
        m.channels.joinToString(", ") { c -> SourceLogic.matchChannel(c) + if (c.start > 0) " ${Fmt.time(c.start)}" else "" }

    /** "6°" (rounded), "" without a value. */
    fun degrees(c: Double?): String = c?.let { "${Math.round(it)}°" } ?: ""

    /** The radio row: the last station first, then the others, at most [max]. */
    fun radioRow(stations: List<RadioStation>, lastId: Long?, max: Int = 10): List<RadioStation> {
        val last = stations.firstOrNull { it.id == lastId }
        return (listOfNotNull(last) + stations.filter { it !== last }).take(max)
    }

    /** A provider film for the highlight: the one in the films list (with its progress), else made from what is known. */
    fun highlightFilm(h: Highlight, films: List<Film>): Film =
        films.firstOrNull { it.id == h.id }?.let { if (it.vod == null) it.copy(vod = h.vod) else it }
            ?: Film(id = h.id, kind = "provider", title = h.title, year = h.year, vod = h.vod, poster = h.poster,
                overview = h.overview, rating = h.rating)

    /** The things that change what Today shows (to redraw only when something changed). */
    fun key(t: Today?, cont: List<ContinueItem>?): String =
        (t?.copy(generatedAt = 0.0)?.hashCode() ?: 0).toString() + "/" + (cont?.hashCode() ?: 0)
}

/** A channel ("live", the group key) or a station ("radio", its id) this profile played, at Unix seconds [at]. */
@Serializable
data class RecentItem(val kind: String, val id: String, val at: Double = 0.0)

/** Viewing of one channel per hour of the day (local): 24 decayed seconds, as of [at]. */
@Serializable
data class HourWatch(val h: List<Double> = emptyList(), val at: Double = 0.0)

/**
 * Today for the one watching (webOS logic.js greeting/addRecent/addHourWatch/usualNow, app.js
 * todayHello/lastWatched/notOver/newRecCard/noticeNewEpisodes): plain rules, tested in TodayForTest.
 */
object TodayFor {
    /** "Good morning" (5-12), "Good afternoon" (12-18), "Good evening" (18-24), "Good night" (0-5). */
    fun greeting(hour: Int): String =
        T(if (hour < 5) "Good night" else if (hour < 12) "Good morning" else if (hour < 18) "Good afternoon" else "Good evening")

    /** "Good evening, Tuğçe" (the profile watching), or "Today" without a name. */
    fun hello(name: String?, hour: Int): String = if (name.isNullOrBlank()) T("Today") else "${greeting(hour)}, $name"

    const val RECENT_MAX = 12
    /** Last watched shows at most this many. */
    const val RECENT_SHOWN = 10

    /** [kind] [id] played now: first in the list (once), at most [RECENT_MAX]. */
    fun addRecent(list: List<RecentItem>, kind: String, id: String, at: Double): List<RecentItem> =
        (listOf(RecentItem(kind, id, at)) + list.filter { !(it.kind == kind && it.id == id) }).take(RECENT_MAX)

    /** The recent items still in the lists ([find] null: gone), newest first, at most [RECENT_SHOWN]. */
    fun <T : Any> lastWatched(list: List<RecentItem>, find: (RecentItem) -> T?): List<T> =
        list.mapNotNull(find).take(RECENT_SHOWN)

    /** Half of the viewing at an hour is forgotten after three weeks. */
    const val HOUR_HALF_LIFE = 21 * 86400.0
    /** "Usually on now": at least 20 minutes (weighted) at this hour. */
    const val USUAL_MIN_S = 1200.0
    /** The "Usually on now" row shows with at least this many channels. */
    const val USUAL_ROW_MIN = 2

    private fun hourOf(at: Double, zone: java.time.ZoneId): Int =
        java.time.Instant.ofEpochSecond(at.toLong()).atZone(zone).hour

    private fun decay(since: Double, at: Double) = 0.5.pow(max(0.0, at - since) / HOUR_HALF_LIFE)

    /** +[seconds] of viewing of channel [key] at [at] (its hour of the day in [zone]); the rest decays. */
    fun addHourWatch(hours: Map<String, HourWatch>, key: String, seconds: Double, at: Double,
                     zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Map<String, HourWatch> {
        val e = hours[key]
        val k = if (e == null) 1.0 else decay(e.at, at)
        val h = MutableList(24) { i -> (e?.h?.getOrNull(i) ?: 0.0) * k }
        h[hourOf(at, zone)] += seconds
        return hours + (key to HourWatch(h, at))
    }

    /** The channels usually watched at this hour (the hour before and after count half), best first, at most [max]. */
    fun usualNow(hours: Map<String, HourWatch>, at: Double, max: Int = 8,
                 zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<String> {
        val hr = hourOf(at, zone)
        return hours.mapNotNull { (key, e) ->
            fun v(i: Int) = e.h.getOrNull(i) ?: 0.0
            val s = (v(hr) + 0.5 * (v((hr + 23) % 24) + v((hr + 1) % 24))) * decay(e.at, at)
            if (s >= USUAL_MIN_S) key to s else null
        }.sortedByDescending { it.second }.take(max).map { it.first }
    }

    /** Live now or still to come: the page may have been loaded a while ago (no end: kept). */
    fun notOver(end: Double, now: Double): Boolean = end <= 0 || end > now
    fun matches(t: Today, now: Double): List<Match> = t.matches.filter { notOver(it.end, now) }
    fun films(t: Today, now: Double): List<TonightFilm> = t.films.filter { notOver(it.end, now) }
    fun recordTips(t: Today, now: Double): List<TonightFilm> = t.recordTips.filter { notOver(it.end, now) }

    /** A film tonight or a recording tip as it is now (its recording mark changes after Record / Cancel). */
    fun programme(t: Today?, f: TonightFilm): TonightFilm =
        t?.let { x -> (x.films + x.recordTips).firstOrNull { it.programId != null && it.programId == f.programId } } ?: f

    /** Why Berrie suggests recording it; null for a film tonight. */
    fun tipWhy(f: TonightFilm): String? = when (f.reason) {
        "again" -> T("You recorded it before")
        "alike" -> T("Because you recorded ") + f.because
        else -> null
    }

    /** The tip, unless the match or film it points at is over since the page was loaded. */
    fun tip(t: Today, now: Double): Tip? {
        val tip = t.tip ?: return null
        val end = TodayLogic.tipMatch(t)?.end ?: TodayLogic.tipFilm(t)?.end
        return if (end != null && end <= now) null else tip
    }

    /** The best film of today and the next 2 days; an older server only sends today's. */
    fun highlights(t: Today): List<Highlight> = t.highlights.ifEmpty { listOfNotNull(t.highlight) }

    /** "Today", "Tomorrow", else "Fri 5 Dec" for a highlight's ISO day ("" when unknown). */
    fun highlightDay(iso: String, now: Double, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val d = runCatching { java.time.LocalDate.parse(iso) }.getOrNull() ?: return ""
        val today = java.time.Instant.ofEpochSecond(now.toLong()).atZone(zone).toLocalDate()
        return when (java.time.temporal.ChronoUnit.DAYS.between(today, d)) {
            0L -> T("Today"); 1L -> T("Tomorrow"); -1L -> T("Yesterday")
            else -> java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", I18n.locale()).format(d)
        }
    }

    /** "Today 20:25–22:17 · NL: SBS 9 HD"; from an older server (no start): "Recorded today until 22:17". */
    fun recordingLine(n: NewRecording, now: Double, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        fun at(t: Double) = java.time.Instant.ofEpochSecond(t.toLong()).atZone(zone)
        fun day(t: Double): String {
            val d = at(t).toLocalDate()
            val today = at(now).toLocalDate()
            return when (java.time.temporal.ChronoUnit.DAYS.between(today, d)) {
                0L -> T("Today"); -1L -> T("Yesterday"); 1L -> T("Tomorrow")
                else -> java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", I18n.locale()).format(at(t))
            }
        }
        return if (n.start > 0) listOf(day(n.start) + " " + hm.format(at(n.start)) + "–" + hm.format(at(n.end)), n.channel)
            .filter { it.isNotBlank() }.joinToString(" · ")
        else T("Recorded ") + day(n.end).lowercase(I18n.locale()) + T(" until ") + hm.format(at(n.end))
    }

    /** The told list keeps the last this many episode ids. */
    const val TOLD_MAX = 300

    /** The new episodes not told yet, and the told ids with them (the last [TOLD_MAX]). */
    fun untold(told: List<String>, items: List<NewEpisodes>): Pair<List<NewEpisodes>, List<String>> {
        val known = told.toMutableSet()
        val fresh = items.filter { it.episode.id.isNotBlank() && known.add(it.episode.id) }
        return fresh to (told + fresh.map { it.episode.id }).takeLast(TOLD_MAX)
    }

    /** "New episode: Slow Horses S04 E02", or "3 new episodes of series you follow (Today)"; null for none. */
    fun newEpisodesText(fresh: List<NewEpisodes>): String? = when (fresh.size) {
        0 -> null
        1 -> T("New episode: ") + fresh[0].title + " " + Series.episodeCode(fresh[0].episode.season, fresh[0].episode.episode)
        else -> "${fresh.size}" + T(" new episodes of series you follow (Today)")
    }

    /** The card's line under a new-episodes poster: "S04 E02 · Title". */
    fun newEpisodeLine(n: NewEpisodes): String =
        Series.episodeCode(n.episode.season, n.episode.episode) + if (n.episode.title.isNotBlank()) " · " + n.episode.title else ""

    /** "3 new" / "new" on the poster. */
    fun newBadge(n: NewEpisodes): String = if (n.count > 1) "${n.count}" + T(" new") else T("new")

    /** A suggestion's line: "2019 · Series · ★ 7.8". */
    fun suggestionLine(x: Suggestion): String =
        listOfNotNull(x.year.ifBlank { null }, if (x.type == "series") T("Series") else null, x.rating?.let { "★ $it" }).joinToString(" · ")

    /** A suggested film as a provider film: the one in the films list (with its progress), else made from what is known. */
    fun suggestionFilm(x: Suggestion, films: List<Film>): Film =
        films.firstOrNull { it.id == x.id }?.let { if (it.vod == null) it.copy(vod = x.vod) else it }
            ?: Film(id = x.id, kind = "provider", title = x.title, year = x.year, vod = x.vod, poster = x.poster,
                overview = x.overview, rating = x.rating)

    /** The first new episode of [n] in the series list (with its progress), or one made from what Today knows. */
    fun newEpisode(n: NewEpisodes, shows: List<SeriesShow>): Pair<SeriesShow, SeriesEpisode> {
        val show = shows.firstOrNull { it.id == n.showId }
        val ep = show?.let { s -> Series.episodes(s).firstOrNull { it.id == n.episode.id } }
        if (show != null && ep != null) return show to ep
        val e = SeriesEpisode(n.episode.id, n.episode.vod, n.episode.season, n.episode.episode, n.episode.title)
        return (show ?: SeriesShow(n.showId, n.title, poster = n.poster)) to e
    }

    /** "Following X: new episodes come on Today" / "Not following X any more". */
    fun followText(on: Boolean, title: String): String =
        if (on) T("Following ") + title + T(": new episodes come on Today") else T("Not following ") + title + T(" any more")
}

object Series {
    /** "S01 E03" */
    fun episodeCode(season: Int, episode: Int): String =
        "S" + season.toString().padStart(2, '0') + " E" + episode.toString().padStart(2, '0')

    fun episodeCode(ep: SeriesEpisode) = episodeCode(ep.season, ep.episode)

    fun episodes(show: SeriesShow): List<SeriesEpisode> = show.seasons.flatMap { it.episodes }

    fun episodeById(show: SeriesShow, id: String): SeriesEpisode? = episodes(show).firstOrNull { it.id == id }

    fun showOf(shows: List<SeriesShow>, episodeId: String): SeriesShow? =
        shows.firstOrNull { s -> s.seasons.any { se -> se.episodes.any { it.id == episodeId } } }

    /** The episode after [episodeId] (the next one in the season, else the first of the next season); null at the end. */
    fun nextEpisode(show: SeriesShow, episodeId: String): SeriesEpisode? {
        val all = episodes(show)
        val i = all.indexOfFirst { it.id == episodeId }
        return if (i < 0) null else all.getOrNull(i + 1)
    }

    /** The season to show: the remembered one while the show has it, else the season of the first unwatched episode, else the first. */
    fun seasonFor(show: SeriesShow, remembered: Int?): Int? {
        if (remembered != null && show.seasons.any { it.season == remembered }) return remembered
        return show.seasons.firstOrNull { s -> s.episodes.any { !it.watched } }?.season ?: show.seasons.firstOrNull()?.season
    }

    fun episodesOf(show: SeriesShow, season: Int?): List<SeriesEpisode> =
        show.seasons.firstOrNull { it.season == season }?.episodes ?: emptyList()

    /** The episode to put the focus on: the first not watched. */
    fun firstUnwatched(eps: List<SeriesEpisode>): SeriesEpisode? = eps.firstOrNull { !it.watched }

    /** Where to resume: after the first 30 s and not watched. */
    fun resumeAt(ep: SeriesEpisode): Double? = ep.progress?.takeIf { it.watched == 0 && it.positionS > 30 }?.positionS

    fun fraction(ep: SeriesEpisode): Float {
        val pos = resumeAt(ep) ?: return 0f
        val dur = ep.progress?.durationS ?: 0.0
        return if (dur <= 0) 0f else (pos / dur).toFloat().coerceIn(0f, 1f)
    }

    /** "The Simpsons · S05 E03 · Homer Goes to College" */
    fun episodeTitle(show: SeriesShow, ep: SeriesEpisode): String =
        show.title + " · " + episodeCode(ep) + (ep.title.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")

    /** "1989 · 5 seasons · ★ 8.7" */
    fun infoLine(show: SeriesShow): String {
        val n = show.seasons.size
        return listOfNotNull(show.year.takeIf { it.isNotBlank() }, "$n" + if (n == 1) T(" season") else T(" seasons"),
            show.rating?.takeIf { it > 0 }?.let { "★ " + String.format(java.util.Locale.US, "%.1f", it) }).joinToString(" · ")
    }

    /** An episode as a provider film: plays /vod/<vod>, progress PUT /films/<id>/progress. */
    fun episodeFilm(show: SeriesShow, ep: SeriesEpisode): Film = Film(
        id = ep.id, kind = "provider", title = episodeTitle(show, ep), group = show.title, container = ep.container,
        durationS = ep.progress?.durationS ?: 0.0, progress = ep.progress, vod = ep.vod, poster = show.poster,
        year = show.year, overview = show.overview,
    )

    /** Shows A–Z (one heading per letter), filtered by [query] on the title and year. */
    fun aToZ(shows: List<SeriesShow>, query: String = ""): List<Section<SeriesShow>> =
        shows.filter { Text.matches(it.title + " " + it.year, query) }
            .map { it to Text.sortKey(it.title) }
            .sortedWith(compareBy({ it.second }, { it.first.year }))
            .groupBy({ Text.headingOf(it.second) }, { it.first })
            .map { (l, s) -> Section(l, s) }

    /** The list with the progress of episode [id] replaced (so the ✓ / bar shows before a reload). */
    fun withProgress(list: SeriesList, id: String, p: FilmProgress): SeriesList = list.copy(items = list.items.map { s ->
        if (s.seasons.none { se -> se.episodes.any { it.id == id } }) s
        else s.copy(seasons = s.seasons.map { se -> se.copy(episodes = se.episodes.map { if (it.id == id) it.copy(progress = p) else it }) })
    })
}

/** What a Continue watching item plays. */
sealed class ContinuePlay {
    abstract val positionS: Double
    /** An episode of a known show: plays at the position, with the next episode after it. */
    data class Episode(val show: SeriesShow, val episode: SeriesEpisode, override val positionS: Double) : ContinuePlay()
    /** A provider film (or an episode whose show is not in the list): /vod/<vod>. */
    data class Provider(val film: Film, override val positionS: Double) : ContinuePlay()
    /** A film on the home server. */
    data class HomeFilm(val film: Film, override val positionS: Double) : ContinuePlay()
    /** A recording in the library (id). */
    data class Recording(val recordingId: Long, override val positionS: Double) : ContinuePlay()
    /** Cannot be played from here: show [message]. */
    data class Missing(val message: String) : ContinuePlay() { override val positionS = 0.0 }
}

object Continue {
    /** What [c] plays, like playContinue in the webOS app: [shows] the series, [films] the /films list. */
    fun resolve(c: ContinueItem, shows: List<SeriesShow>, films: List<Film>): ContinuePlay {
        val pos = c.positionS
        when (c.kind) {
            "episode", "provider" -> {
                if (c.kind == "episode") {
                    val show = c.showId?.let { id -> shows.firstOrNull { it.id == id } } ?: Series.showOf(shows, c.id)
                    val ep = show?.let { Series.episodeById(it, c.id) }
                    if (show != null && ep != null) return ContinuePlay.Episode(show, ep, pos)
                }
                val known = films.firstOrNull { it.id == c.id }
                val f = known?.let { if (it.vod == null) it.copy(vod = c.vod) else it } ?: Film(
                    id = c.id, kind = "provider", vod = c.vod, poster = c.poster, durationS = c.durationS,
                    title = c.title + if (c.kind == "episode" && c.subtitle.isNotBlank()) " · " + c.subtitle else "",
                )
                return if (f.vod == null) ContinuePlay.Missing(T("“%s” cannot be played any more", c.title))
                else ContinuePlay.Provider(f, pos)
            }
            "film" -> {
                val f = films.firstOrNull { it.id == c.filmId }
                return if (f != null) ContinuePlay.HomeFilm(f, pos) else ContinuePlay.Missing("“${c.title}”" + T(" is not reachable from here"))
            }
            "recording" -> return c.recordingId?.let { ContinuePlay.Recording(it, pos) }
                ?: ContinuePlay.Missing("“${c.title}”" + T(" is not in the recordings any more"))
        }
        return ContinuePlay.Missing(T("“%s” cannot be played here", c.title))
    }

    /** The second line of a card: the subtitle, else "13:32 of 22:00". */
    fun subtitle(c: ContinueItem): String =
        c.subtitle.ifBlank { if (c.durationS > 0) clock(c.positionS) + T(" of ") + clock(c.durationS) else "" }

    /** "13:32" / "1:02:03" */
    fun clock(seconds: Double): String {
        val s = seconds.toLong().coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}

/** The Adult section's PIN (app/adult.py PIN_LENGTH). */
object AdultPin {
    const val LENGTH = 4
    fun valid(pin: String) = pin.length == LENGTH && pin.all { it in '0'..'9' }

    /** Why a PIN change cannot go (null: it can): the new one twice the same and [LENGTH] digits. */
    fun changeProblem(old: String, new: String, again: String): String? = when {
        old.isEmpty() -> T("Enter the current PIN")
        !valid(new) -> T("The new PIN must be %s digits", LENGTH)
        new != again -> T("The new PINs are not the same")
        else -> null
    }

    /** "12:34" for a video's length, "" without one. */
    fun duration(seconds: Double): String = if (seconds > 0) Continue.clock(seconds) else ""
}

// --- more features (docs/MORE-FEATURES.md) ------------------------------------------------------

/** Film details: the facts line and which id to ask /details with. */
object DetailsLogic {
    /** "1972 · 2 h 55 min · Drama, Crime · ★ 8.7" */
    fun facts(d: Details): String = listOfNotNull(
        d.year.takeIf { it.isNotBlank() },
        d.runtimeMin?.takeIf { it > 0 }?.let { runtime(it) },
        d.genres.takeIf { it.isNotEmpty() }?.joinToString(", "),
        d.rating?.takeIf { it > 0 }?.let { "★ " + "%.1f".format(java.util.Locale.ROOT, it) },
    ).joinToString(" · ")

    fun runtime(min: Int): String = if (min >= 60) T("%s h %s min", min / 60, min % 60) else T("%s min", min)

    /** The trailer to open: the YouTube url (or one made from the key), null without a trailer. */
    fun trailerUrl(d: Details?): String? = d?.trailer?.let { t ->
        t.url.takeIf { it.isNotBlank() } ?: t.youtube.takeIf { it.isNotBlank() }?.let { "https://www.youtube.com/watch?v=$it" }
    }

    /** A provider film / episode is asked by its vod, a home film by its id; archived recordings have no details. */
    fun canAsk(f: Film): Boolean = f.vod != null || (!f.archive && f.kind == "films")
}

/** Subtitles: the languages in the menu and the one turned on by itself. */
object Subtitles {
    val ORDER = listOf("nl", "en", "tr")
    private val NAMES = mapOf("nl" to "NL", "en" to "EN", "tr" to "TR")

    /** "NL", "EN", … for the menu. */
    fun label(lang: String): String = NAMES[lang.lowercase()] ?: lang.uppercase()

    /** The best subtitle per language (the server sorts by downloads), in [order] (nl, en, tr), then others. */
    fun perLanguage(items: List<SubtitleItem>, order: List<String> = ORDER): List<SubtitleItem> =
        items.groupBy { it.lang.lowercase() }.map { (_, l) -> l.maxByOrNull { it.downloads } ?: l.first() }
            .sortedBy { order.indexOf(it.lang.lowercase()).let { i -> if (i < 0) order.size else i } }

    /**
     * The subtitle to turn on by itself (§10): the choice made in the player ([remembered]: "off" or a
     * language) while this film has it; else nothing when [SubtitlePrefs.offByDefault], else the first
     * language of [SubtitlePrefs.order] that this film has.
     */
    fun choose(items: List<SubtitleItem>, remembered: String?, prefs: SubtitlePrefs): SubtitleItem? {
        if (remembered == OFF) return null
        val list = perLanguage(items, prefs.order)
        if (!remembered.isNullOrBlank()) list.firstOrNull { it.lang.equals(remembered, ignoreCase = true) }?.let { return it }
        if (prefs.offByDefault) return null
        return prefs.order.firstNotNullOfOrNull { l -> list.firstOrNull { it.lang.equals(l, ignoreCase = true) } }
    }

    /** The subtitle to turn on by itself: the language used last ([remembered]) when this film has it. */
    fun auto(items: List<SubtitleItem>, remembered: String?): SubtitleItem? {
        if (remembered.isNullOrBlank() || remembered == OFF) return null
        return perLanguage(items).firstOrNull { it.lang.equals(remembered, ignoreCase = true) }
    }

    /** Remembered as "off" when the viewer turned subtitles off. */
    const val OFF = "off"
}

/** Reminders 2 minutes before the start: "Starts in 2 min — Watch / Close". */
object ReminderLogic {
    const val BEFORE_S = 120.0

    /** The reminders to show now: starting within [BEFORE_S] (or started less than a minute ago), not shown yet. */
    fun due(items: List<ServerReminder>, now: Double, shown: Set<Long>): List<ServerReminder> =
        items.filter { it.programId !in shown && it.start - now <= BEFORE_S && now - it.start < 60 }

    /** "Starts in 2 min" / "Starts now" */
    fun startsText(r: ServerReminder, now: Double): String {
        val min = kotlin.math.ceil((r.start - now) / 60.0).toInt()
        return if (min <= 0) T("Starts now") else T("Starts in %s min", min)
    }

    /** When the alarm for [r] goes off (seconds). */
    fun alarmAt(r: ServerReminder): Double = r.start - BEFORE_S

    /** A reminder kept on the device (an older server without /reminders) in the server's shape. */
    fun of(p: Programme, channel: String) = ServerReminder(p.id, p.channelId, channel, p.title, p.start, p.end)
}

/** Search everything: at least 2 letters. */
object SearchLogic {
    const val MIN = 2
    fun valid(q: String) = q.trim().length >= MIN

    /** A search programme marked with a new reminder / recording at once (before the next search). */
    fun withReminder(r: SearchResult, programId: Long, on: Boolean) =
        r.copy(programmes = r.programmes.map { if (it.id == programId) it.copy(reminder = on) else it })

    fun withRecording(r: SearchResult, programId: Long, rec: ItemRecording?) =
        r.copy(programmes = r.programmes.map { if (it.id == programId) it.copy(recording = rec) else it })
}

/** Play on another device of the same account. */
object CastLogic {
    const val HELLO_EVERY_MS = 60_000L
    const val POLL_EVERY_MS = 4_000L

    fun live(channelId: Long) = CastItem("live", channelId = channelId)
    fun recording(id: Long) = CastItem("recording", recordingId = id)
    fun radio(stationId: Long) = CastItem("radio", stationId = stationId)

    /** A film: a provider film by its vod (an episode with its show), a home film by its id. */
    fun film(f: Film, showId: String? = null): CastItem? = when {
        f.vod != null && showId != null -> CastItem("episode", vod = f.vod, showId = showId)
        f.vod != null -> CastItem("provider", vod = f.vod)
        f.archive || f.provider -> null
        else -> CastItem("film", filmId = f.id)
    }

    /** "Living room TV · TV", with what it plays. */
    fun kindLabel(kind: String) = when (kind) {
        "webos" -> "LG TV"; "androidtv" -> "Android TV"; "phone" -> T("Phone"); "desktop" -> T("Computer"); else -> kind
    }

    /** A random id kept on the device. */
    fun newDeviceId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(20)
}

/** Radio "Played before": artist and song, and where to look the song up. */
object SongLogic {
    /** (artist, song): the server's fields, else split from the raw "Artist - Song". */
    fun parts(s: RadioSong): Pair<String, String> {
        if (s.title.isNotBlank() || s.artist.isNotBlank()) return s.artist to s.title
        val (title, artist) = Radio.split(s.raw)
        return artist to title
    }

    fun line(s: RadioSong): String = parts(s).let { (a, t) -> listOf(a, t).filter { it.isNotBlank() }.joinToString(" – ").ifBlank { s.raw } }

    private fun query(s: RadioSong) = parts(s).let { (a, t) -> "$a $t".trim().ifBlank { s.raw } }

    fun spotifyUrl(s: RadioSong): String = "https://open.spotify.com/search/" + java.net.URLEncoder.encode(query(s), "UTF-8").replace("+", "%20")
    fun youtubeUrl(s: RadioSong): String = "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(query(s), "UTF-8")
}

/** Downloads (Android phone): room on the device and the progress kept while offline. */
object DownloadLogic {
    const val RESERVE = 500L * 1024 * 1024

    /** Room for a file of [size] bytes: the size + 500 MB must be free (an unknown size: only the reserve). */
    fun enoughSpace(free: Long, size: Long?): Boolean = free >= (size ?: 0L) + RESERVE

    /** Progress saved offline, one per film/recording: the newest wins. */
    @Serializable
    data class PendingProgress(val key: String, val positionS: Double, val durationS: Double, val watched: Boolean, val at: Double)

    fun merge(list: List<PendingProgress>, p: PendingProgress): List<PendingProgress> {
        val old = list.firstOrNull { it.key == p.key }
        return if (old != null && old.at > p.at) list else list.filter { it.key != p.key } + p
    }
}

/** The clock on a TV screen: "HH:MM", 24 h, local time; [msToNextMinute] to update on the minute. */
object Clock {
    fun text(nowMs: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        java.time.Instant.ofEpochMilli(nowMs).atZone(zone).let { "%02d:%02d".format(it.hour, it.minute) }

    fun msToNextMinute(nowMs: Long = System.currentTimeMillis()): Long = 60_000L - (nowMs % 60_000L)
}

// --- round 3 (docs/MORE-FEATURES.md §8–11): ears only, equal volume, subtitle settings, voice ----

/** §8 Ears only: sound only with the screen off. */
object EarsOnly {
    val SAVING get() = T("≈ 0.1 GB/hour instead of ≈ 2–3 GB")
    /** Said once when the server has no sound-only stream (404 or any error): the normal stream without its picture. */
    val FALLBACK get() = T("Sound only from the normal stream: the picture is off, but it still downloads (no data saved)")

    /** The line under "Ears only": what it saves (live from the sound-only stream), or that it saves nothing. */
    fun note(live: Boolean, fallback: Boolean): String = when {
        live && !fallback -> T("Sound only · %s", SAVING)
        else -> T("Sound only · the picture is off (same data)")
    }
}

/** §9 Equal volume (TVs): a compressor on the sound, with a limiter at night. */
object EqualVolume {
    const val OFF = "off"
    const val EVEN = "even"
    const val NIGHT = "night"
    val MODES get() = listOf(OFF to T("Off"), EVEN to T("Even"), NIGHT to T("Night"))
    val FAILED get() = T("Equal volume does not work on this channel")

    /** A compressor ([thresholdDb], [ratio], times in ms, [makeupDb]) and an optional limiter. */
    data class Params(
        val thresholdDb: Float, val ratio: Float, val kneeDb: Float, val attackMs: Float, val releaseMs: Float,
        val makeupDb: Float, val limiter: Boolean, val limiterThresholdDb: Float,
    )

    /** A stored value as one of the modes (unknown: off). */
    fun of(mode: String?): String = mode?.lowercase()?.takeIf { m -> MODES.any { it.first == m } } ?: OFF

    fun label(mode: String?): String = MODES.first { it.first == of(mode) }.second

    /** Even: −24 dB, 4:1, makeup gain. Night: −36 dB, 12:1, more makeup, and a limiter that keeps the peaks low. Off: null. */
    fun params(mode: String?): Params? = when (of(mode)) {
        EVEN -> Params(thresholdDb = -24f, ratio = 4f, kneeDb = 6f, attackMs = 10f, releaseMs = 250f, makeupDb = 6f, limiter = false, limiterThresholdDb = 0f)
        NIGHT -> Params(thresholdDb = -36f, ratio = 12f, kneeDb = 6f, attackMs = 5f, releaseMs = 200f, makeupDb = 10f, limiter = true, limiterThresholdDb = -8f)
        else -> null
    }
}

/** §10 Subtitle settings, kept per device. */
@Serializable
data class SubtitlePrefs(
    /** The languages in the order they are tried (nl, en, tr). */
    val order: List<String> = Subtitles.ORDER,
    /** No subtitles unless chosen in the player. */
    val offByDefault: Boolean = true,
    val size: String = "normal",        // small | normal | large | xlarge
    val style: String = "box",          // box | shadow | yellow
    val position: String = "bottom",    // bottom | higher
)

/** How subtitles look on Android (SubtitleView) and in mpv. */
object SubtitleStyle {
    val SIZES get() = listOf("small" to T("Small"), "normal" to T("Normal"), "large" to T("Large"), "xlarge" to T("Extra large"))
    val STYLES get() = listOf("box" to T("White on dark box"), "shadow" to T("White with shadow"), "yellow" to T("Yellow with shadow"))
    val POSITIONS get() = listOf("bottom" to T("Bottom"), "higher" to T("Slightly higher"))

    /** The order with every known language once (an old or broken value is repaired). */
    fun order(o: List<String>): List<String> {
        val known = o.map { it.lowercase() }.filter { it in Subtitles.ORDER }.distinct()
        return known + Subtitles.ORDER.filter { it !in known }
    }

    /** [lang] one place earlier in the order. */
    fun moveUp(o: List<String>, lang: String): List<String> {
        val l = order(o).toMutableList()
        val i = l.indexOf(lang.lowercase())
        if (i > 0) { l[i] = l[i - 1]; l[i - 1] = lang.lowercase() }
        return l
    }

    fun scale(p: SubtitlePrefs): Float = when (p.size) { "small" -> 0.8f; "large" -> 1.3f; "xlarge" -> 1.6f; else -> 1f }

    /** Android SubtitleView: text size as a fraction of the picture height (media3's default is 0.0533). */
    fun fraction(p: SubtitlePrefs): Float = 0.0533f * scale(p)

    /** Android SubtitleView: the space under the text (media3's default is 0.08). */
    fun bottomPadding(p: SubtitlePrefs): Float = if (p.position == "higher") 0.18f else 0.08f

    /** Text colour, ARGB. */
    fun foreground(p: SubtitlePrefs): Long = if (p.style == "yellow") 0xFFFFE14DL else 0xFFFFFFFFL

    /** Box behind the text, ARGB (transparent with a shadow). */
    fun background(p: SubtitlePrefs): Long = if (p.style == "box") 0xB3000000L else 0x00000000L

    fun shadow(p: SubtitlePrefs): Boolean = p.style != "box"

    /** "#AARRGGBB" for mpv. */
    fun mpvColor(argb: Long): String = "#" + "%08X".format(argb and 0xFFFFFFFFL)

    /**
     * mpv properties, in this order (each set on its own: a property this mpv does not know is skipped).
     * `sub-border-style` exists from mpv 0.37; older versions draw the box from `sub-back-color` + the shadow offset.
     */
    fun mpv(p: SubtitlePrefs): List<Pair<String, Any>> {
        val box = p.style == "box"
        return listOf(
            "sub-font-size" to Math.round(55 * scale(p)),
            "sub-color" to mpvColor(foreground(p)),
            "sub-border-style" to if (box) "background-box" else "outline-and-shadow",
            "sub-back-color" to mpvColor(if (box) background(p) else 0xA0000000L),
            "sub-shadow-color" to mpvColor(0xA0000000L),
            "sub-border-size" to if (box) 0 else 2,
            "sub-shadow-offset" to if (box) 0 else 2,
            "sub-pos" to if (p.position == "higher") 88 else 100,
        )
    }
}

/** §11 Voice via the phone: what was said → what to search, where to play it, and the best hit. */
object Voice {
    const val UNDO_S = 5
    enum class Target { TV, HERE, ANY }
    data class Ask(val query: String, val target: Target)

    private val TO_TV = listOf("on the tv", "on tv", "on the television", "op de tv", "op tv", "op de televisie", "op televisie",
        "televizyonda", "tv'de", "tvde")
    private val TO_HERE = listOf("here", "on this phone", "on my phone", "hier", "op mijn telefoon", "op deze telefoon", "burada", "telefonda")
    private val COMMANDS = listOf(
        // nl
        "ik wil", "zet", "aan", "op", "de tv", "speel", "kijken", "kijk", "naar", "graag", "alsjeblieft",
        // en
        "i want to", "i want", "put on", "play", "watch", "switch to", "please",
        // tr
        "aç", "izle", "koy", "lütfen", "açar mısın",
    )
    private val edges = Regex("^[\\p{P}\\p{S}]+|[\\p{P}\\p{S}&&[^']]+$")

    private fun words(s: String): List<String> = s.trim().split(Regex("\\s+")).map { it.replace(edges, "") }.filter { it.isNotEmpty() }
    private fun phrases(list: List<String>) = list.map { words(Text.fold(it)) }.sortedByDescending { it.size }

    private val tvPhrases = phrases(TO_TV)
    private val herePhrases = phrases(TO_HERE)
    private val commandPhrases = phrases(COMMANDS)

    private fun indexOf(folded: List<String>, p: List<String>): Int {
        if (p.isEmpty() || p.size > folded.size) return -1
        for (i in 0..folded.size - p.size) if (folded.subList(i, i + p.size) == p) return i
        return -1
    }

    /** "Zet NPO 1 aan op de tv" → ("NPO 1", TV); "play Slow Türk here" → ("Slow Türk", HERE). */
    fun parse(text: String): Ask {
        var orig = words(text)
        var folded = orig.map { Text.fold(it) }
        var target = Target.ANY
        // where: anywhere in the sentence
        for ((list, t) in listOf(tvPhrases to Target.TV, herePhrases to Target.HERE)) {
            for (p in list) {
                while (true) {
                    val i = indexOf(folded, p)
                    if (i < 0) break
                    target = t
                    orig = orig.subList(0, i) + orig.subList(i + p.size, orig.size)
                    folded = folded.subList(0, i) + folded.subList(i + p.size, folded.size)
                }
            }
        }
        // command words: only at the start and the end ("Op1" or a title with "op" in the middle stays)
        var changed = true
        while (changed && folded.isNotEmpty()) {
            changed = false
            for (p in commandPhrases) {
                if (folded.size >= p.size && folded.subList(0, p.size) == p && folded.size > p.size) {
                    orig = orig.drop(p.size); folded = folded.drop(p.size); changed = true; break
                }
                if (folded.size > p.size && folded.subList(folded.size - p.size, folded.size) == p) {
                    orig = orig.dropLast(p.size); folded = folded.dropLast(p.size); changed = true; break
                }
            }
        }
        return Ask(orig.joinToString(" "), target)
    }

    /** One thing the search found. */
    sealed class Hit {
        abstract val label: String
        data class Programme(val p: SearchProgramme) : Hit() { override val label get() = p.title + (p.channel.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") }
        data class Channel(val c: SearchChannel) : Hit() { override val label get() = c.name }
        data class Film(val f: SearchFilm) : Hit() { override val label get() = f.title + (f.year.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") }
        data class Show(val s: SearchShow) : Hit() { override val label get() = s.title + (s.year.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") }
        data class Station(val s: SearchStation) : Hit() { override val label get() = s.name }
    }

    sealed class Choice {
        data class One(val hit: Hit) : Choice()
        /** Several equally good hits: a short list to pick from. */
        data class Pick(val hits: List<Hit>) : Choice()
        data object None : Choice()
    }

    const val PICK_MAX = 6
    private val prefix = Regex("^[a-z]{2,3}\\s*[:|]\\s*")
    private val quality = Regex("\\b(fhd|uhd|hd|sd|4k|hevc|raw|backup)\\b")

    /** A channel name without its country prefix and quality ("NL: ESPN 1 FHD" → "espn 1"). */
    fun core(name: String): String = Text.fold(name).replace(prefix, "").replace(quality, " ").replace(Regex("[^a-z0-9]+"), " ").trim()

    /**
     * The best hit for [query] in [r]: a programme on now (its channel) → a channel → a film → a series → a radio
     * station. The first kind with hits decides: one hit, or the one whose name is exactly what was said, plays;
     * otherwise up to [PICK_MAX] to pick from.
     */
    fun choose(r: SearchResult, query: String, now: Double): Choice {
        val q = core(query)
        val kinds: List<List<Pair<String, Hit>>> = listOf(
            r.programmes.filter { it.start <= now && now < it.end }.distinctBy { it.channelId }.map { core(it.title) to Hit.Programme(it) },
            r.channels.map { core(it.name) to Hit.Channel(it) }.distinctBy { it.first },
            r.films.map { core(it.title) to Hit.Film(it) },
            r.series.map { core(it.title) to Hit.Show(it) },
            r.radio.map { core(it.name) to Hit.Station(it) },
        )
        val hits = kinds.firstOrNull { it.isNotEmpty() } ?: return Choice.None
        if (hits.size == 1) return Choice.One(hits[0].second)
        val exact = hits.filter { it.first == q }
        return when {
            exact.size == 1 -> Choice.One(exact[0].second)
            exact.size > 1 -> Choice.Pick(exact.take(PICK_MAX).map { it.second })
            else -> Choice.Pick(hits.take(PICK_MAX).map { it.second })
        }
    }

    /** Where to play: this phone, a device, or ask (the devices to offer). */
    sealed class Where {
        data object Here : Where()
        data class Device(val device: CastDevice) : Where()
        data class Ask(val devices: List<CastDevice>) : Where()
    }

    fun isTv(d: CastDevice) = d.kind == "webos" || d.kind == "androidtv"

    /**
     * "here" → this phone; "on the TV" → the TV cast to last, else the only TV seen, else ask (the TVs);
     * nothing said → the device cast to last, else the only TV seen, else ask (no devices at all: here).
     */
    fun where(target: Target, devices: List<CastDevice>, lastCastId: String?): Where {
        val tvs = devices.filter { isTv(it) }
        val last = devices.firstOrNull { it.deviceId == lastCastId }
        return when (target) {
            Target.HERE -> Where.Here
            Target.TV -> last?.takeIf { isTv(it) }?.let { Where.Device(it) } ?: tvs.singleOrNull()?.let { Where.Device(it) } ?: Where.Ask(tvs)
            Target.ANY -> last?.let { Where.Device(it) } ?: tvs.singleOrNull()?.let { Where.Device(it) }
                ?: if (devices.isEmpty()) Where.Here else Where.Ask(devices)
        }
    }

    /** What to cast for [hit] ([upNext]: the episode of a show to play; null for a show without one). */
    fun item(hit: Hit, upNext: SeriesEpisode? = null): CastItem? = when (hit) {
        is Hit.Programme -> CastLogic.live(hit.p.channelId)
        is Hit.Channel -> CastLogic.live(hit.c.channelId)
        is Hit.Film -> if (hit.f.vod != null) CastItem("provider", vod = hit.f.vod) else CastItem("film", filmId = hit.f.id)
        is Hit.Show -> upNext?.vod?.let { CastItem("episode", vod = it, showId = hit.s.id) }
        is Hit.Station -> CastLogic.radio(hit.s.id)
    }

    /** The episode of a show to play next: the first not watched (else the first). */
    fun upNext(show: SeriesShow): SeriesEpisode? = Series.episodes(show).let { all -> all.firstOrNull { !it.watched } ?: all.firstOrNull() }

    /** "Playing NPO 1 on Living room TV" */
    fun playing(hit: Hit, where: String): String = T("Playing %s on %s", hit.label, where)
}

/** §12 Google Cast from the phone (Default Media Receiver): the request, and how to load the answer. */
object GoogleCastLogic {
    /** The Default Media Receiver: no receiver app of our own. */
    const val RECEIVER = "CC1AD845"

    /** Films and recordings start at [positionS] (the server cuts there); live and radio at the edge. */
    fun request(item: CastItem, positionS: Double): GoogleCastRequest =
        GoogleCastRequest(item, if (item.kind == "live" || item.kind == "radio") 0.0 else positionS.coerceAtLeast(0.0))

    fun live(a: GoogleCastAnswer): Boolean = a.streamType.equals("LIVE", ignoreCase = true)

    fun audio(a: GoogleCastAnswer): Boolean = a.contentType.lowercase().startsWith("audio/")

    fun hls(a: GoogleCastAnswer): Boolean = a.contentType.lowercase().let { "mpegurl" in it } || a.url.substringBefore('?').endsWith(".m3u8")

    /**
     * Where the receiver starts, in seconds: an HLS / remuxed stream already starts at the position the
     * server was given (ffmpeg -ss), so 0; a file played as is (video/mp4, mp3) is seeked by the receiver.
     */
    fun startAt(a: GoogleCastAnswer, positionS: Double): Double = if (live(a) || hls(a)) 0.0 else positionS.coerceAtLeast(0.0)

    /** The toast for a failed request: the server's reason for NOT_CASTABLE, else a general line. */
    fun error(code: String?, message: String?): String = when {
        code == "NOT_CASTABLE" && !message.isNullOrBlank() -> T(message)
        code == "NOT_CASTABLE" -> T("This cannot be played on a Cast device")
        code == "NOT_FOUND" -> T("The server cannot cast this (no Google Cast support yet)")
        else -> T("Could not cast: ") + (message?.let { T(it) } ?: T("unknown error"))
    }
}

// --- pause & rewind live TV (app/timeshift.py; webOS liveAt, behind, tsPlay, tsSeek, tsProgrammeStart) --------

/**
 * While a channel plays, the Pi keeps its last part on disk (up to `keep_seconds`, 90 min; less after a restart
 * of the buffer: from [TimeshiftState.since] on). All moments here are **server** unix seconds: [serverNow] adds
 * the difference with the device clock seen in the last lease answer.
 */
object Timeshift {
    /** ◀ ▶ (and ⏪ ⏩): this many seconds back / forward. */
    const val STEP = 30.0
    /** Less than this behind live counts as live (a start from the buffer would only lose a few seconds). */
    const val LIVE_SLACK = 8.0
    /** The lease is renewed this often (the Pi keeps it for 180 s). */
    const val RENEW_MS = 60_000L

    /** Server time minus device time, from a lease answer (0 when unknown). */
    fun skew(state: TimeshiftState, deviceNow: Double): Double = if (state.now > 0) state.now - deviceNow else 0.0

    fun serverNow(deviceNow: Double, skew: Double) = deviceNow + skew

    /**
     * The moment of the broadcast on screen: [pausedAt] while paused, else the start of the stream from the
     * buffer ([shiftAt]) plus the seconds played of it, else live ([now]).
     */
    fun onScreen(now: Double, pausedAt: Double?, shiftAt: Double?, playedS: Double): Double = when {
        pausedAt != null -> pausedAt
        shiftAt != null -> minOf(now, shiftAt + playedS.coerceAtLeast(0.0))
        else -> now
    }

    /** Seconds behind live. */
    fun behind(now: Double, at: Double): Double = (now - at).coerceAtLeast(0.0)

    /** Where a start from the buffer really starts: null = live (nearly now, or no buffer), else not before [since]. */
    fun startAt(now: Double, since: Double, at: Double, ok: Boolean): Double? =
        if (!ok || at >= now - LIVE_SLACK) null else maxOf(if (since > 0) since else at, at)

    /** ◀ ▶: [from] moved by [delta] seconds, kept between the oldest moment kept ([since]) and now. */
    fun seek(now: Double, since: Double, from: Double, delta: Double): Double =
        minOf(now, if (since > 0) maxOf(minOf(since, from), from + delta) else from + delta)

    /** The programme on now can be watched from its start when the buffer goes back that far. */
    fun canStartProgramme(since: Double, programmeStart: Double?, ok: Boolean): Boolean =
        ok && since > 0 && programmeStart != null && programmeStart >= since

    /** "−01:23" / "−1:02:03" */
    fun minus(seconds: Double): String {
        val s = seconds.toLong().coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return "−" + if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }

    /** The player bar: "Live", "−01:23 behind live". */
    fun behindText(seconds: Double): String = if (seconds < LIVE_SLACK) T("Live") else minus(seconds) + T(" behind live")

    /** The whole line: "⏸ Paused · −02:00 behind live", "⏪ −03:30 behind live" (seeking), "⏵ −01:00 behind live". */
    fun barText(now: Double, at: Double, paused: Boolean, seekAt: Double?, onScreen: Double): String {
        val icon = when {
            paused -> T("⏸ Paused · ")
            seekAt != null -> if (seekAt >= onScreen) "⏩ " else "⏪ "
            else -> "⏵ "
        }
        return icon + behindText(behind(now, seekAt ?: at))
    }
}

// --- skipping ads in recordings (app/adskip.py; webOS Logic.adAt) ------------------------------------------------

object AdSkip {
    /** The ad break playing at second [t] of a recording, if any; not in its last 3 seconds. */
    fun at(ads: List<AdBreak>, t: Double): AdBreak? = ads.firstOrNull { t >= it.startS && t < it.endS - 3 }

    /** "Ads skipped (1:45)": what a press skips from [t]. */
    fun skippedText(a: AdBreak, t: Double): String = T("Ads skipped (") + Continue.clock(a.endS - maxOf(a.startS, t)) + ")"
}

// --- radio: pause & rewind (app/radio_shift.py) and synced lyrics (app/lyrics.py) ----------------------------------

/** A title change in the relay's buffer, in stream seconds ([exact]: the song really began there). */
@Serializable
data class RadioSongAt(
    @SerialName("at_s") val atS: Double = 0.0,
    val title: String = "",
    val exact: Boolean = false,
)

/** GET <relay>/viz?s=<id>&pos=1: where live is in this device's buffer, the oldest second kept, the title changes. */
@Serializable
data class RadioPos(
    @SerialName("live_s") val liveS: Double = 0.0,
    @SerialName("since_s") val sinceS: Double = 0.0,
    val ended: Boolean = false,
    val songs: List<RadioSongAt> = emptyList(),
)

/** GET /lyrics?title=Artist - Title: [lines] are [seconds, text] pairs (timed); [plain] the words without times. */
@Serializable
data class Lyrics(
    val found: Boolean = false,
    val artist: String = "",
    val title: String = "",
    val lines: List<JsonArray> = emptyList(),
    val plain: String = "",
    @SerialName("duration_s") val durationS: Double = 0.0,
    val instrumental: Boolean = false,
) {
    /** The timed lines as (seconds, text). */
    fun timed(): List<Pair<Double, String>> =
        lines.mapNotNull { a ->
            val t = (a.getOrNull(0) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null
            t to ((a.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: "")
        }
}

/**
 * Pause and rewind the radio (webOS rsPos, rsBehind, rsPause, rsResume, rsSeek): the relay keeps the last hour of the
 * station in a buffer on the Pi; the device plays it from any stream second (`&from=<s>`). Stream time = the second
 * the current source started at + the seconds played of it.
 */
object RadioShift {
    /** ◀ ▶ (⏪ ⏩): as live TV. */
    const val STEP = Timeshift.STEP
    /** Less than this behind live counts as live (webOS: 3 s). */
    const val LIVE_SLACK = 3.0
    /** A pause shorter than this just plays on (the connection still holds the sound); longer: from the buffer. */
    const val SHORT_PAUSE_MS = 10_000L
    /** Presses of ◀ ▶ add up; the jump comes this long after the last one. */
    const val SEEK_DELAY_MS = 800L

    /** A new id for this device's buffer on the Pi (radio_viz.VIZ_ID: [a-z0-9]{6,32}). */
    fun newId(rnd: kotlin.random.Random = kotlin.random.Random.Default): String {
        val abc = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..16).map { abc[rnd.nextInt(abc.length)] }.joinToString("")
    }

    /** The station through the buffer: [relay] is the absolute relay URL (GET /radio/<id>/relay), from stream second [from]. */
    fun streamUrl(relay: String, id: String, from: Double? = null): String =
        "$relay?viz=$id&dim=1" + (from?.let { "&from=" + secs(it) } ?: "")

    /** The buffer's position, levels and stop URL base (add &pos=1 / &stop=1&end=1). */
    fun vizUrl(relay: String, id: String): String = "$relay/viz?s=$id"

    private fun secs(s: Double): String = String.format(java.util.Locale.ROOT, "%.2f", maxOf(0.0, s))

    /** Stream time now: the start of the current source plus what was played of it. */
    fun time(offset: Double, playedS: Double): Double = offset + playedS.coerceAtLeast(0.0)

    /** Live in stream seconds now: the last answer plus the seconds since it ([fallback]: no answer yet). */
    fun liveNow(pos: RadioPos?, secondsSince: Double, fallback: Double): Double =
        if (pos == null) fallback else pos.liveS + secondsSince.coerceAtLeast(0.0)

    /** Seconds behind live: paused, or playing from the buffer (live itself starts a little behind: shown as live). */
    fun behind(liveNow: Double, time: Double, pausedAt: Double?, shifted: Boolean): Double = when {
        pausedAt != null -> (liveNow - pausedAt).coerceAtLeast(0.0)
        shifted -> (liveNow - time).coerceAtLeast(0.0)
        else -> 0.0
    }

    /** Where to go on after a pause: not before the oldest second kept (over an hour: the oldest). */
    fun resumeAt(pausedAt: Double, pos: RadioPos?): Double = maxOf(pos?.sinceS ?: 0.0, pausedAt)

    /** A short pause plays on from the open connection. */
    fun shortPause(pausedWallMs: Long, nowMs: Long): Boolean = nowMs - pausedWallMs < SHORT_PAUSE_MS

    /** ◀ ▶: [from] moved by [delta], kept between the oldest second kept and live. */
    fun seek(from: Double, delta: Double, since: Double, liveNow: Double): Double =
        maxOf(since, minOf(from + delta, liveNow))

    fun isLive(liveNow: Double, at: Double): Boolean = liveNow - at < LIVE_SLACK

    /** "Live" / "−01:23 behind live" (as the live TV bar). */
    fun behindText(seconds: Double): String = if (seconds < LIVE_SLACK) T("Live") else Timeshift.minus(seconds) + T(" behind live")

    /** The station line: "⏸ Paused · −01:23 behind live", "−00:30 behind live", "" (live, playing). */
    fun stateText(paused: Boolean, behind: Double): String {
        val parts = mutableListOf<String>()
        if (paused) parts += T("⏸ Paused")
        if (behind >= LIVE_SLACK) parts += behindText(behind)
        return parts.joinToString(" · ")
    }

    /** The song playing at stream second [t] (null: none known, or news/ads: no title). webOS Logic.songAt. */
    fun songAt(songs: List<RadioSongAt>, t: Double): RadioSongAt? {
        var cur: RadioSongAt? = null
        for (s in songs) if (s.atS <= t + 0.01) cur = s else break
        return cur?.takeIf { it.title.isNotEmpty() }
    }

    /** The timed line sung [s] seconds into the song (-1: before the first). webOS Logic.lyricLine. */
    fun lyricLine(lines: List<Pair<Double, String>>, s: Double): Int {
        var k = -1
        for ((i, l) in lines.withIndex()) if (l.first <= s) k = i else break
        return k
    }

    /**
     * The title to show: live, what the station says now ([live]); behind live, the song at the moment playing
     * when the buffer knows its title changes ("" between songs: news, ads).
     */
    fun titleAt(songs: List<RadioSongAt>, t: Double, behind: Double, live: String): String =
        if (behind < LIVE_SLACK || songs.isEmpty()) live else songAt(songs, t)?.title ?: ""
}

/** What the lyrics view shows (webOS tickLyrics): a note, or timed lines around the current one, or plain words. */
data class LyricsShown(
    val key: String,
    val note: String? = null,
    /** Timed: the window of lines ("" = an empty row) and which of them is sung now (-1: none). */
    val lines: List<String> = emptyList(),
    val current: Int = -1,
    /** Untimed: the words, and how far into the song (0..1) to scroll them. */
    val plain: String? = null,
    val frac: Double = 0.0,
)

object LyricsLogic {
    enum class Load { LOADING, DONE, ERROR }

    /**
     * [song]: the song at stream second [t] (null: none known; [songsKnown]: the buffer answered); [load]/[data]: its
     * lyrics. Timed lines need an exact start; else the plain words scroll along the song ([noStart]: not at all).
     * [before]/[after]: lines shown around the current one.
     */
    fun shown(song: RadioSongAt?, songsKnown: Boolean, noStart: Boolean, load: Load, data: Lyrics?, t: Double,
              before: Int = 2, after: Int = 3): LyricsShown {
        if (song == null) return LyricsShown("none", note = if (songsKnown) T("Lyrics come with the next song") else T("Looking for the song…"))
        val title = song.title
        if (load == Load.LOADING) return LyricsShown("load$title", note = T("Looking up the lyrics of ") + title + "…")
        if (data == null || !data.found) return LyricsShown("nf$title", note = T("No lyrics found for ") + title)
        if (data.instrumental) return LyricsShown("ins$title", note = "♪ $title" + T(" — instrumental"))
        val since = t - song.atS
        val timed = data.timed()
        if (song.exact && timed.isNotEmpty()) {
            val k = RadioShift.lyricLine(timed, since)
            val rows = (k - before..k + after).map { i -> if (i < 0 || i >= timed.size) "" else timed[i].second.ifBlank { "♪" } }
            return LyricsShown("l$title$k", lines = rows, current = if (k >= 0) before else -1)
        }
        val text = data.plain.ifBlank { timed.joinToString("\n") { it.second } }
        val frac = if (noStart || data.durationS <= 0) 0.0 else (since / data.durationS).coerceIn(0.0, 1.0)
        return LyricsShown("p$title" + Math.round(frac * 200), plain = text, frac = frac)
    }
}

/**
 * "A new version is available" in the notification center (Android) or the tray (desktop): once per
 * new version. Android counts version codes, the desktop compares version names (2026.12.24).
 */
object UpdateNotice {
    /** Release [latest] is newer than the [installed] code and was not told about yet ([notified]: the last code told). */
    fun due(latest: Int, installed: Int, notified: Int): Boolean = latest > installed && latest > notified

    /** The same by version name; [notified] null or blank: none told yet. */
    fun due(latest: String, installed: String, notified: String?): Boolean =
        newer(latest, installed) && (notified.isNullOrBlank() || newer(latest, notified))

    /** "2026.12.24" newer than "2026.12.23" (numbers per part; a missing part is 0). */
    fun newer(a: String, b: String): Boolean {
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
