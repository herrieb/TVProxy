package uk.berrie.tv.ui.phone

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.PickVote
import uk.berrie.tv.data.Picks
import uk.berrie.tv.data.PicksState
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TasteCard
import uk.berrie.tv.ui.common.FilmPoster
import uk.berrie.tv.ui.common.PicksActions
import uk.berrie.tv.ui.common.TodayActions
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass

/**
 * Berrie picks on the phone (webOS picksView): one big card at a time. Swipe right = like, left = don't like,
 * up = don't know (the card follows the finger, turns a little and flies off past the threshold), or the
 * three buttons; Trailer, Watch (in the catalogue) and undo; "✎ Why?" opens a popup to say why, then like or
 * don't like (Ask Berrie reads it). After 10: the round's score and what Berrie thinks.
 */
@Composable
fun PicksScreen(state: AppState, back: () -> Unit, openToday: () -> Unit) {
    val s by state.picks.state.collectAsState()
    val ctx = LocalContext.current
    var confirmReset by remember { mutableStateOf(false) }
    var talkOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state.picks.open() }

    Column(Modifier.fillMaxSize()) {
        AppBar(T("Berrie picks"), subtitle = s?.takeIf { it.card != null }?.let { Picks.counter(it) + "   " + Picks.soFar(it.counts) },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } },
            actions = { TextButton(onClick = { talkOpen = true }) { Text("💬 " + T("Talk to Berrie")) } })
        val p = s
        // an actor round, and what was told to Berrie (with Forget)
        p?.let { Picks.themeTitle(it.theme) }?.takeIf { p.card != null }?.let {
            Text("❓ " + it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp))
        }
        p?.let { Picks.steerLine(it.steer) }?.let { line ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = { state.picks.forgetSteer() }) { Text(T("Forget")) }
            }
        }
        when {
            p == null || p.loading -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text(T("Berrie is choosing 10 films for you…"), color = Tone.muted, modifier = Modifier.padding(top = 12.dp))
            }
            p.error != null -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(p.error, color = MaterialTheme.colorScheme.error)
                Button(onClick = { state.picks.load() }) { Text(T("Try again")) }
            }
            !p.available -> Text(T("Berrie has no films to choose from yet: a TMDB key is needed on the website (Media). Try again later."),
                color = Tone.muted, modifier = Modifier.padding(16.dp))
            p.card == null -> RoundDone(state, p, openToday, { talkOpen = true }) { confirmReset = true }
            else -> CardView(state, p, p.card!!) { PicksActions.trailer(ctx, state, it) }
        }
    }
    if (talkOpen) TalkDialog(state, close = { talkOpen = false }) { talkOpen = false; state.picks.load() }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text(T("Start again?")) },
        text = { Text(T("Forget all your answers and start again?")) },
        confirmButton = { TextButton(onClick = { confirmReset = false; state.picks.reset() }) { Text(T("Start again")) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(T("Cancel")) } },
    )
}

