package uk.berrie.tv.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.FamilyAsk
import uk.berrie.tv.data.Profile

// Family profiles (webOS profilePicker, profileDialog, parentPin, withPin, timeUp, moreTime; Android FamilyUi):
// the dialogs, shown by FamilyDialogs at the root of the window.

/** Every family dialog: "Who's watching?", editing a profile, the parent PIN and "Time's up for today". */
@Composable
fun FamilyDialogs(state: DesktopState) {
    when (val a = state.familyAsk) {
        FamilyAsk.Who -> WhoDialog(state) { state.ask(null) }
        is FamilyAsk.Edit -> ProfileDialog(state, a.p, a.kind) { state.ask(null) }
        FamilyAsk.ParentPin -> ParentPinDialog(state) { state.ask(null) }
        null -> {}
    }
    if (state.timeUp) TimeUpDialog(state)
}

/** Asks the parent PIN (when one is set) and checks it on the server, then [onOk] with it ("" without a PIN). webOS withPin. */
@Composable
fun ParentPinGate(state: DesktopState, title: String, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    if (state.profiles?.pinSet != true) { LaunchedEffect(Unit) { onOk("") }; return }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    PinDialog(title, error, onPin = { pin ->
        scope.launch {
            val e = state.checkParentPin(pin)
            if (e == null) onOk(pin) else error = e
        }
    }, onDismiss = onDismiss)
}

/** A profile's face and name; a border on the one watching. */
@Composable
fun ProfileTile(p: Profile, current: Boolean, onClick: () -> Unit) {
    val edge = if (current) MaterialTheme.colorScheme.primary else Color.Transparent
    Column(
        Modifier.width(112.dp).border(BorderStroke(3.dp, edge), RoundedCornerShape(16.dp))
            .tappable(RoundedCornerShape(16.dp), onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(64.dp).background(if (p.kid) Color(0xFFFFB74D) else MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(Family.face(p), fontSize = 28.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

/** The profiles to choose from; leaving a kids profile needs the parent PIN (when one is set). [onDone] after a choice. */
@Composable
fun ProfilePicker(state: DesktopState, onDone: () -> Unit = {}) {
    val list = state.profiles
    val chosen = state.profile
    val cur = chosen?.id ?: 0L
    var leaving by remember { mutableStateOf<Profile?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        list?.items.orEmpty().forEach { p ->
            ProfileTile(p, p.id == cur) {
                when {
                    p.id == cur -> onDone()
                    Family.pinToLeave(chosen, list?.pinSet == true) -> leaving = p
                    else -> { state.applyProfile(p); onDone() }
                }
            }
        }
    }
    leaving?.let { p ->
        ParentPinGate(state, Family.Text.leave(chosen?.name ?: ""), onOk = {
            leaving = null; state.applyProfile(p); onDone()
        }, onDismiss = { leaving = null })
    }
}

@Composable
private fun WhoDialog(state: DesktopState, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(Family.Text.WHO) },
        text = { Box(Modifier.widthIn(min = 360.dp, max = 720.dp)) { ProfilePicker(state, onDone = onClose) } },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onClose) { Text(Family.Text.CANCEL) } },
    )
}

@Composable
private fun Choices(options: List<Pair<Int, String>>, value: Int, onPick: (Int) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (k, label) -> FilterChip(selected = k == value, onClick = { onPick(k) }, label = { Text(label) }) }
    }

