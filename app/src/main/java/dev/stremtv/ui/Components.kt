package dev.stremtv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size
import coil.transform.RoundedCornersTransformation
import dev.stremtv.data.MetaPreview

/**
 * Image request capped to the on-screen size so we never decode 4K backdrops for a small card.
 * [cornerPx] rounds the corners inside the bitmap, which is far cheaper on weak TV GPUs than clipping
 * every card with a rounded shape on each frame.
 */
@Composable
fun RemoteImage(
    url: String?, modifier: Modifier, w: Int, h: Int,
    scale: ContentScale = ContentScale.Crop, cornerPx: Float = 0f, alignment: Alignment = Alignment.Center,
) {
    val ctx = LocalContext.current
    val req = remember(url, w, h, cornerPx) {
        ImageRequest.Builder(ctx).data(url).size(Size(w, h)).allowHardware(true)
            .apply { if (cornerPx > 0f) transformations(RoundedCornersTransformation(cornerPx)) }
            .build()
    }
    AsyncImage(model = req, contentDescription = null, modifier = modifier, contentScale = scale, alignment = alignment)
}

/**
 * Lightweight focusable: scales up and draws a ring when focused. No Surface, no per-frame clipping,
 * no shadow — just a graphicsLayer scale, which stays on the GPU.
 */
@Composable
internal fun FocusLift(
    modifier: Modifier,
    focusedScale: Float,
    ringShape: RoundedCornerShape,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) focusedScale else 1f, tween(110), label = "lift")
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChanged { focused = it.isFocused; onFocusChanged(it.isFocused) }
            .then(if (focused) Modifier.border(2.dp, Color.White, ringShape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        content = content,
    )
}

private val PosterRing = RoundedCornerShape(14.dp)
private val LandscapeRing = RoundedCornerShape(16.dp)

/** Portrait poster: scales up on focus; reports focus so the hero can follow. */
@Composable
fun PosterCard(
    item: MetaPreview,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    onFocus: (MetaPreview) -> Unit = {},
    onClick: () -> Unit,
) {
    FocusLift(
        modifier.width(160.dp).aspectRatio(2f / 3f),
        1.08f, PosterRing, { if (it) onFocus(item) }, onClick,
    ) {
        RemoteImage(item.poster, Modifier.fillMaxWidth().fillMaxHeight(), 320, 480, cornerPx = 30f)
        if (item.poster == null) Text(item.name, Modifier.align(Alignment.Center))
        progress?.let { ProgressBar(it, Modifier.align(Alignment.BottomStart)) }
    }
}

/** Apple-TV-style 16:9 card: art on top, title + muted subtitle underneath. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LandscapeCard(
    item: MetaPreview,
    subtitle: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    onFocus: (MetaPreview) -> Unit = {},
    onClick: () -> Unit,
) {
    Column(modifier.width(300.dp)) {
        FocusLift(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            1.06f, LandscapeRing, { if (it) onFocus(item) }, onClick,
        ) {
            RemoteImage(item.background ?: item.poster, Modifier.fillMaxWidth().fillMaxHeight(), 640, 360, cornerPx = 34f)
            progress?.let { ProgressBar(it, Modifier.align(Alignment.BottomStart)) }
        }
        Text(
            item.name, Modifier.padding(top = 12.dp, start = 4.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, fontWeight = FontWeight.Medium,
        )
        Text(
            subtitle, Modifier.padding(start = 4.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = TextMuted,
        )
    }
}

@Composable
private fun ProgressBar(progress: Float, modifier: Modifier) {
    Box(modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp).fillMaxWidth().height(4.dp).background(Color.White.copy(.24f), RoundedCornerShape(2.dp))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(Color.White, RoundedCornerShape(2.dp)))
    }
}