@Composable
private fun CardView(state: AppState, p: PicksState, c: TasteCard, trailer: (TasteCard) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // the card's place while dragged (px); a new card starts in the middle
    val dx = remember(c.id) { Animatable(0f) }
    val dy = remember(c.id) { Animatable(0f) }
    var flying by remember(c.id) { mutableStateOf(false) }
    var askWhy by remember(c.id) { mutableStateOf(false) }
    fun fly(v: PickVote) {
        if (flying) return
        flying = true
        scope.launch {
            val far = with(density) { 900.dp.toPx() }
            val (tx, ty) = when (v) { PickVote.LIKE -> far to dy.value; PickVote.SUPERLIKE -> far to 0f; PickVote.DISLIKE -> -far to dy.value; PickVote.UNKNOWN -> dx.value to -far }
            launch { dx.animateTo(tx, tween(220)) }
            dy.animateTo(ty, tween(220))
            state.picks.vote(v)
        }
    }
    val hint: PickVote? = with(density) { Picks.swipe(dx.value.toDp().value, dy.value.toDp().value, Picks.SWIPE_DP / 2) }

    Box(Modifier.fillMaxSize()) {
        // the backdrop, faint behind everything
        if (c.backdrop.isNotBlank()) AsyncImage(c.backdrop, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(.18f))
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Column(
                    Modifier.fillMaxSize()
                        .graphicsLayer { translationX = dx.value; translationY = dy.value; rotationZ = Picks.tilt(with(density) { dx.value.toDp().value }) }
                        .glass(RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
                        .pointerInput(c.id) {
                            detectDragGestures(
                                onDragEnd = {
                                    val v = Picks.swipe(dx.value.toDp().value, dy.value.toDp().value)
                                    if (v != null) fly(v) else scope.launch { launch { dx.animateTo(0f) }; dy.animateTo(0f) }
                                },
                                onDragCancel = { scope.launch { launch { dx.animateTo(0f) }; dy.animateTo(0f) } },
                            ) { change, drag ->
                                change.consume()
                                if (!flying) scope.launch { dx.snapTo(dx.value + drag.x); dy.snapTo(dy.value + drag.y) }
                            }
                        }
                        .padding(14.dp),
                ) {
                    Row {
                        FilmPoster(TodayActions.posterFilm("pk-${c.id}", c.title, c.poster), c.poster.ifBlank { null }, Modifier.width(130.dp),
                            badges = false, titleSize = 14.sp)
                        Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(c.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (c.originalTitle.isNotBlank() && c.originalTitle != c.title)
                                Text(c.originalTitle, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(Picks.facts(c), style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                            if (c.director.isNotBlank()) Text(T("Director: ") + c.director, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (c.cast.isNotEmpty()) Text(T("With ") + c.cast.joinToString(", "), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (c.tagline.isNotBlank()) Text("“" + c.tagline + "”", fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 10.dp))
                    // no scrolling in the card: an upward drag is "don't know"
                    Text(c.overview, style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp).weight(1f, fill = false))
                }
                // what letting go now does
                hint?.let { v ->
                    Text(v.emoji, fontSize = 64.sp, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center))
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.ask.isNullOrEmpty()) OutlinedButton(onClick = { fly(PickVote.SUPERLIKE) }, modifier = Modifier.weight(1f)) { Text(Picks.label(PickVote.SUPERLIKE), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Button(onClick = { fly(PickVote.LIKE) }, modifier = Modifier.weight(1f)) { Text(Picks.label(PickVote.LIKE, c.ask.isNotEmpty()), maxLines = 1) }
                FilledTonalButton(onClick = { fly(PickVote.UNKNOWN) }, modifier = Modifier.weight(1f)) { Text(Picks.label(PickVote.UNKNOWN, c.ask.isNotEmpty()), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                FilledTonalButton(onClick = { fly(PickVote.DISLIKE) }, modifier = Modifier.weight(1f)) { Text(Picks.label(PickVote.DISLIKE, c.ask.isNotEmpty()), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (c.trailer.isNotBlank() || c.trailerUrl.isNotBlank()) OutlinedButton(onClick = { trailer(c) }) { Text("▶ " + T("Trailer")) }
                if (c.vod != null) OutlinedButton(onClick = { PicksActions.watch(ctx, state, c) }) { Text("▶ " + T("Watch")) }
                if (c.ask.isEmpty()) OutlinedButton(onClick = { askWhy = true }) { Text("✎ " + T("Why?")) }
                if (p.done.isNotEmpty()) OutlinedButton(onClick = { state.picks.undo() }) { Text("↶") }
            }
            if (askWhy) WhyDialog(p.draft, c.title, { state.picks.type(it) }, { askWhy = false }) { v -> askWhy = false; fly(v) }
            Text(T("Swipe: right like · up don't know · left don't like"), style = MaterialTheme.typography.labelSmall, color = Tone.muted,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }
    }
}

/**
 * Talk to Berrie: say what you want ("I love comedies, just not slapstick", "more 90s films", "anything with Jim
 * Carrey"); Berrie answers and steers the next rounds. "Next 10 with this" starts a round with it.
 */
@Composable
private fun TalkDialog(state: AppState, close: () -> Unit, next: () -> Unit) {
    val talk by state.picks.talk.collectAsState()
    val busy by state.picks.talking.collectAsState()
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("💬 " + T("Talk to Berrie")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (talk.isEmpty()) Text(T("Tell Berrie what you like or don't like, in your own words: a genre, a decade, an actor, a film you love. Berrie uses it for the next rounds."),
                    color = Tone.muted, style = MaterialTheme.typography.bodyMedium)
                talk.forEach { (who, msg) ->
                    val me = who == "me"
                    Text(msg, style = MaterialTheme.typography.bodyMedium,
                        color = if (me) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(start = if (me) 32.dp else 0.dp, end = if (me) 0.dp else 32.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (me) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                            .padding(10.dp))
                }
                if (busy) CircularProgressIndicator(Modifier.padding(4.dp))
                OutlinedTextField(text, { text = it.take(800) }, placeholder = { Text(T("E.g. I love comedies, just not the silly ones")) },
                    minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (talk.any { it.first == "berrie" } && !busy) OutlinedButton(onClick = next) { Text(T("▶ Next 10")) }
                Button(enabled = text.isNotBlank() && !busy, onClick = { state.picks.say(text); text = "" }) { Text(T("Send")) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(T("Close")) } },
    )
}

/** "Why?": the reason in your own words, then like or don't like (Cancel keeps the text for the card). */
@Composable
private fun WhyDialog(text: String, title: String, type: (String) -> Unit, close: () -> Unit, vote: (PickVote) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(text, type, placeholder = { Text(Picks.noteHint()) }, minLines = 3, maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = close) { Text(T("Cancel")) }
                FilledTonalButton(onClick = { vote(PickVote.DISLIKE) }) { Text(Picks.label(PickVote.DISLIKE), maxLines = 1) }
                Button(onClick = { vote(PickVote.LIKE) }) { Text(Picks.label(PickVote.LIKE), maxLines = 1) }
            }
        },
    )
}

@Composable
private fun RoundDone(state: AppState, p: PicksState, openToday: () -> Unit, talk: () -> Unit, reset: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(T("Round done!"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(Picks.roundScore(p), style = MaterialTheme.typography.titleLarge)
        Picks.likesLine(p.taste)?.let { Text(it) }
        Picks.dislikesLine(p.taste)?.let { Text(it) }
        Text(Picks.known(p.counts, p.readyAt), color = Tone.muted)
        Button(onClick = { state.picks.load() }, modifier = Modifier.fillMaxWidth()) { Text(T("▶ Next 10")) }
        OutlinedButton(onClick = talk, modifier = Modifier.fillMaxWidth()) { Text("💬 " + T("Talk to Berrie: tell what you want")) }
        if (p.done.isNotEmpty()) OutlinedButton(onClick = { state.picks.undo() }, modifier = Modifier.fillMaxWidth()) { Text(T("↶ Back")) }
        OutlinedButton(onClick = openToday, modifier = Modifier.fillMaxWidth()) { Text(T("Today")) }
        OutlinedButton(onClick = reset, modifier = Modifier.fillMaxWidth()) { Text(T("Start again"), color = MaterialTheme.colorScheme.error) }
    }
}
