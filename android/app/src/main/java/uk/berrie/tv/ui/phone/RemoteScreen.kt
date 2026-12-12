package uk.berrie.tv.ui.phone

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.RemoteDevice
import uk.berrie.tv.data.RemoteLogic
import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass

// The phone as a remote control for a TV of the account (docs/API_DEC12.md E): More → Remote, and the button on Live TV.

/** The Remote screen: pick the TV, then a D-pad (or the touch area), the player keys, colours, digits and text. */
@Composable
fun RemoteScreen(state: AppState, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val last by state.lastRemoteDevice.collectAsState()
    var devices by remember { mutableStateOf<List<RemoteDevice>?>(null) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var touch by remember { mutableStateOf(false) }
    var digits by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var textSent by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    BackHandler(onBack = back)
    // the TVs online now, every 15 s while the screen is open
    LaunchedEffect(refresh) {
        while (true) {
            devices = state.remoteDevices()
            delay(RemoteLogic.DEVICES_EVERY_MS)
        }
    }
    val tv = devices?.let { ds -> RemoteLogic.pick(ds, chosen ?: last) }
    // the key areas keep their first lambda (pointerInput(Unit)): they read the TV through this
    val tvNow = rememberUpdatedState(tv)

    fun send(keys: List<String>, txt: String? = null) {
        val d = tvNow.value ?: return
        if (keys.isNotEmpty()) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        scope.launch {
            state.remoteSend(d, keys, txt)?.let { msg -> state.say(msg); refresh++ }
        }
    }
    val key: (String) -> Unit = { k -> send(listOf(k)) }
    // the text goes 400 ms after the last change (the TV's search follows), or at once with Send
    LaunchedEffect(text) {
        if (text == textSent) return@LaunchedEffect
        delay(RemoteLogic.TEXT_DEBOUNCE_MS)
        textSent = text; send(emptyList(), text)
    }

    Column(Modifier.fillMaxSize()) {
        AppBar(T("Remote"), navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } }) {
            IconButton(onClick = { refresh++ }) { Icon(Icons.Filled.Refresh, T("Refresh")) }
        }
        // which TV
        Box(Modifier.padding(horizontal = 16.dp)) {
            val label = when {
                devices == null -> T("Looking for TVs…")
                tv == null -> T("No TV with Berrie TV open")
                else -> "📺 " + RemoteLogic.label(tv)
            }
            TextButton(onClick = { if (!devices.isNullOrEmpty()) menu = true }) { Text(label + if ((devices?.size ?: 0) > 1) "  ▾" else "", style = MaterialTheme.typography.titleMedium) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                devices.orEmpty().forEach { d ->
                    DropdownMenuItem(text = { Text(RemoteLogic.label(d)) }, onClick = { chosen = d.deviceId; state.setLastRemoteDevice(d.deviceId); menu = false })
                }
            }
        }
        if (devices != null && tv == null) {
            Text(T("Open Berrie TV on the TV; it shows here within a minute."), color = Tone.muted, modifier = Modifier.padding(horizontal = 24.dp))
            return@Column
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            SingleChoiceSegmentedButtonRow(Modifier.padding(vertical = 6.dp)) {
                SegmentedButton(selected = !touch, onClick = { touch = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text(T("Buttons")) }
                SegmentedButton(selected = touch, onClick = { touch = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text(T("Touch area")) }
            }
            if (touch) TouchPad(key) else DPad(key)
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundKey(Icons.AutoMirrored.Filled.Undo, T("Back")) { key("back") }
                RoundKey(Icons.Filled.Home, T("Home")) { key("home") }
                RoundKey(Icons.Filled.Info, T("Info")) { key("info") }
                RoundKey(Icons.Filled.ViewList, T("Guide")) { key("guide") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundKey(Icons.Filled.FastRewind, T("Rewind")) { key("rewind") }
                RoundKey(Icons.Filled.PlayArrow, T("Play/Pause")) { key("play_pause") }
                RoundKey(Icons.Filled.Stop, T("Stop")) { key("stop") }
                RoundKey(Icons.Filled.FastForward, T("Forward")) { key("forward") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Rocker(T("CH"), { key("ch_up") }, { key("ch_down") })
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    RoundKey(Icons.AutoMirrored.Filled.VolumeOff, T("Mute")) { key("mute") }
                    TextButton(onClick = { digits = !digits }) { Text(if (digits) T("Hide numbers") else "123") }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    RoundKey(Icons.AutoMirrored.Filled.VolumeUp, T("Volume up")) { key("vol_up") }
                    Spacer(Modifier.height(8.dp))
                    RoundKey(Icons.AutoMirrored.Filled.VolumeDown, T("Volume down")) { key("vol_down") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("red" to Color(0xFFE53935), "green" to Color(0xFF43A047), "yellow" to Color(0xFFFDD835), "blue" to Color(0xFF1E88E5)).forEach { (k, c) ->
                    Box(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp)).background(c).pointerInput(k) { detectTapGestures { key(k) } })
                }
            }
            if (digits) Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "")).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { d ->
                            if (d.isEmpty()) Spacer(Modifier.size(64.dp, 48.dp))
                            else FilledTonalButton(onClick = { key(d) }, modifier = Modifier.size(64.dp, 48.dp)) { Text(d, fontSize = 20.sp) }
                        }
                    }
                }
            }
            OutlinedTextField(text, { text = it.take(200) }, singleLine = true, label = { Text(T("Type on the TV")) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { textSent = text; send(emptyList(), text) }),
                trailingIcon = { IconButton(onClick = { textSent = text; send(emptyList(), text) }) { Icon(Icons.AutoMirrored.Filled.Send, T("Send")) } },
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
        }
    }
}

