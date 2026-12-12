package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uk.berrie.tv.appState
import uk.berrie.tv.data.AppRelease
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.AuroraBackground
import uk.berrie.tv.ui.common.LocalLook
import uk.berrie.tv.ui.common.drawPill
import uk.berrie.tv.ui.common.glassBar
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import uk.berrie.tv.ui.common.LoginScreen
import uk.berrie.tv.ui.tv.TvActivity

class PhoneActivity : ComponentActivity() {
    private companion object {
        const val TODAY = 0
        const val LIVE = 1
        const val GUIDE = 2
        const val RECORDINGS = 3
        const val FILMS = 4
        const val MORE = 5
        /** The radio screen: opened from More (not in the navigation bar). */
        const val RADIO = 6
        /** The locked Adult section: opened from More (only when the server offers it). */
        const val ADULT = 7
        /** Search everything: opened from More (and the Guide's Search). */
        const val SEARCH = 8
        /** Ask Berrie: opened from More (and the voice screen's "Ask Berrie"). */
        const val ASK = 9
        /** Berrie picks: opened from More and from its card on Today. */
        const val PICKS = 10
        /** Sport: opened from More and from "Games of today" on Today. */
        const val SPORT = 11
        /** The phone as a remote for a TV (More → Remote, and the button on Live TV). */
        const val REMOTE = 12
    }
    private var startTab by mutableIntStateOf(0)
    private var startUpcoming by mutableStateOf(false)
    private var tabRequest by mutableIntStateOf(0)
    private var soon by mutableStateOf<Soon?>(null)
    /** The "New version" notification was tapped: check and offer the update at once. */
    private var updateRequest by mutableIntStateOf(0)

