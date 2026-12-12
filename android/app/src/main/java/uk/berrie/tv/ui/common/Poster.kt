package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.Films

/** Behind a film without a poster (and while one loads): the theme's red to blue. */
val PosterGradient: Brush get() = Brush.linearGradient(listOf(Brand.red.copy(alpha = .55f), Brand.blue.copy(alpha = .55f)))

/**
 * A 2:3 film poster: the image from [url] (null: none reachable), else the
 * gradient with the title. Badges (converting %, waiting, watched) at the top,
 * the resume bar at the bottom. [extra] draws over it (the TV focus ring, …).
 */
@Composable
fun FilmPoster(
    f: Film, url: String?, modifier: Modifier = Modifier, corner: Dp = 12.dp, titleSize: TextUnit = 16.sp,
    badges: Boolean = true, extra: @Composable BoxScope.() -> Unit = {},
) {
    var loaded by remember(url) { mutableStateOf(false) }
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(corner)).background(PosterGradient)) {
        if (!loaded) Text(f.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = titleSize, lineHeight = titleSize * 1.25f,
            maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp))
        if (url != null) AsyncImage(url, contentDescription = f.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            onState = { loaded = it is AsyncImagePainter.State.Success })
        if (badges) {
            val label = Films.stateLabel(f)
            val (text, color) = when {
                label != null -> label to (if (f.state == "converting") Palette.amber else Palette.muted)
                Films.watched(f) -> T("✓ watched") to Palette.green
                else -> null to Color.Unspecified
            }
            if (text != null) Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                    .background(Color(0xD90D1220), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
            if (Films.resumeAt(f) != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = .5f))) {
                Box(Modifier.fillMaxWidth(Films.fraction(f)).height(4.dp).background(Brand.red))
            }
        }
        extra()
    }
}
