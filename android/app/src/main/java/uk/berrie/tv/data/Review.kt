package uk.berrie.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md). Shared with the desktop.

@Serializable
data class PickFilm(
    @SerialName("tmdb_id") val tmdbId: Long = 0,
    val title: String = "",
    val year: String = "",
    val overview: String = "",
    val poster: String = "",
    val backdrop: String = "",
    val rating: Double = 0.0,
    val runtime: Int = 0,
    val genres: List<String> = emptyList(),
    val trailer: String? = null,
    @SerialName("vod_id") val vodId: Long? = null,
)

/** GET /weekly-pick (and Today's "weekly_pick"): [film] null when there is nothing yet ([pending]: ask again later). */
@Serializable
data class WeeklyPick(
    val week: String = "",
    val film: PickFilm? = null,
    val reason: String = "",
    val reasons: Map<String, String> = emptyMap(),
    val kind: String = "",
    val pending: Boolean = false,
)

/** Today's "review": the card "Your 2026 on Berrie" (1 Dec to 31 Jan). */
@Serializable
data class ReviewOffer(val year: Int = 0, val available: Boolean = false)

@Serializable
data class BusiestDay(val date: String = "", val hours: Double = 0.0)

@Serializable
data class ReviewChannel(val id: Long = 0, val name: String = "", val logo: String = "", val hours: Double = 0.0)

@Serializable
data class ReviewTv(val hours: Double = 0.0, val since: String = "", val shared: Boolean = false,
                    @SerialName("top_channels") val topChannels: List<ReviewChannel> = emptyList())

@Serializable
data class ReviewTitle(val title: String = "", val year: String = "", val poster: String = "", val hours: Double = 0.0,
                       val episodes: Int = 0, val count: Int = 0)

@Serializable
data class ReviewFilms(val count: Int = 0, val hours: Double = 0.0, val top: List<ReviewTitle> = emptyList())

@Serializable
data class ReviewSeries(val episodes: Int = 0, val hours: Double = 0.0, val top: List<ReviewTitle> = emptyList())

@Serializable
data class ReviewRecordings(val watched: Int = 0, val hours: Double = 0.0, val recorded: Int = 0, val top: List<ReviewTitle> = emptyList())

@Serializable
data class ReviewStation(val id: Long = 0, val name: String = "", val logo: String = "", val recordings: Int = 0)

@Serializable
data class ReviewRadio(val recordings: Int = 0, @SerialName("top_stations") val topStations: List<ReviewStation> = emptyList())

@Serializable
data class ReviewSport(@SerialName("matches_recorded") val matchesRecorded: Int = 0, @SerialName("matches_watched") val matchesWatched: Int = 0,
                       val hours: Double = 0.0, @SerialName("top_teams") val topTeams: List<String> = emptyList())

@Serializable
data class ReviewBerrie(val votes: Int = 0, val liked: Int = 0, val superliked: Int = 0, val disliked: Int = 0, val ratings: Int = 0,
                        @SerialName("top_genre") val topGenre: String? = null)

/** GET /review: a section that has nothing is null (and is not shown). */
@Serializable
data class YearReview(
    val year: Int = 0,
    val lang: String = "",
    @SerialName("hours_total") val hoursTotal: Double = 0.0,
    @SerialName("by_month") val byMonth: List<Double> = emptyList(),
    @SerialName("busiest_day") val busiestDay: BusiestDay? = null,
    val tv: ReviewTv? = null,
    val films: ReviewFilms? = null,
    val series: ReviewSeries? = null,
    val recordings: ReviewRecordings? = null,
    val radio: ReviewRadio? = null,
    val sport: ReviewSport? = null,
    val berrie: ReviewBerrie? = null,
    val facts: List<String> = emptyList(),
)

/** The sections of the review screen, in the order they show. */
enum class ReviewPart { HEADLINE, FILMS, SERIES, TV, RECORDINGS, SPORT, RADIO, BERRIE, FACTS }

object ReviewLogic {
    /** The reason in the language of the app ([reasons]), else the one the server wrote ([reason]). */
    fun reason(p: WeeklyPick, lang: String): String = p.reasons[lang]?.takeIf { it.isNotBlank() } ?: p.reason

    /** "1988 · ★ 8.4 · 2 h 35 min · Drama, Romance" (the parts that are known). */
    fun meta(f: PickFilm): String = listOf(
        f.year,
        if (f.rating > 0) "★ " + String.format(java.util.Locale.ROOT, "%.1f", f.rating) else "",
        if (f.runtime > 0) (if (f.runtime >= 60) "${f.runtime / 60} h ${f.runtime % 60} min" else "${f.runtime} min") else "",
        f.genres.take(3).joinToString(", "),
    ).filter { it.isNotBlank() }.joinToString(" · ")

    fun trailerUrl(f: PickFilm): String? = f.trailer?.takeIf { it.isNotBlank() }?.let { "https://www.youtube.com/watch?v=$it" }

