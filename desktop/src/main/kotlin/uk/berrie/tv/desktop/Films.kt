@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmOrder
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.Section
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.Text
import uk.berrie.tv.ui.common.Fmt
import kotlin.math.roundToInt
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The Films section's logic without a screen (tested in FilmsTest). */
object Films {
    const val FILMS = "films"
    const val PROVIDER = "provider"
    const val ARCHIVE = "archive"
    const val SERIES = "series"
    /** The genre key of "All" in the Provider tab. */
    const val ALL = "*"

    /** The tab a film belongs to: the home server's films, the provider's films or the recordings archive. */
    fun kindOf(f: Film): String = when { f.archive -> ARCHIVE; f.provider -> PROVIDER; else -> FILMS }

    fun label(tab: String): String = when (tab) { PROVIDER -> T("Provider"); SERIES -> T("Series"); ARCHIVE -> T("Recordings archive"); else -> T("Films") }

    /** [tabs] with Series after Provider (else after Films) when there are series. */
    fun withSeries(tabs: List<String>, hasSeries: Boolean): List<String> {
        if (!hasSeries) return tabs
        val at = tabs.indexOf(PROVIDER).takeIf { it >= 0 } ?: tabs.indexOf(FILMS)
        return tabs.toMutableList().apply { add(at + 1, SERIES) }
    }

    /** The tab shown, with Series: [wanted] Series while there are series, else as [tab]. */
    fun tabWithSeries(items: List<Film>, wanted: String, available: Boolean, hasSeries: Boolean): String =
        if (wanted == SERIES && hasSeries) SERIES else tab(items, wanted, available)

    /**
     * The tabs, in order: only those with items, but Films also when the home server cannot be
     * reached ([available] false, so it can say so) or when there is nothing else.
     */
    fun tabs(items: List<Film>, available: Boolean = true): List<String> {
        val kinds = items.mapTo(HashSet()) { kindOf(it) }
        val others = listOf(PROVIDER, ARCHIVE).filter { it in kinds }
        return if (FILMS in kinds || !available || others.isEmpty()) listOf(FILMS) + others else others
    }

    /** The tab shown: [wanted] when it is there; otherwise Provider when there are no home films, else the first. */
    fun tab(items: List<Film>, wanted: String, available: Boolean = true): String {
        val t = tabs(items, available)
        if (wanted in t) return wanted
        return if (PROVIDER in t && items.none { kindOf(it) == FILMS }) PROVIDER else t.first()
    }

    /** A genre button of the Provider tab ([key] [ALL] = every genre). */
    data class Genre(val key: String, val label: String, val count: Int)

    /** "All (n)", then the provider's genres in the playlist's order (the order of the items), each with its count. */
    fun genres(items: List<Film>): List<Genre> {
        val count = LinkedHashMap<String, Int>()
        var all = 0
        for (f in items) if (f.provider) { count[f.group] = (count[f.group] ?: 0) + 1; all++ }
        return listOf(Genre(ALL, T("All") + " ($all)", all)) + count.map { (g, n) -> Genre(g, g.ifBlank { T("Other") } + " ($n)", n) }
    }

    /** The genre shown: [wanted] when it is there, else All. */
    fun genre(genres: List<Genre>, wanted: String): String = if (genres.any { it.key == wanted }) wanted else ALL

    private fun inTab(f: Film, tab: String, genre: String) = kindOf(f) == tab && (tab != PROVIDER || genre == ALL || f.group == genre)

    /** The items of [tab] (and of [genre] in the Provider tab), in the server's order. */
    fun shown(items: List<Film>, tab: String, genre: String = ALL): List<Film> = items.filter { inTab(it, tab, genre) }

    /**
     * A film with what sorting and searching need, worked out once (thousands of provider
     * films: folding every title on each keystroke or comparison is too slow).
     */
    class Entry(val film: Film, val key: String, val letter: String, internal val words: String)

    private val LEADING = Regex("^[^a-z0-9]+")
    private val NONWORD = Regex("[^a-z0-9]+")
    private val SPACES = Regex("\\s+")

    /** [items] A–Z (the same order and headings as FilmOrder.aToZ), ready to filter. */
    fun index(items: List<Film>): List<Entry> = items.map { f ->
        val key = LEADING.replace(Text.fold(f.title), "")
        val c = key.firstOrNull()
        val letter = when { c == null -> "#"; c.isDigit() -> "0–9"; c in 'a'..'z' -> c.uppercase(); else -> "#" }
        Entry(f, key, letter, " " + NONWORD.replace(Text.fold(f.title + " " + f.year), " "))
    }.sortedWith(compareBy<Entry>({ it.key }, { it.film.year }))

