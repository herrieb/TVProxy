package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.Details
import uk.berrie.tv.data.DetailsLogic
import uk.berrie.tv.data.Film
import uk.berrie.tv.download.Downloads
import uk.berrie.tv.ui.common.CastDialog
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.SubtitleLanguageDialog
import uk.berrie.tv.ui.common.openUrl
import uk.berrie.tv.ui.common.rememberSubtitles

/**
 * The extra part of a film's or show's details (TMDB): facts, director, the cast row and the buttons
 * Trailer / Subtitles / Play on… / Download. Shows nothing that the server does not offer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsExtras(state: AppState, d: Details?, film: Film?, cast: CastItem?, showId: String? = null, download: Boolean = false) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var castOpen by remember { mutableStateOf(false) }
    var subsOpen by remember { mutableStateOf(false) }
    val subs = rememberSubtitles(state, film?.takeIf { d?.subtitles != false })
    Column {
        if (d != null) {
            val facts = DetailsLogic.facts(d)
            if (facts.isNotBlank()) Text(facts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp))
            if (d.director.isNotBlank()) Text(T("Director: ") + d.director, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
            if (d.cast.isNotEmpty()) LazyRow(contentPadding = PaddingValues(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(d.cast, key = { it.name + it.character }) { c ->
                    Column(Modifier.width(76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(60.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            if (c.photo.isNotBlank()) AsyncImage(c.photo, c.name, contentScale = ContentScale.Crop, modifier = Modifier.size(60.dp))
                            else Text(c.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""))
                        }
                        Text(c.name, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        if (c.character.isNotBlank()) Text(c.character, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        val downloads by Downloads.items.collectAsState()
        val dl = film?.let { f -> state.api?.baseUrl?.let { downloads[Downloads.filmIdFor(it, f.id)] } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            DetailsLogic.trailerUrl(d)?.let { url ->
                AssistChip(onClick = { if (!openUrl(ctx, url)) state.say(T("No app to open the trailer")) }, label = { Text(T("Trailer")) },
                    leadingIcon = { Icon(Icons.Filled.OndemandVideo, null, Modifier.size(18.dp)) })
            }
            if (subs.available && subs.items.isNotEmpty()) AssistChip(onClick = { subsOpen = true }, label = { Text(T("Subtitles")) },
                leadingIcon = { Icon(Icons.Filled.Subtitles, null, Modifier.size(18.dp)) })
            if (cast != null) AssistChip(onClick = { castOpen = true }, label = { Text(T("Play on…")) },
                leadingIcon = { Icon(Icons.Filled.Cast, null, Modifier.size(18.dp)) })
            if (download && film != null) when {
                dl == null -> AssistChip(onClick = { scope.launch { state.say(Downloads.startFilm(ctx, state, film, showId)) } },
                    label = { Text(T("Download")) }, leadingIcon = { Icon(Icons.Filled.Download, null, Modifier.size(18.dp)) })
                dl.done -> AssistChip(onClick = { Downloads.remove(ctx, dl.id); state.say(T("Download deleted from this device")) },
                    label = { Text(T("On this device (%s) · delete", Fmt.bytes(dl.bytes))) }, leadingIcon = { Icon(Icons.Filled.DownloadDone, null, Modifier.size(18.dp)) })
                dl.failed -> AssistChip(onClick = { Downloads.remove(ctx, dl.id); scope.launch { state.say(Downloads.startFilm(ctx, state, film, showId)) } },
                    label = { Text(T("Download failed · retry")) }, leadingIcon = { Icon(Icons.Filled.Download, null, Modifier.size(18.dp)) })
                else -> AssistChip(onClick = { Downloads.remove(ctx, dl.id) }, label = { Text(T("Downloading %s · stop", dl.progress)) },
                    leadingIcon = { Icon(Icons.Filled.Downloading, null, Modifier.size(18.dp)) })
            }
        }
        if (download && film != null && dl == null) Text(T("%s free on this device", Fmt.bytes(Downloads.freeBytes())), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(4.dp))
    }
    if (castOpen && cast != null) CastDialog(state, cast, { film?.let { uk.berrie.tv.data.Films.resumeAt(it) } ?: 0.0 }, onDismiss = { castOpen = false })
    if (subsOpen) SubtitleLanguageDialog(state, subs) { subsOpen = false }
}
