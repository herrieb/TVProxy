package uk.berrie.tv.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AskAction
import uk.berrie.tv.data.AskEntry
import uk.berrie.tv.data.Assistant
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.Fmt

/**
 * Ask Berrie (POST /assistant): a question typed in the big field (Enter asks), the answer, and buttons for what
 * Berrie offers (record, remind, play). Nothing is recorded or played until a button is pressed. The conversation
 * is kept per profile; opening the screen with one first asks "Continue" or "Start new" (webOS askView).
 */
@Composable
fun AskScreen(state: DesktopState) {
    var text by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf<SeriesShow?>(null) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(state.profileId) { state.askOpen(); opened = true }
    val log = state.askLog
    val choose = Assistant.mustChoose(log, state.askChosen)
    LaunchedEffect(opened, choose, show) { if (opened && !choose && show == null) runCatching { focus.requestFocus() } }

    fun go() {
        val q = text.trim()
        if (q.isEmpty()) return
        text = ""
        state.askBerrie(q)
    }

    show?.let { s -> ShowPage(state, s) { show = null }; return }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Ask Berrie")) {
            if (!choose && log.isNotEmpty()) OutlinedButton(onClick = { state.askNew(); text = "" }) { Text(T("✚ New")) }
        }
        if (!opened) return@Column
        Column(Modifier.padding(horizontal = 24.dp).widthIn(max = 900.dp)) {
            if (choose) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(Assistant.lastQuestion(log), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { state.askContinue() }, modifier = Modifier.fillMaxWidth()) { Text(T("▶ Continue the conversation")) }
                    OutlinedButton(onClick = { state.askNew(); text = "" }, modifier = Modifier.fillMaxWidth()) { Text(T("✚ Start a new conversation")) }
                }
                return@Column
            }
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                textStyle = TextStyle(fontSize = 22.sp),
                placeholder = { Text(T("“What is on tonight for the kids?” · “Record PSV”"), fontSize = 18.sp) },
                minLines = 2, maxLines = 4,
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                    // Enter asks; Shift+Enter is a new line
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed) { go(); true } else false
                },
            )
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { go() }, enabled = text.isNotBlank()) { Text(T("Ask")) }
            }
        }
        if (choose) return@Column
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (log.isEmpty()) item(key = "intro") {
                Text(T("Berrie looks things up in the guide, films, series, radio and recordings. Nothing is recorded or played until you press its button."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(max = 900.dp))
            }
            // newest first, as on the TV
            items(log.reversed()) { e ->
                Entry(e) { a -> scope.launch { state.askPress(a) { show = it } } }
            }
        }
    }
}

@Composable
private fun Entry(e: AskEntry, press: (AskAction) -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.widthIn(max = 900.dp).fillMaxWidth().glass(shape).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(e.q, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        when {
            e.busy -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("  " + T("Berrie is thinking…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            e.error.isNotBlank() -> Text(e.error, color = MaterialTheme.colorScheme.error)
            else -> Text(e.reply.ifBlank { "…" }, style = MaterialTheme.typography.bodyLarge)
        }
        e.actions.forEach { a ->
            val label = Assistant.label(a) { Fmt.dayTime(it) } ?: return@forEach
            if (a.kind == "play") Button(onClick = { press(a) }) { Text(label) }
            else OutlinedButton(onClick = { press(a) }) { Text(label) }
        }
    }
}