/** Add ([p] null, of [kind0]) or edit a profile; the main profile (id 0) has only a name and a language. Saving needs the parent PIN. */
@Composable
private fun ProfileDialog(state: DesktopState, p: Profile?, kind0: String, onClose: () -> Unit) {
    val kind = p?.kind ?: kind0
    val main = p?.main == true
    var name by remember { mutableStateOf(p?.name ?: "") }
    var lang by remember { mutableStateOf(p?.lang?.ifBlank { null } ?: state.lang) }
    var age by remember { mutableIntStateOf(p?.maxAge?.takeIf { it > 0 } ?: 6) }
    var minutes by remember { mutableIntStateOf(p?.minutesPerDay ?: 0) }
    var error by remember { mutableStateOf<String?>(null) }
    var pinFor by remember { mutableStateOf<String?>(null) }      // after Save / Delete: the parent PIN first ("save" | "delete")
    val focus = remember { FocusRequester() }

    pinFor?.let { what ->
        ParentPinGate(state, if (what == "delete") Family.Text.delete(p?.name ?: "") else Family.Text.CHANGES_NEED_PIN, onOk = { pin ->
            pinFor = null
            state.scope.launch {
                val e = if (what == "delete" && p != null) state.deleteProfile(p, pin)
                else state.saveProfile(p, Family.body(p, name, kind, age, minutes, lang, pin))
                if (e == null) onClose() else error = e
            }
        }, onDismiss = { pinFor = null })
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(p?.name ?: if (kind == "kid") Family.Text.NEW_KID else Family.Text.NEW_PERSON) },
        text = {
            Column(Modifier.widthIn(min = 420.dp, max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!main) Text(if (kind == "kid") Family.Text.KID_ABOUT else Family.Text.PERSON_ABOUT, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(30) }, label = { Text(Family.Text.NAME) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus))
                Text(Family.Text.LANGUAGE, style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Family.LANGS.forEach { (k, label) -> FilterChip(selected = lang == k, onClick = { lang = k }, label = { Text(label) }) }
                }
                if (kind == "kid" && !main) {
                    Text(Family.Text.AGE, style = MaterialTheme.typography.labelLarge)
                    Choices(Family.AGES.map { it to Family.Text.age(it) }, age) { age = it }
                    Text(Family.Text.TV_A_DAY, style = MaterialTheme.typography.labelLarge)
                    Choices(Family.MINUTES.map { it to Family.Text.minutes(it) }, minutes) { minutes = it }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { if (name.isBlank()) error = Family.Text.NAME_NEEDED else { error = null; pinFor = "save" } }) { Text(Family.Text.SAVE) }
        },
        dismissButton = {
            Row {
                if (p != null && !main) TextButton(onClick = { pinFor = "delete" }) { Text(Family.Text.DELETE, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onClose) { Text(Family.Text.CANCEL) }
            }
        },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** Set or change the parent PIN: the current one (when set), the new one twice (webOS parentPin). */
@Composable
private fun ParentPinDialog(state: DesktopState, onClose: () -> Unit) {
    val pinSet = state.profiles?.pinSet == true
    var step by remember { mutableIntStateOf(if (pinSet) 0 else 1) }
    var old by remember { mutableStateOf("") }
    var first by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val title = when (step) { 0 -> Family.Text.CURRENT_PIN; 1 -> Family.Text.NEW_PIN; else -> Family.Text.NEW_PIN_AGAIN }
    PinDialog(title, error, onPin = { pin ->
        when (step) {
            0 -> { old = pin; step = 1; error = null }
            1 -> { first = pin; step = 2; error = null }
            else -> if (pin != first) { error = Family.Text.NOT_THE_SAME; step = 1 } else state.scope.launch {
                val e = state.setParentPin(pin, old)
                if (e == null) onClose() else { error = e; step = if (pinSet) 0 else 1 }
            }
        }
    }, onDismiss = onClose)
}

/** "Time's up for today"; more time (15, 30 or 60 minutes) with the parent PIN (webOS timeUp, moreTime). */
@Composable
private fun TimeUpDialog(state: DesktopState) {
    var stage by remember { mutableStateOf("told") }        // told | minutes | pin
    var minutes by remember { mutableIntStateOf(30) }
    var error by remember { mutableStateOf<String?>(null) }
    val pinSet = state.profiles?.pinSet == true
    val scope = rememberCoroutineScope()
    val p = state.currentProfile()
    when (stage) {
        "pin" -> {
            if (pinSet) PinDialog(Family.Text.MORE_TIME_TITLE + " · " + Family.Text.extra(minutes), error, onPin = { pin ->
                scope.launch { error = state.moreTime(pin, minutes) }
            }, onDismiss = { stage = "told"; error = null })
            else LaunchedEffect(Unit) { error = state.moreTime("", minutes); if (error != null) stage = "minutes" }
        }
        else -> AlertDialog(
            onDismissRequest = { state.closeTimeUp() },
            title = { Text(if (stage == "minutes") Family.Text.MORE_TIME_TITLE else Family.Text.TIME_UP) },
            text = {
                Column(Modifier.widthIn(min = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (stage == "minutes") Choices(Family.EXTRA_MINUTES.map { it to Family.Text.extra(it) }, minutes) { minutes = it }
                    else Text(Family.Text.timeUpText(p.name, p.minutesPerDay))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                if (stage == "minutes") Button(onClick = { error = null; stage = "pin" }) { Text(Family.Text.OK) }
                else Button(onClick = { state.closeTimeUp() }) { Text(Family.Text.OK) }
            },
            dismissButton = {
                if (stage == "minutes") TextButton(onClick = { stage = "told" }) { Text(Family.Text.CANCEL) }
                else TextButton(onClick = { stage = "minutes" }) { Text(Family.Text.MORE_TIME) }
            },
        )
    }
}
