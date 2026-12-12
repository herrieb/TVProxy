package uk.berrie.tv.ui.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.TabDefaults
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.height as rectHeight
import androidx.compose.ui.unit.width as rectWidth
import uk.berrie.tv.ui.common.AuroraBackground
import uk.berrie.tv.ui.common.Brand
import uk.berrie.tv.ui.common.animationsEnabled
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.logoStyle
import uk.berrie.tv.ui.common.selectedFill
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.BuildConfig
import kotlinx.coroutines.flow.first
import uk.berrie.tv.appState
import uk.berrie.tv.data.T
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.FamilyAsk
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmTab
import uk.berrie.tv.data.FilmOrder
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.Tabs
import uk.berrie.tv.ui.common.StationLogo
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import uk.berrie.tv.data.Films
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.player.Players
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.FilmPoster
import uk.berrie.tv.ui.common.LoginScreen
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.badgeColor
import uk.berrie.tv.ui.phone.dedupe
import uk.berrie.tv.ui.phone.guideDays
import uk.berrie.tv.ui.phone.progressOf
import uk.berrie.tv.ui.phone.statusText

private fun tvColors() = darkColorScheme(
    primary = Palette.cyan, onPrimary = Palette.onCyan, primaryContainer = Palette.primaryContainer, onPrimaryContainer = Palette.onPrimaryContainer,
    background = Palette.bg, onBackground = Palette.text,
    surface = Palette.surface, onSurface = Palette.text, surfaceVariant = Palette.surface2, onSurfaceVariant = Palette.muted,
    secondary = Palette.green, secondaryContainer = Brand.redLight, onSecondaryContainer = Color.White, border = Palette.cyan,
)

// --- the look: glass cards over the aurora, a light blue ring and a pulsing glow on focus ----

private val CardShape = RoundedCornerShape(16.dp)
private val GlassFill get() = Palette.glass
private val GlassEdge get() = Palette.glassEdge
/** behind a focused card: nearly opaque, so the text stays sharp over the moving light or the picture */
private val FocusFill get() = Palette.focusFill

/**
 * The pulsing glow around the focused element (2.4 s): a light blue ring that
 * widens and fades, and a soft blue light under it. Only the focused element runs
 * the animation, and it is read in the draw phase (nothing recomposes per frame).
 * [scale] is the element's focused scale, so the glow hugs the scaled outline.
 */
internal fun Modifier.focusGlow(corner: Dp, scale: Float): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val pulse = remember { Animatable(0f) }
    val moving = remember { animationsEnabled() }
    LaunchedEffect(focused) {
        if (focused && moving) {
            while (true) {
                pulse.animateTo(1f, tween(1200, easing = FastOutSlowInEasing))
                pulse.animateTo(0f, tween(1200, easing = FastOutSlowInEasing))
            }
        } else pulse.snapTo(0f)
    }
    onFocusChanged { focused = it.hasFocus || it.isFocused }.drawBehind {
        if (!focused) return@drawBehind
        val p = pulse.value
        val gx = size.width * (scale - 1f) / 2
        val gy = size.height * (scale - 1f) / 2
        val w = size.width + 2 * gx
        val h = size.height + 2 * gy
        val r = corner.toPx() * scale
        // the soft blue light under it (box-shadow 0 12px 36..44px rgba(4,156,216,.35..5))
        val blur = (18f + 4f * p).dp.toPx()
        val dy = 6.dp.toPx()
        for (i in 1..5) {
            val g = blur * i / 5
            drawRoundRect(Brand.blue, topLeft = Offset(-gx - g, -gy - g + dy), size = Size(w + 2 * g, h + 2 * g),
                cornerRadius = CornerRadius(r + g), alpha = (.35f + .15f * p) / 5)
        }
        // the ring (0 0 0 6..10px rgba(127,211,255,.18..08))
        val spread = (3f + 2f * p).dp.toPx()
        drawRoundRect(Palette.cyan, topLeft = Offset(-gx - spread, -gy - spread), size = Size(w + 2 * spread, h + 2 * spread),
            cornerRadius = CornerRadius(r + spread), alpha = .18f - .10f * p)
    }
}

/** A glass card: light blue border, 1.04 scale and the pulsing glow when focused. */
@Composable
internal fun TvCard(
    onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, focusedScale: Float = 1.04f,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        onClick = onClick, onLongClick = onLongClick,
        modifier = modifier.focusGlow(16.dp, focusedScale),
        shape = CardDefaults.shape(CardShape),
        colors = CardDefaults.colors(
            containerColor = GlassFill, contentColor = Palette.text,
            focusedContainerColor = FocusFill, focusedContentColor = Palette.text,
            pressedContainerColor = FocusFill, pressedContentColor = Palette.text,
        ),
        border = CardDefaults.border(
            border = Border(BorderStroke(1.dp, GlassEdge), shape = CardShape),
            focusedBorder = Border(BorderStroke(3.dp, Palette.cyan), shape = CardShape),
            pressedBorder = Border(BorderStroke(3.dp, Palette.cyan), shape = CardShape),
        ),
        scale = CardDefaults.scale(focusedScale = focusedScale),
        content = content,
    )
}

internal enum class TvStyle { Primary, Secondary, Selected }

/**
 * Buttons: primary actions in the blue container, the others on glass, a selected
 * choice in red; focused, every button turns light blue with the glow.
 */
@Composable
internal fun TvButton(style: TvStyle, onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val (bg, fg) = when (style) {
        TvStyle.Primary -> Palette.primaryContainer to Palette.onPrimaryContainer
        TvStyle.Secondary -> Color.White.copy(alpha = .12f) to Palette.text
        TvStyle.Selected -> Brand.redLight to Color.White
    }
    Button(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.focusGlow(24.dp, 1.04f),
        scale = ButtonDefaults.scale(focusedScale = 1.04f),
        colors = ButtonDefaults.colors(
            containerColor = bg, contentColor = fg,
            focusedContainerColor = Palette.cyan, focusedContentColor = Palette.onCyan,
            pressedContainerColor = Palette.cyan, pressedContentColor = Palette.onCyan,
            disabledContainerColor = Color.White.copy(alpha = .06f), disabledContentColor = Palette.muted.copy(alpha = .5f),
        ),
        content = content,
    )
}

