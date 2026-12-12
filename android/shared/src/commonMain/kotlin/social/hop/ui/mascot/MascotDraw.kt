package social.hop.ui.mascot

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The mascot renderer. All geometry is in head radii (r), taken from the Jam logo
 * (drawJam: r = 0.22 of the mark, eyes 0.118r at ±0.3r, a 140° smile 0.5r wide,
 * strokes 0.114r, the band 0.2r, earbuds 0.256r, the persimmon dot 0.34r), so every
 * pose, the avatars and the app icon share one face. docs/AVATAR_SPEC.md, "Drawing",
 * repeats the numbers for the website.
 */

private const val TAU = (2 * PI).toFloat()


/**
 * Draws one head centred on [c] with radius [r].
 *
 * [simple] is the small-size face: bigger eyes, thicker lines, the fussy styles
 * folded into plain ones. [blink] is 1 for open eyes and 0 for shut. Accessories
 * are only drawn when [accessories] is true (never below 32 dp).
 */
fun DrawScope.drawMascotHead(
    c: Offset,
    r: Float,
    head: MascotHead,
    simple: Boolean = false,
    blink: Float = 1f,
    accessories: Boolean = !simple,
) {
    rotate(head.tilt, c) {
        val accessory = if (accessories) head.accessory else MascotAccessory.None
        // Behind the head: nothing yet; everything sits on top so the silhouette stays a circle.
        drawCircle(Color(head.color), r, c)
        drawFace(c, r, head, simple, blink, accessory)
        if (accessory != MascotAccessory.None) drawAccessory(c, r, head, accessory)
    }
}

/**
 * Face proportions, in head radii from the head centre (shared with the app icon,
 * brand/tools/mascot_icon.py, and written down in docs/AVATAR_SPEC.md): the eyes sit at
 * 40% of the head's height and the smile is centred at about 67%, so the face reads open.
 */
const val FACE_EYE_Y = -0.2f

