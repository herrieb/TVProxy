package uk.berrie.tv.desktop

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter
import kotlin.math.sqrt
import androidx.compose.ui.graphics.lerp
import uk.berrie.tv.data.ThemeSpec
import uk.berrie.tv.data.Themes

// The look of the LG webOS app: red (#E52521) and blue (#049CD8) light drifting under glass panels.
// The reference is webos/app/css/app.css (:root, #app::before/::after, .menu, .card, .dialog, .login).

val Red = Color(0xFFE52521)
val Blue = Color(0xFF049CD8)

private val Light = lightColorScheme(
    primary = Color(0xFF00639A), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE5FF), onPrimaryContainer = Color(0xFF001D32),
    secondary = Color(0xFF526070), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E4F7), onSecondaryContainer = Color(0xFF0F1D2A),
    tertiary = Color(0xFF6A5779), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF2DAFF), onTertiaryContainer = Color(0xFF251432),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4F6FB), onBackground = Color(0xFF181C24),
    surface = Color(0xFFF4F6FB), onSurface = Color(0xFF181C24),
    surfaceVariant = Color(0xFFDEE3EE), onSurfaceVariant = Color(0xFF444A57),
    outline = Color(0xFF747B8A), outlineVariant = Color(0xFFC4C9D6),
    inverseSurface = Color(0xFF2D313A), inverseOnSurface = Color(0xFFEEF0F7), inversePrimary = Color(0xFF7FD3FF),
    surfaceDim = Color(0xFFD8DBE3), surfaceBright = Color(0xFFF4F6FB),
    // dialogs (surfaceContainerHigh) and menus (surfaceContainer) are opaque white
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEEF1F8),
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE2E6EF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF7FD3FF), onPrimary = Color(0xFF00344F),
    primaryContainer = Color(0xFF0B5C8A), onPrimaryContainer = Color(0xFFD4EEFF),
    secondary = Color(0xFFC3C9D6), onSecondary = Color(0xFF242B3B),
    secondaryContainer = Color(0xFF2A3348), onSecondaryContainer = Color(0xFFE6E9F0),
    tertiary = Color(0xFFFFB4A9), onTertiary = Color(0xFF5F1410),
    tertiaryContainer = Color(0xFF8A1F18), onTertiaryContainer = Color(0xFFFFDAD5),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0D1220), onBackground = Color(0xFFE6E9F0),
    surface = Color(0xFF0D1220), onSurface = Color(0xFFE6E9F0),
    surfaceVariant = Color(0xFF2A3247), onSurfaceVariant = Color(0xFFC3C9D6),
    outline = Color(0xFF8A93A6), outlineVariant = Color(0xFF353E55),
    inverseSurface = Color(0xFFE6E9F0), inverseOnSurface = Color(0xFF1A2030), inversePrimary = Color(0xFF00639A),
    surfaceDim = Color(0xFF0D1220), surfaceBright = Color(0xFF2A3247),
    // dialogs (surfaceContainerHigh) and menus (surfaceContainer) are opaque #141B2E, like .dialog
    surfaceContainerLowest = Color(0xFF090D18), surfaceContainerLow = Color(0xFF111827),
    surfaceContainer = Color(0xFF141B2E), surfaceContainerHigh = Color(0xFF141B2E),
    surfaceContainerHighest = Color(0xFF2A3247),
)

data class StatusColors(val live: Color, val ok: Color, val warn: Color, val info: Color)

private val LightStatus = StatusColors(Color(0xFFC62828), Color(0xFF2E7D32), Color(0xFF9A5B00), Color(0xFF1565C0))
private val DarkStatus = StatusColors(Color(0xFFFF8A80), Color(0xFF81C784), Color(0xFFFFD54F), Color(0xFF90CAF9))

val LocalStatus = staticCompositionLocalOf { LightStatus }

/** The parts of the look that are not in the Material scheme: glass, focus, the aurora. */
data class Look(
    val dark: Boolean,
    val glass: Color, val glassEdge: Color,      // translucent panels over the aurora
    val panel: Color,                             // the sign-in panel: more opaque glass
    val focus: Color,                             // keyboard focus / hover ring
    val selectedGlow: Color,
    val blobs: List<Blob>,
    val lines: Color,
    val title: Brush,
    /** the "active/selected" fill (--active) */
    val selected: Brush = Brush.linearGradient(listOf(Color(0xFFEF3B2F), Color(0xFFB8141B))),
    /** the theme (data/Themes.kt) */
    val theme: ThemeSpec = Themes.spec(Themes.DEFAULT),
)