/** One option of a choice row: red when chosen. */
@Composable
internal fun TvChoice(selected: Boolean, label: String, onClick: () -> Unit) =
    TvButton(if (selected) TvStyle.Selected else TvStyle.Secondary, onClick) { Text(label) }

/** Detail pages are full screens on TV (no dialogs). */
internal sealed interface TvPage {
    data object Main : TvPage
    data class Rec(val r: Recording) : TvPage
    data class Up(val u: Upcoming) : TvPage
    data class Prog(val p: Programme) : TvPage
    data class FilmP(val f: Film) : TvPage
    data class MatchP(val m: uk.berrie.tv.data.Match) : TvPage
    data class TonightP(val f: uk.berrie.tv.data.TonightFilm) : TvPage
    data class ShowP(val id: String) : TvPage
    /** Berrie picks, opened from its card on Today. */
    data object PicksP : TvPage
    /** Sport, opened from "Games of today" on Today (a match, a table or the day). */
    data object SportP : TvPage
    /** The year in review, opened from its card on Today. */
    data class ReviewP(val year: Int) : TvPage
}

class TvActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        readDeepLink(intent)
    }

    /** tvproxy://update (the "New version available" notification): check and open the installer. */
    private fun readDeepLink(i: android.content.Intent?) {
        if (i?.data?.host != "update") return
        val state = appState
        state.launch {
            kotlinx.coroutines.withTimeoutOrNull(20_000) { state.session.first { it is SessionState.SignedIn } } ?: return@launch
            val rel = Actions.checkUpdate(state)
            if (rel == null) state.say(T("The app is up to date (%s)", BuildConfig.VERSION_NAME))
            else state.api?.let { api -> state.say(runCatching { Actions.installUpdate(this@TvActivity, api, rel) }.getOrElse { it.message?.let { m -> T(m) } }) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = appState
        if (savedInstanceState == null) state.showAdult(false)       // a fresh start: Adult hidden until switched on
        // T5: start straight on the last channel, like a set-top box
        state.launch {
            val s = state.settings.value
            if (savedInstanceState == null && s.tvStartOnLive && s.lastChannelKey.isNotBlank()) {
                repeat(20) { if (state.groups.value.isNotEmpty()) return@repeat; delay(250) }
                state.groupByKey(s.lastChannelKey)?.let { PlayerActivity.live(this@TvActivity, it.key) }
            }
        }
        readDeepLink(intent)
        // "New version available" in the notification center (Android 13+ asks once)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            AppTheme(forceDark = true) {
                MaterialTheme(colorScheme = tvColors()) {
                    AuroraBackground {
                        val session by state.session.collectAsState()
                        when (val s = session) {
                            SessionState.Loading -> uk.berrie.tv.ui.common.BerrieLogo(32.sp, Modifier.align(Alignment.Center))
                            is SessionState.SignedOut -> LoginScreen(state, s)
                            is SessionState.SignedIn -> TvMain(state)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvMain(state: AppState) {
    var page by remember { mutableStateOf<TvPage>(TvPage.Main) }
    // the selected tab by name: the Adult tab coming or going must not move the selection to another tab
    var tabName by remember { mutableStateOf("Today") }
    val message by state.message.collectAsState()
    val adult by state.adult.collectAsState()
    val adultShown by state.adultShown.collectAsState()
    val profiles by state.profiles.collectAsState()
    val profile by state.profile.collectAsState()
    // a kids profile: no Recordings, Upcoming, Adult or Settings (as on webOS)
    val kid = profile?.kid == true
    // the tabs; the locked Adult section only when the server offers it AND it was switched on in Settings;
    // "Profile" (who is watching) when there is more than one profile
    val tabs = listOfNotNull("Today", "Channels", "Guide", if (kid) null else "Recordings", if (kid) null else "Upcoming", "Films", "Radio", "Search", "Ask Berrie", "Berrie picks", "Sport",
        if (!kid && adult.available && adultShown) "Adult" else null, if ((profiles?.items?.size ?: 0) > 1) "Profile" else null,
        if (kid) null else "Settings")
    val tab = tabs.indexOf(tabName).coerceAtLeast(0)

    LaunchedEffect(message) { if (message != null) { delay(4000); state.say(null) } }
    // the phone as a remote (docs/API_DEC12.md E): text opens Search with it, Home goes to Today
    val remoteText by uk.berrie.tv.remote.RemoteTarget.text.collectAsState()
    LaunchedEffect(remoteText) { if (remoteText != null) { page = TvPage.Main; tabName = "Search" } }
    val remoteHome by uk.berrie.tv.remote.RemoteTarget.home.collectAsState()
    LaunchedEffect(remoteHome) { if (remoteHome > 0) { page = TvPage.Main; tabName = "Today" } }
    // overscan-safe margins
    Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp)) {
        when (val p = page) {
            TvPage.Main -> Column {
                StatusStrip(state)
                TabRow(selectedTabIndex = tab, modifier = Modifier.padding(vertical = 8.dp), indicator = { positions, _ ->
                    // the selected tab: the red gradient pill with its glow
                    positions.getOrNull(tab)?.let { pos ->
                        val left by animateDpAsState(pos.left, label = "tabLeft")
                        val width by animateDpAsState(pos.rectWidth, label = "tabWidth")
                        Box(Modifier.fillMaxWidth().wrapContentSize(Alignment.BottomStart).offset(x = left).width(width).height(pos.rectHeight)
                            .selectedFill(true))
                    }
                }) {
                    tabs.forEachIndexed { i, t ->
                        Tab(selected = tab == i, onFocus = { tabName = t },
                            colors = TabDefaults.pillIndicatorTabColors(
                                contentColor = Palette.muted, selectedContentColor = Color.White,
                                focusedContentColor = Color.White, focusedSelectedContentColor = Color.White,
                            )) {
                            val label = if (t == "Profile") (if (kid) "🧸 " else "👤 ") + state.currentProfile().name else T(t)
                            Text(label, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                        }
                    }
                }
                when (tabs.getOrElse(tab) { "Today" }) {
                    "Today" -> TodayTab(state) { page = it }
                    "Channels" -> ChannelsTab(state)
                    "Guide" -> GuideTab(state) { page = it }
                    "Recordings" -> RecordingsTab(state) { page = it }
                    "Upcoming" -> UpcomingTab(state) { page = it }
                    "Films" -> FilmsTab(state) { page = it }
                    "Radio" -> RadioTab(state)
                    "Search" -> TvSearchTab(state) { page = it }
                    "Ask Berrie" -> TvAskTab(state) { page = it }
                    "Berrie picks" -> TvPicks(state, autoFocus = false) { tabName = "Today" }
                    "Sport" -> TvSport(state)
                    "Adult" -> AdultTab(state)
                    "Profile" -> ProfileTab(state)
                    else -> SettingsTab(state)
                }
            }
            is TvPage.Rec -> RecordingPage(state, p.r) { page = TvPage.Main }
            is TvPage.Up -> UpcomingPage(state, p.u) { page = TvPage.Main }
            is TvPage.Prog -> ProgrammePage(state, p.p) { page = TvPage.Main }
            is TvPage.FilmP -> FilmPage(state, p.f) { page = TvPage.Main }
            is TvPage.MatchP -> MatchPage(state, p.m) { page = TvPage.Main }
            is TvPage.TonightP -> TonightPage(state, p.f) { page = TvPage.Main }
            is TvPage.ShowP -> ShowPage(state, p.id) { page = TvPage.Main }
            TvPage.PicksP -> TvPicks(state, autoFocus = true) { page = TvPage.Main; tabName = "Today" }
            TvPage.SportP -> TvSport(state) { page = TvPage.Main }
            is TvPage.ReviewP -> TvReview(state, p.year) { page = TvPage.Main }
        }
        // a goal (docs/API_DEC12.md A): the banner at the top
        uk.berrie.tv.ui.common.GoalBannerBar(state.follow, Modifier.align(Alignment.TopCenter), big = true) { m -> state.sport.openMatch(m); page = TvPage.SportP }
        message?.let {
            Text(it, color = Color.Black, modifier = Modifier.align(Alignment.BottomCenter).background(Palette.cyan, RoundedCornerShape(8.dp)).padding(12.dp))
        }
    }
    if (page != TvPage.Main && page != TvPage.SportP) BackHandler { page = TvPage.Main }
    uk.berrie.tv.ui.common.ErrorReportsDialog(state)
    // family profiles: who is watching, a profile's settings, the parent PIN, "Time's up"
    uk.berrie.tv.ui.common.FamilyDialogs(state) { sel, label, click -> TvChoice(sel, label, click) }
    // a reminder: "Starts in 2 min — Watch / Close"
    uk.berrie.tv.ui.common.ReminderDueDialog(state)
}

/** Who is watching: the profiles to choose from (leaving a kids profile needs the parent PIN). */
@Composable
private fun ProfileTab(state: AppState) {
    Column(Modifier.padding(6.dp)) {
        RowTitle(Family.Text.WHO)
        uk.berrie.tv.ui.common.ProfilePicker(state, autoFocus = false)
        // a kid has no Settings: the theme is here too (webOS: "Choose a theme…" in the profile dialog)
        if (state.isKid()) TvThemeRow(state)
    }
}

@Composable
private fun StatusStrip(state: AppState) {
    val status by state.status.collectAsState()
    val serverTz = state.me?.server?.timeZone
    var clock by remember { mutableStateOf("") }
    // the time, top right, updated on the minute
    LaunchedEffect(serverTz) { while (true) { clock = Fmt.withServerTime(Fmt.now(), serverTz); delay(uk.berrie.tv.data.Clock.msToNextMinute() + 50) } }
    val (color, text) = statusText(status)
    Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp)).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        uk.berrie.tv.ui.common.BerrieLogo(20.sp)
        Spacer(Modifier.width(24.dp))
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Text(text, modifier = Modifier.padding(start = 8.dp).weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(clock, fontSize = 18.sp)
    }
}

// --- rows ---------------------------------------------------------------------------

@Composable
internal fun RowTitle(t: String) = Text(t, color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))

@Composable
internal fun ChannelCard(state: AppState, g: ChannelGroup, focus: FocusRequester? = null) {
    val ctx = LocalContext.current
    val nn = state.nowFor(g)
    TvCard(
        onClick = { PlayerActivity.live(ctx, g.key) },
        onLongClick = { state.toggleFavorite(g); state.say(if (g.favorite) T("Removed from favourites") else T("Added to favourites")) },
        modifier = Modifier.width(210.dp).height(118.dp).let { if (focus != null) it.focusRequester(focus) else it },
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface2)) {
                    if (g.logo.isNotBlank()) AsyncImage(g.logo, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
                }
                Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), "${g.number} ${g.name}"), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
            }
            Text(nn?.now?.title ?: "", fontSize = 12.sp, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            progressOf(nn)?.let { f ->
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).background(Palette.surface2)) {
                    Box(Modifier.fillMaxWidth(f).height(3.dp).background(Palette.cyan))
                }
            }
        }
    }
}