private fun DrawScope.drawFace(c: Offset, r: Float, head: MascotHead, simple: Boolean, blink: Float, accessory: MascotAccessory) {
    val fc = Color(head.face)
    val eyes = if (simple) simpleEyes(head.eyes) else head.eyes
    val mouth = if (simple) simpleMouth(head.mouth) else head.mouth
    val glance = if (eyes == MascotEyes.Glance) 0.07f else 0f
    val fx = c.x + (head.lookX + glance) * r
    val fy = c.y + (head.lookY - glance * 0.4f) * r
    val spread = (if (simple) 0.32f else 0.3f) * r
    val eyeR = (if (simple) 0.15f else 0.118f) * r
    val line = (if (simple) 0.15f else 0.114f) * r
    val ey = fy + FACE_EYE_Y * r
    val left = Offset(fx - spread, ey)
    val right = Offset(fx + spread, ey)

    // Cheeks under everything else on the face.
    when (if (simple && head.cheeks == MascotCheeks.Freckles) MascotCheeks.None else head.cheeks) {
        MascotCheeks.Blush -> for (s in listOf(-1f, 1f)) {
            val w = 0.26f * r
            val h = 0.15f * r
            drawOval(Color(head.blush).copy(alpha = 0.55f), Offset(fx + s * 0.55f * r - w / 2, fy + 0.18f * r - h / 2), Size(w, h))
        }
        MascotCheeks.Freckles -> for (s in listOf(-1f, 1f)) {
            for ((dx, dy) in listOf(-0.06f to -0.03f, 0.05f to -0.01f, -0.005f to 0.055f)) {
                drawCircle(fc.copy(alpha = 0.5f), 0.035f * r, Offset(fx + s * (0.52f * r + dx * r), fy + 0.15f * r + dy * r))
            }
        }
        MascotCheeks.None -> Unit
    }

    if (accessory == MascotAccessory.Sunglasses) {
        drawSunglasses(left, right, r, fc, Color(head.color))
    } else {
        when (eyes) {
            MascotEyes.Dots, MascotEyes.Glance -> { dotEye(fc, left, eyeR, blink); dotEye(fc, right, eyeR, blink) }
            MascotEyes.Happy -> { happyEye(fc, left, r, line * 0.82f); happyEye(fc, right, r, line * 0.82f) }
            MascotEyes.Wink -> { dotEye(fc, left, eyeR, blink); happyEye(fc, right, r, line * 0.82f) }
            MascotEyes.Closed -> { closedEye(fc, left, r, line * 0.82f); closedEye(fc, right, r, line * 0.82f) }
            // Drowsy: heavy lids, a sliver of eye under each.
            MascotEyes.Sleepy -> for (e in listOf(left, right)) {
                val er = eyeR * 1.1f
                drawArc(fc, 0f, 180f, true, Offset(e.x - er, e.y - er * 0.55f), Size(2 * er, 2 * er * 0.9f))
                drawArc(fc, 200f, 140f, false, Offset(e.x - er * 1.25f, e.y - er * 0.2f), Size(2.5f * er, er * 0.9f), style = Stroke(0.05f * r, cap = StrokeCap.Round))
            }
            MascotEyes.Wide -> for (e in listOf(left, right)) {
                if (blink < 0.35f) {
                    closedEye(fc, e, r, line * 0.82f)
                } else {
                    drawCircle(fc, eyeR * 1.55f, e, style = Stroke(0.06f * r))
                    // The pupils follow the look, so wide eyes can glance about.
                    val px = (0.03f + head.lookX * 0.4f).coerceIn(-0.07f, 0.07f) * r
                    val py = (0.02f + head.lookY * 0.4f).coerceIn(-0.07f, 0.07f) * r
                    dotEye(fc, Offset(e.x + px, e.y + py), eyeR * 0.72f, 1f)
                }
            }
            MascotEyes.Worried -> {
                dotEye(fc, left, eyeR, blink)
                dotEye(fc, right, eyeR, blink)
                val bw = 0.07f * r
                drawLine(fc, Offset(left.x - 0.13f * r, left.y - 0.2f * r), Offset(left.x + 0.11f * r, left.y - 0.3f * r), bw, StrokeCap.Round)
                drawLine(fc, Offset(right.x + 0.13f * r, right.y - 0.2f * r), Offset(right.x - 0.11f * r, right.y - 0.3f * r), bw, StrokeCap.Round)
            }
        }
        if (accessory == MascotAccessory.Glasses) drawGlasses(left, right, r, fc)
    }

    val mx = fx + glance * 0.6f * r
    val stroke = Stroke(line, cap = StrokeCap.Round)
    when (mouth) {
        MascotMouth.Smile -> drawArc(fc, 20f, 140f, false, Offset(mx - 0.25f * r, fy + 0.03f * r), Size(0.5f * r, 0.38f * r), style = stroke)
        MascotMouth.Grin -> drawArc(fc, 0f, 180f, true, Offset(mx - 0.23f * r, fy - 0.02f * r), Size(0.46f * r, 0.42f * r))
        MascotMouth.O -> {
            val w = (if (simple) 0.2f else 0.17f) * r
            val h = (if (simple) 0.24f else 0.21f) * r
            drawOval(fc, Offset(mx - w / 2, fy + 0.3f * r - h / 2), Size(w, h))
        }
        MascotMouth.Tongue -> {
            drawArc(fc, 0f, 180f, true, Offset(mx - 0.23f * r, fy - 0.02f * r), Size(0.46f * r, 0.42f * r))
            drawArc(Color(head.blush), 0f, 180f, true, Offset(mx - 0.01f * r, fy + 0.14f * r), Size(0.2f * r, 0.24f * r))
        }
        MascotMouth.Smirk -> drawPath(
            Path().apply { moveTo(mx - 0.2f * r, fy + 0.3f * r); quadraticTo(mx + 0.06f * r, fy + 0.42f * r, mx + 0.22f * r, fy + 0.2f * r) },
            fc, style = stroke,
        )
        MascotMouth.Cat -> drawPath(
            Path().apply {
                moveTo(mx - 0.21f * r, fy + 0.25f * r)
                quadraticTo(mx - 0.105f * r, fy + 0.45f * r, mx, fy + 0.27f * r)
                quadraticTo(mx + 0.105f * r, fy + 0.45f * r, mx + 0.21f * r, fy + 0.25f * r)
            },
            fc, style = Stroke(line * 0.85f, cap = StrokeCap.Round),
        )
        MascotMouth.Flat -> drawLine(fc, Offset(mx - 0.12f * r, fy + 0.32f * r), Offset(mx + 0.12f * r, fy + 0.32f * r), line, StrokeCap.Round)
        MascotMouth.Wobble -> drawPath(
            Path().apply {
                moveTo(mx - 0.19f * r, fy + 0.34f * r)
                quadraticTo(mx - 0.095f * r, fy + 0.25f * r, mx, fy + 0.34f * r)
                quadraticTo(mx + 0.095f * r, fy + 0.43f * r, mx + 0.19f * r, fy + 0.34f * r)
            },
            fc, style = Stroke(line * 0.85f, cap = StrokeCap.Round),
        )
    }
}

