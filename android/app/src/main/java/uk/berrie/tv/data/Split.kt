package uk.berrie.tv.data

import kotlinx.serialization.Serializable

// Split screen: two live channels at once (needs two provider streams, docs/API_SPLIT.md). The layout, the backdrop
// in the free space and the sound are the person's choice (remembered per profile: Family.PERSONAL "split_prefs";
// desktop Personal.split). Shared by Android (phone, TV) and the desktop app; UI-free and unit-tested.

/** How the two pictures sit. */
enum class SplitLayout(val key: String) {
    /** Side by side, 50/50. */
    SIDE("side"),
    /** Picture-in-picture: the second small in a corner ([SplitCorner]). */
    PIP("pip"),
    /** Big + small, 70/30. */
    BIG("big"),
    /** One above the other (a phone in portrait always). */
    STACK("stack");

    val label: String get() = when (this) {
        SIDE -> T("Side by side"); PIP -> T("Picture in picture"); BIG -> T("Big + small"); STACK -> T("One above the other")
    }

    /** One picture is small (selecting it swaps the two). */
    val hasSmall: Boolean get() = this == PIP || this == BIG

    companion object { fun of(k: String?): SplitLayout = entries.firstOrNull { it.key == k } ?: SIDE }
}

enum class SplitCorner(val key: String) {
    TOP_LEFT("tl"), TOP_RIGHT("tr"), BOTTOM_LEFT("bl"), BOTTOM_RIGHT("br");

    val label: String get() = when (this) {
        TOP_LEFT -> T("Top left"); TOP_RIGHT -> T("Top right"); BOTTOM_LEFT -> T("Bottom left"); BOTTOM_RIGHT -> T("Bottom right")
    }

    companion object { fun of(k: String?): SplitCorner = entries.firstOrNull { it.key == k } ?: BOTTOM_RIGHT }
}

/** What fills the space the two pictures leave free. */
enum class Backdrop(val key: String) {
    BLACK("black"), THEME("theme"), BLUR("blur"), CLUBS("clubs"), SCOREBOARD("scoreboard"), INFO("info");

    val label: String get() = when (this) {
        BLACK -> T("Black"); THEME -> T("Theme colours"); BLUR -> T("Blurred picture"); CLUBS -> T("Club colours")
        SCOREBOARD -> T("Scoreboard"); INFO -> T("Live info")
    }

    companion object { fun of(k: String?): Backdrop = entries.firstOrNull { it.key == k } ?: THEME }
}

/** Who has the sound: the first screen, the second, or both (the main one full, the other lower). */
enum class SplitSound(val key: String) {
    FIRST("1"), SECOND("2"), BOTH("both");

    val label: String get() = when (this) { FIRST -> T("Screen 1"); SECOND -> T("Screen 2"); BOTH -> T("Both") }

    companion object { fun of(k: String?): SplitSound = entries.firstOrNull { it.key == k } ?: FIRST }
}

/** The person's split screen settings (one JSON value per profile). */
@Serializable
data class SplitPrefs(
    val layout: String = SplitLayout.SIDE.key,
    val corner: String = SplitCorner.BOTTOM_RIGHT.key,
    val backdrop: String = Backdrop.THEME.key,
    val sound: String = SplitSound.FIRST.key,
    /** With [SplitSound.BOTH]: the other screen's volume in percent (the main one is 100). */
    val other: Int = 40,
)

/**
 * The split screen on the device now. Stream 0 is the first channel (the one that played), stream 1 the second.
 * [swapped]: stream 1 sits in the first (big) place. [main]: the stream that has the sound (with [both]: at 100 %)
 * and the thin border.
 */
data class SplitState(
    val layout: SplitLayout = SplitLayout.SIDE,
    val corner: SplitCorner = SplitCorner.BOTTOM_RIGHT,
    val backdrop: Backdrop = Backdrop.THEME,
    val main: Int = 0,
    val both: Boolean = false,
    val other: Int = 40,
    val swapped: Boolean = false,
) {
    /** The stream in the first (big / left / top) place and the one in the second (small / right / bottom). */
    val first: Int get() = if (swapped) 1 else 0
    val second: Int get() = 1 - first
}

/** A rectangle as fractions (0..1) of the video area. */
data class Place(val x: Float, val y: Float, val w: Float, val h: Float)

/** Which data a backdrop has to work with (else it falls back to the theme's colours). */
data class BackdropData(
    val blurSupported: Boolean,
    val hasPicture: Boolean,
    val hasClubs: Boolean,
    val hasScores: Boolean,
    val hasInfo: Boolean,
)