@Composable
internal fun RecordingCard(r: Recording, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(260.dp).height(118.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Text("${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)}", color = Palette.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (r.watched) Text(T("✓ watched"), color = Palette.green, fontSize = 11.sp)
                r.badges.forEach { Text(it, color = badgeColor(it), fontSize = 11.sp) }
                if (r.markers.isNotEmpty()) Text("▶ ${r.markers.joinToString(" · ") { it.label }}", color = Palette.cyan, fontSize = 11.sp)
            }
            r.resumeAt?.let { pos ->
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(Palette.surface2)) {
                    Box(Modifier.fillMaxWidth((pos / r.durationS.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)).height(3.dp).background(Palette.cyan))
                }
            }
        }
    }
}

/** The channels: a tab per group (★ Favourites in sections first), the chosen tab remembered. */
@Composable
private fun ChannelsTab(state: AppState) {
    val groups by state.groups.collectAsState()
    val settings by state.settings.collectAsState()
    val watch by state.watch.collectAsState()
    val tabs = remember(groups, watch, settings.hiddenGroups) { Tabs.channelTabs(groups, watch, Fmt.now(), settings.hiddenGroups) }
    var chosen by remember { mutableStateOf<String?>(null) }
    val shown = Tabs.pick(tabs, chosen ?: settings.liveTab)
    // a new tab (the first favourite) does not move you: the tab shown stays chosen
    LaunchedEffect(shown) { if (shown != null) chosen = shown }
    val tab = tabs.firstOrNull { it.key == shown }
        ?: return Text(if (groups.isEmpty()) T("Loading channels…") else T("No channels"), color = Palette.muted)
    Column {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
            items(tabs, key = { it.key }) { t ->
                TvChoice(t.key == tab.key, t.label) {
                    chosen = t.key
                    state.launch { state.sessions.update { it.copy(liveTab = t.key) } }
                }
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(224.dp), contentPadding = PaddingValues(6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            tab.sections.forEach { sec ->
                if (tab.sections.size > 1) item(key = "s_${sec.title}", span = { GridItemSpan(maxLineSpan) }) { RowTitle(sec.title) }
                gridItems(sec.items, key = { "${tab.key}|${sec.title}|${it.key}" }) { g -> ChannelCard(state, g) }
            }
        }
    }
}

/** Library and upcoming: fresh every time the tab is opened, and every 60 s while it is open. */
@Composable
private fun KeepRecordingsFresh(state: AppState) {
    LaunchedEffect(Unit) {
        while (true) {
            launch { state.refreshLibrary() }
            launch { state.refreshUpcoming() }
            delay(60_000)
        }
    }
}

@Composable
private fun RecordingsTab(state: AppState, open: (TvPage) -> Unit) {
    KeepRecordingsFresh(state)
    val library by state.library.collectAsState()
    val list = library ?: return Text(T("Loading…"), color = Palette.muted)
    if (list.isEmpty()) return Text(T("No recordings"), color = Palette.muted)
    val kinds = remember(list) { Actions.Kind.entries.filter { it != Actions.Kind.ALL }.map { it to Actions.filter(list, it) }.filter { it.second.isNotEmpty() } }
    LazyColumn {
        items(kinds, key = { it.first.name }) { (k, rs) ->
            Column {
                RowTitle("${k.label} (${rs.size})")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                    items(rs, key = { it.id }) { r -> RecordingCard(r) { open(TvPage.Rec(r)) } }
                }
            }
        }
    }
}

