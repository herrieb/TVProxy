package uk.berrie.tv.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.ReviewLogic
import uk.berrie.tv.data.ReviewOffer
import uk.berrie.tv.data.ReviewPart
import uk.berrie.tv.data.ReviewTitle
import uk.berrie.tv.data.T
import uk.berrie.tv.data.WeeklyPick
import uk.berrie.tv.data.YearReview

// Today on the desktop: Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md).

/** "Berrie's pick of the week": the backdrop, title, year, rating, the reason; Play, Trailer, Not for me. */
@Composable
internal fun WeeklyPickCard(state: DesktopState, p: WeeklyPick) {
    val f = p.film ?: return
    Box(Modifier.fillMaxWidth().widthIn(max = 1100.dp).padding(vertical = 12.dp).height(280.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF101828))) {
        val img = f.backdrop.ifBlank { f.poster }
        if (img.isNotBlank()) AsyncImage(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xF0000000), Color(0x99000000), Color(0x00000000)))))
        Column(Modifier.fillMaxHeight().fillMaxWidth(.65f).padding(24.dp)) {
            Text("🍓 " + T("Berrie's pick of the week"), color = Color(0xFFFFD54F), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(f.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = ReviewLogic.meta(f)
            if (meta.isNotBlank()) Text(meta, color = Color(0xDDFFFFFF))
            val why = ReviewLogic.reason(p, I18n.lang)
            if (why.isNotBlank()) Text(why, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ReviewLogic.film(f)?.let { film -> Button(onClick = { state.playFilm(film) }) { Text("▶ " + T("Play")) } }
                ReviewLogic.trailerUrl(f)?.let { url -> OutlinedButton(onClick = { openUrl(url) }) { Text(T("Trailer"), color = Color.White) } }
                OutlinedButton(onClick = { state.review.skip(p) }) { Text(T("Not for me"), color = Color.White) }
            }
        }
    }
}

@Composable
private fun reviewBrush(): Brush = Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = .55f), MaterialTheme.colorScheme.tertiary.copy(alpha = .45f)))

/** "Your 2026 on Berrie": opens the review. */
@Composable
internal fun ReviewCard(offer: ReviewOffer, open: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 8.dp).clip(shape).tappable(shape, open).background(reviewBrush()).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("🎉", fontSize = 34.sp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(ReviewLogic.cardTitle(offer.year), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(T("What you watched this year, in numbers"), style = MaterialTheme.typography.bodySmall)
        }
        Text("›", fontSize = 28.sp)
    }
}

