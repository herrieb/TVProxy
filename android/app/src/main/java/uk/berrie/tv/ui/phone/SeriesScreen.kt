package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Series
import uk.berrie.tv.data.SeriesEpisode
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.FilmPoster
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.glassBar

/** Films → Series: the shows A–Z (a heading per letter) with a search field. */
@Composable
fun SeriesList(state: AppState, shows: List<SeriesShow>, query: String, onQuery: (String) -> Unit, open: (SeriesShow) -> Unit) {
    val grid = rememberLazyGridState()
    val sections = remember(shows, query) { Series.aToZ(shows, query) }
    Column(Modifier.fillMaxSize()) {
        SearchField(query, onQuery, T("Search %s series", shows.size), Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        if (sections.isEmpty()) {
            EmptyState(if (query.isBlank()) Icons.Filled.Tv else Icons.Filled.SearchOff, if (query.isBlank()) T("No series") else T("Nothing matches “%s”", query))
            return
        }
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), state = grid,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sections.forEach { sec ->
                item(key = "l_${sec.title}", span = { GridItemSpan(maxLineSpan) }, contentType = "letter") {
                    SectionTitle(sec.title, modifier = Modifier.offset(x = (-16).dp))
                }
                items(sec.items.size, key = { sec.items[it].id }, contentType = { "show" }) { i ->
                    val s = sec.items[i]
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open(s) }.padding(bottom = 6.dp)) {
                        FilmPoster(uk.berrie.tv.ui.common.TodayActions.posterFilm(s.id, s.title, s.poster), s.poster.ifBlank { null },
                            Modifier.fillMaxWidth(), titleSize = 14.sp, badges = false)
                        Text(s.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        Text(Series.infoLine(s), style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** A show: poster, title, year, rating, overview, the season chips (remembered per show) and its episodes. */
@Composable
fun ShowPage(state: AppState, shown: SeriesShow, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // the show as the list has it now (Follow changes it)
    val all by state.series.collectAsState()
    val show = all?.items?.firstOrNull { it.id == shown.id } ?: shown
    // opened: the new episodes of a followed show are seen
    LaunchedEffect(shown.id) { state.seriesOpened(show) }
    val downloads by uk.berrie.tv.download.Downloads.items.collectAsState()
    val settings by state.settings.collectAsState()
    val season = Series.seasonFor(show, settings.seriesSeasons[show.id])
    val eps = remember(show, season) { Series.episodesOf(show, season) }
    val list = rememberLazyListState()
    // the focus of the page: the first episode not watched
    LaunchedEffect(show.id, season) {
        val i = eps.indexOf(Series.firstUnwatched(eps)).takeIf { it > 0 } ?: return@LaunchedEffect
        runCatching { list.scrollToItem(i + 1) }
    }
    Column(Modifier.fillMaxSize()) {
        AppBar(show.title, subtitle = Series.infoLine(show), navigationIcon = {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) }
        }, actions = {
            // Follow: new episodes of this show come on Today
            if (show.following) androidx.compose.material3.FilledTonalButton(onClick = { scope.launch { state.say(state.toggleFollow(show)) } },
                modifier = Modifier.padding(end = 8.dp)) { Text(T("★ Following")) }
            else androidx.compose.material3.OutlinedButton(onClick = { scope.launch { state.say(state.toggleFollow(show)) } },
                modifier = Modifier.padding(end = 8.dp)) { Text(T("☆ Follow")) }
        })
        if (show.seasons.size > 1) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.glassBar(edgeAtTop = false).padding(vertical = 6.dp)) {
                items(show.seasons, key = { it.season }) { s ->
                    FilterChip(selected = s.season == season, label = { Text(T("Season ") + s.season) },
                        onClick = { state.rememberSeason(show.id, s.season) })
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "head") {
                Row(Modifier.padding(16.dp)) {
                    FilmPoster(uk.berrie.tv.ui.common.TodayActions.posterFilm(show.id, show.title, show.poster), show.poster.ifBlank { null },
                        Modifier.width(100.dp), badges = false, titleSize = 12.sp)
                    Text(show.overview.ifBlank { show.title }, style = MaterialTheme.typography.bodyMedium, maxLines = 9, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 14.dp).weight(1f))
                }
            }
            item(key = "details") {
                val details = uk.berrie.tv.ui.common.rememberDetails(state, showId = show.id)
                Box(Modifier.padding(horizontal = 16.dp)) { DetailsExtras(state, details, null, null) }
            }
            if (eps.isEmpty()) item(key = "none") { EmptyState(Icons.Filled.Tv, T("No episodes in this season")) }
            items(eps, key = { it.id }) { ep ->
                EpisodeRow(ep, isNew = ep.id in show.newEpisodes, download = { scope.launch { state.say(uk.berrie.tv.download.Downloads.startFilm(ctx, state, Series.episodeFilm(show, ep), show.id)) } },
                    downloaded = downloads[state.api?.baseUrl?.let { uk.berrie.tv.download.Downloads.filmIdFor(it, ep.id) }]) { PlayerActivity.episode(ctx, show, ep) }
            }
        }
    }
}

@Composable
private fun EpisodeRow(ep: SeriesEpisode, isNew: Boolean, download: () -> Unit, downloaded: uk.berrie.tv.download.Downloads.Info?, onClick: () -> Unit) {
    val pos = Series.resumeAt(ep)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Series.episodeCode(ep), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(76.dp))
            Text(ep.title.ifBlank { T("Episode ") + ep.episode }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            when {
                ep.watched -> Icon(Icons.Filled.CheckCircle, T("Watched"), tint = Tone.ok, modifier = Modifier.padding(start = 8.dp).size(20.dp))
                pos != null -> Text(Fmt.duration(pos), style = MaterialTheme.typography.labelSmall, color = Tone.muted, modifier = Modifier.padding(start = 8.dp))
                isNew -> Text(T("new"), style = MaterialTheme.typography.labelSmall, color = Tone.live, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
            }
            // download to this device (for offline); the state once there
            when {
                downloaded?.done == true -> Icon(Icons.Filled.DownloadDone, T("On this device"), tint = Tone.ok, modifier = Modifier.padding(start = 8.dp).size(20.dp))
                downloaded != null && !downloaded.failed -> Text(downloaded.progress, style = MaterialTheme.typography.labelSmall, color = Tone.muted, modifier = Modifier.padding(start = 8.dp))
                else -> IconButton(onClick = download, modifier = Modifier.size(32.dp)) { Icon(Icons.Filled.Download, T("Download"), modifier = Modifier.size(20.dp)) }
            }
        }
        if (pos != null) Box(Modifier.padding(top = 8.dp)) {
            LinearProgressIndicator(progress = { Series.fraction(ep) }, modifier = Modifier.fillMaxWidth().height(3.dp), drawStopIndicator = {}, gapSize = 0.dp,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
    }
}