@Composable
private fun UpcomingTab(state: AppState, open: (TvPage) -> Unit) {
    KeepRecordingsFresh(state)
    val upcoming by state.upcoming.collectAsState()
    val list = upcoming ?: return Text(T("Loading…"), color = Palette.muted)
    if (list.isEmpty()) return Text(T("Nothing planned"), color = Palette.muted)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
        items(list) { u ->
            TvCard(onClick = { open(TvPage.Up(u)) }, modifier = Modifier.fillMaxWidth(), focusedScale = 1.02f) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Actions.stateText(u), color = badgeColor(if (u.state == "recording now") "recording" else u.state), modifier = Modifier.width(220.dp))
                    Column(Modifier.weight(1f)) {
                        Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(u.source), u.title), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${Fmt.range(u.start, u.end)} · ${u.channel}" + (u.rule?.let { " · ${it.name}" } ?: ""), color = Palette.muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/** A film as a poster card: the 2:3 poster (badges, resume bar), the title and "year · length · ★ rating". */
@Composable
internal fun PosterCard(f: Film, poster: String?, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(150.dp), focusedScale = 1.06f) {
        Column(Modifier.padding(8.dp)) {
            FilmPoster(f, poster, Modifier.fillMaxWidth(), corner = 10.dp, titleSize = 15.sp)
            Text(f.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                color = if (f.ready) Palette.text else Palette.muted, modifier = Modifier.padding(top = 6.dp))
            Text(Films.infoLine(f), color = Palette.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Films: the home server's films, the provider's films (a row of genre buttons, in the playlist's
 * order) and the recordings archive. Films A–Z, a row of posters per first letter; the archive one
 * list, newest first. A search field filters as you type. The tab and genre are remembered.
 */
@Composable
private fun FilmsTab(state: AppState, open: (TvPage) -> Unit) {
    val films by state.films.collectAsState()
    val homeOk by state.homeOk.collectAsState()
    val settings by state.settings.collectAsState()
    var chosenTab by remember { mutableStateOf<String?>(null) }
    var chosenGenre by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { state.refreshFilms(); state.probeHome(); state.refreshSeries() }
    val f = films ?: return Text(T("Loading…"), color = Palette.muted)
    val series by state.series.collectAsState()
    val hasSeries = !series?.items.isNullOrEmpty()
    val tabs = remember(f, hasSeries) { Films.tabs(f.items, hasSeries) }
    val tab = Films.tabFor(chosenTab ?: settings.filmTab, f.items, hasSeries)
    val shown = remember(f, tab) { Films.inTab(f.items, tab) }
    val genres = remember(f) { Films.genres(Films.inTab(f.items, FilmTab.PROVIDER)) }
    val genre = Films.genreFor(chosenGenre ?: settings.filmGenre, genres)
    val pool = remember(shown, tab, genre) { if (tab == FilmTab.PROVIDER) Films.inGenre(shown, genre) else shown }
    val sections = remember(pool, tab, query) { if (tab == FilmTab.ARCHIVE) emptyList() else FilmOrder.aToZ(pool, query) }
    val archive = remember(pool, tab, query) { if (tab == FilmTab.ARCHIVE) FilmOrder.newestFirst(pool, query) else emptyList() }
    val onClick: (Film) -> Unit = { film -> if (film.ready) open(TvPage.FilmP(film)) else state.say(Films.notReadyMessage(film)) }
    val reload = { state.launch { state.refreshFilms(); state.probeHome() } }
    LazyColumn {
        item(key = "bar") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                if (tabs.size > 1) tabs.forEach { t ->
                    TvChoice(tab == t, t.label) {
                        if (t != tab) { chosenTab = t.name; query = "" }
                        state.launch { state.sessions.update { it.copy(filmTab = t.name) } }
                    }
                }
                if (shown.isNotEmpty() || tab == FilmTab.SERIES) androidx.compose.material3.OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.width(380.dp),
                    placeholder = { androidx.compose.material3.Text(when (tab) {
                        FilmTab.PROVIDER -> T("Search %s films", pool.size)
                        FilmTab.SERIES -> T("Search %s series", series?.items?.size ?: 0)
                        else -> T("Search title or year")
                    }) },
                )
                TvButton(TvStyle.Secondary, onClick = { reload() }) { Text(T("Reload")) }
            }
        }
        if (tab == FilmTab.PROVIDER && genres.size > 2) item(key = "genres") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
                items(genres, key = { it.key }) { g ->
                    TvChoice(g.key == genre, g.label) {
                        chosenGenre = g.key
                        state.launch { state.sessions.update { it.copy(filmGenre = g.key) } }
                    }
                }
            }
        }
        if (tab == FilmTab.SERIES) {
            seriesRows(series?.items.orEmpty(), query) { open(TvPage.ShowP(it.id)) }
            return@LazyColumn
        }
        val empty = if (tab == FilmTab.ARCHIVE) archive.isEmpty() else sections.isEmpty()
        if (empty) item(key = "empty") {
            // "available" only describes the home server: the provider's films come anyway
            if (tab == FilmTab.FILMS && shown.isEmpty() && !f.available) Text(Films.unavailableText(f.reason), color = Palette.muted, modifier = Modifier.padding(vertical = 12.dp))
            else Text(when {
                query.isNotBlank() -> T("Nothing matches “%s”", query)
                tab == FilmTab.ARCHIVE -> T("No archived recordings")
                tab == FilmTab.PROVIDER -> T("No films from the provider")
                else -> T("No films yet. Add a folder on the website: Admin → Media.")
            }, color = Palette.muted, modifier = Modifier.padding(vertical = 12.dp))
        }
        if (tab != FilmTab.ARCHIVE) items(sections, key = { "l_" + it.title }) { sec ->
            Column {
                RowTitle("${sec.title} (${sec.items.size})")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                    items(sec.items, key = { it.id }) { film -> PosterCard(film, state.posterOf(film, homeOk)) { onClick(film) } }
                }
            }
        } else items(archive, key = { it.id }) { film ->
            TvCard(onClick = { onClick(film) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), focusedScale = 1.02f) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(film.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (film.ready) Palette.text else Palette.muted)
                        Text(listOfNotNull(film.start?.let { Fmt.dayTime(it) }, film.durationS.takeIf { it > 0 }?.let { Fmt.duration(it) },
                            if (Films.watched(film)) T("✓ watched") else null, Films.stateLabel(film)).joinToString(" · "),
                            color = Palette.muted, fontSize = 13.sp, maxLines = 1)
                    }
                    if (Films.resumeAt(film) != null) Box(Modifier.width(120.dp).height(3.dp).background(Palette.surface2)) {
                        Box(Modifier.fillMaxWidth(Films.fraction(film)).height(3.dp).background(Palette.cyan))
                    }
                }
            }
        }
    }
}

