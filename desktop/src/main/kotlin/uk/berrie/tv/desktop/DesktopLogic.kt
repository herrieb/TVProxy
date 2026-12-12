package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import uk.berrie.tv.data.AdultPin
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmProgress
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Today

// The desktop side of Today, Series and the Adult section without a screen (tested in TodaySeriesTest);
// the shared rules are in data/TvLogic.kt (TodayLogic, Series, Continue, AdultPin).

object TodayEdit {
    /** [t] with programme [programId] marked as planned (or not recorded: [rec] null) at once, before the next /today. */
    fun mark(t: Today, programId: Long, rec: ItemRecording?): Today = t.copy(
        matches = t.matches.map { if (it.programId == programId) it.copy(recording = rec) else it },
        films = t.films.map { if (it.programId == programId) it.copy(recording = rec) else it },
        recordTips = t.recordTips.map { if (it.programId == programId) it.copy(recording = rec) else it },
        games = t.games?.let { uk.berrie.tv.data.SportLogic.markGames(it, programId, rec) },
    )
}

object Posters {
    /** A card's poster as a Film (for FilmPoster): the cover, and the resume bar of [positionS] of [durationS]. */
    fun film(id: String, title: String, poster: String, positionS: Double = 0.0, durationS: Double = 0.0) = Film(
        id = id, kind = "provider", title = title, poster = poster, durationS = durationS,
        progress = if (positionS > 30 && durationS > 0) FilmProgress(positionS, durationS) else null,
    )

    fun film(c: ContinueItem) = film("c-${c.kind}-${c.id}", c.title, c.poster, c.positionS, c.durationS)
}

object MpvHeaders {
    /** Api.mediaHeaders as mpv's http-header-fields ("Name: value"); a comma would split a field, so those are left out. */
    fun fields(headers: Map<String, String>): List<String> =
        headers.filter { (k, v) -> ',' !in k && ',' !in v }.map { (k, v) -> "$k: $v" }
}

/** The sections in the navigation rail, top to bottom (Settings last, at the bottom). */
object Nav {
    const val TODAY = "today"
    const val SEARCH = "search"
    const val LIVE = "live"
    const val GUIDE = "guide"
    const val RECORDINGS = "recordings"
    const val FILMS = "films"
    const val RADIO = "radio"
    const val ASK = "ask"
    const val PICKS = "picks"
    const val SPORT = "sport"
    const val ADULT = "adult"
    const val SETTINGS = "settings"

    /**
     * Adult only when the server says it is available (GET /adult). A kids profile ([kid]) has no Recordings,
     * Adult or Settings (as on webOS); the profile is switched with the Profile item at the bottom.
     */
    fun sections(adultAvailable: Boolean, kid: Boolean = false): List<String> =
        listOfNotNull(TODAY, SEARCH, LIVE, GUIDE, RECORDINGS.takeIf { !kid }, FILMS, RADIO, ASK, PICKS, SPORT,
            ADULT.takeIf { adultAvailable && !kid }, SETTINGS.takeIf { !kid })

    /** The section shown: [wanted] while it is there, else Today (the Adult section went away, a kids profile). */
    fun shown(wanted: String, adultAvailable: Boolean, kid: Boolean = false): String =
        if (wanted in sections(adultAvailable, kid)) wanted else TODAY
}

/** Berrie picks on the keyboard: → like, ← don't like, ↑ or ↓ don't know, Backspace takes the last vote back. */
object PicksKeys {
    fun vote(key: androidx.compose.ui.input.key.Key): uk.berrie.tv.data.PickVote? = when (key) {
        androidx.compose.ui.input.key.Key.DirectionRight -> uk.berrie.tv.data.PickVote.LIKE
        androidx.compose.ui.input.key.Key.DirectionLeft -> uk.berrie.tv.data.PickVote.DISLIKE
        androidx.compose.ui.input.key.Key.DirectionUp, androidx.compose.ui.input.key.Key.DirectionDown -> uk.berrie.tv.data.PickVote.UNKNOWN
        else -> null
    }

    fun undo(key: androidx.compose.ui.input.key.Key): Boolean = key == androidx.compose.ui.input.key.Key.Backspace
}

