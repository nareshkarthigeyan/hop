package social.hop.ui.discover.graph

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.min

/**
 * The live graph: layout, camera, selection and the animations between them.
 * Kept in the screen's ViewModel, so the graph is as the user left it when they
 * come back from a profile. The screen's frame loop calls [onFrame] while
 * [running]; the canvas redraws whenever [frame] changes. Nothing here
 * recomposes per frame.
 */
@Stable
class GraphController(val layout: ForceLayout) {
    val camera = GraphCamera()

    /** Bumped on every visible change; the canvas reads it to redraw. */
    var frame by mutableLongStateOf(0L)
        private set

    /** Whether the frame loop should keep going. */
    var running by mutableStateOf(true)
        private set

    /** The tapped node, or -1. */
    var selected by mutableIntStateOf(-1)
        private set

    /** The last node that was selected: kept while its highlight fades out. */
    var highlighted: Int = -1
        private set

    /** #96: a route to light up (me → friends → someone) while nobody is selected. */
    var route: GraphRoute = GraphRoute.NONE
        private set

    /** Which of [ForceLayout.graph]'s edges are on [route], by index. */
    var routeEdges: BooleanArray = BooleanArray(0)
        private set

    fun showRoute(r: GraphRoute) {
        route = r
        routeEdges = BooleanArray(layout.graph.edges.size) { layout.graph.edges[it] in r.edges }
        redraw()
    }

    /** Whether the user has moved anything yet: the gesture hint goes once they have. */
    var touched by mutableStateOf(false)
        private set

    var reducedMotion: Boolean = false
        set(value) {
            field = value
            if (value) finishIntro()
        }

    // Canvas geometry, px.
    var centreX = 0f
        private set
    var centreY = 0f
        private set
    var density = 1f
        private set
    private var halfW = 0f
    private var halfH = 0f
    private var homeScale = 1f
    private var placed = false

    // Animation clocks, ns.
    private var lastFrame = -1L
    private var tickDebt = 0L
    private var introStart = -1L
    private var introDone = false
    private var resetStart = -1L
    private var camFrom = floatArrayOf(1f, 0f, 0f)

    private var dragging = -1

    /** Ring order of each node, for staggering the intro. */
    private val introDelayMs: FloatArray = run {
        val g = layout.graph
        var friend = 0
        var outer = 0
        FloatArray(g.size) { i ->
            when (g.nodes[i].ring) {
                Ring.Me -> 0f
                Ring.Friend -> 90f + min(friend++ * 22f, 260f)
                Ring.Outer -> 260f + min(outer++ * 11f, 320f)
            }
        }
    }

    /** Called when the canvas is measured. Fits the graph the first time. */
    fun setViewport(width: Float, height: Float, density: Float, bottomInset: Float) {
        this.density = density
        halfW = width / 2f
        halfH = (height - bottomInset) / 2f
        centreX = halfW
        centreY = halfH
        homeScale = GraphCamera.fitScale(layout.settledExtent(), halfW, halfH, density, 20f * density)
        camera.minScale = min(0.4f, homeScale * 0.7f)
        camera.maxScale = 3f
        if (!placed) {
            placed = true
            camera.set(homeScale, 0f, 0f)
        }
        redraw()
    }

    // ---- frame loop ----------------------------------------------------------

    fun onFrame(now: Long) {
        val dt = if (lastFrame < 0) FRAME_NS else (now - lastFrame).coerceIn(0L, 4 * FRAME_NS)
        lastFrame = now
        if (introStart < 0 && !introDone) introStart = now
        if (pendingReset) {
            pendingReset = false
            resetStart = now
        }

        if (resetStart >= 0) {
            val t = ((now - resetStart) / RESET_NS.toFloat()).coerceIn(0f, 1f)
            val e = easeInOutCubic(t)
            layout.resetProgress(e)
            camera.set(
                lerp(camFrom[0], homeScale, e),
                lerp(camFrom[1], 0f, e),
                lerp(camFrom[2], 0f, e),
            )
            if (t >= 1f) resetStart = -1L
        } else if (!reducedMotion) {
            // Fixed ticks: the same layout at 60 or 120 Hz, about a second to settle.
            tickDebt += dt
            var n = 0
            while (tickDebt >= FRAME_NS && n < 3) {
                layout.tick()
                tickDebt -= FRAME_NS
                n++
            }
            if (n == 3) tickDebt = 0
        }

        if (!introDone && introElapsedMs(now) > introLengthMs()) finishIntro()
        frameNow = now
        redraw()
        running = !introDone || resetStart >= 0 || pendingReset || dragging >= 0 || !layout.isSettled
        if (!running) lastFrame = -1L
    }

