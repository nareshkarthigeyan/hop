/*
 * Adapted from BitChord:
 *   app/src/main/java/com/music/bitchord/ui/player/PlayerSheetMotion.kt (the player's slide: a
 *     critically damped spring of stiffness 195, settled within half a pixel; a release decided
 *     by a flick of 400 dp/s or by where the finger left it, with the whole pull's speed as a
 *     fallback for a flick whose last event carried none),
 *   sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerDrawer.kt (the drawers:
 *     dismissed past a quarter of their height, a scrim that fades with the drag, a list's
 *     overscroll at its top moving the drawer, slide in 260 ms, out 180 ms),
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

    /** A drawer slides up in this long, and away in [DRAWER_OUT_MS]. */
    const val DRAWER_IN_MS = 260
    const val DRAWER_OUT_MS = 180

    fun slide() = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = SLIDE_STIFFNESS, visibilityThreshold = SETTLED_PX)

    /**
     * Whether a player let go [held] px below open (of [travel]) at [velocity] px/s (down is
     * positive) goes down to the mini-player: a flick decides on its own, either way; otherwise
     * it is where the finger left it.
     */
    fun closes(held: Float, travel: Float, velocity: Float, flingVelocity: Float): Boolean =
        if (abs(velocity) >= flingVelocity) velocity > 0f else held >= travel / 2f

    /**
     * Where a two-step drawer let go [at] px below full height (of [height]; [half] is where it
     * rests at about 60%) at [velocity] px/s settles: 0 (full), [half], or null (put away). A
     * flick moves one step its way; otherwise it is the nearer step, and it goes once dragged a
     * quarter of the half-open drawer's height below half.
     */
    fun drawerDetent(at: Float, half: Float, height: Float, velocity: Float, flingVelocity: Float): Float? = when {
        velocity <= -flingVelocity -> 0f
        velocity >= flingVelocity -> if (at < half - 1f) half else null
        at > half + (height - half) * DISMISS_DRAG_FRACTION -> null
        at < half / 2f -> 0f
        else -> half
    }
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

/** The drawers that pull up over the full player ([social.hop.jam.JamPanel]). */
typealias JamSheet = social.hop.jam.JamPanel

/**
 * A drawer over the full player, in Hop's look: the surface colour, a grab handle, a title row
 * ([title] and [actions]), drag down (or flick) to put it away, and a scrim that fades with the
 * drag. A list inside hands its pull-down at the top to the drawer. Back is the caller's (it
 * sets the open sheet to none). [top]: how far from the top of the screen it may reach.
 */
