package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import kotlinx.coroutines.launch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uk.berrie.tv.data.Series
import uk.berrie.tv.data.SeriesEpisode
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.ui.common.Fmt

/** Films → Series: the shows A–Z (a heading per letter), filtered by the search field of Films. */
@Composable
fun SeriesGrid(state: DesktopState, shows: List<SeriesShow>, query: String, open: (SeriesShow) -> Unit) {
    val sections = remember(shows, query) { Series.aToZ(shows, query) }
    if (sections.isEmpty()) {
        if (query.isNotBlank()) Empty(Icons.Filled.SearchOff, T("Nothing matches “%s”", query)) else Empty(Icons.Filled.Tv, if (state.series == null) T("Loading…") else T("No series"))
        return
    }
    val grid = rememberLazyGridState()
    LaunchedEffect(query) { grid.scrollToItem(0) }
    LazyVerticalGrid(GridCells.Adaptive(170.dp), state = grid, contentPadding = PaddingValues(24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        sections.forEach { sec ->
            item(key = "sl:${sec.title}", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") { SectionTitle(sec.title, "${sec.items.size}") }
            items(sec.items, key = { "s:${it.id}" }, contentType = { "show" }) { s ->
                val shape = RoundedCornerShape(18.dp)
                Column(Modifier.tappable(shape) { open(s) }.glass(shape).padding(8.dp)) {
                    FilmPoster(Posters.film(s.id, s.title, s.poster), s.poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false)
                    Text(s.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    Text(Series.infoLine(s), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** A show: poster, title, year, rating, overview, the season buttons (remembered per show) and the episodes of that season. */
@Composable
fun ShowPage(state: DesktopState, shown: SeriesShow, back: () -> Unit) {
    // the show as the list has it now (Follow changes it)
    val show = state.series?.items?.firstOrNull { it.id == shown.id } ?: shown
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // opened: the new episodes of a followed show are seen
    LaunchedEffect(shown.id) { state.seriesOpened(show) }
    val details = rememberDetails(state, show = show)
    val season = Series.seasonFor(show, state.settings.seriesSeasons[show.id])
    val eps = remember(show, season) { Series.episodesOf(show, season) }
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    // the first episode not watched in view
    LaunchedEffect(show.id, season) {
        val i = eps.indexOf(Series.firstUnwatched(eps)).takeIf { it > 0 } ?: return@LaunchedEffect
        runCatching { list.scrollToItem(i + 1) }
    }
    LaunchedEffect(show.id) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().focusRequester(focus).focusable()
        .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { back(); true } else false }) {
        TopBar(show.title) {
            // Follow: new episodes of this show come on Today
            if (show.following) androidx.compose.material3.FilledTonalButton(onClick = { scope.launch { state.say(state.toggleFollow(show)) } },
                modifier = Modifier.padding(end = 8.dp)) { Text("★ " + uk.berrie.tv.data.T("Following")) }
            else androidx.compose.material3.OutlinedButton(onClick = { scope.launch { state.say(state.toggleFollow(show)) } },
                modifier = Modifier.padding(end = 8.dp)) { Text("☆ " + uk.berrie.tv.data.T("Follow")) }
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back to the series (Esc)")) }
        }
        if (show.seasons.size > 1) {
            val rowState = rememberLazyListState()
            LaunchedEffect(show.id) { show.seasons.indexOfFirst { it.season == season }.takeIf { it > 0 }?.let { rowState.scrollToItem(it) } }
            LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 6.dp)) {
                items(show.seasons, key = { "season:${it.season}" }) { s ->
                    Pill(s.season == season, { state.rememberSeason(show.id, s.season) }) { Text(T("Season %s", s.season), maxLines = 1) }
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "head") {
                Row(Modifier.padding(vertical = 12.dp)) {
                    FilmPoster(Posters.film(show.id, show.title, show.poster), show.poster.ifBlank { null }, Modifier.width(160.dp), badges = false)
                    Column(Modifier.padding(start = 20.dp).widthIn(max = 720.dp)) {
                        Text(show.title, style = MaterialTheme.typography.headlineSmall)
                        Text(Series.infoLine(show), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        if (show.overview.isNotBlank()) Text(show.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                        DetailsPart(details, showOverview = show.overview.isBlank())
                        androidx.compose.foundation.layout.Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Play on…: the episode to watch next
                            val next = Series.firstUnwatched(Series.episodes(show)) ?: Series.episodes(show).firstOrNull()
                            DetailsButtons(state, details, next?.vod?.let { uk.berrie.tv.data.CastItem("episode", vod = it, showId = show.id) },
                                next?.let { Series.resumeAt(it) } ?: 0.0)
                        }
                    }
                }
            }
            if (eps.isEmpty()) item(key = "none") { Empty(Icons.Filled.Tv, T("No episodes in this season")) }
            items(eps, key = { "ep:${it.id}" }) { ep -> EpisodeRow(ep, isNew = ep.id in show.newEpisodes) { state.playEpisode(show, ep) } }
        }
    }
}

@Composable
private fun EpisodeRow(ep: SeriesEpisode, isNew: Boolean, onClick: () -> Unit) {
    val pos = Series.resumeAt(ep)
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().tappable(shape, onClick).glass(shape).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Text(Series.episodeCode(ep), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp).width(80.dp))
            Text(ep.title.ifBlank { T("Episode ") + ep.episode }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            when {
                isNew && !ep.watched && pos == null -> Text(uk.berrie.tv.data.T("new"), style = MaterialTheme.typography.labelMedium, color = Tone.live,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                ep.watched -> Icon(Icons.Filled.CheckCircle, T("Watched"), tint = Tone.ok, modifier = Modifier.padding(start = 8.dp).size(20.dp))
                pos != null -> Text(T("Resume at %s", Fmt.duration(pos)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (pos != null) Progress(Series.fraction(ep), Modifier.padding(top = 8.dp))
    }
}
