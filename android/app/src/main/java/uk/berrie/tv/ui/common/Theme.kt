package uk.berrie.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Same palette as the web pages: dark blue background, cyan and green accents.
object Palette {
    val bg = Color(0xFF0B1220)
    val surface = Color(0xFF111A2E)
    val surface2 = Color(0xFF1A2540)
    val cyan = Color(0xFF22D3EE)
    val green = Color(0xFF34D399)
    val red = Color(0xFFF87171)
    val amber = Color(0xFFFBBF24)
    val blue = Color(0xFF60A5FA)
    val text = Color(0xFFE5E7EB)
    val muted = Color(0xFF94A3B8)
}

private val scheme = darkColorScheme(
    primary = Palette.cyan, onPrimary = Palette.bg,
    secondary = Palette.green, onSecondary = Palette.bg,
    background = Palette.bg, onBackground = Palette.text,
    surface = Palette.surface, onSurface = Palette.text,
    surfaceVariant = Palette.surface2, onSurfaceVariant = Palette.muted,
    surfaceContainer = Palette.surface, surfaceContainerHigh = Palette.surface2,
    surfaceContainerHighest = Palette.surface2, surfaceContainerLow = Palette.surface,
    error = Palette.red,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)

/** Small coloured label: "partial", "rerun", "recording", "conflict" ... */
@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .border(1.dp, color, RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) { Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
}

fun badgeColor(b: String): Color = when (b) {
    "partial", "waiting", "cancelling" -> Palette.amber
    "rerun", "scheduled" -> Palette.blue
    "recording", "conflict", "failed" -> Palette.red
    "skipped" -> Palette.muted
    "channel_switched" -> Palette.amber
    else -> Palette.cyan
}

fun badgeLabel(b: String): String = when (b) {
    "channel_switched" -> "switched channel"
    else -> b
}
