package uk.berrie.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.BuildConfig
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Device
import uk.berrie.tv.data.Rule
import uk.berrie.tv.data.RulePatch
import uk.berrie.tv.data.SystemInfo
import uk.berrie.tv.data.Viewer
import uk.berrie.tv.data.groupNames
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Palette

@Composable
fun MoreScreen(state: AppState) {
    val me = state.me ?: return
    val manager = me.account.isManager
    val settings by state.settings.collectAsState()
    val status by state.status.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var rules by remember { mutableStateOf<List<Rule>?>(null) }
    var system by remember { mutableStateOf<SystemInfo?>(null) }
    var devices by remember { mutableStateOf<List<Device>?>(null) }
    var viewers by remember { mutableStateOf<List<Viewer>?>(null) }
    var hiddenDialog by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        rules = state.guard { it.rules() }?.items
        devices = state.guard { it.devices() }?.items
        if (manager) system = state.guard { it.system() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Card {
            Text(me.account.name.ifBlank { me.account.email }, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Text("${me.account.email} · ${me.account.role}", color = Palette.muted, fontSize = 13.sp)
            Text("Watching as ${me.viewer.name} on ${me.server.name.ifBlank { state.api?.baseUrl ?: "" }}", color = Palette.muted, fontSize = 13.sp)
            if (manager) TextButton(onClick = { scope.launch { viewers = state.guard { it.viewers() }?.items } }) { Text("Switch viewer on this device") }
        }

        Title("Auto-record")
        Card {
            val list = rules
            if (list == null) Text("Loading…", color = Palette.muted)
            else if (list.isEmpty()) Text("No auto-record rules", color = Palette.muted)
            list?.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, fontWeight = FontWeight.SemiBold)
                        Text("${r.description} · priority ${r.priority}", color = Palette.muted, fontSize = 12.sp)
                    }
                    Switch(checked = r.enabled != 0, enabled = manager, onCheckedChange = { on ->
                        scope.launch {
                            state.guard { it.patchRule(r.id, RulePatch(enabled = on)) }
                            rules = state.guard { it.rules() }?.items
                            state.refreshUpcoming()
                        }
                    })
                }
            }
            if (manager) TextButton(onClick = {
                scope.launch { state.say("Planning…"); state.guard { it.runPlanner() }; state.refreshUpcoming(); state.say("Auto-record planned") }
            }) { Text("Plan now") }
        }

        status.disk?.let { d ->
            Title("Storage")
            Card {
                Text("Free on the server: ${Fmt.bytes(d.freeBytes)} (reserve ${Fmt.bytes(d.reserveBytes)})")
                d.recordingSpaceAvailable?.let { free ->
                    if (free <= 0) Text("Not enough space for new recordings", color = Palette.red)
                    else Text("Space for recordings: ${Fmt.bytes(free)}", color = Palette.muted, fontSize = 13.sp)
                }
            }
        }

        if (manager) system?.let { s ->
            Title("System")
            Card {
                Text("Load ${s.load.joinToString(" ") { "%.2f".format(it) }}" + (s.cpuTempC?.let { " · ${"%.0f".format(it)} °C" } ?: "") +
                    (s.uptimeS?.let { " · up ${Fmt.duration(it)}" } ?: ""))
                s.memory?.let { m -> Text("Memory free ${Fmt.bytes(m.available)} of ${Fmt.bytes(m.total)}", color = Palette.muted, fontSize = 13.sp) }
                s.disk?.let { d -> Text("Disk free ${Fmt.bytes(d.free)} of ${Fmt.bytes(d.total)}", color = Palette.muted, fontSize = 13.sp) }
                s.services.forEach { (name, st) ->
                    Text("${if (st == "active") "●" else "○"} $name: $st", color = if (st == "active") Palette.green else Palette.red, fontSize = 13.sp)
                }
                s.home.forEach { h -> Text("${if (h.reachable) "●" else "○"} home ${h.url}", color = if (h.reachable) Palette.green else Palette.amber, fontSize = 13.sp) }
                s.provider.forEach { p ->
                    Text("Provider ${p.connection}: ${p.status ?: "?"}" + (p.expires?.let { ", expires ${Fmt.day(it)}" } ?: "") +
                        (p.maxConnections?.let { ", connections ${p.activeConnections ?: 0}/$it" } ?: ""), fontSize = 13.sp)
                }
            }
        }

        Title("Settings")
        Card {
            Text("Quality", color = Palette.muted, fontSize = 13.sp)
            Row { listOf("auto", "FHD", "HD", "SD").forEach { q ->
                FilterChip(selected = settings.preferQuality == q, onClick = { state.launch { state.sessions.update { it.copy(preferQuality = q) } } },
                    label = { Text(if (q == "auto") "Auto (HD on mobile data)" else q) }, modifier = Modifier.padding(end = 6.dp))
            } }
            Text("Recordings from", color = Palette.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            Row { listOf("auto" to "Automatic", "home" to "srv01 (home)", "server" to "Server").forEach { (k, label) ->
                FilterChip(selected = settings.homeMode == k, onClick = { state.launch { state.sessions.update { it.copy(homeMode = k) } } },
                    label = { Text(label) }, modifier = Modifier.padding(end = 6.dp))
            } }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Also show ${me.server.timeZone.substringAfter('/')} time", modifier = Modifier.weight(1f))
                Switch(settings.showServerTime, { on -> state.launch { state.sessions.update { it.copy(showServerTime = on) } } })
            }
            TextButton(onClick = { hiddenDialog = true }) { Text("Hide channel groups (${settings.hiddenGroups.size} hidden)") }
        }

        Title("Devices signed in")
        Card {
            devices?.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name + if (d.current) "  (this device)" else "", fontWeight = if (d.current) FontWeight.SemiBold else FontWeight.Normal)
                        Text(listOfNotNull(d.platform, d.email, d.viewer, d.lastSeenAt?.let { "seen ${Fmt.dayTime(it)}" }).joinToString(" · "),
                            color = Palette.muted, fontSize = 12.sp)
                    }
                    if (!d.current) TextButton(onClick = {
                        scope.launch { state.guard { it.deleteDevice(d.id) }; devices = state.guard { it.devices() }?.items }
                    }) { Text("Sign out", color = Palette.red) }
                }
            } ?: Text("Loading…", color = Palette.muted)
        }

        Title("App")
        Card {
            Text("TVProxy ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Palette.muted, fontSize = 13.sp)
            TextButton(onClick = {
                scope.launch {
                    val rel = Actions.checkUpdate(state)
                    if (rel == null) state.say("The app is up to date")
                    else state.api?.let { api -> state.say(runCatching { Actions.installUpdate(ctx, api, rel) }.getOrElse { it.message }) }
                }
            }) { Text("Check for updates") }
            TextButton(onClick = { confirmLogout = true }) { Text("Sign out", color = Palette.red) }
        }
        Spacer(Modifier.height(24.dp))
    }

    viewers?.let { list ->
        AlertDialog(
            onDismissRequest = { viewers = null },
            title = { Text("Watch as") },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(list) { v ->
                        Text(v.name + if (v.id == me.viewer.id) "  ✓" else "", modifier = Modifier.fillMaxWidth().clickable {
                            viewers = null
                            scope.launch { state.guard { it.switchViewer(v.id) }; state.api?.clearCache(); state.refreshAll() }
                        }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { viewers = null }) { Text("Close") } },
        )
    }
    if (hiddenDialog) {
        val groups by state.groups.collectAsState()
        val names = remember(groups) { groupNames(groups) }
        AlertDialog(
            onDismissRequest = { hiddenDialog = false },
            title = { Text("Show these groups") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(names) { n ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = n !in settings.hiddenGroups, onCheckedChange = { show ->
                                state.launch { state.sessions.update { s -> s.copy(hiddenGroups = if (show) s.hiddenGroups - n else s.hiddenGroups + n) } }
                            })
                            Text(n)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { hiddenDialog = false }) { Text("Done") } },
        )
    }
    if (confirmLogout) AlertDialog(
        onDismissRequest = { confirmLogout = false },
        title = { Text("Sign out?") },
        text = { Text("This device is signed out on the server too.") },
        confirmButton = { TextButton(onClick = { confirmLogout = false; state.logout() }) { Text("Sign out", color = Palette.red) } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Title(t: String) = Text(t, color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp))

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(14.dp)) { content() }
}