private fun simpleEyes(e: MascotEyes) = when (e) {
    MascotEyes.Wide, MascotEyes.Glance -> MascotEyes.Dots
    else -> e
}

private fun simpleMouth(m: MascotMouth) = when (m) {
    MascotMouth.Tongue -> MascotMouth.Grin
    MascotMouth.Cat, MascotMouth.Smirk -> MascotMouth.Smile
    MascotMouth.Wobble -> MascotMouth.Flat
    else -> m
}

private fun DrawScope.dotEye(color: Color, c: Offset, er: Float, blink: Float) {
    if (blink >= 0.3f) {
        val h = er * blink
        drawOval(color, Offset(c.x - er, c.y - h), Size(2 * er, 2 * h))
    } else {
        drawLine(color, Offset(c.x - er, c.y), Offset(c.x + er, c.y), er * 0.8f, StrokeCap.Round)
    }
}

/** '^': a happy, closed eye. */
private fun DrawScope.happyEye(color: Color, c: Offset, r: Float, w: Float) {
    drawPath(
        Path().apply { moveTo(c.x - 0.14f * r, c.y + 0.05f * r); quadraticTo(c.x, c.y - 0.17f * r, c.x + 0.14f * r, c.y + 0.05f * r) },
        color, style = Stroke(w, cap = StrokeCap.Round),
    )
}

/** '‿': asleep. */
private fun DrawScope.closedEye(color: Color, c: Offset, r: Float, w: Float) {
    drawPath(
        Path().apply { moveTo(c.x - 0.14f * r, c.y - 0.02f * r); quadraticTo(c.x, c.y + 0.16f * r, c.x + 0.14f * r, c.y - 0.02f * r) },
        color, style = Stroke(w, cap = StrokeCap.Round),
    )
}

private fun DrawScope.drawGlasses(left: Offset, right: Offset, r: Float, fc: Color) {
    val lr = 0.21f * r
    val w = 0.06f * r
    drawCircle(fc, lr, left, style = Stroke(w))
    drawCircle(fc, lr, right, style = Stroke(w))
    drawPath(
        Path().apply { moveTo(left.x + lr, left.y - 0.02f * r); quadraticTo((left.x + right.x) / 2, left.y - 0.1f * r, right.x - lr, right.y - 0.02f * r) },
        fc, style = Stroke(w, cap = StrokeCap.Round),
    )
}

private fun DrawScope.drawSunglasses(left: Offset, right: Offset, r: Float, lens: Color, shine: Color) {
    val w = 0.46f * r
    val h = 0.3f * r
    for (e in listOf(left, right)) {
        drawRoundRect(lens, Offset(e.x - w / 2, e.y - h / 2), Size(w, h), CornerRadius(0.13f * r))
        drawLine(shine.copy(alpha = 0.7f), Offset(e.x - w * 0.28f, e.y - h * 0.12f), Offset(e.x - w * 0.1f, e.y - h * 0.3f), 0.045f * r, StrokeCap.Round)
    }
    drawLine(lens, Offset(left.x + w / 2, left.y - 0.04f * r), Offset(right.x - w / 2, right.y - 0.04f * r), 0.07f * r, StrokeCap.Round)
}

private fun darker(c: Color, by: Float = 0.2f) = lerp(c, Color.Black, by)
private fun lighter(c: Color, by: Float = 0.45f) = lerp(c, Color.White, by)

/** The top of the head above the chord at height [chordY] (in radii, negative = up), scaled by [k]. */
private fun crown(c: Offset, r: Float, chordY: Float, k: Float = 1.04f): Path {
    val half = asinDeg(-chordY / k)
    return Path().apply {
        arcTo(Rect(c.x - k * r, c.y - k * r, c.x + k * r, c.y + k * r), 180f + half, 180f - 2 * half, true)
        close()
    }
}

private fun asinDeg(x: Float): Float = Math.toDegrees(kotlin.math.asin(x.coerceIn(-1f, 1f).toDouble())).toFloat()

