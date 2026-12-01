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

object Radio {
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

    /** The station [step] places on from [current] (wraps round), for up/down and CH+/CH−. */
    fun step(items: List<RadioStation>, current: RadioStation, step: Int): RadioStation {
        if (items.isEmpty()) return current
        val i = items.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
        return items[((i + step) % items.size + items.size) % items.size]
    }
}

/** The visualizer modes of the full-screen radio player, in the order left/right steps through them. */
enum class VisMode(val label: String) { SPECTRUM("Spectrum"), WAVE("Wave"), PLASMA("Plasma"), DIMMED("Dimmed") }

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
        Regex("^NL\\s*[:|]", RegexOption.IGNORE_CASE).containsMatchIn(g.name) || g.group.startsWith("netherland", true) -> "nl"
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
            Section("Most watched", top),
            Section("Nederland", byOrder(rest.filter { countryOf(it) == "nl" }, NL_ORDER)),
            Section("Türkiye", byOrder(rest.filter { countryOf(it) == "tr" }, TR_ORDER)),
            Section("Other", rest.filter { countryOf(it).isEmpty() }.sortedBy { it.number }),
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
        Regex("^netherland\\s*-\\s*algemeen$", RegexOption.IGNORE_CASE),
        Regex("^netherland\\s*-\\s*sport$", RegexOption.IGNORE_CASE),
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
        if (favs.isNotEmpty()) out += ChannelTab(FAVOURITES, "★ Favourites", Favourites.order(favs, watch, at))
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
    fun message(next: Channel) = "${variant.quality.ifBlank { "This quality" }} does not run now · ${next.quality.ifBlank { "SD" }} instead"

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
        "recording" -> "⏺ recording"
        "completed" -> "⏺ recorded"
        else -> "⏺ planned"
    }

    /** The match the tip points at (null when it is no match tip or the index is gone). */
    fun tipMatch(t: Today): Match? = t.tip?.ref?.match?.let { t.matches.getOrNull(it) }

    /** The film tonight the tip points at. */
    fun tipFilm(t: Today): TonightFilm? = t.tip?.ref?.film?.let { t.films.getOrNull(it) }

    /** The tip is the best film of the day. */
    fun tipHighlight(t: Today): Highlight? = t.highlight?.takeIf { t.tip?.ref?.highlight == true }

    /** "NL: Veronica HD" -> "Veronica HD" (the country prefix off). */
    fun channelLabel(name: String) = name.replace(Regex("^[A-Z]{2}:\\s*"), "")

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
        return listOfNotNull(show.year.takeIf { it.isNotBlank() }, "$n " + if (n == 1) "season" else "seasons",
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
                return if (f.vod == null) ContinuePlay.Missing("“${c.title}” cannot be played any more")
                else ContinuePlay.Provider(f, pos)
            }
            "film" -> {
                val f = films.firstOrNull { it.id == c.filmId }
                return if (f != null) ContinuePlay.HomeFilm(f, pos) else ContinuePlay.Missing("“${c.title}” is not reachable from here")
            }
            "recording" -> return c.recordingId?.let { ContinuePlay.Recording(it, pos) }
                ?: ContinuePlay.Missing("“${c.title}” is not in the recordings any more")
        }
        return ContinuePlay.Missing("“${c.title}” cannot be played here")
    }

    /** The second line of a card: the subtitle, else "13:32 of 22:00". */
    fun subtitle(c: ContinueItem): String =
        c.subtitle.ifBlank { if (c.durationS > 0) clock(c.positionS) + " of " + clock(c.durationS) else "" }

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
        old.isEmpty() -> "Enter the current PIN"
        !valid(new) -> "The new PIN must be $LENGTH digits"
        new != again -> "The new PINs are not the same"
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

    fun runtime(min: Int): String = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"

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

    /** The best subtitle per language (the server sorts by downloads), in the order nl, en, tr, then others. */
    fun perLanguage(items: List<SubtitleItem>): List<SubtitleItem> =
        items.groupBy { it.lang.lowercase() }.map { (_, l) -> l.maxByOrNull { it.downloads } ?: l.first() }
            .sortedBy { ORDER.indexOf(it.lang.lowercase()).let { i -> if (i < 0) ORDER.size else i } }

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
        return if (min <= 0) "Starts now" else "Starts in $min min"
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
        "webos" -> "LG TV"; "androidtv" -> "Android TV"; "phone" -> "Phone"; "desktop" -> "Computer"; else -> kind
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
