@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package uk.berrie.tv.desktop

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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import uk.berrie.tv.ui.common.Fmt
import kotlin.math.roundToInt
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The Films section's logic without a screen (tested in DesktopLogicTest). */
object Films {
    const val FILMS = "films"
    const val ARCHIVE = "archive"

    /** The tab shown: the archive only when asked for and there is something in it. */
    fun tab(items: List<Film>, wanted: String): String = if (wanted == ARCHIVE && items.any { it.archive }) ARCHIVE else FILMS

    /** The items of [tab], in the server's order. */
    fun shown(items: List<Film>, tab: String): List<Film> = items.filter { it.archive == (tab == ARCHIVE) }

    /**
     * What the tab lists, filtered by [query]: films A–Z with a heading per first letter, the
     * recordings archive newest first in one section without a heading.
     */
    fun sections(items: List<Film>, tab: String, query: String): List<Section<Film>> =
        if (tab == ARCHIVE) FilmOrder.newestFirst(shown(items, tab), query).let { if (it.isEmpty()) emptyList() else listOf(Section("", it)) }
        else FilmOrder.aToZ(shown(items, tab), query)

    /** Where "Resume" starts: a position past 30 s of a film that is not watched yet. */
    fun resumeAt(f: Film): Double? = f.progress?.takeIf { it.watched == 0 && it.positionS > 30 }?.positionS

    fun watched(f: Film): Boolean = (f.progress?.watched ?: 0) != 0

    /** The badge of a film that cannot be played yet (null when it is ready). */
    fun convertBadge(f: Film): String? = when (f.state) {
        "converting" -> "converting ${(f.convertProgress * 100).roundToInt()}%"
        "queued" -> "waiting to convert"
        else -> null
    }

    /** [items] with the progress of film [id] replaced. */
    fun withProgress(items: List<Film>, id: String, p: FilmProgress): List<Film> = items.map { if (it.id == id) it.copy(progress = p) else it }

