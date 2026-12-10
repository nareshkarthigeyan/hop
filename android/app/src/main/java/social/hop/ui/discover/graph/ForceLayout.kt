package social.hop.ui.discover.graph

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A small force-directed layout for a [PeopleGraph], in the style of d3-force:
 * spring edges, repulsion between every pair, a pull towards each node's ring and
 * a collision push so avatars never overlap. "Me" is pinned at the origin.
 *
 * World units are dp. The simulation cools: each tick scales the forces by
 * [alpha], which decays towards [alphaTarget]; once it falls below
 * [Params.alphaMin] the layout is settled and [tick] does nothing. Ticks are
 * discrete (no time step), so the same graph and seed always give the same
 * positions, whatever the frame rate.
 *
 * Not thread-safe: drive it from one thread (the UI's frame loop).
 */
class ForceLayout(val graph: PeopleGraph, val seed: Long, val params: Params = Params()) {

    data class Params(
        /** Node sizes (side of the avatar), dp. */
        val meSize: Float = 58f,
        val friendSize: Float = 42f,
        val outerSize: Float = 34f,
        /** Space between neighbouring avatars along a ring, dp. */
        val ringGap: Float = 18f,
        /** Smallest radius of the friend ring, and the smallest gap between the rings, dp. */
        val minFriendRadius: Float = 118f,
        val minRingGap: Float = 104f,
        /** Ticks from a cold start to settled: about a second at 60 fps. */
        val settleTicks: Int = 64,
        val alphaMin: Float = 0.001f,
        val velocityDecay: Float = 0.42f,
        val repulsion: Float = 150f,
        val linkStrength: Float = 0.06f,
        val radialStrength: Float = 0.45f,
        val collideStrength: Float = 0.7f,
        /** Alpha kept up while a node is dragged, so the others follow. */
        val dragAlpha: Float = 0.3f,
    )

    val size: Int = graph.size
    val friendRadius: Float
    val outerRadius: Float

    /** Avatar side per node, dp. */
    val nodeSize: FloatArray = FloatArray(size) { i ->
        when (graph.nodes[i].ring) {
            Ring.Me -> params.meSize
            Ring.Friend -> params.friendSize
            Ring.Outer -> params.outerSize
        }
    }

    private val target = FloatArray(size)
    private val linkLength: FloatArray
    private val linkBias: FloatArray
    private val linkWeight: FloatArray
    private val alphaDecay: Float = 1f - params.alphaMin.toDouble().pow(1.0 / params.settleTicks).toFloat()

    private val initialX = FloatArray(size)
    private val initialY = FloatArray(size)

    /** The live positions, dp from the centre. Read by the renderer every frame. */
    val x = FloatArray(size)
    val y = FloatArray(size)
    private val vx = FloatArray(size)
    private val vy = FloatArray(size)
    private val pinned = BooleanArray(size)

    var alpha: Float = 1f
        private set
    var alphaTarget: Float = 0f
        private set

    /** Ticks run since the last cold start, for tests and tuning. */
    var ticks: Int = 0
        private set

    init {
        val perFriend = params.friendSize + params.ringGap
        val perOuter = params.outerSize + params.ringGap
        friendRadius = max(params.minFriendRadius, graph.friendCount * perFriend / (2f * PI.toFloat()))
        outerRadius = max(friendRadius + params.minRingGap, graph.outerCount * perOuter / (2f * PI.toFloat()))
        for (i in 0 until size) {
            target[i] = when (graph.nodes[i].ring) {
                Ring.Me -> 0f
                Ring.Friend -> friendRadius
                Ring.Outer -> outerRadius
            }
        }
        val degree = IntArray(size)
        for (e in graph.edges) {
            degree[e.a]++
            degree[e.b]++
        }
        linkLength = FloatArray(graph.edges.size)
        linkBias = FloatArray(graph.edges.size)
        linkWeight = FloatArray(graph.edges.size)
        graph.edges.forEachIndexed { k, e ->
            val ra = graph.nodes[e.a].ring
            val rb = graph.nodes[e.b].ring
            linkLength[k] = when {
                ra == Ring.Me || rb == Ring.Me -> friendRadius
                ra == Ring.Friend && rb == Ring.Friend -> friendRadius * 0.6f
                else -> outerRadius - friendRadius
            }
            // Friends who know each other lean together, but the ring keeps its shape.
            linkWeight[k] = if (ra == Ring.Friend && rb == Ring.Friend) 0.35f else 1f
            linkBias[k] = degree[e.a].toFloat() / (degree[e.a] + degree[e.b]).coerceAtLeast(1)
        }
        place()
        x.indices.forEach { i ->
            initialX[i] = x[i]
            initialY[i] = y[i]
        }
        pinned[PeopleGraph.ME] = size > 0
    }

    /** The settled positions from a cold start: where [reset] returns to. */
    val settledX: FloatArray
    val settledY: FloatArray

    init {
        val copy = Sim()
        copy.runToEnd()
        settledX = copy.sx
        settledY = copy.sy
    }

    val isSettled: Boolean get() = alpha < params.alphaMin && alphaTarget == 0f

    /** One step of the simulation. Returns whether anything may still move. */
    fun tick(): Boolean {
        if (isSettled) return false
        step(x, y, vx, vy)
        ticks++
        if (isSettled) {
            vx.fill(0f)
            vy.fill(0f)
        }
        return !isSettled
    }

    /** Runs to the end at once: for reduced motion and tests. Returns the ticks it took. */
    fun runToEnd(maxTicks: Int = 2000): Int {
        var n = 0
        while (n < maxTicks && tick()) n++
        return n
    }

    // ---- dragging --------------------------------------------------------------

    fun startDrag(i: Int) {
        if (i !in 0 until size) return
        pinned[i] = true
        vx[i] = 0f
        vy[i] = 0f
        alphaTarget = params.dragAlpha
        if (alpha < params.dragAlpha) alpha = params.dragAlpha
    }

    fun dragTo(i: Int, wx: Float, wy: Float) {
        if (i !in 0 until size) return
        x[i] = wx
        y[i] = wy
    }

    /** Lets go of [i]: it rejoins the simulation, which cools down and settles again. */
    fun endDrag(i: Int) {
        if (i !in 0 until size) return
        if (i != PeopleGraph.ME) pinned[i] = false
        alphaTarget = 0f
    }

    // ---- reset -----------------------------------------------------------------

    private var fromX = FloatArray(size)
    private var fromY = FloatArray(size)

    /** Stops the simulation and remembers where everything is, to ease back with [resetProgress]. */
    fun beginReset() {
        fromX = x.copyOf()
        fromY = y.copyOf()
        vx.fill(0f)
        vy.fill(0f)
        for (i in 0 until size) pinned[i] = i == PeopleGraph.ME
        alphaTarget = 0f
        alpha = 0f
    }

    /** Positions part way between where [beginReset] found them (0) and settled (1). */
    fun resetProgress(t: Float) {
        val k = t.coerceIn(0f, 1f)
        if (k >= 1f) {
            settledX.copyInto(x)
            settledY.copyInto(y)
            return
        }
        for (i in 0 until size) {
            x[i] = fromX[i] + (settledX[i] - fromX[i]) * k
            y[i] = fromY[i] + (settledY[i] - fromY[i]) * k
        }
    }

    /** Straight back to the settled layout. */
    fun reset() {
        beginReset()
        resetProgress(1f)
    }

    // ---- queries ---------------------------------------------------------------

    /** The node under ([wx], [wy]), allowing [slop] dp around each avatar; -1 for none. Nearest wins. */
    fun nodeAt(wx: Float, wy: Float, slop: Float = 0f): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until size) {
            val dx = x[i] - wx
            val dy = y[i] - wy
            val d = sqrt(dx * dx + dy * dy)
            val reach = nodeSize[i] / 2f + slop
            if (d <= reach && d < bestD) {
                best = i
                bestD = d
            }
        }
        return best
    }

    /** Distance from the centre to the farthest avatar edge in the settled layout, dp. */
    fun settledExtent(): Float {
        var r = 0f
        for (i in 0 until size) r = max(r, sqrt(settledX[i] * settledX[i] + settledY[i] * settledY[i]) + nodeSize[i] / 2f)
        return r
    }

    // ---- internals -------------------------------------------------------------

    /** Starting positions: friends evenly round their ring, outer people near the friends who connect them. */
    private fun place() {
        val rnd = Random(seed)
        val friends = (0 until size).filter { graph.nodes[it].ring == Ring.Friend }
        val angle = FloatArray(size)
        friends.forEachIndexed { k, i ->
            val a = (2.0 * PI * k / friends.size).toFloat() - (PI / 2).toFloat() + (rnd.nextFloat() - 0.5f) * 0.15f
            angle[i] = a
            val r = friendRadius * (0.95f + rnd.nextFloat() * 0.1f)
            x[i] = cos(a) * r
            y[i] = sin(a) * r
        }
        for (i in 0 until size) {
            if (graph.nodes[i].ring != Ring.Outer) continue
            var sx = 0f
            var sy = 0f
            for (j in graph.neighbours[i]) if (graph.nodes[j].ring == Ring.Friend) {
                sx += cos(angle[j])
                sy += sin(angle[j])
            }
            val a = (if (sx == 0f && sy == 0f) rnd.nextFloat() * 2f * PI.toFloat() else atan2(sy, sx)) + (rnd.nextFloat() - 0.5f) * 0.7f
            val r = outerRadius * (0.92f + rnd.nextFloat() * 0.16f)
            x[i] = cos(a) * r
            y[i] = sin(a) * r
        }
    }

    private fun step(px: FloatArray, py: FloatArray, pvx: FloatArray, pvy: FloatArray) {
        alpha += (alphaTarget - alpha) * alphaDecay
        val a = alpha
        val p = params

        // Springs along the edges.
        graph.edges.forEachIndexed { k, e ->
            var dx = px[e.b] + pvx[e.b] - px[e.a] - pvx[e.a]
            var dy = py[e.b] + pvy[e.b] - py[e.a] - pvy[e.a]
            var l = sqrt(dx * dx + dy * dy)
            if (l < 1e-3f) {
                dx = 1e-3f
                dy = 0f
                l = 1e-3f
            }
            val f = (l - linkLength[k]) / l * a * p.linkStrength * linkWeight[k]
            dx *= f
            dy *= f
            val bias = linkBias[k]
            pvx[e.b] -= dx * bias
            pvy[e.b] -= dy * bias
            pvx[e.a] += dx * (1f - bias)
            pvy[e.a] += dy * (1f - bias)
        }

        // Repulsion and collision between every pair. n is small (under 80), so O(n²) is fine.
        for (i in 0 until size) {
            for (j in i + 1 until size) {
                var dx = px[j] - px[i]
                var dy = py[j] - py[i]
                var l2 = dx * dx + dy * dy
                if (l2 < 1e-4f) {
                    // Two nodes on the same spot: separate them in a fixed direction, so it stays deterministic.
                    dx = ((i * 31 + j * 17) % 7 - 3).toFloat() * 0.01f + 0.01f
                    dy = ((i * 13 + j * 29) % 5 - 2).toFloat() * 0.01f
                    l2 = dx * dx + dy * dy
                }
                val w = p.repulsion * a / max(l2, 100f)
                pvx[i] -= dx * w
                pvy[i] -= dy * w
                pvx[j] += dx * w
                pvy[j] += dy * w

                val minD = (nodeSize[i] + nodeSize[j]) / 2f + p.ringGap * 0.5f
                if (l2 < minD * minD) {
                    val l = sqrt(l2)
                    val push = (minD - l) / l * p.collideStrength * 0.5f
                    pvx[i] -= dx * push
                    pvy[i] -= dy * push
                    pvx[j] += dx * push
                    pvy[j] += dy * push
                }
            }
        }

        // Each ring pulls its people to its radius; this also centres the whole graph.
        for (i in 0 until size) {
            if (i == PeopleGraph.ME) continue
            val r = sqrt(px[i] * px[i] + py[i] * py[i]).coerceAtLeast(1e-3f)
            val k = (target[i] - r) * p.radialStrength * a / r
            pvx[i] += px[i] * k
            pvy[i] += py[i] * k
        }

        val keep = 1f - p.velocityDecay
        for (i in 0 until size) {
            if (pinned[i]) {
                pvx[i] = 0f
                pvy[i] = 0f
                continue
            }
            pvx[i] *= keep
            pvy[i] *= keep
            px[i] += pvx[i]
            py[i] += pvy[i]
        }
    }

    /** A cold-start copy of this layout, run to the end to find the settled positions. */
    private inner class Sim {
        val sx = initialX.copyOf()
        val sy = initialY.copyOf()

        fun runToEnd() {
            val svx = FloatArray(size)
            val svy = FloatArray(size)
            val saveAlpha = alpha
            val saveTarget = alphaTarget
            alpha = 1f
            alphaTarget = 0f
            var n = 0
            while (alpha >= params.alphaMin && n < 2000) {
                step(sx, sy, svx, svy)
                n++
            }
            alpha = saveAlpha
            alphaTarget = saveTarget
        }
    }
}