@Composable
fun JamDrawer(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    top: Dp = 0.dp,
    /** How much of it shows when not [full] (about 60% of the screen). */
    halfHeight: Dp = 0.dp,
    /** Pulled all the way up (to [top]); else it rests at [halfHeight]. */
    full: Boolean = true,
    onFullChange: (Boolean) -> Unit = {},
    tag: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val density = LocalDensity.current
    val fling = with(density) { JamSheetMotion.FLING_VELOCITY.toPx() }
    val scope = rememberCoroutineScope()
    var height by remember { mutableIntStateOf(0) }
    val halfPx = with(density) { halfHeight.toPx() }
    // Where it rests: at full height (0), or with only [halfHeight] of it showing.
    val rest = rememberUpdatedState(if (full) 0f else (height - halfPx).coerceAtLeast(0f))
    // How far below full it stands, in px; it slides up from its own height when it opens.
    val offset = remember { Animatable(0f) }
    var entered by remember { mutableStateOf(false) }
    var dragAt by remember { mutableFloatStateOf(0f) }
    var leaving by remember { mutableStateOf(false) }
    val shown = if (!entered) height.toFloat().coerceAtLeast(1f) else offset.value
    LaunchedEffect(height > 0) {
        if (height > 0 && !entered) {
            offset.snapTo(height.toFloat())
            entered = true
            dragAt = rest.value
            offset.animateTo(rest.value, if (reduced) tween(0) else tween(JamSheetMotion.DRAWER_IN_MS, easing = FastOutSlowInEasing))
        }
    }
    // Full or half from outside (a tap on the handle), or the window changed.
    LaunchedEffect(rest.value) {
        if (entered && !leaving) {
            dragAt = rest.value
            offset.animateTo(rest.value, if (reduced) tween(0) else spring(stiffness = Spring.StiffnessMediumLow))
        }
    }
    fun dismiss() {
        if (leaving) return
        leaving = true
        scope.launch {
            if (height > 0 && entered) {
                offset.animateTo(height.toFloat(), if (reduced) tween(0) else tween(JamSheetMotion.DRAWER_OUT_MS))
            }
            onDismiss()
        }
    }
    fun settle(velocity: Float) {
        if (!entered || leaving) return
        val half = (height - halfPx).coerceAtLeast(0f)
        when (val to = JamSheetMotion.drawerDetent(dragAt, half, height.toFloat(), velocity, fling)) {
            null -> dismiss()
            else -> {
                dragAt = to
                val goesFull = to == 0f && half > 0f
                if (goesFull != full) onFullChange(goesFull)
                scope.launch { offset.animateTo(to, if (reduced) tween(0) else spring(stiffness = Spring.StiffnessMediumLow)) }
            }
        }
    }
    fun pull(delta: Float) {
        if (!entered || leaving) return
        dragAt = (dragAt + delta).coerceAtLeast(0f)
        val to = dragAt
        scope.launch { offset.snapTo(to) }
    }
    // The list's scroll takes the finger first: a pull down past its top moves the drawer, and
    // pushing back up returns it before the list scrolls again. Leftovers stay here.
    val listScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val d = dragAt - rest.value
                if (d <= 0f || available.y >= 0f) return Offset.Zero
                val used = available.y.coerceAtLeast(-d)
                pull(used)
                return Offset(0f, used)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    pull(available.y)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (dragAt == rest.value) return Velocity.Zero
                settle(available.y)
                return available
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
        }
    }
    val fade = if (height > 0) (1f - shown / height).coerceIn(0f, 1f) else 0f
    Box(
        modifier
            .fillMaxSize()
            .background(c.scrim.copy(alpha = c.scrim.alpha * fade))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = ::dismiss)
            .then(if (tag != null) Modifier.testTag("$tag-scrim") else Modifier),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .padding(top = top)
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .onSizeChanged { height = it.height }
                .offset { IntOffset(0, shown.roundToInt()) }
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(c.surface)
                // Taps inside never reach the scrim; drags inside never reach the player.
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {})
                .nestedScroll(listScroll)
                .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        ) {
            // The handle and the title row: dragged, they move the drawer.
            Column(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(height) {
                        val tracker = VelocityTracker()
                        // The drawer moves with the finger: its speed is the sum of the deltas.
                        var acc = 0f
                        detectVerticalDragGestures(
                            onDragStart = { tracker.resetTracking(); acc = 0f; dragAt = offset.value },
                            onDragEnd = { settle(tracker.calculateVelocity().y) },
                            onDragCancel = { settle(0f) },
                        ) { change, delta ->
                            change.consume()
                            acc += delta
                            tracker.addPosition(change.uptimeMillis, Offset(0f, acc))
                            pull(delta)
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 36.dp, height = 4.dp).background(c.hairline, CircleShape))
                Row(
                    Modifier.fillMaxWidth().height(48.dp).padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, style = HopTheme.type.title, color = c.text, modifier = Modifier.weight(1f))
                    actions()
                }
            }
            // Half open, the foot of the content would be under the screen's edge: it stops at
            // the edge instead (so the chat's input stays in reach).
            val lifted = with(density) { shown.coerceIn(0f, rest.value).toDp() }
            Column(Modifier.fillMaxWidth().weight(1f).padding(bottom = lifted)) { content() }
        }
    }
}