object SplitLogic {
    /** The second player must show its first picture within this long, else the device cannot play two videos. */
    const val START_TIMEOUT_MS = 10_000L
    const val MIN_OTHER = 10
    const val MAX_OTHER = 90

    /** The state of a new split screen from the person's settings. */
    fun fromPrefs(p: SplitPrefs): SplitState {
        val s = SplitSound.of(p.sound)
        return SplitState(SplitLayout.of(p.layout), SplitCorner.of(p.corner), Backdrop.of(p.backdrop),
            main = if (s == SplitSound.SECOND) 1 else 0, both = s == SplitSound.BOTH, other = p.other.coerceIn(MIN_OTHER, MAX_OTHER))
    }

    /** The settings to remember of [s] (the layout, the corner, the backdrop, the sound). */
    fun toPrefs(s: SplitState): SplitPrefs = SplitPrefs(s.layout.key, s.corner.key, s.backdrop.key, sound(s).key, s.other)

    /** The settings sheet changed [p]: the split screen on now follows it (the places stay; Both keeps the main one). */
    fun applyPrefs(s: SplitState, p: SplitPrefs): SplitState {
        val f = fromPrefs(p)
        return f.copy(swapped = s.swapped, main = if (f.both) s.main else f.main)
    }

    fun sound(s: SplitState): SplitSound = when { s.both -> SplitSound.BOTH; s.main == 1 -> SplitSound.SECOND; else -> SplitSound.FIRST }

    /** The prefs as stored (JSON), and back; a broken value gives the defaults. */
    fun encode(p: SplitPrefs): String = json.encodeToString(SplitPrefs.serializer(), p)
    fun decode(s: String?): SplitPrefs = s?.let { runCatching { json.decodeFromString(SplitPrefs.serializer(), it) }.getOrNull() } ?: SplitPrefs()

    /** Where the two places are, as fractions of the video area: the first (big / left / top) and the second. */
    fun places(layout: SplitLayout, corner: SplitCorner): Pair<Place, Place> = when (layout) {
        SplitLayout.SIDE -> Place(0f, 0f, .5f, 1f) to Place(.5f, 0f, .5f, 1f)
        SplitLayout.STACK -> Place(0f, 0f, 1f, .5f) to Place(0f, .5f, 1f, .5f)
        SplitLayout.BIG -> Place(0f, 0f, .7f, 1f) to Place(.7f, 0f, .3f, .4f)
        SplitLayout.PIP -> {
            val w = .3f; val h = .3f; val m = .03f
            Place(0f, 0f, 1f, 1f) to when (corner) {
                SplitCorner.TOP_LEFT -> Place(m, m, w, h)
                SplitCorner.TOP_RIGHT -> Place(1 - m - w, m, w, h)
                SplitCorner.BOTTOM_LEFT -> Place(m, 1 - m - h, w, h)
                SplitCorner.BOTTOM_RIGHT -> Place(1 - m - w, 1 - m - h, w, h)
            }
        }
    }

    /**
     * [p] narrowed to a centred 16:9 picture in an area of [areaW] × [areaH] (the desktop: mpv paints its whole window
     * black, so the video window is made the picture's size and the backdrop shows around it).
     */
    fun fit(p: Place, areaW: Float, areaH: Float, aspect: Float = 16f / 9f): Place {
        if (areaW <= 0 || areaH <= 0) return p
        val w = p.w * areaW; val h = p.h * areaH
        val (fw, fh) = if (w / h > aspect) h * aspect to h else w to w / aspect
        return Place(p.x + (w - fw) / 2 / areaW, p.y + (h - fh) / 2 / areaH, fw / areaW, fh / areaH)
    }

    /** The place of stream [stream] (0 or 1) in [s] shown as [layout]. */
    fun placeOf(s: SplitState, layout: SplitLayout, stream: Int): Place {
        val (a, b) = places(layout, s.corner)
        return if (stream == s.first) a else b
    }

    /** The layout that shows: a phone in portrait always has one above the other. */
    fun shown(s: SplitState, portraitPhone: Boolean): SplitLayout = if (portraitPhone) SplitLayout.STACK else s.layout

