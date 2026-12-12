@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.DisposableEffect
import uk.berrie.tv.data.Tabs
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.BrandingWatermark
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.disk.DiskCache
import okio.Path.Companion.toOkioPath
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.sun.jna.Native
import kotlinx.coroutines.launch
import uk.berrie.tv.ui.common.Fmt
import java.awt.Canvas
import javax.swing.SwingUtilities

private val VERSION: String = runCatching {
    DesktopState::class.java.getResource("/tvproxy-version.txt")!!.readText().trim()
}.getOrDefault("dev")

fun main() {
    val store = Store(Store.defaultDir())
    application {
        val trayState = rememberTrayState()
        val notifier: (String, String) -> Unit = { title, body -> desktopNotify(title, body) { trayState.sendNotification(Notification(title, body)) } }
        val state = remember { DesktopState(store, VERSION, notifier).also { it.start() } }
        val saved = state.settings.window
        val windowState = rememberWindowState(
            size = DpSize(saved.width.dp, saved.height.dp),
            position = if (saved.x >= 0) WindowPosition(saved.x.dp, saved.y.dp) else WindowPosition(Alignment.Center),
            placement = when { saved.fullscreen -> WindowPlacement.Fullscreen; saved.maximized -> WindowPlacement.Maximized; else -> WindowPlacement.Floating },
        )
        fun saveWindow() {
            val p = windowState.placement
            state.updateSettings { s ->
                val w = s.window
                s.copy(window = if (p == WindowPlacement.Floating) WindowSave(windowState.position.x.value.toInt(), windowState.position.y.value.toInt(),
                    windowState.size.width.value.toInt(), windowState.size.height.value.toInt(), false, false)
                    else w.copy(maximized = p == WindowPlacement.Maximized, fullscreen = p == WindowPlacement.Fullscreen))
            }
        }
        if (isTraySupported && Mpv.isWindows) Tray(painterResource("icon.png"), state = trayState, tooltip = "Berrie TV")
        Window(
            onCloseRequest = { saveWindow(); state.shutdown(); exitApplication() },
            state = windowState, title = "Berrie TV", icon = painterResource("icon.png"),
            onKeyEvent = { e ->
                // the player's keys while the picture shows (in the picture itself mpv has the keys: input.conf)
                if (e.type != KeyEventType.KeyDown || state.playing == null || !state.videoShown || state.radio != null) false
                else when (e.key) {
                    Key.Spacebar -> { state.pause(); true }
                    Key.DirectionLeft -> { state.stepKey(false); true }
                    Key.DirectionRight -> { state.stepKey(true); true }
                    Key.Enter, Key.NumPadEnter -> { state.enterKey(); true }
                    Key.DirectionDown -> if (state.playing?.mode == "live") { state.downKey(); true } else false
                    // the info panel (I) and the split screen: layout (L), sound (A), the other picture (Tab)
                    Key.I -> if (state.playing?.mode == "live") { state.togglePanel(); true } else false
                    Key.L -> if (state.split.active) { state.split.cycle(); true } else false
                    Key.A -> if (state.split.active) { state.split.switchSound(); true } else false
                    Key.Tab -> if (state.split.active) { state.split.selectOther(); true } else false
                    else -> false
                }
            },
            onPreviewKeyEvent = { e ->
                if (e.type != KeyEventType.KeyDown) return@Window false
                when (e.key) {
                    Key.F11 -> { windowState.placement = if (windowState.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen; true }
                    // the radio player: ← → mode, ↑ ↓ PageUp PageDown station, Esc stop
                    else -> if (state.radio != null) radioKey(state, e.key) else when (e.key) {
                        Key.Escape -> if (state.nextUp != null) { state.cancelNext(); true }
                            else if (state.split.active) { state.split.closeSecond(); true }
                            else if (windowState.placement == WindowPlacement.Fullscreen) { windowState.placement = WindowPlacement.Floating; true } else false
                        Key.PageUp -> { state.zap(1); state.playing != null }
                        Key.PageDown -> { state.zap(-1); state.playing != null }
                        else -> false
                    }
                }
            },
        ) {
            window.minimumSize = java.awt.Dimension(960, 600)
            // back in the window: sync the lists (mostly "nothing changed")
            DisposableEffect(window) {
                val l = object : java.awt.event.WindowAdapter() { override fun windowGainedFocus(e: java.awt.event.WindowEvent?) { state.onFocus() } }
                window.addWindowFocusListener(l)
                onDispose { window.removeWindowFocusListener(l) }
            }
            LaunchedEffect(windowState.placement, windowState.size, windowState.position) { if (!state.mini) saveWindow() }
            // the mini player: the same window (mpv is drawn in it), small, always on top, bottom right
            var beforeMini by remember { mutableStateOf<Triple<WindowPlacement, DpSize, WindowPosition>?>(null) }
            LaunchedEffect(state.mini) {
                if (state.mini) {
                    beforeMini = Triple(windowState.placement, windowState.size, windowState.position)
                    windowState.placement = WindowPlacement.Floating
                    window.minimumSize = java.awt.Dimension(320, 200)
                    val b = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
                    val (x, y) = MiniPlayer.position(b.x, b.y, b.width, b.height)
                    windowState.size = DpSize(MiniPlayer.WIDTH.dp, (MiniPlayer.HEIGHT + MiniPlayer.BAR).dp)
                    windowState.position = WindowPosition(x.dp, y.dp)
                    window.isAlwaysOnTop = true
                } else beforeMini?.let { (placement, size, position) ->
                    window.isAlwaysOnTop = false
                    window.minimumSize = java.awt.Dimension(960, 600)
                    windowState.size = size; windowState.position = position; windowState.placement = placement
                    beforeMini = null
                }
            }
            // logos and film covers kept on disk (600 MB: all ~6,000 provider covers), so they show at once next time
            setSingletonImageLoaderFactory { ctx ->
                ImageLoader.Builder(ctx).components { add(OkHttpNetworkFetcherFactory()) }
                    .diskCache { DiskCache.Builder().directory(java.io.File(store.dir, "images").toOkioPath()).maxSizeBytes(600L * 1024 * 1024).build() }
                    .build()
            }
            AppTheme(state.settings.theme, state.theme) {
                App(state, fullscreen = windowState.placement == WindowPlacement.Fullscreen) { on ->
                    windowState.placement = if (on) WindowPlacement.Fullscreen else WindowPlacement.Floating
                }
            }
        }
    }
}

/** Ubuntu: the desktop's own notifications (notify-send); Windows: the tray. */
private fun desktopNotify(title: String, body: String, fallback: () -> Unit) {
    if (!Mpv.isWindows) {
        val ok = runCatching {
            ProcessBuilder("notify-send", "-a", "Berrie TV", "-i", "tvproxy", title, body).start().waitFor() == 0
        }.getOrDefault(false)
        if (ok) return
    }
    fallback()
}

private data class Dest(val label: String, val on: ImageVector, val off: ImageVector)

private val DESTS = mapOf(
    Nav.TODAY to Dest("Today", Icons.Filled.WbSunny, Icons.Outlined.WbSunny),
    Nav.SEARCH to Dest("Search", Icons.Filled.Search, Icons.Outlined.Search),
    Nav.LIVE to Dest("Live", Icons.Filled.LiveTv, Icons.Outlined.LiveTv),
    Nav.GUIDE to Dest("Guide", Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth),
    Nav.RECORDINGS to Dest("Recordings", Icons.Filled.VideoLibrary, Icons.Outlined.VideoLibrary),
    Nav.FILMS to Dest("Films", Icons.Filled.Movie, Icons.Outlined.Movie),
    Nav.RADIO to Dest("Radio", Icons.Filled.Radio, Icons.Outlined.Radio),
    Nav.ASK to Dest("Ask Berrie", Icons.Filled.QuestionAnswer, Icons.Outlined.QuestionAnswer),
    Nav.PICKS to Dest("Berrie picks", Icons.Filled.ThumbUp, Icons.Outlined.ThumbUp),
    Nav.SPORT to Dest("Sport", Icons.Filled.SportsSoccer, Icons.Outlined.SportsSoccer),
    Nav.ADULT to Dest("Adult", Icons.Filled.Lock, Icons.Outlined.Lock),
    Nav.SETTINGS to Dest("Settings", Icons.Filled.Settings, Icons.Outlined.Settings),
)

@Composable
fun App(state: DesktopState, fullscreen: Boolean, setFullscreen: (Boolean) -> Unit) {
    var wanted by remember { mutableStateOf(Nav.TODAY) }
    val adultInMenu = state.adult.available && state.adultShown       // switched on in Settings, this session only
    val kid = state.isKid
    val sections = Nav.sections(adultInMenu, kid)
    val tab = Nav.shown(wanted, adultInMenu, kid)
    var guideFor by remember { mutableStateOf<uk.berrie.tv.data.ChannelGroup?>(null) }
    var expanded by remember { mutableStateOf(false) }      // the player fills the content area
    val snack = remember { SnackbarHostState() }
    val playing = state.playing
    LaunchedEffect(state.message) { state.message?.let { snack.showSnackbar(it); state.message = null } }
    // a new channel or recording: show the picture (and go full screen when that is the setting)
    LaunchedEffect(playing?.title, playing?.mode) {
        if (playing != null) { expanded = true; if (state.settings.playerFullscreen) setFullscreen(true) } else expanded = false
    }
    LaunchedEffect(state.fullscreenToggle) { if (state.fullscreenToggle > 0) setFullscreen(!fullscreen) }
    LaunchedEffect(state.fullscreenExit) { if (state.fullscreenExit > 0) setFullscreen(false) }

    val miniOn = state.mini && playing != null
    LaunchedEffect(playing == null) { if (playing == null) state.mini = false }
    val videoShown = (expanded || miniOn) && playing != null
    val videoOnly = videoShown && (fullscreen || miniOn)
    val infoOpen = state.liveInfo.state.collectAsState().value.open
    // not live TV any more: no info panel, no second screen; a second screen shows the picture
    LaunchedEffect(playing?.mode) {
        if (playing?.mode != "live") state.liveInfo.forget()
        if (!state.split.allowed()) state.split.close()       // a recording first keeps the split screen
    }
    LaunchedEffect(state.split.active) { if (state.split.active) expanded = true }
    LaunchedEffect(videoShown) { state.videoShown = videoShown }
    // the aurora behind everything; it holds still while the picture is shown, and the video area itself is plain black
    AuroraBackground(Modifier.fillMaxSize(), animate = !videoShown) {
    if (state.loading) return@AuroraBackground
    if (state.api == null) { LoginScreen(state); return@AuroraBackground }

    val look = LocalLook.current
    // T() reads I18n.lang, which Compose does not watch: key(lang) builds the texts again when the profile's language changes.
    // The video surface stays outside these keys, so mpv's native window is never rebuilt.
    val lang = state.lang
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            if (!videoOnly) key(lang) { NavigationRail(
                containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.background(look.glass).edgeLine(look.glassEdge, right = true),
                header = {
                    Column(Modifier.padding(top = 12.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        // a club theme: the club's crest in place of the app's mark
                        if (!ThemeCrest(state.theme, 48.dp))
                        Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.LiveTv, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        BrandTitle(MaterialTheme.typography.labelLarge, Modifier.padding(top = 6.dp))
                        // who is watching (more than one profile): the profile's face; a kids profile leaves it with the parent PIN
                        if ((state.profiles?.items?.size ?: 0) > 1) {
                            val who = state.currentProfile()
                            Column(Modifier.padding(top = 8.dp).width(80.dp).tappable(RoundedCornerShape(12.dp)) { state.ask(uk.berrie.tv.data.FamilyAsk.Who) }
                                .padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(30.dp).background(if (who.kid) Color(0xFFFFB74D) else MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                                    contentAlignment = Alignment.Center) { Text(uk.berrie.tv.data.Family.face(who), style = MaterialTheme.typography.labelLarge) }
                                Text(who.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                    }
                },
            ) {
                sections.filter { it != Nav.SETTINGS }.forEach { key ->
                    val d = DESTS.getValue(key)
                    RailItem(selected = tab == key && !expanded, onClick = { if (key == Nav.SPORT) state.sport.openDay(); wanted = key; expanded = false },
                        icon = if (tab == key) d.on else d.off, description = T(d.label), label = T(d.label))
                }
                Spacer(Modifier.weight(1f))
                RailItem(selected = false, onClick = { setFullscreen(!fullscreen) },
                    icon = if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, description = null,
                    label = if (fullscreen) T("Window") else T("Full screen"))
                if (Nav.SETTINGS in sections) {
                    val d = DESTS.getValue(Nav.SETTINGS)
                    RailItem(selected = tab == Nav.SETTINGS && !expanded, onClick = { wanted = Nav.SETTINGS; expanded = false },
                        icon = if (tab == Nav.SETTINGS) d.on else d.off, description = T(d.label), label = T(d.label))
                }
                Spacer(Modifier.height(12.dp))
            } }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // a newer version on the server: "Update" opens the update dialog
                if (!videoOnly) state.updateBanner?.let { rel -> key(lang) { UpdateBanner(state, rel) } }
                if (!videoOnly) state.serverDownSince?.let { since -> key(lang) { ServerDownBanner(since) } }
                Box(Modifier.weight(1f).fillMaxWidth().then(if (videoShown) Modifier.background(Color.Black) else Modifier)) {
                    if (!videoShown) key(lang) { when (tab) {
                        Nav.TODAY -> TodayScreen(state, openPicks = { wanted = Nav.PICKS }, openSport = { wanted = Nav.SPORT }) { wanted = Nav.RECORDINGS }
                        Nav.SEARCH -> SearchScreen(state)
                        Nav.LIVE -> LiveScreen(state) { g -> guideFor = g; wanted = Nav.GUIDE }
                        Nav.GUIDE -> GuideScreen(state, guideFor)
                        Nav.RECORDINGS -> RecordingsScreen(state)
                        Nav.FILMS -> FilmsScreen(state)
                        Nav.RADIO -> RadioScreen(state)
                        Nav.ASK -> AskScreen(state)
                        Nav.PICKS -> PicksScreen(state) { wanted = Nav.TODAY }
                        Nav.SPORT -> SportScreen(state)
                        Nav.ADULT -> AdultScreen(state)
                        else -> SettingsScreen(state, fullscreen, setFullscreen)
                    } }
                    // the video: always in the same place in the tree, so its native window (and mpv) stays;
                    // the channel list (live TV) beside it
                    Row(if (videoShown) Modifier.fillMaxSize() else Modifier.size(1.dp)) {
                        VideoArea(state, if (videoShown) Modifier.weight(1f).fillMaxHeight() else Modifier.size(1.dp)) { m -> VideoSurface(state, m) }
                        if (videoShown && state.channelList && playing?.mode == "live") key(lang) { ChannelPanel(state, playing) { state.channelList = false } }
                        // the live info panel (~30 %), the video beside it
                        if (videoShown && infoOpen && playing?.mode == "live") key(lang) { LivePanel(state, Modifier.weight(.43f).fillMaxHeight()) }
                    }
                    state.mpvError?.let { err ->
                        if (videoShown) Text(err, color = Color.White, modifier = Modifier.align(Alignment.Center).background(Color.Black).padding(24.dp))
                    }
                }
                // the next episode: under the picture (Compose cannot draw over mpv), also in full screen
                key(lang) {
                    // a goal while a video shows: under the picture (Compose cannot draw over mpv)
                    if (videoShown) GoalBanner(state, Modifier.fillMaxWidth())
                    if (videoShown && state.split.active) SplitBar(state)
                    state.nextUp?.let { NextEpisodeBar(state, it) }
                    state.rateAsk?.let { RateBar(state, it) }
                    if (videoOnly && playing?.mode == "recording") state.adNow?.let { SkipAdsBar(state) }
                    if (miniOn && playing != null) MiniBar(state, playing)
                    if (playing != null && !videoOnly) PlayerBar(state, playing, expanded, fullscreen, { expanded = it }, setFullscreen)
                }
            }
        }
        state.radio?.let { key(lang) { RadioPlayer(state, it) } }
        // a goal (docs/API_DEC12.md A): over the content; a click opens the match page
        if (!videoShown) key(lang) { GoalBanner(state, Modifier.align(Alignment.TopCenter)) { m -> state.sport.openMatch(m); wanted = Nav.SPORT; expanded = false } }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 88.dp))
    }
    }
    key(state.lang) { Dialogs(state) }
}

