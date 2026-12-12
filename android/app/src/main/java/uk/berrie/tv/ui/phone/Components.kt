package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import uk.berrie.tv.data.NowNext
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.LocalStatus
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.glassBar

/** Cards over the aurora: transparent container, the glass is drawn by [glass]. */
@Composable
fun glassCardColors() = androidx.compose.material3.CardDefaults.cardColors(
    containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
)

/** Tonal buttons in the light blue container (the red tonal container is kept for "selected"). */
@Composable
fun tonalColors() = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
    containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
)

/** Top app bar inside a tab (the outer Scaffold already handles the status bar inset). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBar(title: String, subtitle: String? = null, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        navigationIcon = navigationIcon,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
            // a club theme: the club's crest where an app shows its logo
            uk.berrie.tv.ui.common.ThemeCrest(30.dp, Modifier.padding(end = 10.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleLarge)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            }
        },
        actions = actions,
        windowInsets = WindowInsets(0),
        modifier = Modifier.glassBar(edgeAtTop = false),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
    )
}

/** Material 3 style search bar: filled, fully rounded, no underline. */
@Composable
fun SearchField(query: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    TextField(
        value = query, onValueChange = onChange, singleLine = true,
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, T("Clear")) } },
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp)),
    )
}

/** Section title in the primary colour (lists and settings). */
@Composable
fun SectionTitle(title: String, modifier: Modifier = Modifier, trailing: String? = null) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        trailing?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Sticky header for grouped lists. */
@Composable
fun SectionHeader(title: String, count: Int) {
    // the rows scroll under it: the background colour, nearly opaque, keeps the title readable
    Surface(color = MaterialTheme.colorScheme.background.copy(alpha = 0.88f)) {
        SectionTitle(title, trailing = "$count", modifier = Modifier.padding(top = 0.dp))
    }
}

/** Rounded group of rows (settings, details). */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).glass(RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
    ) { Column(Modifier.padding(vertical = 4.dp), content = content) }
}

@Composable
fun Logo(url: String, size: Int = 40) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNotBlank()) AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
    }
}

/** Centered icon and text for empty or loading lists. */
@Composable
fun EmptyState(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    }
}

fun progressOf(nn: NowNext?): Float? = nn?.now?.let {
    ((Fmt.now() - it.start) / (it.end - it.start)).toFloat().coerceIn(0f, 1f)
}

/** Colour and text of the stream status (L8), for the phone card and the TV strip. */
@Composable
fun statusText(s: StreamStatus): Pair<Color, String> {
    val c = LocalStatus.current
    return when {
        s.state == "recording" && s.recording != null -> c.live to T("Recording %s until %s", s.recording.title, Fmt.time(s.recording.end))
        s.state == "recording" -> c.live to T("Stream in use by the recorder")
        s.state == "watching" -> {
            val v = s.streams.firstOrNull { it.kind == "viewer" }
            c.warn to (T("Watching") + (v?.let { " ${it.channel}" + if (it.mine) T(" (you)") else "" } ?: ""))
        }
        s.startingSoon && s.nextRecording != null -> c.warn to T("Recording %s starts at %s", s.nextRecording.title, Fmt.time(s.nextRecording.start))
        else -> c.ok to (T("Stream free") + (s.nextRecording?.let { T(" · next recording ") + Fmt.dayTime(it.start) } ?: ""))
    }
}

/** Stream status as a tonal card with a coloured dot (tap for details). */
@Composable
fun StatusCard(status: StreamStatus, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val (color, text) = statusText(status)
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
        color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(10.dp).background(color, CircleShape))
            Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}
