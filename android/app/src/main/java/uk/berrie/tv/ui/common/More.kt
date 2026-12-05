package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.CastDevice
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.CastLogic
import uk.berrie.tv.data.CastNext
import uk.berrie.tv.data.Clock
import uk.berrie.tv.data.Details
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.Reminder
import uk.berrie.tv.data.ReminderLogic
import uk.berrie.tv.data.Series
import uk.berrie.tv.data.ServerReminder
import uk.berrie.tv.data.SubtitleList
import uk.berrie.tv.data.Subtitles
import uk.berrie.tv.player.PlayerActivity

/** Starts activities from the application context (a cast that arrives while any screen is open). */
private class NewTask(base: Context) : ContextWrapper(base) {
    override fun startActivity(intent: Intent) = super.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Opens [url] in the app that handles it (YouTube, Spotify, the browser); false when there is none. */
fun openUrl(ctx: Context, url: String): Boolean = runCatching {
    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
}.isSuccess

/** Plays what another device sent here (GET /cast/next), with a toast "From <from>". */
object CastPlay {
    fun play(context: Context, state: AppState, n: CastNext) {
        val item = n.item ?: return
        val ctx = NewTask(context.applicationContext)
        val pos = n.positionS
        val ok = runCatching { start(ctx, state, item, pos) }.getOrDefault(false)
        val from = n.from.ifBlank { T("another device") }
        Toast.makeText(context.applicationContext, if (ok) T("From ") + from else T("From %s: cannot play this here", from), Toast.LENGTH_SHORT).show()
    }

