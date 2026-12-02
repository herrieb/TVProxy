package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dehaze
import androidx.compose.material.icons.filled.FilterDrama
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Umbrella
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.Continue
import uk.berrie.tv.data.ContinuePlay
import uk.berrie.tv.data.CreateRecording
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.Highlight
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.WeatherKind
import uk.berrie.tv.player.PlayerActivity

// What the Today page, Series and Continue watching do on Android (phone and TV alike); the
// rules themselves are in data/TvLogic.kt (TodayLogic, Series, Continue).

/** The picture for a weather kind (Material icons; the webOS app draws its own). */
val WeatherKind.icon: ImageVector
    get() = when (this) {
        WeatherKind.SUN -> Icons.Filled.WbSunny
        WeatherKind.PARTLY -> Icons.Filled.FilterDrama
        WeatherKind.CLOUD -> Icons.Filled.Cloud
        WeatherKind.FOG -> Icons.Filled.Dehaze
        WeatherKind.RAIN -> Icons.Filled.Umbrella
        WeatherKind.SNOW -> Icons.Filled.AcUnit
        WeatherKind.THUNDER -> Icons.Filled.FlashOn
    }

val WeatherKind.tint: Color
    get() = when (this) {
        WeatherKind.SUN -> Color(0xFFFFC94D)
        WeatherKind.PARTLY -> Color(0xFFFFD98A)
        WeatherKind.CLOUD, WeatherKind.FOG -> Color(0xFFB8C4D6)
        WeatherKind.RAIN -> Color(0xFF7FD3FF)
        WeatherKind.SNOW -> Color.White
        WeatherKind.THUNDER -> Color(0xFFFFB300)
    }

/** Runs [onResume] each time the screen comes back (from the player): Continue watching changed. */
@Composable
fun OnResume(onResume: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current = rememberUpdatedState(onResume)
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) current.value() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

object TodayActions {
    /** A card's poster as a Film (for FilmPoster): the cover and the resume bar of [positionS] of [durationS]. */
    fun posterFilm(id: String, title: String, poster: String, positionS: Double = 0.0, durationS: Double = 0.0) = Film(
        id = id, kind = "provider", title = title, poster = poster, durationS = durationS,
        progress = if (positionS > 30 && durationS > 0) FilmProgress(positionS, durationS) else null,
    )

    fun posterFilm(c: ContinueItem) = posterFilm("c-${c.kind}-${c.id}", c.title, c.poster, c.positionS, c.durationS)

    /** Watch the best of the channels a programme is on that is in the viewer's list. */
    fun watch(ctx: Context, state: AppState, channelIds: List<Long>) {
        for (id in channelIds) {
            val g = state.groupOf(id) ?: continue
            PlayerActivity.live(ctx, g.key, id)
            return
        }
        state.say(T("This channel is not in your channel list"))
    }

    /** Record a programme of the Today page (POST /recordings {program_id}); the mark shows at once. */
    suspend fun record(state: AppState, programId: Long, title: String): String =
        state.attempt { it.record(CreateRecording(programId = programId, timeZone = Fmt.zone().id)) }.fold(
            onSuccess = { r ->
                state.markTodayRecording(programId, ItemRecording(r.recording.id, "planned"))
                state.refreshUpcoming()
                listOf(T("Scheduled: ") + title, T(r.note)).filter { it.isNotBlank() }.joinToString("\n")
            },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not schedule") },
        )

    suspend fun cancel(state: AppState, programId: Long, rec: ItemRecording, title: String): String {
        val id = rec.id ?: return T("Nothing to cancel")
        return state.attempt { it.cancel(id) }.fold(
            onSuccess = { state.markTodayRecording(programId, null); state.refreshUpcoming(); state.refreshStatus(); "“" + title + T("” will not be recorded") },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not cancel") },
        )
    }

    /** The best film of the day: a provider film, at its saved position. */
    fun playHighlight(ctx: Context, state: AppState, h: Highlight) {
        val f = TodayLogic.highlightFilm(h, state.films.value?.items ?: emptyList())
        if (f.vod == null) { state.say(T("“%s” cannot be played", h.title)); return }
        PlayerActivity.provider(ctx, f, uk.berrie.tv.data.Films.resumeAt(f) ?: 0.0)
    }

    /** A followed show with new episodes: plays the first new one (from the series list when it is there). */
    fun playNewEpisode(ctx: Context, state: AppState, n: uk.berrie.tv.data.NewEpisodes) {
        val (show, ep) = uk.berrie.tv.data.TodayFor.newEpisode(n, state.series.value?.items ?: emptyList())
        if (ep.vod == null) { state.say(T("“%s” cannot be played", n.title)); return }
        PlayerActivity.episode(ctx, show, ep)
    }

    /**
     * A suggestion ("Because you watched"): a series opens its page ([show]); a film its details ([details]) when
     * the films list has it, else it plays (a provider film, /vod/<vod>).
     */
    fun openSuggestion(ctx: Context, state: AppState, x: uk.berrie.tv.data.Suggestion,
                       details: (Film) -> Unit, show: (uk.berrie.tv.data.SeriesShow) -> Unit) {
        if (x.type == "series") {
            state.series.value?.items?.firstOrNull { it.id == x.id }?.let(show) ?: state.say(x.title + T(" is not in the series list (yet)"))
            return
        }
        val films = state.films.value?.items ?: emptyList()
        if (films.any { it.id == x.id }) { details(uk.berrie.tv.data.TodayFor.suggestionFilm(x, films)); return }
        val f = uk.berrie.tv.data.TodayFor.suggestionFilm(x, films)
        if (f.vod == null) state.say(T("“%s” cannot be played", x.title)) else PlayerActivity.provider(ctx, f, 0.0)
    }

    /** Continue watching: at the saved position (an episode with the next one after it). */
    fun playContinue(ctx: Context, state: AppState, c: ContinueItem) {
        when (val p = Continue.resolve(c, state.series.value?.items ?: emptyList(), state.films.value?.items ?: emptyList())) {
            is ContinuePlay.Episode -> PlayerActivity.episode(ctx, p.show, p.episode, p.positionS)
            is ContinuePlay.Provider -> PlayerActivity.provider(ctx, p.film, p.positionS, c.showId)
            is ContinuePlay.HomeFilm ->
                if (state.orderedSources(p.film).isEmpty()) state.say(T("“%s” is only reachable at home", c.title))
                else PlayerActivity.film(ctx, p.film.id, p.positionS)
            is ContinuePlay.Recording -> state.launch {
                if (state.library.value?.any { it.id == p.recordingId } != true) state.refreshLibrary()
                if (state.library.value?.any { it.id == p.recordingId } == true) PlayerActivity.recording(ctx, p.recordingId, resume = true)
                else state.say(T("“%s” is not in the recordings any more", c.title))
            }
            is ContinuePlay.Missing -> state.say(p.message)
        }
    }
}
