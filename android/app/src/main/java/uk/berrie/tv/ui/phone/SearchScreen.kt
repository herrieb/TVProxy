package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.SearchLogic
import uk.berrie.tv.data.SearchResult
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.player.RadioPlayer
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone

/**
 * One search over channels, the guide (7 days), films, series and radio (GET /search). A server
 * without /search: the guide search (GET /guide/search) as before.
 */
@Composable
fun SearchScreen(state: AppState, back: (() -> Unit)? = null, withBar: Boolean = true) {
    var query by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<SearchResult?>(null) }
    var details by remember { mutableStateOf<Programme?>(null) }
    var show by remember { mutableStateOf<uk.berrie.tv.data.SeriesShow?>(null) }
    val reminders by state.reminders.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LaunchedEffect(query) {
        if (!SearchLogic.valid(query)) { result = null; return@LaunchedEffect }
        delay(400)
        val q = query.trim()
        result = state.attempt { it.searchAll(q) }.getOrNull()
            ?: state.guard(quiet = true) { a -> SearchResult(programmes = a.search(q).items.map {
                uk.berrie.tv.data.SearchProgramme(it.id, it.channelId, it.start, it.end, it.title, it.description) }) }
            ?: SearchResult()
    }
    show?.let { s -> ShowPage(state, s) { show = null }; androidx.activity.compose.BackHandler { show = null }; return }
    Column(Modifier.fillMaxSize()) {
        if (withBar) AppBar(T("Search"), navigationIcon = {
            back?.let { b -> IconButton(onClick = b) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } }
        })
        androidx.compose.foundation.layout.Row(Modifier.padding(16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            SearchField(query, { query = it }, T("Channel, programme, film, series, radio…"), Modifier.weight(1f))
            // §11 Ask TV: say it, it plays on the TV
            IconButton(onClick = { ctx.startActivity(android.content.Intent(ctx, VoiceActivity::class.java)) }) {
                Icon(Icons.Filled.Mic, T("Ask TV (voice)"), tint = MaterialTheme.colorScheme.primary)
            }
        }
        val r = result
        when {
            !SearchLogic.valid(query) -> EmptyState(Icons.Filled.Search, T("Search channels, the coming 7 days of the guide, films, series and radio"))
            r == null -> EmptyState(Icons.Filled.Search, T("Searching…"))
            r.empty -> EmptyState(Icons.Filled.SearchOff, T("Nothing found for “%s”", query.trim()))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                section(T("Channels"), r.channels.size)
                items(r.channels, key = { "c${it.channelId}" }) { c ->
                    Row(Icons.Filled.LiveTv, c.name, null) { state.groupOf(c.channelId)?.let { PlayerActivity.live(ctx, it.key, c.channelId) } }
                }
                section(T("Guide"), r.programmes.size)
                items(r.programmes, key = { "p${it.id}" }) { p ->
                    val now = Fmt.now()
                    val reminded = p.reminder || reminders.any { it.programmeId == p.id }
                    ListItem(
                        leadingContent = { Text(Fmt.dayTime(p.start), style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(92.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        headlineContent = { Text(p.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(listOfNotNull(p.channel.ifBlank { state.groupOf(p.channelId)?.name ?: "" },
                            TodayLogic.recordMark(p.recording)).filter { it.isNotBlank() }.joinToString(" · ")) },
                        trailingContent = {
                            androidx.compose.foundation.layout.Row {
                                if (p.start > now + 60) IconButton(onClick = {
                                    scope.launch {
                                        state.say(state.toggleReminder(p.programme()))
                                        result = result?.let { SearchLogic.withReminder(it, p.id, !reminded) }
                                    }
                                }) { Icon(if (reminded) Icons.Filled.NotificationsActive else Icons.Filled.Notifications, if (reminded) T("Reminder on") else T("Remind me")) }
                                if (p.end > now && p.recording == null) IconButton(onClick = {
                                    scope.launch {
                                        state.say(Actions.record(state, p.programme()))
                                        result = result?.let { SearchLogic.withRecording(it, p.id, ItemRecording(null, "planned")) }
                                    }
                                }) { Icon(Icons.Filled.FiberManualRecord, T("Record"), tint = Tone.live) }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { details = p.programme() },
                    )
                }
                section(T("Films"), r.films.size)
                items(r.films, key = { "f${it.id}" }) { f ->
                    Row(Icons.Filled.Movie, f.title, f.year) {
                        val known = state.films.value?.items?.firstOrNull { it.id == f.id }
                        when {
                            known != null && !known.provider && known.vod == null -> PlayerActivity.film(ctx, known.id, uk.berrie.tv.data.Films.resumeAt(known) ?: 0.0)
                            f.vod != null -> {
                                val film = known ?: Film(id = f.id, kind = "provider", vod = f.vod, title = f.title, year = f.year, poster = f.poster)
                                PlayerActivity.provider(ctx, film, uk.berrie.tv.data.Films.resumeAt(film) ?: 0.0)
                            }
                            else -> state.say(T("“%s” is not reachable from here", f.title))
                        }
                    }
                }
                section(T("Series"), r.series.size)
                items(r.series, key = { "s${it.id}" }) { s ->
                    Row(Icons.Filled.Tv, s.title, s.year) {
                        val full = state.series.value?.items?.firstOrNull { it.id == s.id }
                        if (full != null) show = full else state.say(T("“%s” is not loaded yet", s.title))
                    }
                }
                section(T("Radio"), r.radio.size)
                items(r.radio, key = { "r${it.id}" }) { st ->
                    Row(Icons.Filled.Radio, st.name, null) {
                        state.radio.value?.firstOrNull { it.id == st.id }?.let { RadioPlayer.play(ctx, it, background = true) }
                    }
                }
            }
        }
    }
    details?.let { p -> ProgrammeSheet(state, p) { details = null } }
}

private fun LazyListScope.section(title: String, count: Int) {
    if (count > 0) item(key = "h$title") { SectionTitle(title, trailing = "$count") }
}

@Composable
private fun Row(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String?, onClick: () -> Unit) {
    ListItem(
        leadingContent = { Icon(icon, null, Modifier.size(24.dp)) },
        headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = sub?.takeIf { it.isNotBlank() }?.let { { Text(it) } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