    /** Plays [item] on this device (at [pos]); false when it cannot be played here. */
    fun start(ctx: Context, state: AppState, item: CastItem, pos: Double): Boolean {
        val films = state.films.value?.items ?: emptyList()
        when (item.kind) {
            "live" -> {
                val g = item.channelId?.let { state.groupOf(it) } ?: return false
                PlayerActivity.live(ctx, g.key, variantId = item.channelId)
            }
            "film" -> {
                val f = films.firstOrNull { it.id == item.filmId } ?: return false
                PlayerActivity.film(ctx, f.id, pos)
            }
            "provider" -> {
                val vod = item.vod ?: return false
                val f = films.firstOrNull { it.vod == vod } ?: Film(id = "p$vod", kind = "provider", vod = vod, title = "Film")
                PlayerActivity.provider(ctx, f, pos)
            }
            "episode" -> {
                val vod = item.vod ?: return false
                val show = state.series.value?.items?.firstOrNull { it.id == item.showId }
                val ep = show?.let { s -> Series.episodes(s).firstOrNull { it.vod == vod } }
                if (show != null && ep != null) PlayerActivity.episode(ctx, show, ep, pos)
                else PlayerActivity.provider(ctx, Film(id = "p$vod", kind = "provider", vod = vod, title = "Episode"), pos, item.showId)
            }
            "recording" -> {
                val id = item.recordingId ?: return false
                if (state.library.value?.any { it.id == id } != true) return false
                PlayerActivity.recording(ctx, id, resume = pos > 0)
            }
            "radio" -> {
                val st = state.radio.value?.firstOrNull { it.id == item.stationId } ?: return false
                if (AppState.isTv(ctx)) uk.berrie.tv.ui.tv.RadioActivity.start(ctx, st.id)
                else uk.berrie.tv.player.RadioPlayer.play(ctx, st, background = true)
            }
            else -> return false
        }
        return true
    }
}

/**
 * "Play on…": the other devices of this account; [item] goes to the one picked (at [positionS]).
 * [onSent] runs after a successful send (the phone stops playing then).
 */
@Composable
fun CastDialog(state: AppState, item: CastItem, positionS: () -> Double, onDismiss: () -> Unit, onSent: () -> Unit = {}) {
    var devices by remember { mutableStateOf<List<CastDevice>?>(null) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { devices = state.castDevices() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T("Play on…")) },
        text = {
            val list = devices
            when {
                list == null -> Text(T("Looking for your devices…"))
                list.isEmpty() -> Text(T("No other device of yours is open right now. Open Berrie TV on the TV, a computer or another phone."))
                else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(list, key = { it.deviceId }) { d ->
                        ListItem(
                            headlineContent = { Text(d.name.ifBlank { CastLogic.kindLabel(d.kind) }) },
                            supportingContent = { Text(listOf(CastLogic.kindLabel(d.kind), d.playing).filter { it.isNotBlank() }.joinToString(" · ")) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = (if (d == list.first()) Modifier.focusRequester(focus) else Modifier).fillMaxWidth().clickable {
                                scope.launch {
                                    val msg = state.castTo(d, item, positionS())
                                    state.say(msg)
                                    onDismiss()
                                    if (msg.startsWith(T("Playing on "))) onSent()
                                }
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
    LaunchedEffect(devices) { if (!devices.isNullOrEmpty()) runCatching { focus.requestFocus() } }
}

/** Android TV: "Starts in 2 min — Watch / Close" while the app is open. */
@Composable
fun ReminderDueDialog(state: AppState) {
    val r by state.reminderDue.collectAsState()
    val due = r ?: return
    val ctx = LocalContext.current
    val focus = remember { FocusRequester() }
    var now by remember { mutableStateOf(Fmt.now()) }
    LaunchedEffect(due.programmeId) { while (true) { now = Fmt.now(); delay(10_000) } }
    AlertDialog(
        onDismissRequest = { state.closeReminder() },
        title = { Text(due.title) },
        text = { Text(ReminderLogic.startsText(serverOf(due), now) + (if (due.channel.isNotBlank()) " · ${due.channel}" else "")) },
        confirmButton = {
            val g = state.groupByKey(due.channelKey)
            if (g != null) Button(modifier = Modifier.focusRequester(focus), onClick = {
                state.closeReminder(); PlayerActivity.live(ctx, g.key)
            }) { Text(T("Watch")) }
        },
        dismissButton = { TextButton(onClick = { state.closeReminder() }) { Text(T("Close")) } },
    )
    LaunchedEffect(due.programmeId) { runCatching { focus.requestFocus() } }
}

private fun serverOf(r: Reminder) = ServerReminder(r.programmeId, 0, r.channel, r.title, r.start)

/** The clock of the TV screens: "HH:MM", updated on the minute. */
@Composable
fun rememberClock(): String {
    var text by remember { mutableStateOf(Clock.text()) }
    LaunchedEffect(Unit) {
        while (true) { delay(Clock.msToNextMinute() + 50); text = Clock.text() }
    }
    return text
}

/** Details of a film or show (TMDB); null while loading or when unknown (the page shows what it has). */
@Composable
fun rememberDetails(state: AppState, film: Film? = null, showId: String? = null): Details? {
    var d by remember(film?.id, showId) { mutableStateOf<Details?>(null) }
    LaunchedEffect(film?.id, showId) {
        d = when {
            showId != null -> state.guard(quiet = true) { it.details(show = showId) }
            film != null && uk.berrie.tv.data.DetailsLogic.canAsk(film) ->
                state.guard(quiet = true) { if (film.vod != null) it.details(vod = film.vod) else it.details(film = film.id) }
            else -> null
        }
    }
    return d
}

/** The subtitles of [film] (empty while loading, or without the feature). */
@Composable
fun rememberSubtitles(state: AppState, film: Film?): SubtitleList {
    var l by remember(film?.id) { mutableStateOf(SubtitleList()) }
    LaunchedEffect(film?.id) {
        val f = film ?: return@LaunchedEffect
        if (!uk.berrie.tv.data.DetailsLogic.canAsk(f)) return@LaunchedEffect
        l = state.guard(quiet = true) { if (f.vod != null) it.subtitles(vod = f.vod) else it.subtitles(film = f.id) } ?: SubtitleList()
    }
    return l
}

/** Subtitles language for the next film: Off / NL / EN / TR (remembered per account on this device). */
@Composable
fun SubtitleLanguageDialog(state: AppState, subs: SubtitleList, onDismiss: () -> Unit) {
    var current by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { current = state.subtitleLang() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T("Subtitles")) },
        text = {
            Column {
                val langs = listOf(Subtitles.OFF) + Subtitles.perLanguage(subs.items).map { it.lang.lowercase() }
                langs.forEach { l ->
                    val label = if (l == Subtitles.OFF) T("Off") else Subtitles.label(l)
                    TextButton(onClick = { state.setSubtitleLang(l); onDismiss() }, modifier = Modifier.fillMaxWidth().padding(vertical = 0.dp)) {
                        Text((if ((current ?: Subtitles.OFF) == l) "● " else "   ") + label, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}

/** Plays a download from the device (More → Downloads): a film/episode or a recording, also offline. */
object DownloadPlay {
    fun play(ctx: Context, state: AppState, d: uk.berrie.tv.download.Downloads.Info) {
        val saved = d.meta.film()
        if (d.meta.where == "adult") {
            // a video of the Adult section: the device has it (the Pi fetched it first)
            val item = uk.berrie.tv.data.AdultItem(id = d.meta.recordingId, title = d.meta.title)
            PlayerActivity.adult(ctx, item)
            return
        }
        if (saved != null) {
            val f = state.films.value?.items?.firstOrNull { it.id == saved.id } ?: saved
            PlayerActivity.provider(ctx, f, uk.berrie.tv.data.Films.resumeAt(f) ?: 0.0, d.meta.showId)
        } else if (state.library.value?.any { it.id == d.meta.recordingId } == true) {
            PlayerActivity.recording(ctx, d.meta.recordingId, resume = true)
        } else state.say(T("“%s” is not in the recordings any more", d.meta.title))
    }
}

/** What station [stationId] played before (newest first), asked again whenever the song changes; empty without /history. */
@Composable
fun rememberSongHistory(state: AppState, stationId: Long?, now: String): List<uk.berrie.tv.data.RadioSong> {
    var items by remember(stationId) { mutableStateOf<List<uk.berrie.tv.data.RadioSong>>(emptyList()) }
    LaunchedEffect(stationId, now) {
        val id = stationId ?: return@LaunchedEffect
        items = state.guard(quiet = true) { it.radioHistory(id) }?.items ?: emptyList()
    }
    return items
}
