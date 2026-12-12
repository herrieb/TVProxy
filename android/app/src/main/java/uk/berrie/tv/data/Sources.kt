package uk.berrie.tv.data

// Two servers (docs/PARTNER.md, docs/API_SPLIT.md "Changes" and 7): the leading server's own channels ("local", the
// Dutch provider) and a partner's ("partner", e.g. "Turkey", srv01's provider). The badge that tells them apart,
// what a partner channel cannot do, how its live stream plays, and per source which channel a second screen can
// still open. Shared by Android (phone, TV) and the desktop app; UI-free and unit-tested.

/** What the second screen picker shows for one channel. */
enum class Avail {
    /** Its source has a free stream. */
    FREE,
    /** The channel is open already (another screen or a recording): it joins that stream, no extra slot. */
    SHARED,
    /** It plays in the first screen now. */
    PLAYING,
    /** Every stream of its source is in use. */
    BUSY,
    /** Its server does not answer (or the partner is off). */
    UNREACHABLE,
    /** The provider gives one stream and there is no partner: no split screen at all. */
    ONE_STREAM,
    /** This device cannot play two videos. */
    DEVICE,
    /** The status is not known yet (still loading, or it failed): try it. */
    UNKNOWN,
}

/** [ok]: selecting it opens it; [reason]: the one short line under the channel (empty for a free one). */
data class Playable(val avail: Avail, val reason: String = "", val badge: String = "",
                    /** Not playable, and selecting it goes to the recordings instead ("Choose a recording instead"). */
                    val toRecordings: Boolean = false) {
    val ok: Boolean get() = avail == Avail.FREE || avail == Avail.SHARED || avail == Avail.UNKNOWN
}

/** One source in /streams/status (`sources[]`). */
@kotlinx.serialization.Serializable
data class StreamSource(
    val source: String = SourceLogic.LOCAL,
    val name: String = "",
    val reachable: Boolean = true,
    val total: Int = 1,
    @kotlinx.serialization.SerialName("in_use") val inUse: Int = 0,
    val free: Int = 0,
    val uses: List<StreamUse> = emptyList(),
)

object SourceLogic {
    const val LOCAL = "local"
    const val PARTNER = "partner"

    /** The picker and the header refresh this often while open. */
    const val REFRESH_MS = 15_000L

    /** The leading server sends "" as the name of its own source: its provider is the Dutch one. */
    const val LOCAL_NAME = "Netherlands"

    fun isPartner(source: String?): Boolean = source == PARTNER

    /**
     * The partner's name as the channel list gave it ([groupChannels] sets it): match channels and recordings carry
     * only `source`, not the name.
     */
    @Volatile var partnerName: String = ""

    /** The name of a source as shown: the partner's own name, the server's own one "Netherlands" (translated). */
    fun name(source: String?, name: String?): String = name?.takeIf { it.isNotBlank() }
        ?: if (isPartner(source)) partnerName.ifBlank { T("Partner server") } else T("Netherlands")

    private val FLAGS = mapOf(
        "🇹🇷" to listOf("turkey", "türkiye", "turkiye", "turkije", "tr"),
        "🇳🇱" to listOf("netherlands", "nederland", "hollanda", "holland", "nl"),
        "🇩🇪" to listOf("germany", "duitsland", "almanya", "deutschland", "de"),
        "🇧🇪" to listOf("belgium", "belgië", "belgie", "belçika", "be"),
        "🇬🇧" to listOf("united kingdom", "uk", "gb", "england", "engeland", "i̇ngiltere", "ingiltere"),
    )

    /** The flag of a known country name ("Turkey" → 🇹🇷), else null. */
    fun flag(name: String): String? {
        val n = name.trim().lowercase()
        return FLAGS.entries.firstOrNull { (_, names) -> n in names }?.key
    }

    /** The badge of a source: its flag (🇹🇷, 🇳🇱), else its name. The server's own source is always 🇳🇱. */
    fun badge(source: String?, name: String?): String =
        if (!isPartner(source) && name.isNullOrBlank()) "🇳🇱" else name(source, name).let { flag(it) ?: it }

