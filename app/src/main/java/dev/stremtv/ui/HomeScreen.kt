package dev.stremtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import dev.stremtv.data.CatalogRow
import dev.stremtv.data.MetaPreview

/** Requester the shell uses to hand focus to the page; each page attaches it to its first focusable item. */
val LocalContentFocus = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.ui.focus.FocusRequester?> { null }

val SafeInsetStart = 44.dp

/** The sidebar is hidden (just the profile picture), so content starts right after the avatar column. */
val RailInset = 76.dp

/** Soft charcoal-to-black diagonal gradient (Apple TV style) used by every browse screen. */
internal fun pageBrush(end: Offset = Offset.Infinite) = Brush.linearGradient(
    0f to Color(0xFF3A3A3F),
    0.45f to Color(0xFF222225),
    1f to Color(0xFF0A0A0C),
    start = Offset.Zero,
    end = end,
)

internal val GrayBackground = pageBrush()

/**
 * Home / Movies / Series / addon views. [type] filters rows by content type, [addon] by source addon.
 */
@Composable
fun HomeScreen(vm: AppViewModel, onOpen: (MetaPreview) -> Unit, type: String? = null, addon: String? = null) {
    val rows by vm.rows.collectAsState()
    val library by vm.library.collectAsState()

    val continueRow = remember(library) { vm.repo.continueWatching() }
    val progress = remember(continueRow) {
        continueRow.associate { it.id to if (it.duration > 0) it.timeOffset.toFloat() / it.duration else 0f }
    }
    val all = remember(continueRow, rows, type, addon) {
        val filtered = rows.filter { r ->
            (type == null || r.items.firstOrNull()?.type == type) && (addon == null || r.source == addon)
        }
        buildList {
            if (type == null && addon == null && continueRow.isNotEmpty()) add(
                CatalogRow("Continue watching", continueRow.map { MetaPreview(it.id, it.type, it.name, it.poster) })
            )
            addAll(filtered)
        }
    }
    // Continue-watching entries come from the library and carry no description/year/rating. Fill them in from a
    // catalog row that already has the title, else from the addon's meta, so Home shows the same info as Movies.
    val extra = remember { mutableStateOf<Map<String, MetaPreview>>(emptyMap()) }
    val requested = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()
    val fetchInfo: (MetaPreview) -> Unit = { m ->
        if (m.description == null && requested.add(m.id)) {
            val known = rows.firstNotNullOfOrNull { r -> r.items.firstOrNull { it.id == m.id && it.description != null } }
            if (known != null) {
                extra.value = extra.value + (m.id to m.withInfoFrom(known))
            } else scope.launch {
                runCatching { vm.repo.meta(m.type, m.id) }.getOrNull()?.let { meta ->
                    extra.value = extra.value + (m.id to m.withInfoFrom(
                        MetaPreview(
                            meta.id, meta.type, meta.name, meta.poster, meta.background, meta.logo,
                            meta.description, meta.releaseInfo, meta.imdbRating, meta.genres,
                        )
                    ))
                }
            }
        }
    }
    LaunchedEffect(all) { all.firstOrNull()?.items?.take(8)?.forEach(fetchInfo) }
    CatalogScreen(all, progress, onOpen, extra, fetchInfo)
}

private fun MetaPreview.withInfoFrom(o: MetaPreview) = copy(
    description = o.description ?: description, releaseInfo = o.releaseInfo ?: releaseInfo,
    imdbRating = o.imdbRating ?: imdbRating, genres = o.genres ?: genres,
    background = background ?: o.background, logo = logo ?: o.logo,
)

/**
 * The page scrolls row by row by itself (see CatalogScreen), so the list's own "bring the focused item into view"
 * is turned off: it moved the shelves by an unpredictable amount and slid titles under the info area.
 */
@OptIn(ExperimentalFoundationApi::class)
private val NoAutoScroll = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/** Minimal scroll for the horizontal poster rows: only as far as needed to show the focused poster. */
@OptIn(ExperimentalFoundationApi::class)
private val RowScroll = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val trailing = offset + size
        return when {
            offset >= 0f && trailing <= containerSize -> 0f
            offset < 0f && trailing > containerSize -> 0f
            kotlin.math.abs(offset) < kotlin.math.abs(trailing - containerSize) -> offset
            else -> trailing - containerSize
        }
    }
}

/** Gray page: shelves of 16:9 landscape cards, each with its title and category underneath (Apple TV style). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CatalogScreen(
    rows: List<CatalogRow>, progress: Map<String, Float>, onOpen: (MetaPreview) -> Unit,
    extra: State<Map<String, MetaPreview>> = remember { mutableStateOf(emptyMap()) },
    onFocusItem: (MetaPreview) -> Unit = {},
) {
    val onFocusItemLatest by rememberUpdatedState(onFocusItem)
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var focusedRow by remember { mutableIntStateOf(0) }

    // The shell draws GrayBackground behind every page, so the sidebar blur sees the same base everywhere.
    // The page scrolls row by row: focusing a row scrolls it to the top resting spot.
    CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(top = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(rows, key = { _, r -> r.title + r.source }) { i, row ->
                val onRowFocus = { m: MetaPreview ->
                    onFocusItemLatest(m)
                    if (focusedRow != i) {
                        focusedRow = i
                        scope.launch { listState.animateScrollToItem(i) }
                    }
                }
                Shelf(row, progress, extra, onFocusItemLatest, onRowFocus, onOpen, firstFocus = if (i == 0) LocalContentFocus.current else null)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun Shelf(
    row: CatalogRow, progress: Map<String, Float>, extra: State<Map<String, MetaPreview>>, onVisible: (MetaPreview) -> Unit, onFocus: (MetaPreview) -> Unit, onOpen: (MetaPreview) -> Unit,
    firstFocus: androidx.compose.ui.focus.FocusRequester? = null,
) {
    Column {
        Text(
            row.title, Modifier.padding(start = RailInset + 8.dp, bottom = 4.dp),
            fontSize = 17.sp, fontWeight = FontWeight.Medium,
        )
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll) {
            LazyRow(
                contentPadding = PaddingValues(start = RailInset + 8.dp, end = 56.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(row.items, key = { _, m -> m.type + m.id }) { i, m ->
                    // Catalogs often ship portrait posters only; pull the addon's landscape backdrop as cards appear.
                    LaunchedEffect(m.id) { onVisible(m) }
                    val info = extra.value[m.id] ?: m
                    // IMDb ids always have a 16:9 backdrop on Cinemeta's image host, even when the addon sends none.
                    val full = if (info.background == null && info.id.startsWith("tt"))
                        info.copy(background = "https://images.metahub.space/background/medium/${info.id}/img") else info
                    LandscapeCard(
                        full,
                        subtitle = categoryOf(full, row.title),
                        modifier = if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
                        progress = progress[m.id], onFocus = onFocus, onClick = { onOpen(m) },
                    )
                }
            }
        }
    }
}

/** Category line under a card: its first genre, else the row it sits in ("Continue watching" -> content type). */
private fun categoryOf(m: MetaPreview, rowTitle: String): String =
    m.genres?.firstOrNull()
        ?: m.type.replaceFirstChar { it.uppercase() }.takeIf { it.isNotBlank() }
        ?: rowTitle