/** The radio stations: a tab per country, a tile per station; a tile opens the full-screen player. */
@Composable
private fun RadioTab(state: AppState) {
    val stations by state.radio.collectAsState()
    val settings by state.settings.collectAsState()
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { state.refreshRadio() }
    val list = stations ?: return Text(T("Loading…"), color = Palette.muted)
    if (list.isEmpty()) return Text(T("No stations. Add them on the website: Admin → Radio."), color = Palette.muted)
    val countries = remember(list) { Radio.countries(list) }
    var chosen by remember { mutableStateOf<String?>(null) }
    val country = countries.firstOrNull { it == (chosen ?: settings.radioTab) } ?: countries.first()
    val shown = remember(list, country) { Radio.inCountry(list, country) }
    Column {
        if (countries.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
            items(countries) { c ->
                TvChoice(c == country, c) {
                    chosen = c
                    state.launch { state.sessions.update { it.copy(radioTab = c) } }
                }
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(176.dp), contentPadding = PaddingValues(6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            gridItems(shown, key = { it.id }) { st ->
                TvCard(onClick = { RadioActivity.start(ctx, st.id) }, modifier = Modifier.width(164.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        StationLogo(st, 96.dp)
                        Text(st.name, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideTab(state: AppState, open: (TvPage) -> Unit) {
    val groups by state.groups.collectAsState()
    val upcoming by state.upcoming.collectAsState()
    val choices = remember(groups) { groups.filter { it.favorite }.ifEmpty { groups.take(40) } }
    var selected by remember(choices) { mutableStateOf(choices.firstOrNull()) }
    var day by remember { mutableIntStateOf(0) }
    val days = remember { guideDays() }
    var items by remember { mutableStateOf<List<Programme>?>(null) }
    LaunchedEffect(selected?.key, day) {
        val g = selected ?: return@LaunchedEffect
        items = null
        items = state.guard { it.guide(days[day].second, days[day].third, g.ids) }?.items?.let(::dedupe) ?: emptyList()
    }
    Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(6.dp)) {
            items(choices, key = { it.key }) { g ->
                TvCard(onClick = { selected = g }, modifier = Modifier.fillMaxWidth(), focusedScale = 1.03f) {
                    val on = g.key == selected?.key
                    Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), "${g.number} ${g.name}"), color = if (on) Color.White else Palette.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().selectedFill(on, 16.dp).padding(10.dp))
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
                itemsIndexed(days) { i, d ->
                    TvChoice(i == day, d.first) { day = i }
                }
            }
            val list = items
            when {
                list == null -> Text(T("Loading…"), color = Palette.muted)
                list.isEmpty() -> Text(T("No guide"), color = Palette.muted)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(6.dp)) {
                    items(list, key = { it.id }) { p ->
                        val now = Fmt.now()
                        val planned = Actions.plannedFor(upcoming, selected?.ids ?: emptyList(), p)
                        val onAir = p.start <= now && p.end > now
                        TvCard(onClick = { open(TvPage.Prog(p)) }, modifier = Modifier.fillMaxWidth(), focusedScale = 1.02f) {
                            // on air: the red of the webOS guide
                            Row(Modifier.fillMaxWidth().selectedFill(onAir, 16.dp).padding(10.dp)) {
                                Text(Fmt.time(p.start), color = if (onAir) Palette.cyan else Palette.muted, modifier = Modifier.width(70.dp))
                                Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (planned != null) Text(T("● planned"), color = Palette.red, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(state: AppState) {
    val me = state.me ?: return
    val profiles by state.profiles.collectAsState()
    val settings by state.settings.collectAsState()
    val adultAvailable = state.adult.collectAsState().value.available
    val adultShown by state.adultShown.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(6.dp)) {
        item { Text(me.account.email + T(" · watching as ") + me.viewer.name + " · " + me.server.name, color = Palette.muted) }
        // family profiles: owner-only changes behind the parent PIN (webOS profilesRow)
        profiles?.let { list ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(Family.Text.PROFILES)
                    Text(Family.Text.PROFILES_ABOUT + " " + Family.summary(list), color = Palette.muted)
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(list.items, key = { "pf" + it.id }) { p ->
                            TvButton(TvStyle.Secondary, onClick = { state.ask(FamilyAsk.Edit(p)) }) { Text("✎ " + p.name) }
                        }
                        item { TvButton(TvStyle.Secondary, onClick = { state.ask(FamilyAsk.Edit(null, "kid")) }) { Text(Family.Text.ADD_KID) } }
                        item { TvButton(TvStyle.Secondary, onClick = { state.ask(FamilyAsk.Edit(null, "adult")) }) { Text(Family.Text.ADD_PERSON) } }
                        item {
                            TvButton(TvStyle.Secondary, onClick = { state.ask(FamilyAsk.ParentPin) }) {
                                Text(if (list.pinSet) Family.Text.CHANGE_PIN else Family.Text.SET_PIN)
                            }
                        }
                    }
                }
            }
        }
        item { TvThemeRow(state) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Quality"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf("auto", "FHD", "HD", "SD").forEach { q ->
                    val on = settings.preferQuality == q
                    val click = { state.launch { state.sessions.update { it.copy(preferQuality = q) } }; Unit }
                    TvChoice(on, if (q == "auto") T("Auto") else q, click)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Recordings from"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf("auto" to T("Automatic"), "home" to T("srv01 (home)"), "server" to T("Server")).forEach { (k, label) ->
                    val click = { state.launch { state.sessions.update { it.copy(homeMode = k) } }; Unit }
                    TvChoice(settings.homeMode == k, label, click)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Buffer (live TV)"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                uk.berrie.tv.data.BUFFER_CHOICES.forEach { v ->
                    val click = { state.launch { state.sessions.update { it.copy(bufferSeconds = v) } }; Unit }
                    TvChoice(settings.bufferSeconds == v, T("%s s", v), click)
                }
            }
        }
        item {
            val sp by state.splitPrefs.collectAsState()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            var cannot by remember { mutableStateOf(uk.berrie.tv.player.SecondScreen.cannot(ctx)) }
            Column {
                Text(T("Split screen"), fontWeight = FontWeight.Bold)
                uk.berrie.tv.ui.common.SplitSettings(sp, { state.setSplitPrefs(it) }, Modifier.height(520.dp))
                if (cannot) TvChoice(false, T("Try split screen again on this device")) { uk.berrie.tv.player.SecondScreen.forget(ctx); cannot = false }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Equal volume"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                uk.berrie.tv.data.EqualVolume.MODES.forEach { (k, label) ->
                    val click = { state.launch { state.sessions.update { it.copy(equalVolume = k) } }; Unit }
                    TvChoice(settings.equalVolume == k, label, click)
                }
            }
        }
        item { Text(T("Even: quiet and loud parts closer together. Night: also softer peaks (explosions, adverts)."), color = Palette.muted) }
        item {
            Column {
                Text(T("Subtitles"))
                uk.berrie.tv.ui.common.SubtitleSettings(state, labelColor = Palette.muted) { sel, label, click -> TvChoice(sel, label, click) }
            }
        }
        if (adultAvailable) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Adult section"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                TvChoice(adultShown, T("Show"), { state.showAdult(true) })
                TvChoice(!adultShown, T("Hide"), { state.showAdult(false) })
            }
        }
        if (adultAvailable) item { Text(T("Shown until the app is closed: hidden again at the next start. Hide also locks it again."), color = Palette.muted) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("When the app starts"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf(false to T("Home screen"), true to T("Last channel")).forEach { (v, label) ->
                    val click = { state.launch { state.sessions.update { it.copy(tvStartOnLive = v) } }; Unit }
                    TvChoice(settings.tvStartOnLive == v, label, click)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Server status"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf(true to T("Notify me"), false to T("Off")).forEach { (v, label) ->
                    val click = { state.launch { state.sessions.update { it.copy(notifyServer = v) } }; Unit }
                    TvChoice(settings.notifyServer == v, label, click)
                }
            }
        }
        item { Text(T("A notification when the Berrie server cannot be reached, and when it is back"), color = Palette.muted) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(T("Error reports"), modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                val on = settings.errorReports == "yes"
                val yes = { state.launch { state.sessions.update { it.copy(errorReports = "yes") } }; Unit }
                val no = { state.launch { state.sessions.update { it.copy(errorReports = "no") } }; Unit }
                TvChoice(on, if (on) T("Sending") else T("Send them"), yes)
                TvChoice(!on, T("Don't send"), no)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton(TvStyle.Secondary, onClick = {
                    scope.launch {
                        val rel = Actions.checkUpdate(state)
                        if (rel == null) state.say(T("The app is up to date (%s)", BuildConfig.VERSION_NAME))
                        else state.api?.let { api -> state.say(runCatching { Actions.installUpdate(ctx, api, rel) }.getOrElse { it.message?.let { m -> T(m) } }) }
                    }
                }) { Text(T("Check for updates")) }
                TvButton(TvStyle.Secondary, onClick = { state.refreshAll() }) { Text(T("Reload")) }
                TvButton(TvStyle.Secondary, onClick = { state.logout() }) { Text(T("Sign out")) }
            }
        }
    }
}

// --- detail pages --------------------------------------------------------------------

@Composable
internal fun DetailFrame(
    title: String, sub: String, body: String = "", side: (@Composable () -> Unit)? = null, bodyLines: Int = 6, buttons: @Composable () -> Unit,
) {
    val focus = remember { FocusRequester() }
    Row(Modifier.fillMaxSize().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = Palette.muted, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
            if (body.isNotBlank()) Text(body, modifier = Modifier.padding(top = 12.dp).widthIn(max = 800.dp), maxLines = bodyLines, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.focusRequester(focus)) { buttons() }
        }
        side?.let { Spacer(Modifier.width(28.dp)); it() }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun RecordingPage(state: AppState, r: Recording, back: () -> Unit) {
    val ctx = LocalContext.current
    val downloads by uk.berrie.tv.download.Downloads.items.collectAsState()
    val dl = state.api?.baseUrl?.let { downloads[uk.berrie.tv.download.Downloads.idFor(it, r.id)] }
    val playable = state.orderedSources(r).isNotEmpty() || dl?.done == true
    val dlText = when {
        dl == null -> ""
        dl.done -> T("On this box (%s): plays without depending on the Wi-Fi.", Fmt.bytes(dl.bytes))
        dl.failed -> T("The download failed.")
        else -> T("Downloading %s: you can watch already, with a growing buffer.", dl.progress)
    }
    DetailFrame(r.title, "${r.channel} · ${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)}",
        listOf(if (!playable) T("Only at home: this copy is on srv01, which is not reachable from here.") else "", dlText).filter { it.isNotBlank() }.joinToString("\n")) {
        r.resumeAt?.let { pos -> TvButton(TvStyle.Primary, onClick = { back(); PlayerActivity.recording(ctx, r.id, resume = true) }, enabled = playable) { Text(T("Resume at ") + Fmt.duration(pos)) } }
        TvButton(TvStyle.Primary, onClick = { back(); PlayerActivity.recording(ctx, r.id) }, enabled = playable) { Text("▶ " + T("From the start")) }
        r.markers.forEach { m ->
            TvButton(TvStyle.Primary, onClick = { back(); PlayerActivity.recording(ctx, r.id, m.byte, Players.offsetOf(r, m)) }, enabled = playable) { Text("▶ ${m.label}") }
        }
        when {
            dl == null -> TvButton(TvStyle.Secondary, onClick = { state.say(uk.berrie.tv.download.Downloads.start(ctx, state, r)) }) { Text(T("Download")) }
            dl.failed -> TvButton(TvStyle.Secondary, onClick = { uk.berrie.tv.download.Downloads.remove(ctx, dl.id); state.say(uk.berrie.tv.download.Downloads.start(ctx, state, r)) }) { Text(T("Retry download")) }
            else -> TvButton(TvStyle.Secondary, onClick = { uk.berrie.tv.download.Downloads.remove(ctx, dl.id) }) { Text(if (dl.done) T("Delete download") else T("Stop download")) }
        }
        TvButton(TvStyle.Secondary, onClick = back) { Text(T("Back")) }
    }
}

@Composable
private fun UpcomingPage(state: AppState, u: Upcoming, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    DetailFrame(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(u.source), u.title), "${Actions.stateText(u)} · ${Fmt.range(u.start, u.end)} · ${u.channel}", u.note.takeIf { u.state != "scheduled" } ?: "") {
        if (u.state == "recording" && u.id != null) {
            TvButton(TvStyle.Primary, onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title) }) { Text(T("Watch live")) }
            TvButton(TvStyle.Primary, onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true) }) { Text(T("From the start")) }
            TvButton(TvStyle.Primary, onClick = {
                if (uk.berrie.tv.download.Downloads.ofId(state, u.id) == null)
                    state.say(uk.berrie.tv.download.Downloads.startLive(ctx, state, u.id, u.title, u.channel, u.start ?: 0.0))
                PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true)
            }) { Text(T("Download & watch (big buffer)")) }
        }
        if (u.canCancel) {
            if (!confirm) TvButton(TvStyle.Secondary, onClick = { confirm = true }) { Text(if (u.state == "recording") T("Stop recording") else T("Cancel recording")) }
            else TvButton(TvStyle.Primary, onClick = { scope.launch { state.say(Actions.cancel(state, u)); back() } }) { Text(T("Yes, cancel it (auto-record won't re-add it)")) }
        }
        if (u.kind == "autorecord" && u.rule != null) {
            if (u.state == "skipped") TvButton(TvStyle.Secondary, onClick = { scope.launch { state.say(Actions.skip(state, u, undo = true)); back() } }) { Text(T("Un-skip")) }
            else TvButton(TvStyle.Secondary, onClick = { scope.launch { state.say(Actions.skip(state, u)); back() } }) { Text(T("Skip this one")) }
        }
        TvButton(TvStyle.Secondary, onClick = back) { Text(T("Back")) }
    }
}