    /**
     * The layout key / button: side by side → picture-in-picture in the four corners (bottom right, bottom left,
     * top left, top right) → big + small → one above the other → side by side.
     */
    fun cycle(s: SplitState): SplitState = when (s.layout) {
        SplitLayout.SIDE -> s.copy(layout = SplitLayout.PIP, corner = SplitCorner.BOTTOM_RIGHT)
        SplitLayout.PIP -> when (s.corner) {
            SplitCorner.BOTTOM_RIGHT -> s.copy(corner = SplitCorner.BOTTOM_LEFT)
            SplitCorner.BOTTOM_LEFT -> s.copy(corner = SplitCorner.TOP_LEFT)
            SplitCorner.TOP_LEFT -> s.copy(corner = SplitCorner.TOP_RIGHT)
            SplitCorner.TOP_RIGHT -> s.copy(layout = SplitLayout.BIG)
        }
        SplitLayout.BIG -> s.copy(layout = SplitLayout.STACK)
        SplitLayout.STACK -> s.copy(layout = SplitLayout.SIDE)
    }

    /**
     * A screen is selected (tap, OK, the key): it gets the sound (and the border). Selecting the small one of
     * picture-in-picture or big + small swaps the two, so the chosen one is big.
     */
    fun select(s: SplitState, stream: Int, portraitPhone: Boolean = false): SplitState {
        var out = s.copy(main = stream)
        if (shown(s, portraitPhone).hasSmall && stream == s.second) out = out.copy(swapped = !s.swapped)
        return out
    }

    /** The sound key: to the other screen (Both stays Both, the main one changes). */
    fun switchSound(s: SplitState): SplitState = s.copy(main = 1 - s.main)

    /** The sound choice of the settings sheet. */
    fun setSound(s: SplitState, c: SplitSound): SplitState = when (c) {
        SplitSound.FIRST -> s.copy(main = 0, both = false)
        SplitSound.SECOND -> s.copy(main = 1, both = false)
        SplitSound.BOTH -> s.copy(both = true)
    }

    /** The volume of stream 0 and 1 (0.0 … 1.0): the main one full, the other muted or at [SplitState.other] %. */
    fun volumes(s: SplitState): Pair<Float, Float> {
        val low = if (s.both) s.other.coerceIn(MIN_OTHER, MAX_OTHER) / 100f else 0f
        return if (s.main == 0) 1f to low else low to 1f
    }

    /** Back closes the second screen: the stream that stays (the one with the sound). */
    fun keep(s: SplitState): Int = s.main

    /** The layout leaves space the pictures do not fill (side by side, big + small, stacked on a wide screen). */
    fun hasFreeSpace(layout: SplitLayout, wide: Boolean): Boolean = when (layout) {
        SplitLayout.PIP -> false
        SplitLayout.STACK -> wide
        else -> true
    }

    /** The backdrop that shows: the chosen one, or the theme's colours when it has nothing to show. */
    fun backdrop(b: Backdrop, d: BackdropData): Backdrop = when (b) {
        Backdrop.BLACK, Backdrop.THEME -> b
        Backdrop.BLUR -> if (d.blurSupported && d.hasPicture) b else Backdrop.THEME
        Backdrop.CLUBS -> if (d.hasClubs) b else Backdrop.THEME
        Backdrop.SCOREBOARD -> if (d.hasScores) b else Backdrop.THEME
        Backdrop.INFO -> if (d.hasInfo) b else Backdrop.THEME
    }

    /** The data a backdrop needs, from the two matches (null: a channel without a match). */
    fun backdropData(a: SportMatch?, b: SportMatch?, blurSupported: Boolean, hasPicture: Boolean, hasInfo: Boolean): BackdropData {
        val ms = listOfNotNull(a, b)
        return BackdropData(
            blurSupported = blurSupported,
            hasPicture = hasPicture,
            hasClubs = ms.any { SportLogic.argb(it.home.color) != null || SportLogic.argb(it.away.color) != null || it.home.logo.isNotBlank() },
            hasScores = ms.isNotEmpty(),
            hasInfo = hasInfo && ms.isNotEmpty(),
        )
    }

    /** The two club colours of a match (home, away) as 0xAARRGGBB; a missing one is a neutral blue/orange. */
    fun clubColours(m: SportMatch?): Pair<Long, Long> =
        (m?.home?.color?.let(SportLogic::argb) ?: 0xFF1E3A5FL) to (m?.away?.color?.let(SportLogic::argb) ?: 0xFF5F3A1EL)

    /** A line of the scoreboard: "PSV ? – ? AJA · ● 67'" (the hidden-score and spoiler rules of each match). */
    fun scoreLine(m: SportMatch, show: Boolean): String =
        (m.home.short.ifBlank { m.home.name }) + " " + SportLogic.scoreText(m, show) + " " + (m.away.short.ifBlank { m.away.name }) +
            " · " + SportLogic.clock(m).text + (SportLogic.spoilerMark(m)?.let { " · $it" } ?: "")

