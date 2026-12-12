package uk.berrie.tv.ui.common

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.berrie.tv.R
import uk.berrie.tv.data.ThemeSpec
import uk.berrie.tv.data.Themes

/** The theme's pictures in res/drawable-nodpi (copies of webos/app/img/themes; Berrie has no picture). */
object ThemeRes {
    fun picture(id: String): Int = when (id) {
        "psv" -> R.drawable.theme_psv; "galatasaray" -> R.drawable.theme_galatasaray; "noir" -> R.drawable.theme_noir
        "aurora" -> R.drawable.theme_aurora; "ocean" -> R.drawable.theme_ocean; "sunset" -> R.drawable.theme_sunset
        "emerald" -> R.drawable.theme_emerald; "velvet" -> R.drawable.theme_velvet; "graphite" -> R.drawable.theme_graphite
        else -> 0
    }

    fun card(id: String): Int = when (id) {
        "psv" -> R.drawable.theme_psv_card; "galatasaray" -> R.drawable.theme_galatasaray_card; "noir" -> R.drawable.theme_noir_card
        "aurora" -> R.drawable.theme_aurora_card; "ocean" -> R.drawable.theme_ocean_card; "sunset" -> R.drawable.theme_sunset_card
        "emerald" -> R.drawable.theme_emerald_card; "velvet" -> R.drawable.theme_velvet_card; "graphite" -> R.drawable.theme_graphite_card
        else -> R.drawable.theme_berrie_card
    }

    fun crest(id: String?): Int = when (Themes.crest(id)) {
        "psv" -> R.drawable.crest_psv
        "galatasaray" -> R.drawable.crest_galatasaray
        else -> 0
    }

    // one picture in memory: decoded once per theme and size step, kept while the app runs
    private var key = ""
    private var bitmap: ImageBitmap? = null

    fun cached(id: String, sample: Int): ImageBitmap? = synchronized(this) { bitmap.takeIf { key == "$id/$sample" } }

    /** Decodes theme [id]'s picture [sample] times smaller (1 = 1920×1080); off the main thread. */
    fun load(ctx: Context, id: String, sample: Int): ImageBitmap? {
        cached(id, sample)?.let { return it }
        val res = picture(id).takeIf { it != 0 } ?: return null
        val bmp = runCatching {
            BitmapFactory.decodeResource(ctx.resources, res, BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false })
        }.getOrNull()?.asImageBitmap() ?: return null
        synchronized(this) { key = "$id/$sample"; bitmap = bmp }
        return bmp
    }
}

/**
 * The background of a picture theme: the picture, cropped to fill (portrait phones: its middle), with the
 * theme's deep colour over it like on the TV: darker on the left where the menu and the text are; on a
 * portrait screen darker at the top and the bottom (the bars) and evenly over the middle.
 */
@Composable
fun ThemePicture(spec: ThemeSpec, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val ctx = LocalContext.current
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().background(Color(spec.bg))) {
        val density = LocalDensity.current
        val w = with(density) { maxWidth.roundToPx() }
        val h = with(density) { maxHeight.roundToPx() }
        // the size step of the longer side, so turning the phone does not decode it again
        val sample = Themes.sampleSize(1920, 1080, maxOf(w, h), maxOf(w, h) * 1080 / 1920)
        val picture by produceState(ThemeRes.cached(spec.id, sample), spec.id, sample) {
            value = withContext(Dispatchers.IO) { ThemeRes.load(ctx.applicationContext, spec.id, sample) }
        }
        picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.Center) }
        val deep = Color(spec.deep)
        val portrait = h > w
        Box(Modifier.fillMaxSize().drawWithCache {
            val shade = if (portrait) Brush.verticalGradient(
                0f to deep.copy(alpha = .78f), .25f to deep.copy(alpha = .55f), .75f to deep.copy(alpha = .55f), 1f to deep.copy(alpha = .80f),
            ) else Brush.horizontalGradient(
                0f to deep.copy(alpha = .78f), .38f to deep.copy(alpha = .55f), .75f to deep.copy(alpha = .22f), 1f to deep.copy(alpha = .30f),
            )
            onDrawBehind { drawRect(shade) }
        })
        content()
    }
}

/** The club's crest of a PSV or Galatasaray theme ([size] square); nothing for the other themes. */
@Composable
fun ThemeCrest(size: Dp, modifier: Modifier = Modifier) {
    val res = ThemeRes.crest(ThemeNow.spec.id)
    if (res != 0) Image(painterResource(res), null, modifier.size(size), contentScale = ContentScale.Fit)
}

/** The "Berrie TV" logo in the theme's title gradient; a club theme puts its crest in front of it (webOS .logo). */
@Composable
fun BerrieLogo(fontSize: TextUnit, modifier: Modifier = Modifier, style: TextStyle = TextStyle.Default) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (Themes.crest(ThemeNow.spec.id) != null) {
            ThemeCrest(with(LocalDensity.current) { (fontSize * 1.6f).toDp() })
            Spacer(Modifier.width(8.dp))
        }
        Text("Berrie TV", style = style.merge(logoStyle), fontSize = fontSize, maxLines = 1)
    }
}

/**
 * The theme picker (Settings → Theme, webOS themeDialog): the ten cards with their name, [columns] in a row;
 * the chosen one has a tick. [card] wraps each card (the TV gives it focus and the glow, the phone a click).
 */
@Composable
fun ThemeGrid(
    current: String, columns: Int, modifier: Modifier = Modifier,
    card: @Composable (id: String, chosen: Boolean, Modifier, @Composable () -> Unit) -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Themes.ALL.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { t ->
                    card(t.id, t.id == current, Modifier.weight(1f)) { ThemeCard(t, t.id == current) }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One card: the -card.jpg preview, the name under it, a tick on the chosen one. */
@Composable
fun ThemeCard(t: ThemeSpec, chosen: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Box {
            Image(painterResource(ThemeRes.card(t.id)), t.name, Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentScale = ContentScale.Crop)
            if (chosen) Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp).background(Color(t.primary), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text("✓", color = Color(t.onPrimary), fontWeight = FontWeight.Bold) }
        }
        Text(t.name, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), maxLines = 1)
    }
}

/** The phone's picker card: rounded, a ring in the theme's colour when chosen, tap to choose. */
fun Modifier.themeCardFrame(chosen: Boolean, primary: Color, onClick: () -> Unit): Modifier {
    val shape = RoundedCornerShape(16.dp)
    return this.clip(shape).border(if (chosen) 3.dp else 1.dp, if (chosen) primary else Color.White.copy(alpha = .14f), shape)
        .background(Color.Black.copy(alpha = .25f)).clickable(onClick = onClick)
}
