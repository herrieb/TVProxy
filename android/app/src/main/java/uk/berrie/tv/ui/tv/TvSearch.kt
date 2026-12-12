package uk.berrie.tv.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import uk.berrie.tv.data.T
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.SearchLogic
import uk.berrie.tv.data.SearchProgramme
import uk.berrie.tv.data.SearchResult
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Palette

/**
 * Search everything (GET /search): channels, the guide of the coming 7 days, films, series and
 * radio. A programme opens its page (Record / Remind me). A server without /search: the guide search.
 */
@Composable
internal fun TvSearchTab(state: AppState, open: (TvPage) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    // text typed on a phone's remote replaces the query (docs/API_DEC12.md E)
    val remoteText by uk.berrie.tv.remote.RemoteTarget.text.collectAsState()
    LaunchedEffect(remoteText) { remoteText?.let { query = it; uk.berrie.tv.remote.RemoteTarget.text.value = null } }
    var result by remember { mutableStateOf<SearchResult?>(null) }
    val reminders by state.reminders.collectAsState()
    val ctx = LocalContext.current
    LaunchedEffect(query) {
        if (!SearchLogic.valid(query)) { result = null; return@LaunchedEffect }
        delay(500)
        val q = query.trim()
        result = state.attempt { it.searchAll(q) }.getOrNull()
            ?: state.guard(quiet = true) { a -> SearchResult(programmes = a.search(q).items.map { SearchProgramme(it.id, it.channelId, it.start, it.end, it.title, it.description) }) }
            ?: SearchResult()
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(6.dp)) {
        item(key = "field") {
            androidx.compose.material3.OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.width(560.dp),
                placeholder = { androidx.compose.material3.Text(T("Channel, programme, film, series, radio…")) },
            )
        }
        val r = result
        when {
            !SearchLogic.valid(query) -> item(key = "hint") { Text(T("Type at least 2 letters"), color = Palette.muted) }
            r == null -> item(key = "busy") { Text(T("Searching…"), color = Palette.muted) }
            r.empty -> item(key = "none") { Text(T("Nothing found for “%s”", query.trim()), color = Palette.muted) }
            else -> {
                heading(T("Channels"), r.channels.size)
                items(r.channels, key = { "c${it.channelId}" }) { c ->
                    Line(c.name, "") { state.groupOf(c.channelId)?.let { PlayerActivity.live(ctx, it.key, c.channelId) } }
                }
                heading(T("Guide"), r.programmes.size)
                items(r.programmes, key = { "p${it.id}" }) { p ->
                    val marks = listOfNotNull(TodayLogic.recordMark(p.recording),
                        if (p.reminder || reminders.any { it.programmeId == p.id }) "🔔" else null).joinToString(" ")
                    Line(p.title, "${Fmt.dayTime(p.start)} · ${p.channel.ifBlank { state.groupOf(p.channelId)?.name ?: "" }}", marks) {
                        open(TvPage.Prog(p.programme()))
                    }
                }
                heading(T("Films"), r.films.size)
                items(r.films, key = { "f${it.id}" }) { f ->
                    Line(f.title, f.year) {
                        val known = state.films.value?.items?.firstOrNull { it.id == f.id }
                        val film = known ?: f.vod?.let { Film(id = f.id, kind = "provider", vod = it, title = f.title, year = f.year, poster = f.poster) }
                        if (film != null) open(TvPage.FilmP(film)) else state.say("“" + f.title + "”" + T(" is not reachable from here"))
                    }
                }
                heading(T("Series"), r.series.size)
                items(r.series, key = { "s${it.id}" }) { s -> Line(s.title, s.year) { open(TvPage.ShowP(s.id)) } }
                heading(T("Radio"), r.radio.size)
                items(r.radio, key = { "r${it.id}" }) { st -> Line(st.name, "") { RadioActivity.start(ctx, st.id) } }
            }
        }
    }
}

private fun LazyListScope.heading(title: String, count: Int) {
    if (count > 0) item(key = "h$title") { RowTitle("$title ($count)") }
}

@Composable
private fun Line(title: String, sub: String, mark: String = "", onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.fillMaxWidth(), focusedScale = 1.02f) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub.isNotBlank()) Text(sub, color = Palette.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (mark.isNotBlank()) Text(mark, color = Palette.red, fontSize = 13.sp)
        }
    }
}
