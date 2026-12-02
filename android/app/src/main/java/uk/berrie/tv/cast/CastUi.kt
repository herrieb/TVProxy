package uk.berrie.tv.cast

import uk.berrie.tv.data.T
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.mediarouter.media.MediaRouter
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.CastItem

/**
 * The Google Cast button (phone): hidden without Google Play services. A tap lists the Cast devices
 * (Nest Hub, Chromecast, speakers, groups); picking one casts [item] (from [positionS]) and runs
 * [onCast] (the phone's own player stops).
 */
@Composable
fun GoogleCastButton(app: AppState, item: () -> CastItem?, positionS: () -> Double, tint: Color = Color.Unspecified, onCast: () -> Unit) {
    val ctx = LocalContext.current
    if (!remember { GoogleCast.available(ctx) }) return
    val now by GoogleCast.now.collectAsState()
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(if (now != null) Icons.Filled.CastConnected else Icons.Filled.Cast, T("Google Cast"), tint = tint)
    }
    if (open) CastPicker(app, item(), positionS(), onDismiss = { open = false }, onCast = onCast)
}

@Composable
private fun CastPicker(app: AppState, item: CastItem?, positionS: Double, onDismiss: () -> Unit, onCast: () -> Unit) {
    val ctx = LocalContext.current
    val router = remember { GoogleCast.router(ctx) }
    val selector = remember { GoogleCast.selector() }
    var routes by remember { mutableStateOf(emptyList<MediaRouter.RouteInfo>()) }
    val now by GoogleCast.now.collectAsState()
    fun update() {
        routes = if (selector == null) emptyList()
        else router.routes.filter { !it.isDefault && !it.isBluetooth && it.isEnabled && it.matchesSelector(selector) }
    }
    // an active scan while the list is open
    DisposableEffect(Unit) {
        val cb = object : MediaRouter.Callback() {
            override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) = update()
            override fun onRouteRemoved(r: MediaRouter, route: MediaRouter.RouteInfo) = update()
            override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) = update()
            override fun onRouteSelected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = update()
        }
        if (selector != null) router.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        update()
        onDispose { router.removeCallback(cb) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Cast, null) },
        title = { Text(T("Cast to")) },
        text = {
            Column {
                now?.let { n ->
                    Text(T("Connected to %s", n.device) + (n.title.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                }
                if (routes.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("  " + T("Looking for Nest Hub, Chromecast and speakers on this Wi-Fi…"), style = MaterialTheme.typography.bodyMedium)
                }
                routes.forEach { r ->
                    ListItem(
                        leadingContent = { Icon(if (r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER) Icons.Filled.Speaker else Icons.Filled.Tv, null) },
                        headlineContent = { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(if (r.isSelected) T("Connected") else r.description ?: "") },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable {
                            onDismiss()
                            if (item == null) { if (!r.isSelected) router.selectRoute(r) }
                            else GoogleCast.castTo(ctx, r, app, item, positionS, onCast)
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
        dismissButton = if (now != null) { { TextButton(onClick = { GoogleCast.disconnect(); onDismiss() }) { Text(T("Stop casting")) } } } else null,
    )
}

/** The mini controller (phone, on every screen while a Cast device plays): tap opens the full remote. */
@Composable
fun GoogleCastBar() {
    val ctx = LocalContext.current
    val n by GoogleCast.now.collectAsState()
    val now = n ?: return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().clickable { GoogleCast.openController(ctx) }) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CastConnected, null, Modifier.size(20.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(now.title.ifBlank { if (now.loading) T("Loading…") else T("Connected") }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium)
                Text(T("on %s", now.device), maxLines = 1, style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = { GoogleCast.togglePlay() }) {
                Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) T("Pause") else T("Play"))
            }
        }
    }
}
