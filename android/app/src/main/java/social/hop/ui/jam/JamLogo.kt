package social.hop.ui.jam

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import social.hop.ui.avatar.drawAvatar
import social.hop.ui.theme.HopTheme

/**
 * The Jam mark: two round friends sharing one pair of earbuds, the cord meeting at Hop's
 * persimmon dot. While [bobbing] they nod to the beat, one after the other (never with
 * reduced motion): each friend nods once a beat at [bpm], the song's tempo when it is known
 * ([rememberJamBpm]).
 */
@Composable
fun JamLogo(size: Dp, modifier: Modifier = Modifier, bobbing: Boolean = false, bpm: Int = social.hop.jam.JamTempo.DEFAULT_BPM) {
    val c = HopTheme.colors
    val moving = bobbing && !HopTheme.reducedMotion
    val phase = if (moving) {
        val t = rememberInfiniteTransition(label = "jam-bob")
        // One cycle of the phase is two nods (|sin| peaks twice): two beats.
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(120_000 / bpm.coerceIn(40, 200), easing = LinearEasing), RepeatMode.Restart), label = "beat").value
    } else {
        0f
    }
    val left = c.text
    val right = if (c.isDark) c.secondary else c.text.copy(alpha = 0.55f)
    Canvas(modifier.size(size).semantics { contentDescription = "Jam" }) {
        drawJam(phase, moving, left, right, c.background, c.accent, c.text)
    }
}

internal fun DrawScope.drawJam(phase: Float, moving: Boolean, left: Color, right: Color, face: Color, dot: Color, cord: Color) {
    val s = size.minDimension
    val bob = s * 0.045f
    fun nod(shift: Float) = if (moving) -kotlin.math.abs(sin((phase + shift) * 2 * PI)).toFloat() * bob else 0f
    val ly = s * 0.66f + nod(0f)
    val ry = s * 0.66f + nod(0.25f)
    val r = s * 0.22f
    val lx = s * 0.31f
    val rx = s * 0.69f
    val junction = Offset(s * 0.5f, s * 0.2f)
    // The cord: from each friend's outer ear up to the dot.
    val w = s * 0.045f
    val earL = Offset(lx - r * 0.92f, ly - r * 0.35f)
    val earR = Offset(rx + r * 0.92f, ry - r * 0.35f)
    val path = Path().apply {
        moveTo(earL.x, earL.y)
        quadraticTo(earL.x - s * 0.02f, s * 0.18f, junction.x, junction.y)
        quadraticTo(earR.x + s * 0.02f, s * 0.18f, earR.x, earR.y)
    }
    drawPath(path, cord.copy(alpha = 0.8f), style = Stroke(w, cap = StrokeCap.Round))
    // Two friends.
    drawCircle(left, r, Offset(lx, ly))
    drawCircle(right, r, Offset(rx, ry))
    // Earbuds.
    drawCircle(cord, w * 1.25f, earL)
    drawCircle(cord, w * 1.25f, earR)
    // Faces: dot eyes and a small smile, turned a little toward each other.
    val eye = s * 0.026f
    for ((x, y, toward) in listOf(Triple(lx, ly, 1f), Triple(rx, ry, -1f))) {
        val fx = x + toward * r * 0.18f
        drawCircle(face, eye, Offset(fx - r * 0.3f, y - r * 0.12f))
        drawCircle(face, eye, Offset(fx + r * 0.3f, y - r * 0.12f))
        drawArc(
            face, 20f, 140f, false,
            topLeft = Offset(fx - r * 0.25f, y - r * 0.05f),
            size = androidx.compose.ui.geometry.Size(r * 0.5f, r * 0.38f),
            style = Stroke(s * 0.025f, cap = StrokeCap.Round),
        )
    }
    // Hop's persimmon dot where the cord meets.
    drawCircle(dot, s * 0.075f, junction)
}

