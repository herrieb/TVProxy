package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.T
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uk.berrie.tv.appState
import uk.berrie.tv.data.CastDevice
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.CastLogic
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.Voice
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.CastPlay
import uk.berrie.tv.ui.common.Fmt

/**
 * "Ask TV" (§11): the phone listens (the device's speech recognizer, no microphone permission),
 * cleans what was said ([Voice.parse]), searches everything and plays the best hit ([Voice.choose])
 * on the TV ([Voice.where]) after 5 s with Undo, or here on the phone.
 */
class VoiceActivity : ComponentActivity() {
    private val app by lazy { appState }

    private sealed interface Stage {
        data object Listening : Stage
        data class Working(val text: String) : Stage
        data class Pick(val ask: Voice.Ask, val hits: List<Voice.Hit>) : Stage
        data class Where(val hit: Voice.Hit, val item: CastItem, val pos: Double, val devices: List<CastDevice>) : Stage
        data class Countdown(val hit: Voice.Hit, val item: CastItem, val pos: Double, val device: CastDevice?, val left: Int) : Stage
        data class Message(val text: String) : Stage
    }

    private var stage by mutableStateOf<Stage>(Stage.Listening)
    /** What was said last: the "Ask Berrie" button sends it to Berrie as a question. */
    private var said by mutableStateOf("")
    private var countdown: Job? = null