/** One soft light of the aurora: centre and horizontal radius as fractions of the window width/height. */
data class Blob(val x: Float, val y: Float, val r: Float, val ratio: Float, val color: Color)

/** The "active/selected" fill: .menu .item.active in the webOS app, in the theme's --active colours. */
val SelectedBrush: Brush @Composable get() = LocalLook.current.selected

// listed bottom to top (the CSS lists them top to bottom)
private fun blobs(red: Float, blue: Float, blueSoft: Float, redSoft: Float) = listOf(
    Blob(0.36f, 0.80f, 0.25f, 0.625f, Red.copy(alpha = redSoft)),
    Blob(0.62f, 0.22f, 0.27f, 0.62f, Blue.copy(alpha = blueSoft)),
    Blob(0.76f, 0.72f, 0.47f, 0.58f, Blue.copy(alpha = blue)),
    Blob(0.24f, 0.30f, 0.40f, 0.60f, Red.copy(alpha = red)),
)

private val DarkLook = Look(
    dark = true,
    glass = Color.White.copy(alpha = 0.06f), glassEdge = Color.White.copy(alpha = 0.10f),
    panel = Color(0xFF0A0E1C).copy(alpha = 0.72f),
    focus = Color(0xFF7FD3FF), selectedGlow = Red.copy(alpha = 0.45f),
    blobs = blobs(0.55f, 0.60f, 0.22f, 0.20f),
    lines = Color.White.copy(alpha = 0.035f),
    title = Brush.horizontalGradient(listOf(Color(0xFFFF6B5E), Color(0xFF7FD3FF))),
)

private val LightLook = Look(
    dark = false,
    glass = Color.White.copy(alpha = 0.60f), glassEdge = Color.Black.copy(alpha = 0.06f),
    panel = Color.White.copy(alpha = 0.80f),
    focus = Blue, selectedGlow = Red.copy(alpha = 0.30f),
    blobs = blobs(0.18f, 0.22f, 0.08f, 0.07f),
    lines = Color.Black.copy(alpha = 0.03f),
    // the dark-mode light blue is unreadable on the light background: the same idea, darker
    title = Brush.horizontalGradient(listOf(Color(0xFFE5392C), Color(0xFF0A86C2))),
)

val LocalLook = staticCompositionLocalOf { DarkLook }

object Tone {
    val live: Color @Composable get() = LocalStatus.current.live
    val ok: Color @Composable get() = LocalStatus.current.ok
    val warn: Color @Composable get() = LocalStatus.current.warn
    val info: Color @Composable get() = LocalStatus.current.info
    val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
}

private fun c(v: Long) = Color(v)

/** A picture theme's look: its colours, darker glass over the picture, no lights and no lines (themes.css). */
private fun themedLook(t: ThemeSpec) = Look(
    dark = true,
    glass = c(t.deep).copy(alpha = 0.46f), glassEdge = Color.White.copy(alpha = 0.12f),
    panel = c(t.deep).copy(alpha = 0.80f),
    focus = c(t.primary), selectedGlow = c(t.activeA).copy(alpha = 0.45f),
    blobs = emptyList(), lines = Color.Transparent,
    title = Brush.horizontalGradient(listOf(c(t.titleA), c(t.titleB))),
    selected = Brush.linearGradient(listOf(c(t.activeA), c(t.activeB))),
    theme = t,
)

/** A dark scheme in a theme's colours (every theme but Berrie is dark, like on the TV). */
private fun themedScheme(t: ThemeSpec) = darkColorScheme(
    primary = c(t.primary), onPrimary = c(t.onPrimary),
    primaryContainer = c(t.primaryContainer), onPrimaryContainer = c(t.onPrimaryContainer),
    secondary = Color(0xFFC3C9D6), onSecondary = c(t.deep),
    secondaryContainer = lerp(c(t.focusBg), Color.White, 0.10f), onSecondaryContainer = Color(0xFFE6E9F0),
    tertiary = c(t.titleB), onTertiary = c(t.onPrimary),
    tertiaryContainer = c(t.container), onTertiaryContainer = Color.White,
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = c(t.bg), onBackground = Color(0xFFE6E9F0),
    surface = c(t.bg), onSurface = Color(0xFFE6E9F0),
    surfaceVariant = lerp(c(t.focusBg), Color.White, 0.12f), onSurfaceVariant = Color(0xFFC3C9D6),
    outline = Color(0xFF8A93A6), outlineVariant = lerp(c(t.focusBg), Color.White, 0.18f),
    inverseSurface = Color(0xFFE6E9F0), inverseOnSurface = c(t.focusBg), inversePrimary = c(t.container),
    surfaceDim = c(t.bg), surfaceBright = lerp(c(t.focusBg), Color.White, 0.12f),
    // dialogs (surfaceContainerHigh) and menus (surfaceContainer): opaque, in the theme's deep colour
    surfaceContainerLowest = c(t.deep), surfaceContainerLow = c(t.focusBg),
    surfaceContainer = c(t.focusBg), surfaceContainerHigh = c(t.focusBg),
    surfaceContainerHighest = lerp(c(t.focusBg), Color.White, 0.12f),
)

