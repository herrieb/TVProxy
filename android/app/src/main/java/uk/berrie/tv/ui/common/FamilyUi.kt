package uk.berrie.tv.ui.common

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.FamilyAsk
import uk.berrie.tv.data.Profile

// Family profiles on the phone and on Android TV (webOS profilePicker, profileDialog, parentPin, withPin,
// timeUp, moreTime): the dialogs, shown by FamilyDialogs at the root of the app's screen.

/** One option of a choice row (a FilterChip on the phone, TvChoice on Android TV). */
typealias ChoiceButton = @Composable (selected: Boolean, label: String, onClick: () -> Unit) -> Unit

val PhoneChoice: ChoiceButton = { sel, label, click -> FilterChip(selected = sel, onClick = click, label = { Text(label) }) }

/**
 * Every family dialog: "Who's watching?", editing a profile, the parent PIN ([AppState.familyAsk]) and
 * "Time's up for today" ([AppState.timeUp]). Once per activity, at its root.
 */
@Composable
fun FamilyDialogs(state: AppState, choice: ChoiceButton = PhoneChoice) {
    val ask by state.familyAsk.collectAsState()
    val timeUp by state.timeUp.collectAsState()
    when (val a = ask) {
        FamilyAsk.Who -> WhoDialog(state) { state.ask(null) }
        is FamilyAsk.Edit -> ProfileDialog(state, a.p, a.kind, choice) { state.ask(null) }
        FamilyAsk.ParentPin -> ParentPinDialog(state) { state.ask(null) }
        null -> {}
    }
    if (timeUp) TimeUpDialog(state, choice)
}

/**
 * Asks the parent PIN (when one is set) and checks it on the server, then [onOk] with it ("" without a PIN).
 * webOS withPin.
 */
@Composable
fun ParentPinGate(state: AppState, title: String, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    val pinSet = state.profiles.collectAsState().value?.pinSet == true
    if (!pinSet) { LaunchedEffect(Unit) { onOk("") }; return }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    PinDialog(title, error, onPin = { pin ->
        scope.launch {
            val e = state.checkParentPin(pin)
            if (e == null) onOk(pin) else error = e
        }
    }, onDismiss = onDismiss)
}

/** A profile's face and name; a light border when focused (Android TV) or chosen. */
@Composable
fun ProfileTile(p: Profile, current: Boolean, focus: FocusRequester? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val edge = when { focused -> Palette.cyan; current -> MaterialTheme.colorScheme.primary; else -> Color.Transparent }
    Column(
        Modifier.width(112.dp)
            .let { if (focus != null) it.focusRequester(focus) else it }
            .onFocusChanged { focused = it.isFocused }
            .border(BorderStroke(3.dp, edge), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(64.dp).background(if (p.kid) Color(0xFFFFB74D) else MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(Family.face(p), fontSize = 28.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

/**
 * The profiles to choose from; leaving a kids profile needs the parent PIN (when one is set). [onDone]
 * after a choice (or choosing the profile already watching). Used in "Who's watching?" and on the TV's tab.
 */
@Composable
fun ProfilePicker(state: AppState, autoFocus: Boolean = true, onDone: () -> Unit = {}) {
    val list by state.profiles.collectAsState()
    val chosen by state.profile.collectAsState()
    val items = list?.items.orEmpty()
    val cur = chosen?.id ?: 0L
    var leaving by remember { mutableStateOf<Profile?>(null) }
    val focus = remember { FocusRequester() }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { p ->
            ProfileTile(p, p.id == cur, if (p.id == cur) focus else null) {
                when {
                    p.id == cur -> onDone()
                    Family.pinToLeave(chosen, list?.pinSet == true) -> leaving = p
                    else -> { state.applyProfile(p); onDone() }
                }
            }
        }
    }
    LaunchedEffect(items.size) { if (autoFocus && items.isNotEmpty()) runCatching { focus.requestFocus() } }
    leaving?.let { p ->
        ParentPinGate(state, Family.Text.leave(chosen?.name ?: ""), onOk = {
            leaving = null; state.applyProfile(p); onDone()
        }, onDismiss = { leaving = null })
    }
}

@Composable
private fun WhoDialog(state: AppState, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(Family.Text.WHO) },
        text = { ProfilePicker(state, onDone = onClose) },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onClose) { Text(Family.Text.CANCEL) } },
    )
}

