@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package social.hop.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.filter
import social.hop.data.model.PostImage
import social.hop.media.ViewerRequest
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.theme.HopTheme

val ImageShape = RoundedCornerShape(14.dp)
private val Gap = 2.dp

/**
 * One to four images in Hop's layouts: one keeps its shape (within limits), two
 * sit side by side, three put one tall image beside two, four make a grid.
 */
@Composable
fun PostImages(
    images: List<PostImage>,
    modifier: Modifier = Modifier,
    postId: String = "",
    post: social.hop.data.model.Post? = null,
    /** Double tap on a picture (to like the post); null leaves single taps instant. */
    onDoubleTap: (() -> Unit)? = null,
) {
    if (images.isEmpty()) return
    val container = LocalAppContainer.current
    val open: (Int) -> Unit = { i -> container.images.viewer.value = ViewerRequest(images, i, post) }
    val protect = post?.isPhoto == true
    val c = HopTheme.colors
    // A plain Box, not BoxWithConstraints: rows with thread connectors measure
    // their content with IntrinsicSize.Min, and SubcomposeLayout (BoxWithConstraints)
    // throws on intrinsic measurement, which crashed the feed on any reply to a
    // post with images.
    Box(
        modifier
            .fillMaxWidth()
            .clip(ImageShape)
            .border(1.dp, c.hairline, ImageShape)
            .testTag("images-$postId"),
    ) {
        when (images.size) {
            1 -> {
                val img = images[0]
                val aspect = (img.width.toFloat() / img.height.coerceAtLeast(1)).coerceIn(0.8f, 1.9f)
                ImageTile(img, Modifier.fillMaxWidth().heightFromWidth { w -> minOf(w / aspect, 420.dp) }, 0, protect, onDoubleTap = onDoubleTap, onOpen = open)
            }
            2 -> Row(Modifier.fillMaxWidth().heightFromWidth { it * 0.6f }, horizontalArrangement = Arrangement.spacedBy(Gap)) {
                ImageTile(images[0], Modifier.weight(1f).fillMaxHeight(), 0, protect, onDoubleTap = onDoubleTap, onOpen = open)
                ImageTile(images[1], Modifier.weight(1f).fillMaxHeight(), 1, protect, onDoubleTap = onDoubleTap, onOpen = open)
            }
            3 -> Row(Modifier.fillMaxWidth().heightFromWidth { it * 0.62f }, horizontalArrangement = Arrangement.spacedBy(Gap)) {
                ImageTile(images[0], Modifier.weight(1f).fillMaxHeight(), 0, protect, onDoubleTap = onDoubleTap, onOpen = open)
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Gap)) {
                    ImageTile(images[1], Modifier.weight(1f).fillMaxWidth(), 1, protect, onDoubleTap = onDoubleTap, onOpen = open)
                    ImageTile(images[2], Modifier.weight(1f).fillMaxWidth(), 2, protect, onDoubleTap = onDoubleTap, onOpen = open)
                }
            }
            else -> Column(Modifier.fillMaxWidth().heightFromWidth { it * 0.66f }, verticalArrangement = Arrangement.spacedBy(Gap)) {
                for (r in 0 until 2) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Gap)) {
                        ImageTile(images[r * 2], Modifier.weight(1f).fillMaxHeight(), r * 2, protect, onDoubleTap = onDoubleTap, onOpen = open)
                        ImageTile(images[r * 2 + 1], Modifier.weight(1f).fillMaxHeight(), r * 2 + 1, protect, onDoubleTap = onDoubleTap, onOpen = open)
                    }
                }
            }
        }
    }
}

/**
 * Sizes the element to the incoming max width and a height computed from it.
 * Unlike BoxWithConstraints this answers intrinsic-size queries.
 */
internal fun Modifier.heightFromWidth(height: (androidx.compose.ui.unit.Dp) -> androidx.compose.ui.unit.Dp): Modifier =
    this.layout { measurable, constraints ->
        val w = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val h = height(w.toDp()).roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
        layout(w, h) { placeable.place(0, 0) }
    }

/**
 * One image: the blurred preview draws at once, then the full image cross-fades
 * in when it's on the phone. A hop-2 image that isn't here yet shows a quiet
 * "Tap to load"; tapping fetches it from friends' phones.
 */
