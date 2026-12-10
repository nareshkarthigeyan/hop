package social.hop.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.discover.graph.ForceLayout
import social.hop.ui.discover.graph.GraphCamera
import social.hop.ui.discover.graph.GraphController
import social.hop.ui.discover.graph.PeopleGraph
import social.hop.ui.discover.graph.Ring
import kotlin.math.abs
import kotlin.math.sqrt

class PeopleGraphTest {

    /** A network of [friends] friends; friend k knows the next friend and [perFriend] people of their own, some shared. */
    private fun network(friends: Int, perFriend: Int): PeopleGraph {
        val fs = (0 until friends).map { "f$it" }
        val friendsOf = fs.withIndex().associate { (k, f) ->
            f to (listOf("me", fs[(k + 1) % friends]) + (0 until perFriend).map { "o${(k * perFriend + it) / 2}" })
        }
        return PeopleGraph.build("me", fs, friendsOf)
    }

    // ---- building -------------------------------------------------------------

    @Test
    fun meIsFirstAndAlone_whenThereAreNoFriends() {
        val g = PeopleGraph.build("me", emptyList())
        assertEquals(1, g.size)
        assertEquals(Ring.Me, g.nodes[0].ring)
        assertTrue(g.edges.isEmpty())
    }

    @Test
    fun ringsAndLinks() {
        val g = PeopleGraph.build(
            "me",
            friends = listOf("a", "b"),
            friendsOf = mapOf("a" to listOf("me", "b", "x"), "b" to listOf("me", "a", "x", "y")),
        )
        assertEquals(listOf(Ring.Me, Ring.Friend, Ring.Friend, Ring.Outer, Ring.Outer), g.nodes.map { it.ring })
        // x has two mutual friends, so it comes before y.
        assertEquals(listOf("x", "y"), g.nodes.filter { it.ring == Ring.Outer }.map { it.id })
        val ids = g.edges.map { setOf(g.nodes[it.a].id, g.nodes[it.b].id) }.toSet()
        assertEquals(setOf(setOf("me", "a"), setOf("me", "b"), setOf("a", "b"), setOf("a", "x"), setOf("b", "x"), setOf("b", "y")), ids)
        assertEquals(ids.size, g.edges.size)
    }

    @Test
    fun candidatesFromDiscoverAreMerged_andOnlyLinkToFriendsShown() {
        val g = PeopleGraph.build(
            "me",
            friends = listOf("a"),
            candidates = listOf("z" to listOf("a", "stranger"), "lonely" to emptyList()),
        )
        assertEquals(listOf("me", "a", "z"), g.nodes.map { it.id })
        assertEquals(2, g.edges.size)
    }

    @Test
    fun outerRingIsCapped_preferringMostMutualFriends() {
        val friends = (0 until 5).map { "f$it" }
        // p0 is known by all five friends, p1 by four... the rest by one.
        val friendsOf = friends.withIndex().associate { (k, f) ->
            f to (0 until 60).filter { p -> if (p < 5) k <= 4 - p else p % 5 == k }.map { "p$it" }
        }
        val g = PeopleGraph.build("me", friends, friendsOf, maxOuter = 40)
        val outer = g.nodes.filter { it.ring == Ring.Outer }.map { it.id }
        assertEquals(40, outer.size)
        assertEquals(listOf("p0", "p1", "p2", "p3"), outer.take(4))
    }

    @Test
    fun friendsWhoKnowEachOtherSitTogether() {
        val order = PeopleGraph.orderFriends(
            listOf("a", "b", "c", "d"),
            friendLinks = setOf("a" to "c", "b" to "d"),
            outerVia = emptyMap(),
        )
        val ia = order.indexOf("a")
        val ic = order.indexOf("c")
        assertEquals(1, abs(ia - ic))
    }

    // ---- layout ---------------------------------------------------------------

    @Test
    fun converges_withinAboutASecondOfTicks() {
        val layout = ForceLayout(network(friends = 14, perFriend = 6), seed = 7)
        val ticks = layout.runToEnd()
        assertTrue("took $ticks ticks", ticks in 30..90)
        assertTrue(layout.isSettled)
        assertFalse(layout.tick())
        // Nothing moves once settled.
        val before = layout.x.copyOf()
        repeat(5) { layout.tick() }
        assertArrayEquals(before, layout.x, 0f)
    }

    @Test
    fun settledLayoutHasMeInTheMiddleAndTwoRings() {
        val g = network(friends = 14, perFriend = 6)
        val layout = ForceLayout(g, seed = 7)
        layout.runToEnd()
        assertEquals(0f, layout.x[0], 0f)
        assertEquals(0f, layout.y[0], 0f)
        fun r(i: Int) = sqrt(layout.x[i] * layout.x[i] + layout.y[i] * layout.y[i])
        val friends = g.nodes.indices.filter { g.nodes[it].ring == Ring.Friend }
        val outer = g.nodes.indices.filter { g.nodes[it].ring == Ring.Outer }
        val friendR = friends.map(::r).average()
        val outerR = outer.map(::r).average()
        assertTrue("friends at $friendR, ring ${layout.friendRadius}", abs(friendR - layout.friendRadius) < layout.friendRadius * 0.25)
        assertTrue("outer at $outerR, friends at $friendR", outerR > friendR * 1.3)
    }

