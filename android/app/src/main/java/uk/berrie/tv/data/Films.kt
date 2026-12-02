package uk.berrie.tv.data

import java.util.Locale
import kotlin.math.roundToInt
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uk.berrie.tv.ui.common.Fmt

// Films and the recordings archive on the home server: the logic of the Films
// screens (phone and TV) that needs no Android, so it can be unit tested.

/** The tabs of the Films screen: the home server's films, the provider's films (playlist), the recordings archive. */
enum class FilmTab {
    FILMS, PROVIDER, SERIES, ARCHIVE;
    val label: String get() = when (this) { FILMS -> T("Films"); PROVIDER -> T("Provider"); SERIES -> T("Series"); ARCHIVE -> T("Recordings archive") }
}

/** A genre button of the Provider tab: [key] is the film's group ([Films.ALL] = every genre). */
data class Genre(val key: String, val name: String, val count: Int) {
    val label: String get() = when {
        key == Films.ALL -> T("All (") + "$count)"
        key.isBlank() -> T("Other") + " ($count)"
        else -> "$name ($count)"
    }
}

object Films {
    /** The key of the "All" genre button. */
    const val ALL = "*"

    /** The films of the home server (not the archive, not the provider's). */
    fun home(items: List<Film>): List<Film> = items.filter { !it.archive && !it.provider }

    /** The films of tab [tab]. */
    fun inTab(items: List<Film>, tab: FilmTab): List<Film> = when (tab) {
        FilmTab.FILMS -> home(items)
        FilmTab.PROVIDER -> items.filter { it.provider }
        FilmTab.ARCHIVE -> items.filter { it.archive }
        FilmTab.SERIES -> emptyList()              // the shows come from /series (Series.aToZ)
    }

    /** True when there are archived recordings: only then is the archive tab shown. */
    fun hasArchive(items: List<Film>): Boolean = items.any { it.archive }

    /** True when the playlist has films of the provider: only then is the Provider tab shown. */
    fun hasProvider(items: List<Film>): Boolean = items.any { it.provider }

    /** The tabs to show: Films always; Provider, Series ([hasSeries]) and the archive only when they have something in them. */
    fun tabs(items: List<Film>, hasSeries: Boolean = false): List<FilmTab> =
        listOfNotNull(FilmTab.FILMS, FilmTab.PROVIDER.takeIf { hasProvider(items) }, FilmTab.SERIES.takeIf { hasSeries },
            FilmTab.ARCHIVE.takeIf { hasArchive(items) })

    /** Without a choice: Provider when there are no films at home (or home is away) but the provider has some. */
    fun defaultTab(items: List<Film>): FilmTab =
        if (home(items).isEmpty() && hasProvider(items)) FilmTab.PROVIDER else FilmTab.FILMS

    /** The tab to show: [requested] while it is there (has something in it), else the default. */
    fun tabFor(requested: FilmTab?, items: List<Film>, hasSeries: Boolean = false): FilmTab =
        requested?.takeIf { it in tabs(items, hasSeries) } ?: defaultTab(items)

    /** A remembered tab (the setting holds its name, "" = none chosen yet). */
    fun tabFor(saved: String, items: List<Film>, hasSeries: Boolean = false): FilmTab =
        tabFor(FilmTab.entries.firstOrNull { it.name == saved }, items, hasSeries)

    /** The genre buttons: "All (n)", then each genre in the playlist's order (the order of the items) with its count. */
    fun genres(provider: List<Film>): List<Genre> {
        val count = LinkedHashMap<String, Int>()
        provider.forEach { count[it.group] = (count[it.group] ?: 0) + 1 }
        return listOf(Genre(ALL, T("All"), provider.size)) + count.map { (g, n) -> Genre(g, g.ifBlank { T("Other") }, n) }
    }

    /** The genre to show: [requested] while it is there, else All. */
    fun genreFor(requested: String, genres: List<Genre>): String =
        if (genres.any { it.key == requested }) requested else ALL

    /** The films of genre [genre] ([ALL]: every one). */
    fun inGenre(provider: List<Film>, genre: String): List<Film> =
        if (genre == ALL) provider else provider.filter { it.group == genre }

    /** Where a film plays: a provider film through the server's /vod (one source), else its home sources. */
    fun vodSource(f: Film, api: Api?): List<Source> =
        f.vod?.let { v -> api?.let { listOf(Source(where = "server", url = it.vodUrl(v))) } } ?: emptyList()

    /** The length to save with "Mark as watched": the film's, else the one the progress knows. */
    fun lengthS(f: Film): Double = f.durationS.takeIf { it > 0 } ?: f.progress?.durationS ?: 0.0

    /** "converting 42%" / "waiting to convert" for a film that cannot be played yet, else null. */
    fun stateLabel(f: Film): String? = when (f.state) {
        "ready" -> null
        "converting" -> T("converting ") + "${(f.convertProgress.coerceIn(0.0, 1.0) * 100).roundToInt()}%"
        "queued" -> T("waiting to convert")
        else -> f.state
    }

    /** The message for a tap on a film that is not ready. */
    fun notReadyMessage(f: Film): String =
        if (f.state == "queued") T("“%s” is waiting to be converted", f.title) else "“${f.title}”" + T(" is still being converted")

    /** The message when the server cannot list the films. */
    fun unavailableText(reason: String): String =
        T("The home server cannot be reached") + (reason.takeIf { it.isNotBlank() }?.let { " (" + T(it) + ")" } ?: "") + "."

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
     * The poster to show: a provider film's cover; else the first one whose origin is a home address that answered
     * the probe ([homeOk], the same check as the film's sources); with "always home"
     * ([forceHome]) the first one. Null: no image (the gradient card).
     */
    fun posterUrl(f: Film, homeOk: Map<String, Boolean>, forceHome: Boolean = false): String? =
        if (f.poster.isNotBlank()) f.poster             // a provider film: its cover through the server (public)
        else if (forceHome) f.posters.firstOrNull()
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
