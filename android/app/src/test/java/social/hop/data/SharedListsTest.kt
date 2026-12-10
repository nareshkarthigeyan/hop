package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind

/** chat lane (#103): shared lists merge the same on every phone. */
class SharedListsTest {
    private var seq = 0L
    private fun rec(author: String, kind: Int, data: String, ts: Long = ++seq) = ChatApp(author, author == "me", ts, ts, kind, data)
    private fun op(author: String, data: String) = rec(author, ChatAppKind.LIST_OP, data)
    private fun card(vararg items: String) = rec("ana", ChatAppKind.LIST, SharedLists.card("Groceries", items.mapIndexed { i, x -> "i$i" to x }))

    @Test
    fun aCardWithItsOps() {
        val apps = listOf(
            card("Milk", "Eggs"),
            op("ben", SharedLists.add("x1", "Bread", 3.0)),
            op("ben", SharedLists.tick("i0", true)),
            op("ana", SharedLists.edit("i1", "Free-range eggs")),
            op("cy", SharedLists.move("x1", 0.5)),
            op("ana", SharedLists.rename("Weekend shop")),
        )
        val l = SharedLists.resolve("ana", apps)!!
        assertEquals("Weekend shop", l.title)
        assertEquals(listOf("Bread", "Milk", "Free-range eggs"), l.items.map { it.text })
        assertEquals("ben", l.items[1].doneBy)
        assertEquals("ben", l.items[0].addedBy)
        assertEquals("1 of 3 done", l.progress)
    }

    @Test
    fun lastEditWinsAndRemovedStaysRemoved() {
        val apps = listOf(
            card("Milk"),
            op("ben", SharedLists.tick("i0", true)),
            op("cy", SharedLists.tick("i0", false)),
            op("ben", SharedLists.edit("i0", "Oat milk")),
            op("cy", SharedLists.edit("i0", "Soy milk")),
            op("ben", SharedLists.add("x", "Tea", 2.0)),
            op("cy", SharedLists.remove("x")),
            op("ben", SharedLists.tick("x", true)), // after removal: ignored
            op("ben", SharedLists.add("x", "Tea again", 3.0)), // a removed id never comes back
        )
        val l = SharedLists.resolve("ana", apps)!!
        assertEquals(listOf("Soy milk"), l.items.map { it.text })
        assertTrue(!l.items[0].done)
        assertNull(l.items[0].doneBy)
    }

    @Test
    fun badRecordsAreIgnoredOnEveryPhone() {
        val apps = listOf(
            rec("ben", ChatAppKind.LIST, SharedLists.card("Not ana's", emptyList())), // not the card's author
            card("Milk"),
            op("ben", "not json"),
            op("ben", """{"op":"add","id":"y","x":"   ","p":1}"""),
            op("ben", """{"op":"add","id":"y","x":"${"a".repeat(SharedLists.ITEM_MAX + 1)}","p":1}"""),
            op("ben", """{"op":"add","id":"z","x":"No position"}"""),
            op("ben", """{"op":"tick","id":"nope","on":true}"""),
            op("ben", """{"op":"explode","id":"i0"}"""),
            op("ben", SharedLists.add("i0", "Duplicate id", 9.0)),
            op("ben", """{"op":"move","id":"i0","p":"NaN"}"""),
        )
        val l = SharedLists.resolve("ana", apps)!!
        assertEquals("Groceries", l.title)
        assertEquals(listOf("Milk"), l.items.map { it.text })
        assertEquals(1.0, l.items[0].pos, 0.0)
        assertNull(SharedLists.resolve("ana", listOf(op("ana", "{}"))))
    }

    @Test
    fun theListIsCapped() {
        val apps = listOf(card()) + (0 until SharedLists.ITEMS_MAX + 5).map { op("ben", SharedLists.add("n$it", "Item $it", it.toDouble())) }
        assertEquals(SharedLists.ITEMS_MAX, SharedLists.resolve("ana", apps)!!.items.size)
    }

    @Test
    fun orderDoesNotDependOnArrival() {
        // The core and the resolver order records by (ts, author, seq): the same list everywhere.
        val a = listOf(card("Milk", "Eggs"), op("ben", SharedLists.move("i0", 5.0)), op("cy", SharedLists.add("t", "Tea", 1.5)))
        val l = SharedLists.resolve("ana", a)!!
        assertEquals(listOf("Tea", "Eggs", "Milk"), l.items.map { it.text })
    }

    @Test
    fun positionsForMovesAndEnds() {
        assertEquals(1.0, SharedLists.between(null, null), 0.0)
        assertEquals(0.0, SharedLists.between(null, 1.0), 0.0)
        assertEquals(3.0, SharedLists.between(2.0, null), 0.0)
        assertEquals(1.5, SharedLists.between(1.0, 2.0), 0.0)
        val items = listOf(1.0, 2.0, 3.0).mapIndexed { i, p -> ListItem("$i", "$i", p, addedBy = "a") }
        assertEquals(4.0, SharedLists.posForMove(items, 0, 2), 0.0) // first to last
        assertEquals(0.0, SharedLists.posForMove(items, 2, 0), 0.0) // last to first
        assertEquals(1.5, SharedLists.posForMove(items, 2, 1), 0.0) // into the middle
        val ids = (0 until 200).map { SharedLists.newId(java.util.Random(it.toLong())) }.toSet()
        assertEquals(200, ids.size)
        assertTrue(ids.all { it.length == 10 })
    }
}