private fun DrawScope.drawAccessory(c: Offset, r: Float, head: MascotHead, accessory: MascotAccessory) {
    val ac = Color(head.accessoryColor)
    val sunny = Color(head.sunny)
    val side = if (head.lookX < -0.01f) -1f else 1f
    when (accessory) {
        MascotAccessory.Beanie -> {
            drawPath(crown(c, r, -0.5f), ac)
            drawRoundRect(darker(ac), Offset(c.x - 0.97f * r, c.y - 0.62f * r), Size(1.98f * r, 0.24f * r), CornerRadius(0.12f * r))
            drawCircle(lighter(ac, 0.25f), 0.17f * r, Offset(c.x, c.y - 1.13f * r))
        }
        MascotAccessory.Cap -> {
            drawPath(crown(c, r, -0.44f), ac)
            val x0 = if (side > 0) c.x + 0.05f * r else c.x - 1.32f * r
            drawRoundRect(darker(ac), Offset(x0, c.y - 0.53f * r), Size(1.27f * r, 0.15f * r), CornerRadius(0.075f * r))
            drawCircle(darker(ac), 0.07f * r, Offset(c.x, c.y - 1.03f * r))
        }
        MascotAccessory.Flower -> {
            val p = Offset(c.x - side * 0.56f * r, c.y - 0.68f * r)
            for (k in 0 until 5) {
                val a = TAU * k / 5 - PI.toFloat() / 2
                drawCircle(ac, 0.145f * r, Offset(p.x + cos(a) * 0.16f * r, p.y + sin(a) * 0.16f * r))
            }
            drawCircle(if (ac == sunny) Color.White else sunny, 0.1f * r, p)
        }
        MascotAccessory.PartyHat -> {
            val cone = Path().apply {
                moveTo(c.x - 0.42f * r, c.y - 0.8f * r)
                lineTo(c.x + 0.42f * r, c.y - 0.8f * r)
                lineTo(c.x + 0.08f * r, c.y - 1.6f * r)
                close()
            }
            drawPath(cone, ac)
            clipPath(cone) {
                for (k in 0..1) {
                    val y = c.y - (1.02f + 0.26f * k) * r
                    drawLine(lighter(ac), Offset(c.x - r, y + 0.16f * r), Offset(c.x + r, y - 0.16f * r), 0.09f * r)
                }
            }
            drawCircle(if (ac == sunny) Color.White else sunny, 0.12f * r, Offset(c.x + 0.08f * r, c.y - 1.6f * r))
        }
        MascotAccessory.Bandana -> {
            val headPath = Path().apply { addOval(Rect(c, r)) }
            clipPath(headPath) {
                drawRect(ac, Offset(c.x - r, c.y - 0.72f * r), Size(2 * r, 0.27f * r))
                for (k in -2..2) drawCircle(Color.White.copy(alpha = 0.75f), 0.035f * r, Offset(c.x + k * 0.36f * r, c.y - 0.585f * r))
            }
            val knot = Offset(c.x + side * 0.94f * r, c.y - 0.56f * r)
            for (dy in listOf(-0.22f, 0.2f)) {
                drawPath(
                    Path().apply {
                        moveTo(knot.x, knot.y)
                        lineTo(knot.x + side * 0.34f * r, knot.y + (dy - 0.09f) * r)
                        lineTo(knot.x + side * 0.3f * r, knot.y + (dy + 0.09f) * r)
                        close()
                    },
                    ac,
                )
            }
            drawCircle(darker(ac), 0.09f * r, knot)
        }
        MascotAccessory.Headphones -> drawBand(Offset(c.x - 0.92f * r, c.y - 0.35f * r), Offset(c.x + 0.92f * r, c.y - 0.35f * r), c.x, c.y - 1.25f * r, r, Color(MascotHead.HEADPHONE_BAND), Color(MascotHead.HEADPHONE_BUDS), budsBoth = true)
        MascotAccessory.Glasses, MascotAccessory.Sunglasses, MascotAccessory.None -> Unit // drawn with the eyes
    }
}

/**
 * The Jam headband: from one outer ear up to the persimmon dot and down to the other
 * outer ear, earbuds on those two ears only.
 */
internal fun DrawScope.drawBand(earL: Offset, earR: Offset, apexX: Float, apexY: Float, r: Float, ink: Color, dot: Color, budsBoth: Boolean = true, weight: Float = 1f) {
    val w = 0.2f * r * weight
    val apex = Offset(apexX, apexY)
    val path = Path().apply {
        moveTo(earL.x, earL.y)
        quadraticTo(earL.x - 0.09f * r, apexY - 0.09f * r, apex.x, apex.y)
        quadraticTo(earR.x + 0.09f * r, apexY - 0.09f * r, earR.x, earR.y)
    }
    drawPath(path, ink.copy(alpha = ink.alpha * 0.85f), style = Stroke(w, cap = StrokeCap.Round))
    if (budsBoth) {
        drawCircle(ink, w * 1.28f, earL)
        drawCircle(ink, w * 1.28f, earR)
    }
    drawCircle(dot, 0.34f * r * weight.coerceAtMost(1.35f), apex)
}

