@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package uk.berrie.tv.desktop

import androidx.compose.foundation.layout.Arrangement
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
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.ui.common.Fmt
import kotlin.math.roundToInt

/** The Films section's logic without a screen (tested in DesktopLogicTest). */
object Films {
    const val FILMS = "films"
    const val ARCHIVE = "archive"

    /** The tab shown: the archive only when asked for and there is something in it. */
    fun tab(items: List<Film>, wanted: String): String = if (wanted == ARCHIVE && items.any { it.archive }) ARCHIVE else FILMS

    /** The items of [tab], in the server's order. */
    fun shown(items: List<Film>, tab: String): List<Film> = items.filter { it.archive == (tab == ARCHIVE) }

    /** Grouped by `group`, the groups in the order they first appear. */
    fun grouped(items: List<Film>): List<Pair<String, List<Film>>> =
        items.groupBy { it.group }.map { (g, list) -> g to list }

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
}

@Composable
fun FilmsScreen(state: DesktopState) {
    var wanted by remember { mutableStateOf(Films.FILMS) }
    var open by remember { mutableStateOf<Film?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { state.refreshFilms() }      // reload every time the section opens
    val list = state.films
    val items = list?.items ?: emptyList()
    val tab = Films.tab(items, wanted)
    Column(Modifier.fillMaxSize()) {
        TopBar("Films") { IconButton(onClick = { scope.launch { state.refreshFilms() } }) { Icon(Icons.Filled.Refresh, "Refresh") } }
        if (items.any { it.archive })
            Segmented(listOf("Films", "Recordings archive"), if (tab == Films.ARCHIVE) 1 else 0,
                { wanted = if (it == 1) Films.ARCHIVE else Films.FILMS }, Modifier.padding(horizontal = 24.dp))
        when {
            list == null -> Empty(Icons.Filled.Movie, "Loading…")
            !list.available -> Empty(Icons.Filled.CloudOff, "The home server cannot be reached" + (list.reason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""))
            else -> FilmGrid(state, Films.shown(items, tab)) { f -> if (f.ready) open = f else state.say("${f.title} is still being converted") }
        }
    }
    // the dialog follows the list, so a progress saved meanwhile shows up in it
    open?.let { o -> FilmDialog(state, items.firstOrNull { it.id == o.id } ?: o) { open = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmGrid(state: DesktopState, shown: List<Film>, onClick: (Film) -> Unit) {
    if (shown.isEmpty()) { Empty(Icons.Filled.Movie, "No films yet. Add a folder on the website: Admin → Media."); return }
    LazyVerticalGrid(GridCells.Adaptive(330.dp), contentPadding = PaddingValues(24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Films.grouped(shown).forEach { (group, films) ->
            if (group.isNotBlank()) item(key = "g:$group", span = { GridItemSpan(maxLineSpan) }) { SectionTitle(group, "${films.size}") }
            items(films, key = { "f:${it.id}" }) { f -> FilmCard(f) { onClick(f) } }
        }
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
            Column(Modifier.widthIn(max = 600.dp)) {
                val sub = listOfNotNull(f.group.takeIf { it.isNotBlank() }, f.start?.let { Fmt.dayTime(it) },
                    f.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) }).joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
