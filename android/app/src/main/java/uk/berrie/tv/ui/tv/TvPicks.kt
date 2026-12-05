package uk.berrie.tv.ui.tv

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.PickVote
import uk.berrie.tv.data.Picks
import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.FilmPoster
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.PicksActions
import uk.berrie.tv.ui.common.TodayActions

/** The vote of a colour key on the remote (as on webOS): green like, red don't like, yellow don't know. */
internal fun pickKey(keyCode: Int): PickVote? = when (keyCode) {
    KeyEvent.KEYCODE_PROG_GREEN -> PickVote.LIKE
    KeyEvent.KEYCODE_PROG_RED -> PickVote.DISLIKE
    KeyEvent.KEYCODE_PROG_YELLOW -> PickVote.UNKNOWN
    else -> null
}

/**
 * Berrie picks on the TV (webOS picksView): the card with the buttons under the D-pad; the colour keys vote too.
 * [autoFocus]: the focus goes to Like at once (opened from Today); in the tab only after a vote, so moving
 * along the tabs is not interrupted.
 */
@Composable
internal fun TvPicks(state: AppState, autoFocus: Boolean, openToday: () -> Unit) {
    val s by state.picks.state.collectAsState()
    val ctx = LocalContext.current
    val first = remember { FocusRequester() }
    var confirmReset by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state.picks.open() }
    val p = s
    // after a vote (or undo) and when a round comes: the focus back on the first button
    var focusWanted by remember { mutableStateOf(autoFocus) }
    LaunchedEffect(p?.i, p?.loading, confirmReset, focusWanted) {
        if (focusWanted && p != null && !p.loading) runCatching { first.requestFocus() }
    }
    fun vote(v: PickVote) { focusWanted = true; state.picks.vote(v) }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        val v = pickKey(e.key.nativeKeyCode)
        if (v != null && state.picks.state.value?.card != null) {
            if (e.type == KeyEventType.KeyDown) vote(v)
            true
        } else false
    }) {
        val c = p?.card
        if (c != null && c.backdrop.isNotBlank()) AsyncImage(c.backdrop, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(.2f))
        Column(Modifier.fillMaxSize().padding(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(T("Berrie picks"), fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (c != null && p != null) {
                    Text(Picks.counter(p), fontSize = 20.sp, color = Palette.cyan, modifier = Modifier.padding(end = 24.dp))
                    Text(Picks.soFar(p.counts), fontSize = 18.sp, color = Palette.muted)
                }
            }
            // an actor round; what was told to Berrie (on the phone or the desktop)
            p?.let { Picks.themeTitle(it.theme) }?.takeIf { c != null }?.let { Text("❓ " + it, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Palette.cyan) }
            p?.let { Picks.steerLine(it.steer) }?.let { Text(it, fontSize = 16.sp, color = Palette.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
            when {
                p == null || p.loading -> Text(T("Berrie is choosing 10 films for you…"), color = Palette.muted, modifier = Modifier.padding(top = 12.dp))
                p.error != null -> Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(p.error, color = Palette.red)
                    Box(Modifier.focusRequester(first)) { TvButton(TvStyle.Primary, { focusWanted = true; state.picks.load() }) { Text(T("Try again")) } }
                }
                !p.available -> Text(T("Berrie has no films to choose from yet: a TMDB key is needed on the website (Media). Try again later."),
                    color = Palette.muted, modifier = Modifier.padding(top = 12.dp))
                c == null -> Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(T("Round done!"), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text(Picks.roundScore(p), fontSize = 26.sp)
                    Picks.likesLine(p.taste)?.let { Text(it, fontSize = 18.sp) }
                    Picks.dislikesLine(p.taste)?.let { Text(it, fontSize = 18.sp) }
                    Text(Picks.known(p.counts, p.readyAt), color = Palette.muted)
                    if (confirmReset) {
                        Text(T("Forget all your answers and start again?"), fontSize = 20.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvButton(TvStyle.Primary, { confirmReset = false; focusWanted = true; state.picks.reset() }) { Text(T("Start again")) }
                            Box(Modifier.focusRequester(first)) { TvButton(TvStyle.Secondary, { confirmReset = false }) { Text(T("Cancel")) } }
                        }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.focusRequester(first)) { TvButton(TvStyle.Primary, { focusWanted = true; state.picks.load() }) { Text(T("▶ Next 10")) } }
                        if (p.done.isNotEmpty()) TvButton(TvStyle.Secondary, { focusWanted = true; state.picks.undo() }) { Text(T("↶ Back")) }
                        TvButton(TvStyle.Secondary, openToday) { Text(T("Today")) }
                        TvButton(TvStyle.Secondary, { focusWanted = true; confirmReset = true }) { Text(T("Start again")) }
                    }
                }
                else -> Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    FilmPoster(TodayActions.posterFilm("pk-${c.id}", c.title, c.poster), c.poster.ifBlank { null }, Modifier.width(240.dp),
                        badges = false, titleSize = 18.sp)
                    Column(Modifier.padding(start = 24.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(c.title, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.originalTitle.isNotBlank() && c.originalTitle != c.title)
                            Text(c.originalTitle, color = Palette.muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Picks.facts(c), color = Palette.muted, fontSize = 16.sp)
                        if (c.director.isNotBlank()) Text(T("Director: ") + c.director, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.cast.isNotEmpty()) Text(T("With ") + c.cast.joinToString(", "), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.tagline.isNotBlank()) Text("“" + c.tagline + "”", fontStyle = FontStyle.Italic, color = Palette.cyan, fontSize = 16.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(c.overview, fontSize = 16.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (c.ask.isNullOrEmpty()) TvButton(TvStyle.Secondary, { vote(PickVote.SUPERLIKE) }) { Text(Picks.label(PickVote.SUPERLIKE)) }
                            Box(Modifier.focusRequester(first)) { TvButton(TvStyle.Primary, { vote(PickVote.LIKE) }) { Text(Picks.label(PickVote.LIKE, c.ask.isNotEmpty())) } }
                            TvButton(TvStyle.Secondary, { vote(PickVote.UNKNOWN) }) { Text(Picks.label(PickVote.UNKNOWN, c.ask.isNotEmpty())) }
                            TvButton(TvStyle.Secondary, { vote(PickVote.DISLIKE) }) { Text(Picks.label(PickVote.DISLIKE, c.ask.isNotEmpty())) }
                            if (c.trailer.isNotBlank() || c.trailerUrl.isNotBlank()) TvButton(TvStyle.Secondary, { PicksActions.trailer(ctx, state, c) }) { Text("▶ " + T("Trailer")) }
                            if (c.vod != null) TvButton(TvStyle.Secondary, { PicksActions.watch(ctx, state, c) }) { Text("▶ " + T("Watch")) }
                            if (p.done.isNotEmpty()) TvButton(TvStyle.Secondary, { focusWanted = true; state.picks.undo() }) { Text("↶") }
                        }
                        Text(T("Remote: GREEN like · YELLOW don't know · RED don't like"), color = Palette.muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
