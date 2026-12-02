package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AdultItem
import uk.berrie.tv.data.AdultPin

// The locked Adult section, in the navigation only when GET /adult says it is available. The PIN
// gives a key (POST /adult/unlock) that is kept in memory (Api.adultKey) for this app session only.

/** What the Adult screen shows: the category and its videos (or the search results). */
@Stable
private class AdultBrowser(private val state: DesktopState) {
    var category by mutableStateOf<String?>(null)
    var items by mutableStateOf<List<AdultItem>?>(null)
    var query by mutableStateOf("")
    var busy by mutableStateOf(false)
    private var searching = false

    suspend fun load(cat: String) {
        category = cat; items = null; searching = false
        items = state.guard { it.adultItems(cat) }?.items ?: emptyList()
    }

    /** Search from 2 letters; shorter: the category again. */
    suspend fun search(q: String) {
        if (q.trim().length < 2) { if (searching) category?.let { load(it) }; return }
        searching = true
        items = state.guard { it.adultSearch(q.trim()) }?.items ?: emptyList()
    }

    /** Fills the category with videos again (it takes a while on the server). */
    suspend fun refresh() {
        val cat = category ?: return
        busy = true
        val r = state.guard { it.adultRefresh(cat) }
        busy = false
        r?.let { state.say(T("%s videos", it.videos) + if (it.failed.isNotEmpty()) " " + T("· failed: %s", it.failed.joinToString()) else "") }
        state.refreshAdult()
        load(cat)
    }
}

@Composable
fun AdultScreen(state: DesktopState) {
    val info = state.adult
    val scope = rememberCoroutineScope()
    val b = remember { AdultBrowser(state) }
    var unlock by remember { mutableStateOf(false) }
    var changePin by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state.refreshAdult(); if (!state.adult.unlocked) unlock = true }
    val cats = info.categories
    LaunchedEffect(cats, info.unlocked) {
        if (info.unlocked && (b.category == null || cats.none { it.id == b.category })) cats.firstOrNull()?.let { b.load(it.id) }
    }
    // searches as you type (a little after the last key)
    LaunchedEffect(b.query) {
        if (b.category == null) return@LaunchedEffect
        delay(400)
        b.search(b.query)
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(T("Adult")) {
            if (info.unlocked) {
                SearchField(b.query, { b.query = it }, T("Search the videos"), Modifier.width(320.dp))
                IconButton(onClick = { scope.launch { b.refresh() } }, enabled = !b.busy) { Icon(Icons.Filled.Refresh, T("Refresh this category")) }
                IconButton(onClick = { changePin = true }) { Icon(Icons.Filled.Password, T("Change PIN")) }
            }
        }
        if (!info.unlocked) {
            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Empty(Icons.Filled.Lock, T("Locked"))
                Button(onClick = { unlock = true }) { Text(T("Enter the PIN")) }
            }
        } else {
            if (cats.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 6.dp)) {
                items(cats, key = { "ac:${it.id}" }) { c ->
                    Pill(c.id == b.category && b.query.trim().length < 2, { b.query = ""; scope.launch { b.load(c.id) } }) {
                        Text(if (c.count > 0) "${c.name} (${c.count})" else c.name, maxLines = 1)
                    }
                }
            }
            val items = b.items
            when {
                b.busy -> Empty(Icons.Filled.Refresh, T("Refreshing… this takes a while"))
                cats.isEmpty() -> Empty(Icons.Filled.Lock, T("No categories"))
                items == null -> Empty(Icons.Filled.Lock, T("Loading…"))
                items.isEmpty() -> Empty(Icons.Filled.SearchOff, if (b.query.trim().length >= 2) T("Nothing matches “%s”", b.query) else T("No videos yet: Refresh fills this category"))
                else -> {
                    val grid = rememberLazyGridState()
                    LaunchedEffect(b.category, b.query) { grid.scrollToItem(0) }
                    LazyVerticalGrid(GridCells.Adaptive(240.dp), state = grid, contentPadding = PaddingValues(24.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(items, key = { "a:${it.id}" }) { item -> AdultCard(item) { state.playAdult(item) } }
                    }
                }
            }
        }
    }
    if (unlock) UnlockDialog(state, onUnlocked = { unlock = false }, onDismiss = { unlock = false })
    if (changePin) ChangePinDialog(state) { changePin = false }
}

/** A video: the 16:9 picture with its length, the title under it. */
@Composable
private fun AdultCard(item: AdultItem, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.tappable(shape, onClick).glass(shape).padding(8.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(PosterGradient)) {
            if (item.poster.isNotBlank()) AsyncImage(item.poster, item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val d = AdultPin.duration(item.durationS)
            if (d.isNotEmpty()) Text(d, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color(0xD90D1220), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
    }
}

private val PIN_KEYS = mapOf(
    Key.Zero to "0", Key.One to "1", Key.Two to "2", Key.Three to "3", Key.Four to "4",
    Key.Five to "5", Key.Six to "6", Key.Seven to "7", Key.Eight to "8", Key.Nine to "9",
    Key.NumPad0 to "0", Key.NumPad1 to "1", Key.NumPad2 to "2", Key.NumPad3 to "3", Key.NumPad4 to "4",
    Key.NumPad5 to "5", Key.NumPad6 to "6", Key.NumPad7 to "7", Key.NumPad8 to "8", Key.NumPad9 to "9",
    Key.Backspace to PinPad.BACK, Key.Enter to PinPad.OK, Key.NumPadEnter to PinPad.OK,
)

/** A PIN pad: [AdultPin.LENGTH] digits (buttons or the keyboard), then [onPin]; [error] under the dots. */
@Composable
internal fun PinDialog(title: String, error: String?, onPin: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember(title) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun press(k: String) { val s = PinPad.press(pin, k); pin = s.pin; s.submit?.let(onPin) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.fillMaxWidth().focusRequester(focus).focusable()
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val k = PIN_KEYS[e.key] ?: return@onPreviewKeyEvent false
                        press(k); true
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(PinPad.dots(pin), fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 8.dp)) }
                val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(PinPad.BACK, "0", PinPad.OK))
                keys.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                        row.forEach { k -> FilledTonalButton(onClick = { press(k); runCatching { focus.requestFocus() } }, modifier = Modifier.width(76.dp)) { Text(k, fontSize = 20.sp) } }
                    }
                }
                Text(T("Or type the digits"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(T("Cancel")) } },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** Unlock with the PIN; [onUnlocked] once the key is there. */
@Composable
private fun UnlockDialog(state: DesktopState, onUnlocked: () -> Unit, onDismiss: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    PinDialog(T("Adult · enter the PIN"), error, onPin = { pin ->
        scope.launch {
            val e = state.unlockAdult(pin)
            if (e == null) onUnlocked() else error = e
        }
    }, onDismiss = onDismiss)
}

/** Change PIN: the current one, the new one, the new one again (POST /adult/pin). */
@Composable
private fun ChangePinDialog(state: DesktopState, onDismiss: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    PinDialog(PinPad.changeTitle(step), error, onPin = { pin ->
        when (step) {
            0 -> { old = pin; step = 1; error = null }
            1 -> { new = pin; step = 2; error = null }
            else -> {
                val problem = AdultPin.changeProblem(old, new, pin)
                if (problem != null) { error = problem; step = 1 }
                else scope.launch {
                    val e = state.changeAdultPin(old, new)
                    if (e == null) { state.say(T("The PIN is changed")); onDismiss() } else { error = e; step = 0 }
                }
            }
        }
    }, onDismiss = onDismiss)
}
