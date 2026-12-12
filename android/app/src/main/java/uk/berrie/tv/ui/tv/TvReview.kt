package uk.berrie.tv.ui.tv

import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.ReviewLogic
import uk.berrie.tv.data.ReviewOffer
import uk.berrie.tv.data.T
import uk.berrie.tv.data.WeeklyPick
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.ReviewPartBody
import uk.berrie.tv.ui.common.openUrl
import uk.berrie.tv.ui.common.reviewBrush
import uk.berrie.tv.ui.common.reviewTitle

// Android TV Today: Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md).

/** "Berrie's pick of the week": the backdrop, title, year, rating, the reason; Play, Trailer, Not for me. */
@Composable
internal fun TvWeeklyPick(state: AppState, p: WeeklyPick) {
    val f = p.film ?: return
    val ctx = LocalContext.current
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp).height(300.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF101828))) {
        val img = f.backdrop.ifBlank { f.poster }
        if (img.isNotBlank()) AsyncImage(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xF0000000), Color(0x99000000), Color(0x00000000)))))
        Column(Modifier.fillMaxWidth(.62f).padding(24.dp)) {
            Text("🍓 " + T("Berrie's pick of the week"), color = Color(0xFFFFD54F), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(f.title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = ReviewLogic.meta(f)
            if (meta.isNotBlank()) Text(meta, color = Color(0xDDFFFFFF), fontSize = 15.sp)
            val why = ReviewLogic.reason(p, I18n.lang)
            if (why.isNotBlank()) Text(why, color = Color.White, fontSize = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ReviewLogic.film(f)?.let { film -> TvButton(TvStyle.Primary, onClick = { PlayerActivity.provider(ctx, film, 0.0) }) { Text(T("▶ Play")) } }
                ReviewLogic.trailerUrl(f)?.let { url -> TvButton(TvStyle.Secondary, onClick = { openUrl(ctx, url) }) { Text(T("Trailer")) } }
                TvButton(TvStyle.Secondary, onClick = { state.review.skip(p) }) { Text(T("Not for me")) }
            }
        }
    }
}

/** "Your 2026 on Berrie": opens the review. */
@Composable
internal fun TvReviewCard(offer: ReviewOffer, open: () -> Unit) {
    TvCard(onClick = open, modifier = Modifier.width(560.dp).padding(vertical = 8.dp), focusedScale = 1.02f) {
        Row(Modifier.fillMaxWidth().background(reviewBrush()).padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🎉", fontSize = 36.sp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(ReviewLogic.cardTitle(offer.year), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(T("What you watched this year, in numbers"), color = Palette.text, fontSize = 14.sp)
            }
        }
    }
}

/** The year in review: a list of sections (each a card, so the remote scrolls through them). */
@Composable
internal fun TvReview(state: AppState, year: Int, back: () -> Unit) {
    val r by state.review.review.collectAsState()
    val err by state.review.error.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(year) { state.review.open(year); delay(50); runCatching { focus.requestFocus() } }
    val rv = r?.takeIf { it.year == year }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "head") {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(reviewBrush()).padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("🎉 $year", fontSize = 44.sp, fontWeight = FontWeight.Black)
                    Text(T("Your year on Berrie TV"), fontSize = 20.sp)
                }
                Box(Modifier.focusRequester(focus)) { TvButton(TvStyle.Secondary, onClick = back) { Text(T("◀ Back")) } }
            }
        }
        if (rv == null) { item(key = "wait") { Text(err ?: T("Loading…"), color = Palette.muted) }; return@LazyColumn }
        val parts = ReviewLogic.parts(rv)
        if (parts.isEmpty()) item(key = "empty") { Text(T("Not much to show yet."), color = Palette.muted) }
        items(parts, key = { it.name }) { p ->
            TvCard(onClick = {}, modifier = Modifier.fillMaxWidth(), focusedScale = 1.01f) {
                Column(Modifier.padding(20.dp)) {
                    Text(reviewTitle(p), color = Palette.cyan, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
                    ReviewPartBody(rv, p, big = true)
                }
            }
        }
    }
}