    /** The badge on a channel row, card or guide row: only partner channels get one ("" for the server's own). */
    fun rowBadge(source: String?, name: String?): String = if (isPartner(source)) badge(source, name) else ""
    fun rowBadge(c: Channel?): String = c?.let { rowBadge(it.source, it.sourceName) } ?: ""
    fun rowBadge(g: ChannelGroup?): String = g?.let { rowBadge(it.source, it.sourceName) } ?: ""

    /** "🇹🇷 HD: beIN Sports 1" (the name with the badge before it, when it has one). */
    fun withBadge(badge: String, text: String): String = if (badge.isBlank()) text else "$badge $text"

    /** A match's channel (Where to watch): its name, a partner one with the badge. */
    fun matchChannel(c: MatchChannel): String = withBadge(rowBadge(c.source, ""), c.name)

    /**
     * A recording's copy on a server (this one: "server", or the partner's: "partner", reached through this server
     * by a redirect): played, downloaded and deleted alike.
     */
    fun onServer(where: String): Boolean = where == "server" || where == PARTNER

    /** The badge of a recording or an upcoming one ("" for the server's own). */
    fun recordingBadge(source: String?): String = rowBadge(source, "")

    /**
     * A partner channel's live link answers a redirect to an HLS playlist on the partner (the server's own channels
     * are continuous MPEG-TS): the player must play it as HLS.
     */
    fun liveHls(c: Channel?): Boolean = c != null && isPartner(c.source)

    /**
     * Pause live TV, ears only, Cast (and the TS relay) are not mirrored for partner channels (docs/PARTNER.md 6):
     * the short reason to show on those buttons, or null when they work.
     */
    fun unsupported(c: Channel?): String? =
        if (c != null && isPartner(c.source)) T("Not for %s channels", name(c.source, c.sourceName)) else null

    // ---- per source availability (docs/API_SPLIT.md 4, 7) ----------------------------------------------------------

    /** The sources of [st]: the server's list, or (an older server) one local source made of the totals. */
    fun sources(st: StreamsStatus): List<StreamSource> = st.sources.ifEmpty {
        listOf(StreamSource(LOCAL, "", true, st.total, st.inUse, st.free, st.uses))
    }

    fun sourceOf(st: StreamsStatus, source: String?): StreamSource? =
        sources(st).firstOrNull { it.source == (source ?: LOCAL) }

    /** Is a partner part of [st]? (Then the messages name the source.) */
    fun twoServers(st: StreamsStatus): Boolean = sources(st).size > 1

    /** "Netherlands stream in use: ESPN 1 FHD (recording 'PSV – Ajax')". */
    fun busyLine(s: StreamSource): String {
        return T("%s stream in use", name(s.source, s.name)) + ": " + s.uses.joinToString(", ") { StreamsLogic.use(it) }
    }

    /**
     * Can the second screen open channel [ids] (its qualities) of [source] now? [playingIds]: the first screen's
     * channel; [deviceCannot]: this device failed to play two videos before. [st] null: not known (yet).
     */
    fun availability(
        st: StreamsStatus?, ids: Collection<Long>, source: String?, deviceCannot: Boolean = false,
        playingIds: Collection<Long> = emptyList(), sourceName: String = "", freeing: String? = null,
    ): Playable {
        val badge = badge(source, sourceName.ifBlank { st?.let { sourceOf(it, source)?.name } ?: "" })
        if (ids.any { it in playingIds }) return Playable(Avail.PLAYING, T("On screen now"), badge)
        if (deviceCannot) return Playable(Avail.DEVICE, T("This device cannot play two videos at the same time"), badge)
        if (st == null) return Playable(Avail.UNKNOWN, "", badge)
        val two = twoServers(st)
        val s = sourceOf(st, source)
            ?: return Playable(Avail.UNREACHABLE, T("%s: no stream information", name(source, sourceName)), badge)
        val nm = name(s.source, s.name.ifBlank { sourceName })
        if (s.uses.any { it.channelId != null && it.channelId in ids }) return Playable(Avail.SHARED, T("Free · already playing, no extra stream"), badge)
        if (!s.reachable || (isPartner(s.source) && s.total <= 0)) return Playable(Avail.UNREACHABLE, T("%s is not reachable", nm), badge)
        if (!two && st.total < 2) return Playable(Avail.ONE_STREAM, T("Split screen needs a second stream from the provider"), badge)
        // [freeing]: the switch closes a stream of that source first (zapping a screen of the split screen)
        if (s.free + (if (freeing != null && freeing == s.source && s.inUse > 0) 1 else 0) >= 1) return Playable(Avail.FREE, "", badge)
        return Playable(Avail.BUSY, if (two) busyLine(s) else StreamsLogic.busyMessage(st), badge)
    }

