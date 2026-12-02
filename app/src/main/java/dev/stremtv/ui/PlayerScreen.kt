package dev.stremtv.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.stremtv.data.AddonSubtitle
import dev.stremtv.data.PlayerPrefs
import dev.stremtv.data.Video
import dev.stremtv.data.VideoHash
import dev.stremtv.data.computeVideoHash
import dev.stremtv.data.shiftedSubtitle
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.util.Locale

private data class SubStyle(val size: Int, val color: Int, val box: Boolean, val outline: Boolean, val opacity: Int)

private val SIZES = listOf("Small" to .045f, "Medium" to .058f, "Large" to .075f, "Extra large" to .09f)
private val COLORS = listOf("White" to 0xFFFFFF, "Yellow" to 0xFFE066, "Cyan" to 0x7FE8FF)
private val OPACITIES = listOf("100%" to 255, "70%" to 180, "40%" to 100)
private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
private val FITS = listOf("Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT, "Zoom" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "Stretch" to AspectRatioFrameLayout.RESIZE_MODE_FILL)

private val langNames: Map<String, String> by lazy {
    Locale.getAvailableLocales().mapNotNull { l -> runCatching { l.isO3Language to l.getDisplayLanguage(Locale.ENGLISH) }.getOrNull() }
        .filter { it.first.isNotBlank() }.toMap()
}
private fun langName(code: String) = langNames[code.lowercase()] ?: Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }

