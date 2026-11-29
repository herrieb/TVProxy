package uk.berrie.tv.ui.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.appState
import uk.berrie.tv.data.AppRelease
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.LoginScreen
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.tv.TvActivity

class PhoneActivity : ComponentActivity() {
    private var startTab by mutableIntStateOf(0)
    private var startUpcoming by mutableStateOf(false)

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

    private fun readDeepLink(i: Intent?) {
        when (i?.data?.host) {
            "live" -> startTab = 0
            "guide" -> startTab = 1
            "recordings" -> { startTab = 2; startUpcoming = false }
            "upcoming" -> { startTab = 2; startUpcoming = true }
        }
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

    @Composable
    private fun Main(state: AppState) {
        var tab by rememberSaveable { mutableIntStateOf(startTab) }
        var guideKey by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(startTab) { tab = startTab }
        val snack = remember { SnackbarHostState() }
        val message by state.message.collectAsState()
        val online by state.online.collectAsState()
        var update by remember { mutableStateOf<AppRelease?>(null) }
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
                    listOf(
                        Triple("Live", Icons.Filled.LiveTv, 0), Triple("Guide", Icons.Filled.CalendarMonth, 1),
                        Triple("Recordings", Icons.Filled.VideoLibrary, 2), Triple("More", Icons.Filled.Menu, 3),
                    ).forEach { (label, icon, i) ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, label) }, label = { Text(label) })
                    }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (!online) Text(
                    "Offline – showing the last known data", color = Color.Black, fontSize = 12.sp,
                    modifier = Modifier.background(Palette.amber).padding(horizontal = 12.dp, vertical = 4.dp),
                )
                when (tab) {
                    0 -> LiveScreen(state) { g -> guideKey = g.key; tab = 1 }
                    1 -> GuideScreen(state, guideKey)
                    2 -> RecordingsScreen(state, startUpcoming)
                    else -> MoreScreen(state)
                }
            }
        }
        update?.let { rel ->
            val scope = androidx.compose.runtime.rememberCoroutineScope()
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

/** "● Stream free" / "● Recording PSV – AZ until 22:05" (L8). */
@Composable
fun StatusChip(status: StreamStatus, onClick: () -> Unit = {}) {
    val (color, text) = statusText(status)
    Row(
        Modifier.clickable(onClick = onClick).background(Palette.surface2, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Text(text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

fun statusText(s: StreamStatus): Pair<Color, String> = when {
    s.state == "recording" && s.recording != null -> Palette.red to "Recording ${s.recording.title} until ${Fmt.time(s.recording.end)}"
    s.state == "recording" -> Palette.red to "Stream in use by the recorder"
    s.state == "watching" -> {
        val v = s.streams.firstOrNull { it.kind == "viewer" }
        Palette.amber to ("Watching" + (v?.let { " ${it.channel}" + if (it.mine) " (you)" else "" } ?: ""))
    }
    s.startingSoon && s.nextRecording != null -> Palette.amber to "Recording ${s.nextRecording.title} starts at ${Fmt.time(s.nextRecording.start)}"
    else -> Palette.green to ("Stream free" + (s.nextRecording?.let { " · next rec. ${Fmt.dayTime(it.start)}" } ?: ""))
}
