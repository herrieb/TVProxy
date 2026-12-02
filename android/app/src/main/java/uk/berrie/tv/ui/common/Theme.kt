package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import android.app.Activity
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.animation.ValueAnimator
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.appState

/** Fixed dark colours for the player and the TV interface (video looks best on dark). */
object Palette {
    val bg = Color(0xFF0D1220)
    val surface = Color(0xFF141B2E)
    val surface2 = Color(0xFF252E45)
    /** the light blue of focus and actions (#7FD3FF); the name stays for the existing call sites */
    val cyan = Color(0xFF7FD3FF)
    val onCyan = Color(0xFF00344F)
    val green = Color(0xFF81C784)
    val red = Color(0xFFFF8A80)
    val amber = Color(0xFFFFD54F)
    val blue = Color(0xFF90CAF9)
    val text = Color(0xFFE6E9F0)
    val muted = Color(0xFFC3C9D6)
    val outline = Color(0xFF8A93A6)
    val primaryContainer = Color(0xFF0B5C8A)
    val onPrimaryContainer = Color(0xFFD4EEFF)
}

/** The brand colours behind the aurora and the "selected" red. */
object Brand {
    val red = Color(0xFFE52521)
    val blue = Color(0xFF049CD8)
    val redLight = Color(0xFFEF3B2F)
    val redDark = Color(0xFFB8141B)
    val logoStart = Color(0xFFFF6B5E)
    val logoEnd = Color(0xFF7FD3FF)
    /** the gradient of the "Berrie TV" logo text */
    val logoBrush: Brush = Brush.horizontalGradient(listOf(logoStart, logoEnd))
}

private val Light = lightColorScheme(
    primary = Color(0xFF00639A), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE5FF), onPrimaryContainer = Color(0xFF001D32),
    secondary = Color(0xFFC0201C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE52521), onSecondaryContainer = Color.White,
    tertiary = Color(0xFF525E7D), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDAE2FF), onTertiaryContainer = Color(0xFF0E1B37),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4F6FB), onBackground = Color(0xFF181C24),
    surface = Color(0xFFF4F6FB), onSurface = Color(0xFF181C24),
    surfaceVariant = Color(0xFFDEE3EB), onSurfaceVariant = Color(0xFF42474E),
    outline = Color(0xFF72787E), outlineVariant = Color(0xFFC2C7CE),
    inverseSurface = Color(0xFF2D3138), inverseOnSurface = Color(0xFFEEF0F7), inversePrimary = Color(0xFF7FD3FF),
    surfaceDim = Color(0xFFD8DCE4), surfaceBright = Color(0xFFF4F6FB),
    // dialogs, sheets and menus stay opaque white so they stay readable over the aurora
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE3E7EF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF7FD3FF), onPrimary = Color(0xFF00344F),
    primaryContainer = Color(0xFF0B5C8A), onPrimaryContainer = Color(0xFFD4EEFF),
    secondary = Color(0xFFFFB4A9), onSecondary = Color(0xFF690003),
    secondaryContainer = Color(0xFFE52521), onSecondaryContainer = Color.White,
    tertiary = Color(0xFFBAC6EA), onTertiary = Color(0xFF24304D),
    tertiaryContainer = Color(0xFF3B4664), onTertiaryContainer = Color(0xFFDAE2FF),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0D1220), onBackground = Color(0xFFE6E9F0),
    surface = Color(0xFF0D1220), onSurface = Color(0xFFE6E9F0),
    surfaceVariant = Color(0xFF2A3245), onSurfaceVariant = Color(0xFFC3C9D6),
    outline = Color(0xFF8A93A6), outlineVariant = Color(0xFF3A4358),
    inverseSurface = Color(0xFFE6E9F0), inverseOnSurface = Color(0xFF22293A), inversePrimary = Color(0xFF00639A),
    surfaceDim = Color(0xFF0D1220), surfaceBright = Color(0xFF2B3348),
    // dialogs, sheets and menus: opaque #141B2E
    surfaceContainerLowest = Color(0xFF0A0F1B), surfaceContainerLow = Color(0xFF141B2E),
    surfaceContainer = Color(0xFF141B2E), surfaceContainerHigh = Color(0xFF141B2E),
    surfaceContainerHighest = Color(0xFF252E45),
)

/**
 * The look on top of the colour scheme: how strong the aurora is, the glass of
 * cards and bars, and how a selected item is filled.
 */
data class Look(
    val dark: Boolean,
    val auroraRed: Float, val auroraBlue: Float, val auroraBlue2: Float, val auroraRed2: Float,
    val lines: Color,
    val glassFill: Color, val glassEdge: Color,
    /** fill of a selected navigation item / tab (red gradient, or the wallpaper colour with Material You) */
    val selected: List<Color>, val onSelected: Color, val selectedGlow: Color,
) {
    /** the selected fill over a given rectangle (135°, top left to bottom right) */
    fun selectedBrush(topLeft: Offset, size: Size): Brush =
        if (selected.size == 1) SolidColor(selected[0])
        else Brush.linearGradient(selected, start = topLeft, end = Offset(topLeft.x + size.width, topLeft.y + size.height))
}

