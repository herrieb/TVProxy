package uk.berrie.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.data.Backdrop
import uk.berrie.tv.data.SplitCorner
import uk.berrie.tv.data.SplitLayout
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SplitPrefs
import uk.berrie.tv.data.SplitSound
import uk.berrie.tv.data.T

// The "Split screen" settings (from the player and in Settings; per profile): the layouts as small pictures, the
// corner of picture-in-picture, the backdrop in the free space (with previews) and who has the sound.

private val Sel = Color(0xFF4FC3F7)

@Composable
private fun Choice(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Column(Modifier.padding(4.dp).border(2.dp, if (focused) Color.White else if (selected) Sel else Color(0x33FFFFFF), RoundedCornerShape(10.dp))
        .clickable(interactionSource = src, indication = null, onClick = onClick).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) { content() }
}

/** The two places of [layout] drawn in a 16:9 frame (the first light, the second blue). */
@Composable
fun LayoutThumb(layout: SplitLayout, corner: SplitCorner, w: Int = 96) {
    val h = w * 9 / 16
    Box(Modifier.size(w.dp, h.dp).background(Color(0xFF202838), RoundedCornerShape(4.dp))) {
        val (a, b) = SplitLogic.places(layout, corner)
        listOf(a to Color(0xFFB0BEC5), b to Sel).forEach { (p, c) ->
            Box(Modifier.offset((p.x * w).dp, (p.y * h).dp).size((p.w * w).dp, (p.h * h).dp).padding(1.dp).background(c, RoundedCornerShape(2.dp)))
        }
    }
}

/** A small picture of a backdrop. */
@Composable
fun BackdropThumb(b: Backdrop, w: Int = 96) {
    val h = w * 9 / 16
    val mod = Modifier.size(w.dp, h.dp)
    when (b) {
        Backdrop.BLACK -> Box(mod.background(Color.Black, RoundedCornerShape(4.dp)))
        Backdrop.THEME -> Box(mod.background(Brush.linearGradient(listOf(Color(0xFF1B2A4A), Color(0xFF5B2B5F))), RoundedCornerShape(4.dp)))
        Backdrop.BLUR -> Box(mod.background(Brush.radialGradient(listOf(Color(0xFF4F6F5F), Color(0xFF1A2420))), RoundedCornerShape(4.dp)))
        Backdrop.CLUBS -> Row(mod) {
            Box(Modifier.weight(1f).size(1.dp, h.dp).background(Color(0xFFD32F2F)))
            Box(Modifier.weight(1f).size(1.dp, h.dp).background(Color(0xFFFFFFFF)))
        }
        Backdrop.SCOREBOARD -> Box(mod.background(Color(0xFF101828), RoundedCornerShape(4.dp)), contentAlignment = Alignment.BottomCenter) {
            Text("PSV 1–0 AJA", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Backdrop.INFO -> Box(mod.background(Color(0xFF101828), RoundedCornerShape(4.dp)), contentAlignment = Alignment.BottomStart) {
            Text("⚽ 39'  · 1. PSV 40", color = Color.White, fontSize = 8.sp)
        }
    }
}

/** The settings themselves; [onChange] gets the new prefs (saved per profile by the caller). */
@Composable
fun SplitSettings(p: SplitPrefs, onChange: (SplitPrefs) -> Unit, modifier: Modifier = Modifier, textColor: Color = Color.White) {
    val layout = SplitLayout.of(p.layout)
    val corner = SplitCorner.of(p.corner)
    @Composable fun Head(t: String) = Text(t, color = textColor, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
    Column(modifier.verticalScroll(rememberScrollState())) {
        Head(T("Layout"))
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            SplitLayout.entries.forEach { l ->
                Choice(l == layout, { onChange(p.copy(layout = l.key)) }) {
                    LayoutThumb(l, corner)
                    Text(l.label, color = textColor, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        if (layout == SplitLayout.PIP) {
            Head(T("Corner"))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                SplitCorner.entries.forEach { c ->
                    Choice(c == corner, { onChange(p.copy(corner = c.key)) }) {
                        LayoutThumb(SplitLayout.PIP, c, 72)
                        Text(c.label, color = textColor, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        Head(T("Backdrop"))
        Text(T("Fills the space the two pictures leave free"), color = textColor.copy(alpha = .7f), fontSize = 12.sp)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Backdrop.entries.forEach { b ->
                Choice(b.key == p.backdrop, { onChange(p.copy(backdrop = b.key)) }) {
                    BackdropThumb(b)
                    Text(b.label, color = textColor, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        Head(T("Sound"))
        Row {
            SplitSound.entries.forEach { s ->
                Choice(s.key == p.sound, { onChange(p.copy(sound = s.key)) }) { Text(s.label, color = textColor) }
            }
        }
        if (SplitSound.of(p.sound) == SplitSound.BOTH) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(T("The other screen: %s", "${p.other} %"), color = textColor, modifier = Modifier.width(200.dp))
            Choice(false, { onChange(p.copy(other = (p.other - 10).coerceAtLeast(SplitLogic.MIN_OTHER))) }) { Text("−", color = textColor) }
            Choice(false, { onChange(p.copy(other = (p.other + 10).coerceAtMost(SplitLogic.MAX_OTHER))) }) { Text("+", color = textColor) }
        }
    }
}