    /** The scoreboard bar: both matches (the one with the sound first). */
    fun scoreboard(a: SportMatch?, b: SportMatch?, show: Boolean): List<String> = listOfNotNull(a, b).distinctBy { it.id }.map { scoreLine(it, show) }

    /**
     * The "Live info" strip: the goals of the matches (none while hidden or a spoiler), else the other live
     * matches with their score as shown; at most [max] items.
     */
    fun ticker(a: SportMatch?, b: SportMatch?, others: List<OtherLine>, show: Boolean, max: Int = 6): List<String> {
        val goals = listOfNotNull(a, b).filter { !SportLogic.hidden(it, show) }.flatMap { m ->
            m.goals.map { g -> "⚽ " + g.minute + " " + g.player + " (" + (if (g.team == "away") m.away.short.ifBlank { m.away.name } else m.home.short.ifBlank { m.home.name }) + ")" }
        }
        val rest = others.map { (it.match.home.short.ifBlank { it.match.home.name }) + " " + it.score + " " + (it.match.away.short.ifBlank { it.match.away.name }) + " " + it.clock }
        return (goals.takeLast(3) + rest).take(max)
    }
}

// ---- GET /streams/status (docs/API_SPLIT.md 2, 4) ------------------------------------------------------------------

/** One open provider stream. */
@Serializable
data class StreamUse(
    val kind: String = "",
    @kotlinx.serialization.SerialName("channel_id") val channelId: Long? = null,
    val channel: String = "",
    val title: String? = null,
    val who: String? = null,
    val mine: Boolean = false,
    val viewers: Int = 0,
    val since: Double = 0.0,
    /** "local" or "partner" (docs/API_SPLIT.md 7). */
    val source: String = SourceLogic.LOCAL,
)

@Serializable
data class StreamsStatus(
    val total: Int = 1,
    @kotlinx.serialization.SerialName("in_use") val inUse: Int = 0,
    val free: Int = 0,
    val uses: List<StreamUse> = emptyList(),
    /** Per server (the own one, plus the partner's): check the source of the channel to open, not the sums above. */
    val sources: List<StreamSource> = emptyList(),
)

/** The answer of the check before a second screen opens. */
sealed class SplitCheck {
    /** Open it (a slot is free, or the channel is open already and is shared). */
    data object Ok : SplitCheck()
    /** The provider gives one stream ("Split screen needs a second stream from the provider"). */
    data class OneStream(val message: String) : SplitCheck()
    /** Every slot is taken: the message names them. */
    data class Busy(val message: String) : SplitCheck()
    /** This device could not play two videos before: the info panel instead. */
    data class Device(val message: String) : SplitCheck()
}

object StreamsLogic {
    /** "ESPN 1 FHD (recording 'PSV – Ajax')", "NPO 1 (watching, Twan)". */
    fun use(u: StreamUse): String {
        val what = when (u.kind) {
            "recording" -> T("recording") + (u.title?.takeIf { it.isNotBlank() }?.let { " '$it'" } ?: "")
            "film" -> T("a film")
            "timeshift" -> T("paused TV")
            "audio" -> T("sound only")
            "cast" -> T("Cast")
            else -> T("watching")
        }
        return u.channel + " (" + what + (u.who?.takeIf { it.isNotBlank() }?.let { ", $it" } ?: "") + ")"
    }

    /** "Both streams are in use: ESPN 1 FHD (recording 'PSV – Ajax'), NPO 1 (watching)." */
    fun busyMessage(st: StreamsStatus): String {
        val head = when {
            st.total <= 1 -> T("The stream is in use: ")
            st.total == 2 -> T("Both streams are in use: ")
            else -> T("All %s streams are in use: ", st.total)
        }
        return head + st.uses.joinToString(", ") { use(it) } + "."
    }

    /**
     * Before the second screen opens on one of [channelIds] (its qualities) of [source]; [deviceCannot]: it failed
     * here before. Per source (docs/API_SPLIT.md 4, 7): a Dutch channel next to a Turkish one needs a free stream on
     * each server, two channels of one server need two there.
     */
    fun check(st: StreamsStatus, channelIds: Collection<Long>, deviceCannot: Boolean, source: String? = SourceLogic.LOCAL): SplitCheck {
        val p = SourceLogic.availability(st, channelIds, source, deviceCannot)
        return when (p.avail) {
            Avail.DEVICE -> SplitCheck.Device(p.reason)
            Avail.FREE, Avail.SHARED, Avail.UNKNOWN, Avail.PLAYING -> SplitCheck.Ok
            Avail.ONE_STREAM -> SplitCheck.OneStream(p.reason)
            Avail.BUSY, Avail.UNREACHABLE -> SplitCheck.Busy(p.reason)
        }
    }

