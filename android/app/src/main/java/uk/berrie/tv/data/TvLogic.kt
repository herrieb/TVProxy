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