private val DarkLook = Look(
    dark = true, auroraRed = .55f, auroraBlue = .60f, auroraBlue2 = .22f, auroraRed2 = .20f,
    lines = Color.White.copy(alpha = .035f),
    glassFill = Color.White.copy(alpha = .06f), glassEdge = Color.White.copy(alpha = .10f),
    selected = listOf(Brand.redLight, Brand.redDark), onSelected = Color.White, selectedGlow = Brand.red.copy(alpha = .45f),
)

private val LightLook = Look(
    dark = false, auroraRed = .18f, auroraBlue = .22f, auroraBlue2 = .08f, auroraRed2 = .07f,
    lines = Color.Black.copy(alpha = .03f),
    glassFill = Color.White.copy(alpha = .60f), glassEdge = Color.Black.copy(alpha = .06f),
    selected = listOf(Brand.red), onSelected = Color.White, selectedGlow = Brand.red.copy(alpha = .30f),
)

val LocalLook = staticCompositionLocalOf { DarkLook }

/** Status colours that Material 3 has no role for (live/recording, ok, warning, info). */
data class StatusColors(val live: Color, val ok: Color, val warn: Color, val info: Color, val muted: Color)

private val LightStatus = StatusColors(Color(0xFFC62828), Color(0xFF2E7D32), Color(0xFF9A5B00), Color(0xFF1565C0), Color(0xFF6F797A))
private val DarkStatus = StatusColors(Color(0xFFFF8A80), Color(0xFF81C784), Color(0xFFFFD54F), Color(0xFF90CAF9), Color(0xFF899294))

val LocalStatus = staticCompositionLocalOf { DarkStatus }

/** Shorthand: `Tone.live`, `Tone.ok` ... in composables. */
object Tone {
    val live: Color @Composable get() = LocalStatus.current.live
    val ok: Color @Composable get() = LocalStatus.current.ok
    val warn: Color @Composable get() = LocalStatus.current.warn
    val info: Color @Composable get() = LocalStatus.current.info
    val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * The app theme. Phone screens follow the setting (system / light / dark, and
 * optionally the wallpaper colours on Android 12+); the player and the TV
 * interface pass [forceDark].
 */
@Composable
fun AppTheme(forceDark: Boolean = false, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val settings by ctx.appState.settings.collectAsState()
    val dark = forceDark || when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val dynamic = !forceDark && settings.dynamicColor && Build.VERSION.SDK_INT >= 31
    val scheme: ColorScheme = when {
        dynamic && dark -> dynamicDarkColorScheme(ctx)
        dynamic -> dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    // status and navigation bar icons follow the chosen theme, not only the system's
    if (!forceDark) LaunchedEffect(dark) {
        (ctx as? ComponentActivity)?.enableEdgeToEdge(
            statusBarStyle = if (dark) SystemBarStyle.dark(Color.Transparent.toArgb())
            else SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb()),
            navigationBarStyle = if (dark) SystemBarStyle.dark(Color.Transparent.toArgb())
            else SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb()),
        )
        (ctx as? Activity)?.window?.decorView?.setBackgroundColor(scheme.background.toArgb())
    }
    val base = if (dark) DarkLook else LightLook
    // with Material You the selected item takes the wallpaper colour, flat
    val look = if (dynamic) base.copy(selected = listOf(scheme.secondaryContainer), onSelected = scheme.onSecondaryContainer,
        selectedGlow = Color.Transparent) else base
    CompositionLocalProvider(LocalStatus provides if (dark) DarkStatus else LightStatus, LocalLook provides look) {
        // the profile's language (G6): T() texts are read again when it changes
        val lang by ctx.appState.lang.collectAsState()
        MaterialTheme(colorScheme = scheme) { key(lang) { content() } }
    }
}

/** True when the system allows animations (off = "remove animations" / animator duration scale 0). */
fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