    /** A live stream of [source] failed: it was refused for want of a slot there (none free, the channel not open). */
    fun refused(st: StreamsStatus, channelIds: Collection<Long>, source: String? = SourceLogic.LOCAL): Boolean {
        val s = SourceLogic.sourceOf(st, source) ?: return true
        return (s.free == 0 || !s.reachable) && s.uses.none { it.channelId != null && it.channelId in channelIds }
    }

    /** The message after [refused]: "Both streams are in use: …" (one server) or "Turkey stream in use: …". */
    fun refusedMessage(st: StreamsStatus, source: String? = SourceLogic.LOCAL): String {
        if (!SourceLogic.twoServers(st)) return busyMessage(st)
        val s = SourceLogic.sourceOf(st, source) ?: return T("%s: no stream information", SourceLogic.name(source, ""))
        return if (!s.reachable) T("%s is not reachable", SourceLogic.name(s.source, s.name)) else SourceLogic.busyLine(s) + "."
    }
}

/**
 * The second player's start watch: it must show a picture within [SplitLogic.START_TIMEOUT_MS] after it was opened,
 * else (or on an error) the device cannot play two videos: close it, say so, remember it, the info panel instead.
 */
class SecondStart(private val openedAt: Long) {
    var started = false
        private set
    var failed: String? = null
        private set

    fun picture() { started = true }
    fun error(why: String) { if (!started) failed = why }

    /** null: wait on; else why it gave up. */
    fun verdict(nowMs: Long): String? = when {
        started -> null
        failed != null -> failed
        nowMs - openedAt >= SplitLogic.START_TIMEOUT_MS -> "no picture after ${SplitLogic.START_TIMEOUT_MS / 1000} s"
        else -> null
    }

    /** A decoder error is the device (two videos); a network or server error is not. */
    companion object {
        fun deviceError(message: String): Boolean =
            Regex("decod|codec|MediaCodec|insufficient|NO_MEMORY|hardware|surface|renderer", RegexOption.IGNORE_CASE).containsMatchIn(message)

        /**
         * It did not come in time: the device may still be able to play two videos (the stream was slow, the server
         * was busy, the phone was doing something else). This is not remembered as a device that cannot.
         */
        fun timedOut(message: String): Boolean = message.startsWith("no picture")
    }
}

// ---- a recording as a screen of the split screen ---------------------------------------------------------------------
// A recording comes from disk (the Pi's, or srv01's for a partner one): it takes no provider stream, so it can always be
// the second screen (or the first, when the split screen starts from a recording). It keeps its own position: the
// seek keys act on the selected screen (the one with the sound), its progress is saved like normal playback, and at
// its end it shows "Ended" with Replay / Close.

/** One recording the picker offers: a finished one of the library, or one still being recorded ([live]). */
data class RecPick(
    val id: Long,
    val title: String,
    val start: Double,
    val end: Double,
    val channel: String = "",
    val source: String = SourceLogic.LOCAL,
    /** Still being recorded: played from its start out of the growing file. */
    val live: Boolean = false,
    /** A match of today (the picker puts these first). */
    val match: Boolean = false,
    val recording: Recording? = null,
)

/** The picker's two parts. */
enum class PickTab { LIVE, RECORDINGS }

/** A recording screen's position, for the progress and the "Ended" card. */
data class RecScreen(
    val id: Long,
    val positionS: Double = 0.0,
    val durationS: Double = 0.0,
    val ended: Boolean = false,
    /** When the progress was saved last (ms; 0: never). */
    val savedAtMs: Long = 0,
)

object SplitRec {
    /** The progress of a recording screen is saved this often while it plays (and when it closes or ends). */
    const val SAVE_EVERY_MS = 30_000L

    private val VERSUS = Regex("""\s(-|–|—|vs\.?|v)\s""", RegexOption.IGNORE_CASE)

    /** A match: its title is one of today's matches ([matchTitles]) or reads "A – B". */
    fun looksLikeMatch(title: String, matchTitles: Collection<String> = emptyList()): Boolean =
        matchTitles.any { it.isNotBlank() && title.contains(it, ignoreCase = true) } || VERSUS.containsMatchIn(title)