    private val recognizer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull { it.isNotBlank() }
        if (text == null) finish() else heard(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { Screen() } }
        if (savedInstanceState == null) listen()
    }

    private fun listen() {
        countdown?.cancel()
        stage = Stage.Listening
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, I18n.speechTag())
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, I18n.speechTag())
            .putExtra(RecognizerIntent.EXTRA_PROMPT, T("What do you want to watch?"))
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            recognizer.launch(i)
        } catch (e: ActivityNotFoundException) {
            stage = Stage.Message(T("This phone has no speech recognition (Google app or another voice input is needed)"))
        }
    }

    /** The words go to Ask Berrie (the app opens on it, the question asked there). */
    private fun askBerrie(text: String) {
        countdown?.cancel()
        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("tvproxy://ask?q=" + android.net.Uri.encode(text.trim())),
            this, PhoneActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    /** What was said → search → the best hit (or a short list). */
    private fun heard(text: String) {
        said = text.trim()
        stage = Stage.Working("“$text”")
        lifecycleScope.launch {
            withTimeoutOrNull(10_000) { app.session.first { it !is SessionState.Loading } }
            if (app.session.value !is SessionState.SignedIn || app.api == null) { stage = Stage.Message(T("Sign in to Berrie TV first")); return@launch }
            val ask = Voice.parse(text)
            if (ask.query.length < 2) { stage = Stage.Message(T("Did not understand “%s”", text)); return@launch }
            stage = Stage.Working(T("Searching “%s”…", ask.query))
            val r = app.attempt { it.searchAll(ask.query) }
            val result = r.getOrNull() ?: run { stage = Stage.Message(r.exceptionOrNull()?.message?.let { T(it) } ?: T("Search did not work")); return@launch }
            when (val c = Voice.choose(result, ask.query, Fmt.now())) {
                Voice.Choice.None -> stage = Stage.Message(T("Nothing found for “%s”", ask.query))
                is Voice.Choice.One -> chosen(ask, c.hit)
                is Voice.Choice.Pick -> stage = Stage.Pick(ask, c.hits)
            }
        }
    }

    /** The hit is known: where to play it. */
    private fun chosen(ask: Voice.Ask, hit: Voice.Hit) {
        lifecycleScope.launch {
            var pos = 0.0
            val upNext = (hit as? Voice.Hit.Show)?.let { h -> app.series.value?.items?.firstOrNull { it.id == h.s.id } }?.let { Voice.upNext(it) }
            if (upNext != null) pos = uk.berrie.tv.data.Series.resumeAt(upNext) ?: 0.0
            (hit as? Voice.Hit.Film)?.let { h ->
                app.films.value?.items?.firstOrNull { it.id == h.f.id || (h.f.vod != null && it.vod == h.f.vod) }
                    ?.let { pos = uk.berrie.tv.data.Films.resumeAt(it) ?: 0.0 }
            }
            val item = Voice.item(hit, upNext) ?: run { stage = Stage.Message(T("“%s” has no episode to play here", hit.label)); return@launch }
            if (ask.target == Voice.Target.HERE) { start(hit, item, pos, null); return@launch }
            stage = Stage.Working(T("Looking for the TV…"))
            when (val w = Voice.where(ask.target, app.castDevices(), app.settings.value.lastCastDevice)) {
                Voice.Where.Here -> start(hit, item, pos, null)
                is Voice.Where.Device -> start(hit, item, pos, w.device)
                is Voice.Where.Ask -> stage = Stage.Where(hit, item, pos, w.devices)
            }
        }
    }

    /** "Playing X on Y" with Undo for 5 s, then it is sent (or played here). */
    private fun start(hit: Voice.Hit, item: CastItem, pos: Double, device: CastDevice?) {
        countdown?.cancel()
        countdown = lifecycleScope.launch {
            for (left in Voice.UNDO_S downTo 1) {
                stage = Stage.Countdown(hit, item, pos, device, left)
                delay(1000)
            }
            go(hit, item, pos, device)
        }
    }

    private suspend fun go(hit: Voice.Hit, item: CastItem, pos: Double, device: CastDevice?) {
        if (device == null) {
            val ok = runCatching { CastPlay.start(this, app, item, pos) }.getOrDefault(false)
            Toast.makeText(applicationContext, if (ok) T("Playing %s", hit.label) else T("Cannot play “%s” here", hit.label), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        stage = Stage.Working(T("Sending to %s…", device.name))
        Toast.makeText(applicationContext, app.castTo(device, item, pos), Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        countdown?.cancel()
        super.onDestroy()
    }

    @Composable
    private fun Screen() {
        Box(Modifier.fillMaxSize().clickable(enabled = stage !is Stage.Countdown) { finish() }, contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp,
                modifier = Modifier.padding(24.dp).widthIn(max = 420.dp).fillMaxWidth().clickable(enabled = false) {}) {
                Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Mic, null, tint = MaterialTheme.colorScheme.primary)
                        Text("  " + T("Ask TV"), style = MaterialTheme.typography.titleMedium)
                    }
                    when (val s = stage) {
                        Stage.Listening -> Text(T("Listening…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        is Stage.Working -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("  ${s.text}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        is Stage.Message -> {
                            Text(s.text)
                            Buttons { TextButton(onClick = { finish() }) { Text(T("Close")) }; Button(onClick = { listen() }) { Text(T("Try again")) } }
                            AskBerrieButton()
                        }
                        is Stage.Pick -> {
                            Text(T("Which one?"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            s.hits.forEach { h -> Choice(h.label, Icons.Filled.Tv) { chosen(s.ask, h) } }
                            Buttons { TextButton(onClick = { finish() }) { Text(T("Cancel")) }; TextButton(onClick = { listen() }) { Text(T("Say it again")) } }
                            AskBerrieButton()
                        }
                        is Stage.Where -> {
                            Text(T("Where should “%s” play?", s.hit.label), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (s.devices.isEmpty()) Text(T("No TV has the app open right now."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            s.devices.forEach { d ->
                                Choice(d.name.ifBlank { CastLogic.kindLabel(d.kind) } + " · " + CastLogic.kindLabel(d.kind), Icons.Filled.Tv) { start(s.hit, s.item, s.pos, d) }
                            }
                            Choice(T("This phone"), Icons.Filled.PhoneAndroid) { start(s.hit, s.item, s.pos, null) }
                            Buttons { TextButton(onClick = { finish() }) { Text(T("Cancel")) } }
                        }
                        is Stage.Countdown -> {
                            Text(Voice.playing(s.hit, s.device?.name?.ifBlank { null } ?: if (s.device == null) T("this phone") else T("the TV")),
                                style = MaterialTheme.typography.titleMedium)
                            Text(T("in %s s", s.left), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Buttons {
                                OutlinedButton(onClick = { countdown?.cancel(); finish() }) { Text(T("Undo")) }
                                Button(onClick = { countdown?.cancel(); lifecycleScope.launch { go(s.hit, s.item, s.pos, s.device) } }) { Text(T("Now")) }
                            }
                            AskBerrieButton()
                        }
                    }
                }
            }
        }
    }

    /** "Ask Berrie" with what was said: a question for Berrie instead of a search. */
    @Composable
    private fun AskBerrieButton() {
        if (said.isBlank()) return
        OutlinedButton(onClick = { askBerrie(said) }, modifier = Modifier.fillMaxWidth()) {
            Text(T("Ask Berrie: “%s”", said), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }

    @Composable
    private fun Buttons(content: @Composable () -> Unit) =
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { content() }

    @Composable
    private fun Choice(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
        ListItem(
            leadingContent = { Icon(icon, null) },
            headlineContent = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable(onClick = onClick),
        )
    }
}
