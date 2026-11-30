package uk.berrie.tv.data

import java.util.Locale
import kotlin.math.roundToInt
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uk.berrie.tv.ui.common.Fmt

// Films and the recordings archive on the home server: the logic of the Films
// screens (phone and TV) that needs no Android, so it can be unit tested.

/** The two tabs of the Films screen. */
enum class FilmTab(val label: String) { FILMS("Films"), ARCHIVE("Recordings archive") }

object Films {
    /** True when there are archived recordings: only then is the archive tab shown. */
    fun hasArchive(items: List<Film>): Boolean = items.any { it.archive }

    /** The tab to show: the archive only while it has something in it. */
    fun tabFor(requested: FilmTab, items: List<Film>): FilmTab =
        if (requested == FilmTab.ARCHIVE && hasArchive(items)) FilmTab.ARCHIVE else FilmTab.FILMS

    /** The items of [tab], grouped by `group` in the server's order (groups in order of first appearance). */
    fun grouped(items: List<Film>, tab: FilmTab): List<Pair<String, List<Film>>> =
        items.filter { it.archive == (tab == FilmTab.ARCHIVE) }
            .groupBy { it.group.ifBlank { if (tab == FilmTab.ARCHIVE) "Archive" else "Films" } }
            .toList()

    /** "converting 42%" / "waiting to convert" for a film that cannot be played yet, else null. */
    fun stateLabel(f: Film): String? = when (f.state) {
        "ready" -> null
        "converting" -> "converting ${(f.convertProgress.coerceIn(0.0, 1.0) * 100).roundToInt()}%"
        "queued" -> "waiting to convert"
        else -> f.state
    }

    /** The message for a tap on a film that is not ready. */
    fun notReadyMessage(f: Film): String =
        if (f.state == "queued") "“${f.title}” is waiting to be converted" else "“${f.title}” is still being converted"

    /** The message when the server cannot list the films. */
    fun unavailableText(reason: String): String =
        "The home server cannot be reached" + (reason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") + "."

    /** Watched to the end (or marked as watched). */
    fun watched(f: Film): Boolean = (f.progress?.watched ?: 0) != 0

    /** Where to resume: after the first 30 s and not watched (the same rule as recordings). */
    fun resumeAt(f: Film): Double? = f.progress?.takeIf { it.watched == 0 && it.positionS > 30 }?.positionS

    /** 0..1 for the resume bar. */
    fun fraction(f: Film): Float {
        val pos = resumeAt(f) ?: return 0f
        val dur = f.durationS.takeIf { it > 0 } ?: f.progress?.durationS ?: 0.0
        return (pos / dur.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)
    }

    /** The list with the progress of film [id] replaced (so "Resume" shows at once, before a reload). */
    fun withProgress(list: FilmList, id: String, p: FilmProgress): FilmList =
        list.copy(items = list.items.map { if (it.id == id) it.copy(progress = p) else it })

    /** scheme://host:port of [url] (the key of the home reachability check), null when it is no URL. */
    fun origin(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    /**
     * The poster to show: the first one whose origin is a home address that answered
     * the probe ([homeOk], the same check as the film's sources); with "always home"
     * ([forceHome]) the first one. Null: no image (the gradient card).
     */
    fun posterUrl(f: Film, homeOk: Map<String, Boolean>, forceHome: Boolean = false): String? =
        if (forceHome) f.posters.firstOrNull()
        else f.posters.firstOrNull { u -> origin(u)?.let { homeOk[it] } == true }

    /** "★ 8.1" (null without a rating). */
    fun ratingText(f: Film): String? = f.rating?.takeIf { it > 0 }?.let { "★ " + String.format(Locale.US, "%.1f", it) }

    /** "2016 · 2 h 7 min · ★ 8.1" (and " · group" with [group]); archived recordings show their date. */
    fun infoLine(f: Film, group: Boolean = false): String = listOfNotNull(
        f.year.takeIf { it.isNotBlank() },
        f.start?.let { Fmt.dayTime(it) },
        f.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) },
        ratingText(f),
        f.group.takeIf { group && it.isNotBlank() },
    ).joinToString(" · ")
}
