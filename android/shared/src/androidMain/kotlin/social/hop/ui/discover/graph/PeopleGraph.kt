package social.hop.ui.discover.graph

/*
 * The people graph as plain data: me in the middle, my friends in a first ring,
 * and their friends (the people I may know) in an outer ring, each linked to the
 * friends who connect us. Built here from plain ids so it can be unit-tested;
 * the screen maps ids back to profiles.
 */

enum class Ring { Me, Friend, Outer }

data class GraphNode(val id: String, val ring: Ring)

/** An undirected link between node indices [a] and [b] (a < b). */
data class GraphEdge(val a: Int, val b: Int)

class PeopleGraph(val nodes: List<GraphNode>, val edges: List<GraphEdge>) {
    val size: Int get() = nodes.size
    val friendCount: Int = nodes.count { it.ring == Ring.Friend }
    val outerCount: Int = nodes.count { it.ring == Ring.Outer }

    /** Neighbour indices for each node. */
    val neighbours: List<IntArray> = run {
        val lists = List(nodes.size) { ArrayList<Int>() }
        for (e in edges) {
            lists[e.a].add(e.b)
            lists[e.b].add(e.a)
        }
        lists.map { it.toIntArray() }
    }

    fun indexOf(id: String): Int = nodes.indexOfFirst { it.id == id }

    companion object {
        /** Index of the "me" node: always first. */
        const val ME = 0

        const val MAX_FRIENDS = 36
        const val MAX_OUTER = 40

        /**
         * @param friends my friends, in the order to prefer when there are too many.
         * @param friendsOf each friend's own friends, where this phone knows them.
         * @param candidates people I may know, best first, each with the friends of mine
         *   who connect us (as the Discover list shows them). Merged with [friendsOf].
         */
        fun build(
            me: String,
            friends: List<String>,
            friendsOf: Map<String, List<String>> = emptyMap(),
            candidates: List<Pair<String, List<String>>> = emptyList(),
            maxFriends: Int = MAX_FRIENDS,
            maxOuter: Int = MAX_OUTER,
        ): PeopleGraph {
            val ring1 = friends.asSequence().filter { it != me }.distinct().take(maxFriends).toList()
            val ring1Set = ring1.toHashSet()

            // Who connects me to each outer person, and in what order they were first suggested.
            val via = LinkedHashMap<String, LinkedHashSet<String>>()
            val rank = HashMap<String, Int>()
            candidates.forEachIndexed { i, (id, through) ->
                if (id == me || id in ring1Set) return@forEachIndexed
                rank.putIfAbsent(id, i)
                val set = via.getOrPut(id) { LinkedHashSet() }
                through.filterTo(set) { it in ring1Set }
            }
            for (f in ring1) {
                for (id in friendsOf[f].orEmpty()) {
                    if (id == me || id in ring1Set) continue
                    via.getOrPut(id) { LinkedHashSet() }.add(f)
                }
            }
            // Most mutual friends first; then the core's own order; then by id, so it is stable.
            val ring2 = via.entries
                .filter { it.value.isNotEmpty() }
                .sortedWith(
                    compareByDescending<Map.Entry<String, Set<String>>> { it.value.size }
                        .thenBy { rank[it.key] ?: Int.MAX_VALUE }
                        .thenBy { it.key },
                )
                .take(maxOuter)
                .map { it.key }

            // Friend-to-friend links, so friends who know each other sit together.
            val friendLinks = HashSet<Pair<String, String>>()
            for (f in ring1) {
                for (g in friendsOf[f].orEmpty()) {
                    if (g != f && g in ring1Set) friendLinks += if (f < g) f to g else g to f
                }
            }

            val orderedFriends = orderFriends(ring1, friendLinks, ring2.associateWith { via.getValue(it) })
            val nodes = ArrayList<GraphNode>(1 + orderedFriends.size + ring2.size)
            nodes += GraphNode(me, Ring.Me)
            orderedFriends.mapTo(nodes) { GraphNode(it, Ring.Friend) }
            ring2.mapTo(nodes) { GraphNode(it, Ring.Outer) }
            val index = HashMap<String, Int>().apply { nodes.forEachIndexed { i, n -> put(n.id, i) } }

            val edges = LinkedHashSet<GraphEdge>()
            fun link(x: Int, y: Int) {
                if (x != y) edges += if (x < y) GraphEdge(x, y) else GraphEdge(y, x)
            }
            for (f in orderedFriends) link(ME, index.getValue(f))
            for ((f, g) in friendLinks.sortedWith(compareBy({ it.first }, { it.second }))) link(index.getValue(f), index.getValue(g))
            for (o in ring2) for (f in via.getValue(o)) link(index.getValue(f), index.getValue(o))
            return PeopleGraph(nodes, edges.toList())
        }

        /**
         * Orders friends around the ring so that friends who know each other, or share
         * people I may know, end up next to each other: fewer edges cross the middle.
         * Greedy: start from the best-connected friend, then always take the unplaced
         * friend with the most in common with the last one placed.
         */
        internal fun orderFriends(
            friends: List<String>,
            friendLinks: Set<Pair<String, String>>,
            outerVia: Map<String, Set<String>>,
        ): List<String> {
            if (friends.size <= 2) return friends
            val idx = friends.withIndex().associate { it.value to it.index }
            val n = friends.size
            val affinity = Array(n) { IntArray(n) }
            for ((a, b) in friendLinks) {
                val i = idx[a] ?: continue
                val j = idx[b] ?: continue
                affinity[i][j] += 2
                affinity[j][i] += 2
            }
            for (through in outerVia.values) {
                val ids = through.mapNotNull { idx[it] }
                for (i in ids) for (j in ids) if (i != j) affinity[i][j] += 1
            }
            val placed = BooleanArray(n)
            val order = ArrayList<Int>(n)
            var current = (0 until n).maxWith(compareBy<Int> { affinity[it].sum() }.thenByDescending { it })
            while (true) {
                placed[current] = true
                order += current
                if (order.size == n) break
                var best = -1
                for (j in 0 until n) {
                    if (placed[j]) continue
                    if (best == -1 || affinity[current][j] > affinity[current][best]) best = j
                }
                current = best
            }
            return order.map { friends[it] }
        }
    }
}
