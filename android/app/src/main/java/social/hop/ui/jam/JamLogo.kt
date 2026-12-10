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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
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
