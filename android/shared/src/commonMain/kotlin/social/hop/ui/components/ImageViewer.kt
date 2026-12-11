package social.hop.ui.components

import social.hop.platform.DeviceWords
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import social.hop.data.model.Post
import social.hop.media.GallerySaver
import social.hop.media.ZoomMath
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.util.Format
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.data.model.PostImage
import social.hop.media.ViewerRequest
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme
import kotlin.math.abs

/**
 * Full-screen images: swipe between them, pinch or double-tap to zoom, drag
 * down (or up) to put them away, tap once to hide the controls. When the
 * images belong to a post, a bar shows who posted them, the caption, and like
 * and comment buttons. A photo can be saved to the gallery (Android 10+).
 */
@Composable
fun ImageViewer(request: ViewerRequest, onDismiss: () -> Unit) {
    val pager = rememberPagerState(initialPage = request.index.coerceIn(0, (request.images.size - 1).coerceAtLeast(0))) { request.images.size }
    val dismiss = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val threshold = with(density) { 120.dp.toPx() }
    val reduced = HopTheme.reducedMotion
    val container = LocalAppContainer.current
    val context = LocalPlatformContext.current
    val nav = LocalNavigator.current
    BackHandler(onBack = onDismiss)
    if (request.post?.isPhoto == true) social.hop.ui.common.ScreenshotProtected()
    val fade = (1f - abs(dismiss.value) / (threshold * 3f)).coerceIn(0f, 1f)
    var chrome by remember { mutableStateOf(true) }
    val chromeAlpha by animateFloatAsState(if (chrome) 1f else 0f, tween(if (reduced) 0 else 180), label = "viewer-chrome")
    Box(
        Modifier
            .fillMaxSize()
            .background(HopTheme.colors.stage.copy(alpha = 0.96f * fade))
            .testTag("image-viewer"),
    ) {
        HorizontalPager(
            pager, Modifier.fillMaxSize(),
            beyondViewportPageCount = 1, // the next photo is ready before the swipe lands
            key = { request.images[it].hash },
        ) { page ->
            ZoomableImage(
                request.images[page],
                active = pager.currentPage == page,
                onTap = { chrome = !chrome },
                onDrag = { dy -> scope.launch { dismiss.snapTo(dismiss.value + dy) } },
                onDragEnd = {
                    scope.launch {
                        if (abs(dismiss.value) > threshold) {
                            onDismiss()
                        } else {
                            dismiss.animateTo(0f, if (reduced) androidx.compose.animation.core.snap() else spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                },
                translationY = dismiss.value,
            )
        }
        if (chromeAlpha > 0.01f) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .graphicsLayer { alpha = fade * chromeAlpha },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HopIconButton(HopIcons.Close, "Close", onDismiss, tint = HopTheme.colors.onStage, modifier = Modifier.testTag("viewer-close"))
                Spacer(Modifier.weight(1f))
                if (request.images.size > 1) {
                    Text(
                        "${pager.currentPage + 1} of ${request.images.size}",
                        style = HopTheme.type.label.copy(fontFeatureSettings = "tnum"),
                        color = HopTheme.colors.onStage.copy(alpha = 0.8f),
                        modifier = Modifier.padding(horizontal = 12.dp).testTag("viewer-count"),
                    )
                }
                if (GallerySaver.supported && request.canSave) {
                    HopIconButton(
                        HopIcons.Download, "Save to gallery",
                        {
                            val image = request.images[pager.currentPage]
                            scope.launch {
                                val bytes = container.images.bytes(image.hash)
                                val ok = bytes != null && GallerySaver.save(context, bytes, "hop-${image.hash.take(12)}")
                                container.toast(if (ok) "Saved to Pictures/Hop" else "Couldn't save. The photo may not be on ${DeviceWords.thisDevice} yet.")
                            }
                        },
                        tint = HopTheme.colors.onStage, modifier = Modifier.testTag("viewer-save"),
                    )
                }
            }
            request.post?.takeIf { !it.deleted }?.let { post ->
                PostBar(
                    post,
                    onComments = { onDismiss(); nav.thread(post.id) },
                    onAuthor = { onDismiss(); nav.profile(post.author.feed) },
                    modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = fade * chromeAlpha },
                )
            }
        }
    }
}