@Composable
private fun Dialogs(state: DesktopState) {
    FamilyDialogs(state)
    SplitDialogs(state)
    state.soon?.let { u -> SoonDialog(state, u) { state.soon = null } }
    ReminderDialog(state)
    state.update?.let { rel -> UpdateDialog(state, rel) { state.update = null } }
    if (state.askErrorReports) AlertDialog(
        onDismissRequest = { state.setErrorReports(false) },
        title = { Text(T("Send error reports?")) },
        text = {
            Text(T("If something goes wrong, Berrie TV can send the error to your server, so we can see a clear list of what is going wrong.") + " " +
                T("It sends the kind of error, the message with its stack trace, the app version, the computer and the operating system.") + " " +
                T("Nothing else: no passwords, no tokens, no viewing history. You can change this in the settings."))
        },
        confirmButton = { Button(onClick = { state.setErrorReports(true) }) { Text(T("Yes, send them")) } },
        dismissButton = { TextButton(onClick = { state.setErrorReports(false) }) { Text(T("No thanks")) } },
    )
}

/** A navigation rail item: a pill with the icon (the red gradient with a glow when selected) and the label. */
@Composable
private fun RailItem(selected: Boolean, onClick: () -> Unit, icon: ImageVector, description: String?, label: String) {
    val look = LocalLook.current
    val src = remember { MutableInteractionSource() }
    val pill = CircleShape
    Column(
        Modifier.width(80.dp).padding(vertical = 2.dp)
            .selectable(selected, src, indication = null, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(56.dp, 32.dp).focusRing(src, pill)
                .then(if (selected) Modifier.softGlow(look.selectedGlow, 16.dp, pill, 4.dp).background(SelectedBrush, pill) else Modifier)
                .clip(pill).indication(src, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, description, tint = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(top = 4.dp),
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}

@Composable
private fun VideoSurface(state: DesktopState, modifier: Modifier) {
    SwingPanel(
        background = Color.Black, modifier = modifier,
        factory = {
            object : Canvas() {
                override fun addNotify() {
                    super.addNotify()
                    val canvas = this
                    SwingUtilities.invokeLater { runCatching { state.attachVideo(Native.getComponentID(canvas)) } }
                }
            }.apply { background = java.awt.Color.BLACK }
        },
    )
}

@Composable
private fun PlayerBar(state: DesktopState, p: Playing, expanded: Boolean, fullscreen: Boolean, setExpanded: (Boolean) -> Unit, setFullscreen: (Boolean) -> Unit) {
    val look = LocalLook.current
    Surface(color = look.glass, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.drawBehind {
        drawLine(look.glassEdge, androidx.compose.ui.geometry.Offset(0f, 0.5f), androidx.compose.ui.geometry.Offset(size.width, 0.5f), 1.dp.toPx())
    }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(p.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val pos = p.offset + p.pos
                Text(listOfNotNull(
                    when (p.mode) { "live" -> if (state.tsShifted()) state.tsBarText() else T("Live") + (p.sub.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""); "reclive" -> p.sub; else -> T("%s of %s", Fmt.duration(pos), Fmt.duration(p.recording?.durationS ?: p.duration)) },
                    if (p.buffering) T("buffering…") else if (p.cacheS > 1) T("buffer %s s", p.cacheS.toInt()) else null,
                ).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (p.mode == "live") {
                // pause & rewind (the Pi's buffer): the programme's start, 30 s back / forward, back to live
                if (state.tsOk) {
                    state.tsProgramme()?.let { prog -> TextButton(onClick = { state.tsPlay(prog.start) }) { Text("⏮ " + uk.berrie.tv.data.T("Start")) } }
                    IconButton(onClick = { state.tsSeek(-uk.berrie.tv.data.Timeshift.STEP) }) { Icon(Icons.Filled.Replay30, uk.berrie.tv.data.T("30 s back (←)")) }
                    if (state.tsShifted()) IconButton(onClick = { state.tsSeek(uk.berrie.tv.data.Timeshift.STEP) }) { Icon(Icons.Filled.Forward30, uk.berrie.tv.data.T("30 s forward (→)")) }
                }
                if (state.tsShifted()) FilledTonalButton(onClick = { state.tsLive() }) { Text("● " + T("Live"), color = MaterialTheme.colorScheme.error) }
                IconButton(onClick = { if (!expanded) setExpanded(true); state.channelList = !state.channelList }) { Icon(Icons.AutoMirrored.Filled.List, T("Channel list (C)")) }
                IconButton(onClick = { state.zap(-1) }) { Icon(Icons.Filled.KeyboardArrowDown, T("Previous channel")) }
                IconButton(onClick = { state.zap(1) }) { Icon(Icons.Filled.KeyboardArrowUp, T("Next channel")) }
                // the info panel of the match on this channel (I) and the split screen
                if (state.liveInfo.current.collectAsState().value != null) TextButton(onClick = { if (!expanded) setExpanded(true); state.togglePanel() }) { Text("ℹ " + T("Match info")) }
                if (!state.split.active) TextButton(onClick = { state.split.picker = true }) { Text("⧉ " + T("Second screen")) }
            }
            if (p.mode == "film" || p.mode == "adult") {
                IconButton(onClick = { state.seek(-10) }) { Icon(Icons.Filled.Replay10, T("10 s back")) }
                IconButton(onClick = { state.seek(30) }) { Icon(Icons.Filled.Forward30, T("30 s forward")) }
            }
            if (p.mode == "reclive") {
                // a recording that is being recorded: the timeshift of the growing file
                IconButton(onClick = { state.recLiveSeek(-60.0) }) { Icon(Icons.Filled.Replay30, T("1 min back (←)")) }
                IconButton(onClick = { state.recLiveSeek(60.0) }) { Icon(Icons.Filled.Forward30, T("1 min forward (→)")) }
                FilledTonalButton(onClick = { state.recLiveLive() }) { Text("● " + T("Live"), color = MaterialTheme.colorScheme.error) }
            }
            // a recording first: the split screen too (live channels or another recording next to it)
            if ((p.mode == "recording" || p.mode == "reclive") && !state.split.active) TextButton(onClick = { state.split.picker = true }) { Text("⧉ " + T("Second screen")) }
            if (p.mode == "recording") {
                state.adNow?.let { FilledTonalButton(onClick = { state.skipAds() }) { Text(T("⏭ Skip ads")) } }
                p.recording?.markers?.forEach { m -> FilledTonalButton(onClick = { state.playRecording(p.recording, m.byte, m.at - p.recording.start) }) { Text("▶ ${m.label}") } }
                IconButton(onClick = { state.seek(-10) }) { Icon(Icons.Filled.Replay10, T("10 s back")) }
                IconButton(onClick = { state.seek(30) }) { Icon(Icons.Filled.Forward30, T("30 s forward")) }
            }
            val paused = if (p.mode == "live") state.tsPausedAt != null || p.paused else p.paused
            IconButton(onClick = { state.pause() }) { Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (paused) T("Play (Space)") else T("Pause (Space)")) }
            IconButton(onClick = { state.audioTrack() }) { Icon(Icons.AutoMirrored.Filled.VolumeUp, T("Audio track")) }
            SubtitleButton(state)
            CastButton(state, p)
            IconButton(onClick = { if (fullscreen) setFullscreen(false); state.toggleMini() }) { Icon(Icons.Filled.BrandingWatermark, T("Mini player")) }
            IconButton(onClick = { setExpanded(!expanded) }) { Icon(Icons.Filled.PictureInPictureAlt, if (expanded) T("Hide the picture (keeps playing)") else T("Show the picture")) }
            IconButton(onClick = { if (!expanded) setExpanded(true); setFullscreen(!fullscreen) }) { Icon(if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, T("Full screen")) }
            IconButton(onClick = { state.stop() }) { Icon(Icons.Filled.Close, T("Stop")) }
            ClockText(Modifier.padding(start = 8.dp))
        }
    }
}

/** Under the picture of the mini player: play/pause, back to the full window, stop. */
@Composable
private fun MiniBar(state: DesktopState, p: Playing) {
    val look = LocalLook.current
    Surface(color = look.glass, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().height(MiniPlayer.BAR.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(p.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton(onClick = { state.pause() }) { Icon(if (p.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (p.paused) T("Play") else T("Pause")) }
            IconButton(onClick = { state.mini = false }) { Icon(Icons.Filled.OpenInFull, T("Back to the full window")) }
            IconButton(onClick = { state.stop() }) { Icon(Icons.Filled.Close, T("Stop")) }
        }
    }
}

/** In full screen, while an ad break of a recording plays: "⏭ Skip ads" (Enter presses it too). */
@Composable
private fun SkipAdsBar(state: DesktopState) {
    val look = LocalLook.current
    Surface(color = look.panel, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            Button(onClick = { state.skipAds() }) { Text(T("⏭ Skip ads") + " (Enter)") }
        }
    }
}

/** "Did you like it?": like / don't like, a why in your own words, Save or Not now. */
@Composable
private fun RateBar(state: DesktopState, item: uk.berrie.tv.data.RateAsk) {
    val R = uk.berrie.tv.data.Rate
    val look = LocalLook.current
    var why by remember(item.key) { mutableStateOf("") }
    var like by remember(item.key) { mutableStateOf<Boolean?>(null) }
    var sug by remember(item.key) { mutableStateOf<List<uk.berrie.tv.data.Suggestion>>(emptyList()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(item.key) {                           // "maybe you like these"
        val api = state.api ?: return@LaunchedEffect
        sug = runCatching { api.suggestions(item.title, item.year).items }.getOrElse { emptyList() }
    }
    Surface(color = look.panel, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(R.title(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(item.title + if (item.year.isNotBlank()) " (${item.year})" else "", style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                androidx.compose.material3.FilterChip(selected = like == true, onClick = { like = true }, label = { Text(R.like()) })
                androidx.compose.material3.FilterChip(selected = like == false, onClick = { like = false }, label = { Text(R.dislike()) })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedTextField(why, { why = it.take(uk.berrie.tv.data.Picks.NOTE_MAX) },
                    placeholder = { Text(R.hint(like)) }, singleLine = true, modifier = Modifier.weight(1f))
                Button(enabled = like != null, onClick = { state.answerRate(if (like == true) "like" else "dislike", why) }) { Text(T("Save")) }
                TextButton(onClick = { state.answerRate("skip") }) { Text(R.notNow()) }
            }
            if (sug.isNotEmpty()) {
                Text(T("Maybe you like these:"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sug.take(4).forEach { s ->
                        val f = uk.berrie.tv.data.TodayFor.suggestionFilm(s, state.films?.items ?: emptyList())
                        Column(Modifier.width(84.dp).clickable {
                            if (f.vod == null) state.say(T("\u201c%s\u201d cannot be played", s.title)) else state.playFilm(f)
                        }) {
                            FilmPoster(f, s.poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false)
                            Text(s.title, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Text(R.note(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Next episode in 10 s": Play now / Cancel (Esc cancels too). */
@Composable
private fun NextEpisodeBar(state: DesktopState, n: NextUp) {
    val look = LocalLook.current
    Surface(color = look.panel, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(T("Next episode in %s s", n.left), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text(n.show.title + " · " + uk.berrie.tv.data.Series.episodeCode(n.episode) + (n.episode.title.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = { state.playNext() }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Play now")) }
            TextButton(onClick = { state.cancelNext() }) { Text(T("Cancel (Esc)")) }
        }
    }
}

/**
 * The channel list beside the playing picture: the same tabs as Live TV, opening on the group
 * of the channel playing (Compose cannot draw over mpv's native window, so it sits next to it).
 */
@Composable
private fun ChannelPanel(state: DesktopState, p: Playing, onClose: () -> Unit) {
    val tabs = remember(state.groups, state.watch, state.settings.hiddenGroups) { state.channelTabs() }
    val playingKey = p.group?.key
    var chosen by remember { mutableStateOf(Tabs.pick(tabs, tabs.firstOrNull { t -> t.key != Tabs.FAVOURITES && t.channels.any { it.key == playingKey } }?.key ?: state.settings.liveTab)) }
    val tab = tabs.firstOrNull { it.key == chosen } ?: tabs.firstOrNull()
    val listState = rememberLazyListState()
    LaunchedEffect(tab?.key) {
        var index = 0                                      // a heading item, then the channels, per section
        for (sec in tab?.sections ?: emptyList()) {
            val j = sec.items.indexOfFirst { it.key == playingKey }
            if (j >= 0) { listState.scrollToItem((index + j).coerceAtLeast(0)); return@LaunchedEffect }
            index += 1 + sec.items.size
        }
    }
    val splitOn = state.split.active
    if (splitOn) SplitStatusLoop(state)
    val look = LocalLook.current
    Column(Modifier.width(380.dp).fillMaxHeight().background(MaterialTheme.colorScheme.background).background(look.glass).padding(top = 8.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(T("Channels"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, T("Close the channel list")) }
        }
        ChannelTabsRow(tabs, tab?.key, { chosen = it }, Modifier.padding(horizontal = 12.dp))
        LazyColumn(state = listState, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            tab?.sections?.forEach { sec ->
                item(key = "h${sec.title}") { if (tab.sections.size > 1) SectionTitle(sec.title, "${sec.items.size}") }
                items(sec.items, key = { "${sec.title}|${it.key}" }) { g ->
                    // split screen open: which channels can replace the first screen now (per server), and why not
                    val pa = if (splitOn) uk.berrie.tv.data.SourceLogic.availability(state.split.pickStatus, g, false, emptyList(), freeing = p.group?.source) else null
                    ChannelRow(state, g, playing = g.key == playingKey, avail = pa, onBlocked = { state.split.message = it })
                }
            }
        }
    }
}

@Composable
private fun SoonDialog(state: DesktopState, u: uk.berrie.tv.data.Upcoming, onDismiss: () -> Unit) {
    val g = u.channelId?.let { state.groupOf(it) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T("Recording at ") + (u.start?.let { Fmt.time(it) } ?: "")) },
        text = {
            Column(Modifier.width(460.dp)) {
                Text(u.title, style = MaterialTheme.typography.titleMedium)
                if (u.channel.isNotBlank()) Text(u.channel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(T("The recording takes the stream when it starts. A recording on the channel you are watching shares it; with Watch & record the player switches to the recording if it is on another channel."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                    if (g != null) Button(onClick = { onDismiss(); state.playLive(g); u.id?.let { state.follow(it) } }) { Text(T("Watch & record")) }
                    if (u.canCancel || (u.id == null && u.rule != null)) OutlinedButton(onClick = { onDismiss(); state.cancel(u) }) { Text(T("Cancel recording"), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Let it record")) } },
    )
}

/** The server cannot be reached (ServerWatchDesktop.kt); it goes away by itself when the server is back. */
@Composable
private fun ServerDownBanner(since: Double) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(uk.berrie.tv.data.ServerWatch.downText(uk.berrie.tv.ui.common.Fmt.time(since)),
            color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun UpdateBanner(state: DesktopState, rel: DesktopRelease) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(T("Berrie TV %s is ready to install.", rel.version), color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.weight(1f))
        Button(onClick = { state.update = rel }) { Text(T("Update")) }
        TextButton(onClick = { state.updateBanner = null }) { Text(T("Later")) }
    }
}

@Composable
private fun UpdateDialog(state: DesktopState, rel: DesktopRelease, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T("Update %s", rel.version)) },
        text = { Text(rel.notes.ifBlank { T("A newer version of Berrie TV is available.") }) },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch { state.say(runCatching { Updater.install(state, rel) }.getOrElse { it.message ?: T("Update failed") }); busy = false; onDismiss() }
            }) { Text(if (busy) T("Downloading…") else T("Install")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(T("Later")) } },
    )
}