/** The PIN pad of the Adult section: buttons and the keyboard (digits, Backspace, Enter). */
object PinPad {
    const val BACK = "⌫"
    const val OK = "✓"

    /** The entry after pressing [key]: the new digits, and the PIN to send when it is complete (else null). */
    data class Step(val pin: String, val submit: String?)

    fun press(pin: String, key: String): Step = when (key) {
        BACK -> Step(pin.dropLast(1), null)
        OK -> if (AdultPin.valid(pin)) Step("", pin) else Step(pin, null)
        else -> {
            if (key.length != 1 || key[0] !in '0'..'9' || pin.length >= AdultPin.LENGTH) Step(pin, null)
            else {
                val p = pin + key
                if (p.length == AdultPin.LENGTH) Step("", p) else Step(p, null)
            }
        }
    }

    /** "●  ●  ○  ○" */
    fun dots(pin: String): String = (0 until AdultPin.LENGTH).joinToString("  ") { if (it < pin.length) "●" else "○" }

    /** The steps of Change PIN. */
    fun changeTitle(step: Int) = when (step) { 0 -> T("Current PIN"); 1 -> T("New PIN"); else -> T("New PIN again") }
}

/** The mini player: a small always-on-top window in the bottom-right corner of the screen. */
object MiniPlayer {
    const val WIDTH = 480
    const val HEIGHT = 270
    /** The control row under the picture (Compose cannot draw over mpv's window). */
    const val BAR = 44
    const val MARGIN = 24

    /** Top-left of the mini window inside the usable screen area ([sx], [sy], [sw], [sh]: without the task bar). */
    fun position(sx: Int, sy: Int, sw: Int, sh: Int, w: Int = WIDTH, h: Int = HEIGHT + BAR, margin: Int = MARGIN): Pair<Int, Int> =
        (sx + sw - w - margin).coerceAtLeast(sx) to (sy + sh - h - margin).coerceAtLeast(sy)
}

/** Remembered per account on this computer (the subtitle language). */
object AccountKey {
    fun of(server: String, accountId: Long?): String = server.trimEnd('/') + "|" + (accountId ?: 0)
}

/** What the player plays, as an item for "Play on…" (null: cannot be sent, e.g. the Adult section). */
object CastOf {
    /**
     * A partner channel plays (docs/PARTNER.md 6): pause live TV and Cast are not there for it; the short reason
     * ("Not for Turkey channels"), else null.
     */
    fun partnerWhy(p: Playing?): String? = if (p?.mode != "live") null
        else uk.berrie.tv.data.SourceLogic.unsupported(p.group?.variants?.firstOrNull { it.id == p.variantId } ?: p.group?.variants?.firstOrNull())

    fun playing(p: Playing?): uk.berrie.tv.data.CastItem? = when (p?.mode) {
        "live" -> p.variantId.takeIf { it > 0 && partnerWhy(p) == null }?.let { uk.berrie.tv.data.CastLogic.live(it) }
        "film" -> p.film?.let { uk.berrie.tv.data.CastLogic.film(it, p.showId) }
        "recording", "reclive" -> p.recordingId.takeIf { it > 0 }?.let { uk.berrie.tv.data.CastLogic.recording(it) }
        else -> null
    }

    /** Where the player is (seconds), for a film or a recording; 0 for live. */
    fun position(p: Playing?): Double = when (p?.mode) { "film", "recording" -> p.offset + p.pos; else -> 0.0 }
}

/** Radio pause & rewind as the radio screen shows it: [can] (through the Pi's buffer), [paused], seconds [behind] live,
 *  and the moment ← → are going to ([seekBehind]: seconds behind live, null when not seeking). Android RadioPlayer.Shift. */
data class RadioShiftView(val can: Boolean = false, val paused: Boolean = false, val behind: Double = 0.0, val seekBehind: Double? = null) {
    /** "⏸ Paused · −01:23 behind live", "⏪ −02:00 behind live" (seeking), "" (live). */
    val text: String get() = when {
        seekBehind != null -> (if (seekBehind < behind) "⏩ " else "⏪ ") + uk.berrie.tv.data.RadioShift.behindText(seekBehind)
        else -> uk.berrie.tv.data.RadioShift.stateText(paused, behind)
    }
}