private fun fmt(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600; val m = t % 3600 / 60; val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@OptIn(UnstableApi::class, ExperimentalTvMaterial3Api::class)
@Composable
fun PlayerScreen(
    req: PlayRequest,
    http: OkHttpClient,
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    loadSubtitles: suspend (extra: String?) -> List<AddonSubtitle> = { emptyList() },
    onNext: (Video) -> Unit = {},
) {
    val ctx = LocalContext.current
    val engine = (ctx.applicationContext as dev.stremtv.StremApp).torrents
    val prefs = remember { PlayerPrefs(ctx) }
    var url by remember { mutableStateOf(req.url) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf("") }
    val openedAt = remember(req) { android.os.SystemClock.elapsedRealtime() }
    var session by remember { mutableStateOf<dev.stremtv.data.TorrentEngine.Session?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var hud by remember { mutableStateOf(prefs.hud) }

    LaunchedEffect(req) {
        if (req.url == null && req.infoHash != null) {
            runCatching { engine.open(req.infoHash, req.fileIdx, req.trackers) }
                .onSuccess { session = it; url = it.url }
                .onFailure { error = it.message ?: "Torrent failed" }
        }
    }
    LaunchedEffect(session) {
        val sx = session ?: return@LaunchedEffect
        while (true) {
            info = "${sx.peers} peers · ${sx.downSpeed / 1024} KB/s · ${(sx.progress * 100).toInt()}%"
            delay(1000)
        }
    }
    DisposableEffect(req) { onDispose { req.infoHash?.let { engine.stopIf(it) } } }

    val playUrl = url
    if (playUrl == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error ?: "Connecting…", color = Color.White, fontSize = 22.sp)
                if (error == null) Text("Torrent streams can take 10–40 seconds to start", color = TextSecondary, fontSize = 14.sp)
            }
        }
        return
    }

    val next = remember(req) {
        val i = req.episodes.indexOfFirst { it.id == req.videoId }
        if (i >= 0) req.episodes.getOrNull(i + 1) else null
    }
    var ended by remember { mutableStateOf(false) }

    val player = remember(playUrl) {
        // The shared client caches GETs on disk and times reads out after 15 s. For video that means OkHttp tee-writes the
        // whole stream into its 50 MB cache, and a torrent piece that takes a while makes the loopback read time out.
        val playerHttp = http.newBuilder().cache(null).readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
        val dataSource = DefaultDataSource.Factory(ctx, OkHttpDataSource.Factory(playerHttp))
        ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(20_000, 90_000, 1_500, 3_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .build().apply {
                addListener(object : Player.Listener {
                    private var firstFrame = false
                    override fun onRenderedFirstFrame() {
                        if (firstFrame) return
                        firstFrame = true
                        android.util.Log.i("TorrentEngine", "first frame ${android.os.SystemClock.elapsedRealtime() - openedAt}ms after opening the player")
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        buffering = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                        if (state == Player.STATE_ENDED) ended = true
                    }
                })
                setMediaItem(MediaItem.fromUri(playUrl), req.startMs)
                playWhenReady = true
                prepare()
            }
    }

    // ---- UI state ----
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var playing by remember { mutableStateOf(true) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var pendingSeek by remember { mutableStateOf<Long?>(null) }
    var controls by remember { mutableStateOf(true) }
    var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var panel by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("main") }
    var otherLang by remember { mutableStateOf<String?>(null) }
    var addonSubs by remember { mutableStateOf<List<AddonSubtitle>?>(null) }
    var hashDone by remember { mutableStateOf(false) }
    var activeAddonSub by remember { mutableStateOf<AddonSubtitle?>(null) }
    var subDelay by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableStateOf(1f) }
    var fit by remember { mutableStateOf(0) }
    var style by remember { mutableStateOf(SubStyle(prefs.subSize, prefs.subColor, prefs.subBox, prefs.subOutline, prefs.subOpacity)) }
    val root = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    fun saveStyle(st: SubStyle) {
        style = st
        prefs.subSize = st.size; prefs.subColor = st.color; prefs.subBox = st.box; prefs.subOutline = st.outline; prefs.subOpacity = st.opacity
    }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(player) {
        var marked = false
        while (true) {
            pos = player.currentPosition
            dur = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            if (!marked && dur > 0 && pos > dur * 0.9) { prefs.markWatched(req.videoId); marked = true }
            if (controls && player.isPlaying && System.currentTimeMillis() - lastKey > 4000 && !panel) controls = false
            delay(500)
        }
    }
    LaunchedEffect(player) {
        while (true) {
            delay(30_000)
            if (player.isPlaying && player.duration != C.TIME_UNSET) onProgress(player.currentPosition, player.duration)
        }
    }
    DisposableEffect(player) {
        onDispose {
            val d = player.duration
            if (d != C.TIME_UNSET && d > 0) onProgress(player.currentPosition, d)
            player.release()
        }
    }
    LaunchedEffect(ended) {
        if (ended) {
            prefs.markWatched(req.videoId)
            if (next != null) onNext(next)
        }
    }
    LaunchedEffect(pendingSeek) {
        val t = pendingSeek ?: return@LaunchedEffect
        delay(550)
        player.seekTo(t); pos = t; pendingSeek = null
    }

    // Subtitle lists: a quick generic query first, then one keyed on the file's hash so the exact release matches.
    LaunchedEffect(playUrl) {
        addonSubs = runCatching { loadSubtitles(null) }.getOrDefault(emptyList())
        val vh: VideoHash? = withTimeoutOrNull(30_000) { computeVideoHash(http, session?.probeUrl ?: playUrl) }
        if (vh != null) {
            val name = session?.fileName ?: playUrl.substringAfterLast('/').substringBefore('?')
            val extra = "videoHash=${vh.hash}&videoSize=${vh.size}&filename=${java.net.URLEncoder.encode(name, "UTF-8")}"
            val matched = runCatching { loadSubtitles(extra) }.getOrDefault(emptyList())
            if (matched.isNotEmpty()) addonSubs = (matched + addonSubs.orEmpty()).distinctBy { it.item.url }
        }
        hashDone = true
    }
    LaunchedEffect(panel) { if (!panel) runCatching { root.requestFocus() } }
    LaunchedEffect(Unit) { runCatching { root.requestFocus() } }

    fun wake() { controls = true; lastKey = System.currentTimeMillis() }

    fun selectEmbedded(type: Int, group: Tracks.Group?) {
        val b = player.trackSelectionParameters.buildUpon()
        if (group == null) b.setTrackTypeDisabled(type, true)
        else b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        player.trackSelectionParameters = b.build()
    }

    fun useAddonSub(s: AddonSubtitle?, delayMs: Long = subDelay) {
        val keepPos = player.currentPosition
        val playWhen = player.playWhenReady
        activeAddonSub = s
        subDelay = delayMs
        scope.launch {
            var uri: android.net.Uri? = s?.item?.url?.let(android.net.Uri::parse)
            if (s != null && delayMs != 0L) {
                shiftedSubtitle(http, ctx.cacheDir, s.item.url, delayMs)?.let { uri = android.net.Uri.fromFile(it) }
            }
            val item = MediaItem.Builder().setUri(playUrl).apply {
                if (s != null && uri != null) {
                    val u = (uri.toString()).lowercase()
                    val mime = when {
                        u.contains(".vtt") -> MimeTypes.TEXT_VTT
                        u.contains(".ass") || u.contains(".ssa") -> MimeTypes.TEXT_SSA
                        else -> MimeTypes.APPLICATION_SUBRIP
                    }
                    setSubtitleConfigurations(listOf(
                        MediaItem.SubtitleConfiguration.Builder(uri!!)
                            .setMimeType(mime).setLanguage(s.item.lang).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
                    ))
                }
            }.build()
            player.setMediaItem(item, keepPos)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, s == null).build()
            player.playWhenReady = playWhen
            player.prepare()
        }
        if (s != null) prefs.subLang = s.item.lang
    }

    // Apply language preferences once: audio track, then an embedded or addon subtitle.
    var audioDone by remember { mutableStateOf(false) }
    LaunchedEffect(tracks) {
        if (audioDone) return@LaunchedEffect
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (groups.isEmpty()) return@LaunchedEffect
        audioDone = true
        val pref = prefs.audioLang
        if (pref.isNotBlank() && groups.size > 1) {
            groups.firstOrNull { PlayerPrefs.matches(it.mediaTrackGroup.getFormat(0).language, pref) }?.let {
                if (!it.isSelected) selectEmbedded(C.TRACK_TYPE_AUDIO, it)
            }
        }
    }
    var subsDone by remember { mutableStateOf(false) }
    LaunchedEffect(tracks.groups.isNotEmpty()) {
        if (subsDone || tracks.groups.isEmpty()) return@LaunchedEffect
        val pref = prefs.subLang
        if (pref.isBlank()) { subsDone = true; return@LaunchedEffect }
        // Wait (bounded) for the addon lists so the hash-matched results win over generic ones.
        withTimeoutOrNull(8_000) { snapshotFlow { hashDone }.first { it } }
        subsDone = true
        val emb = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && PlayerPrefs.matches(it.mediaTrackGroup.getFormat(0).language, pref) }
        if (emb != null) { selectEmbedded(C.TRACK_TYPE_TEXT, emb); return@LaunchedEffect }
        addonSubs?.firstOrNull { PlayerPrefs.matches(it.item.lang, pref) }?.let { useAddonSub(it) }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(root).focusable()
            .onPreviewKeyEvent { e ->
                if (panel) return@onPreviewKeyEvent false
                val handled = e.key in listOf(Key.DirectionCenter, Key.Enter, Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown, Key.MediaPlayPause, Key.Menu)
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent handled
                val repeat = e.nativeKeyEvent.repeatCount
                fun seekBy(sign: Int) {
                    val base = pendingSeek ?: player.currentPosition
                    val step = if (repeat > 3) 30_000 else 10_000
                    pendingSeek = (base + sign * step).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
                    wake()
                }
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.MediaPlayPause, Key.Spacebar -> { if (player.isPlaying) player.pause() else player.play(); wake() }
                    Key.MediaPlay -> { player.play(); wake() }
                    Key.MediaPause -> { player.pause(); wake() }
                    Key.DirectionRight, Key.MediaFastForward -> seekBy(1)
                    Key.DirectionLeft, Key.MediaRewind -> seekBy(-1)
                    Key.DirectionUp, Key.DirectionDown, Key.Menu -> { page = "main"; panel = true; wake() }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                PlayerView(c).apply {
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    this.player = player
                    keepScreenOn = true
                }
            },
            update = { v ->
                v.resizeMode = FITS[fit].second
                v.subtitleView?.apply {
                    setFractionalTextSize(SIZES[style.size].second)
                    val fg = (OPACITIES[style.opacity].second shl 24) or COLORS[style.color].second
                    setStyle(
                        CaptionStyleCompat(
                            fg,
                            if (style.box) 0xAA000000.toInt() else android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT,
                            if (style.outline && !style.box) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
                            android.graphics.Color.BLACK, null,
                        )
                    )
                    setApplyEmbeddedStyles(false)
                }
            },
        )

        // Torrent HUD.
        if (hud && session != null) {
            Text(
                info, color = Color.White, fontSize = 14.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(start = 44.dp, top = 28.dp)
                    .background(Color.Black.copy(.55f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // Up-next card near the end of an episode.
        val remaining = dur - pos
        if (next != null && dur > 0 && remaining < 45_000 && !panel) {
            Column(
                Modifier.align(Alignment.BottomEnd).padding(end = 64.dp, bottom = 170.dp).width(360.dp)
                    .background(PanelScrim, RoundedCornerShape(16.dp)).padding(16.dp)
            ) {
                Text("Up next", fontSize = 14.sp, color = TextMuted)
                Text("S${next.season}:E${next.episode} · ${next.label}", fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Plays in ${(remaining / 1000).coerceAtLeast(0)}s  ·  Press up for options", fontSize = 14.sp, color = TextMuted, modifier = Modifier.padding(top = 4.dp))
            }
        }

        // Bottom transport bar.
        if (controls || !playing || panel || pendingSeek != null) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(.55f)).padding(start = 64.dp, end = 64.dp, top = 18.dp, bottom = 40.dp)) {
                Column {
                    Text(req.title, fontSize = 24.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val shown = pendingSeek ?: pos
                    val frac = if (dur > 0) (shown.toFloat() / dur).coerceIn(0f, 1f) else 0f
                    // Seek bubble tracks the target position while scrubbing.
                    Row(Modifier.fillMaxWidth().padding(start = 108.dp, end = 90.dp).height(24.dp)) {
                        if (pendingSeek != null) {
                            androidx.compose.foundation.layout.Spacer(Modifier.weight(frac.coerceIn(0.02f, 0.98f)))
                            Text(fmt(shown), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.background(Color.White, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp), color = Color.Black)
                            androidx.compose.foundation.layout.Spacer(Modifier.weight((1f - frac).coerceIn(0.02f, 0.98f)))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(40.dp)) { if (playing) PauseGlyph() else androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, null, Modifier.size(24.dp), tint = Color.White) }
                        Text(fmt(shown), fontSize = 16.sp, modifier = Modifier.width(72.dp))
                        Box(Modifier.weight(1f).height(6.dp).background(Color.White.copy(.25f), RoundedCornerShape(3.dp))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(Color.White, RoundedCornerShape(3.dp)))
                        }
                        Text("-" + fmt(dur - shown), fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
                    }
                    Text("Press up for audio and subtitles", fontSize = 14.sp, color = TextMuted, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }

        if (buffering && session != null) {
            Text(
                "Buffering · $info", color = Color.White, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color.Black.copy(.6f), RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        if (panel) {
            val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            val subsOff = !tracks.isTypeSelected(C.TRACK_TYPE_TEXT)
            Box(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(460.dp).background(PanelScrim)
                    .onPreviewKeyEvent { e ->
                        if (e.key == Key.Back) { if (e.type == KeyEventType.KeyDown) { if (page == "otherLang") page = "other" else if (page != "main") page = "main" else panel = false }; true } else false
                    }
                    .padding(horizontal = 24.dp, vertical = 28.dp)
            ) {
                val first = remember { FocusRequester() }
                // The list keeps its scroll offset across pages; without resetting it, the first item isn't composed and the
                // focus request below fails silently, leaving nothing focused.
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(page) { listState.scrollToItem(0); delay(60); runCatching { first.requestFocus() } }
                fun fm(): Modifier = Modifier.focusRequester(first)
                val pref = prefs.subLang
                val activeLabel = activeAddonSub?.let { langName(it.item.lang) + " (addon)" }
                    ?: textGroups.firstOrNull { it.isSelected }?.let { "Embedded" } ?: "Off"
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxHeight()) {
                    when (page) {
                        "main" -> {
                            if (next != null) item { Choice("Next episode · S${next.season}:E${next.episode}", false, fm()) { panel = false; onNext(next) } }
                            item { Choice("Subtitles  ·  $activeLabel", false, if (next != null) Modifier else fm()) { page = "subs" } }
                            if (activeAddonSub != null) item {
                                Choice("Subtitle delay  ·  ${if (subDelay >= 0) "+" else ""}${"%.1f".format(subDelay / 1000f)}s", false) { page = "delay" }
                            }
                            item { Choice("Subtitle style", false) { page = "style" } }
                            item { Choice("Playback  ·  ${if (speed == 1f) "Normal" else "${speed}x"}, ${FITS[fit].first}", false) { page = "playback" } }
                            if (audioGroups.size > 1) item { Choice("Audio  ·  ${audioGroups.size} tracks", false) { page = "audio" } }
                        }
                        "subs" -> {
                            item { Heading("Subtitles") }
                            item { Choice("Off", subsOff && activeAddonSub == null, fm()) { selectEmbedded(C.TRACK_TYPE_TEXT, null); if (activeAddonSub != null) useAddonSub(null) } }
                            textGroups.forEachIndexed { i, g ->
                                val f = g.mediaTrackGroup.getFormat(0)
                                val label = "Embedded · " + (f.label ?: f.language?.let(::langName) ?: "Track ${i + 1}")
                                item { Choice(label, g.isSelected && activeAddonSub == null) { if (activeAddonSub != null) useAddonSub(null); selectEmbedded(C.TRACK_TYPE_TEXT, g) } }
                            }
                            val subs = addonSubs
                            if (subs == null) item { Text("Loading addon subtitles…", fontSize = 14.sp, color = TextSecondary) }
                            else {
                                val mine = subs.filter { it.item.lang == pref || (pref.isBlank() && it.item.lang == "eng") }
                                mine.forEachIndexed { i, s ->
                                    item(key = s.item.url) { Choice("${langName(s.item.lang)} ${i + 1} · ${s.addon}", activeAddonSub?.item?.url == s.item.url) { useAddonSub(s, 0L) } }
                                }
                                if (mine.isEmpty()) item { Text("No ${PlayerPrefs.langLabel(pref)} subtitles found", fontSize = 14.sp, color = TextSecondary) }
                                if (subs.size > mine.size) item { Choice("Other languages", false) { page = "other" } }
                            }
                        }
                        "other" -> {
                            item { Heading("Other languages") }
                            val byLang = addonSubs.orEmpty().filter { it.item.lang != pref }.groupBy { it.item.lang }
                                .entries.sortedBy { langName(it.key) }
                            byLang.forEachIndexed { idx, (lang, list) ->
                                item(key = lang) {
                                    Choice("${langName(lang)}  ·  ${list.size}", activeAddonSub?.item?.lang == lang, if (idx == 0) fm() else Modifier) { otherLang = lang; page = "otherLang" }
                                }
                            }
                        }
                        "otherLang" -> {
                            val lang = otherLang.orEmpty()
                            item { Heading(langName(lang)) }
                            addonSubs.orEmpty().filter { it.item.lang == lang }.forEachIndexed { idx, s ->
                                item(key = s.item.url) { Choice("${idx + 1} · ${s.addon}", activeAddonSub?.item?.url == s.item.url, if (idx == 0) fm() else Modifier) { useAddonSub(s, 0L) } }
                            }
                        }
                        "delay" -> {
                            item { Heading("Subtitle delay  ·  ${if (subDelay >= 0) "+" else ""}${"%.1f".format(subDelay / 1000f)}s") }
                            item { Choice("Earlier  (−0.5s)", false, fm()) { useAddonSub(activeAddonSub, subDelay - 500) } }
                            item { Choice("Later  (+0.5s)", false) { useAddonSub(activeAddonSub, subDelay + 500) } }
                            item { Choice("Reset", false) { useAddonSub(activeAddonSub, 0L) } }
                        }
                        "style" -> {
                            item { Heading("Subtitle style") }
                            item { Choice("Size: ${SIZES[style.size].first}", false, fm()) { saveStyle(style.copy(size = (style.size + 1) % SIZES.size)) } }
                            item { Choice("Color: ${COLORS[style.color].first}", false) { saveStyle(style.copy(color = (style.color + 1) % COLORS.size)) } }
                            item { Choice("Opacity: ${OPACITIES[style.opacity].first}", false) { saveStyle(style.copy(opacity = (style.opacity + 1) % OPACITIES.size)) } }
                            item { Choice("Outline: ${if (style.outline) "On" else "Off"}", false) { saveStyle(style.copy(outline = !style.outline)) } }
                            item { Choice("Background: ${if (style.box) "On" else "Off"}", false) { saveStyle(style.copy(box = !style.box)) } }
                        }
                        "playback" -> {
                            item { Heading("Playback") }
                            item { Choice("Speed: ${if (speed == 1f) "Normal" else "${speed}x"}", false, fm()) {
                                speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]; player.setPlaybackSpeed(speed)
                            } }
                            item { Choice("Video: ${FITS[fit].first}", false) { fit = (fit + 1) % FITS.size } }
                            if (session != null) item { Choice("Torrent info: ${if (hud) "On" else "Off"}", false) { hud = !hud; prefs.hud = hud } }
                        }
                        "audio" -> {
                            item { Heading("Audio") }
                            audioGroups.forEachIndexed { i, g ->
                                val f = g.mediaTrackGroup.getFormat(0)
                                val label = (f.label ?: f.language?.let(::langName) ?: "Track ${i + 1}") + (f.channelCount.takeIf { it > 0 }?.let { " · ${it}ch" } ?: "")
                                item { Choice(label, g.isSelected, if (i == 0) fm() else Modifier) { selectEmbedded(C.TRACK_TYPE_AUDIO, g) } }
                            }
                        }
                    }
                }
            }
            BackHandler { if (page == "otherLang") page = "other" else if (page != "main") page = "main" else panel = false }
        }
    }
}

@Composable
private fun Heading(t: String) =
    Text(t, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color.White.copy(.16f) else Color.White.copy(.06f),
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(28.dp)) {
                if (selected) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Check, null, Modifier.size(18.dp), tint = androidx.tv.material3.LocalContentColor.current)
            }
            Text(label, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PauseGlyph() {
    Row(Modifier.size(24.dp).padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
        repeat(2) { Box(Modifier.width(6.dp).fillMaxHeight().background(Color.White, RoundedCornerShape(1.dp))) }
    }
}
