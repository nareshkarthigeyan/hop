package social.hop.ui.mascot

import social.hop.ui.components.hopLinkCursor
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import social.hop.ui.theme.HopTheme

/**
 * The playful primary button for big moments (onboarding's last step): a chunky
 * persimmon pill on an ink ledge that sinks onto the ledge when pressed, with a
 * springy return. One per screen, for the one action that matters.
 */
@Composable
fun PlayfulButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val ledge = 5.dp
    val sink by animateDpAsState(
        if (pressed) ledge else 0.dp,
        if (reduced) snap() else spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium),
        label = "playful-sink",
    )
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp + ledge)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .hopLinkCursor()
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        // The ledge: ink under the button on paper; a deep persimmon on dark, where ink would vanish.
        Box(Modifier.fillMaxWidth().height(56.dp).offset(y = ledge).background(if (c.isDark) lerp(c.accent, Color.Black, 0.5f) else c.text, shape))
        Box(
            Modifier.fillMaxWidth().height(56.dp).offset(y = sink).background(c.accent, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, color = c.onAccent, fontSize = 18.sp, fontWeight = FontWeight.Bold, style = HopTheme.type.headline)
        }
    }
}

/**
 * Step progress as a row of little mascot heads: the ones done and the current one
 * are filled in (the current one smiling wider and a touch bigger), the rest wait as
 * outlines. Each new head springs in.
 */
@Composable
fun MascotProgress(index: Int, count: Int, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val ink = c.text.toArgb().toLong() and 0xFFFFFFFFL
    val face = c.background.toArgb().toLong() and 0xFFFFFFFFL
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = "Step ${index + 1} of $count" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val filled = i <= index
            val grow by animateFloatAsState(
                if (filled) 1f else 0f,
                if (reduced) snap() else spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow),
                label = "progress-head",
            )
            val current = i == index
            Canvas(Modifier.size(if (current) 18.dp else 14.dp)) {
                val r = size.minDimension / 2
                val centre = Offset(size.width / 2, size.height / 2)
                drawCircle(c.hairline, r - 0.75.dp.toPx(), centre, style = Stroke(1.5.dp.toPx()))
                if (grow > 0.01f) {
                    val head = MascotHead(
                        ink, face,
                        eyes = if (current) MascotEyes.Happy else MascotEyes.Dots,
                        mouth = if (current) MascotMouth.Grin else MascotMouth.Smile,
                    )
                    drawMascotHead(centre, r * grow.coerceAtMost(1.15f), head, simple = true)
                }
            }
        }
    }
}
