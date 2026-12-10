package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.discover.graph.GraphEdge
import social.hop.ui.discover.graph.GraphRoute
import social.hop.ui.discover.graph.PeopleGraph

/** #96: the way from me to someone in the people graph. */
class GraphRouteTest {
    // me — maya, arjun, theo (friends); maya and arjun both know kenji; theo knows otter; nobody knows rowan.
    private val graph = PeopleGraph.build(
        me = "me",
        friends = listOf("maya", "arjun", "theo"),
        friendsOf = mapOf(
            "maya" to listOf("me", "kenji", "arjun"),
            "arjun" to listOf("me", "kenji", "maya"),
            "theo" to listOf("me", "otter"),
        ),
    )
    private fun i(id: String) = graph.indexOf(id)
    private fun e(a: String, b: String) = if (i(a) < i(b)) GraphEdge(i(a), i(b)) else GraphEdge(i(b), i(a))

    @Test
    fun aFriendIsOneLinkAway() {
        val r = GraphRoute.to(graph, "theo")
        assertEquals(setOf(PeopleGraph.ME, i("theo")), r.nodes)
        assertEquals(setOf(e("me", "theo")), r.edges)
        assertTrue(r.via.isEmpty())
        assertEquals(i("theo"), r.target)
    }

    @Test
    fun aFriendOfAFriendIsReachedThroughEveryFriendWeShare() {
        val r = GraphRoute.to(graph, "kenji")
        assertEquals(setOf(PeopleGraph.ME, i("maya"), i("arjun"), i("kenji")), r.nodes)
        assertEquals(setOf(e("me", "maya"), e("maya", "kenji"), e("me", "arjun"), e("arjun", "kenji")), r.edges)
        assertEquals(setOf("maya", "arjun"), r.via.map { graph.nodes[it].id }.toSet())
        // The friend-to-friend link (maya–arjun) is not on the way.
        assertTrue(e("maya", "arjun") !in r.edges)
        // Every lit link touches the route's nodes only.
        r.edges.forEach { assertTrue(it.a in r.nodes && it.b in r.nodes) }
    }

    @Test
    fun meAndStrangersHaveNoRoute() {
        assertTrue(GraphRoute.to(graph, "me").isEmpty)
        assertTrue(GraphRoute.to(graph, "rowan").isEmpty)
        assertEquals(-1, GraphRoute.NONE.target)
    }

    @Test
    fun viaNamesTwoThenCounts() {
        assertNull(GraphRoute.viaLine(emptyList()))
        assertEquals("Via Maya", GraphRoute.viaLine(listOf("Maya")))
        assertEquals("Via Maya and Arjun", GraphRoute.viaLine(listOf("Maya", "Arjun")))
        assertEquals("Via Maya, Arjun and 1 other", GraphRoute.viaLine(listOf("Maya", "Arjun", "Theo")))
        assertEquals("Via Maya, Arjun and 2 others", GraphRoute.viaLine(listOf("Maya", "Arjun", "Theo", "Ines")))
    }

    @Test
    fun theRouteIsTheSameEveryTime() {
        val again = PeopleGraph.build(
            me = "me",
            friends = listOf("maya", "arjun", "theo"),
            friendsOf = mapOf(
                "maya" to listOf("me", "kenji", "arjun"),
                "arjun" to listOf("me", "kenji", "maya"),
                "theo" to listOf("me", "otter"),
            ),
        )
        assertEquals(GraphRoute.to(graph, "kenji"), GraphRoute.to(again, "kenji"))
    }
}
