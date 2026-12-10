/*
 * Adapted from BitChord:
 *   app/src/main/java/com/music/bitchord/ui/player/PlayerSheetMotion.kt (the player's slide: a
 *     critically damped spring of stiffness 195, settled within half a pixel; a release decided
 *     by a flick of 400 dp/s or by where the finger left it, with the whole pull's speed as a
 *     fallback for a flick whose last event carried none),
 *   sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerDrawer.kt (a drawer
 *     moves once dragged a quarter of the way, and a list's overscroll at its top moves it:
 *     here, between the split and the full player),
 * Copyright BitChord contributors. Licensed under the GNU GPL v3 (GPL-3.0); Hop is
 * GPL-3.0-or-later. https://github.com/kushagrasinghx/BitChord
 *
 * Only the motion is BitChord's: the look is Hop's (its surface, hairlines and type; no frost).
 */
package social.hop.ui.jam

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import social.hop.ui.theme.HopTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** BitChord's numbers for moving the player and its drawers. */
object JamSheetMotion {
    /** Critically damped, about 0.45 s of response: leaves briskly, then settles slowly into place. */
    const val SLIDE_STIFFNESS = 195f

    /** Close enough to stop, in pixels, rather than a spring's whole long tail. */
    const val SETTLED_PX = 0.5f

    /** How fast a release has to be to be a flick. */
    val FLING_VELOCITY: Dp = 400.dp

    /** How much of its own height a drawer has to be dragged before letting go dismisses it. */
    const val DISMISS_DRAG_FRACTION = 0.25f


    fun slide() = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = SLIDE_STIFFNESS, visibilityThreshold = SETTLED_PX)

    /**
     * Whether a player let go [held] px below open (of [travel]) at [velocity] px/s (down is
     * positive) goes down to the mini-player: a flick decides on its own, either way; otherwise
     * it is where the finger left it.
     */
    fun closes(held: Float, travel: Float, velocity: Float, flingVelocity: Float): Boolean =
        if (abs(velocity) >= flingVelocity) velocity > 0f else held >= travel / 2f

    /**
     * Where the player settles let go at [at] (0 split, 1 full) having started at [from], at
     * [velocity] px/s (down, towards full, positive): a flick goes its way; otherwise it moves
     * once dragged a quarter of the way ([DISMISS_DRAG_FRACTION]), as BitChord's drawers do.
     */
    fun splitSettles(from: Float, at: Float, velocity: Float, flingVelocity: Float): Float = when {
        velocity >= flingVelocity -> 1f
        velocity <= -flingVelocity -> 0f
        from < 0.5f -> if (at >= DISMISS_DRAG_FRACTION) 1f else 0f
        else -> if (at <= 1f - DISMISS_DRAG_FRACTION) 0f else 1f
    }

    /** The split's move: the slide spring, on a 0..1 scale. */
    fun splitSpring() = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = SLIDE_STIFFNESS, visibilityThreshold = 0.001f)
}

/**
 * Where the full player stands while it is being moved: [held] px below fully open (0 open,
 * [travel] gone). Opened with [open], pulled with [drag] / [release], closed with [close]. The
 * Jam screen is laid out at that offset (layout, not a graphics layer, so the video laid over it
 * follows).
 */
@Stable
class JamPlayerMotion(private val scope: CoroutineScope, private val reduced: () -> Boolean) {
    /** Px below open; anything past [travel] means "not up" (before the first open, after a close). */
    private val anim = Animatable(GONE)
    private var settle: Job? = null
    /** Where the finger has taken it (deltas of one frame add up before the animatable catches up). */
    private var dragAt = 0f

    var travel by mutableFloatStateOf(0f)
    var flingVelocity = 1f

    /** How far below fully open the player is, in px. */
    val held: Float get() = anim.value.coerceAtMost(travel)

    // When the current pull started and where, for a flick whose release came with no speed.
    private var pullStartNanos = 0L
    private var pullStartAt = 0f

    /** Slides up from where it is (from below the screen when it isn't up). */
    suspend fun open() {
        settle?.cancel()
        if (anim.value > travel) anim.snapTo(travel)
        slide(0f, 0f)
    }

    /** Slides down out of sight; true once it got there (not interrupted). */
    suspend fun close(velocity: Float = 0f): Boolean {
        settle?.cancel()
        if (anim.value >= travel) return true
        slide(travel, velocity)
        val done = anim.value >= travel - JamSheetMotion.SETTLED_PX
        if (done) anim.snapTo(GONE)
        return done
    }

    fun dragStart() {
        settle?.cancel()
        dragAt = held
        pullStartNanos = System.nanoTime()
        pullStartAt = dragAt
    }

    fun drag(delta: Float) {
        dragAt = (dragAt + delta).coerceIn(0f, travel)
        val to = dragAt
        scope.launch { anim.snapTo(to) }
    }