    /** scheme://host:port of [url] (the key of the home reachability check). */
    fun origin(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    /**
     * The poster to show: the first one whose origin is a home address that answered
     * the probe ([homeOk], the same check as the film's sources); with the setting
     * "srv01" ([forceHome]) the first one. Null: no image.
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

@Composable
fun FilmsScreen(state: DesktopState) {
    var wanted by remember { mutableStateOf(Films.FILMS) }
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Film?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { state.refreshFilms() }      // reload every time the section opens
    val list = state.films
    val items = list?.items ?: emptyList()
    val tab = Films.tab(items, wanted)
    Column(Modifier.fillMaxSize()) {
        TopBar("Films") {
            SearchField(query, { query = it }, "Search title or year", Modifier.width(360.dp))
            IconButton(onClick = { scope.launch { state.refreshFilms() } }) { Icon(Icons.Filled.Refresh, "Refresh") }
        }
        if (items.any { it.archive })
            Segmented(listOf("Films", "Recordings archive"), if (tab == Films.ARCHIVE) 1 else 0,
                { wanted = if (it == 1) Films.ARCHIVE else Films.FILMS }, Modifier.padding(horizontal = 24.dp))
        when {
            list == null -> Empty(Icons.Filled.Movie, "Loading…")
            !list.available -> Empty(Icons.Filled.CloudOff, "The home server cannot be reached" + (list.reason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""))
            else -> {
                val sections = remember(items, tab, query) { Films.sections(items, tab, query) }
                FilmGrid(state, sections, posters = tab == Films.FILMS, searching = query.isNotBlank() && Films.shown(items, tab).isNotEmpty()) { f ->
                    if (f.ready) open = f else state.say("${f.title} is still being converted")
                }
            }
        }
    }
    // the dialog follows the list, so a progress saved meanwhile shows up in it
    open?.let { o -> FilmDialog(state, items.firstOrNull { it.id == o.id } ?: o) { open = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmGrid(state: DesktopState, sections: List<Section<Film>>, posters: Boolean, searching: Boolean, onClick: (Film) -> Unit) {
    if (sections.isEmpty()) {
        if (searching) Empty(Icons.Filled.SearchOff, "Nothing found") else Empty(Icons.Filled.Movie, "No films yet. Add a folder on the website: Admin → Media.")
        return
    }
    val gridState = rememberLazyGridState()
    LaunchedEffect(sections.firstOrNull()?.items?.firstOrNull()?.id) { gridState.scrollToItem(0) }
    // films: a poster grid A–Z with a heading per letter; the recordings archive: cards, newest first
    LazyVerticalGrid(GridCells.Adaptive(if (posters) 170.dp else 330.dp), state = gridState, contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(if (posters) 16.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        sections.forEach { (letter, films) ->
            if (letter.isNotBlank()) item(key = "g:$letter", span = { GridItemSpan(maxLineSpan) }) { SectionTitle(letter, "${films.size}") }
            items(films, key = { "f:${it.id}" }) { f ->
                if (posters) PosterCard(f, state.posterOf(f)) { onClick(f) } else FilmCard(f) { onClick(f) }
            }
        }
    }
}

/** Behind a film without a poster (and while one loads): the theme's red to blue. */
private val PosterGradient = Brush.linearGradient(listOf(Color(0xFFE52521).copy(alpha = .55f), Color(0xFF049CD8).copy(alpha = .55f)))

/** The 2:3 poster ([url] null: the gradient with the title), badges at the top and the resume bar at the bottom. */
@Composable
private fun FilmPoster(f: Film, url: String?, modifier: Modifier = Modifier, badges: Boolean = true) {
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
                Films.watched(f) -> "✓ watched" to Tone.ok
                else -> null to Color.Unspecified
            }
            if (text != null) Text(text, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(Color(0xD90D1220), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
            Films.resumeAt(f)?.let { pos ->
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color.Black.copy(alpha = .5f))) {
                    Box(Modifier.fillMaxWidth((pos / f.durationS.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)).height(5.dp).background(Color(0xFFE52521)))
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
            if (Films.watched(f)) Icon(Icons.Filled.CheckCircle, "Watched", tint = Tone.ok, modifier = Modifier.size(20.dp))
        }
        val sub = listOfNotNull(f.start?.let { Fmt.dayTime(it) }, f.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) }).joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        val convert = Films.convertBadge(f)
        if (convert != null || Films.watched(f)) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
            if (Films.watched(f)) Badge("✓ watched", Tone.ok)
            convert?.let { Badge(it, if (f.state == "converting") Tone.warn else Tone.muted) }
        }
        Films.resumeAt(f)?.let { Progress((it / f.durationS.coerceAtLeast(1.0)).toFloat(), Modifier.padding(top = 10.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmDialog(state: DesktopState, f: Film, onDismiss: () -> Unit) {
    val playable = state.filmSources(f).isNotEmpty()
    val pos = Films.resumeAt(f)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(f.title) },
        text = {
            Row(Modifier.widthIn(max = 760.dp)) {
            Column(Modifier.weight(1f, fill = false).widthIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                val sub = Films.infoLine(f, group = true)
                if (sub.isNotEmpty()) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (f.overview.isNotBlank()) Text(f.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                if (!playable) Text("Only available at home: this film is on srv01, which is not reachable from here.", color = Tone.warn, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                    if (pos != null) {
                        Button(enabled = playable, onClick = { onDismiss(); state.playFilm(f, pos) }) { Icon(Icons.Filled.PlayArrow, null); Text(" Resume at ${Fmt.duration(pos)}") }
                        OutlinedButton(enabled = playable, onClick = { onDismiss(); state.playFilm(f) }) { Text("From the start") }
                    } else {
                        Button(enabled = playable, onClick = { onDismiss(); state.playFilm(f) }) { Icon(Icons.Filled.PlayArrow, null); Text(" Play") }
                    }
                }
            }
            // films: the poster on the right (the archived recordings have none)
            if (!f.archive) FilmPoster(f, state.posterOf(f), Modifier.padding(start = 24.dp).width(200.dp), badges = false)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
