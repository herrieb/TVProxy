package uk.berrie.tv.ui.phone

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
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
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
import uk.berrie.tv.ui.common.LoginScreen
import uk.berrie.tv.ui.tv.TvActivity

class PhoneActivity : ComponentActivity() {
    private var startTab by mutableIntStateOf(0)
    private var startUpcoming by mutableStateOf(false)
    private var tabRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        // a TV box that starts the phone launcher entry gets the TV interface
        if (AppState.isTv(this)) {
            startActivity(Intent(this, TvActivity::class.java)); finish(); return
        }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        readDeepLink(intent)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val state = appState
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
            "live" -> startTab = 0
            "guide" -> startTab = 1
            "recordings" -> { startTab = 2; startUpcoming = false }
            "upcoming" -> { startTab = 2; startUpcoming = true }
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

    @Composable
    private fun Root(state: AppState) {
        val session by state.session.collectAsState()
        when (val s = session) {
            SessionState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is SessionState.SignedOut -> Scaffold { pad -> Box(Modifier.padding(pad)) { LoginScreen(state, s) } }
            is SessionState.SignedIn -> Main(state)
        }
    }

    private data class Dest(val label: String, val selected: ImageVector, val unselected: ImageVector)

    private val dests = listOf(
        Dest("Live", Icons.Filled.LiveTv, Icons.Outlined.LiveTv),
        Dest("Guide", Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth),
        Dest("Recordings", Icons.Filled.VideoLibrary, Icons.Outlined.VideoLibrary),
        Dest("More", Icons.Filled.MoreHoriz, Icons.Outlined.MoreHoriz),
    )

    @Composable
    private fun Main(state: AppState) {
        var tab by rememberSaveable { mutableIntStateOf(startTab) }
        var guideKey by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(tabRequest) { tab = startTab }
        val snack = remember { SnackbarHostState() }
        val message by state.message.collectAsState()
        val online by state.online.collectAsState()
        var update by remember { mutableStateOf<AppRelease?>(null) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(message) {
            message?.let { snack.showSnackbar(it); state.say(null) }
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
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                NavigationBar {
                    dests.forEachIndexed { i, d ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i },
                            icon = { Icon(if (tab == i) d.selected else d.unselected, d.label) },
                            label = { Text(d.label) },
                        )
                    }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (!online) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CloudOff, null, Modifier.size(16.dp))
                        Text("  Offline – showing the last known data", style = MaterialTheme.typography.labelMedium)
                    }
                }
                when (tab) {
                    0 -> LiveScreen(state) { g -> guideKey = g.key; tab = 1 }
                    1 -> GuideScreen(state, guideKey)
                    2 -> RecordingsScreen(state, startUpcoming)
                    else -> MoreScreen(state)
                }
            }
        }
        update?.let { rel ->
            AlertDialog(
                onDismissRequest = { update = null },
                title = { Text("Update ${rel.version}") },
                text = { Text(rel.notes.ifBlank { "A newer version of the app is available." }) },
                confirmButton = {
                    TextButton(onClick = {
                        update = null
                        scope.launch { state.api?.let { api -> state.say(runCatching { Actions.installUpdate(this@PhoneActivity, api, rel) }.getOrElse { it.message }) } }
                    }) { Text("Install") }
                },
                dismissButton = { TextButton(onClick = { update = null }) { Text("Later") } },
            )
        }
    }
}
