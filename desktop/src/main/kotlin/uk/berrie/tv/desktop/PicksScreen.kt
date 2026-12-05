package uk.berrie.tv.desktop

import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import uk.berrie.tv.data.PickVote
import uk.berrie.tv.data.Picks
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TasteCard

/**
 * Berrie picks (webOS picksView): 10 films a round, like / don't know / don't like by button or keyboard
 * (→ like, ← don't like, ↑ ↓ don't know, Backspace back); Trailer opens the browser, Watch plays a film that
 * is in the catalogue; "✎ Why?" (or W) opens a popup to say why, then like or don't like (Ask Berrie reads it).
 * After 10: the round's score and what Berrie thinks.
 */
@Composable
fun PicksScreen(state: DesktopState, openToday: () -> Unit) {
    val s by state.picks.state.collectAsState()
    val focus = remember { FocusRequester() }
    var confirmReset by remember { mutableStateOf(false) }
    var askWhy by remember { mutableStateOf(false) }
    var talkOpen by remember { mutableStateOf(false) }          // Talk to Berrie: the keys are for the text            // the "why" popup: the keys are for the text
    LaunchedEffect(Unit) { state.picks.open() }
    LaunchedEffect(s?.i, s?.loading, confirmReset) { if (!confirmReset) runCatching { focus.requestFocus() } }
    val p = s
    val c = p?.card

    Box(Modifier.fillMaxSize().focusRequester(focus).focusable().onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown || confirmReset || askWhy || talkOpen) return@onPreviewKeyEvent false
        val cur = state.picks.state.value ?: return@onPreviewKeyEvent false
        val v = PicksKeys.vote(e.key)
        when {
            v != null && cur.card != null -> { state.picks.vote(v); true }
            PicksKeys.undo(e.key) && cur.done.isNotEmpty() -> { state.picks.undo(); true }
            e.key == androidx.compose.ui.input.key.Key.W && cur.card != null && cur.card!!.ask.isEmpty() -> { askWhy = true; true }
            else -> false
        }
    }) {
        if (c != null && c.backdrop.isNotBlank()) AsyncImage(c.backdrop, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(.16f))
        Column(Modifier.fillMaxSize()) {
            TopBar(T("Berrie picks")) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (c != null && p != null) {
                        Text(Picks.counter(p), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text(Picks.soFar(p.counts), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { talkOpen = true }) { Text("💬 " + T("Talk to Berrie")) }
                }
            }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
                p?.let { Picks.themeTitle(it.theme) }?.takeIf { c != null }?.let {
                    Text("❓ " + it, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                }
                p?.let { Picks.steerLine(it.steer) }?.let { line ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { state.picks.forgetSteer() }) { Text(T("Forget")) }
                    }
                }
            }
            Column(Modifier.padding(horizontal = 24.dp).widthIn(max = 1100.dp).verticalScroll(rememberScrollState())) {
                when {
                    p == null || p.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(24.dp))
                        Text("  " + T("Berrie is choosing 10 films for you…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    p.error != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(p.error, color = MaterialTheme.colorScheme.error)
                        Button(onClick = { state.picks.load() }) { Text(T("Try again")) }
                    }
                    !p.available -> Text(T("Berrie has no films to choose from yet: a TMDB key is needed on the website (Media). Try again later."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    c == null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(T("Round done!"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text(Picks.roundScore(p), style = MaterialTheme.typography.headlineSmall)
                        Picks.likesLine(p.taste)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                        Picks.dislikesLine(p.taste)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                        Text(Picks.known(p.counts, p.readyAt), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { state.picks.load() }) { Text(T("▶ Next 10")) }
                            if (p.done.isNotEmpty()) OutlinedButton(onClick = { state.picks.undo() }) { Text(T("↶ Back")) }
                            OutlinedButton(onClick = { talkOpen = true }) { Text("💬 " + T("Talk to Berrie: tell what you want")) }
                            OutlinedButton(onClick = openToday) { Text(T("Today")) }
                            OutlinedButton(onClick = { confirmReset = true }) { Text(T("Start again"), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    else -> CardView(state, c, canUndo = p.done.isNotEmpty()) { askWhy = true }
                }
            }
        }
    }
    if (talkOpen) {
        val talk by state.picks.talk.collectAsState()
        val busy by state.picks.talking.collectAsState()
        var text by remember { mutableStateOf("") }
        val fr = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { talkOpen = false },
            title = { Text("💬 " + T("Talk to Berrie")) },
            text = {
                Column(Modifier.widthIn(min = 560.dp, max = 720.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (talk.isEmpty()) Text(T("Tell Berrie what you like or don't like, in your own words: a genre, a decade, an actor, a film you love. Berrie uses it for the next rounds."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    talk.forEach { (who, msg) ->
                        val me = who == "me"
                        Text(msg, modifier = Modifier.padding(start = if (me) 48.dp else 0.dp, end = if (me) 0.dp else 48.dp)
                            .background(if (me) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                            color = if (me) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                    }
                    if (busy) CircularProgressIndicator(Modifier.width(24.dp))
                    OutlinedTextField(text, { text = it.take(800) }, placeholder = { Text(T("E.g. I love comedies, just not the silly ones")) },
                        minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth().focusRequester(fr)
                            .onPreviewKeyEvent { e ->      // Enter sends, Shift+Enter a new line
                                if (e.type == KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.Enter && !e.isShiftPressed && text.isNotBlank() && !busy) {
                                    state.picks.say(text); text = ""; true
                                } else false
                            })
                    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (talk.any { it.first == "berrie" } && !busy) OutlinedButton(onClick = { talkOpen = false; state.picks.load() }) { Text(T("▶ Next 10")) }
                    Button(enabled = text.isNotBlank() && !busy, onClick = { state.picks.say(text); text = "" }) { Text(T("Send")) }
                }
            },
            dismissButton = { TextButton(onClick = { talkOpen = false }) { Text(T("Close")) } },
        )
    }
    if (askWhy && c != null && p != null) AlertDialog(
        onDismissRequest = { askWhy = false },
        title = { Text(c.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            val fr = remember { FocusRequester() }
            OutlinedTextField(p.draft, { state.picks.type(it) }, placeholder = { Text(Picks.noteHint()) }, minLines = 3, maxLines = 6,
                modifier = Modifier.widthIn(min = 480.dp).focusRequester(fr))
            LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { askWhy = false }) { Text(T("Cancel")) }
                FilledTonalButton(onClick = { askWhy = false; state.picks.vote(PickVote.DISLIKE) }) { Text(Picks.label(PickVote.DISLIKE)) }
                Button(onClick = { askWhy = false; state.picks.vote(PickVote.LIKE) }) { Text(Picks.label(PickVote.LIKE)) }
            }
        },
    )
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text(T("Start again?")) },
        text = { Text(T("Forget all your answers and start again?")) },
        confirmButton = { Button(onClick = { confirmReset = false; state.picks.reset() }) { Text(T("Start again")) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(T("Cancel")) } },
    )
}

@Composable
private fun CardView(state: DesktopState, c: TasteCard, canUndo: Boolean, why: () -> Unit) {
    Row(Modifier.glass(RoundedCornerShape(20.dp)).padding(20.dp)) {
        FilmPoster(uk.berrie.tv.data.Film(id = "pk-${c.id}", kind = "provider", title = c.title, poster = c.poster), c.poster.ifBlank { null }, Modifier.width(240.dp), badges = false)
        Column(Modifier.padding(start = 24.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(c.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (c.originalTitle.isNotBlank() && c.originalTitle != c.title)
                Text(c.originalTitle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Picks.facts(c), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (c.director.isNotBlank()) Text(T("Director: ") + c.director, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.cast.isNotEmpty()) Text(T("With ") + c.cast.joinToString(", "), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (c.tagline.isNotBlank()) Text("“" + c.tagline + "”", fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.primary)
            Text(c.overview, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (c.ask.isNullOrEmpty()) OutlinedButton(onClick = { state.picks.vote(PickVote.SUPERLIKE) }) { Text(Picks.label(PickVote.SUPERLIKE)) }
                Button(onClick = { state.picks.vote(PickVote.LIKE) }) { Text(Picks.label(PickVote.LIKE, c.ask.isNotEmpty())) }
                FilledTonalButton(onClick = { state.picks.vote(PickVote.UNKNOWN) }) { Text(Picks.label(PickVote.UNKNOWN, c.ask.isNotEmpty())) }
                FilledTonalButton(onClick = { state.picks.vote(PickVote.DISLIKE) }) { Text(Picks.label(PickVote.DISLIKE, c.ask.isNotEmpty())) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val trailer = c.trailerUrl.ifBlank { if (c.trailer.isNotBlank()) "https://www.youtube.com/watch?v=" + c.trailer else "" }
                if (trailer.isNotBlank()) OutlinedButton(onClick = { openUrl(trailer) }) { Text("▶ " + T("Trailer")) }
                Picks.film(c)?.let { f -> OutlinedButton(onClick = { state.playFilm(f) }) { Text("▶ " + T("Watch")) } }
                if (c.ask.isEmpty()) OutlinedButton(onClick = why) { Text("✎ " + T("Why?")) }
                if (canUndo) OutlinedButton(onClick = { state.picks.undo() }) { Text("↶") }
            }
            Text(T("Keys: → like · ↑ don't know · ← don't like · W why · Backspace back"), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
