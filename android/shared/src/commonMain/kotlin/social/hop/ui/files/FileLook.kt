package social.hop.ui.files

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.data.FileKind
import social.hop.data.FileTransfer
import social.hop.data.FileTypes
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import kotlin.math.PI
import kotlin.math.sin

/*
 * money lane (#94): how files look. A tile coloured by kind (or a real thumbnail), a ring while
 * moving, a thin progress bar with a shimmer, the little Direct/relay mark, and Hop's two
 * friends passing a box (or waving) for the Files screen.
 */

/** The tile colour for a kind of file. */
@Composable
internal fun kindColor(k: FileKind): Color {
    val c = HopTheme.colors
    return when (k) {
        FileKind.Image -> c.kind.follow
        FileKind.Video -> c.kind.like
        FileKind.Audio -> c.kind.mention
        FileKind.Pdf, FileKind.App -> c.danger
        FileKind.Doc -> c.kind.reply
        FileKind.Sheet -> c.kind.repost
        FileKind.Slides -> c.kind.quote
        FileKind.Archive, FileKind.Code, FileKind.Text, FileKind.Other -> c.secondary
    }
}

private fun kindIcon(k: FileKind): ImageVector = when (k) {
    FileKind.Image -> HopIcons.Photo
    FileKind.Video -> HopIcons.Video
    FileKind.Audio -> HopIcons.Note
    FileKind.App -> HopIcons.Warning
    FileKind.Archive -> HopIcons.Storage
    FileKind.Pdf, FileKind.Doc, FileKind.Sheet, FileKind.Slides, FileKind.Text, FileKind.Code -> FileGlyphs.Page
    FileKind.Other -> HopIcons.Paperclip
}

/** Glyphs Hop's icon set doesn't have, drawn in the same 24-unit, 1.75-stroke style. */
internal object FileGlyphs {
    /** A page with a folded corner and two lines of text. */
    val Page: ImageVector by lazy {
        ImageVector.Builder("Page", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                androidx.compose.ui.graphics.vector.PathParser().parsePathString(
                    "M14 3H7.5A2.5 2.5 0 0 0 5 5.5v13A2.5 2.5 0 0 0 7.5 21h9a2.5 2.5 0 0 0 2.5-2.5V8z M14 3v3.5A1.5 1.5 0 0 0 15.5 8H19 M8.5 12.5h7 M8.5 16h5",
                ).toNodes(),
                fill = null,
                stroke = androidx.compose.ui.graphics.SolidColor(Color.Black),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
            )
        }.build()
    }
}

/** "PDF", "APK": the extension on the tile. */
internal fun badge(name: String): String = FileTypes.extension(name).uppercase().take(4).ifEmpty { "FILE" }

/**
 * A file's tile: its kind's colour and icon with the extension, or [thumb] (a real preview). While
 * [progress] is set, a ring in its colour shows how far it has got.
 */
@Composable
internal fun FileTile(name: String, mime: String, size: Dp, thumb: ImageBitmap? = null, progress: Float? = null, label: Boolean = true) {
    val c = HopTheme.colors
    val kind = FileKind.of(name, mime)
    val tint = kindColor(kind)
    val shape = RoundedCornerShape(size * 0.26f)
    Box(
        // Opaque (the surface under the tint), so tiles can overlap.
        Modifier.size(size).clip(shape).background(c.surface).background(tint.copy(alpha = if (c.isDark) 0.22f else 0.13f)).testTag("file-tile"),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (progress != null) {
            // Moving: the ring in the kind's colour, with how far it's got.
            ProgressRing(progress, size * 0.7f, tint)
            if (size >= 44.dp) {
                Text(
                    "${(progress * 100).toInt()}%",
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.Bold, fontSize = (size.value * 0.2f).coerceIn(9f, 12f).sp, fontFeatureSettings = "tnum"),
                    color = tint,
                )
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(kindIcon(kind), null, tint = tint, modifier = Modifier.size(size * 0.36f))
                if (size >= 44.dp && label) {
                    Text(
                        badge(name),
                        style = HopTheme.type.caption.copy(fontWeight = FontWeight.Bold, fontSize = (size.value * 0.19f).coerceIn(9f, 12f).sp, letterSpacing = 0.4.sp),
                        color = tint,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
        }
        if (progress != null && thumb != null) {
            Box(Modifier.fillMaxSize().background(c.scrim.copy(alpha = 0.45f)))
            ProgressRing(progress, size * 0.62f, Color.White)
        }
    }
}

/** A round progress ring that eases between values. */
@Composable
internal fun ProgressRing(progress: Float, size: Dp, color: Color) {
    val reduced = HopTheme.reducedMotion
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(if (reduced) 0 else 450, easing = FastOutSlowInEasing), label = "ring")
    val track = color.copy(alpha = 0.25f)
    Canvas(Modifier.size(size).semantics { contentDescription = "${(progress * 100).toInt()} percent" }.testTag("file-ring")) {
        val w = this.size.minDimension * 0.12f
        val inset = w / 2
        val arc = Size(this.size.width - w, this.size.height - w)
        drawArc(track, 0f, 360f, false, topLeft = Offset(inset, inset), size = arc, style = Stroke(w))
        drawArc(color, -90f, 360f * p.coerceAtLeast(0.02f), false, topLeft = Offset(inset, inset), size = arc, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** A thin progress bar; while [active], a soft shine slides across what's done. */
@Composable
internal fun ShimmerBar(progress: Float, active: Boolean, modifier: Modifier = Modifier, color: Color = if (active) HopTheme.colors.accent else HopTheme.colors.tertiary) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(if (reduced) 0 else 450, easing = FastOutSlowInEasing), label = "bar")
    val shine = if (active && !reduced) {
        rememberInfiniteTransition(label = "shine").animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "shine-x").value
    } else {
        null
    }
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.raised).testTag("file-bar")) {
        Canvas(Modifier.fillMaxWidth(p).fillMaxHeight()) {
            drawRoundRect(color, cornerRadius = CornerRadius(size.height / 2))
            if (shine != null) {
                val x = shine * size.width
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.45f), Color.Transparent), startX = x - size.width * 0.25f, endX = x + size.width * 0.25f),
                )
            }
        }
    }
}

