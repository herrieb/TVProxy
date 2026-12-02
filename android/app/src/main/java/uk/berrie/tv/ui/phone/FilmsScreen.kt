package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import uk.berrie.tv.ui.common.FilmPoster
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmTab
import uk.berrie.tv.data.FilmOrder
import androidx.compose.material.icons.filled.SearchOff
import uk.berrie.tv.data.Films
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Badge
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.glassBar
import uk.berrie.tv.ui.common.selectedFill

/**
 * Films: the home server's films (srv01), the provider's films (from the playlist, with a
 * row of genre chips) and the recordings archive. Films A–Z with a heading per letter, the
 * archive newest first; a search field filters as you type. The tab and genre are remembered.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilmsScreen(state: AppState) {
    val films by state.films.collectAsState()
    val series by state.series.collectAsState()
    var showId by rememberSaveable { mutableStateOf<String?>(null) }
    val homeOk by state.homeOk.collectAsState()
    val settings by state.settings.collectAsState()
    var chosenTab by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenGenre by rememberSaveable { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Film?>(null) }
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val items = films?.items ?: emptyList()
    val hasSeries = !series?.items.isNullOrEmpty()
    val tabs = remember(films, hasSeries) { Films.tabs(items, hasSeries) }
    val tab = Films.tabFor(chosenTab ?: settings.filmTab, items, hasSeries)
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(films, tab) { Films.inTab(items, tab) }
    val genres = remember(films) { Films.genres(Films.inTab(items, FilmTab.PROVIDER)) }
    val genre = Films.genreFor(chosenGenre ?: settings.filmGenre, genres)
    val pool = remember(shown, tab, genre) { if (tab == FilmTab.PROVIDER) Films.inGenre(shown, genre) else shown }
    // one list A–Z with a heading per letter; the archive newest first; both filtered as you type
    val sections = remember(pool, tab, query) { if (tab == FilmTab.ARCHIVE) emptyList() else FilmOrder.aToZ(pool, query) }
    val archive = remember(pool, tab, query) { if (tab == FilmTab.ARCHIVE) FilmOrder.newestFirst(pool, query) else emptyList() }
    val empty = if (tab == FilmTab.ARCHIVE) archive.isEmpty() else sections.isEmpty()
    fun toTop() { scope.launch { runCatching { grid.scrollToItem(0) } } }
    // fresh on every visit (conversions move on; the list is not pushed by /events)
    LaunchedEffect(Unit) { state.refreshFilms(); state.probeHome(); state.refreshSeries() }

    // a show's page (Films → Series) in place of the list; Back returns to the list
    val show = showId?.let { id -> series?.items?.firstOrNull { it.id == id } }
    if (tab == FilmTab.SERIES && show != null) {
        ShowPage(state, show) { showId = null }
        androidx.activity.compose.BackHandler { showId = null }
        return
    }

    Column(Modifier.fillMaxSize()) {
        AppBar(T("Films"), subtitle = when {
            tab == FilmTab.PROVIDER || tab == FilmTab.SERIES -> T("From the provider")
            homeOk.values.any { it } -> T("From srv01 (home)")
            else -> null
        })
        if (tabs.size > 1) {
            val index = tabs.indexOf(tab).coerceAtLeast(0)
            PrimaryTabRow(selectedTabIndex = index, containerColor = Color.Transparent, modifier = Modifier.glassBar(edgeAtTop = false),
                indicator = {
                    Box(Modifier.tabIndicatorOffset(index, matchContentSize = true).padding(horizontal = 8.dp).height(3.dp).fillMaxWidth()
                        .selectedFill(true, 2.dp))
                }) {
                tabs.forEach { t ->
                    Tab(selected = tab == t, onClick = {
                        if (t != tab) { chosenTab = t.name; query = ""; toTop() }
                        state.launch { state.sessions.update { it.copy(filmTab = t.name) } }
                    }, text = { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
        }
        if (tab == FilmTab.PROVIDER && genres.size > 2) {
            // the genres in the playlist's order, "All" first
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)) {
                items(genres, key = { it.key }) { g ->
                    FilterChip(selected = g.key == genre, label = { Text(g.label, maxLines = 1) }, onClick = {
                        chosenGenre = g.key; toTop()
                        state.launch { state.sessions.update { it.copy(filmGenre = g.key) } }
                    })
                }
            }
        }
        if (tab == FilmTab.SERIES) {
            SeriesList(state, series?.items.orEmpty(), query, { query = it }) { showId = it.id }
            return@Column
        }
        if (shown.isNotEmpty()) {
            SearchField(query, { query = it; toTop() },
                when (tab) {
                    FilmTab.ARCHIVE -> T("Search the archive")
                    FilmTab.PROVIDER -> T("Search %s films", pool.size)
                    FilmTab.FILMS, FilmTab.SERIES -> T("Search title or year")
                },
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
            refreshing = true
            scope.launch { state.refreshFilms(); state.probeHome(); refreshing = false }
        }, modifier = Modifier.fillMaxSize()) {
            val f = films
            if (f != null && tab != FilmTab.ARCHIVE && sections.isNotEmpty()) {
                // the films: a poster grid (about three columns on a phone)
                LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), state = grid,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    sections.forEach { sec ->
                        item(key = "l_${sec.title}", span = { GridItemSpan(maxLineSpan) }, contentType = "letter") {
                            SectionTitle(sec.title, modifier = Modifier.offset(x = (-16).dp))
                        }
                        gridItems(sec.items, key = { it.id }, contentType = { "film" }) { film ->
                            PosterCard(film, state.posterOf(film, homeOk)) {
                                if (film.ready) open = film else state.say(Films.notReadyMessage(film))
                            }
                        }
                    }
                }
            } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                when {
                    f == null -> item { EmptyState(Icons.Filled.Movie, T("Loading…")) }
                    // "available" only describes the home server: the provider's films come anyway
                    tab == FilmTab.FILMS && shown.isEmpty() && !f.available -> item { EmptyState(Icons.Filled.CloudOff, Films.unavailableText(f.reason)) }
                    empty && query.isNotBlank() -> item { EmptyState(Icons.Filled.SearchOff, T("Nothing matches “%s”", query)) }
                    empty -> item {
                        EmptyState(Icons.Filled.Movie, when (tab) {
                            FilmTab.ARCHIVE -> T("No archived recordings")
                            FilmTab.PROVIDER -> T("No films from the provider")
                            FilmTab.FILMS, FilmTab.SERIES -> T("No films yet. Add a folder on the website: Admin → Media.")
                        })
                    }
                }
                if (f != null && tab == FilmTab.ARCHIVE) items(archive, key = { it.id }) { film ->
                    FilmCard(film, home = state.orderedSources(film).isNotEmpty()) {
                        if (film.ready) open = film else state.say(Films.notReadyMessage(film))
                    }
                }
            }
        }
    }
    open?.let { f -> FilmSheet(state, items.firstOrNull { it.id == f.id } ?: f) { open = null } }
}

/** A film in the grid: the 2:3 poster (badges and resume bar on it), the title and "year · length · ★ rating". */
@Composable
private fun PosterCard(f: Film, poster: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(bottom = 6.dp)) {
        FilmPoster(f, poster, Modifier.fillMaxWidth(), titleSize = 14.sp)
        Text(f.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
            color = if (f.ready) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        val info = Films.infoLine(f)
        if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmCard(f: Film, home: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).glass(RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp), colors = glassCardColors()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(f.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    color = if (f.ready) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                if (Films.watched(f)) Icon(Icons.Filled.CheckCircle, T("Watched"), tint = Tone.ok, modifier = Modifier.padding(start = 8.dp).size(20.dp))
            }
            val meta = listOfNotNull(f.start?.let { Fmt.dayTime(it) }, f.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) }, if (f.dvd) "DVD" else null)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (home && f.ready) Icon(Icons.Filled.Home, T("At home (srv01)"), tint = Tone.ok, modifier = Modifier.size(14.dp))
            }
            val label = Films.stateLabel(f)
            if (label != null || Films.watched(f)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 10.dp)) {
                    if (Films.watched(f)) Badge(T("✓ watched"), Tone.ok)
                    label?.let { Badge(it, if (f.state == "converting") Tone.warn else Tone.muted) }
                }
            }
            if (f.state == "converting") {
                LinearProgressIndicator(progress = { f.convertProgress.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp), drawStopIndicator = {}, gapSize = 0.dp,
                    color = Tone.warn, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
            if (Films.resumeAt(f) != null) {
                LinearProgressIndicator(progress = { Films.fraction(f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(4.dp), drawStopIndicator = {}, gapSize = 0.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun FilmSheet(state: AppState, f: Film, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val playable = state.orderedSources(f).isNotEmpty()
    val resume = Films.resumeAt(f)
    val watched = Films.watched(f)
    val homeOk by state.homeOk.collectAsState()
    val poster = state.posterOf(f, homeOk)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(f.title, style = MaterialTheme.typography.headlineSmall)
                    val sub = Films.infoLine(f, group = true)
                    if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
                // films get the poster on the right (the archive has none)
                if (!f.archive) FilmPoster(f, poster, Modifier.padding(start = 16.dp).width(110.dp), badges = false, titleSize = 13.sp)
            }
            if (f.overview.isNotBlank()) Text(f.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            val details = uk.berrie.tv.ui.common.rememberDetails(state, f)
            if (f.overview.isBlank() && !details?.overview.isNullOrBlank()) Text(details!!.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            DetailsExtras(state, details, f, uk.berrie.tv.data.CastLogic.film(f), download = true)
            if (!playable && !f.provider) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                Text(T("Only at home: this film is on srv01, which is not reachable from here."), modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                if (resume != null) {
                    Button(enabled = playable, onClick = { onDismiss(); PlayerActivity.film(ctx, f.id, resume) }) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(T("Resume at ") + Fmt.duration(resume))
                    }
                    OutlinedButton(enabled = playable, onClick = { onDismiss(); PlayerActivity.film(ctx, f.id) }) { Text(T("From the start")) }
                } else Button(enabled = playable, onClick = { onDismiss(); PlayerActivity.film(ctx, f.id) }) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(T("Play"))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        SheetAction(if (watched) Icons.Filled.RemoveDone else Icons.Filled.DoneAll, if (watched) T("Mark as not watched") else T("Mark as watched")) {
            val len = Films.lengthS(f)
            state.saveFilmProgress(f, if (watched) 0.0 else len, len, !watched)
            onDismiss()
        }
        Spacer(Modifier.height(24.dp))
    }
}