/** The D-pad: four arrows round OK. */
@Composable
private fun DPad(key: (String) -> Unit) {
    Box(Modifier.size(240.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
        PadArrow(Icons.Filled.KeyboardArrowUp, T("Up"), Modifier.align(Alignment.TopCenter)) { key("up") }
        PadArrow(Icons.Filled.KeyboardArrowDown, T("Down"), Modifier.align(Alignment.BottomCenter)) { key("down") }
        PadArrow(Icons.Filled.KeyboardArrowLeft, T("Left"), Modifier.align(Alignment.CenterStart)) { key("left") }
        PadArrow(Icons.Filled.KeyboardArrowRight, T("Right"), Modifier.align(Alignment.CenterEnd)) { key("right") }
        Box(Modifier.size(92.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).pointerInput(Unit) { detectTapGestures { key("ok") } },
            contentAlignment = Alignment.Center) {
            Text(T("OK"), color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, fontSize = 22.sp)
        }
    }
}

@Composable
private fun PadArrow(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.size(76.dp).clip(CircleShape).pointerInput(Unit) { detectTapGestures { onClick() } }, contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(44.dp))
    }
}

/** The touch area: a swipe is a direction, a tap is OK. */
@Composable
private fun TouchPad(key: (String) -> Unit) {
    val density = LocalDensity.current
    Box(Modifier.fillMaxWidth().aspectRatio(1.2f).clip(RoundedCornerShape(24.dp)).glass(RoundedCornerShape(24.dp))
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
        .pointerInput(Unit) { detectTapGestures { key("ok") } }
        .pointerInput(Unit) {
            var dx = 0f; var dy = 0f
            detectDragGestures(
                onDragStart = { dx = 0f; dy = 0f },
                onDragEnd = {
                    val s = with(density) { RemoteLogic.swipe(dx.toDp().value, dy.toDp().value) }
                    key(RemoteLogic.key(s))
                },
            ) { _, d -> dx += d.x; dy += d.y }
        }, contentAlignment = Alignment.Center) {
        Text(T("Swipe to move, tap for OK"), color = Tone.muted)
    }
}

@Composable
private fun RoundKey(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).clip(CircleShape).glass(CircleShape).pointerInput(Unit) { detectTapGestures { onClick() } }, contentAlignment = Alignment.Center) {
        Icon(icon, label)
    }
}

/** CH+ / CH−: one tall key with two halves. */
@Composable
private fun Rocker(label: String, up: () -> Unit, down: () -> Unit) {
    Column(Modifier.width(64.dp).clip(RoundedCornerShape(32.dp)).glass(RoundedCornerShape(32.dp)), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(52.dp).pointerInput(Unit) { detectTapGestures { up() } }, contentAlignment = Alignment.Center) { Text("＋", fontSize = 22.sp) }
        Text(label, style = MaterialTheme.typography.labelMedium, color = Tone.muted)
        Box(Modifier.fillMaxWidth().height(52.dp).pointerInput(Unit) { detectTapGestures { down() } }, contentAlignment = Alignment.Center) { Text("−", fontSize = 22.sp) }
    }
}