    @Test
    fun avatarsDoNotOverlapOnceSettled() {
        val layout = ForceLayout(network(friends = 20, perFriend = 8), seed = 3)
        layout.runToEnd()
        for (i in 0 until layout.size) for (j in i + 1 until layout.size) {
            val dx = layout.x[i] - layout.x[j]
            val dy = layout.y[i] - layout.y[j]
            val d = sqrt(dx * dx + dy * dy)
            val min = (layout.nodeSize[i] + layout.nodeSize[j]) / 2f
            assertTrue("$i and $j overlap: $d < $min", d >= min * 0.9f)
        }
    }

    @Test
    fun sameSeedSameLayout_otherSeedOtherLayout() {
        val g = network(friends = 12, perFriend = 5)
        val a = ForceLayout(g, seed = 42).apply { runToEnd() }
        val b = ForceLayout(g, seed = 42).apply { runToEnd() }
        val c = ForceLayout(g, seed = 43).apply { runToEnd() }
        assertArrayEquals(a.x, b.x, 0f)
        assertArrayEquals(a.y, b.y, 0f)
        assertFalse(a.x.contentEquals(c.x))
    }

    @Test
    fun liveRunEndsExactlyOnTheSettledPositions() {
        val layout = ForceLayout(network(friends = 10, perFriend = 4), seed = 5)
        layout.runToEnd()
        assertArrayEquals(layout.settledX, layout.x, 0f)
        assertArrayEquals(layout.settledY, layout.y, 0f)
    }

    @Test
    fun dragMovesNeighbours_thenResettles_andResetReturnsToSettled() {
        val g = network(friends = 10, perFriend = 4)
        val layout = ForceLayout(g, seed = 9)
        layout.runToEnd()
        val settledX = layout.x.copyOf()
        val settledY = layout.y.copyOf()

        val node = 1
        layout.startDrag(node)
        assertFalse(layout.isSettled)
        repeat(20) { k ->
            layout.dragTo(node, settledX[node] + 8f * k, settledY[node] + 120f)
            layout.tick()
        }
        // The dragged node stays under the finger, and its neighbours were pulled along.
        assertEquals(settledX[node] + 152f, layout.x[node], 0.001f)
        val neighbour = g.neighbours[node].first { it != PeopleGraph.ME }
        assertTrue(abs(layout.x[neighbour] - settledX[neighbour]) + abs(layout.y[neighbour] - settledY[neighbour]) > 1f)

        layout.endDrag(node)
        val ticks = layout.runToEnd()
        assertTrue("re-settled in $ticks", ticks < 400)
        assertTrue(layout.isSettled)

        layout.beginReset()
        layout.resetProgress(0.5f)
        assertTrue(layout.isSettled)
        layout.resetProgress(1f)
        assertArrayEquals(settledX, layout.x, 0f)
        assertArrayEquals(settledY, layout.y, 0f)

        // And a reset straight from the middle of a drag.
        layout.startDrag(3)
        layout.dragTo(3, 999f, 999f)
        layout.tick()
        layout.reset()
        assertTrue(layout.isSettled)
        assertArrayEquals(settledX, layout.x, 0f)
        assertArrayEquals(settledY, layout.y, 0f)
    }

    @Test
    fun meAloneIsAlreadySettledInTheMiddle() {
        val layout = ForceLayout(PeopleGraph.build("me", emptyList()), seed = 1)
        layout.runToEnd()
        assertEquals(0f, layout.x[0], 0f)
        assertEquals(0, layout.nodeAt(10f, 10f))
        assertEquals(-1, layout.nodeAt(200f, 0f))
    }

    @Test
    fun sixtyNodesStayCheap() {
        val g = network(friends = 24, perFriend = 6)
        assertTrue(g.size in 55..70)
        val t0 = System.nanoTime()
        ForceLayout(g, seed = 1).runToEnd()
        val ms = (System.nanoTime() - t0) / 1_000_000
        // Two full runs (the settled copy and the live one): well under a frame's budget per tick.
        assertTrue("took $ms ms", ms < 500)
    }

    @Test
    fun nodeAtPicksTheNearest() {
        val layout = ForceLayout(network(friends = 6, perFriend = 2), seed = 2)
        layout.runToEnd()
        for (i in 0 until layout.size) assertEquals(i, layout.nodeAt(layout.x[i] + 2f, layout.y[i] - 1f))
    }

    // ---- the frame loop -----------------------------------------------------------

    private fun GraphController.runFrames(from: Long, maxFrames: Int = 600): Long {
        var t = from
        var n = 0
        while (running && n < maxFrames) {
            t += 16_666_667L
            onFrame(t)
            n++
        }
        return t
    }

