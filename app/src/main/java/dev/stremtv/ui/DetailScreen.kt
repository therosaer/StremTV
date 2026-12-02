package dev.stremtv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.stremtv.data.Meta
import dev.stremtv.data.MetaPreview
import dev.stremtv.data.Stream
import dev.stremtv.data.info
import dev.stremtv.data.pickBest
import dev.stremtv.data.sortStreams
import dev.stremtv.data.Video
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class PlayRequest(
    val meta: MetaPreview,
    val videoId: String,
    val title: String,
    val url: String?,
    val startMs: Long,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val trackers: List<String> = emptyList(),
    val episodes: List<Video> = emptyList(),
    val streamAddon: String? = null,
    val streamRes: String? = null,
    val videoOrder: List<String> = emptyList(),
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun DetailScreen(vm: AppViewModel, preview: MetaPreview, onPlay: (PlayRequest) -> Unit, onBack: () -> Unit) {
    var meta by remember { mutableStateOf<Meta?>(null) }
    var failed by remember { mutableStateOf(false) }
    var season by remember { mutableIntStateOf(1) }
    var picking by remember { mutableStateOf<Video?>(null) }       // episode / movie being resolved
    var streams by remember { mutableStateOf<List<Pair<String, Stream>>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }            // some addons haven't answered yet
    var search by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val saved = remember(preview.id) { vm.libraryItem(preview.id) }
    val playFocus = remember { FocusRequester() }

    LaunchedEffect(preview.id) {
        runCatching { vm.repo.meta(preview.type, preview.id) }
            .onSuccess { m ->
                meta = m
                season = m.videos.mapNotNull { it.season }.filter { it > 0 }.minOrNull() ?: 1
            }
            .onFailure { failed = true }
    }
    // Land on the Play button as soon as it exists so a single OK press starts playback.
    LaunchedEffect(meta) { if (meta != null || failed) { delay(50); runCatching { playFocus.requestFocus() } } }

    BackHandler(enabled = picking != null) { search?.cancel(); picking = null }

    val m = meta
    val isSeries = preview.type == "series"
    val movieVideo = remember(preview.id) { Video(id = preview.id, title = preview.name) }
    val seasons = remember(m) { m?.videos?.mapNotNull { it.season }?.filter { it > 0 }?.distinct()?.sorted().orEmpty() }
    val firstEpisode = remember(m) {
        m?.videos?.filter { (it.season ?: 0) > 0 }?.minWithOrNull(compareBy({ it.season }, { it.episode }))
    }

    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { dev.stremtv.data.PlayerPrefs(ctx) }
    val episodeList = remember(m) { m?.videos?.filter { (it.season ?: 0) > 0 }?.sortedWith(compareBy({ it.season }, { it.episode })).orEmpty() }

    // Watched episodes from the Stremio account (works across devices), plus ones marked on this device.
    val accountWatched = remember(m, saved) {
        val w = ((saved?.raw?.get("state") as? kotlinx.serialization.json.JsonObject)?.get("watched") as? kotlinx.serialization.json.JsonPrimitive)?.content
        dev.stremtv.data.WatchedBits.watchedSet(w, m?.videos?.map { it.id }.orEmpty())
    }

    fun play(v: Video, s: Pair<String, Stream>, auto: Boolean = false) {
        val st = s.second
        if (st.url == null && st.infoHash == null) return
        if (picking?.id != v.id) return   // picker already closed (it still takes key presses while fading out)
        search?.cancel()
        val start = if (saved?.videoId == v.id) saved.timeOffset else 0L
        val title = if (isSeries && v.season != null) "${preview.name} — S${v.season}:E${v.episode} ${v.label}" else preview.name
        // Auto-pick may settle for another addon when the usual one is slow; don't let that replace the user's choice.
        if (!auto || prefs.lastAddon == null) { prefs.lastAddon = s.first; prefs.lastRes = st.info().res }
        onPlay(PlayRequest(
            preview, v.id, title, st.url, start, st.infoHash, st.fileIdx,
            st.sources.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") },
            episodeList, s.first, st.info().res, m?.videos?.map { it.id }.orEmpty(),
        ))
        picking = null
    }

    /** Find streams for [video], replacing any search still running so its results can't land under this title. */
    fun resolve(video: Video) {
        search?.cancel()
        picking = video; streams = emptyList(); searching = true
        search = scope.launch {
            val answered = mutableSetOf<String>()
            fun best() = pickBest(streams, prefs.lastAddon, prefs.lastRes)
            var grace: Job? = null
            vm.repo.streamBatches(preview.type, video.id).collect { batch ->
                answered += batch.addon
                if (batch.streams.isNotEmpty()) streams = streams + batch.streams
                // Optional: skip the picker when one stream is clearly good. Give other addons a moment to beat it,
                // and the user's usual addon a little longer.
                if (prefs.autoPick && grace == null && best() != null) grace = launch {
                    delay(2_000)
                    val usual = prefs.lastAddon
                    if (usual != null) withTimeoutOrNull(3_000) { while (usual !in answered) delay(100) }
                    best()?.let { play(video, it, auto = true) }
                }
            }
            searching = false
            if (prefs.autoPick) best()?.let { play(video, it, auto = true) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Backdrop cached as one layer; the page scrolls over it.
        Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            RemoteImage(m?.background ?: preview.background ?: preview.poster, Modifier.fillMaxSize(), 1920, 1080)
            Box(
                Modifier.fillMaxSize().drawWithCache {
                    val v = Brush.verticalGradient(0.35f to Color.Transparent, 0.8f to Ink.copy(.92f), 1f to Ink)
                    val h = Brush.horizontalGradient(listOf(Ink.copy(.7f), Color.Transparent), endX = size.width * .55f)
                    onDrawBehind { drawRect(h); drawRect(v) }
                }
            )
        }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item(key = "hero") {
                Box(Modifier.fillMaxWidth().height(maxHeight - 40.dp)) {
                    Column(Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 24.dp).width(560.dp)) {
                        TitleBlock(m, preview)
                        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val label = when {
                                saved != null && saved.timeOffset > 0 -> "Resume"
                                isSeries -> "Play first episode"
                                else -> "Play"
                            }
                            Button(
                                onClick = {
                                    when {
                                        !isSeries -> resolve(movieVideo)
                                        saved?.videoId != null && saved.timeOffset > 0 -> resolve(Video(id = saved.videoId, title = preview.name))
                                        firstEpisode != null -> resolve(firstEpisode)
                                    }
                                },
                                modifier = Modifier.focusRequester(playFocus),
                                enabled = !isSeries || firstEpisode != null || saved?.videoId != null,
                            ) {
                                Icon(Icons.Filled.PlayArrow, null, Modifier.size(22.dp))
                                Text(label, Modifier.padding(start = 6.dp), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                    val starring = m?.cast?.take(4)?.joinToString(", ")
                    val director = m?.director?.take(2)?.joinToString(", ")
                    if (starring != null || director != null) {
                        Column(Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = 30.dp).width(260.dp)) {
                            starring?.let { Credit("Starring", it) }
                            director?.let { Credit("Director", it) }
                        }
                    }
                }
            }

            if (isSeries && m != null && seasons.isNotEmpty()) {
                item(key = "episodes") {
                    Column {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 56.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(seasons) { s -> SeasonTab(s, s == season) { season = s } }
                        }
                        val eps = remember(m, season) { m.videos.filter { it.season == season }.sortedBy { it.episode } }
                        LazyRow(
                            contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            items(eps, key = { it.id }) { v -> EpisodeCard(v, preview.background ?: preview.poster, v.id in accountWatched || prefs.isWatched(v.id)) { resolve(v) } }
                        }
                    }
                }
            }
        }

        // Keep the last episode around so the picker can fade out instead of vanishing.
        var lastPicked by remember { mutableStateOf<Video?>(null) }
        if (picking != null) lastPicked = picking
        AnimatedVisibility(visible = picking != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(180))) {
            val v = lastPicked
            if (v != null) key(v.id) { StreamPicker(streams, searching, prefs.lastAddon, prefs.lastRes) { s -> play(v, s) } }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TitleBlock(m: Meta?, preview: MetaPreview) {
    val logo = m?.logo ?: preview.logo
    if (logo != null) {
        RemoteImage(logo, Modifier.height(92.dp).width(340.dp), 1020, 276, ContentScale.Fit, alignment = Alignment.CenterStart)
    } else {
        Text(m?.name ?: preview.name, fontSize = 40.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Text(
        listOfNotNull(
            preview.type.replaceFirstChar { it.uppercase() }.takeIf { it.isNotBlank() },
            m?.genres?.take(2)?.joinToString(", "),
            m?.releaseInfo ?: preview.releaseInfo,
            m?.runtime,
            (m?.imdbRating ?: preview.imdbRating)?.let { "★ $it" },
        ).joinToString("  ·  "),
        color = TextSecondary, fontSize = 16.sp, modifier = Modifier.padding(top = 12.dp),
    )
    Text(
        m?.description ?: preview.description.orEmpty(),
        fontSize = 16.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, color = TextSecondary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Credit(label: String, value: String) {
    Row(Modifier.padding(bottom = 4.dp)) {
        Text(label, fontSize = 14.sp, color = TextMuted, modifier = Modifier.padding(end = 8.dp))
        Text(value, fontSize = 14.sp, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SeasonTab(season: Int, selected: Boolean, onClick: () -> Unit) {
    FocusLift(Modifier, 1.06f, RoundedCornerShape(10.dp), {}, onClick) {
        Text(
            "Season $season", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            fontSize = 20.sp, fontWeight = FontWeight.Medium, color = if (selected) TextPrimary else TextMuted,
        )
    }
}

/** Wide episode card: thumbnail, small-caps "EPISODE n", title, two-line overview and air date. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeCard(v: Video, fallbackImage: String?, watched: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(300.dp)) {
        FocusLift(Modifier.fillMaxWidth().aspectRatio(16f / 9f), 1.05f, RoundedCornerShape(16.dp), {}, onClick) {
            RemoteImage(v.thumbnail ?: fallbackImage, Modifier.fillMaxSize(), 640, 360, cornerPx = 34f)
        }
        Text(
            "Episode ${v.episode ?: ""}" + if (watched) "  ·  Watched" else "", Modifier.padding(top = 12.dp, start = 4.dp),
            fontSize = 14.sp, color = TextMuted,
        )
        Text(v.label, Modifier.padding(start = 4.dp), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        v.overview?.takeIf { it.isNotBlank() }?.let {
            Text(it, Modifier.padding(start = 4.dp, top = 2.dp), fontSize = 14.sp, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        v.released?.take(10)?.takeIf { it.length == 10 }?.let {
            Text(it, Modifier.padding(start = 4.dp, top = 4.dp), fontSize = 14.sp, color = TextMuted)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StreamPicker(streams: List<Pair<String, Stream>>, searching: Boolean, preferAddon: String?, preferRes: String?, onPick: (Pair<String, Stream>) -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(.88f)), contentAlignment = Alignment.Center) {
        Column(Modifier.width(760.dp).fillMaxHeight(.8f)) {
            val listState = rememberLazyListState()
            val more by remember { derivedStateOf { listState.canScrollBackward } }
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Choose a stream", fontSize = 24.sp, fontWeight = FontWeight.Medium)
                if (streams.isNotEmpty()) Text(
                    listOfNotNull("More above ↑".takeIf { more }, "Searching more addons…".takeIf { searching }).joinToString("  ·  "),
                    fontSize = 14.sp, color = TextSecondary,
                )
            }
            when {
                streams.isEmpty() && searching -> Text("Finding streams…", color = TextSecondary)
                streams.isEmpty() -> Text("No streams found. Add a torrent addon (e.g. Torrentio) in your Stremio account.", color = TextSecondary)
                else -> {
                  val sorted = remember(streams) { sortStreams(streams, preferAddon, preferRes) }
                  // Results only ever get appended, so arrival order is a stable, unique key (addons can repeat a stream).
                  // It keeps the selection on the same stream when better ones are sorted in above it.
                  val ids = remember(streams) {
                      java.util.IdentityHashMap<Pair<String, Stream>, Int>().apply { streams.forEachIndexed { i, s -> put(s, i) } }
                  }
                  val firstId = remember { ids[sorted.first()] }
                  var focusedId by remember { mutableStateOf(firstId) }
                  val first = remember { FocusRequester() }
                  LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
                  LaunchedEffect(sorted) {
                      val at = sorted.indexOfFirst { ids[it] == focusedId }
                      val shown = listState.layoutInfo.let { l ->
                          l.visibleItemsInfo.any { it.key == focusedId && it.offset >= 0 && it.offset + it.size <= l.viewportEndOffset }
                      }
                      if (at >= 0 && !shown) listState.scrollToItem(at)
                  }
                  LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sorted, key = { ids.getValue(it) }) { s ->
                        val id = ids.getValue(s)
                        Surface(
                            onClick = { onPick(s) },
                            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                            colors = ClickableSurfaceDefaults.colors(
                                containerColor = Color.White.copy(.08f), contentColor = Color.White,
                                focusedContainerColor = Color.White, focusedContentColor = Color.Black,
                            ),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                            modifier = (if (id == firstId) Modifier.focusRequester(first) else Modifier)
                                .onFocusChanged { if (it.isFocused) focusedId = id }.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                val inf = s.second.info()
                                Text(
                                    listOfNotNull(inf.res + if (inf.hdr) " HDR" else "", inf.size, inf.seeders?.let { "$it seeders" },
                                        if (s.second.url == null) "torrent" else "direct", s.first).joinToString("  ·  "),
                                    fontSize = 16.sp, fontWeight = FontWeight.Medium,
                                )
                                Text(s.second.title ?: s.second.description ?: s.second.name.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = androidx.tv.material3.LocalContentColor.current.copy(.7f))
                            }
                        }
                    }
                  }
                }
            }
        }
    }
}
