package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AdultItem
import uk.berrie.tv.data.AdultPin
import uk.berrie.tv.data.AppState

// The locked Adult section (phone: More → Adult, TV: a tab), shown only when GET /adult says it is
// available. The PIN gives a key (POST /adult/unlock) that is kept in memory for this app session.

/** What the Adult screen shows: the category, its videos (or the search results). */
@Stable
class AdultBrowser(private val state: AppState) {
    var category by mutableStateOf<String?>(null)
    var items by mutableStateOf<List<AdultItem>?>(null)
    var query by mutableStateOf("")
    var busy by mutableStateOf(false)
    /** The items are search results (not the category). */
    private var searching = false

    suspend fun load(cat: String) {
        category = cat; items = null; searching = false
        items = state.guard { it.adultItems(cat) }?.items ?: emptyList()
    }

    /** Search from 2 letters; shorter: the category again. */
    suspend fun search(q: String) {
        if (q.trim().length < 2) { if (searching) category?.let { load(it) }; return }
        searching = true
        items = state.guard { it.adultSearch(q.trim()) }?.items ?: emptyList()
    }

    /** Fills the category with videos again (it takes a while on the server). */
    suspend fun refresh() {
        val cat = category ?: return
        busy = true
        val r = state.guard { it.adultRefresh(cat) }
        busy = false
        r?.let { state.say(T("%s videos", it.videos) + if (it.failed.isNotEmpty()) T(" · failed: %s", it.failed.joinToString()) else "") }
        load(cat)
    }
}

/** Searches as you type (a little after the last key). */
@Composable
fun AdultSearchEffect(b: AdultBrowser) {
    LaunchedEffect(b.query) {
        if (b.category == null) return@LaunchedEffect
        delay(400)
        b.search(b.query)
    }
}

/** A PIN pad: [AdultPin.LENGTH] digits, then [onPin]; [error] under the dots. */
@Composable
fun PinDialog(title: String, error: String?, onPin: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember(title) { mutableStateOf("") }
    val first = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text((0 until AdultPin.LENGTH).joinToString("  ") { if (it < pin.length) "●" else "○" }, fontSize = 28.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 8.dp)) }
                val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "✓"))
                keys.forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                        row.forEach { k ->
                            FilledTonalButton(
                                onClick = {
                                    when (k) {
                                        "⌫" -> pin = pin.dropLast(1)
                                        "✓" -> if (AdultPin.valid(pin)) { onPin(pin); pin = "" }
                                        else -> if (pin.length < AdultPin.LENGTH) {
                                            pin += k
                                            if (pin.length == AdultPin.LENGTH) { val p = pin; pin = ""; onPin(p) }
                                        }
                                    }
                                },
                                modifier = Modifier.width(72.dp).let { if (r == 0 && k == "1") it.focusRequester(first) else it },
                            ) { Text(k, fontSize = 20.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(T("Cancel")) } },
    )
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

/** Unlock with the PIN; [onUnlocked] once the key is there. */
@Composable
fun UnlockDialog(state: AppState, onUnlocked: () -> Unit, onDismiss: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    PinDialog(T("🔒 Adult · enter the PIN"), error, onPin = { pin ->
        scope.launch {
            val e = state.unlockAdult(pin)
            if (e == null) onUnlocked() else error = e
        }
    }, onDismiss = onDismiss)
}

/** Change PIN: the current one, the new one, the new one again (POST /adult/pin). */
@Composable
fun ChangePinDialog(state: AppState, onDismiss: () -> Unit) {
    var step by remember { mutableStateOf(0) }
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val title = when (step) { 0 -> T("Current PIN"); 1 -> T("New PIN"); else -> T("New PIN again") }
    PinDialog(title, error, onPin = { pin ->
        when (step) {
            0 -> { old = pin; step = 1; error = null }
            1 -> { new = pin; step = 2; error = null }
            else -> {
                val problem = AdultPin.changeProblem(old, new, pin)
                if (problem != null) { error = problem; step = 1; return@PinDialog }
                scope.launch {
                    state.attempt { it.adultChangePin(old, new) }.fold(
                        { state.say(T("The PIN is changed")); onDismiss() },
                        { error = it.message; step = 0 },
                    )
                }
            }
        }
    }, onDismiss = onDismiss)
}