// ---- The scene ---------------------------------------------------------------

/**
 * Everything one mascot drawing needs. Build it with [mascotScene]; draw it with
 * [drawMascot].
 */
data class MascotScene(
    val pose: MascotPose,
    val heads: List<MascotHead>,
    /** People beyond [MascotLimits.MAX_HEADS], shown as '+N'. */
    val more: Int,
    /** Theme colours ([MascotColors.from]). */
    val colors: MascotColors,
)

/**
 * The heads for [pose]: [count] friends (clamped to the pose: Lonely is one,
 * Hugging at least two), two-tone ink and grey unless [colors] gives each head
 * its own colour (faces then pick ink or paper for contrast).
 */
fun mascotScene(
    pose: MascotPose,
    count: Int,
    ink: MascotColors,
    colors: List<Long>? = null,
    accessories: List<MascotAccessory> = emptyList(),
): MascotScene {
    val total = when (pose) {
        MascotPose.Lonely -> 1
        MascotPose.Hugging -> max(2, count)
        else -> max(1, count)
    }
    val shown = min(total, MascotLimits.MAX_HEADS)
    val heads = List(shown) { i ->
        val color = colors?.getOrNull(i % max(1, colors.size)) ?: if (i % 2 == 0) ink.headA else ink.headB
        val face = if (colors == null) ink.face else faceFor(color)
        val waver = pose == MascotPose.Waving && i == shown - 1
        val (eyes, mouth) = when (pose) {
            MascotPose.Friends, MascotPose.Headphones -> MascotEyes.Dots to MascotMouth.Smile
            MascotPose.Waving -> if (waver) MascotEyes.Happy to MascotMouth.Grin else MascotEyes.Dots to MascotMouth.Smile
            MascotPose.Sleeping -> MascotEyes.Closed to MascotMouth.O
            MascotPose.LookingAround -> MascotEyes.Wide to MascotMouth.Smile
            MascotPose.Celebrating -> MascotEyes.Happy to MascotMouth.Grin
            MascotPose.Worried -> MascotEyes.Worried to MascotMouth.Wobble
            MascotPose.Hugging -> MascotEyes.Happy to MascotMouth.Smile
            MascotPose.Lonely -> MascotEyes.Dots to MascotMouth.Flat
        }
        MascotHead(
            color = color,
            face = face,
            eyes = eyes,
            mouth = mouth,
            cheeks = if (pose == MascotPose.Hugging || pose == MascotPose.Celebrating) MascotCheeks.Blush else MascotCheeks.None,
            accessory = accessories.getOrNull(i) ?: MascotAccessory.None,
            accessoryColor = ink.accessory,
            blush = ink.blush,
            sunny = ink.sunny,
        )
    }
    return MascotScene(pose, heads, total - shown, ink)
}

/** Ink or paper, whichever reads better on [color]. */
fun faceFor(color: Long): Long {
    val l = relativeLuminance(color)
    val onInk = (l + 0.05) / (relativeLuminance(INK) + 0.05)
    val onPaper = (relativeLuminance(PAPER) + 0.05) / (l + 0.05)
    return if (onInk >= onPaper) INK else PAPER
}

internal const val INK = 0xFF111214
internal const val PAPER = 0xFFFAF8F5

