package uk.berrie.tv.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.berrie.tv.data.ThemeSpec
import uk.berrie.tv.data.Themes
import java.util.concurrent.ConcurrentHashMap

/**
 * The theme pictures in the app's resources (themes/<id>.jpg 1920×1080, <id>-card.jpg, <id>-logo.png: copies of
 * webos/app/img/themes). Each is decoded once and kept while the app runs (the background: only the theme shown).
 */
object ThemeImages {
    private val cache = ConcurrentHashMap<String, ImageBitmap>()
    private var background: Pair<String, ImageBitmap>? = null

    private fun read(path: String): ImageBitmap? = runCatching {
        val bytes = ThemeImages::class.java.getResourceAsStream("/$path")?.use { it.readBytes() } ?: return null
        org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()

    /** The small things (cards, crests): kept all. */
    fun small(path: String): ImageBitmap? = cache[path] ?: read(path)?.also { cache[path] = it }

    fun cachedPicture(id: String): ImageBitmap? = background?.takeIf { it.first == id }?.second

    /** Theme [id]'s background (one in memory at a time). */
    fun picture(id: String): ImageBitmap? = cachedPicture(id) ?: read("themes/$id.jpg")?.also { background = id to it }

    fun card(id: String) = small("themes/$id-card.jpg")

    /** The crest of a club theme (psv | galatasaray), null for the others. */
    fun crest(id: String?): ImageBitmap? = Themes.crest(id)?.let { small("themes/$it-logo.png") }
}

/**
 * The background of a picture theme: the picture cropped to fill the window, with the theme's deep colour over
 * it like on the TV (themes.css #app::after): darker on the left, where the menu and the text are.
 */
@Composable
fun ThemePicture(spec: ThemeSpec, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val picture by produceState(ThemeImages.cachedPicture(spec.id), spec.id) {
        value = withContext(Dispatchers.IO) { ThemeImages.picture(spec.id) }
    }
    BoxWithConstraints(modifier.clipToBounds().background(Color(spec.bg))) {
        picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.Center) }
        val deep = Color(spec.deep)
        Box(Modifier.fillMaxSize().drawWithCache {
            val shade = Brush.horizontalGradient(
                0f to deep.copy(alpha = .78f), .38f to deep.copy(alpha = .55f), .75f to deep.copy(alpha = .22f), 1f to deep.copy(alpha = .30f),
            )
            onDrawBehind { drawRect(shade) }
        })
        content()
    }
}

/** The club's crest of a PSV or Galatasaray theme; nothing (false) for the other themes. */
@Composable
fun ThemeCrest(theme: String, size: Dp, modifier: Modifier = Modifier): Boolean {
    val img = ThemeImages.crest(theme) ?: return false
    Image(img, null, modifier.size(size), contentScale = ContentScale.Fit)
    return true
}

/** One card of the theme picker (Settings → Theme): the preview, the name, a tick on the chosen one. */
@Composable
fun ThemeCardView(t: ThemeSpec, chosen: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.width(176.dp).tappable(shape, onClick)
            .border(if (chosen) 3.dp else 1.dp, if (chosen) Color(t.primary) else Color.White.copy(alpha = .14f), shape)
            .background(Color.Black.copy(alpha = .25f)),
    ) {
        Box {
            ThemeImages.card(t.id)?.let { Image(it, t.name, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)), contentScale = ContentScale.Crop) }
            if (chosen) Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).background(Color(t.primary), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text("✓", color = Color(t.onPrimary), fontWeight = FontWeight.Bold) }
        }
        Text(t.name, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), maxLines = 1)
    }
}
