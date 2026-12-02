package dev.stremtv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.tv.material3.Button
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.ModalNavigationDrawer
import androidx.tv.material3.NavigationDrawerItem
import androidx.tv.material3.NavigationDrawerItemDefaults
import androidx.tv.material3.NavigationDrawerScope
import androidx.tv.material3.Text
import androidx.tv.material3.rememberDrawerState
import dev.stremtv.StremApp
import dev.stremtv.data.CatalogRow
import dev.stremtv.data.MetaPreview
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private sealed interface Screen {
    data class Detail(val meta: MetaPreview) : Screen
    data class Player(val req: PlayRequest) : Screen
}

private sealed interface Dest {
    data object Search : Dest
    data object Home : Dest
    data object Movies : Dest
    data object Series : Dest
    data object Library : Dest
    data object Settings : Dest
    data class Addon(val name: String) : Dest
}

@Composable
fun AppRoot(vm: AppViewModel) {
    val boot by vm.boot.collectAsState()
    val stack = remember { mutableStateListOf<Screen>() }
    val nextScope = androidx.compose.runtime.rememberCoroutineScope()

    when (boot) {
        AppViewModel.Boot.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text("StremTV", fontSize = 32.sp, fontWeight = FontWeight.Medium)
        }
        AppViewModel.Boot.NeedsLogin -> LoginScreen(vm)
        AppViewModel.Boot.Ready -> {
            BackHandler(enabled = stack.isNotEmpty()) { stack.removeAt(stack.lastIndex) }
            AnimatedContent(
                targetState = stack.lastOrNull(),
                transitionSpec = {
                    fun depth(s: Screen?) = when (s) { null -> 0; is Screen.Detail -> 1; is Screen.Player -> 2 }
                    val push = depth(targetState) > depth(initialState)
                    val player = targetState is Screen.Player || initialState is Screen.Player
                    val spec = when {
                        // Player: plain fade, no scaling of a video surface.
                        player -> fadeIn(tween(300)) togetherWith fadeOut(tween(220))
                        // Opening a page: new page fades up from slightly smaller, old one fades away.
                        push -> (fadeIn(tween(260, delayMillis = 60)) + scaleIn(tween(260), initialScale = 0.94f)) togetherWith fadeOut(tween(180))
                        // Leaving a page: it fades and shrinks away, revealing the page beneath.
                        else -> fadeIn(tween(260, delayMillis = 80)) togetherWith (fadeOut(tween(220)) + scaleOut(tween(240), targetScale = 0.94f))
                    }
                    // On leave, keep the outgoing page above the incoming one so its exit is actually visible.
                    spec.apply { targetContentZIndex = if (push || player) 1f else -1f }
                },
                label = "screen",
            ) { top ->
                when (top) {
                    null -> MainShell(vm, onOpen = { stack.add(Screen.Detail(it)) })
                    is Screen.Detail -> DetailScreen(
                        vm, top.meta,
                        onPlay = { stack.add(Screen.Player(it)) },
                        onBack = { stack.removeAt(stack.lastIndex) },
                    )
                    is Screen.Player -> PlayerScreen(
                        top.req, (LocalContext.current.applicationContext as StremApp).http,
                        onProgress = { pos, dur -> vm.saveProgress(top.req.meta, top.req.videoId, pos, dur, top.req.videoOrder) },
                        loadSubtitles = { extra -> vm.repo.subtitles(top.req.meta.type, top.req.videoId, extra) },
                        onNext = { v ->
                            val idx = stack.lastIndex
                            nextScope.launch {
                                vm.nextRequest(top.req, v)?.let { if (stack.lastIndex == idx) stack[idx] = Screen.Player(it) }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** tvOS-style shell: a floating rounded sidebar that expands when focused and collapses to an icon rail. */
@OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun MainShell(vm: AppViewModel, onOpen: (MetaPreview) -> Unit) {
    var dest by remember { mutableStateOf<Dest>(Dest.Home) }
    val addons by vm.repo.addons.collectAsState()
    val focusManager = LocalFocusManager.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    val contentFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val backdropLayer = rememberGraphicsLayer()
    // One focus requester per sidebar entry, so opening the sidebar can land on the section you're in.
    val requesters = remember { mutableMapOf<Dest, FocusRequester>() }
    fun req(d: Dest) = requesters.getOrPut(d) { FocusRequester() }
    var panelPos by remember { mutableStateOf(Offset.Zero) }
    val sidebarOpen = drawerState.currentValue == DrawerValue.Open
    val blurOk = Build.VERSION.SDK_INT >= 31

    // Hand focus to the content area explicitly: the nearest focusable to the right of a sidebar item is often
    // a shelf far below it, so directional search alone can leave the user stuck in the sidebar.
    fun exitSidebar() {
        // The page attaches contentFocus to its first item; pages without one fall back to a directional move.
        if (runCatching { contentFocus.requestFocus() }.isFailure) focusManager.moveFocus(FocusDirection.Right)
    }
    fun go(d: Dest) { dest = d; scope.launch { delay(120); exitSidebar() } }

    BackHandler(enabled = drawerState.currentValue == DrawerValue.Open) { exitSidebar() }

    // Whenever the sidebar opens, start on the current section instead of whichever item is nearest/first.
    // Only when the sidebar really holds focus: the open state lags the focus change, and re-grabbing focus
    // after the user already left (or at app start) would pop the sidebar open by itself.
    var sidebarHasFocus by remember { mutableStateOf(false) }
    // The page is captured and blurred only while the sidebar has focus or is open.
    val glassActive = blurOk && (sidebarOpen || sidebarHasFocus)
    LaunchedEffect(sidebarOpen) { if (sidebarOpen && sidebarHasFocus) runCatching { req(dest).requestFocus() } }

    // When this shell appears (app start, or returning from a detail page) put focus on the content,
    // not on the first sidebar item, so the sidebar doesn't pop open by itself.
    // The first attempt can fail because the posters haven't loaded yet, so retry until focus has left the sidebar.
    // (At launch nothing has focus at all, so wait for the content itself to hold it.)
    var contentHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(12) {
            delay(350)
            if (contentHasFocus) return@LaunchedEffect
            exitSidebar()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimBrush = androidx.compose.ui.graphics.SolidColor(Color.Transparent),
        drawerContent = { value ->
            val open = value == DrawerValue.Open
            // Frosted glass only while the sidebar is in use (and on Android 12+, where RenderEffect blur exists).
            // Capturing the page and re-blurring it every frame was the cause of laggy sidebar animations and of
            // extra load while browsing, so the collapsed rail is a plain dark tint instead.
            val glass = glassActive
            val tint by animateColorAsState(
                when {
                    glass && open -> Color(0x66101014)      // light dark tint over the blur
                    glass -> Color(0x990B0B0D)           // opening/closing: blurred and darker
                    open -> Color(0xE61C1C20)            // fallback: opaque-ish panel
                    else -> Color.Transparent            // hidden: only the profile picture is visible
                },
                label = "panel",
            )
            // The panel's width is set here (the stock drawer items used to size it); only this one value animates.
            val panelWidth by animateDpAsState(if (open) 278.dp else 44.dp, tween(180), label = "panelWidth")
            // Hidden: just the avatar. The entries stay composed (but invisible) so pressing Left still focuses them,
            // which is what opens the panel.
            val hPad by animateDpAsState(if (open) 12.dp else 0.dp, tween(180), label = "panelPad")
            val itemsAlpha by animateFloatAsState(if (open) 1f else 0f, tween(140), label = "itemsAlpha")
            val borderColor by animateColorAsState(if (open) Hairline else Color.Transparent, label = "panelBorder")
            Box(
                // Inset from the screen edges: many TVs overscan and crop the outer few percent.
                Modifier.fillMaxHeight().padding(start = if (open) SafeInsetStart else 28.dp, top = 28.dp, bottom = 28.dp, end = 14.dp)
                    .width(panelWidth)
                    .clip(RoundedCornerShape(36.dp))
                    .onGloballyPositioned { panelPos = it.positionInRoot() }
                    .border(
                        1.dp,
                        SolidColor(borderColor),
                        RoundedCornerShape(36.dp),
                    ),
            ) {
                if (glass) {
                    // A blurred copy of the page behind the panel, aligned to the screen so it reads as see-through.
                    Box(
                        Modifier.matchParentSize()
                            .graphicsLayer { renderEffect = BlurEffect(72f, 72f, TileMode.Clamp) }
                            .drawBehind { translate(-panelPos.x, -panelPos.y) { drawLayer(backdropLayer) } }
                    )
                }
                Box(Modifier.matchParentSize().background(tint))
            Column(
                Modifier
                    .fillMaxHeight()
                    .focusProperties { enter = { req(dest) } }
                    .focusGroup()
                    .onFocusChanged { sidebarHasFocus = it.hasFocus }
                    .padding(horizontal = hPad, vertical = 16.dp)
                    .onPreviewKeyEvent { e ->
                        if (e.key == Key.DirectionRight && e.type == KeyEventType.KeyDown) { exitSidebar(); true } else false
                    },
            ) {
                // Header stays pinned; only the list below scrolls, so focus changes never push the avatar out of view.
                ProfileHeader(vm.repo.userName, open)
                Column(
                    Modifier.weight(1f).graphicsLayer { alpha = itemsAlpha }.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                SideItem(open, Icons.Filled.Search, "Search", dest == Dest.Search, Modifier.focusRequester(req(Dest.Search))) { go(Dest.Search) }
                SideItem(open, Icons.Filled.Home, "Home", dest == Dest.Home, Modifier.focusRequester(req(Dest.Home))) { go(Dest.Home) }
                SideItem(open, Icons.Filled.PlayArrow, "Movies", dest == Dest.Movies, Modifier.focusRequester(req(Dest.Movies))) { go(Dest.Movies) }
                SideItem(open, Icons.Filled.List, "Series", dest == Dest.Series, Modifier.focusRequester(req(Dest.Series))) { go(Dest.Series) }
                SideItem(open, Icons.Filled.Favorite, "Library", dest == Dest.Library, Modifier.focusRequester(req(Dest.Library))) { go(Dest.Library) }
                SideItem(open, Icons.Filled.Settings, "Settings", dest == Dest.Settings, Modifier.focusRequester(req(Dest.Settings))) { go(Dest.Settings) }
                if (open && addons.isNotEmpty()) {
                    Text("Addons", Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp), fontSize = 16.sp, color = TextMuted, maxLines = 1, softWrap = false)
                }
                if (addons.isNotEmpty()) addons.forEach { a ->
                    AddonItem(open, a.manifest.name, dest == Dest.Addon(a.manifest.name), Modifier.focusRequester(req(Dest.Addon(a.manifest.name)))) { go(Dest.Addon(a.manifest.name)) }
                }
                }
            }
            }
        },
    ) {
        Box(
            Modifier.fillMaxSize().focusGroup().onFocusChanged { contentHasFocus = it.hasFocus }
                // One shared page background for every screen. It is drawn inside the captured layer, so the
                // blurred copy behind the rail is opaque and looks identical on Home, Movies, Settings, etc.
                // Capture the page into a layer so the rail can blur whatever scrolls under it.
                .then(
                    if (glassActive) Modifier.drawWithContent {
                        backdropLayer.record {
                            drawRect(GrayBackground)
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(backdropLayer)
                    } else Modifier.background(GrayBackground)
                )
        ) {
            androidx.compose.runtime.CompositionLocalProvider(LocalContentFocus provides contentFocus) {
                Crossfade(targetState = dest, animationSpec = tween(200), label = "section") { d ->
                    when (d) {
                        Dest.Home -> HomeScreen(vm, onOpen)
                        Dest.Movies -> HomeScreen(vm, onOpen, type = "movie")
                        Dest.Series -> HomeScreen(vm, onOpen, type = "series")
                        is Dest.Addon -> HomeScreen(vm, onOpen, addon = d.name)
                        Dest.Library -> LibraryScreen(vm, onOpen)
                        Dest.Search -> SearchScreen(vm, onOpen)
                        Dest.Settings -> AccountScreen(vm)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ProfileHeader(name: String, open: Boolean) {
    var time by remember { mutableStateOf(LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm a"))) }
    LaunchedEffect(Unit) {
        while (true) { time = LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm a")); delay(20_000) }
    }
    // Fixed height and no text wrapping: the name/time appear while the panel is still narrow, and wrapping into
    // many lines there made the header tall for a few frames, pushing the whole sidebar down before it snapped back.
    Row(Modifier.padding(start = if (open) 4.dp else 0.dp, top = 4.dp, bottom = 24.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(.14f)), Alignment.Center) {
            Text(name.take(1).uppercase().ifBlank { "?" }, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
        if (open) {
            Text(
                name, Modifier.padding(start = 14.dp, end = 12.dp).widthIn(max = 118.dp), fontSize = 18.sp, maxLines = 1,
                softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = TextPrimary,
            )
            Text(time, fontSize = 16.sp, color = TextMuted, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * Lightweight sidebar row: one focusable Row with a pill background and no per-item animation.
 * The stock NavigationDrawerItem animates its own width/label and, with ~19 entries, made opening and closing the
 * sidebar drop to a few frames per second on weak TV hardware.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RailItem(
    open: Boolean, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = if (focused) Color.Black else Color.White
    val bg = when {
        focused -> Color.White
        // The section you're in is only softly tinted; the bright white pill belongs to the item you're about to pick.
        selected -> Color.White.copy(.12f)
        else -> Color.Transparent
    }
    Row(
        modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(28.dp)).background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            // Collapsed: 10 + 36 + 10 = the 56dp pill, so the icon box isn't squeezed off-centre.
            .padding(start = 10.dp, end = if (open) 16.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp), Alignment.Center) { icon(fg) }
        if (open) Text(label, Modifier.padding(start = 12.dp), fontSize = 18.sp, maxLines = 1, softWrap = false, color = fg)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SideItem(open: Boolean, icon: ImageVector, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    RailItem(open, label, selected, modifier, onClick) { fg -> Icon(icon, null, Modifier.size(24.dp), tint = fg) }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AddonItem(open: Boolean, name: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    RailItem(open, name, selected, modifier, onClick) { fg ->
        Box(Modifier.size(36.dp).clip(CircleShape).background(fg.copy(.10f)), Alignment.Center) {
            Text(name.take(1).uppercase(), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = fg)
        }
    }
}

@Composable
private fun LibraryScreen(vm: AppViewModel, onOpen: (MetaPreview) -> Unit) {
    val library by vm.library.collectAsState()
    val rows = remember(library) {
        library.filter { !it.removed && (it.type == "movie" || it.type == "series") }
            .sortedByDescending { it.mtime }
            .groupBy { it.type }
            .map { (t, items) ->
                CatalogRow(if (t == "movie") "Movies" else "Series", items.map { MetaPreview(it.id, it.type, it.name, it.poster) })
            }
    }
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text(if (vm.repo.isLoggedIn) "Your library is empty" else "Sign in to see your library", color = TextSecondary)
        }
    } else CatalogScreen(rows, emptyMap(), onOpen)
}

@Composable
private fun SearchScreen(vm: AppViewModel, onOpen: (MetaPreview) -> Unit) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<CatalogRow>>(emptyList()) }
    val firstResult = LocalContentFocus.current

    // Debounced search: wait for the user to stop typing before hitting every addon.
    LaunchedEffect(query) {
        if (query.length < 2) { results = emptyList(); return@LaunchedEffect }
        delay(450)
        results = runCatching { vm.search(query) }.getOrDefault(emptyList())
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            query, { query = it },
            Modifier.padding(start = RailInset + 8.dp, top = 24.dp, bottom = 8.dp).width(480.dp)
                // A text field swallows D-pad down; hand focus to the first result instead.
                .onPreviewKeyEvent { e ->
                    if (e.key == Key.DirectionDown) {
                        if (e.type == KeyEventType.KeyDown) runCatching { firstResult?.requestFocus() }.onFailure { return@onPreviewKeyEvent false }
                        true
                    } else false
                },
            singleLine = true, label = { Text("Search") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(),
        )
        Box(Modifier.fillMaxSize()) { CatalogScreen(results, emptyMap(), onOpen) }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AccountScreen(vm: AppViewModel) {
    val addons by vm.repo.addons.collectAsState()
    Column(
        Modifier.fillMaxSize().padding(start = RailInset + 24.dp, top = 56.dp, end = 56.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Settings", fontSize = 32.sp, fontWeight = FontWeight.Medium)
        Text(
            if (vm.repo.isLoggedIn) "Signed in as ${vm.repo.userName}. Addons and library are synced" else "Not signed in. Using Cinemeta only",
            fontSize = 18.sp,
        )
        Text("${addons.size} addons: " + addons.joinToString { it.manifest.name }, color = TextSecondary, maxLines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
            Button(
                onClick = { vm.loadHome() },
                modifier = LocalContentFocus.current?.let { Modifier.focusRequester(it) } ?: Modifier,
            ) { Text("Refresh") }
            Button(onClick = { vm.logout() }) { Text(if (vm.repo.isLoggedIn) "Sign out" else "Sign in") }
        }
        val settingsCtx = androidx.compose.ui.platform.LocalContext.current
        val prefs = remember { dev.stremtv.data.PlayerPrefs(settingsCtx) }
        var subLang by remember { mutableStateOf(prefs.subLang) }
        var audioLang by remember { mutableStateOf(prefs.audioLang) }
        var autoPick by remember { mutableStateOf(prefs.autoPick) }
        fun nextLang(cur: String): String {
            val l = dev.stremtv.data.PlayerPrefs.LANGS
            return l[(l.indexOfFirst { it.first == cur } + 1) % l.size].first
        }
        Text("Playback", fontSize = 24.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { subLang = nextLang(subLang); prefs.subLang = subLang }) {
                Text("Subtitles: ${dev.stremtv.data.PlayerPrefs.langLabel(subLang)}")
            }
            Button(onClick = { audioLang = nextLang(audioLang); prefs.audioLang = audioLang }) {
                Text("Audio: ${if (audioLang.isBlank()) "Default" else dev.stremtv.data.PlayerPrefs.langLabel(audioLang)}")
            }
            Button(onClick = { autoPick = !autoPick; prefs.autoPick = autoPick }) {
                Text("Auto-pick stream: ${if (autoPick) "On" else "Off"}")
            }
        }
    }
}
