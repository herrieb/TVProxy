package uk.berrie.tv.ui.phone

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import uk.berrie.tv.BuildConfig
import uk.berrie.tv.R
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Device
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.FamilyAsk
import uk.berrie.tv.data.Rule
import uk.berrie.tv.data.RulePatch
import uk.berrie.tv.data.SystemInfo
import uk.berrie.tv.data.Viewer
import uk.berrie.tv.data.groupNames
import uk.berrie.tv.notify.Notify
import uk.berrie.tv.notify.Reminders
import uk.berrie.tv.notify.StreamTile
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone

@Composable
fun MoreScreen(state: AppState, openRadio: () -> Unit = {}, openAdult: () -> Unit = {}, openSearch: () -> Unit = {}, openAsk: () -> Unit = {}) {
    val me = state.me ?: return
    val manager = me.account.isManager
    val settings by state.settings.collectAsState()
    val status by state.status.collectAsState()
    val reminders by state.reminders.collectAsState()
    val adult by state.adult.collectAsState()
    val adultShown by state.adultShown.collectAsState()
    val downloads by uk.berrie.tv.download.Downloads.items.collectAsState()
    val profiles by state.profiles.collectAsState()
    val profile by state.profile.collectAsState()
    val kid = profile?.kid == true
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var rules by remember { mutableStateOf<List<Rule>?>(null) }
    var system by remember { mutableStateOf<SystemInfo?>(null) }
    var devices by remember { mutableStateOf<List<Device>?>(null) }
    var viewers by remember { mutableStateOf<List<Viewer>?>(null) }
    var hiddenDialog by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    val notificationsOn = remember { Notify.allowed(ctx) }

    LaunchedEffect(Unit) {
        rules = state.guard { it.rules() }?.items
        devices = state.guard { it.devices() }?.items
        if (manager) system = state.guard { it.system() }
    }
    fun set(f: (uk.berrie.tv.data.Settings) -> uk.berrie.tv.data.Settings) = state.launch { state.sessions.update(f) }

    Column(Modifier.fillMaxSize()) {
        AppBar("More")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            // the radio stations
            GroupCard {
                ListItem(
                    leadingContent = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text("Search") },
                    supportingContent = { Text("Channels, the guide, films, series and radio") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openSearch),
                )
                ListItem(
                    leadingContent = { Icon(Icons.Filled.QuestionAnswer, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text("Ask Berrie") },
                    supportingContent = { Text("Ask in words, or speak: what is on, record it, play it") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openAsk),
                )
                ListItem(
                    leadingContent = { Icon(Icons.Filled.Radio, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text("Radio") },
                    supportingContent = { Text("Listen to the radio stations, also with the screen off") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openRadio),
                )
                // family profiles: who is watching (a kids profile leaves it with the parent PIN)
                if ((profiles?.items?.size ?: 0) > 1) ListItem(
                    leadingContent = { Icon(Icons.Filled.Face, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(Family.Text.watchingAs(state.currentProfile().name)) },
                    supportingContent = { Text(Family.Text.SWITCH) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { state.ask(FamilyAsk.Who) },
                )
                // the locked Adult section: only when the server offers it and it was switched on below (this session)
                if (adult.available && adultShown) ListItem(
                    leadingContent = { Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text("Adult") },
                    supportingContent = { Text(if (adult.unlocked) "Unlocked for this session" else "Locked with a PIN") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openAdult),
                )
            }
            // a kids profile: no settings (webOS: no Settings in its menu)
            if (!kid) {
            Spacer(Modifier.height(12.dp))
            // account
            GroupCard {
                ListItem(
                    leadingContent = {
                        Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            Text(me.account.name.ifBlank { me.account.email }.take(1).uppercase(), style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    },
                    headlineContent = { Text(me.account.name.ifBlank { me.account.email }) },
                    supportingContent = { Text("${me.account.role} · watching as ${me.viewer.name}\n${me.server.name.ifBlank { state.api?.baseUrl ?: "" }}") },
                    colors = transparent(),
                )
                if (manager) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { scope.launch { viewers = state.guard { it.viewers() }?.items } }) {
                        Icon(Icons.Filled.SwapHoriz, null, Modifier.size(18.dp)); Text("  Switch viewer")
                    }
                }
            }

            // family profiles: owner-only changes behind the parent PIN (webOS profilesRow)
            if (profiles != null) {
                SectionTitle(Family.Text.PROFILES)
                GroupCard {
                    SettingRow(Icons.Filled.Group, Family.Text.PROFILES, Family.Text.PROFILES_ABOUT + " " + Family.summary(profiles))
                    profiles?.items.orEmpty().forEach { p ->
                        Divider()
                        SettingRow(Icons.Filled.Edit, Family.describe(p) + if (p.main) " · main" else "", onClick = { state.ask(FamilyAsk.Edit(p)) })
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { state.ask(FamilyAsk.Edit(null, "kid")) }) { Text(Family.Text.ADD_KID) }
                        TextButton(onClick = { state.ask(FamilyAsk.Edit(null, "adult")) }) { Text(Family.Text.ADD_PERSON) }
                        TextButton(onClick = { state.ask(FamilyAsk.ParentPin) }) {
                            Text(if (profiles?.pinSet == true) Family.Text.CHANGE_PIN else Family.Text.SET_PIN)
                        }
                    }
                }
            }

            SectionTitle("Appearance")
            GroupCard {
                SettingRow(icon = Icons.Filled.Brightness6, title = "Theme")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEachIndexed { i, (k, label) ->
                        SegmentedButton(selected = settings.themeMode == k, onClick = { set { it.copy(themeMode = k) } },
                            shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    Divider()
                    SwitchRow(Icons.Filled.Palette, "Wallpaper colours", "Material You colours from your wallpaper", settings.dynamicColor) { on -> set { it.copy(dynamicColor = on) } }
                }
            }

            SectionTitle("Playback")
            GroupCard {
                SettingRow(icon = Icons.Filled.HighQuality, title = "Quality", sub = "Auto picks HD on mobile data")
                Chips(listOf("auto" to "Auto", "FHD" to "FHD", "HD" to "HD", "SD" to "SD"), settings.preferQuality) { q -> set { it.copy(preferQuality = q) } }
                Divider()
                SettingRow(icon = Icons.Filled.Timer, title = "Buffer (live TV)",
                    sub = "Seconds collected before playing and after a stall. More: starts later and runs further behind live, but survives longer hiccups.")
                Chips(uk.berrie.tv.data.BUFFER_CHOICES.map { "$it" to "$it s" }, "${settings.bufferSeconds}") { v -> set { it.copy(bufferSeconds = v.toInt()) } }
                Divider()
                SettingRow(icon = Icons.Filled.Home, title = "Recordings from", sub = "srv01 at home is faster; the server works everywhere")
                Chips(listOf("auto" to "Automatic", "home" to "srv01 (home)", "server" to "Server"), settings.homeMode) { m -> set { it.copy(homeMode = m) } }
                Divider()
                SwitchRow(Icons.Filled.AccessTime, "Also show ${me.server.timeZone.substringAfter('/')} time", "Next to your own time in the guide", settings.showServerTime) { on ->
                    set { it.copy(showServerTime = on) }
                }
                Divider()
                SettingRow(Icons.Filled.VisibilityOff, "Hide channel groups", "${settings.hiddenGroups.size} hidden", onClick = { hiddenDialog = true })
                if (settings.audioByChannel.isNotEmpty()) {
                    Divider()
                    SettingRow(Icons.Filled.PlayCircle, "Remembered audio tracks", "${settings.audioByChannel.size} channels · tap to forget",
                        onClick = { set { it.copy(audioByChannel = emptyMap()) }; state.say("Audio choices forgotten") })
                }
            }

            SectionTitle("Subtitles")
            GroupCard {
                SettingRow(icon = Icons.Filled.Subtitles, title = "Subtitles", sub = "Films and series; kept on this phone")
                Column(Modifier.padding(start = 56.dp, end = 16.dp, bottom = 12.dp)) {
                    uk.berrie.tv.ui.common.SubtitleSettings(state) { sel, label, click ->
                        FilterChip(selected = sel, onClick = click, label = { Text(label) })
                    }
                }
            }

            SectionTitle("Notifications")
            GroupCard {
                if (!notificationsOn) {
                    SettingRow(Icons.Filled.Warning, "Notifications are off", "Tap to allow them for Berrie TV", tint = Tone.warn, onClick = {
                        ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName))
                    })
                    Divider()
                }
                SwitchRow(Icons.Filled.FiberManualRecord, "Recordings", "Started, finished, partly recorded, conflicts", settings.notifyRecordings) { on -> set { it.copy(notifyRecordings = on) } }
                Divider()
                SwitchRow(Icons.Filled.NotificationsActive, "5 minutes before a recording", "Cancel it, or watch it while it records",
                    settings.notifyStream) { on -> set { it.copy(notifyStream = on) } }
                if (manager) {
                    Divider()
                    SwitchRow(Icons.Filled.Storage, "Server", "No space left for recordings", settings.notifySystem) { on -> set { it.copy(notifySystem = on) } }
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    Divider()
                    SettingRow(Icons.Filled.AddBox, "Add the Quick Settings tile", "Stream status in the notification shade", onClick = {
                        val sbm = ctx.getSystemService(StatusBarManager::class.java)
                        sbm.requestAddTileService(ComponentName(ctx, StreamTile::class.java), "TV stream",
                            AndroidIcon.createWithResource(ctx, R.drawable.ic_notify), ctx.mainExecutor) { }
                    })
                }
                Text("The app checks the server every 15 minutes in the background.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            SectionTitle("Privacy")
            GroupCard {
                SwitchRow(Icons.Filled.BugReport, "Send error reports", "Crashes and playback errors go to your server; nothing else", settings.errorReports == "yes") { on ->
                    state.setErrorReports(on)
                }
                if (adult.available) SwitchRow(Icons.Filled.Lock, "Show Adult section",
                    "Until the app is closed: hidden again at the next start. Off also locks it again", adultShown) { on -> state.showAdult(on) }
                Text("Only the error: the type, the message with its stack trace, the app version, the device model and the Android version. " +
                    "No passwords, no tokens, no viewing history.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            SectionTitle("Downloads", trailing = "${Fmt.bytes(uk.berrie.tv.download.Downloads.freeBytes())} free")
            GroupCard {
                SwitchRow(Icons.Filled.Wifi, "Only on Wi-Fi", "Downloads wait for Wi-Fi instead of using mobile data", settings.downloadWifiOnly) { on ->
                    set { it.copy(downloadWifiOnly = on) }
                }
                downloads.values.sortedByDescending { it.meta.start }.forEach { d ->
                    Divider()
                    ListItem(
                        leadingContent = { Icon(if (d.done) Icons.Filled.DownloadDone else Icons.Filled.Downloading, null,
                            tint = if (d.done) Tone.ok else if (d.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) },
                        headlineContent = { Text(d.meta.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.clickable(enabled = d.done || d.active) { uk.berrie.tv.ui.common.DownloadPlay.play(ctx, state, d) },
                        supportingContent = {
                            Text(when {
                                d.done -> (if (d.meta.isFilm) "Film" else "Recording") + " · on this device · ${Fmt.bytes(d.bytes)} · tap to play"
                                d.failed -> "Failed"
                                else -> "Downloading ${d.progress}" + if (d.meta.where == "live") " · while it records" else ""
                            })
                        },
                        trailingContent = {
                            IconButton(onClick = { uk.berrie.tv.download.Downloads.remove(ctx, d.id) }) { Icon(Icons.Filled.Delete, "Delete from this device") }
                        },
                        colors = transparent(),
                    )
                }
                if (downloads.isEmpty()) Text("Download a film, an episode or a recording from its page to watch it without a connection, or with a big buffer.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            if (reminders.isNotEmpty()) {
                SectionTitle("Reminders", trailing = "${reminders.size}")
                GroupCard {
                    reminders.sortedBy { it.start }.forEachIndexed { i, r ->
                        if (i > 0) Divider()
                        ListItem(
                            leadingContent = { Icon(Icons.Filled.Notifications, null) },
                            headlineContent = { Text(r.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text("${Fmt.dayTime(r.start)} · ${r.channel}") },
                            trailingContent = {
                                IconButton(onClick = {
                                    state.launch { state.sessions.setReminders(reminders - r); Reminders.unschedule(ctx, r) }
                                }) { Icon(Icons.Filled.Close, "Remove") }
                            },
                            colors = transparent(),
                        )
                    }
                }
            }

            SectionTitle("Auto-record")
            GroupCard {
                val list = rules
                if (list == null) SettingRow(Icons.Filled.Refresh, "Loading…")
                else if (list.isEmpty()) SettingRow(Icons.Filled.FiberManualRecord, "No auto-record rules")
                list?.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    ListItem(
                        headlineContent = { Text(r.name) },
                        supportingContent = { Text("${r.description} · priority ${r.priority}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        trailingContent = {
                            Switch(checked = r.enabled != 0, enabled = manager, onCheckedChange = { on ->
                                scope.launch {
                                    state.guard { it.patchRule(r.id, RulePatch(enabled = on)) }
                                    rules = state.guard { it.rules() }?.items
                                    state.refreshUpcoming()
                                }
                            })
                        },
                        colors = transparent(),
                    )
                }
                if (manager) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        scope.launch { state.say("Planning…"); state.guard { it.runPlanner() }; state.refreshUpcoming(); state.say("Auto-record planned") }
                    }) { Text("Plan now") }
                }
            }

            status.disk?.let { d ->
                SectionTitle("Storage")
                GroupCard {
                    val free = d.recordingSpaceAvailable
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Storage, null) },
                        headlineContent = { Text("${Fmt.bytes(d.freeBytes)} free on the server") },
                        supportingContent = {
                            Text(if (free != null && free <= 0) "Not enough space for new recordings" else "Reserve ${Fmt.bytes(d.reserveBytes)} · ${Fmt.bytes(free)} for recordings",
                                color = if (free != null && free <= 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        colors = transparent(),
                    )
                }
            }

            if (manager) system?.let { s ->
                SectionTitle("System")
                GroupCard {
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Memory, null) },
                        headlineContent = { Text("Load ${s.load.joinToString(" ") { "%.2f".format(it) }}" + (s.cpuTempC?.let { " · ${"%.0f".format(it)} °C" } ?: "")) },
                        supportingContent = {
                            Text(listOfNotNull(
                                s.uptimeS?.let { "Up ${Fmt.duration(it)}" },
                                s.memory?.let { m -> "Memory free ${Fmt.bytes(m.available)} of ${Fmt.bytes(m.total)}" },
                                s.disk?.let { d -> "Disk free ${Fmt.bytes(d.free)} of ${Fmt.bytes(d.total)}" },
                            ).joinToString("\n"))
                        },
                        colors = transparent(),
                    )
                    s.disk?.let { d ->
                        if (d.total != null && d.free != null && d.total > 0) LinearProgressIndicator(
                            progress = { (1 - d.free.toFloat() / d.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(6.dp), drawStopIndicator = {}, gapSize = 0.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        s.services.forEach { (name, st) -> Dot(st == "active", "$name: $st") }
                        s.home.forEach { h -> Dot(h.reachable, "home ${h.url}", warn = true) }
                        s.provider.forEach { p ->
                            Text("Provider ${p.connection}: ${p.status ?: "?"}" + (p.expires?.let { ", expires ${Fmt.day(it)}" } ?: "") +
                                (p.maxConnections?.let { ", connections ${p.activeConnections ?: 0}/$it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            SectionTitle("Devices signed in")
            GroupCard {
                val list = devices
                if (list == null) SettingRow(Icons.Filled.Refresh, "Loading…")
                list?.forEachIndexed { i, d ->
                    if (i > 0) Divider()
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Devices, null) },
                        headlineContent = { Text(d.name + if (d.current) " (this device)" else "") },
                        supportingContent = {
                            Text(listOfNotNull(d.platform, d.email, d.viewer, d.lastSeenAt?.let { "seen ${Fmt.dayTime(it)}" }).joinToString(" · "),
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = if (!d.current) { {
                            TextButton(onClick = { scope.launch { state.guard { it.deleteDevice(d.id) }; devices = state.guard { it.devices() }?.items } }) {
                                Text("Sign out", color = MaterialTheme.colorScheme.error)
                            }
                        } } else null,
                        colors = transparent(),
                    )
                }
            }

            SectionTitle("App")
            GroupCard {
                SettingRow(Icons.Filled.SystemUpdate, "Check for updates", "Berrie TV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", onClick = {
                    scope.launch {
                        val rel = Actions.checkUpdate(state)
                        if (rel == null) state.say("The app is up to date")
                        else state.api?.let { api -> state.say(runCatching { Actions.installUpdate(ctx, api, rel) }.getOrElse { it.message }) }
                    }
                })
                Divider()
                SettingRow(Icons.AutoMirrored.Filled.Logout, "Sign out", "This device is signed out on the server too", tint = MaterialTheme.colorScheme.error, onClick = { confirmLogout = true })
            }
            }   // if (!kid)
            Spacer(Modifier.height(32.dp))
        }
    }

    viewers?.let { list ->
        AlertDialog(
            onDismissRequest = { viewers = null },
            title = { Text("Watch as") },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(list) { v ->
                        ListItem(
                            headlineContent = { Text(v.name) },
                            trailingContent = if (v.id == me.viewer.id) { { Text("✓") } } else null,
                            colors = transparent(),
                            modifier = Modifier.clickable {
                                viewers = null
                                scope.launch { state.guard { it.switchViewer(v.id) }; state.api?.clearCache(); state.refreshAll() }
                            },
                        )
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
                        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = n !in settings.hiddenGroups, onCheckedChange = { show ->
                                set { s -> s.copy(hiddenGroups = if (show) s.hiddenGroups - n else s.hiddenGroups + n) }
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
        icon = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
        title = { Text("Sign out?") },
        text = { Text("This device is signed out on the server too.") },
        confirmButton = { TextButton(onClick = { confirmLogout = false; state.logout() }) { Text("Sign out", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } },
    )
}

@Composable
private fun transparent() = ListItemDefaults.colors(containerColor = Color.Transparent)

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

@Composable
private fun SettingRow(
    icon: ImageVector, title: String, sub: String? = null, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null,
) {
    ListItem(
        leadingContent = { Icon(icon, null, tint = tint) },
        headlineContent = { Text(title, color = if (tint == MaterialTheme.colorScheme.error) tint else Color.Unspecified) },
        supportingContent = sub?.let { { Text(it) } },
        trailingContent = trailing,
        colors = transparent(),
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingRow(icon, title, sub, onClick = { onChange(!checked) }) { Switch(checked = checked, onCheckedChange = onChange) }

@Composable
private fun Chips(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 56.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (k, label) -> FilterChip(selected = selected == k, onClick = { onPick(k) }, label = { Text(label) }) }
    }
}

@Composable
private fun Dot(ok: Boolean, text: String, warn: Boolean = false) {
    androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if (ok) Tone.ok else if (warn) Tone.warn else Tone.live, CircleShape))
        Text("  $text", style = MaterialTheme.typography.bodySmall)
    }
}