/**
 * [mode]: system | light | dark, for the Berrie theme only; [theme]: the profile's theme (data/Themes.kt, synced
 * with the server); the other themes are dark with their picture behind the app, like on the TV.
 */
@Composable
fun AppTheme(mode: String, theme: String = Themes.DEFAULT, content: @Composable () -> Unit) {
    val spec = Themes.spec(theme)
    if (!Themes.followsLightDark(spec.id)) {
        val look = remember(spec) { themedLook(spec) }
        val scheme = remember(spec) { themedScheme(spec) }
        CompositionLocalProvider(LocalStatus provides DarkStatus, LocalLook provides look) {
            MaterialTheme(colorScheme = scheme, content = content)
        }
        return
    }
    val dark = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    CompositionLocalProvider(LocalStatus provides if (dark) DarkStatus else LightStatus, LocalLook provides if (dark) DarkLook else LightLook) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
    }
}

// --- the aurora ---------------------------------------------------------------------------------------

private val Ease = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)   // CSS ease-in-out

/** @keyframes drift: 0% (0,0,0°) → 50% (-7%,+5%,3°) → 100% (+4.5%,-4%,-2°), eased per segment. */
private fun drift(t: Float): Triple<Float, Float, Float> {
    fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f
    return if (t < 0.5f) {
        val f = Ease.transform(t * 2f)
        Triple(lerp(0f, -0.07f, f), lerp(0f, 0.05f, f), lerp(0f, 3f, f))
    } else {
        val f = Ease.transform((t - 0.5f) * 2f)
        Triple(lerp(-0.07f, 0.045f, f), lerp(0.05f, -0.04f, f), lerp(3f, -2f, f))
    }
}

/**
 * The background of the whole window: the background colour, four soft red and blue lights that drift
 * (36 s, back and forth; only the layer transform changes, nothing recomposes) and fine diagonal lines.
 * [animate] false holds the lights still (while the video is shown).
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier, animate: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val look = LocalLook.current
    val scheme = MaterialTheme.colorScheme
    if (look.theme.picture) { ThemePicture(look.theme, modifier) { CompositionLocalProvider(LocalContentColor provides scheme.onBackground) { content() } }; return }
    val phase: State<Float> = if (animate) {
        rememberInfiniteTransition(label = "aurora")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(36_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift")
    } else remember { mutableFloatStateOf(0f) }
    Box(modifier.background(scheme.background).clipToBounds()) {
        Spacer(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    val (dx, dy, rot) = drift(phase.value)
                    translationX = dx * size.width
                    translationY = dy * size.height
                    rotationZ = rot
                }
                .drawWithCache {
                    val w = size.width; val h = size.height
                    val shapes = look.blobs.map { b ->
                        val c = Offset(b.x * w, b.y * h)
                        val r = b.r * w
                        Triple(c, r, Brush.radialGradient(0f to b.color, 0.7f to b.color.copy(alpha = 0f), center = c, radius = r))
                    }
                    onDrawBehind {
                        look.blobs.forEachIndexed { i, b ->
                            val (c, r, brush) = shapes[i]
                            withTransform({ scale(1f, b.ratio, pivot = c) }) { drawCircle(brush, radius = r, center = c) }
                        }
                    }
                }
        )
        // fine lines at 135°, 2 dp every 26 dp; in a layer of their own so they are drawn once
        Spacer(
            Modifier.fillMaxSize().graphicsLayer().drawWithCache {
                val w = size.width; val h = size.height
                val step = 26.dp.toPx() * sqrt(2f)
                val stroke = 2.dp.toPx()
                onDrawBehind {
                    var c = 0f
                    while (c < w + h) { drawLine(look.lines, Offset(c, 0f), Offset(c - h, h), stroke); c += step }
                }
            }
        )
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground) { content() }
    }
}

// --- glass, glow, focus -------------------------------------------------------------------------------

/** A translucent panel over the aurora: a light fill and a 1 dp edge. */
@Composable
fun Modifier.glass(shape: Shape = RoundedCornerShape(16.dp), strong: Boolean = false): Modifier {
    val look = LocalLook.current
    return this.background(if (strong) look.panel else look.glass, shape).border(1.dp, look.glassEdge, shape)
}