    /** "Recording in 5 minutes" choice, from the notification. */
    data class Soon(val id: Long, val title: String, val channel: String, val channelId: Long, val start: Double,
                    val ruleId: Long, val ruleKey: String, val canCancel: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // a TV box that starts the phone launcher entry gets the TV interface
        // (super.onCreate() has to run first, or Android kills the app)
        if (AppState.isTv(this)) {
            startActivity(Intent(this, TvActivity::class.java).setData(intent?.data)); finish(); return
        }
        readDeepLink(intent)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val state = appState
        if (savedInstanceState == null) state.showAdult(false)       // a fresh start: Adult hidden until switched on
        // §12: Google Cast (no Google Play services: nothing, the Cast buttons stay hidden)
        uk.berrie.tv.cast.GoogleCast.context(this)
        setContent { AppTheme { Root(state) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readDeepLink(intent)
    }

    /** tvproxy://live|guide|recordings|upcoming, and tvproxy://play/... from notifications. */
    private fun readDeepLink(i: Intent?) {
        val uri = i?.data ?: return
        when (uri.host) {
            "today" -> startTab = TODAY
            "live" -> startTab = LIVE
            "guide" -> startTab = GUIDE
            "recordings" -> { startTab = RECORDINGS; startUpcoming = false }
            "upcoming" -> { startTab = RECORDINGS; startUpcoming = true }
            "films" -> startTab = FILMS
            "radio" -> startTab = RADIO
            "search" -> startTab = SEARCH
            "picks" -> startTab = PICKS
            "sport" -> {
                startTab = SPORT
                // a goal notification: its match page
                uri.getQueryParameter("match")?.takeIf { it.isNotBlank() }?.let { id ->
                    val state = appState
                    state.launch {
                        withTimeoutOrNull(20_000) { state.session.first { it is SessionState.SignedIn } } ?: return@launch
                        state.sport.openMatch(uk.berrie.tv.data.SportMatch(id = id))
                    }
                }
            }
            "update" -> { updateRequest++; return }
            "ask" -> {
                startTab = ASK
                // a question spoken on the voice screen: asked once signed in
                uri.getQueryParameter("q")?.takeIf { it.isNotBlank() }?.let { q ->
                    val state = appState
                    state.launch {
                        withTimeoutOrNull(20_000) { state.session.first { it is SessionState.SignedIn } } ?: return@launch
                        withTimeoutOrNull(10_000) { state.profiles.first { it != null } }
                        state.askBerrie(q)
                    }
                }
            }
            "soon" -> {
                fun q(k: String) = uri.getQueryParameter(k) ?: ""
                soon = Soon(q("id").toLongOrNull() ?: -1, q("title"), q("channel"), q("channel_id").toLongOrNull() ?: -1,
                    q("start").toDoubleOrNull() ?: 0.0, q("rule_id").toLongOrNull() ?: -1, q("rule_key"), q("can_cancel") == "true")
            }
            "play" -> {
                val state = appState
                // wait until the session, channels and library are there, then start the player
                state.launch {
                    withTimeoutOrNull(20_000) { state.session.first { it is SessionState.SignedIn } } ?: return@launch
                    when (uri.path) {
                        "/live" -> {
                            val key = uri.getQueryParameter("key") ?: return@launch
                            withTimeoutOrNull(15_000) { state.groups.first { it.isNotEmpty() } }
                            if (state.groupByKey(key) != null) PlayerActivity.live(this@PhoneActivity, key)
                        }
                        "/recording" -> {
                            val id = uri.getQueryParameter("id")?.toLongOrNull() ?: return@launch
                            withTimeoutOrNull(15_000) { state.library.first { l -> l?.any { it.id == id } == true } }
                            if (state.library.value?.any { it.id == id } == true) PlayerActivity.recording(this@PhoneActivity, id, resume = true)
                        }
                        "/follow" -> followRecording(state, uri.getQueryParameter("id")?.toLongOrNull() ?: -1,
                            uri.getQueryParameter("channel_id")?.toLongOrNull() ?: -1, uri.getQueryParameter("title") ?: "")
                        "/reclive" -> {
                            val id = uri.getQueryParameter("id")?.toLongOrNull() ?: return@launch
                            PlayerActivity.recordingLive(this@PhoneActivity, id, uri.getQueryParameter("title") ?: "")
                        }
                    }
                }
            }
        }
        tabRequest++
    }

    /** Watch & record: the channel now, the recording (no provider stream) once it starts. */
    private suspend fun followRecording(state: AppState, id: Long, channelId: Long, title: String) {
        withTimeoutOrNull(15_000) { state.groups.first { it.isNotEmpty() } }
        val running = state.status.value.recording?.takeIf { state.status.value.state == "recording" && it.id == id }
        val g = state.groupOf(channelId)
        when {
            running != null -> PlayerActivity.recordingLive(this, id, running.title)
            g != null -> PlayerActivity.live(this, g.key, follow = id)
            else -> state.say(T("“%s” is not on one of your channels; open it under Upcoming once it records", title))
        }
    }

    @Composable
    private fun Root(state: AppState) {
        val session by state.session.collectAsState()
        AuroraBackground {
            when (val s = session) {
                SessionState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is SessionState.SignedOut -> Scaffold(containerColor = Color.Transparent) { pad -> Box(Modifier.padding(pad)) { LoginScreen(state, s) } }
                is SessionState.SignedIn -> Main(state)
            }
        }
    }

    private data class Dest(val label: String, val selected: ImageVector, val unselected: ImageVector)

    private val dests get() = listOf(
        Dest(T("Today"), Icons.Filled.Today, Icons.Outlined.Today),
        Dest(T("Live"), Icons.Filled.LiveTv, Icons.Outlined.LiveTv),
        Dest(T("Guide"), Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth),
        Dest(T("Recordings"), Icons.Filled.VideoLibrary, Icons.Outlined.VideoLibrary),
        Dest(T("Films"), Icons.Filled.Movie, Icons.Outlined.Movie),
        Dest(T("More"), Icons.Filled.MoreHoriz, Icons.Outlined.MoreHoriz),
    )

    @Composable
    private fun Main(state: AppState) {
        var tab by rememberSaveable { mutableIntStateOf(startTab) }
        var guideKey by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(tabRequest) { tab = startTab }
        val snack = remember { SnackbarHostState() }
        val message by state.message.collectAsState()
        val online by state.online.collectAsState()
        // a kids profile: no Recordings (webOS: no Recordings and no Settings in its menu)
        val kid = state.profile.collectAsState().value?.kid == true
        LaunchedEffect(kid) { if (kid && (tab == RECORDINGS || tab == ADULT)) tab = TODAY }
        var update by remember { mutableStateOf<AppRelease?>(null) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(message) {
            message?.let { snack.showSnackbar(it); state.say(null) }
        }
        LaunchedEffect(updateRequest) {
            if (updateRequest == 0) return@LaunchedEffect
            withTimeoutOrNull(20_000) { state.session.first { it is SessionState.SignedIn } }
            update = Actions.checkUpdate(state) ?: run { state.say(T("The app is up to date (%s)", uk.berrie.tv.BuildConfig.VERSION_NAME)); null }
        }
        LaunchedEffect(Unit) {
            // once a day: is there a newer APK on the server?
            val last = state.sessions.updateCheckedAt()
            if (System.currentTimeMillis() - last > 86_400_000L) {
                update = Actions.checkUpdate(state)
                state.sessions.setUpdateCheckedAt(System.currentTimeMillis())
            }
        }
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                val look = LocalLook.current
                NavigationBar(Modifier.glassBar(edgeAtTop = true), containerColor = Color.Transparent, tonalElevation = 0.dp) {
                    dests.withIndex().filter { !(kid && it.index == RECORDINGS) }.forEach { (i, d) ->
                        // the selected item: the red gradient pill with a glow, drawn behind the icon
                        // (in place of the flat indicator) so the layout stays the same
                        val shown by animateFloatAsState(if (tab == i) 1f else 0f, label = "nav")
                        NavigationBarItem(
                            selected = tab == i || ((tab == RADIO || tab == ADULT || tab == SEARCH || tab == ASK || tab == PICKS || tab == SPORT || tab == REMOTE) && i == dests.lastIndex), onClick = { tab = i },
                            alwaysShowLabel = false,     // six destinations: the label of the chosen one
                            icon = {
                                Icon(if (tab == i) d.selected else d.unselected, d.label,
                                    Modifier.drawBehind {
                                        val w = 64.dp.toPx(); val h = 32.dp.toPx()
                                        translate((size.width - w) / 2, (size.height - h) / 2) {
                                            drawPill(look, Size(w, h), shown)
                                        }
                                    })
                            },
                            label = { Text(d.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = Color.Transparent,
                                selectedIconColor = look.onSelected,
                                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (!online) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CloudOff, null, Modifier.size(16.dp))
                        Text("  " + T("Offline – showing the last known data"), style = MaterialTheme.typography.labelMedium)
                    }
                }
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        TODAY -> TodayScreen(state, openPicks = { tab = PICKS }, openSport = { tab = SPORT }) { tab = RECORDINGS }
                        LIVE -> LiveScreen(state, openRemote = { tab = REMOTE }) { g -> guideKey = g.key; tab = GUIDE }
                        GUIDE -> GuideScreen(state, guideKey)
                        RECORDINGS -> RecordingsScreen(state, startUpcoming)
                        FILMS -> FilmsScreen(state)
                        RADIO -> RadioScreen(state) { tab = MORE }
                        ADULT -> AdultScreen(state) { tab = MORE }
                        SEARCH -> SearchScreen(state, back = { tab = MORE })
                        ASK -> AskScreen(state) { tab = MORE }
                        PICKS -> PicksScreen(state, back = { tab = MORE }, openToday = { tab = TODAY })
                        SPORT -> SportScreen(state) { tab = MORE }
                        REMOTE -> RemoteScreen(state) { tab = MORE }
                        else -> MoreScreen(state, openRadio = { tab = RADIO }, openAdult = { tab = ADULT }, openSearch = { tab = SEARCH }, openAsk = { tab = ASK },
                            openPicks = { tab = PICKS }, openSport = { state.sport.openDay(); tab = SPORT }, openRemote = { tab = REMOTE })
                    }
                    // a goal (docs/API_DEC12.md A): a banner at the top; a tap opens the match page
                    uk.berrie.tv.ui.common.GoalBannerBar(state.follow, Modifier.align(Alignment.TopCenter)) { m -> state.sport.openMatch(m); tab = SPORT }
                }
                // §12: what a Cast device plays (tap: the full remote)
                uk.berrie.tv.cast.GoogleCastBar()
                // the radio's play bar, on every screen while it plays
                RadioBar()
            }
            androidx.activity.compose.BackHandler(enabled = tab == RADIO || tab == SEARCH || tab == ASK || tab == PICKS) { tab = MORE }
        }
        soon?.let { s -> SoonDialog(state, s) { soon = null } }
        uk.berrie.tv.ui.common.ErrorReportsDialog(state)
        // family profiles: who is watching, a profile's settings, the parent PIN, "Time's up"
        uk.berrie.tv.ui.common.FamilyDialogs(state)
        update?.let { rel ->
            AlertDialog(
                onDismissRequest = { update = null },
                title = { Text(T("Update %s", rel.version)) },
                text = { Text(rel.notes.ifBlank { T("A newer version of the app is available.") }) },
                confirmButton = {
                    TextButton(onClick = {
                        update = null
                        scope.launch { state.api?.let { api -> state.say(runCatching { Actions.installUpdate(this@PhoneActivity, api, rel) }.getOrElse { it.message }) } }
                    }) { Text(T("Install")) }
                },
                dismissButton = { TextButton(onClick = { update = null }) { Text(T("Later")) } },
            )
        }
    }

    @Composable
    private fun SoonDialog(state: AppState, s: Soon, onDismiss: () -> Unit) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(Icons.Filled.FiberManualRecord, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(T("Recording at ") + uk.berrie.tv.ui.common.Fmt.time(s.start)) },
            text = {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    Text(s.title, style = MaterialTheme.typography.titleMedium)
                    if (s.channel.isNotBlank()) Text(s.channel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(T("The recording takes the provider stream when it starts. Whatever is being watched then stops, unless it is watched from the recording."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Button(onClick = { onDismiss(); state.launch { followRecording(state, s.id, s.channelId, s.title) } },
                        enabled = s.channelId > 0, modifier = Modifier.fillMaxWidth()) { Text(T("Watch & record")) }
                    if (s.canCancel) OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                        busy = true
                        scope.launch {
                            val r = state.attempt { api -> if (s.id > 0) api.cancel(s.id) else api.skip(s.ruleId, s.ruleKey) }
                            state.refreshUpcoming(); state.refreshStatus()
                            state.say(r.fold({ "“" + s.title + T("” will not be recorded") }, { it.message?.let { m -> T(m) } ?: T("Could not cancel") }))
                            onDismiss()
                        }
                    }) { Text(T("Cancel recording"), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(T("Let it record")) } },
        )
    }
}
