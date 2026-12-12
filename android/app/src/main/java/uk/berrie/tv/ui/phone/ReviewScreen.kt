package uk.berrie.tv.ui.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.ReviewLogic
import uk.berrie.tv.data.ReviewOffer
import uk.berrie.tv.data.T
import uk.berrie.tv.data.WeeklyPick
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.ReviewPartBody
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.openUrl
import uk.berrie.tv.ui.common.reviewBrush
import uk.berrie.tv.ui.common.reviewTitle

// Today on the phone: Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md).

/** "Berrie's pick of the week": the backdrop, title, year, rating, the reason; Play, Trailer, Not for me. */
@Composable
internal fun WeeklyPickCard(state: AppState, p: WeeklyPick) {
    val f = p.film ?: return
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(20.dp)
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(shape).glass(shape)) {
        val img = f.backdrop.ifBlank { f.poster }
        if (img.isNotBlank()) AsyncImage(img, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0x33000000), Color(0xE6000000)))))
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("🍓 " + T("Berrie's pick of the week"), style = MaterialTheme.typography.labelLarge, color = Color(0xFFFFD54F))
            Spacer(Modifier.height(72.dp))
            Text(f.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val meta = ReviewLogic.meta(f)
            if (meta.isNotBlank()) Text(meta, color = Color(0xDDFFFFFF), style = MaterialTheme.typography.labelMedium)
            val why = ReviewLogic.reason(p, I18n.lang)
            if (why.isNotBlank()) Text(why, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                ReviewLogic.film(f)?.let { film -> Button(onClick = { PlayerActivity.provider(ctx, film, 0.0) }) { Text("▶ " + T("Play")) } }
                ReviewLogic.trailerUrl(f)?.let { url -> OutlinedButton(onClick = { openUrl(ctx, url) }) { Text(T("Trailer"), color = Color.White) } }
                OutlinedButton(onClick = { state.review.skip(p) }) { Text(T("Not for me"), color = Color.White) }
            }
        }
    }
}

/** "Your 2026 on Berrie": opens the review. */
@Composable
internal fun ReviewCard(offer: ReviewOffer, open: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(shape).background(reviewBrush()).clickable(onClick = open).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("🎉", fontSize = 32.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(ReviewLogic.cardTitle(offer.year), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(T("What you watched this year, in numbers"), style = MaterialTheme.typography.bodySmall)
        }
        Text("›", fontSize = 28.sp)
    }
}

/** The year in review: the sections the server sent, in order (a missing one is left out). */
@Composable
internal fun ReviewScreen(state: AppState, year: Int, back: () -> Unit) {
    val r by state.review.review.collectAsState()
    val err by state.review.error.collectAsState()
    LaunchedEffect(year) { state.review.open(year) }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize()) {
        AppBar(ReviewLogic.cardTitle(year), navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } })
        val rv = r?.takeIf { it.year == year }
        if (rv == null) { Text(err ?: T("Loading…"), color = Tone.muted, modifier = Modifier.padding(16.dp)); return@Column }
        val parts = ReviewLogic.parts(rv)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(20.dp)).background(reviewBrush()).padding(20.dp)) {
                    Text("🎉 $year", fontSize = 40.sp, fontWeight = FontWeight.Black)
                    Text(T("Your year on Berrie TV"), style = MaterialTheme.typography.titleMedium)
                }
            }
            if (parts.isEmpty()) item(key = "empty") { Text(T("Not much to show yet."), color = Tone.muted, modifier = Modifier.padding(8.dp)) }
            items(parts, key = { it.name }) { p ->
                val shape = RoundedCornerShape(18.dp)
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).glass(shape).padding(16.dp)) {
                    Text(reviewTitle(p), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
                    ReviewPartBody(rv, p, big = false)
                }
            }
        }
    }
}
