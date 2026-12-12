package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.themeCardFrame
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.ThumbUp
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
import androidx.compose.ui.unit.sp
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
fun MoreScreen(state: AppState, openRadio: () -> Unit = {}, openAdult: () -> Unit = {}, openSearch: () -> Unit = {}, openAsk: () -> Unit = {}, openPicks: () -> Unit = {}, openSport: () -> Unit = {}, openRemote: () -> Unit = {}) {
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
    var splitDialog by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    val notificationsOn = remember { Notify.allowed(ctx) }

    LaunchedEffect(Unit) {
        rules = state.guard { it.rules() }?.items
        devices = state.guard { it.devices() }?.items
        if (manager) system = state.guard { it.system() }
    }
    fun set(f: (uk.berrie.tv.data.Settings) -> uk.berrie.tv.data.Settings) = state.launch { state.sessions.update(f) }

    Column(Modifier.fillMaxSize()) {
        AppBar(T("More"))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            // the radio stations
            GroupCard {
                ListItem(
                    leadingContent = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(T("Search")) },
                    supportingContent = { Text(T("Channels, the guide, films, series and radio")) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openSearch),
                )
                ListItem(
                    leadingContent = { Icon(Icons.Filled.QuestionAnswer, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(T("Ask Berrie")) },
                    supportingContent = { Text(T("Ask in words, or speak: what is on, record it, play it")) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openAsk),
                )
                ListItem(
                    leadingContent = { Icon(Icons.Filled.ThumbUp, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(T("Berrie picks")) },
                    supportingContent = { Text(T("Help Berrie learn your taste")) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openPicks),
                )
                ListItem(
                    leadingContent = { Text("⚽", fontSize = 20.sp) },
                    headlineContent = { Text(T("Sport")) },
                    supportingContent = { Text(T("Matches per day, the tables and a page per match")) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openSport),
                )
                ListItem(
                    leadingContent = { Icon(Icons.Filled.SettingsRemote, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(T("Remote")) },
                    supportingContent = { Text(T("Use this phone as the remote of a TV with Berrie TV")) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openRemote),
                )
                ListItem(
                    leadingContent = { Icon(Icons.Filled.Radio, null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(T("Radio")) },
                    supportingContent = { Text(T("Listen to the radio stations, also with the screen off")) },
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
                    headlineContent = { Text(T("Adult")) },
                    supportingContent = { Text(if (adult.unlocked) T("Unlocked for this session") else T("Locked with a PIN")) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(onClick = openAdult),
                )
            }
            // the theme of the profile watching (also for a kid: webOS lets a kid pick their own colours)
            val themeId by state.theme.collectAsState()
            SectionTitle(T("Theme"))
            GroupCard {
                SettingRow(icon = Icons.Filled.Palette, title = uk.berrie.tv.data.Themes.name(themeId),
                    sub = T("Your own colours and background, on every device; everyone in the family can have their own"))
                val cols = if (LocalConfiguration.current.screenWidthDp >= 600) 5 else 2
                uk.berrie.tv.ui.common.ThemeGrid(themeId, cols, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { id, chosen, m, content ->
                    Box(m.themeCardFrame(chosen, MaterialTheme.colorScheme.primary) { state.chooseTheme(id) }) { content() }
                }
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
                    supportingContent = { Text(me.account.role + T(" · watching as ") + me.viewer.name + "\n" + me.server.name.ifBlank { state.api?.baseUrl ?: "" }) },
                    colors = transparent(),
                )
                if (manager) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { scope.launch { viewers = state.guard { it.viewers() }?.items } }) {
                        Icon(Icons.Filled.SwapHoriz, null, Modifier.size(18.dp)); Text("  " + T("Switch viewer"))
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
                        SettingRow(Icons.Filled.Edit, Family.describe(p) + if (p.main) T(" · main") else "", onClick = { state.ask(FamilyAsk.Edit(p)) })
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

            SectionTitle(T("Appearance"))
            GroupCard {
                SettingRow(icon = Icons.Filled.Brightness6, title = T("Light or dark"),
                    sub = if (uk.berrie.tv.data.Themes.followsLightDark(themeId)) null else T("Only with the Berrie theme; the other themes are dark"))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    listOf("system" to T("System"), "light" to T("Light"), "dark" to T("Dark")).forEachIndexed { i, (k, label) ->
                        SegmentedButton(selected = settings.themeMode == k, onClick = { set { it.copy(themeMode = k) } },
                            shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    Divider()
                    SwitchRow(Icons.Filled.Palette, T("Wallpaper colours"), T("Material You colours from your wallpaper"), settings.dynamicColor) { on -> set { it.copy(dynamicColor = on) } }
                }
            }

            SectionTitle(T("Playback"))
            GroupCard {
                SettingRow(icon = Icons.Filled.HighQuality, title = T("Quality"), sub = T("Auto picks HD on mobile data"))
                Chips(listOf("auto" to T("Auto"), "FHD" to "FHD", "HD" to "HD", "SD" to "SD"), settings.preferQuality) { q -> set { it.copy(preferQuality = q) } }
                Divider()
                SettingRow(icon = Icons.Filled.Timer, title = T("Buffer (live TV)"),
                    sub = T("Seconds collected before playing and after a stall. More: starts later and runs further behind live, but survives longer hiccups."))
                Chips(uk.berrie.tv.data.BUFFER_CHOICES.map { "$it" to "$it s" }, "${settings.bufferSeconds}") { v -> set { it.copy(bufferSeconds = v.toInt()) } }
                Divider()
                SettingRow(icon = Icons.Filled.Home, title = T("Recordings from"), sub = T("srv01 at home is faster; the server works everywhere"))
                Chips(listOf("auto" to T("Automatic"), "home" to T("srv01 (home)"), "server" to T("Server")), settings.homeMode) { m -> set { it.copy(homeMode = m) } }
                Divider()
                SwitchRow(Icons.Filled.AccessTime, T("Also show %s time", me.server.timeZone.substringAfter('/')), T("Next to your own time in the guide"), settings.showServerTime) { on ->
                    set { it.copy(showServerTime = on) }
                }
                Divider()
                SettingRow(Icons.Filled.PlayCircle, T("Split screen"), T("Layout, backdrop and sound of two matches at once"), onClick = { splitDialog = true })
                Divider()
                SettingRow(Icons.Filled.VisibilityOff, T("Hide channel groups"), T("%s hidden", settings.hiddenGroups.size), onClick = { hiddenDialog = true })
                if (settings.audioByChannel.isNotEmpty()) {
                    Divider()
                    SettingRow(Icons.Filled.PlayCircle, T("Remembered audio tracks"), T("%s channels · tap to forget", settings.audioByChannel.size),
                        onClick = { set { it.copy(audioByChannel = emptyMap()) }; state.say(T("Audio choices forgotten")) })
                }
            }

            SectionTitle(T("Subtitles"))
            GroupCard {
                SettingRow(icon = Icons.Filled.Subtitles, title = T("Subtitles"), sub = T("Films and series; kept on this phone"))
                Column(Modifier.padding(start = 56.dp, end = 16.dp, bottom = 12.dp)) {
                    uk.berrie.tv.ui.common.SubtitleSettings(state) { sel, label, click ->
                        FilterChip(selected = sel, onClick = click, label = { Text(label) })
                    }
                }
            }

            SectionTitle(T("Notifications"))
            GroupCard {
                if (!notificationsOn) {
                    SettingRow(Icons.Filled.Warning, T("Notifications are off"), T("Tap to allow them for Berrie TV"), tint = Tone.warn, onClick = {
                        ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName))
                    })
                    Divider()
                }
                SwitchRow(Icons.Filled.FiberManualRecord, T("Recordings"), T("Started, finished, partly recorded, conflicts"), settings.notifyRecordings) { on -> set { it.copy(notifyRecordings = on) } }
                Divider()
                SwitchRow(Icons.Filled.NotificationsActive, T("5 minutes before a recording"), T("Cancel it, or watch it while it records"),
                    settings.notifyStream) { on -> set { it.copy(notifyStream = on) } }
                if (manager) {
                    Divider()
                    SwitchRow(Icons.Filled.Storage, T("Server"), T("No space left for recordings"), settings.notifySystem) { on -> set { it.copy(notifySystem = on) } }
                }
                Divider()
                SwitchRow(Icons.Filled.CloudOff, T("Server status"), T("When the Berrie server cannot be reached, and when it is back"),
                    settings.notifyServer) { on -> set { it.copy(notifyServer = on) } }
                if (Build.VERSION.SDK_INT >= 33) {
                    Divider()
                    SettingRow(Icons.Filled.AddBox, T("Add the Quick Settings tile"), T("Stream status in the notification shade"), onClick = {
                        val sbm = ctx.getSystemService(StatusBarManager::class.java)
                        sbm.requestAddTileService(ComponentName(ctx, StreamTile::class.java), T("TV stream"),
                            AndroidIcon.createWithResource(ctx, R.drawable.ic_notify), ctx.mainExecutor) { }
                    })
                }
                Text(T("The app checks the server every 15 minutes in the background."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            SectionTitle(T("Privacy"))
            GroupCard {
                SwitchRow(Icons.Filled.BugReport, T("Send error reports"), T("Crashes and playback errors go to your server; nothing else"), settings.errorReports == "yes") { on ->
                    state.setErrorReports(on)
                }
                if (adult.available) SwitchRow(Icons.Filled.Lock, T("Show Adult section"),
                    T("Until the app is closed: hidden again at the next start. Off also locks it again"), adultShown) { on -> state.showAdult(on) }
                Text(T("Only the error: the type, the message with its stack trace, the app version, the device model and the Android version. No passwords, no tokens, no viewing history."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            SectionTitle(T("Downloads"), trailing = T("%s free", Fmt.bytes(uk.berrie.tv.download.Downloads.freeBytes())))
            GroupCard {
                SwitchRow(Icons.Filled.Wifi, T("Only on Wi-Fi"), T("Downloads wait for Wi-Fi instead of using mobile data"), settings.downloadWifiOnly) { on ->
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
                                d.done -> (if (d.meta.isFilm) T("Film") else T("Recording")) + T(" · on this device · %s · tap to play", Fmt.bytes(d.bytes))
                                d.failed -> T("Failed")
                                else -> T("Downloading %s", d.progress) + if (d.meta.where == "live") T(" · while it records") else ""
                            })
                        },
                        trailingContent = {
                            IconButton(onClick = { uk.berrie.tv.download.Downloads.remove(ctx, d.id) }) { Icon(Icons.Filled.Delete, T("Delete from this device")) }
                        },
                        colors = transparent(),
                    )
                }
                if (downloads.isEmpty()) Text(T("Download a film, an episode or a recording from its page to watch it without a connection, or with a big buffer."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }

            if (reminders.isNotEmpty()) {
                SectionTitle(T("Reminders"), trailing = "${reminders.size}")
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
                                }) { Icon(Icons.Filled.Close, T("Remove")) }
                            },
                            colors = transparent(),
                        )
                    }
                }
            }

            SectionTitle(T("Auto-record"))
            GroupCard {
                val list = rules
                if (list == null) SettingRow(Icons.Filled.Refresh, T("Loading…"))
                else if (list.isEmpty()) SettingRow(Icons.Filled.FiberManualRecord, T("No auto-record rules"))
                list?.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    ListItem(
                        headlineContent = { Text(r.name) },
                        supportingContent = { Text(r.description + T(" · priority %s", r.priority), maxLines = 2, overflow = TextOverflow.Ellipsis) },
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
                        scope.launch { state.say(T("Planning…")); state.guard { it.runPlanner() }; state.refreshUpcoming(); state.say(T("Auto-record planned")) }
                    }) { Text(T("Plan now")) }
                }
            }

            status.disk?.let { d ->
                SectionTitle(T("Storage"))
                GroupCard {
                    val free = d.recordingSpaceAvailable
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Storage, null) },
                        headlineContent = { Text(T("%s free on the server", Fmt.bytes(d.freeBytes))) },
                        supportingContent = {
                            Text(if (free != null && free <= 0) T("Not enough space for new recordings") else T("Reserve %s · %s for recordings", Fmt.bytes(d.reserveBytes), Fmt.bytes(free)),
                                color = if (free != null && free <= 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        colors = transparent(),
                    )
                }
            }

            if (manager) system?.let { s ->
                SectionTitle(T("System"))
                GroupCard {
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Memory, null) },
                        headlineContent = { Text(T("Load %s", s.load.joinToString(" ") { "%.2f".format(it) }) + (s.cpuTempC?.let { " · ${"%.0f".format(it)} °C" } ?: "")) },
                        supportingContent = {
                            Text(listOfNotNull(
                                s.uptimeS?.let { T("Up %s", Fmt.duration(it)) },
                                s.memory?.let { m -> T("Memory free %s of %s", Fmt.bytes(m.available), Fmt.bytes(m.total)) },
                                s.disk?.let { d -> T("Disk free %s of %s", Fmt.bytes(d.free), Fmt.bytes(d.total)) },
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
                        s.home.forEach { h -> Dot(h.reachable, T("home %s", h.url), warn = true) }
                        s.provider.forEach { p ->
                            Text(T("Provider %s: %s", p.connection, p.status ?: "?") + (p.expires?.let { T(", expires %s", Fmt.day(it)) } ?: "") +
                                (p.maxConnections?.let { T(", connections %s/%s", p.activeConnections ?: 0, it) } ?: ""), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            SectionTitle(T("Devices signed in"))
            GroupCard {
                val list = devices
                if (list == null) SettingRow(Icons.Filled.Refresh, T("Loading…"))
                list?.forEachIndexed { i, d ->
                    if (i > 0) Divider()
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Devices, null) },
                        headlineContent = { Text(d.name + if (d.current) T(" (this device)") else "") },
                        supportingContent = {
                            Text(listOfNotNull(d.platform, d.email, d.viewer, d.lastSeenAt?.let { T("seen %s", Fmt.dayTime(it)) }).joinToString(" · "),
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = if (!d.current) { {
                            TextButton(onClick = { scope.launch { state.guard { it.deleteDevice(d.id) }; devices = state.guard { it.devices() }?.items } }) {
                                Text(T("Sign out"), color = MaterialTheme.colorScheme.error)
                            }
                        } } else null,
                        colors = transparent(),
                    )
                }
            }

            SectionTitle(T("App"))
            GroupCard {
                SettingRow(Icons.Filled.SystemUpdate, T("Check for updates"), "Berrie TV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", onClick = {
                    scope.launch {
                        val rel = Actions.checkUpdate(state)
                        if (rel == null) state.say(T("The app is up to date"))
                        else state.api?.let { api -> state.say(runCatching { Actions.installUpdate(ctx, api, rel) }.getOrElse { it.message }) }
                    }
                })
                Divider()
                SettingRow(Icons.AutoMirrored.Filled.Logout, T("Sign out"), T("This device is signed out on the server too"), tint = MaterialTheme.colorScheme.error, onClick = { confirmLogout = true })
            }
            }   // if (!kid)
            Spacer(Modifier.height(32.dp))
        }
    }

    viewers?.let { list ->
        AlertDialog(
            onDismissRequest = { viewers = null },
            title = { Text(T("Watch as")) },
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
            confirmButton = { TextButton(onClick = { viewers = null }) { Text(T("Close")) } },
        )
    }
    if (splitDialog) {
        val sp by state.splitPrefs.collectAsState()
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var cannot by remember { mutableStateOf(uk.berrie.tv.player.SecondScreen.cannot(ctx)) }
        AlertDialog(
            onDismissRequest = { splitDialog = false },
            title = { Text(T("Split screen")) },
            text = {
                Column {
                    uk.berrie.tv.ui.common.SplitSettings(sp, { state.setSplitPrefs(it) }, Modifier.heightIn(max = 420.dp),
                        textColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface)
                    if (cannot) TextButton(onClick = { uk.berrie.tv.player.SecondScreen.forget(ctx); cannot = false }) { Text(T("Try split screen again on this device")) }
                }
            },
            confirmButton = { TextButton(onClick = { splitDialog = false }) { Text(T("Close")) } },
        )
    }
    if (hiddenDialog) {
        val groups by state.groups.collectAsState()
        val names = remember(groups) { groupNames(groups) }
        AlertDialog(
            onDismissRequest = { hiddenDialog = false },
            title = { Text(T("Show these groups")) },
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
            confirmButton = { TextButton(onClick = { hiddenDialog = false }) { Text(T("Done")) } },
        )
    }
    if (confirmLogout) AlertDialog(
        onDismissRequest = { confirmLogout = false },
        icon = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
        title = { Text(T("Sign out?")) },
        text = { Text(T("This device is signed out on the server too.")) },
        confirmButton = { TextButton(onClick = { confirmLogout = false; state.logout() }) { Text(T("Sign out"), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(T("Cancel")) } },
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