private fun title(p: ReviewPart): String = when (p) {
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

/** The year in review: the sections the server sent, in order (a missing one is left out). */
@Composable
internal fun ReviewScreen(state: DesktopState, year: Int, back: () -> Unit) {
    val r by state.review.review.collectAsState()
    val err by state.review.error.collectAsState()
    LaunchedEffect(year) { state.review.open(year) }
    Column(Modifier.fillMaxSize()) {
        TopBar(ReviewLogic.cardTitle(year)) { TextButton(onClick = back) { Text(T("◀ Back")) } }
        val rv = r?.takeIf { it.year == year }
        if (rv == null) { Text(err ?: T("Loading…"), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp)); return@Column }
        val parts = ReviewLogic.parts(rv)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "head") {
                Column(Modifier.widthIn(max = 1000.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(reviewBrush()).padding(24.dp)) {
                    Text("🎉 $year", fontSize = 42.sp, fontWeight = FontWeight.Black)
                    Text(T("Your year on Berrie TV"), style = MaterialTheme.typography.titleMedium)
                }
            }
            if (parts.isEmpty()) item(key = "empty") { Text(T("Not much to show yet."), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(parts, key = { it.name }) { p ->
                val shape = RoundedCornerShape(18.dp)
                Column(Modifier.widthIn(max = 1000.dp).fillMaxWidth().glass(shape).padding(20.dp)) {
                    Text(title(p), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
                    PartBody(rv, p)
                }
            }
        }
    }
}

@Composable
private fun Big(value: String, label: String) {
    Column(Modifier.padding(end = 28.dp, bottom = 6.dp)) {
        Text(value, fontSize = 38.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun Bars(byMonth: List<Double>) {
    val bars = ReviewLogic.monthBars(byMonth)
    val letters = ReviewLogic.monthLetters()
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        bars.forEachIndexed { i, f ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.height(110.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().fillMaxHeight(f.coerceAtLeast(.02f)).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.primary))))
                }
                Text(letters[i], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Line(i: Int, title: String, extra: String, image: String = "", logo: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(26.dp))
        if (image.isNotBlank()) {
            AsyncImage(image, null, contentScale = if (logo) ContentScale.Fit else ContentScale.Crop,
                modifier = (if (logo) Modifier.size(32.dp) else Modifier.size(36.dp, 54.dp)).clip(RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(10.dp))
        }
        Text(title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (extra.isNotBlank()) Text(extra, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun h(x: Double) = T("%s hours", ReviewLogic.hours(x))
private fun named(t: ReviewTitle) = t.title + if (t.year.isNotBlank()) " (${t.year})" else ""

@Composable
private fun PartBody(r: YearReview, p: ReviewPart) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (p) {
        ReviewPart.HEADLINE -> {
            Row(verticalAlignment = Alignment.Bottom) { Big(ReviewLogic.hours(r.hoursTotal), T("hours of watching")) }
            if (r.byMonth.any { it > 0 }) Bars(r.byMonth)
            r.busiestDay?.let { Text(T("Your busiest day: %s", ReviewLogic.busiest(it))) }
        }
        ReviewPart.FILMS -> r.films?.let { f ->
            Row(verticalAlignment = Alignment.Bottom) { Big("${f.count}", T("films")); Big(ReviewLogic.hours(f.hours), T("hours")) }
            f.top.take(5).forEachIndexed { i, t -> Line(i, named(t), if (t.hours > 0) h(t.hours) else "", t.poster) }
        }
        ReviewPart.SERIES -> r.series?.let { s ->
            Row(verticalAlignment = Alignment.Bottom) { Big("${s.episodes}", T("episodes")); Big(ReviewLogic.hours(s.hours), T("hours")) }
            s.top.take(5).forEachIndexed { i, t -> Line(i, named(t), listOfNotNull(t.episodes.takeIf { it > 0 }?.let { T("%s episodes", "$it") },
                t.hours.takeIf { it > 0 }?.let { h(it) }).joinToString(" · "), t.poster) }
        }
        ReviewPart.TV -> r.tv?.let { tv ->
            Row(verticalAlignment = Alignment.Bottom) { Big(ReviewLogic.hours(tv.hours), T("hours of live TV")) }
            tv.topChannels.take(5).forEachIndexed { i, c -> Line(i, c.name, h(c.hours), c.logo, logo = true) }
            if (tv.since.isNotBlank() || tv.shared) Text(listOfNotNull(tv.since.takeIf { it.isNotBlank() }?.let { T("since %s", it) },
                if (tv.shared) T("whole household") else null).joinToString(", "), style = MaterialTheme.typography.labelSmall, color = muted)
        }
        ReviewPart.RECORDINGS -> r.recordings?.let { rc ->
            Row(verticalAlignment = Alignment.Bottom) { Big("${rc.watched}", T("watched")); Big(ReviewLogic.hours(rc.hours), T("hours")); Big("${rc.recorded}", T("recorded")) }
            rc.top.take(5).forEachIndexed { i, t -> Line(i, t.title, if (t.count > 0) "× ${t.count}" else "") }
        }
        ReviewPart.SPORT -> r.sport?.let { s ->
            Row(verticalAlignment = Alignment.Bottom) {
                Big("${s.matchesWatched}", T("matches watched")); Big("${s.matchesRecorded}", T("recorded"))
                if (s.hours > 0) Big(ReviewLogic.hours(s.hours), T("hours"))
            }
            if (s.topTeams.isNotEmpty()) Text(T("Your teams: %s", s.topTeams.joinToString(", ")))
        }
        ReviewPart.RADIO -> r.radio?.let { rd ->
            Row(verticalAlignment = Alignment.Bottom) { Big("${rd.recordings}", T("radio recordings")) }
            rd.topStations.take(5).forEachIndexed { i, st -> Line(i, st.name, "× ${st.recordings}", st.logo, logo = true) }
        }
        ReviewPart.BERRIE -> r.berrie?.let { b ->
            Row(verticalAlignment = Alignment.Bottom) {
                Big("${b.votes}", T("votes")); Big("${b.liked}", T("liked"))
                if (b.superliked > 0) Big("${b.superliked}", T("super liked"))
            }
            b.topGenre?.takeIf { it.isNotBlank() }?.let { Text(T("Your genre: %s", it)) }
        }
        ReviewPart.FACTS -> r.facts.forEach { f -> Text("• $f", modifier = Modifier.padding(vertical = 2.dp)) }
    }
}
