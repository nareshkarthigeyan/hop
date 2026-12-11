package social.hop.ui.mascot

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.ui.theme.HopTheme

/**
 * Hop's mascot: [count] round friends in [pose].
 *
 * Two-tone ink and grey from the theme by default; pass [colors] (ARGB, one per
 * head, e.g. people's avatar colours) to colour each head, and [accessories] to
 * dress them. Above [MascotLimits.MAX_HEADS] the rest show as '+N'.
 *
 * With [animate] the friends blink, nod and act out the pose (wave, snooze, look
 * around...); with reduced motion, or [animate] false, they hold the still pose.
 * The friends sit in the lower two thirds of a [width] x [height] box, with room
 * above for the headband, a wave, zzz or confetti. Groups want a wide box.
 *
 * Rules (brand/BRAND.md): one mascot per screen, never on top of photos, at least
 * 48 dp (a single head as an avatar can go to 24 dp).
 */
@Composable
fun Mascot(
    pose: MascotPose,
    modifier: Modifier = Modifier,
    width: Dp = 120.dp,
    height: Dp = width,
    count: Int = 2,
    colors: List<Long>? = null,
    accessories: List<MascotAccessory> = emptyList(),
    animate: Boolean = true,
    contentDescription: String? = null,
) {
    val themeColors = HopTheme.colors
    val ink = remember(themeColors) { MascotColors.from(themeColors) }
    val scene = remember(pose, count, colors, accessories, ink) { mascotScene(pose, count, ink, colors, accessories) }
    val moving = animate && !HopTheme.reducedMotion
    val time = if (moving) {
        val transition = rememberInfiniteTransition(label = "mascot")
        transition.animateFloat(
            0f, MASCOT_LOOP_SECONDS,
            infiniteRepeatable(tween((MASCOT_LOOP_SECONDS * 1000).toInt(), easing = LinearEasing), RepeatMode.Restart),
            label = "mascot-time",
        )
    } else {
        null
    }
    val measurer = rememberTextMeasurer()
    val label = contentDescription ?: describe(pose, count)
    Canvas(
        modifier
            .size(width, height)
            // An offscreen layer, so the gaps between overlapping heads are cut, not painted.
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .semantics { this.contentDescription = label },
    ) {
        drawMascot(scene, time?.value, measurer, minSimpleRadiusPx = MascotLimits.SIMPLE_RADIUS_DP.dp.toPx())
    }
}

private fun describe(pose: MascotPose, count: Int): String {
    val who = if (count == 1 || pose == MascotPose.Lonely) "A friend" else "$count friends"
    return when (pose) {
        MascotPose.Friends -> "$who smiling"
        MascotPose.Headphones -> "$who sharing headphones"
        MascotPose.Waving -> "$who waving hello"
        MascotPose.Sleeping -> "$who asleep"
        MascotPose.LookingAround -> "$who looking around"
        MascotPose.Celebrating -> "$who celebrating"
        MascotPose.Worried -> "$who looking worried"
        MascotPose.Hugging -> "Two friends hugging"
        MascotPose.Lonely -> "A friend on their own, waiting for company"
    }
}
