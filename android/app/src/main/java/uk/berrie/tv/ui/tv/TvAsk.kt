package uk.berrie.tv.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import uk.berrie.tv.data.T
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Assistant
import uk.berrie.tv.ui.common.AskActions
import uk.berrie.tv.ui.common.Palette

/**
 * Ask Berrie on the TV (webOS askView): a big field, Ask, the conversation (newest first) and buttons for
 * what Berrie offers. Nothing is recorded or played until a button is pressed. Kept per profile: with an
 * earlier conversation, first "Continue" or "Start new".
 */
@Composable
internal fun TvAskTab(state: AppState, open: (TvPage) -> Unit) {
    val log by state.askLog.collectAsState()
    val chosen by state.askChosen.collectAsState()
    val profile by state.profile.collectAsState()
    var text by rememberSaveable { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LaunchedEffect(profile?.id) { state.askOpen(); opened = true }
    if (!opened) return
    fun go() {
        val q = text.trim()
        if (q.isEmpty()) return
        text = ""
        state.askBerrie(q)
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
        if (Assistant.mustChoose(log, chosen)) {
            item(key = "last") { Text(Assistant.lastQuestion(log), color = Palette.muted, fontSize = 20.sp, modifier = Modifier.padding(bottom = 12.dp)) }
            item(key = "choose") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton(TvStyle.Primary, { state.askContinue() }) { Text(T("▶ Continue the conversation")) }
                    TvButton(TvStyle.Secondary, { state.askNew(); text = "" }) { Text(T("✚ Start a new conversation")) }
                }
            }
            return@LazyColumn
        }
        item(key = "field") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.width(900.dp),
                    textStyle = TextStyle(fontSize = 28.sp, color = Palette.text),
                    placeholder = { androidx.compose.material3.Text(T("“What is on tonight for the kids?” · “Record PSV”"), fontSize = 24.sp) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { go() }),
                )
                TvButton(TvStyle.Primary, { go() }) { Text(T("Ask")) }
                if (log.isNotEmpty()) TvButton(TvStyle.Secondary, { state.askNew(); text = "" }) { Text(T("✚ New")) }
            }
        }
        if (log.isEmpty()) item(key = "intro") {
            Text(T("Berrie looks things up in the guide, films, series, radio and recordings. Nothing is recorded or played until you press its button."),
                color = Palette.muted)
        }
        items(log.reversed()) { e ->
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(e.q, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                when {
                    e.busy -> Text(T("Berrie is thinking…"), color = Palette.muted, fontSize = 20.sp)
                    e.error.isNotBlank() -> Text(e.error, color = Palette.red, fontSize = 20.sp)
                    else -> Text(e.reply.ifBlank { "…" }, fontSize = 20.sp)
                }
                val buttons = e.actions.mapNotNull { a -> AskActions.label(a)?.let { a to it } }
                if (buttons.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(buttons) { (a, label) ->
                        TvButton(if (a.kind == "play") TvStyle.Primary else TvStyle.Secondary, {
                            scope.launch { AskActions.press(ctx, state, a) { id -> open(TvPage.ShowP(id)) } }
                        }) { Text(label, maxLines = 1) }
                    }
                }
            }
        }
    }
}
