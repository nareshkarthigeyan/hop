package social.hop.ui.discover.graph

/**
 * #96: how someone is reached from me in the people graph: the nodes and links to light up, and the friends in
 * between ("Via Maya and Arjun"). A friend is one hop (me → them); a friend of a friend is two (me → each friend we
 * share → them). Someone not in the graph has no route.
 */
data class GraphRoute(
    /** Node indices on the route, me first. */
    val nodes: Set<Int>,
    /** Links on the route, as (a, b) with a < b. */
    val edges: Set<GraphEdge>,
    /** The friends in between, in the graph's order (best connected first). */
    val via: List<Int>,
    /** The person the route leads to, or -1. */
    val target: Int = -1,
) {
    val isEmpty: Boolean get() = nodes.isEmpty()

    companion object {
        val NONE = GraphRoute(emptySet(), emptySet(), emptyList())

        /** Most friends named in "Via …" before it says "and N others". */
        const val MAX_NAMED = 2

        fun to(graph: PeopleGraph, target: String): GraphRoute {
            val t = graph.indexOf(target)
            if (t < 0) return NONE
            fun edge(a: Int, b: Int) = if (a < b) GraphEdge(a, b) else GraphEdge(b, a)
            return when (graph.nodes[t].ring) {
                // Me: no route; the whole graph shows as it is.
                Ring.Me -> NONE
                Ring.Friend -> GraphRoute(setOf(PeopleGraph.ME, t), setOf(edge(PeopleGraph.ME, t)), emptyList(), t)
                Ring.Outer -> {
                    val via = graph.neighbours[t].filter { graph.nodes[it].ring == Ring.Friend }.sorted()
                    if (via.isEmpty()) return NONE
                    GraphRoute(
                        nodes = setOf(PeopleGraph.ME, t) + via,
                        edges = via.flatMap { listOf(edge(PeopleGraph.ME, it), edge(it, t)) }.toSet(),
                        via = via,
                        target = t,
                    )
                }
            }
        }

        /** "Via Maya", "Via Maya and Arjun", "Via Maya, Arjun and 3 others". Null for none. */
        fun viaLine(names: List<String>): String? = when (names.size) {
            0 -> null
            1 -> "Via ${names[0]}"
            2 -> "Via ${names[0]} and ${names[1]}"
            else -> {
                val rest = names.size - MAX_NAMED
                "Via ${names[0]}, ${names[1]} and $rest ${if (rest == 1) "other" else "others"}"
            }
        }
    }
}