    /** The typed words (like Text.matches): each must start a word of the title or year. */
    fun queryWords(query: String): List<String> =
        Text.fold(query).split(SPACES).map { NONWORD.replace(it, " ").trim() }.filter { it.isNotEmpty() }

    fun matches(e: Entry, words: List<String>): Boolean = words.all { " $it" in e.words }

    /**
     * What the tab lists, filtered by [query]: films A–Z with a heading per first letter (the
     * Provider tab only of [genre]), the recordings archive newest first in one section without a heading.
     */
    fun sectionsOf(index: List<Entry>, tab: String, query: String, genre: String = ALL): List<Section<Film>> {
        if (tab == ARCHIVE) return FilmOrder.newestFirst(index.map { it.film }.filter { it.archive }, query)
            .let { if (it.isEmpty()) emptyList() else listOf(Section("", it)) }
        val words = queryWords(query)
        val byLetter = LinkedHashMap<String, ArrayList<Film>>()
        for (e in index) if (inTab(e.film, tab, genre) && matches(e, words)) byLetter.getOrPut(e.letter) { ArrayList() }.add(e.film)
        return byLetter.map { (l, fs) -> Section(l, fs) }
    }

    fun sections(items: List<Film>, tab: String, query: String, genre: String = ALL): List<Section<Film>> =
        sectionsOf(index(items), tab, query, genre)

    /**
     * What mpv plays: a provider film through the server ([vodUrl], Range so mpv seeks), a home
     * film from the first home address that answers ([homeSources]). Null: not playable from here.
     */
    fun playUrl(f: Film, vodUrl: ((Long) -> String)?, homeSources: List<Source>): String? =
        if (f.provider) f.vod?.let { v -> vodUrl?.invoke(v) } else homeSources.firstOrNull()?.url

    /** The length to show progress against: the film's, else the one saved with its progress (provider films). */
    fun lengthOf(f: Film): Double = f.durationS.takeIf { it > 0 } ?: f.progress?.durationS ?: 0.0

    /** Where "Resume" starts: a position past 30 s of a film that is not watched yet. */
    fun resumeAt(f: Film): Double? = f.progress?.takeIf { it.watched == 0 && it.positionS > 30 }?.positionS

    fun watched(f: Film): Boolean = (f.progress?.watched ?: 0) != 0

    /** The badge of a film that cannot be played yet (null when it is ready). */
    fun convertBadge(f: Film): String? = when (f.state) {
        "converting" -> T("converting ") + "${(f.convertProgress * 100).roundToInt()}%"
        "queued" -> "waiting to convert"
        else -> null
    }

    /** [items] with the progress of film [id] replaced. */
    fun withProgress(items: List<Film>, id: String, p: FilmProgress): List<Film> = items.map { if (it.id == id) it.copy(progress = p) else it }