/**
 * The Jam mark with everyone in it: the logo's round friends in a row (overlapping by about a
 * quarter, as the mark's two do), each filled with that listener's avatar colours and wearing
 * the mark's face (dot eyes, a small smile, turned a little toward the middle), sharing ONE band
 * that arches from the leftmost outer ear to the rightmost, with the persimmon dot at its top and
 * earbuds only on the two outer ears. Heads shrink to fit as more join, down to [MIN_HEAD]; past
 * [CROWD_MAX] the last one is "+N". They nod as the mark does, staggered, once a beat at [bpm].
 * One listener (or none) is just the mark.
 */
@Composable
fun JamCrowd(people: List<social.hop.data.model.Profile>, modifier: Modifier = Modifier, bobbing: Boolean = false, bpm: Int = social.hop.jam.JamTempo.DEFAULT_BPM) {
    val c = HopTheme.colors
    if (people.size < 2) {
        androidx.compose.foundation.layout.BoxWithConstraints(modifier, contentAlignment = androidx.compose.ui.Alignment.Center) {
            JamLogo(androidx.compose.ui.unit.min(maxWidth, maxHeight), bobbing = bobbing, bpm = bpm)
        }
        return
    }
    val moving = bobbing && !HopTheme.reducedMotion
    val phase = if (moving) {
        rememberInfiniteTransition(label = "crowd-bob")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(120_000 / bpm.coerceIn(40, 200), easing = LinearEasing), RepeatMode.Restart), label = "beat")
    } else {
        null
    }
    val shown = if (people.size > CROWD_MAX) people.take(CROWD_MAX - 1) else people
    val extra = people.size - shown.size
    val specs = androidx.compose.runtime.remember(shown.map { it.feed }) {
        shown.map { p -> p.avatarSeed.takeIf { it.isNotEmpty() }?.let(social.hop.ui.avatar.AvatarSpec::from) }
    }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val plusStyle = HopTheme.type.title
    val minHead = with(androidx.compose.ui.platform.LocalDensity.current) { MIN_HEAD.toPx() }
    val maxHead = with(androidx.compose.ui.platform.LocalDensity.current) { MAX_HEAD.toPx() }
    val left = c.text
    val right = if (c.isDark) c.secondary else c.text.copy(alpha = 0.55f)
    Canvas(modifier.semantics { contentDescription = "${people.size} listening" }) {
        drawCrowd(
            phase?.value ?: 0f, moving, specs, extra, minHead, maxHead,
            fallback = listOf(left, right), face = c.background, dot = c.accent, cord = c.text, raised = c.raised,
            plus = { center, r ->
                val layout = measurer.measure("+$extra", plusStyle.copy(color = c.secondary, fontSize = plusStyle.fontSize * (r / 40f).coerceIn(0.6f, 1.4f)))
                drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
            },
        )
    }
}

/** At most this many heads; past it the last is "+N". */
const val CROWD_MAX = 7
private val MIN_HEAD = 16.dp
private val MAX_HEAD = 64.dp

/**
 * [JamCrowd]'s drawing, in the mark's proportions (with r a head's radius: heads 1.5 r apart,
 * a band 0.2 r thick, a nod of 0.2 r, the dot 0.34 r). A null spec is drawn in the mark's
 * two-tone ink and grey.
 */
