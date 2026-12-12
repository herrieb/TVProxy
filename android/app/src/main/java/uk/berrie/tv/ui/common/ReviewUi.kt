package uk.berrie.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import uk.berrie.tv.data.ReviewLogic
import uk.berrie.tv.data.ReviewPart
import uk.berrie.tv.data.ReviewTitle
import uk.berrie.tv.data.T
import uk.berrie.tv.data.YearReview

// The year in review (docs/API_DEC12_PICK_REVIEW.md 2), the parts the phone and the Android TV share. [big]: the TV.

/** The title of a section: "🎬 Films". */
fun reviewTitle(p: ReviewPart): String = when (p) {
    ReviewPart.HEADLINE -> "✨ " + T("Your year")
    ReviewPart.FILMS -> "🎬 " + T("Films")
    ReviewPart.SERIES -> "📺 " + T("Series")
    ReviewPart.TV -> "📡 " + T("Live TV")
    ReviewPart.RECORDINGS -> "⏺ " + T("Recordings")
    ReviewPart.SPORT -> "⚽ " + T("Sport")
    ReviewPart.RADIO -> "📻 " + T("Radio")
    ReviewPart.BERRIE -> "🍓 " + T("Berrie picks")
    ReviewPart.FACTS -> "💡 " + T("Did you know?")
}

/** The festive band behind the review's head: the theme's primary and tertiary colours. */
@Composable
fun reviewBrush(): Brush = Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = .55f), MaterialTheme.colorScheme.tertiary.copy(alpha = .45f)))

/** A big number with its label under it: "312.5" / "hours". */
@Composable
fun BigNumber(value: String, label: String, big: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.padding(end = if (big) 32.dp else 20.dp, bottom = 6.dp)) {
        Text(value, fontSize = if (big) 44.sp else 32.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** The hours per month: 12 bars, the busiest month full height. */
@Composable
fun MonthBars(byMonth: List<Double>, big: Boolean) {
    val bars = ReviewLogic.monthBars(byMonth)
    val letters = ReviewLogic.monthLetters()
    val h: Dp = if (big) 120.dp else 90.dp
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(if (big) 10.dp else 5.dp), verticalAlignment = Alignment.Bottom) {
        bars.forEachIndexed { i, f ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.height(h).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().fillMaxHeight(f.coerceAtLeast(.02f)).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.primary))))
                }
                Text(letters[i], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

/** The tops: a poster (or a number) and the title, with what it adds up to. */
@Composable
private fun TopLine(i: Int, t: ReviewTitle, extra: String, big: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
        if (t.poster.isNotBlank()) {
            AsyncImage(t.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.size(if (big) 40.dp else 32.dp, if (big) 60.dp else 48.dp).clip(RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(10.dp))
        }
        Text(t.title + if (t.year.isNotBlank()) " (${t.year})" else "", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
        if (extra.isNotBlank()) Text(extra, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Logo(url: String, big: Boolean) {
    if (url.isBlank()) return
    AsyncImage(url, null, contentScale = ContentScale.Fit, modifier = Modifier.size(if (big) 36.dp else 28.dp))
    Spacer(Modifier.width(10.dp))
}

private fun h(x: Double) = T("%s hours", ReviewLogic.hours(x))

/** The content of one section (the caller draws the card and the title). */
@Composable
fun ReviewPartBody(r: YearReview, p: ReviewPart, big: Boolean) {
    val row: @Composable (@Composable () -> Unit) -> Unit = { c -> Row(verticalAlignment = Alignment.Bottom) { c() } }
    when (p) {
        ReviewPart.HEADLINE -> {
            row { BigNumber(ReviewLogic.hours(r.hoursTotal), T("hours of watching"), big) }
            if (r.byMonth.any { it > 0 }) MonthBars(r.byMonth, big)
            r.busiestDay?.let { Text(T("Your busiest day: %s", ReviewLogic.busiest(it)), style = MaterialTheme.typography.bodyMedium) }
        }
        ReviewPart.FILMS -> r.films?.let { f ->
            row { BigNumber("${f.count}", T("films"), big); BigNumber(ReviewLogic.hours(f.hours), T("hours"), big) }
            f.top.take(5).forEachIndexed { i, t -> TopLine(i, t, if (t.hours > 0) h(t.hours) else "", big) }
        }
        ReviewPart.SERIES -> r.series?.let { s ->
            row { BigNumber("${s.episodes}", T("episodes"), big); BigNumber(ReviewLogic.hours(s.hours), T("hours"), big) }
            s.top.take(5).forEachIndexed { i, t -> TopLine(i, t, listOfNotNull(t.episodes.takeIf { it > 0 }?.let { T("%s episodes", "$it") },
                t.hours.takeIf { it > 0 }?.let { h(it) }).joinToString(" · "), big) }
        }
        ReviewPart.TV -> r.tv?.let { tv ->
            row { BigNumber(ReviewLogic.hours(tv.hours), T("hours of live TV"), big) }
            tv.topChannels.take(5).forEachIndexed { i, c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
                    Logo(c.logo, big)
                    Text(c.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(h(c.hours), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (tv.since.isNotBlank() || tv.shared) Text(listOfNotNull(tv.since.takeIf { it.isNotBlank() }?.let { T("since %s", it) },
                if (tv.shared) T("whole household") else null).joinToString(", "), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
        ReviewPart.RECORDINGS -> r.recordings?.let { rc ->
            row { BigNumber("${rc.watched}", T("watched"), big); BigNumber(ReviewLogic.hours(rc.hours), T("hours"), big); BigNumber("${rc.recorded}", T("recorded"), big) }
            rc.top.take(5).forEachIndexed { i, t -> TopLine(i, t, if (t.count > 0) "× ${t.count}" else "", big) }
        }
        ReviewPart.SPORT -> r.sport?.let { s ->
            row { BigNumber("${s.matchesWatched}", T("matches watched"), big); BigNumber("${s.matchesRecorded}", T("recorded"), big)
                if (s.hours > 0) BigNumber(ReviewLogic.hours(s.hours), T("hours"), big) }
            if (s.topTeams.isNotEmpty()) Text(T("Your teams: %s", s.topTeams.joinToString(", ")), style = MaterialTheme.typography.bodyMedium)
        }
        ReviewPart.RADIO -> r.radio?.let { rd ->
            row { BigNumber("${rd.recordings}", T("radio recordings"), big) }
            rd.topStations.take(5).forEachIndexed { i, st ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(24.dp))
                    Logo(st.logo, big)
                    Text(st.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("× ${st.recordings}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        ReviewPart.BERRIE -> r.berrie?.let { b ->
            row { BigNumber("${b.votes}", T("votes"), big); BigNumber("${b.liked}", T("liked"), big)
                if (b.superliked > 0) BigNumber("${b.superliked}", T("super liked"), big) }
            b.topGenre?.takeIf { it.isNotBlank() }?.let { Text(T("Your genre: %s", it), style = MaterialTheme.typography.bodyMedium) }
        }
        ReviewPart.FACTS -> r.facts.forEach { f -> Text("• $f", style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 2.dp)) }
    }
}