    /** The finger lifted at [velocity] px/s: back up, or down to the mini-player ([onClosed]). */
    fun release(velocity: Float, onClosed: () -> Unit) {
        val seconds = (System.nanoTime() - pullStartNanos) / 1e9f
        val average = if (seconds > 0f) (dragAt - pullStartAt) / seconds else 0f
        // A short, fast swipe can lift with no speed on its last event at all.
        val speed = if (abs(average) > abs(velocity)) average else velocity
        val down = JamSheetMotion.closes(dragAt, travel, speed, flingVelocity)
        settle?.cancel()
        settle = scope.launch {
            anim.snapTo(dragAt)
            if (down) {
                if (close(speed.coerceAtLeast(0f))) onClosed()
            } else {
                slide(0f, speed)
            }
        }
    }

    private suspend fun slide(to: Float, velocity: Float) {
        if (reduced()) {
            anim.snapTo(to)
            return
        }
        // Critically damped never bounces from rest, but thrown hard it can pass its target once.
        anim.updateBounds(lowerBound = 0f)
        anim.animateTo(to, JamSheetMotion.slide(), initialVelocity = velocity)
        anim.updateBounds(lowerBound = null)
    }

    private companion object {
        const val GONE = 1e7f
    }
}

@Composable
fun rememberJamPlayerMotion(): JamPlayerMotion {
    val scope = rememberCoroutineScope()
    val reduced = androidx.compose.runtime.rememberUpdatedState(HopTheme.reducedMotion)
    val m = remember { JamPlayerMotion(scope) { reduced.value } }
    m.flingVelocity = with(LocalDensity.current) { JamSheetMotion.FLING_VELOCITY.toPx() }
    return m
}

/** The three panes under the player ([social.hop.jam.JamPanel]). */
typealias JamSheet = social.hop.jam.JamPanel

/**
 * Where the Jam player stands between its split (0: player on top, Up next and Chat filling the
 * rest) and its full form (1: the big player over a peek bar). The lower area is dragged through
 * [span] px between the two; let go, it settles by [JamSheetMotion.splitSettles] with the slide
 * spring. [nested] lets a list in the lower area hand over its pull-down at the top.
 */
@Stable
class JamSplitMotion(
    private val scope: CoroutineScope,
    private val reduced: () -> Boolean,
    initial: Float,
    private val onSettled: (full: Boolean) -> Unit,
) {
    private val anim = Animatable(initial)
    private var settle: Job? = null
    private var dragAt = initial
    private var startAt = initial
    private var pullStartNanos = 0L

    var span by mutableFloatStateOf(1f)
    var flingVelocity = 1f

    /** 0 split, 1 full. */
    val t: Float get() = anim.value.coerceIn(0f, 1f)

    fun dragStart() {
        settle?.cancel()
        dragAt = t
        startAt = dragAt
        pullStartNanos = System.nanoTime()
    }

    /** The finger moved [dy] px (down is towards full). */
    fun drag(dy: Float) {
        dragAt = (dragAt + dy / span).coerceIn(0f, 1f)
        val to = dragAt
        scope.launch { anim.snapTo(to) }
    }

    /** Let go at [velocity] px/s (down positive). */
    fun release(velocity: Float) {
        val seconds = (System.nanoTime() - pullStartNanos) / 1e9f
        val average = if (seconds > 0f) (dragAt - startAt) * span / seconds else 0f
        val speed = if (abs(average) > abs(velocity)) average else velocity
        to(JamSheetMotion.splitSettles(startAt, dragAt, speed, flingVelocity) >= 1f, speed / span)
    }

    fun to(full: Boolean, velocity: Float = 0f) {
        settle?.cancel()
        val target = if (full) 1f else 0f
        onSettled(full)
        settle = scope.launch {
            if (reduced()) anim.snapTo(target) else anim.animateTo(target, JamSheetMotion.splitSpring(), initialVelocity = velocity)
            dragAt = target
        }
    }

    val nested = object : NestedScrollConnection {
        private var dragging = false

        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            // Mid-move, the lower area takes the whole pull until it settles.
            if (source != NestedScrollSource.UserInput || !dragging) return Offset.Zero
            drag(available.y)
            return Offset(0f, available.y)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // A list at its top pulled further down: fold the lower area towards the peek bar.
            if (source != NestedScrollSource.UserInput || available.y <= 0f || t >= 1f) return Offset.Zero
            if (!dragging) { dragging = true; dragStart() }
            drag(available.y)
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (!dragging) return Velocity.Zero
            dragging = false
            release(available.y)
            return available
        }
    }
}

@Composable
fun rememberJamSplitMotion(full: Boolean, onSettled: (Boolean) -> Unit): JamSplitMotion {
    val scope = rememberCoroutineScope()
    val reduced = rememberUpdatedState(HopTheme.reducedMotion)
    val settled = rememberUpdatedState(onSettled)
    val m = remember { JamSplitMotion(scope, { reduced.value }, if (full) 1f else 0f) { settled.value(it) } }
    m.flingVelocity = with(LocalDensity.current) { JamSheetMotion.FLING_VELOCITY.toPx() }
    return m
}
