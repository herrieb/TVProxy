package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.SubtitlePrefs
import uk.berrie.tv.data.SubtitleStyle
import uk.berrie.tv.data.Subtitles

/**
 * Settings → Subtitles (§10), on the phone, on Android TV and from the player's options.
 * [choice] draws one option (a chip on the phone, a TV button on Android TV).
 */
@Composable
fun SubtitleSettings(
    state: AppState,
    labelColor: Color = Color.Unspecified,
    choice: @Composable (selected: Boolean, label: String, onClick: () -> Unit) -> Unit,
) {
    val settings by state.settings.collectAsState()
    val p = settings.subtitles
    fun set(f: (SubtitlePrefs) -> SubtitlePrefs) { state.setSubtitlePrefs(f) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(T("Languages · the first one a film has is used"), labelColor)
        val order = SubtitleStyle.order(p.order)
        Options {
            order.forEachIndexed { i, lang ->
                choice(i == 0, "${i + 1}. ${Subtitles.label(lang)}" + if (i > 0) "  ↑" else "") {
                    if (i > 0) set { it.copy(order = SubtitleStyle.moveUp(it.order, lang)) }
                }
            }
        }
        Label(T("By default"), labelColor)
        Options {
            choice(p.offByDefault, T("Off (unless I choose)")) { set { it.copy(offByDefault = true) } }
            choice(!p.offByDefault, T("On, first language")) { set { it.copy(offByDefault = false) } }
        }
        Label(T("Size"), labelColor)
        Options { SubtitleStyle.SIZES.forEach { (k, l) -> choice(p.size == k, l) { set { it.copy(size = k) } } } }
        Label(T("Style"), labelColor)
        Options { SubtitleStyle.STYLES.forEach { (k, l) -> choice(p.style == k, l) { set { it.copy(style = k) } } } }
        Label(T("Position"), labelColor)
        Options { SubtitleStyle.POSITIONS.forEach { (k, l) -> choice(p.position == k, l) { set { it.copy(position = k) } } } }
        Preview(p)
    }
}

@Composable
private fun Label(t: String, color: Color) =
    Text(t, style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.padding(top = 6.dp))

@Composable
private fun Options(content: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }

/** What the subtitles look like over a dark picture. */
@Composable
private fun Preview(p: SubtitlePrefs) {
    Box(Modifier.padding(top = 8.dp).width(320.dp).height(90.dp).background(Color(0xFF2A3346), RoundedCornerShape(8.dp)),
        contentAlignment = if (p.position == "higher") Alignment.Center else Alignment.BottomCenter) {
        val fg = Color(SubtitleStyle.foreground(p).toInt())
        val bg = Color(SubtitleStyle.background(p).toInt())
        Text(T("Example subtitle"), color = fg, fontWeight = FontWeight.Medium,
            fontSize = (16 * SubtitleStyle.scale(p)).sp,
            style = if (SubtitleStyle.shadow(p)) TextStyle(shadow = Shadow(Color.Black, blurRadius = 4f)) else TextStyle.Default,
            modifier = Modifier.padding(bottom = 8.dp).background(bg).padding(horizontal = 6.dp, vertical = 2.dp))
    }
}