internal fun DrawScope.drawCrowd(
    phase: Float,
    moving: Boolean,
    specs: List<social.hop.ui.avatar.AvatarSpec?>,
    extra: Int,
    minHead: Float,
    maxHead: Float,
    fallback: List<Color>,
    face: Color,
    dot: Color,
    cord: Color,
    raised: Color,
    plus: DrawScope.(Offset, Float) -> Unit,
) {
    val n = specs.size + if (extra > 0) 1 else 0
    val w = size.width
    val h = size.height
    val step = 1.5f
    // Width: the row and an ear's margin each side; height: band rise, head, nod.
    val byWidth = w * 0.94f / (2.6f + step * (n - 1))
    val byHeight = h / 3.1f
    val r = minOf(byWidth, byHeight, maxHead).coerceAtLeast(minHead)
    val rowW = 2f * r + step * r * (n - 1)
    val x0 = (w - rowW) / 2f + r
    val cy = h - r * 1.15f
    val bob = r * 0.2f
    fun nod(i: Int) = if (moving) -kotlin.math.abs(sin((phase + i * 0.25f) * 2 * PI)).toFloat() * bob else 0f
    fun cx(i: Int) = x0 + i * step * r
    val band = r * 0.2f
    val earL = Offset(cx(0) - r * 0.92f, cy + nod(0) - r * 0.35f)
    val earR = Offset(cx(n - 1) + r * 0.92f, cy + nod(n - 1) - r * 0.35f)
    // The band rises over the row as the mark's does, a little more for a long row.
    val top = (cy - r * 2.1f - rowW * 0.06f).coerceAtLeast(r * 0.4f)
    val junction = Offset(w / 2f, top)
    val path = Path().apply {
        moveTo(earL.x, earL.y)
        quadraticTo(earL.x - r * 0.1f, top - r * 0.1f, junction.x, junction.y)
        quadraticTo(earR.x + r * 0.1f, top - r * 0.1f, earR.x, earR.y)
    }
    drawPath(path, cord.copy(alpha = 0.8f), style = Stroke(band, cap = StrokeCap.Round))
    for (i in 0 until n) {
        val center = Offset(cx(i), cy + nod(i))
        val spec = specs.getOrNull(i)
        if (i >= specs.size) {
            drawCircle(raised, r, center)
            drawCircle(face, r, center, style = Stroke(r * 0.06f))
            plus(center, r)
            continue
        }
        // Faces in the logo's ink on its own colour, or a contrasting ink on an avatar.
        val ink: Color
        if (spec == null) {
            drawCircle(fallback[i % fallback.size], r, center)
            ink = face
        } else {
            val clip = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, r)) }
            clipPath(clip) {
                inset(center.x - r, center.y - r, w - (center.x + r), h - (center.y + r)) {
                    drawAvatar(spec)
                }
            }
            val light = Color(spec.background).luminance() > 0.45f
            ink = if (light) Color(0xFF141414) else Color.White
            // A soft wash behind the face so it reads on a busy avatar.
            drawOval(
                (if (light) Color.White else Color.Black).copy(alpha = 0.28f),
                topLeft = Offset(center.x - r * 0.55f, center.y - r * 0.4f),
                size = androidx.compose.ui.geometry.Size(r * 1.1f, r * 0.85f),
            )
        }
        // A hairline between overlapping heads, as the mark's two read apart.
        drawCircle(face, r, center, style = Stroke(r * 0.06f))
        val toward = ((w / 2f - center.x) / (rowW / 2f)).coerceIn(-1f, 1f)
        val fx = center.x + toward * r * 0.18f
        val eye = r * 0.12f
        drawCircle(ink, eye, Offset(fx - r * 0.3f, center.y - r * 0.12f))
        drawCircle(ink, eye, Offset(fx + r * 0.3f, center.y - r * 0.12f))
        drawArc(
            ink, 20f, 140f, false,
            topLeft = Offset(fx - r * 0.25f, center.y - r * 0.05f),
            size = androidx.compose.ui.geometry.Size(r * 0.5f, r * 0.38f),
            style = Stroke(r * 0.11f, cap = StrokeCap.Round),
        )
    }
    // Earbuds on the two outer ears, and the dot at the band's top.
    drawCircle(cord, band * 1.25f, earL)
    drawCircle(cord, band * 1.25f, earR)
    drawCircle(dot, r * 0.34f, junction)
}

/** The tempo the mark nods at in the Jam I'm in: the song's, once known, else a gentle default. */
@Composable
fun rememberJamBpm(): Int {
    val m = social.hop.ui.common.LocalAppContainer.current.jam
    val tempo by m.tempo.collectAsStateWithLifecycle()
    return tempo ?: social.hop.jam.JamTempo.DEFAULT_BPM
}

/** The mark at a size for lists (no motion). */
@Composable
fun JamLogoSmall(modifier: Modifier = Modifier) = JamLogo(28.dp, modifier)
