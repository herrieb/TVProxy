package uk.berrie.tv.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.suspendCancellableCoroutine
import uk.berrie.tv.R
import uk.berrie.tv.data.Backdrop
import uk.berrie.tv.data.OtherLine
import uk.berrie.tv.data.Place
import uk.berrie.tv.data.SplitLayout
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.ui.common.Crest
import kotlin.coroutines.resume

// The split screen's video area (player/SecondScreen.kt): the backdrop, the two pictures in their places, the thin
// border round the one with the sound, and taps that select a picture. The first picture's view always sits in the
// first place and the second's in the second; swapping moves the players between the views (SecondScreen.bind).

private fun Modifier.place(p: Place, w: Dp, h: Dp) = offset(w * p.x, h * p.y).size(w * p.w, h * p.h)

/** A tap seen before the picture's own view gets it (the player's controls keep working). */
private fun Modifier.onTapThrough(onTap: () -> Unit) = pointerInput(onTap) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (waitForUpOrCancellation(PointerEventPass.Initial) != null) onTap()
    }
}

/**
 * [first]: the first picture's view (the player's own PlayerView) in [Modifier]. [mainMatch]/[otherMatch]: the matches of
 * the screen with the sound and of the other (backdrop data); [snapshot]: a small copy of the picture with the sound.
 */
@Composable
fun SplitArea(
    second: SecondScreen,
    portraitPhone: Boolean,
    show: Boolean,
    mainMatch: SportMatch?,
    otherMatch: SportMatch?,
    others: List<OtherLine>,
    snapshot: ImageBitmap?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    first: @Composable (Modifier) -> Unit,
) {
    val s = second.state
    val layout = SplitLogic.shown(s, portraitPhone)
    val (a, b) = SplitLogic.places(layout, s.corner)
    BoxWithConstraints(modifier.background(Color.Black)) {
        val w = maxWidth; val h = maxHeight
        if (SplitLogic.hasFreeSpace(layout, w > h)) {
            val data = SplitLogic.backdropData(mainMatch, otherMatch, blurSupported = true, hasPicture = snapshot != null, hasInfo = true)
            BackdropView(SplitLogic.backdrop(s.backdrop, data), layout, show, mainMatch, otherMatch, others, snapshot, Modifier.fillMaxSize())
        }
        first(Modifier.place(a, w, h).zIndex(0f).onTapThrough { onSelect(s.first) })
        AndroidView(
            factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.split_player, null) as PlayerView).also { v -> second.view = v } },
            onRelease = { v -> if (second.view === v) second.view = null; v.player = null },
            modifier = Modifier.place(b, w, h).zIndex(1f).onTapThrough { onSelect(s.second) },
        )
        // the thin border: which picture has the sound
        val main = SplitLogic.placeOf(s, layout, s.main)
        Box(Modifier.place(main, w, h).zIndex(2f).border(2.dp, Color(0xFF7FD3FF)))
    }
}

/** What fills the free space (data/Split.kt Backdrop; the choice already fell back when it has no data). */
@Composable
fun BackdropView(b: Backdrop, layout: SplitLayout, show: Boolean, mainMatch: SportMatch?, otherMatch: SportMatch?,
                 others: List<OtherLine>, snapshot: ImageBitmap?, modifier: Modifier) {
    val theme = Brush.linearGradient(listOf(Color(0xFF0D1220), Color(0xFF1B2A4A), Color(0xFF3A1F45)))
    Box(modifier) {
        when (b) {
            Backdrop.BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
            Backdrop.THEME, Backdrop.SCOREBOARD, Backdrop.INFO -> Box(Modifier.fillMaxSize().background(theme))
            Backdrop.BLUR -> {
                Box(Modifier.fillMaxSize().background(Color.Black))
                // a tiny copy stretched out is blurred on every Android; Android 12+ blurs it more
                snapshot?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(24.dp).alpha(.55f)) }
            }
            Backdrop.CLUBS -> {
                val (home, away) = SplitLogic.clubColours(mainMatch)
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(Brush.horizontalGradient(listOf(Color(home), Color(home).copy(alpha = .35f)))))
                    Box(Modifier.weight(1f).fillMaxHeight().background(Brush.horizontalGradient(listOf(Color(away).copy(alpha = .35f), Color(away)))))
                }
                Box(Modifier.fillMaxSize().background(Color(0x99000000)))
                mainMatch?.let { m ->
                    Box(Modifier.align(Alignment.TopStart).padding(16.dp).alpha(.6f)) { Crest(m.home, 56.dp) }
                    Box(Modifier.align(Alignment.TopEnd).padding(16.dp).alpha(.6f)) { Crest(m.away, 56.dp) }
                }
            }
        }
        val lines = when (b) {
            Backdrop.SCOREBOARD -> SplitLogic.scoreboard(mainMatch, otherMatch, show)
            Backdrop.INFO -> SplitLogic.ticker(mainMatch, otherMatch, others, show)
            else -> emptyList()
        }
        if (lines.isNotEmpty()) {
            val where = if (layout == SplitLayout.BIG) Modifier.align(Alignment.BottomEnd).fillMaxWidth(.3f) else Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            Column(where.padding(12.dp).background(Color(0xCC0D1220), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 8.dp)) {
                lines.forEach { Text(it, color = Color.White, fontSize = if (b == Backdrop.SCOREBOARD) 16.sp else 13.sp,
                    fontWeight = if (b == Backdrop.SCOREBOARD) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** A tiny copy (64×36) of what [view] shows now, for the blurred backdrop (null: none yet). */
suspend fun snapshot(view: PlayerView?): Bitmap? {
    val v = view?.videoSurfaceView ?: return null
    if (v.width == 0 || v.height == 0) return null
    return when (v) {
        is TextureView -> runCatching { v.getBitmap(64, 36) }.getOrNull()
        is SurfaceView -> {
            if (!v.holder.surface.isValid) return null
            val bmp = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
            suspendCancellableCoroutine { cont ->
                runCatching {
                    PixelCopy.request(v, bmp, { r -> if (cont.isActive) cont.resume(if (r == PixelCopy.SUCCESS) bmp else null) }, Handler(Looper.getMainLooper()))
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
        else -> null
    }
}
