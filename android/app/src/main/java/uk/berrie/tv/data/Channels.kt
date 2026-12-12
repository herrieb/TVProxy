package uk.berrie.tv.data

/**
 * One channel as the user sees it: "NL: ESPN 1" with its FHD/HD/SD/4K variants
 * (the server's quality_rank: 4K > FHD > HD > plain/HEVC > SD, best first).
 */
data class ChannelGroup(
    val key: String,
    val name: String,
    val number: Int,
    val group: String,
    val logo: String,
    val favorite: Boolean,
    val variants: List<Channel>,
) {
    val ids get() = variants.map { it.id }
    /** "local" or "partner" (all qualities of a group come from one server: the partner's groups start with its name). */
    val source: String get() = variants.firstOrNull()?.source ?: SourceLogic.LOCAL
    val sourceName: String get() = variants.firstOrNull()?.sourceName ?: ""
    fun contains(channelId: Long) = variants.any { it.id == channelId }

    /** The variant to play: [quality] is "auto", "FHD", "HD" or "SD". */
    fun pick(quality: String = "auto", metered: Boolean = false): Channel {
        val wanted = when {
            quality != "auto" -> quality
            metered -> "HD"
            else -> ""
        }
        // "FHD 50" (50 frames/s) counts as FHD
        if (wanted.isNotEmpty()) variants.firstOrNull { it.quality.trim().substringBefore(' ').equals(wanted, true) }?.let { return it }
        // never default to 4K on a metered network
        return variants.firstOrNull { !(metered && it.quality == "4K") } ?: variants.first()
    }
}

// "HD 50" / "FHD 50": a quality with its frame rate is a suffix too
private val QUALITY_SUFFIX = Regex("""\s*(\b(FHD|UHD|4K|HD|SD)\s+(25|30|50|60)\b|\b(FHD|UHD|4K|HD|SD|HEVC|H\.?265|50FPS|60FPS|P50|P60|RAW)\b|[ⁱᴴᴰ]+|\(.*?\)|\[.*?\])+\s*$""", RegexOption.IGNORE_CASE)

fun cleanName(name: String): String = name.replace(QUALITY_SUFFIX, "").trim().ifEmpty { name }

fun groupChannels(channels: List<Channel>): List<ChannelGroup> {
    channels.firstOrNull { SourceLogic.isPartner(it.source) && it.sourceName.isNotBlank() }?.let { SourceLogic.partnerName = it.sourceName }
    val byKey = LinkedHashMap<String, MutableList<Channel>>()
    for (c in channels) {
        val key = (c.baseName.ifBlank { cleanName(c.name) }).lowercase() + "|" + c.group
        byKey.getOrPut(key) { mutableListOf() }.add(c)
    }
    return byKey.map { (key, list) ->
        val sorted = list.sortedWith(compareBy({ it.qualityRank }, { it.number }))
        ChannelGroup(
            key = key,
            name = cleanName(sorted.first().name),
            number = list.minOf { it.number },
            group = sorted.first().group,
            logo = sorted.firstOrNull { it.logo.isNotBlank() }?.logo ?: "",
            favorite = list.any { it.favorite },
            variants = sorted,
        )
    }.sortedBy { it.number }
}

/** Ordered groups ("Netherland - Sport", "Türkiye", ...) in playlist order. */
fun groupNames(groups: List<ChannelGroup>): List<String> = groups.map { it.group }.distinct()

fun List<ChannelGroup>.search(q: String): List<ChannelGroup> {
    val t = q.trim()
    if (t.isEmpty()) return this
    t.toIntOrNull()?.let { n -> return filter { it.number == n || it.name.contains(t, true) } }
    return filter { it.name.contains(t, true) || it.group.contains(t, true) || it.variants.any { v -> v.name.contains(t, true) } }
}