@Composable
fun ImageTile(
    image: PostImage,
    modifier: Modifier,
    index: Int,
    protect: Boolean = false,
    onDoubleTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    /** profile (#97): false where the parent shows one "Tap to load" for many tiles (Discover's mosaic). */
    loadPill: Boolean = true,
    onOpen: (Int) -> Unit,
) {
    val container = LocalAppContainer.current
    val store = container.images
    val c = HopTheme.colors
    // Only photos from the photo flow can block screenshots, not pictures attached to posts.
    if (protect) social.hop.ui.common.ScreenshotProtected()
    val fetching by store.fetching.collectAsStateWithLifecycle()
    val arrived by store.arrived.collectAsStateWithLifecycle()
    val available = image.available || image.hash in arrived
    val preview = remember(image.hash) { store.preview(image) }
    var full by remember(image.hash) { mutableStateOf(store.cachedFull(image.hash)) }
    val reduced = HopTheme.reducedMotion
    val alpha = remember(image.hash) { Animatable(if (full != null) 1f else 0f) }
    // The blurred preview only comes in if the photo takes a moment: a photo that is ready almost at once
    // appears directly, instead of flashing blur first.
    val previewAlpha = remember(image.hash) { Animatable(0f) }
    val shownAt = remember(image.hash) { System.nanoTime() }
    val density = LocalDensity.current
    LaunchedEffect(image.hash) {
        kotlinx.coroutines.delay(QUICK_MS)
        if (alpha.value < 1f) { if (reduced) previewAlpha.snapTo(1f) else previewAlpha.animateTo(1f, tween(200)) }
    }

    // The core may not be running yet, or a read may fail: keep trying (with back-off, and at once when the
    // image arrives or the node starts) instead of leaving a blurred preview for good.
    LaunchedEffect(image.hash, available) {
        if (full == null && available) {
            full = store.awaitFull(image.hash, 1280)
        }
    }
    LaunchedEffect(image.hash) {
        store.ready.filter { it == image.hash }.collect { store.full(image.hash, 1280)?.let { full = it } }
    }
    LaunchedEffect(full) {
        if (full != null && alpha.value < 1f) {
            val quick = (System.nanoTime() - shownAt) / 1_000_000 < QUICK_MS
            if (reduced || quick) alpha.snapTo(1f) else alpha.animateTo(1f, tween(360, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        }
    }

    val loading = image.hash in fetching
    Box(
        modifier
            // The blurred preview is drawn 8% oversize and the full image scales in from 3% larger: keep both
            // inside the tile, or they spill over the tiles beside it (the grid's 2dp gaps) and, at a page's
            // edge, into the neighbouring page of a pager (a Network image on Friends' right side).
            .clipToBounds()
            .background(c.raised)
            // With a double tap (like), a single tap waits a short moment to be sure it is one.
            .quickTaps(
                onTap = {
                    if (available || full != null) onOpen(index)
                    else store.fetch(image.hash) { e -> container.toast(e.friendly()) }
                },
                onDoubleTap = onDoubleTap,
                onLongPress = onLongPress,
                ripple = HopTheme.colors.onStage,
            )
            .semantics { contentDescription = if (available) "Image ${index + 1}" else "Image ${index + 1}, not downloaded. Tap to load." }
            .testTag("image-${image.hash}"),
        contentAlignment = Alignment.Center,
    ) {
        if (preview != null && alpha.value < 1f && previewAlpha.value > 0f) {
            val blur = with(density) { 18.dp.toPx() }
            Image(
                preview,
                null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { this.alpha = previewAlpha.value }
                    .then(
                        if (Build.VERSION.SDK_INT >= 31) {
                            Modifier.graphicsLayer {
                                renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
                                // Slight overscale hides the blur's soft edge.
                                scaleX = 1.08f
                                scaleY = 1.08f
                            }
                        } else {
                            Modifier
                        },
                    ),
            )
        }
        full?.let { bmp ->
            Image(
                bmp,
                null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    this.alpha = alpha.value
                    // Settles in from a touch larger as it fades: it eases in rather than popping.
                    val s = 1f + 0.03f * (1f - alpha.value)
                    scaleX = s
                    scaleY = s
                }.testTag("image-full-${image.hash}"),
            )
        }
        // A GIF (an animated WebP) plays over its first frame.
        if (full != null && social.hop.ui.common.AnimatedPictures.known(image.hash)) {
            val bytes by androidx.compose.runtime.produceState<ByteArray?>(null, image.hash) { value = store.bytes(image.hash) }
            social.hop.ui.common.rememberAnimatedPainter(image.hash, bytes)?.let {
                Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().testTag("image-gif-${image.hash}"))
            }
        }
        if (!available && full == null) {
            if (loadPill) LoadPill(loading) else if (loading) ThinSpinner(18.dp, HopTheme.colors.onStage)
        }
    }
}

/** A photo ready within this long after its tile appears shows directly, with no blur or fade. */
private const val QUICK_MS = 120L

@Composable
internal fun LoadPill(loading: Boolean, text: String = "Tap to load") {
    Row(
        Modifier
            .background(HopTheme.colors.mediaScrim, CircleShape)
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .testTag(if (loading) "image-loading" else "image-tap-to-load"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            ThinSpinner(14.dp, HopTheme.colors.onStage)
            Spacer(Modifier.width(8.dp))
            Text("Loading", style = HopTheme.type.caption, color = HopTheme.colors.onStage)
        } else {
            Icon(HopIcons.Download, null, Modifier.size(14.dp), tint = HopTheme.colors.onStage)
            Spacer(Modifier.width(6.dp))
            Text(text, style = HopTheme.type.caption, color = HopTheme.colors.onStage)
        }
    }
}

/** A thin, slow spinner: progress without urgency. */
@Composable
fun ThinSpinner(size: Dp, color: Color) {
    val reduced = HopTheme.reducedMotion
    val angle = remember { Animatable(0f) }
    LaunchedEffect(reduced) {
        if (!reduced) {
            while (true) {
                angle.animateTo(angle.value + 360f, tween(1100, easing = androidx.compose.animation.core.LinearEasing))
            }
        }
    }
    Canvas(Modifier.size(size)) {
        val stroke = 1.5.dp.toPx()
        drawCircle(color.copy(alpha = 0.25f), radius = this.size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
        drawArc(color, angle.value, if (reduced) 360f else 90f, false, style = Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
            size = androidx.compose.ui.geometry.Size(this.size.width - stroke, this.size.height - stroke))
    }
}