/** A soft coloured shadow around [shape] (like CSS box-shadow: not drawn under the shape itself). */
fun Modifier.softGlow(color: Color, blur: Dp, shape: Shape, offsetY: Dp = 0.dp): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val paint = Paint().apply { this.color = color }
    paint.asFrameworkPaint().maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, blur.toPx() / 2f)
    val dy = offsetY.toPx()
    onDrawBehind {
        clipPath(path, ClipOp.Difference) {
            drawIntoCanvas { canvas ->
                canvas.save(); canvas.translate(0f, dy); canvas.drawOutline(outline, paint); canvas.restore()
            }
        }
    }
}

/** Keyboard focus or mouse hover: a light-blue edge with a soft glow. */
@Composable
fun Modifier.focusRing(source: InteractionSource, shape: Shape): Modifier {
    val focus = LocalLook.current.focus
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    if (!focused && !hovered) return this
    return this.softGlow(focus.copy(alpha = if (focused) 0.45f else 0.28f), 14.dp, shape, 3.dp)
        .border(if (focused) 2.dp else 1.5.dp, focus.copy(alpha = if (focused) 1f else 0.8f), shape)
}

/** clickable with the focus/hover ring, clipped to [shape]. Put the fill (e.g. glass) after it. */
@Composable
fun Modifier.tappable(shape: Shape, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    return this.focusRing(src, shape).clip(shape).clickable(interactionSource = src, indication = LocalIndication.current, onClick = onClick)
}

/** A chip / tab: glass when off, the red gradient with white content and a red glow when selected. */
@Composable
fun Pill(selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, bare: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val look = LocalLook.current
    val src = remember { MutableInteractionSource() }
    val shape = CircleShape
    val fill = when {
        selected -> Modifier.softGlow(look.selectedGlow, 16.dp, shape, 4.dp).background(SelectedBrush, shape)
        bare -> Modifier
        else -> Modifier.glass(shape)
    }
    Row(
        modifier.focusRing(src, shape).then(fill).clip(shape)
            .selectable(selected, src, LocalIndication.current, role = Role.Tab, onClick = onClick)
            .heightIn(min = 34.dp).padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (selected) Color.White else MaterialTheme.colorScheme.onSurface) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)) { content() }
        }
    }
}

/** A row of options in one glass pill (replaces the segmented buttons and tab rows). */
@Composable
fun Segmented(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.glass(CircleShape).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { i, l -> Pill(i == selected, { onSelect(i) }, bare = true) { Text(l, maxLines = 1) } }
    }
}

/** The app name in the theme's title gradient (Berrie: red → light blue). */
@Composable
fun BrandTitle(style: TextStyle, modifier: Modifier = Modifier) {
    Text("Berrie TV", style = style.copy(brush = LocalLook.current.title, fontWeight = FontWeight.Bold), modifier = modifier, maxLines = 1)
}

@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.16f), contentColor = color) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
fun badgeColor(b: String): Color = when (b) {
    "partial", "waiting", "cancelling", "channel_switched" -> Tone.warn
    "rerun", "scheduled", "planned" -> Tone.info
    "recording", "conflict", "failed" -> Tone.live
    "skipped" -> Tone.muted
    else -> MaterialTheme.colorScheme.primary
}

/** A thin edge line on one side of a panel (the rail's right edge, the top bar's bottom edge). */
fun Modifier.edgeLine(color: Color, right: Boolean): Modifier = drawBehind {
    val s = 1.dp.toPx()
    if (right) drawLine(color, Offset(size.width - s / 2, 0f), Offset(size.width - s / 2, size.height), s)
    else drawLine(color, Offset(0f, size.height - s / 2), Offset(size.width, size.height - s / 2), s)
}