    /** The pick as a provider film (Play), null when this viewer's playlist does not have it. */
    fun film(f: PickFilm): Film? = f.vodId?.let { v ->
        Film(id = "p$v", kind = "provider", title = f.title, year = f.year, vod = v, poster = f.poster,
            overview = f.overview, rating = f.rating.takeIf { it > 0 })
    }

    /** The card on Today: the pick when it has a film. */
    fun shown(p: WeeklyPick?): WeeklyPick? = p?.takeIf { it.film != null }

    /** "Your 2026 on Berrie". */
    fun cardTitle(year: Int): String = T("Your %s on Berrie", "$year")

    /** The sections the server sent, in order (an empty review: none). */
    fun parts(r: YearReview): List<ReviewPart> = buildList {
        if (r.hoursTotal > 0 || r.byMonth.any { it > 0 } || r.busiestDay != null) add(ReviewPart.HEADLINE)
        if (r.films != null) add(ReviewPart.FILMS)
        if (r.series != null) add(ReviewPart.SERIES)
        if (r.tv != null) add(ReviewPart.TV)
        if (r.recordings != null) add(ReviewPart.RECORDINGS)
        if (r.sport != null) add(ReviewPart.SPORT)
        if (r.radio != null) add(ReviewPart.RADIO)
        if (r.berrie != null) add(ReviewPart.BERRIE)
        if (r.facts.isNotEmpty()) add(ReviewPart.FACTS)
    }

    /** True when there is nothing to show: "Not much to show yet." */
    fun empty(r: YearReview): Boolean = parts(r).isEmpty()

    /** The month bars: 12 heights from 0 to 1 (the busiest month is 1). */
    fun monthBars(byMonth: List<Double>): List<Float> {
        val m = (0 until 12).map { byMonth.getOrNull(it) ?: 0.0 }
        val max = m.maxOrNull() ?: 0.0
        return m.map { if (max <= 0) 0f else (it / max).toFloat() }
    }

    /** "312.5" / "41": hours with one decimal, without ".0". */
    fun hours(h: Double): String = if (h % 1.0 == 0.0) h.toLong().toString() else String.format(java.util.Locale.ROOT, "%.1f", h)

    /** The month letters under the bars (in the app's language). */
    fun monthLetters(): List<String> = (1..12).map { m ->
        java.time.Month.of(m).getDisplayName(java.time.format.TextStyle.NARROW_STANDALONE, I18n.locale())
    }

    /** The busiest day: "Sat 5 December · 7.5 hours". */
    fun busiest(d: BusiestDay): String {
        val date = runCatching { java.time.LocalDate.parse(d.date) }.getOrNull()
        val day = date?.let { java.time.format.DateTimeFormatter.ofPattern("EEE d MMMM", I18n.locale()).format(it) } ?: d.date
        return day + " · " + T("%s hours", hours(d.hours))
    }
}

/**
 * The pick of the week after "Not for me" (until Today has a newer week) and the year in review screen, kept while
 * the app runs. Shared by Android (phone, TV) and the desktop.
 */
class ReviewModel(
    private val scope: CoroutineScope,
    private val api: () -> Api?,
    private val lang: () -> String,
    private val toast: (String) -> Unit,
) {
    private val _skipped = MutableStateFlow<WeeklyPick?>(null)
    /** The answer of the last "Not for me" (it replaces Today's pick of the same week). */
    val skipped: StateFlow<WeeklyPick?> = _skipped.asStateFlow()
    private val _review = MutableStateFlow<YearReview?>(null)
    val review: StateFlow<YearReview?> = _review.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    @Volatile var busy = false
        private set

    /** The pick to show: Today's, or the one after "Not for me" in the same week (null: hide the card). */
    fun pick(today: WeeklyPick?): WeeklyPick? {
        val s = _skipped.value
        return ReviewLogic.shown(if (s != null && today != null && s.week == today.week) s else today)
    }

    /** "Not for me": a dislike for the film, and the next pick of the week (or no card). */
    fun skip(current: WeeklyPick) {
        if (busy) return
        busy = true
        scope.launch {
            val a = api()
            if (a == null) { busy = false; return@launch }
            runCatching { a.skipWeeklyPick(lang()) }.fold(
                { r -> _skipped.value = if (r.week.isBlank()) r.copy(week = current.week) else r },
                { e -> toast(e.message ?: e.toString()) },
            )
            busy = false
        }
    }

    /** Opens the review of [year] (asked again each time: it changes while the year runs). */
    fun open(year: Int) {
        _error.value = null
        if (_review.value?.year != year) _review.value = null
        scope.launch {
            val a = api() ?: return@launch
            runCatching { a.review(year, lang()) }.fold({ _review.value = it }, { e -> _error.value = e.message ?: e.toString() })
        }
    }

    /** Another profile or a sign-out. */
    fun clear() { _skipped.value = null; _review.value = null; _error.value = null }
}