    fun availability(st: StreamsStatus?, g: ChannelGroup, deviceCannot: Boolean = false, playingIds: Collection<Long> = emptyList(),
                     freeing: String? = null): Playable =
        availability(st, g.ids, g.source, deviceCannot, playingIds, g.sourceName, freeing)

    /**
     * "Watch next to …": channel [aIds] of [aSource] and channel [bIds] of [bSource] open at once (neither plays
     * yet). Each needs a stream of its own server, unless it is open there already; two of one server need two.
     * The answer is about the second one ([bIds]): its badge, and why the pair cannot open.
     */
    fun pair(
        st: StreamsStatus?, aIds: Collection<Long>, aSource: String?, bIds: Collection<Long>, bSource: String?,
        deviceCannot: Boolean = false, bName: String = "",
    ): Playable {
        val badge = badge(bSource, bName.ifBlank { st?.let { sourceOf(it, bSource)?.name } ?: "" })
        if (deviceCannot) return Playable(Avail.DEVICE, T("This device cannot play two videos at the same time"), badge)
        if (st == null) return Playable(Avail.UNKNOWN, "", badge)
        val need = LinkedHashMap<String, Int>()
        for ((ids, src) in listOf(aIds to (aSource ?: LOCAL), bIds to (bSource ?: LOCAL))) {
            val s = sourceOf(st, src)
            val open = s?.uses?.any { it.channelId != null && it.channelId in ids } == true
            need[src] = (need[src] ?: 0) + if (open) 0 else 1
        }
        val two = twoServers(st)
        var shared = true
        for ((src, n) in need) {
            val s = sourceOf(st, src) ?: return Playable(Avail.UNREACHABLE, T("%s: no stream information", name(src, "")), badge)
            if (!s.reachable || (isPartner(s.source) && s.total <= 0)) return Playable(Avail.UNREACHABLE, T("%s is not reachable", name(s.source, s.name)), badge)
            if (n == 0) continue
            shared = false
            if (!two && st.total < 2) return Playable(Avail.ONE_STREAM, T("Split screen needs a second stream from the provider"), badge)
            if (s.free < n) return Playable(Avail.BUSY, if (two) busyLine(s) else StreamsLogic.busyMessage(st), badge)
        }
        return Playable(if (shared) Avail.SHARED else Avail.FREE, "", badge)
    }

    /** "Free now: Turkey (1) · Netherlands (0)" (the most free first; a source that does not answer: "–"). */
    fun freeLine(st: StreamsStatus): String = T("Free now: ") + (sources(st)
        .sortedByDescending { if (it.reachable) it.free else -1 }
        .joinToString(" · ") { name(it.source, it.name) + " (" + (if (it.reachable) it.free.toString() else "–") + ")" })

    /** The picker's rows: the playable ones first (each part keeps its order). */
    fun <I> playableFirst(items: List<I>, of: (I) -> Playable): List<Pair<I, Playable>> =
        items.map { it to of(it) }.sortedBy { if (it.second.ok) 0 else 1 }
}
