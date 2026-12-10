package social.hop.ui.avatar

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import social.hop.data.model.Profile
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.ui.theme.HopTheme
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import social.hop.ui.mascot.MascotHead
import social.hop.ui.mascot.blinkAt
import social.hop.ui.mascot.drawMascotHead

/**
 * A person's avatar: their profile photo when they set one, otherwise the
 * generated picture. A new photo arriving from a friend cross-fades in.
 */
@Composable
fun Avatar(
    profile: Profile,
    size: Dp,
    modifier: Modifier = Modifier,
    assemble: Float = 1f,
    contentDescription: String? = null,
) {
    val photo = profile.avatarImage
    val key = photo?.contentHashCode()
    if (HopTheme.reducedMotion) {
        AvatarContent(profile.avatarSeed, photo, size, modifier, assemble, contentDescription)
    } else {
        Crossfade(targetState = key, label = "avatar", modifier = modifier) { k ->
            AvatarContent(profile.avatarSeed, if (k == key) photo else null, size, Modifier, assemble, contentDescription)
        }
    }
}

@Composable
private fun AvatarContent(seed: ByteArray, photo: ByteArray?, size: Dp, modifier: Modifier, assemble: Float, contentDescription: String?) {
    val bitmap = photo?.let { rememberAvatarBitmap(it) }
    if (bitmap == null) {
        Avatar(seed, size, modifier, assemble, contentDescription)
        return
    }
    val semantics = if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier
    Image(
        bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        filterQuality = FilterQuality.High,
        modifier = modifier
            .size(size)
            .then(semantics)
            .clip(AvatarOutline)
            .border(if (size < 32.dp) 0.5.dp else 1.dp, HopTheme.colors.avatarRim, AvatarOutline)
            .testTag("avatar-photo"),
    )
}

/**
 * A picture from somewhere other than a Hop profile (credits: a contributor's bundled GitHub
 * picture), in the avatar shape; the generated avatar for [seed] when [photo] is null or unreadable.
 */
@Composable
fun Avatar(seed: ByteArray, photo: ByteArray?, size: Dp, modifier: Modifier = Modifier, contentDescription: String? = null) {
    AvatarContent(seed, photo, size, modifier, 1f, contentDescription)
}

/** Decoded profile photos, shared across the app: they are tiny (96 px) and shown everywhere. */
private object AvatarBitmaps {
    val cache = object : LruCache<Int, ImageBitmap>(256) {}
}

@Composable
private fun rememberAvatarBitmap(bytes: ByteArray): ImageBitmap? {
    val key = bytes.contentHashCode()
    return remember(key) {
        AvatarBitmaps.cache.get(key) ?: runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
            .getOrNull()?.also { AvatarBitmaps.cache.put(key, it) }
    }
}

/** Avatars are softened squares: distinct from the circles every other network uses. */
val AvatarOutline = RoundedCornerShape(percent = 30)

/**
 * The default avatar: a mascot head generated from [seed] (the 32-byte
 * `avatar_seed`), see [MascotAvatarSpec] and docs/AVATAR_SPEC.md.
 *
 * Below 32 dp the face is simplified and accessories are left off, so it reads at
 * 24 dp. [blink] lets a large avatar (a profile header) blink now and then; lists
 * never blink, and reduced motion turns it off.
 *
 * [assemble] runs from 0 to 1 and pops the head in (onboarding); at 1 it is static.
 */
@Composable
fun Avatar(
    seed: ByteArray,
    size: Dp,
    modifier: Modifier = Modifier,
    assemble: Float = 1f,
    contentDescription: String? = null,
    blink: Boolean = false,
) {
    val spec = remember(seed.contentHashCode()) { MascotAvatarSpec.from(seed) }
    val head = remember(spec) { spec.toHead() }
    val hairline = HopTheme.colors.avatarRim
    val semantics = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    val blinking = blink && size >= 64.dp && !HopTheme.reducedMotion
    val clock = if (blinking) {
        val t = rememberInfiniteTransition(label = "avatar-blink")
        t.animateFloat(0f, 8f, infiniteRepeatable(tween(8000, easing = LinearEasing), RepeatMode.Restart), label = "avatar-blink-time")
    } else {
        null
    }
    // Twice in eight seconds, at a moment of its own for each person.
    val offset = ((seed.firstOrNull()?.toInt() ?: 0) and 0xFF) / 64f
    Box(
        modifier
            .size(size)
            .then(semantics)
            .clip(AvatarOutline)
            .border(if (size < 32.dp) 0.5.dp else 1.dp, hairline, AvatarOutline),
    ) {
        Canvas(Modifier.size(size)) {
            drawMascotAvatar(spec, head, simple = size < 32.dp, accessories = size >= 32.dp, blink = clock?.let { blinkAt(it.value * 0.5f + offset, 0) } ?: 1f, assemble = assemble)
        }
    }
}