/** ↑ sent or ↓ received, small and quiet. */
@Composable
internal fun DirectionMark(incoming: Boolean) {
    val c = HopTheme.colors
    Text(
        if (incoming) "↓" else "↑",
        style = HopTheme.type.caption.copy(fontWeight = FontWeight.Bold),
        color = if (incoming) c.kind.repost else c.accentText,
        modifier = Modifier.semantics { contentDescription = if (incoming) "Received" else "Sent" },
    )
}

/** A small mark for the connection, with a tooltip: Direct, or through a relay. */
@Composable
internal fun PathMark(direct: Boolean) {
    val c = HopTheme.colors
    val state = rememberTooltipState()
    val scope = rememberCoroutineScope()
    val words = if (direct) "Direct: straight between your phones" else "Through a relay: it only passes encrypted bytes and keeps nothing"
    TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(words) } }, state = state) {
        Box(
            Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(c.raised)
                .then(Modifier.semantics { contentDescription = if (direct) "Direct" else "Through a relay" })
                .testTag(if (direct) "file-direct" else "file-relay")
                .clickableNoRipple { scope.launch { state.show() } },
            contentAlignment = Alignment.Center,
        ) {
            if (direct) {
                // Two dots joined: phone to phone.
                Canvas(Modifier.size(12.dp)) {
                    val y = size.height / 2
                    drawLine(c.kind.repost, Offset(size.width * 0.2f, y), Offset(size.width * 0.8f, y), size.height * 0.14f, StrokeCap.Round)
                    drawCircle(c.kind.repost, size.width * 0.17f, Offset(size.width * 0.17f, y))
                    drawCircle(c.kind.repost, size.width * 0.17f, Offset(size.width * 0.83f, y))
                }
            } else {
                // Phone, a relay in between (hollow: it keeps nothing), phone.
                Canvas(Modifier.size(13.dp)) {
                    val w = size.width
                    val y = size.height * 0.72f
                    val top = Offset(w * 0.5f, size.height * 0.26f)
                    val stroke = size.height * 0.11f
                    drawLine(c.secondary, Offset(w * 0.14f, y), top, stroke, StrokeCap.Round)
                    drawLine(c.secondary, top, Offset(w * 0.86f, y), stroke, StrokeCap.Round)
                    drawCircle(c.secondary, w * 0.14f, Offset(w * 0.14f, y))
                    drawCircle(c.secondary, w * 0.14f, Offset(w * 0.86f, y))
                    drawCircle(c.raised, w * 0.17f, top)
                    drawCircle(c.secondary, w * 0.17f, top, style = Stroke(stroke))
                }
            }
        }
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.pointerInput(onClick) { detectTapGestures { onClick() } }

/** A thumbnail of an image or video on this phone (null for other files and in screenshots). */
@Composable
internal fun rememberThumb(t: FileTransfer?): ImageBitmap? {
    val container = LocalAppContainer.current
    val id = t?.id
    val ready = t != null && (t.state == social.hop.data.FileState.Done || !t.incoming)
    val v by produceState<ImageBitmap?>(null, id, ready) {
        if (id == null || !ready) return@produceState
        val files = runCatching { FileTransfers.of(container) }.getOrNull() ?: return@produceState
        value = withContext(Dispatchers.IO) { files.thumbnail(id, t.mime)?.asImageBitmap() }
    }
    return v
}

/** Hop's two friends: passing a box back and forth, or one waving hello. Still under reduced motion. */
@Composable
internal fun FilesMascot(waving: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val t = if (reduced) {
        0.5f
    } else {
        rememberInfiniteTransition(label = "mascot").animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(if (waving) 1100 else 2600, easing = LinearEasing), RepeatMode.Restart),
            label = "mascot-t",
        ).value
    }
    val left = c.text
    val right = androidx.compose.ui.graphics.lerp(c.text, c.background, if (c.isDark) 0.4f else 0.45f)
    val box = c.accent
    Canvas(modifier.size(size).semantics { contentDescription = if (waving) "Two friends waving" else "Two friends passing a box" }.testTag("files-mascot")) {
        val s = this.size.minDimension
        val r = s * 0.17f
        val y0 = s * 0.66f
        // Passing: the box arcs from one to the other, rests, and comes back.
        val leg = if (waving) 0f else (t * 2f % 1f)
        val back = !waving && t >= 0.5f && !reduced
        // Still (reduced motion): the box at the top of its arc, mid-pass.
        val ease = if (reduced) 0.5f else FastOutSlowInEasing.transform((leg / 0.7f).coerceIn(0f, 1f))
        val fromX = s * 0.28f
        val toX = s * 0.72f
        val bx = if (waving) s * 0.5f else if (back) toX + (fromX - toX) * ease else fromX + (toX - fromX) * ease
        val by = if (waving) s * 0.2f else y0 - r * 1.25f - sin(ease * PI).toFloat() * s * 0.1f
        val bob = { i: Int -> if (reduced) 0f else sin((t * 2 * PI + i * PI / 2)).toFloat() * s * 0.012f }
        listOf(Triple(fromX, left, 1f), Triple(toX, right, -1f)).forEachIndexed { i, (x, col, toward) ->
            val y = y0 + bob(i)
            // Arms from the shoulders: one waving hello, or both following the box.
            val w = s * 0.04f
            if (waving && i == 0) {
                val shoulder = Offset(x - r * 0.85f, y - r * 0.05f)
                val angle = if (reduced) 0f else sin(t * 2 * PI).toFloat() * 24f
                rotate(angle, pivot = shoulder) {
                    val hand = Offset(x - r * 1.45f, y - r * 1.05f)
                    drawLine(col, shoulder, hand, w, StrokeCap.Round)
                    drawCircle(col, w * 1.1f, hand)
                }
            } else if (!waving) {
                val shoulder = Offset(x + toward * r * 0.85f, y - r * 0.1f)
                val dx = bx - shoulder.x
                val dy = by - shoulder.y
                val d = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                // Closer box, longer reach.
                val reach = minOf(d - s * 0.05f, r * (0.7f + 0.6f * (1f - (d / (s * 0.5f)).coerceIn(0f, 1f))))
                drawLine(col, shoulder, Offset(shoulder.x + dx / d * reach, shoulder.y + dy / d * reach), w, StrokeCap.Round)
            }
            drawCircle(col, r, Offset(x, y))
            val fx = x + toward * r * 0.15f
            val eye = s * 0.022f
            drawCircle(c.background, eye, Offset(fx - r * 0.3f, y - r * 0.15f))
            drawCircle(c.background, eye, Offset(fx + r * 0.3f, y - r * 0.15f))
            drawArc(c.background, 20f, 140f, false, topLeft = Offset(fx - r * 0.28f, y - r * 0.02f), size = Size(r * 0.56f, r * 0.36f), style = Stroke(s * 0.022f, cap = StrokeCap.Round))
        }
        if (waving) {
            // Hop's dot, bouncing gently between them.
            drawCircle(c.accent, s * 0.05f, Offset(s * 0.5f, s * 0.36f - (if (reduced) 0f else sin(t * PI).toFloat() * s * 0.04f)))
        } else {
            // The parcel: a little box with a band of tape.
            val bw = s * 0.15f
            val tilt = if (reduced) 0f else (ease - 0.5f) * 24f * (if (back) -1 else 1)
            rotate(tilt, pivot = Offset(bx, by)) {
                drawRoundRect(box, topLeft = Offset(bx - bw / 2, by - bw * 0.4f), size = Size(bw, bw * 0.8f), cornerRadius = CornerRadius(bw * 0.14f))
                drawLine(Color.White.copy(alpha = 0.75f), Offset(bx, by - bw * 0.4f), Offset(bx, by + bw * 0.4f), bw * 0.14f)
            }
        }
    }
}

/**
 * A check that pops in (with a light tick) when a transfer finishes while it's on screen; already
 * finished ones just show it. It stays composed (invisible) so the moment it turns on is seen.
 */
@Composable
internal fun DonePop(done: Boolean, size: Dp = 18.dp) {
    val haptics = social.hop.util.rememberHaptics()
    var was by remember { mutableStateOf(done) }
    LaunchedEffect(done) {
        if (done && !was) haptics.tick()
        was = done
    }
    social.hop.ui.components.PopCheck(checked = done, size = size, modifier = Modifier.graphicsLayer { alpha = if (done) 1f else 0f }.testTag("file-done-check"))
}