/** Who posted the photo, the caption, and like and comment buttons. */
@Composable
private fun PostBar(post: Post, onComments: () -> Unit, onAuthor: () -> Unit, modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    var liked by remember(post.id) { mutableStateOf(post.likedByMe) }
    var likes by remember(post.id) { mutableStateOf(post.likeCount) }
    var expanded by remember(post.id) { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxWidth()
            .background(HopTheme.colors.stage.copy(alpha = 0.55f))
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("viewer-post-bar"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Who posted it: avatar, name and @handle are one target (34dp tall, 7dp more above and below).
            Row(
                Modifier
                    .weight(1f)
                    .opensProfile(post.author, outsetTop = 7.dp, outsetBottom = 7.dp, onOpen = onAuthor)
                    .testTag("viewer-author"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(post.author, 32.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(post.author.name, style = HopTheme.type.label, color = HopTheme.colors.onStage, maxLines = 1)
                    Text("@${post.author.handle}", style = HopTheme.meta(HopTheme.type.caption), color = HopTheme.colors.onStage.copy(alpha = 0.7f), maxLines = 1)
                }
            }
            ViewerAction(
                if (liked) HopIcons.HeartFilled else HopIcons.Heart,
                if (liked) "Unlike" else "Like", likes,
                modifier = Modifier.testTag("viewer-like"),
            ) {
                val now = !liked
                liked = now
                likes = (likes + if (now) 1 else -1).coerceAtLeast(0)
                scope.launch {
                    runCatching { if (now) container.backend.like(post.id) else container.backend.unlike(post.id) }.onFailure { e ->
                        liked = !now
                        likes = (likes + if (now) -1 else 1).coerceAtLeast(0)
                        container.toast(e.friendly())
                    }
                }
            }
            ViewerAction(HopIcons.Reply, "Comments", post.replyCount, modifier = Modifier.testTag("viewer-comments"), onClick = onComments)
        }
        post.text?.takeIf { it.isNotBlank() }?.let { caption ->
            Text(
                caption,
                style = HopTheme.type.body,
                color = HopTheme.colors.onStage.copy(alpha = 0.92f),
                maxLines = if (expanded) 12 else 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 10.dp)
                    .clickable(remember { MutableInteractionSource() }, null) { expanded = !expanded }
                    .testTag("viewer-caption"),
            )
        }
    }
}

@Composable
private fun ViewerAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, count: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .clickable(onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = HopTheme.colors.onStage)
        if (count > 0) {
            Text(
                Format.count(count),
                style = HopTheme.type.label.copy(fontFeatureSettings = "tnum"),
                color = HopTheme.colors.onStage,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun ZoomableImage(image: PostImage, active: Boolean, onTap: () -> Unit, onDrag: (Float) -> Unit, onDragEnd: () -> Unit, translationY: Float) {
    val store = LocalAppContainer.current.images
    var bitmap by remember(image.hash) { mutableStateOf<ImageBitmap?>(store.cachedFull(image.hash) ?: store.preview(image)) }
    var isFull by remember(image.hash) { mutableStateOf(store.cachedFull(image.hash) != null) }
    // Shows the preview until the full image can be read, then upgrades: retried with back-off, and at once when
    // a fetched image arrives.
    LaunchedEffect(image.hash) { store.awaitFull(image.hash, 2048)?.let { bitmap = it; isFull = true } }
    LaunchedEffect(image.hash) {
        store.ready.collect { h -> if (h == image.hash) store.full(image.hash, 2048)?.let { bitmap = it; isFull = true } }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    val zoomAnim = remember { Animatable(1f) }
    // A photo you swiped away from is back at normal size when you return to it.
    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(image.hash) {
                detectTapGestures(onTap = { onTap() }, onDoubleTap = { tap ->
                    scope.launch {
                        val target = if (scale > 1.1f) 1f else 2.5f
                        val start = scale
                        val startOffset = offset
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val endOffset = if (target == 1f) Offset.Zero else (center - tap) * (target - 1f)
                        zoomAnim.snapTo(0f)
                        zoomAnim.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) {
                            scale = start + (target - start) * value
                            offset = startOffset + (endOffset - startOffset) * value
                        }
                    }
                })
            }
            .pointerInput(image.hash) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var dismissing = false
                    var decided = false
                    do {
                        val event = awaitPointerEvent()
                        val pointers = event.changes.count { it.pressed }
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        // The event that lifts the last finger has no finger down: it must not move or
                        // zoom anything (its centroid is NaN, which used to blank the image).
                        if (pointers > 0 && (pointers >= 2 || scale > 1.01f)) {
                            // Zooming and panning a zoomed image: ours.
                            val (newScale, newOffset) = ZoomMath.next(
                                scale, offset, zoom, pan, event.calculateCentroid(), size.width.toFloat(), size.height.toFloat(),
                            )
                            scale = newScale
                            offset = newOffset
                            event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                        } else if (pointers > 0 && !decided) {
                            val d = event.changes.firstOrNull()?.positionChange() ?: Offset.Zero
                            if (abs(d.y) > 6f || abs(d.x) > 6f) {
                                decided = true
                                dismissing = abs(d.y) > abs(d.x) * 1.3f
                            }
                        }
                        if (dismissing) {
                            event.changes.forEach { onDrag(it.positionChange().y); it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    if (dismissing) onDragEnd()
                    if (scale < 1.02f) {
                        scale = 1f
                        offset = Offset.Zero
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let {
            Image(
                it,
                null,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        this.translationY = offset.y + translationY
                        // Until the full image is here, the tiny preview is shown soft, never blocky.
                        if (!isFull && social.hop.platform.canBlur) {
                            renderEffect = androidx.compose.ui.graphics.BlurEffect(60f, 60f, androidx.compose.ui.graphics.TileMode.Clamp)
                            clip = true
                        } else {
                            renderEffect = null
                        }
                    }
                    .testTag(if (isFull) "viewer-full" else "viewer-image"),
            )
        }
    }
}