/**
 * The background of the app: [MaterialTheme]'s background colour with four soft
 * red and blue lights that drift slowly (36 s, back and forth), and fine diagonal
 * lines over it. Only the transform of the light layer is animated (graphicsLayer),
 * so nothing recomposes or redraws its gradients per frame; with animations off it
 * stands still.
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit = {}) {
    val look = LocalLook.current
    val bg = MaterialTheme.colorScheme.background
    val moving = remember { animationsEnabled() }
    Box(modifier.fillMaxSize().clipToBounds().background(bg)) {
        val drift: State<Float>? = if (moving) {
            rememberInfiniteTransition(label = "aurora").animateFloat(
                0f, 1f, infiniteRepeatable(tween(36_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift",
            )
        } else null
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    val p = drift?.value ?: 0f
                    // keyframes of the webOS app: 0 % (0, 0, 0°), 50 % (-7.3 %w, 4.6 %h, 3°), 100 % (4.2 %w, -3.7 %h, -2°)
                    val (x, y, r) = if (p < .5f) {
                        val e = FastOutSlowInEasing.transform(p * 2)
                        Triple(-.073f * e, .046f * e, 3f * e)
                    } else {
                        val e = FastOutSlowInEasing.transform((p - .5f) * 2)
                        Triple(-.073f + (.042f + .073f) * e, .046f + (-.037f - .046f) * e, 3f + (-2f - 3f) * e)
                    }
                    translationX = x * size.width; translationY = y * size.height; rotationZ = r
                }
                .drawWithCache {
                    // portrait phones: size the lights on the longer side so they fill the screen
                    val ref = maxOf(size.width, size.height)
                    val blobs = listOf(
                        Triple(Offset(.24f * size.width, .30f * size.height), .40f * ref, Brand.red.copy(alpha = look.auroraRed)),
                        Triple(Offset(.76f * size.width, .72f * size.height), .47f * ref, Brand.blue.copy(alpha = look.auroraBlue)),
                        Triple(Offset(.62f * size.width, .22f * size.height), .27f * ref, Brand.blue.copy(alpha = look.auroraBlue2)),
                        Triple(Offset(.36f * size.width, .80f * size.height), .25f * ref, Brand.red.copy(alpha = look.auroraRed2)),
                    ).map { (c, radius, color) ->
                        Triple(c, radius, Brush.radialGradient(
                            0f to color, .45f to color.copy(alpha = color.alpha * .55f), 1f to color.copy(alpha = 0f),
                            center = c, radius = radius,
                        ))
                    }
                    onDrawBehind { blobs.forEach { (c, radius, brush) -> drawCircle(brush, radius, c) } }
                },
        )
        // fine diagonal lines (135°): 2 px every 26 px at TV density, drawn once
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val step = 13.dp.toPx() * 1.4142f
                val path = Path()
                var c = 0f
                while (c < size.width + size.height) {
                    path.moveTo(c, 0f); path.lineTo(c - size.height, size.height)
                    c += step
                }
                val stroke = Stroke(width = 1.dp.toPx())
                onDrawBehind { drawPath(path, look.lines, style = stroke) }
            },
        )
        content()
    }
}

/** Translucent glass over the aurora: cards, list groups, status bars. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(16.dp)): Modifier = composed {
    val look = LocalLook.current
    this.background(look.glassFill, shape).border(1.dp, look.glassEdge, shape)
}

/** Glass for full-width bars: only the edge towards the content gets a line. */
fun Modifier.glassBar(edgeAtTop: Boolean): Modifier = composed {
    val look = LocalLook.current
    this.background(look.glassFill).drawBehind {
        val y = if (edgeAtTop) 0f else size.height - 1.dp.toPx()
        drawRect(look.glassEdge, topLeft = Offset(0f, y), size = Size(size.width, 1.dp.toPx()))
    }
}

/**
 * Draws the selected pill (red gradient with a soft red glow under it) at the
 * origin of the draw scope, [size] big; the glow reaches outside it.
 */
fun DrawScope.drawPill(look: Look, size: Size, alpha: Float = 1f, corner: Dp? = null) {
    if (alpha <= 0f) return
    val r = CornerRadius(corner?.toPx() ?: (size.height / 2))
    if (look.selectedGlow.alpha > 0f) {
        // the glow: a few soft layers, a little lower than the pill (like box-shadow 0 6px 22px)
        val dy = 4.dp.toPx()
        for (i in 1..4) {
            val g = (i * 3).dp.toPx()
            drawRoundRect(look.selectedGlow, topLeft = Offset(-g, -g + dy), size = Size(size.width + 2 * g, size.height + 2 * g),
                cornerRadius = CornerRadius(r.x + g), alpha = alpha * .22f)
        }
    }
    drawRoundRect(look.selectedBrush(Offset.Zero, size), size = size, cornerRadius = r, alpha = alpha)
}

/** Fills the element with the selected pill (gradient and glow) behind its content; [corner] null = fully round. */
fun Modifier.selectedFill(selected: Boolean, corner: Dp? = null): Modifier = composed {
    val look = LocalLook.current
    if (!selected) this else this.drawBehind { drawPill(look, size, corner = corner) }
}

/** Text style for the "Berrie TV" logo: the red to light blue gradient. */
val logoStyle: TextStyle get() = TextStyle(brush = Brand.logoBrush, fontWeight = FontWeight.Bold)

/** Small tonal label: "partial", "rerun", "recording", "conflict" ... */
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

fun badgeLabel(b: String): String = when (b) {
    "channel_switched" -> T("switched channel")
    "partial" -> T("partial"); "rerun" -> T("rerun"); "recording" -> T("recording"); "conflict" -> T("conflict")
    "failed" -> T("failed"); "scheduled" -> T("scheduled"); "planned" -> T("planned"); "skipped" -> T("skipped")
    "waiting" -> T("waiting"); "cancelling" -> T("cancelling")
    else -> b
}