    @Test
    fun frameLoopSettlesInAboutASecond_thenStops() {
        val ctrl = GraphController(ForceLayout(network(friends = 14, perFriend = 6), seed = 7))
        ctrl.setViewport(1080f, 2000f, 2.75f, 0f)
        val end = ctrl.runFrames(0L)
        assertFalse(ctrl.running)
        assertTrue("took ${end / 1_000_000} ms", end in 900_000_000L..1_600_000_000L)
        assertArrayEquals(ctrl.layout.settledX, ctrl.layout.x, 0f)
        for (i in 0 until ctrl.layout.size) assertEquals(1f, ctrl.intro(i), 0f)
    }

    @Test
    fun resetAnimatesCameraAndNodesHome() {
        val ctrl = GraphController(ForceLayout(network(friends = 10, perFriend = 4), seed = 4))
        ctrl.setViewport(1080f, 2000f, 2.75f, 0f)
        var t = ctrl.runFrames(0L)
        val home = ctrl.camera.scale
        ctrl.zoom(1.8f, 100f, 100f)
        ctrl.pan(200f, -150f)
        ctrl.startDrag(2)
        ctrl.dragTo(900f, 1800f)
        t = ctrl.runFrames(t, maxFrames = 10)
        ctrl.endDrag()
        ctrl.tap(3)
        assertEquals(3, ctrl.selected)
        ctrl.reset()
        assertEquals(-1, ctrl.selected)
        assertTrue(ctrl.running)
        ctrl.runFrames(t)
        assertFalse(ctrl.running)
        assertEquals(home, ctrl.camera.scale, 0.0001f)
        assertEquals(0f, ctrl.camera.panX, 0.0001f)
        assertEquals(0f, ctrl.camera.panY, 0.0001f)
        assertArrayEquals(ctrl.layout.settledX, ctrl.layout.x, 0f)
        assertArrayEquals(ctrl.layout.settledY, ctrl.layout.y, 0f)
    }

    @Test
    fun reducedMotionJumpsStraightToTheEnd() {
        val ctrl = GraphController(ForceLayout(network(friends = 10, perFriend = 4), seed = 4))
        ctrl.reducedMotion = true
        ctrl.setViewport(1080f, 2000f, 2.75f, 0f)
        assertTrue(ctrl.layout.isSettled)
        assertArrayEquals(ctrl.layout.settledX, ctrl.layout.x, 0f)
        ctrl.onFrame(16_666_667L)
        assertFalse(ctrl.running)
        assertEquals(1f, ctrl.intro(5), 0f)
        // A drag lands at once on release, with no settling to watch.
        ctrl.startDrag(1)
        ctrl.dragTo(10f, 10f)
        ctrl.endDrag()
        assertTrue(ctrl.layout.isSettled)
    }

    @Test
    fun tapSelectsThenOpens_andEmptySpaceClears() {
        val ctrl = GraphController(ForceLayout(network(friends = 4, perFriend = 2), seed = 1))
        assertEquals(GraphController.TapResult.Selected, ctrl.tap(2))
        assertEquals(GraphController.TapResult.Open, ctrl.tap(2))
        assertEquals(GraphController.TapResult.Selected, ctrl.tap(1))
        assertEquals(GraphController.TapResult.Cleared, ctrl.tap(-1))
        assertEquals(-1, ctrl.selected)
    }

    // ---- camera ---------------------------------------------------------------

    @Test
    fun zoomKeepsTheFocusPointStill_andRespectsLimits() {
        val cam = GraphCamera()
        val density = 2f
        val wx = cam.worldX(700f, 500f, density)
        val wy = cam.worldY(300f, 800f, density)
        cam.zoomBy(1.7f, 700f, 300f, 500f, 800f)
        assertEquals(700f, cam.screenX(wx, 500f, density), 0.01f)
        assertEquals(300f, cam.screenY(wy, 800f, density), 0.01f)
        cam.zoomBy(100f, 0f, 0f, 500f, 800f)
        assertEquals(cam.maxScale, cam.scale, 0f)
        cam.zoomBy(0.0001f, 0f, 0f, 500f, 800f)
        assertEquals(cam.minScale, cam.scale, 0f)
    }

    @Test
    fun panIsClampedSoTheGraphStaysInView() {
        val cam = GraphCamera()
        cam.panBy(10_000f, -10_000f)
        cam.clampPan(extentDp = 100f, halfWidth = 500f, halfHeight = 900f, density = 2f)
        assertEquals(450f, cam.panX, 0.01f)
        assertEquals(-650f, cam.panY, 0.01f)
    }

    @Test
    fun fitScaleFitsTheGraph() {
        assertEquals(1.2f, GraphCamera.fitScale(50f, 540f, 1000f, 2.75f, 40f), 0f)
        val s = GraphCamera.fitScale(400f, 540f, 1000f, 2.75f, 40f)
        assertEquals((540f - 40f) / (400f * 2.75f), s, 0.0001f)
    }
}