    private fun day(t: Double, zone: java.time.ZoneId): java.time.LocalDate =
        java.time.Instant.ofEpochMilli((t * 1000).toLong()).atZone(zone).toLocalDate()

    /**
     * The recordings to offer: today's matches first, then the ones still being recorded, then the most recent first.
     * [excludeId]: the recording playing in the other screen.
     */
    fun picks(
        library: List<Recording>, upcoming: List<Upcoming>, now: Double, matchTitles: Collection<String> = emptyList(),
        excludeId: Long? = null, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): List<RecPick> {
        val today = day(now, zone)
        val running = upcoming.filter { it.state == "recording" && it.id != null && it.radioId == null }.map { u ->
            RecPick(u.id!!, u.title, u.start ?: now, u.end ?: now, u.channel, u.source, live = true,
                match = looksLikeMatch(u.title, matchTitles))
        }
        val done = library.filter { it.sources.isNotEmpty() }.map { r ->
            RecPick(r.id, r.title, r.start, r.end, r.channel, r.source, live = false,
                match = day(r.start, zone) == today && looksLikeMatch(r.title, matchTitles), recording = r)
        }
        val all = (running + done.filter { d -> running.none { it.id == d.id } }).filter { it.id != excludeId }
        return all.sortedWith(compareBy<RecPick>({ if (it.match && (it.live || day(it.start, zone) == today)) 0 else if (it.live) 1 else 2 }, { -it.start }))
    }

    /** A recording in the picker: always playable (no stream needed). */
    fun playable(r: RecPick): Playable =
        Playable(Avail.FREE, T("From the recording: no stream needed"), SourceLogic.recordingBadge(r.source))

    /**
     * A live channel that cannot open while there are recordings to offer: the reason line ends with "Choose a
     * recording instead" and selecting it goes to the recordings.
     */
    fun hint(p: Playable, hasRecordings: Boolean): Playable =
        if (!p.ok && hasRecordings && p.avail in setOf(Avail.BUSY, Avail.ONE_STREAM, Avail.UNREACHABLE))
            p.copy(reason = p.reason + " · " + T("Choose a recording instead"), toRecordings = true)
        else p

    /** The tab the picker opens on: live channels, unless none of them can open and there are recordings. */
    fun firstTab(live: List<Playable>, hasRecordings: Boolean): PickTab =
        if (hasRecordings && live.isNotEmpty() && live.none { it.ok }) PickTab.RECORDINGS else PickTab.LIVE

    /** The seek keys: the selected screen (with the sound) when it is a recording ([isRec] of stream 0 / 1), else null. */
    fun seekTarget(s: SplitState, isRec: (Int) -> Boolean): Int? = s.main.takeIf { isRec(it) }

    /** Where a seek of [deltaS] lands in a recording of [durationS] (0 = unknown length). */
    fun seekTo(positionS: Double, deltaS: Double, durationS: Double): Double {
        val t = (positionS + deltaS).coerceAtLeast(0.0)
        return if (durationS > 0) t.coerceAtMost((durationS - 1).coerceAtLeast(0.0)) else t
    }

    /** Watched: at the end, or past 95 % (as the normal player). */
    fun watched(r: RecScreen): Boolean = r.ended || (r.durationS > 0 && r.positionS >= r.durationS * 0.95)

    /** The position moved ([nowMs]): the new state, and whether the progress is due to be saved now. */
    fun tick(r: RecScreen, positionS: Double, durationS: Double, nowMs: Long): Pair<RecScreen, Boolean> {
        val n = r.copy(positionS = positionS, durationS = if (durationS > 0) durationS else r.durationS)
        val due = positionS >= 5 && nowMs - r.savedAtMs >= SAVE_EVERY_MS
        return (if (due) n.copy(savedAtMs = nowMs) else n) to due
    }

    /** The recording reached its end: "Ended" (Replay / Close) and its progress saved as watched. */
    fun end(r: RecScreen): RecScreen = r.copy(ended = true, positionS = if (r.durationS > 0) r.durationS else r.positionS)

    /** Replay: from the start, not ended. */
    fun replay(r: RecScreen): RecScreen = r.copy(ended = false, positionS = 0.0)

    /** The progress to send (null: nothing worth saving yet). */
    fun progress(r: RecScreen): ProgressBody? {
        val w = watched(r)
        if (r.positionS < 5 && !w) return null
        return ProgressBody(r.positionS, 0, r.durationS, w)
    }
}