/** WCAG relative luminance of an ARGB colour. */
fun relativeLuminance(argb: Long): Double {
    fun ch(shift: Int): Double {
        val v = ((argb shr shift) and 0xFF) / 255.0
        return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
}

/** WCAG contrast ratio between two ARGB colours. */
fun contrast(a: Long, b: Long): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

/** One animation loop, in seconds: every motion repeats within it. */
const val MASCOT_LOOP_SECONDS = 12f

/**
 * Draws [scene] into the whole draw area. [time] is seconds into the loop, or null
 * for the still pose (reduced motion, screenshots): eyes open, everything at its
 * most readable moment.
 *
 * Call inside an offscreen layer (the [Mascot] composable does): the gaps between
 * overlapping heads are cut with [BlendMode.Clear], so they show whatever is behind.
 */
fun DrawScope.drawMascot(scene: MascotScene, time: Float? = null, textMeasurer: TextMeasurer? = null, minSimpleRadiusPx: Float = 0f) {
    val pose = scene.pose
    val n = scene.heads.size
    // Lonely keeps a second place free; '+N' takes a place of its own.
    val slots = if (pose == MascotPose.Lonely) 2 else n + (if (scene.more > 0) 1 else 0)
    val sp = when (pose) {
        MascotPose.Hugging -> 1.25f
        MascotPose.Lonely -> 2.35f
        else -> MascotLimits.SPACING
    }
    val w = size.width
    val h = size.height
    val r = min(w * 0.84f / (2f + sp * (slots - 1)), h * 0.22f)
    val cy = h * 0.66f
    val simple = r < minSimpleRadiusPx
    val t = time ?: 0f
    val moving = time != null
    val ink = Color(scene.colors.band)
    val accent = Color(scene.colors.dot)
    val squeeze = if (pose == MascotPose.Hugging && moving) 1f - 0.05f * bump(t, 2.4f, 0.5f, 0.35f) else 1f
    val xs = List(slots) { i -> w / 2 + (i - (slots - 1) / 2f) * sp * r * squeeze }

    fun lean(x: Float, deg: Float) = ((w / 2 - x) / (sp * r)).coerceIn(-1f, 1f) * deg

    val centres = ArrayList<Offset>(n)
    val looks = ArrayList<MascotHead>(n)
    for (i in 0 until n) {
        val x = xs[i]
        // The front friend (drawn last) turns toward the others; the ones partly behind a
        // neighbour face forward, so their eyes stay clear of the overlap.
        val toward = if (i == n - 1 && n > 1) ((w / 2 - x) / (sp * r) * 0.36f).coerceIn(-0.18f, 0.18f) else if (n > 1) -0.04f else 0f
        var head = scene.heads[i].copy(lookX = toward)
        var dy = 0f
        when (pose) {
            MascotPose.Headphones -> if (moving) dy = -abs(sin(PI.toFloat() * (t / 0.6f + i * 0.5f))) * 0.12f * r
            MascotPose.Sleeping -> {
                head = head.copy(tilt = lean(x, 12f), lookY = 0.04f)
                if (moving) dy = sin(TAU * (t / 4f + i * 0.2f)) * 0.03f * r
            }
            MascotPose.LookingAround -> {
                // Still: the front friend looks up and off to the right, the others up and to the left.
                val g = if (moving) (1.6f * sin(TAU * (t / 6f + i * 0.12f))).coerceIn(-1f, 1f) else if (i == n - 1 && n > 1) 1f else -1f
                head = head.copy(lookX = g * 0.2f, lookY = -0.08f, tilt = g * 8f)
            }
            MascotPose.Celebrating -> if (moving) dy = -abs(sin(PI.toFloat() * (t / 0.8f + i * 0.35f))) * 0.16f * r
            MascotPose.Worried -> head = head.copy(tilt = -lean(x, 6f), lookY = 0.02f)
            MascotPose.Hugging -> head = head.copy(tilt = lean(x, 11f))
            MascotPose.Lonely -> head = head.copy(lookX = 0.18f, lookY = 0.04f, tilt = 6f)
            MascotPose.Friends, MascotPose.Waving -> if (moving) dy = -bump(t, 3f, 0.3f + i * 0.17f, 0.4f) * 0.06f * r
        }
        centres += Offset(x, cy + dy)
        looks += head
    }

    // Lonely: the empty place where a friend will be.
    if (pose == MascotPose.Lonely) {
        val dash = 0.22f * r
        drawCircle(
            Color(scene.colors.faint), r * 0.96f, Offset(xs[1], cy),
            style = Stroke(0.07f * r, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash * 0.8f)), cap = StrokeCap.Round),
        )
    }

    // Behind the heads: confetti falls behind them.
    if (pose == MascotPose.Celebrating) drawConfetti(w, cy, r, t, moving, ink, Color(scene.colors.headB), accent, Color(scene.colors.sunny))

    val gap = 0.07f * r
    for (i in 0 until n) {
        val c = centres[i]
        if (i > 0) drawCircle(Color.Black, r + gap, c, blendMode = BlendMode.Clear)
        val blink = if (moving) blinkAt(t, i) else 1f
        drawMascotHead(c, r, looks[i], simple, blink)
        if (pose == MascotPose.Waving && i == n - 1) {
            val a = (35f + if (moving) 18f * sin(TAU * t / 0.9f) else 0f) * PI.toFloat() / 180f
            drawHand(c, r, a, Color(looks[i].color), gap, wave = true, ink = ink)
        }
        if (pose == MascotPose.Celebrating && (i == 0 || i == n - 1)) {
            val side = if (i == 0 && n > 1) -1f else 1f
            val a = side * (58f + if (moving) 12f * sin(TAU * (t / 0.8f + i * 0.35f)) else 0f) * PI.toFloat() / 180f
            drawHand(c, r, a, Color(looks[i].color), gap, wave = false, ink = ink)
            if (n == 1) drawHand(c, r, -a, Color(looks[i].color), gap, wave = false, ink = ink)
        }
    }

    // '+N' for everyone who doesn't fit.
    if (scene.more > 0) {
        val c = Offset(xs[n], cy)
        drawCircle(Color.Black, r + gap, c, blendMode = BlendMode.Clear)
        drawCircle(Color(scene.colors.faint), r, c)
        if (textMeasurer != null) {
            val style = TextStyle(
                color = Color(scene.colors.band).copy(alpha = 0.75f),
                fontSize = (r * 0.62f / density / fontScale).sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            val layout = textMeasurer.measure("+${scene.more}", style)
            drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
        }
    }

    when (pose) {
        MascotPose.Headphones -> {
            val first = centres.first()
            val last = centres.last()
            val earL = Offset(first.x - 0.92f * r, first.y - 0.35f * r)
            // With '+N' the band reaches over the disc too: everyone is in the Jam.
            val earR = if (scene.more > 0) Offset(xs[n] + 0.92f * r, cy - 0.35f * r) else Offset(last.x + 0.92f * r, last.y - 0.35f * r)
            // As in the Jam logo for two; a single head gets a snugger arch.
            val rise = min(1.09f * r, 0.65f * (earR.x - earL.x) / 2)
            drawBand(earL, earR, (earL.x + earR.x) / 2, cy - r - rise, r, ink, accent)
        }
        MascotPose.Sleeping -> drawZzz(centres.last(), r, t, moving, ink)
        MascotPose.Worried -> {
            val c = centres.last()
            val slide = if (moving) ((t / 2f) % 1f) else 0.35f
            drawSweat(Offset(c.x + 0.78f * r, c.y - 0.7f * r + slide * 0.22f * r), 0.24f * r, if (moving) sin(PI.toFloat() * slide) else 1f, Color(scene.colors.sweat))
        }
        MascotPose.Hugging -> {
            val a = centres[0]
            val b = centres[1]
            val mid = (a.x + b.x) / 2
            // Arms round each other: each friend's hand pats the other's far side.
            val hr = 0.3f * r
            val onRight = Offset(b.x + 0.9f * r, b.y + 0.42f * r)
            val onLeft = Offset(a.x - 0.9f * r, a.y + 0.42f * r)
            drawCircle(Color.Black, hr + gap, onRight, blendMode = BlendMode.Clear)
            drawCircle(Color(looks[0].color), hr, onRight)
            drawCircle(Color.Black, hr + gap, onLeft, blendMode = BlendMode.Clear)
            drawCircle(Color(looks[1].color), hr, onLeft)
            val pulse = if (moving) 1f + 0.16f * bump(t, 1.2f, 0.2f, 0.3f) else 1f
            drawHeart(Offset(mid, cy - 1.62f * r), 0.36f * r * pulse, accent)
        }
        else -> Unit
    }
}