    /** The time of the last frame, for the intro. */
    var frameNow: Long = 0L
        private set

    private fun introElapsedMs(now: Long): Float = if (introDone) Float.MAX_VALUE else if (introStart < 0) 0f else (now - introStart) / 1_000_000f

    private fun introLengthMs(): Float = (introDelayMs.maxOrNull() ?: 0f) + INTRO_NODE_MS

    private fun finishIntro() {
        introDone = true
        if (reducedMotion) {
            layout.runToEnd()
            redraw()
        }
    }

    /** How far node [i] has come in on open, 0..1 (before easing). */
    fun intro(i: Int): Float {
        if (introDone) return 1f
        val ms = introElapsedMs(frameNow) - introDelayMs[i]
        return (ms / INTRO_NODE_MS).coerceIn(0f, 1f)
    }

    /** The guide rings draw in with the first friends. */
    fun introRings(): Float = if (introDone) 1f else (introElapsedMs(frameNow) / 600f).coerceIn(0f, 1f)

    fun redraw() {
        frame++
    }

    private fun wake() {
        running = true
    }

    // ---- gestures ----------------------------------------------------------------

    fun hit(sx: Float, sy: Float): Int {
        val wx = camera.worldX(sx, centreX, density)
        val wy = camera.worldY(sy, centreY, density)
        // At least a 44dp target, whatever the zoom.
        return layout.nodeAt(wx, wy, slop = (6f / camera.scale).coerceAtLeast(4f))
    }

    fun pan(dx: Float, dy: Float) {
        touched = true
        camera.panBy(dx, dy)
        clampCamera()
        redraw()
    }

    fun zoom(factor: Float, focusX: Float, focusY: Float) {
        touched = true
        camera.zoomBy(factor, focusX, focusY, centreX, centreY)
        clampCamera()
        redraw()
    }

    private fun clampCamera() {
        camera.clampPan(layout.settledExtent(), halfW, halfH, density)
    }

    fun startDrag(i: Int) {
        if (i < 0 || i == PeopleGraph.ME) return
        touched = true
        cancelReset()
        dragging = i
        layout.startDrag(i)
        wake()
    }

    fun dragTo(sx: Float, sy: Float) {
        val i = dragging
        if (i < 0) return
        layout.dragTo(i, camera.worldX(sx, centreX, density), camera.worldY(sy, centreY, density))
        redraw()
    }

    fun endDrag() {
        val i = dragging
        if (i < 0) return
        dragging = -1
        layout.endDrag(i)
        if (reducedMotion) {
            layout.runToEnd()
            redraw()
        }
        wake()
    }

    val isDragging: Boolean get() = dragging >= 0

    fun tap(i: Int): TapResult {
        if (i < 0) {
            select(-1)
            return TapResult.Cleared
        }
        if (i == selected) return TapResult.Open
        select(i)
        return TapResult.Selected
    }

    fun select(i: Int) {
        if (i >= 0) highlighted = i
        selected = i
        redraw()
    }

    // ---- reset -------------------------------------------------------------------

    fun reset() {
        select(-1)
        dragging = -1
        if (reducedMotion) {
            layout.reset()
            camera.set(homeScale, 0f, 0f)
            redraw()
            return
        }
        layout.beginReset()
        camFrom = floatArrayOf(camera.scale, camera.panX, camera.panY)
        // The clock starts on the next frame: the loop may be asleep.
        pendingReset = true
        wake()
    }

    private var pendingReset = false

    private fun cancelReset() {
        if (resetStart >= 0 || pendingReset) {
            resetStart = -1L
            pendingReset = false
        }
    }

    enum class TapResult { Selected, Open, Cleared }

    companion object {
        private const val FRAME_NS = 16_666_667L
        private const val RESET_NS = 560_000_000L
        private const val INTRO_NODE_MS = 620f

        fun easeOutCubic(t: Float): Float {
            val u = 1f - t
            return 1f - u * u * u
        }

        fun easeOutBack(t: Float): Float {
            val c1 = 1.4f
            val c3 = c1 + 1f
            val x = t - 1f
            return 1f + c3 * x * x * x + c1 * x * x
        }

        fun easeInOutCubic(t: Float): Float =
            if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