/** Add ([p] null, of [kind]) or edit a profile; the main profile (id 0) has only a name and a language. Saving needs the parent PIN. */
@Composable
private fun ProfileDialog(state: AppState, p: Profile?, kind0: String, choice: ChoiceButton, onClose: () -> Unit) {
    val kind = p?.kind ?: kind0
    val main = p?.main == true
    var name by remember { mutableStateOf(p?.name ?: "") }
    var lang by remember { mutableStateOf(p?.lang?.ifBlank { null } ?: state.lang.value) }
    var age by remember { mutableIntStateOf(p?.maxAge?.takeIf { it > 0 } ?: 6) }
    var minutes by remember { mutableIntStateOf(p?.minutesPerDay ?: 0) }
    var error by remember { mutableStateOf<String?>(null) }
    // after Save / Delete: the parent PIN first
    var pinFor by remember { mutableStateOf<String?>(null) }      // "save" | "delete"
    val focus = remember { FocusRequester() }

    pinFor?.let { what ->
        ParentPinGate(state, if (what == "delete") Family.Text.delete(p?.name ?: "") else Family.Text.CHANGES_NEED_PIN, onOk = { pin ->
            pinFor = null
            state.launch {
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!main) Text(if (kind == "kid") Family.Text.KID_ABOUT else Family.Text.PERSON_ABOUT, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(30) }, label = { Text(Family.Text.NAME) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth().focusRequester(focus))
                Text(Family.Text.LANGUAGE, style = MaterialTheme.typography.labelLarge)
                ChoiceRow { Family.LANGS.forEach { (k, label) -> choice(lang == k, label) { lang = k } } }
                if (kind == "kid" && !main) {
                    Text(Family.Text.AGE, style = MaterialTheme.typography.labelLarge)
                    ChoiceRow { Family.AGES.forEach { a -> choice(age == a, Family.Text.age(a)) { age = a } } }
                    Text(Family.Text.TV_A_DAY, style = MaterialTheme.typography.labelLarge)
                    ChoiceRow { Family.MINUTES.forEach { m -> choice(minutes == m, Family.Text.minutes(m)) { minutes = m } } }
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

@Composable
private fun ChoiceRow(content: @Composable () -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }

/** Set or change the parent PIN: the current one (when set), the new one twice (webOS parentPin). */
@Composable
private fun ParentPinDialog(state: AppState, onClose: () -> Unit) {
    val pinSet = state.profiles.collectAsState().value?.pinSet == true
    var step by remember { mutableIntStateOf(if (pinSet) 0 else 1) }
    var old by remember { mutableStateOf("") }
    var first by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val title = when (step) { 0 -> Family.Text.CURRENT_PIN; 1 -> Family.Text.NEW_PIN; else -> Family.Text.NEW_PIN_AGAIN }
    PinDialog(title, error, onPin = { pin ->
        when (step) {
            0 -> { old = pin; step = 1; error = null }
            1 -> { first = pin; step = 2; error = null }
            else -> if (pin != first) { error = Family.Text.NOT_THE_SAME; step = 1 } else state.launch {
                val e = state.setParentPin(pin, old)
                if (e == null) onClose() else { error = e; step = if (pinSet) 0 else 1 }
            }
        }
    }, onDismiss = onClose)
}

/** "Time's up for today"; more time (15, 30 or 60 minutes) with the parent PIN (webOS timeUp, moreTime). */
@Composable
private fun TimeUpDialog(state: AppState, choice: ChoiceButton) {
    var stage by remember { mutableStateOf("told") }        // told | minutes | pin
    var minutes by remember { mutableIntStateOf(30) }
    var error by remember { mutableStateOf<String?>(null) }
    val pinSet = state.profiles.collectAsState().value?.pinSet == true
    val scope = rememberCoroutineScope()
    val p = state.currentProfile()
    val focus = remember { FocusRequester() }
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (stage == "minutes") ChoiceRow { Family.EXTRA_MINUTES.forEach { m -> choice(minutes == m, Family.Text.extra(m)) { minutes = m } } }
                    else Text(Family.Text.timeUpText(p.name, p.minutesPerDay))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                if (stage == "minutes") Button(onClick = { error = null; stage = "pin" }) { Text(Family.Text.OK) }
                else Button(modifier = Modifier.focusRequester(focus), onClick = { state.closeTimeUp() }) { Text(Family.Text.OK) }
            },
            dismissButton = {
                if (stage == "minutes") TextButton(onClick = { stage = "told" }) { Text(Family.Text.CANCEL) }
                else TextButton(onClick = { stage = "minutes" }) { Text(Family.Text.MORE_TIME) }
            },
        )
    }
    LaunchedEffect(stage) { if (stage == "told") runCatching { focus.requestFocus() } }
}