/** 0..1..0 once per [period], starting at [at] (fraction of the period) and lasting [width] of it. */
private fun bump(t: Float, period: Float, at: Float, width: Float): Float {
    val p = ((t / period - at) % 1f + 1f) % 1f
    return if (p < width) sin(PI.toFloat() * p / width) else 0f
}

/** Eyes open (1) or shut (0): a quick blink every 4 s, each head at its own moment. */
fun blinkAt(t: Float, index: Int): Float {
    val p = ((t + index * 1.37f + 0.6f) % 4f + 4f) % 4f
    return if (p < 0.16f) abs(p / 0.08f - 1f) else 1f
}

private fun DrawScope.drawHand(c: Offset, r: Float, angle: Float, color: Color, gap: Float, wave: Boolean, ink: Color) {
    val p = Offset(c.x + sin(angle) * 1.24f * r, c.y - cos(angle) * 1.24f * r)
    val hr = 0.3f * r
    drawCircle(Color.Black, hr + gap, p, blendMode = BlendMode.Clear)
    drawCircle(color, hr, p)
    if (wave) {
        // Two little motion marks round the outside of the hand.
        val out = Math.toDegrees(kotlin.math.atan2(-cos(angle), sin(angle)).toDouble()).toFloat()
        for (k in 1..2) {
            val d = hr + 0.06f * r + k * 0.14f * r
            drawArc(
                ink.copy(alpha = 0.4f), out - 32f, 64f, false,
                Offset(p.x - d, p.y - d), Size(2 * d, 2 * d), style = Stroke(0.07f * r, cap = StrokeCap.Round),
            )
        }
    }
}

