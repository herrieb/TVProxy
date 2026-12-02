package uk.berrie.tv.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import uk.berrie.tv.player.RadioPlayer

/**
 * The synced lyrics of the song at the moment playing (rewound too): the line sung now highlighted between the ones
 * before and after it; without times the words scroll along the song; else a note ("No lyrics found for …").
 * Used by the "Lyrics" visualizer on Android TV and the lyrics sheet on the phone (webOS tickLyrics).
 */
@Composable
fun LyricsView(
    modifier: Modifier = Modifier,
    size: TextUnit,
    now: Color,
    other: Color,
    before: Int = 2,
    after: Int = 3,
) {
    var shown by remember { mutableStateOf(RadioPlayer.lyricsShown(before, after)) }
    LaunchedEffect(before, after) {
        while (true) {
            val s = RadioPlayer.lyricsShown(before, after)
            if (s.key != shown.key) shown = s
            delay(250)
        }
    }
    val s = shown
    when {
        s.note != null -> Box(modifier, contentAlignment = Alignment.Center) {
            Text(s.note, color = other, fontSize = size * 0.8f, textAlign = TextAlign.Center)
        }
        s.plain != null -> {
            val scroll = rememberScrollState()
            LaunchedEffect(s.key) { scroll.animateScrollTo((s.frac * scroll.maxValue).toInt()) }
            Box(modifier.verticalScroll(scroll)) {
                Text(s.plain, color = other, fontSize = size * 0.8f, textAlign = TextAlign.Center,
                    lineHeight = size * 1.25f, modifier = Modifier.fillMaxWidth())
            }
        }
        else -> Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            s.lines.forEachIndexed { i, line ->
                val cur = i == s.current
                Text(line.ifEmpty { " " }, color = if (cur) now else other, fontSize = if (cur) size * 1.15f else size,
                    fontWeight = if (cur) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center,
                    maxLines = 2, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            }
        }
    }
}
