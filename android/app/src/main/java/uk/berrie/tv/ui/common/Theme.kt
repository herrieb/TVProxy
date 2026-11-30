package uk.berrie.tv.ui.common

import android.app.Activity
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.appState

/** Fixed dark colours for the player and the TV interface (video looks best on dark). */
object Palette {
    val bg = Color(0xFF0E1415)
    val surface = Color(0xFF1B2122)
    val surface2 = Color(0xFF303637)
    val cyan = Color(0xFF4FD8EB)
    val green = Color(0xFF81C784)
    val red = Color(0xFFFF8A80)
    val amber = Color(0xFFFFD54F)
    val blue = Color(0xFF90CAF9)
    val text = Color(0xFFDEE3E5)
    val muted = Color(0xFFBFC8CA)
}

// Material 3 scheme generated from the brand teal (#00838F), light and dark.
private val Light = lightColorScheme(
    primary = Color(0xFF006874), onPrimary = Color.White,
    primaryContainer = Color(0xFF97F0FF), onPrimaryContainer = Color(0xFF001F24),
    secondary = Color(0xFF4A6267), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDE7EC), onSecondaryContainer = Color(0xFF051F23),
    tertiary = Color(0xFF525E7D), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDAE2FF), onTertiaryContainer = Color(0xFF0E1B37),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF5FAFB), onBackground = Color(0xFF171D1E),
    surface = Color(0xFFF5FAFB), onSurface = Color(0xFF171D1E),
    surfaceVariant = Color(0xFFDBE4E6), onSurfaceVariant = Color(0xFF3F484A),
    outline = Color(0xFF6F797A), outlineVariant = Color(0xFFBFC8CA),
    inverseSurface = Color(0xFF2B3133), inverseOnSurface = Color(0xFFECF2F3), inversePrimary = Color(0xFF4FD8EB),
    surfaceDim = Color(0xFFD5DBDC), surfaceBright = Color(0xFFF5FAFB),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFEFF5F6),
    surfaceContainer = Color(0xFFE9EFF0), surfaceContainerHigh = Color(0xFFE3E9EA),
    surfaceContainerHighest = Color(0xFFDEE3E5),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF4FD8EB), onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF004F58), onPrimaryContainer = Color(0xFF97F0FF),
    secondary = Color(0xFFB1CBD0), onSecondary = Color(0xFF1C3438),
    secondaryContainer = Color(0xFF334B4F), onSecondaryContainer = Color(0xFFCDE7EC),
    tertiary = Color(0xFFBAC6EA), onTertiary = Color(0xFF24304D),
    tertiaryContainer = Color(0xFF3B4664), onTertiaryContainer = Color(0xFFDAE2FF),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E1415), onBackground = Color(0xFFDEE3E5),
    surface = Color(0xFF0E1415), onSurface = Color(0xFFDEE3E5),
    surfaceVariant = Color(0xFF3F484A), onSurfaceVariant = Color(0xFFBFC8CA),
    outline = Color(0xFF899294), outlineVariant = Color(0xFF3F484A),
    inverseSurface = Color(0xFFDEE3E5), inverseOnSurface = Color(0xFF2B3133), inversePrimary = Color(0xFF006874),
    surfaceDim = Color(0xFF0E1415), surfaceBright = Color(0xFF343A3B),
    surfaceContainerLowest = Color(0xFF090F10), surfaceContainerLow = Color(0xFF171D1E),
    surfaceContainer = Color(0xFF1B2122), surfaceContainerHigh = Color(0xFF252B2C),
    surfaceContainerHighest = Color(0xFF303637),
)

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
    CompositionLocalProvider(LocalStatus provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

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
    "channel_switched" -> "switched channel"
    else -> b
}
