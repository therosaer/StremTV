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
import androidx.compose.ui.graphics.lerp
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

/** Collapsed rail is ~76dp wide; content starts after the rail plus the safe inset. */
val RailInset = 148.dp

/** Flat dark-gray page background used by every browse screen. */
private val PageTop = Color(0xFF1C1C1F)
private val PageBottom = Color(0xFF111113)
internal val GrayBackground = Brush.verticalGradient(listOf(PageTop, PageBottom))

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

/** Room for the title, the meta line and a two-line description. */
private val InfoHeaderHeight = 156.dp

/** Soft fade below the info text; shelves rest just below it. */
private val InfoFadeHeight = 24.dp

/** Gray page: info for the focused title on top, shelves of portrait posters below. */
@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CatalogScreen(
    rows: List<CatalogRow>, progress: Map<String, Float>, onOpen: (MetaPreview) -> Unit,
    extra: State<Map<String, MetaPreview>> = remember { mutableStateOf(emptyMap()) },
    onFocusItem: (MetaPreview) -> Unit = {},
) {
    // Read only inside Info so focus changes don't recompose the whole shelf list.
    val focused = remember { mutableStateOf<MetaPreview?>(null) }
    val onFocusItemLatest by rememberUpdatedState(onFocusItem)
    val onFocus = remember { { m: MetaPreview -> focused.value = m; onFocusItemLatest(m) } }
    val fallback = rows.firstOrNull()?.items?.firstOrNull()

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var focusedRow by remember { mutableIntStateOf(0) }
    val screenHeightPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }

    // The shell draws GrayBackground behind every page, so the sidebar blur sees the same base everywhere.
    Box(Modifier.fillMaxSize()) {
        // The shelves fill the screen and scroll *under* the info area, instead of being clipped by it (which cut
        // the previous row off in a hard strip). Focusing a row scrolls it to the same resting spot below the info.
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(top = InfoHeaderHeight + InfoFadeHeight, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(rows, key = { _, r -> r.title + r.source }) { i, row ->
                    val onRowFocus = { m: MetaPreview ->
                        onFocus(m)
                        if (focusedRow != i) {
                            focusedRow = i
                            scope.launch { listState.animateScrollToItem(i) }
                        }
                    }
                    Shelf(row, progress, onRowFocus, onOpen, firstFocus = if (i == 0) LocalContentFocus.current else null)
                }
            }
        }
        // Info area: solid page colour behind the text, fading out below it so shelves dissolve rather than get cut.
        Box(
            Modifier.fillMaxWidth().height(InfoHeaderHeight + InfoFadeHeight).drawBehind {
                val solid = InfoHeaderHeight.toPx()
                fun bgAt(y: Float) = lerp(PageTop, PageBottom, (y / screenHeightPx).coerceIn(0f, 1f))
                drawRect(
                    Brush.verticalGradient(
                        0f to bgAt(0f),
                        (solid / size.height) to bgAt(solid),
                        1f to bgAt(size.height).copy(alpha = 0f),
                    )
                )
            },
        ) {
            Box(Modifier.fillMaxWidth().height(InfoHeaderHeight)) {
                Column(Modifier.align(Alignment.BottomStart).padding(start = RailInset + 8.dp, bottom = 8.dp)) {
                    Info(focused, fallback, extra)
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun Shelf(
    row: CatalogRow, progress: Map<String, Float>, onFocus: (MetaPreview) -> Unit, onOpen: (MetaPreview) -> Unit,
    firstFocus: androidx.compose.ui.focus.FocusRequester? = null,
) {
    Column {
        Text(
            row.title, Modifier.padding(start = RailInset + 8.dp, bottom = 4.dp),
            fontSize = 20.sp, fontWeight = FontWeight.Medium,
        )
        CompositionLocalProvider(LocalBringIntoViewSpec provides RowScroll) {
            LazyRow(
                contentPadding = PaddingValues(start = RailInset + 8.dp, end = 56.dp, top = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(row.items, key = { _, m -> m.type + m.id }) { i, m ->
                    PosterCard(
                        m,
                        modifier = if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
                        progress = progress[m.id], onFocus = onFocus, onClick = { onOpen(m) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Info(focused: MutableState<MetaPreview?>, fallback: MetaPreview?, extra: State<Map<String, MetaPreview>>) {
    val base = focused.value ?: fallback ?: return
    val m = extra.value[base.id] ?: base
    Column(Modifier.width(620.dp)) {
        // Every line reserves its space (fixed line count, never absent) so the block keeps one height and
        // the bottom-aligned text doesn't hop up and down as focus moves between titles.
        Text(m.name, fontSize = 36.sp, fontWeight = FontWeight.Medium, maxLines = 1, minLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(m.type.replaceFirstChar { it.uppercase() }.takeIf { it.isNotBlank() }, m.releaseInfo, m.imdbRating?.let { "★ $it" })
                .joinToString("  ·  ").ifEmpty { " " },
            fontSize = 16.sp, color = TextSecondary, maxLines = 1, minLines = 1, modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            m.description ?: " ", fontSize = 16.sp, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis,
            color = TextSecondary, modifier = Modifier.padding(top = 8.dp),
        )
    }
}