    /** scheme://host:port of [url] (the key of the home reachability check). */
    fun origin(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    /**
     * The poster to show: a provider film's cover; else the first one whose origin is a home address that answered
     * the probe ([homeOk], the same check as the film's sources); with the setting
     * "srv01" ([forceHome]) the first one. Null: no image.
     */
    fun posterUrl(f: Film, homeOk: Map<String, Boolean>, forceHome: Boolean = false): String? =
        if (f.poster.isNotBlank()) f.poster        // a provider film: its cover through the server (public)
        else if (forceHome) f.posters.firstOrNull()
        else f.posters.firstOrNull { u -> origin(u)?.let { homeOk[it] } == true }

    /** "★ 8.1" (null without a rating). */
    fun ratingText(f: Film): String? = f.rating?.takeIf { it > 0 }?.let { "★ " + String.format(Locale.US, "%.1f", it) }

    /** "2016 · 2 h 7 min · ★ 8.1" (and " · group" with [group]); archived recordings show their date. */
    fun infoLine(f: Film, group: Boolean = false): String = listOfNotNull(
        f.year.takeIf { it.isNotBlank() },
        f.start?.let { Fmt.dayTime(it) },
        lengthOf(f).takeIf { it > 0 }?.let { Fmt.duration(it) },
        ratingText(f),
        f.group.takeIf { group && it.isNotBlank() },
    ).joinToString(" · ")
}

@Composable
fun FilmsScreen(state: DesktopState) {
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Film?>(null) }
    var showId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { launch { state.refreshSeries() }; state.refreshFilms() }      // reload every time the section opens
    val list = state.films
    val items = list?.items ?: emptyList()
    val available = list?.available ?: true
    val shows = state.series?.items ?: emptyList()
    val hasSeries = shows.isNotEmpty()
    val tabs = remember(items, available, hasSeries) { Films.withSeries(Films.tabs(items, available), hasSeries) }
    val tab = remember(items, available, hasSeries, state.settings.filmTab) { Films.tabWithSeries(items, state.settings.filmTab, available, hasSeries) }
    // a show's page (Series): instead of the list, Back (or Esc) returns to it
    val show = if (tab == Films.SERIES) showId?.let { id -> shows.firstOrNull { it.id == id } } else null
    if (show != null) { ShowPage(state, show) { showId = null }; return }
    val genres = remember(items) { Films.genres(items) }
    val genre = Films.genre(genres, state.settings.filmGenre)
    // sorting thousands of provider films (folding every title) is done once per list, off the screen's thread
    val index by produceState<List<Films.Entry>?>(null, items) { value = withContext(Dispatchers.Default) { Films.index(items) } }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Films")) {
            SearchField(query, { query = it }, T("Search title or year"), Modifier.width(360.dp))
            IconButton(onClick = { scope.launch { state.refreshFilms() } }) { Icon(Icons.Filled.Refresh, T("Refresh")) }
        }
        if (tabs.size > 1)
            Segmented(tabs.map { Films.label(it) }, tabs.indexOf(tab).coerceAtLeast(0),
                { i -> query = ""; tabs.getOrNull(i)?.let { t -> if (t != state.settings.filmTab) state.updateSettings { it.copy(filmTab = t) } } },
                Modifier.padding(horizontal = 24.dp))
        if (tab == Films.PROVIDER && genres.size > 2)
            GenreRow(genres, genre, { g -> if (g != state.settings.filmGenre) state.updateSettings { it.copy(filmGenre = g) } },
                Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
        val idx = index
        when {
            tab == Films.SERIES -> SeriesGrid(state, shows, query) { showId = it.id }
            list == null -> Empty(Icons.Filled.Movie, T("Loading…"))
            // only the Films tab is about the home server; the provider's films come anyway
            tab == Films.FILMS && !available && items.none { Films.kindOf(it) == Films.FILMS } ->
                Empty(Icons.Filled.CloudOff, T("The home server cannot be reached") + (list.reason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""))
            idx == null -> Empty(Icons.Filled.Movie, T("Loading…"))
            else -> {
                val sections = remember(idx, tab, genre, query) { Films.sectionsOf(idx, tab, query, genre) }
                FilmGrid(state, sections, posters = tab != Films.ARCHIVE, searching = query.isNotBlank() && idx.any { Films.kindOf(it.film) == tab }) { f ->
                    if (f.ready) open = f else state.say(T("%s is still being converted", f.title))
                }
            }
        }
    }
    // the dialog follows the list, so a progress saved meanwhile shows up in it
    open?.let { o -> FilmDialog(state, items.firstOrNull { it.id == o.id } ?: o) { open = null } }
}