/**
 * Draws a default avatar into the whole draw area: the background tint, then the head
 * at its position, tilted, with its face, cheeks and (when [accessories]) accessory.
 */
fun DrawScope.drawMascotAvatar(
    spec: MascotAvatarSpec,
    head: MascotHead = spec.toHead(),
    simple: Boolean = false,
    accessories: Boolean = true,
    blink: Float = 1f,
    assemble: Float = 1f,
) {
    val s = this.size.minDimension
    val bgAlpha = if (assemble >= 1f) 1f else (assemble * 4f).coerceIn(0f, 1f)
    drawRect(Color(spec.background).copy(alpha = bgAlpha), size = Size(s, s))
    val c = Offset(spec.position.x * s, spec.position.y * s)
    val r = AVATAR_HEAD_RADIUS * s
    if (assemble >= 1f) {
        drawMascotHead(c, r, head, simple, blink, accessories)
    } else {
        val t = ((assemble - 0.15f) / 0.7f).coerceIn(0f, 1f)
        if (t > 0f) scale(easeOutBack(t), c) { drawMascotHead(c, r, head, simple, blink, accessories && t >= 1f) }
    }
}

/** The 0.2-0.8 geometric avatar ([AvatarSpec]), kept for reference and its tests; no longer shown. */
/** Draws [spec] into the whole draw area. */
fun DrawScope.drawAvatar(spec: AvatarSpec, assemble: Float = 1f) {
    val s = this.size.minDimension
    if (assemble >= 1f) {
        drawRect(Color(spec.background), size = Size(s, s))
    } else {
        drawRect(Color(spec.background).copy(alpha = (assemble * 4f).coerceIn(0f, 1f)), size = Size(s, s))
    }
    val maxOrder = (spec.shapes.maxOfOrNull { it.order } ?: 0).coerceAtLeast(1)
    for (shape in spec.shapes) {
        val t = if (assemble >= 1f) {
            1f
        } else {
            // Each piece lands in its own window; later pieces start later.
            val start = shape.order.toFloat() / (maxOrder + 2)
            val window = 2.5f / (maxOrder + 2)
            ((assemble - start) / window).coerceIn(0f, 1f)
        }
        if (t <= 0f) continue
        drawShape(shape, s, easeOutBack(t), t)
    }
}

private fun easeOutBack(t: Float): Float {
    val c1 = 1.2f
    val c3 = c1 + 1f
    val x = t - 1f
    return 1f + c3 * x * x * x + c1 * x * x
}

private fun DrawScope.drawShape(shape: AvatarShape, unit: Float, scale: Float, alpha: Float) {
    val x = shape.x * unit
    val y = shape.y * unit
    val s = shape.size * unit
    val color = Color(shape.color).copy(alpha = alpha.coerceIn(0f, 1f))
    val centre = Offset(x + s / 2f, y + s / 2f)
    // Quarter discs grow out of their anchor corner; everything else from its centre.
    val pivot = when (shape.kind) {
        ShapeKind.Quarter -> corner(x, y, s, shape.rotation)
        ShapeKind.Half -> edgeMid(x, y, s, shape.rotation)
        else -> centre
    }
    scale(scale, pivot) {
        rotate(shape.rotation * 90f, centre) {
            when (shape.kind) {
                ShapeKind.Square -> drawRect(color, Offset(x, y), Size(s + 0.5f, s + 0.5f))
                ShapeKind.Quarter -> drawArc(
                    color = color, startAngle = 0f, sweepAngle = 90f, useCenter = true,
                    topLeft = Offset(x - s, y - s), size = Size(2 * s, 2 * s),
                )
                ShapeKind.Half -> drawArc(
                    color = color, startAngle = 180f, sweepAngle = 180f, useCenter = true,
                    topLeft = Offset(x, y + s / 2f), size = Size(s, s),
                )
                ShapeKind.Circle -> drawCircle(color, radius = s / 2f * (1f - 2f * shape.inset), center = centre)
                ShapeKind.Triangle -> drawPath(
                    Path().apply {
                        moveTo(x, y)
                        lineTo(x, y + s)
                        lineTo(x + s, y + s)
                        close()
                    },
                    color,
                )
                ShapeKind.None -> Unit
            }
        }
    }
}

private fun corner(x: Float, y: Float, s: Float, rotation: Int): Offset = when (rotation % 4) {
    0 -> Offset(x, y)
    1 -> Offset(x + s, y)
    2 -> Offset(x + s, y + s)
    else -> Offset(x, y + s)
}

private fun edgeMid(x: Float, y: Float, s: Float, rotation: Int): Offset = when (rotation % 4) {
    0 -> Offset(x + s / 2f, y + s)
    1 -> Offset(x, y + s / 2f)
    2 -> Offset(x + s / 2f, y)
    else -> Offset(x + s, y + s / 2f)
}