private fun DrawScope.drawZzz(c: Offset, r: Float, t: Float, moving: Boolean, ink: Color) {
    for (k in 0..2) {
        val phase = if (moving) ((t / 3f + k / 3f) % 1f) else listOf(0.12f, 0.45f, 0.78f)[k]
        val s = (0.22f + 0.2f * phase) * r
        val x = c.x + (0.85f + 0.7f * phase) * r
        val y = c.y - (1.0f + 1.15f * phase) * r
        val alpha = if (moving) sin(PI.toFloat() * phase).coerceIn(0f, 1f) else 0.55f + 0.45f * phase
        drawPath(
            Path().apply {
                moveTo(x - s / 2, y - s / 2)
                lineTo(x + s / 2, y - s / 2)
                lineTo(x - s / 2, y + s / 2)
                lineTo(x + s / 2, y + s / 2)
            },
            ink.copy(alpha = alpha * 0.85f),
            style = Stroke(0.075f * r, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round),
        )
    }
}

private fun DrawScope.drawSweat(top: Offset, s: Float, alpha: Float, sweat: Color) {
    val drop = Path().apply {
        moveTo(top.x, top.y)
        cubicTo(top.x + s * 0.2f, top.y + s * 0.6f, top.x + s * 0.75f, top.y + s * 1.05f, top.x, top.y + s * 1.6f)
        cubicTo(top.x - s * 0.75f, top.y + s * 1.05f, top.x - s * 0.2f, top.y + s * 0.6f, top.x, top.y)
        close()
    }
    drawPath(drop, sweat.copy(alpha = alpha.coerceIn(0f, 1f)))
}

private fun DrawScope.drawHeart(c: Offset, s: Float, color: Color) {
    val heart = Path().apply {
        moveTo(c.x, c.y + s * 0.9f)
        cubicTo(c.x - s * 1.3f, c.y + s * 0.05f, c.x - s * 0.75f, c.y - s * 1.05f, c.x, c.y - s * 0.4f)
        cubicTo(c.x + s * 0.75f, c.y - s * 1.05f, c.x + s * 1.3f, c.y + s * 0.05f, c.x, c.y + s * 0.9f)
        close()
    }
    drawPath(heart, color)
}

/** Fixed pieces (no randomness at draw time), so every frame and every screenshot is the same. */
private val CONFETTI: List<FloatArray> = List(16) { k ->
    // x (0..1), y (0..1), size, spin, shape (0 rect, 1 dot), colour index
    // The R2 low-discrepancy sequence: evenly spread, never in lines.
    val gx = (0.5f + k * 0.7548776662f) % 1f
    val gy = (0.5f + k * 0.5698402910f) % 1f
    floatArrayOf(0.06f + 0.88f * gx, gy, 0.11f + 0.05f * (k % 3), (k * 47f) % 180f, (k % 3 == 0).compareTo(false).toFloat(), (k % 4).toFloat())
}

private fun DrawScope.drawConfetti(w: Float, cy: Float, r: Float, t: Float, moving: Boolean, ink: Color, grey: Color, accent: Color, sunny: Color) {
    val colors = listOf(accent, sunny, ink, grey)
    val top = cy - 2.5f * r
    val span = 1.55f * r
    for (p in CONFETTI) {
        val fall = if (moving) ((p[1] + t * 0.22f) % 1f) else p[1]
        val x = p[0] * w + if (moving) sin(TAU * (t / 2f + p[0])) * 0.15f * r else 0f
        val y = top + fall * span
        val s = p[2] * r
        val alpha = if (moving) (1f - fall).coerceIn(0f, 1f).let { sqrt(it) } else 1f
        val color = colors[p[5].toInt()].copy(alpha = alpha)
        if (p[4] > 0.5f) {
            drawCircle(color, s * 0.42f, Offset(x, y))
        } else {
            rotate(p[3] + if (moving) t * 120f else 0f, Offset(x, y)) {
                drawRoundRect(color, Offset(x - s / 2, y - s * 0.22f), Size(s, s * 0.44f), CornerRadius(s * 0.12f))
            }
        }
    }
}
