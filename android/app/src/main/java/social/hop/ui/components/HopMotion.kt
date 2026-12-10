package social.hop.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefreshIndicator
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * Three nodes with a dot hopping between them in arcs. [phase] runs 0..2:
 * 0..1 is the first hop, 1..2 the second. [reveal] (0..1) fades the arcs in.
 */
fun DrawScope.drawHopNodes(
    phase: Float,
    reveal: Float,
    nodeColor: Color,
    arcColor: Color,
    dotColor: Color,
    landedColor: Color = nodeColor,
) {
    val y = size.height * 0.8f
    val xs = floatArrayOf(size.width * 0.12f, size.width * 0.5f, size.width * 0.88f)
    val nodeR = 2.6.dp.toPx()
    val dotR = 3.4.dp.toPx()
    val gap = xs[1] - xs[0]
    val arcH = size.height * 0.62f
    val stroke = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round)
    for (i in 0 until 2) {
        val path = Path().apply {
            moveTo(xs[i], y)
            quadraticTo(xs[i] + gap / 2f, y - arcH * 2f, xs[i + 1], y)
        }
        drawPath(path, arcColor.copy(alpha = arcColor.alpha * reveal * 0.9f), style = stroke)
    }
    for (i in 0 until 3) {
        val landed = phase >= i.toFloat() && i > 0
        drawCircle(if (landed) landedColor else nodeColor, nodeR, Offset(xs[i], y))
    }
    // The dot follows the parabola of its current hop.
    val seg = phase.toInt().coerceIn(0, 1)
    val t = (phase - seg).coerceIn(0f, 1f)
    val x0 = xs[seg]
    val x = x0 + gap * t
    val lift = 4f * t * (1f - t) // 0 at the ends, 1 in the middle
    val dy = arcH * lift
    drawCircle(dotColor, dotR, Offset(x, y - dy))
}

/** The Hop loader: a dot hopping across three nodes. Used instead of spinners. */
@Composable
fun HopLoader(modifier: Modifier = Modifier, width: Dp = 56.dp) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val phase = if (reduced) {
        1f
    } else {
        val transition = rememberInfiniteTransition(label = "loader")
        val p by transition.animateFloat(
            initialValue = 0f,
            targetValue = 2f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
            label = "phase",
        )
        p
    }
    Canvas(modifier.size(width = width, height = width * 0.42f).testTag("hop-loader")) {
        drawHopNodes(if (reduced) 1f else easeHop(phase), 1f, c.tertiary, c.hairline, c.accent, c.text)
    }
}

/** Ease each hop separately so the dot lands softly. */
private fun easeHop(phase: Float): Float {
    val seg = phase.toInt().coerceIn(0, 1)
    val t = (phase - seg).coerceIn(0f, 1f)
    return seg + FastOutSlowInEasing.transform(t)
}

@Composable
fun CenteredLoader(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { HopLoader() }
}

/**
 * Pull to refresh with Hop's own indicator: a small disc slides down from the top edge over the
 * content as you pull, its arcs drawing in; on release it rests below the edge and the dot hops
 * node to node until the refresh ends, then it slides back up.
 *
 * The content itself never moves. It used to slide down with the pull, opening an empty band above
 * the list with only a faint, fading glyph in it, which read as the list being dragged into blank
 * space. Pulled state is read only in layer and draw blocks, so a pull doesn't recompose the list
 * on every frame.
 */
@Composable
fun HopRefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = HopTheme.colors
    val state = rememberPullToRefreshState()
    val haptics = rememberHaptics()
    val reduced = HopTheme.reducedMotion
    LaunchedEffect(state) {
        snapshotFlow { state.distanceFraction >= 1f }
            .distinctUntilChanged()
            .filter { it }
            .collect { haptics.threshold() }
    }
    // Runs only while refreshing, so an idle feed draws no frames.
    val spin = remember { Animatable(0f) }
    LaunchedEffect(refreshing, reduced) {
        if (refreshing && !reduced) {
            while (true) {
                spin.snapTo(0f)
                spin.animateTo(2f, tween(900, easing = LinearEasing))
            }
        } else {
            spin.snapTo(0f)
        }
    }
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        state = state,
        // The disc starts above the top edge: keep it from drawing over the tabs. The page colour
        // is painted here too, so a pull or an overscroll at the top of a list never shows whatever
        // is behind it (the window, black on a dark phone).
        modifier = modifier.clipToBounds().background(c.background),
        indicator = {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .pullToRefreshIndicator(
                        state = state,
                        isRefreshing = refreshing,
                        containerColor = c.surface,
                        threshold = PullToRefreshDefaults.PositionalThreshold,
                    )
                    // In dark mode the disc (surface on the near-black page) and its shadow barely show:
                    // a hairline ring keeps it visible from the first pixel of the pull.
                    .border(1.dp, c.hairline, PullToRefreshDefaults.shape)
                    .testTag("hop-refresh"),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(width = 26.dp, height = 12.dp)) {
                    val pull = state.distanceFraction.coerceIn(0f, 1f)
                    // Never a blank disc: the nodes show faintly as soon as the pull starts.
                    val shown = if (refreshing) 1f else if (pull > 0f) pull.coerceAtLeast(0.35f) else 0f
                    val phase = when {
                        refreshing && !reduced -> easeHop(spin.value)
                        refreshing -> 1f
                        else -> (pull - 0.2f).coerceIn(0f, 0.8f) / 0.8f * 0.5f
                    }
                    drawHopNodes(phase, shown, c.tertiary, c.tertiary, c.accent, c.text)
                }
            }
        },
        content = content,
    )
}

/**
 * The hop: a dot leaves your avatar and travels in two arcs, to a friend (1 hop)
 * and on to their friends (2 hops). Each node fills as the dot lands. Plays once
 * and fades away. Used on a freshly sent post.
 */
@Composable
fun HopTrail(
    modifier: Modifier = Modifier,
    onFinished: () -> Unit = {},
) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val phase = remember { Animatable(0f) }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (reduced) {
            phase.snapTo(2f)
            fade.snapTo(1f)
            kotlinx.coroutines.delay(900)
        } else {
            fade.animateTo(1f, tween(120))
            phase.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
            phase.animateTo(2f, tween(380, easing = FastOutSlowInEasing))
            kotlinx.coroutines.delay(500)
        }
        fade.animateTo(0f, tween(if (reduced) 0 else 300))
        onFinished()
    }
    Canvas(modifier.height(26.dp).graphicsLayer { alpha = fade.value }.testTag("hop-trail")) {
        drawHopNodes(phase.value, 1f, c.hairline, c.hairline, c.accent, c.accent)
    }
}

