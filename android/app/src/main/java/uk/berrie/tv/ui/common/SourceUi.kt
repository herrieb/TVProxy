package uk.berrie.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.data.Avail
import uk.berrie.tv.data.Playable
import uk.berrie.tv.data.T

// The second screen picker's rows (phone, Android TV, desktop; data/Sources.kt): a channel or match that can open
// now (normal, a small green dot, "Free") or cannot (dimmed, the reason in one short line), with its source badge.
// A dimmed row stays focusable on the TV: selecting it shows the reason.

private val FreeGreen = Color(0xFF4CAF50)

/** The source badge (🇹🇷, 🇳🇱 or the source's name) as a small chip; nothing for "". */
@Composable
fun SourceBadge(badge: String, modifier: Modifier = Modifier, size: Int = 12) {
    if (badge.isBlank()) return
    Text(badge, fontSize = size.sp, color = Color.White, maxLines = 1,
        modifier = modifier.background(Color(0x33FFFFFF), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
}

/** "Free now: Turkey (1) · Netherlands (0)" above the picker. */
@Composable
fun FreeNowLine(text: String, modifier: Modifier = Modifier, color: Color = Color(0xFFB0BEC5)) {
    if (text.isNotBlank()) Text(text, color = color, fontSize = 13.sp, modifier = modifier.padding(vertical = 4.dp))
}

/** One row of the picker: [label] (and [sub]), the badge, a green dot + "Free" or dimmed with the reason. */
@Composable
fun PickRow(label: String, sub: String?, p: Playable, onClick: () -> Unit, modifier: Modifier = Modifier, big: Boolean = false,
            textColor: Color = Color.White) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Row(modifier.fillMaxWidth().padding(vertical = 2.dp)
        .border(2.dp, if (focused) Color.White else Color.Transparent, RoundedCornerShape(8.dp))
        .clickable(interactionSource = src, indication = null, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).alpha(if (p.ok) 1f else .45f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SourceBadge(p.badge, Modifier.padding(end = 6.dp), if (big) 14 else 12)
                Text(label, color = textColor, fontSize = if (big) 17.sp else 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
            sub?.takeIf { it.isNotBlank() }?.let { Text(it, color = textColor.copy(alpha = .7f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (!p.ok && p.reason.isNotBlank()) Text(p.reason, color = Color(0xFFFFB74D), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (p.avail) {
            Avail.FREE, Avail.SHARED -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                Box(Modifier.size(8.dp).background(FreeGreen, CircleShape))
                Text(if (p.avail == Avail.FREE) T("Free") else p.reason, color = FreeGreen, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
            }
            else -> {}
        }
    }
}
