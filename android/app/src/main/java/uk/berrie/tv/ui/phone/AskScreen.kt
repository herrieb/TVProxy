package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.T
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.AskEntry
import uk.berrie.tv.data.Assistant
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.ui.common.AskActions

/**
 * Ask Berrie (POST /assistant): a question typed or spoken, the answer, and buttons for what Berrie offers
 * (record, remind, play). Nothing is recorded or played until a button is pressed. The conversation is kept
 * per profile; opening the screen with one first asks "Continue" or "Start new".
 */
@Composable
fun AskScreen(state: AppState, back: () -> Unit) {
    val log by state.askLog.collectAsState()
    val chosen by state.askChosen.collectAsState()
    val profile by state.profile.collectAsState()
    val lang by state.lang.collectAsState()
    var text by rememberSaveable { mutableStateOf("") }
    var opened by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf<SeriesShow?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LaunchedEffect(profile?.id) { state.askOpen(); opened = true }

    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull { it.isNotBlank() }?.let { state.askBerrie(it) }
    }
    fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, I18n.speechTag(lang))
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, I18n.speechTag(lang))
            .putExtra(RecognizerIntent.EXTRA_PROMPT, T("Ask Berrie"))
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try { voice.launch(i) } catch (e: ActivityNotFoundException) {
            state.say(T("This phone has no speech recognition (Google app or another voice input is needed)"))
        }
    }
    fun go() {
        val q = text.trim()
        if (q.isEmpty()) return
        text = ""
        state.askBerrie(q)
    }

    show?.let { s -> ShowPage(state, s) { show = null }; androidx.activity.compose.BackHandler { show = null }; return }
    Column(Modifier.fillMaxSize()) {
        AppBar(T("Ask Berrie"), navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } })
        if (!opened) return@Column
        if (Assistant.mustChoose(log, chosen)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { go() }),
            trailingIcon = { IconButton(onClick = { listen() }) { Icon(Icons.Filled.Mic, T("Ask by voice"), tint = MaterialTheme.colorScheme.primary) } },
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { go() }, enabled = text.isNotBlank()) { Text(T("Ask")) }
            if (log.isNotEmpty()) OutlinedButton(onClick = { state.askNew(); text = "" }) { Text(T("✚ New")) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (log.isEmpty()) item(key = "intro") {
                Text(T("Berrie looks things up in the guide, films, series, radio and recordings. Nothing is recorded or played until you press its button."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // newest first, as on the TV
            items(log.reversed()) { e ->
                Entry(e) { a ->
                    scope.launch {
                        AskActions.press(ctx, state, a) { id ->
                            val s = state.series.value?.items?.firstOrNull { it.id == id }
                            if (s != null) show = s else state.say(T("This series is not in the list"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Entry(e: AskEntry, press: (uk.berrie.tv.data.AskAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            val label = AskActions.label(a) ?: return@forEach
            if (a.kind == "play") Button(onClick = { press(a) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
            else OutlinedButton(onClick = { press(a) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
        }
    }
}
