package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import android.content.Context
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.AskAction
import uk.berrie.tv.data.Assistant
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.Films
import uk.berrie.tv.data.Programme
import uk.berrie.tv.player.PlayerActivity

/** Ask Berrie's buttons (phone and TV): only a press records, reminds or plays (webOS askButton / askPlay). */
object AskActions {
    fun label(a: AskAction): String? = Assistant.label(a) { Fmt.dayTime(it) }

    /** Does what [a] offers; a series opens through [openSeries] (its id). Messages go to [AppState.say]. */
    suspend fun press(ctx: Context, state: AppState, a: AskAction, openSeries: (String) -> Unit) {
        when (a.kind) {
            "record" -> {
                val id = a.programId ?: return
                state.say(Actions.record(state, Programme(id, 0, a.start ?: 0.0, a.end ?: 0.0, a.title)))
            }
            "remind" -> {
                val id = a.programId ?: return
                state.say(state.remindProgramme(id, a.title, a.channel, a.start ?: 0.0))
            }
            "play" -> play(ctx, state, a, openSeries)
        }
    }

    private suspend fun play(ctx: Context, state: AppState, a: AskAction, openSeries: (String) -> Unit) {
        Assistant.seriesId(a)?.let { openSeries(it); return }
        val item = Assistant.playItem(a) ?: run { state.say(T("“%s” cannot be played here", a.title)); return }
        when (item.kind) {
            "provider" -> {
                // a provider film: known or not, it plays (with the title Berrie gave)
                val vod = item.vod ?: return
                if (state.films.value == null) state.refreshFilms()
                val f = state.films.value?.items?.firstOrNull { it.vod == vod }
                    ?: Film(id = "p$vod", kind = "provider", vod = vod, title = a.title.ifBlank { T("Film") })
                PlayerActivity.provider(ctx, f, Films.resumeAt(f) ?: 0.0)
                return
            }
            "film" -> if (state.films.value == null) state.refreshFilms()
            "recording" -> if (state.library.value?.any { it.id == item.recordingId } != true) state.refreshLibrary()
            "radio" -> if (state.radio.value == null) state.refreshRadio()
        }
        val pos = if (item.kind == "film") state.films.value?.items?.firstOrNull { it.id == item.filmId }?.let { Films.resumeAt(it) } ?: 0.0 else 0.0
        val ok = runCatching { CastPlay.start(ctx, state, item, pos) }.getOrDefault(false)
        if (!ok) state.say(when (item.kind) {
            "live" -> T("This channel is not in your channel list")
            "film" -> T("This film is not reachable from here")
            "recording" -> T("This recording is not in the library")
            "radio" -> T("This station is not in the list")
            else -> T("“%s” cannot be played here", a.title)
        })
    }
}