@Composable
private fun FilmPage(state: AppState, film: Film, back: () -> Unit) {
    val ctx = LocalContext.current
    val films by state.films.collectAsState()
    val f = films?.items?.firstOrNull { it.id == film.id } ?: film
    val playable = state.orderedSources(f).isNotEmpty()
    val resume = Films.resumeAt(f)
    val watched = Films.watched(f)
    val homeOk by state.homeOk.collectAsState()
    val poster = state.posterOf(f, homeOk)
    // films: the poster on the right (the archived recordings have none)
    val side: (@Composable () -> Unit)? =
        if (f.archive) null else ({ FilmPoster(f, poster, Modifier.width(220.dp), corner = 14.dp, titleSize = 20.sp, badges = false) })
    // TMDB details (facts, director, cast, trailer) and the subtitles: only what the server has
    val d = uk.berrie.tv.ui.common.rememberDetails(state, f)
    val subs = uk.berrie.tv.ui.common.rememberSubtitles(state, f)
    var castOpen by remember { mutableStateOf(false) }
    var subsOpen by remember { mutableStateOf(false) }
    val castItem = uk.berrie.tv.data.CastLogic.film(f)
    DetailFrame(f.title,
        listOfNotNull(Films.infoLine(f, group = true).takeIf { it.isNotEmpty() }, d?.let { uk.berrie.tv.data.DetailsLogic.facts(it) }?.takeIf { it.isNotBlank() },
            if (watched) T("✓ watched") else null).joinToString(" · "),
        listOf(if (!playable && !f.provider && uk.berrie.tv.download.Downloads.ofFilm(state, f)?.done != true) T("Only at home: this film is on srv01, which is not reachable from here.") else "",
            f.overview.ifBlank { d?.overview ?: "" },
            d?.director?.takeIf { it.isNotBlank() }?.let { T("Director: ") + it } ?: "",
            d?.cast?.takeIf { it.isNotEmpty() }?.joinToString(", ") { c -> c.name + (c.character.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") }?.let { T("With: %s", it) } ?: "",
        ).filter { it.isNotBlank() }.joinToString("\n\n"),
        side = side,
        bodyLines = 12) {
        if (resume != null) {
            TvButton(TvStyle.Primary, onClick = { back(); PlayerActivity.film(ctx, f.id, resume) }, enabled = playable) { Text(T("Resume at ") + Fmt.duration(resume)) }
            TvButton(TvStyle.Primary, onClick = { back(); PlayerActivity.film(ctx, f.id) }, enabled = playable) { Text("▶ " + T("From the start")) }
        } else TvButton(TvStyle.Primary, onClick = { back(); PlayerActivity.film(ctx, f.id) }, enabled = playable) { Text(T("▶ Play")) }
        uk.berrie.tv.data.DetailsLogic.trailerUrl(d)?.let { url ->
            TvButton(TvStyle.Secondary, onClick = { if (!uk.berrie.tv.ui.common.openUrl(ctx, url)) state.say(T("No app to open the trailer")) }) { Text(T("Trailer")) }
        }
        if (subs.available && subs.items.isNotEmpty()) TvButton(TvStyle.Secondary, onClick = { subsOpen = true }) { Text(T("Subtitles")) }
        if (castItem != null) TvButton(TvStyle.Secondary, onClick = { castOpen = true }) { Text(T("Play on…")) }
        TvButton(TvStyle.Secondary, onClick = { val len = Films.lengthS(f); state.saveFilmProgress(f, if (watched) 0.0 else len, len, !watched) }) {
            Text(if (watched) T("Mark as not watched") else T("Mark as watched"))
        }
        TvButton(TvStyle.Secondary, onClick = back) { Text(T("Back")) }
    }
    if (castOpen && castItem != null) uk.berrie.tv.ui.common.CastDialog(state, castItem, { resume ?: 0.0 }, onDismiss = { castOpen = false })
    if (subsOpen) uk.berrie.tv.ui.common.SubtitleLanguageDialog(state, subs) { subsOpen = false }
}

@Composable
private fun ProgrammePage(state: AppState, p: Programme, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val g = state.groupOf(p.channelId)
    val now = Fmt.now()
    var done by remember { mutableStateOf(false) }
    DetailFrame(p.title, "${g?.name ?: ""} · ${Fmt.day(p.start)} ${Fmt.withServerTime(p.start, state.me?.server?.timeZone)}–${Fmt.time(p.end)}", p.description) {
        if (p.start <= now && p.end > now && g != null) TvButton(TvStyle.Primary, onClick = { PlayerActivity.live(ctx, g.key) }) { Text(T("Watch")) }
        if (p.end > now && !done) TvButton(TvStyle.Primary, onClick = { scope.launch { state.say(Actions.record(state, p)); done = true } }) { Text(T("Record")) }
        RemindButton(state, p)
        TvButton(TvStyle.Secondary, onClick = back) { Text(T("Back")) }
    }
}

/** Remind me / Reminder on for a programme that has not started (2 minutes before: a dialog on the TV). */
@Composable
internal fun RemindButton(state: AppState, p: Programme) {
    val reminders by state.reminders.collectAsState()
    if (p.start <= Fmt.now() + 60) return
    val scope = rememberCoroutineScope()
    val on = reminders.any { it.programmeId == p.id }
    TvButton(TvStyle.Secondary, onClick = { scope.launch { state.say(state.toggleReminder(p)) } }) { Text(if (on) T("🔔 Reminder on") else T("Remind me")) }
}

/** Settings → Theme (webOS themeDialog): the ten cards in a row; choosing one shows it at once and keeps it for this profile on the server. */
@Composable
internal fun TvThemeRow(state: AppState) {
    val current by state.theme.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(T("Theme"))
        Text(uk.berrie.tv.data.Themes.name(current) + T(" · your own colours and background; everyone in the family can have their own"), color = Palette.muted)
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp)) {
            items(uk.berrie.tv.data.Themes.ALL, key = { "th" + it.id }) { t ->
                TvCard(onClick = { state.chooseTheme(t.id) }, modifier = Modifier.width(200.dp)) {
                    uk.berrie.tv.ui.common.ThemeCard(t, t.id == current)
                }
            }
        }
    }
}