/** The genre buttons of the Provider tab, scrolled so the chosen one shows. */
@Composable
private fun GenreRow(genres: List<Films.Genre>, chosen: String, onChoose: (String) -> Unit, modifier: Modifier = Modifier) {
    val rowState = rememberLazyListState()
    LaunchedEffect(chosen, genres.size) {
        val i = genres.indexOfFirst { it.key == chosen }
        if (i >= 0) rowState.animateScrollToItem(i)
    }
    LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp), modifier = modifier) {
        rowItems(genres, key = { "fg:" + it.key }) { g -> Pill(g.key == chosen, { onChoose(g.key) }) { Text(g.label, maxLines = 1) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmGrid(state: DesktopState, sections: List<Section<Film>>, posters: Boolean, searching: Boolean, onClick: (Film) -> Unit) {
    if (sections.isEmpty()) {
        if (searching) Empty(Icons.Filled.SearchOff, T("Nothing found")) else Empty(Icons.Filled.Movie, T("No films yet. Add a folder on the website: Admin → Media."))
        return
    }
    val gridState = rememberLazyGridState()
    LaunchedEffect(sections.firstOrNull()?.items?.firstOrNull()?.id) { gridState.scrollToItem(0) }
    // films: a poster grid A–Z with a heading per letter; the recordings archive: cards, newest first
    LazyVerticalGrid(GridCells.Adaptive(if (posters) 170.dp else 330.dp), state = gridState, contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(if (posters) 16.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        sections.forEach { (letter, films) ->
            if (letter.isNotBlank()) item(key = "g:$letter", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") { SectionTitle(letter, "${films.size}") }
            items(films, key = { "f:${it.id}" }, contentType = { if (posters) "poster" else "card" }) { f ->
                if (posters) PosterCard(f, state.posterOf(f)) { onClick(f) } else FilmCard(f) { onClick(f) }
            }
        }
    }
}

/** Behind a film without a poster (and while one loads): the theme's red to blue. */
val PosterGradient = Brush.linearGradient(listOf(Color(0xFFE52521).copy(alpha = .55f), Color(0xFF049CD8).copy(alpha = .55f)))

/** The 2:3 poster ([url] null: the gradient with the title), badges at the top and the resume bar at the bottom. */
@Composable
fun FilmPoster(f: Film, url: String?, modifier: Modifier = Modifier, badges: Boolean = true) {
    var loaded by remember(url) { mutableStateOf(false) }
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(PosterGradient)) {
        if (!loaded) Text(f.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 6, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(14.dp))
        if (url != null) AsyncImage(url, f.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            onState = { loaded = it is AsyncImagePainter.State.Success })
        if (badges) {
            val convert = Films.convertBadge(f)
            val (text, color) = when {
                convert != null -> convert to (if (f.state == "converting") Tone.warn else Color(0xFFC3C9D6))
                Films.watched(f) -> T("✓ watched") to Tone.ok
                else -> null to Color.Unspecified
            }
            if (text != null) Text(text, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(Color(0xD90D1220), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
            Films.resumeAt(f)?.let { pos ->
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color.Black.copy(alpha = .5f))) {
                    Box(Modifier.fillMaxWidth((pos / Films.lengthOf(f).coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)).height(5.dp).background(Color(0xFFE52521)))
                }
            }
        }
    }
}

/** A film in the grid: the poster, the title and "year · length · ★ rating" (glass under it, like the TV app). */
@Composable
private fun PosterCard(f: Film, poster: String?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.tappable(shape, onClick).glass(shape).padding(8.dp)) {
        FilmPoster(f, poster, Modifier.fillMaxWidth())
        Text(f.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
            color = if (f.ready) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        val info = Films.infoLine(f)
        Text(info.ifEmpty { " " }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmCard(f: Film, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.tappable(shape, onClick).glass(shape).padding(16.dp)) {
        Row {
            Text(f.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (Films.watched(f)) Icon(Icons.Filled.CheckCircle, T("Watched"), tint = Tone.ok, modifier = Modifier.size(20.dp))
        }
        val sub = listOfNotNull(f.start?.let { Fmt.dayTime(it) }, f.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) }).joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        val convert = Films.convertBadge(f)
        if (convert != null || Films.watched(f)) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
            if (Films.watched(f)) Badge("✓ watched", Tone.ok)
            convert?.let { Badge(it, if (f.state == "converting") Tone.warn else Tone.muted) }
        }
        Films.resumeAt(f)?.let { Progress((it / Films.lengthOf(f).coerceAtLeast(1.0)).toFloat(), Modifier.padding(top = 10.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilmDialog(state: DesktopState, f: Film, onDismiss: () -> Unit) {
    val playable = state.filmPlayable(f)
    val pos = Films.resumeAt(f)
    val details = if (f.archive) null else rememberDetails(state, film = f)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(f.title) },
        text = {
            Row(Modifier.widthIn(max = 760.dp)) {
            Column(Modifier.weight(1f, fill = false).widthIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                val sub = Films.infoLine(f, group = true)
                if (sub.isNotEmpty()) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (f.overview.isNotBlank()) Text(f.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                DetailsPart(details, showOverview = f.overview.isBlank())
                if (!playable && !f.provider) Text(T("Only available at home: this film is on srv01, which is not reachable from here."), color = Tone.warn, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                    if (pos != null) {
                        Button(enabled = playable, onClick = { onDismiss(); state.playFilm(f, pos) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Resume at %s", Fmt.duration(pos))) }
                        OutlinedButton(enabled = playable, onClick = { onDismiss(); state.playFilm(f) }) { Text(T("From the start")) }
                    } else {
                        Button(enabled = playable, onClick = { onDismiss(); state.playFilm(f) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Play")) }
                    }
                    DetailsButtons(state, details, uk.berrie.tv.data.CastLogic.film(f), pos ?: 0.0)
                }
            }
            // films: the poster on the right (the archived recordings have none)
            if (!f.archive) FilmPoster(f, state.posterOf(f), Modifier.padding(start = 24.dp).width(200.dp), badges = false)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}
