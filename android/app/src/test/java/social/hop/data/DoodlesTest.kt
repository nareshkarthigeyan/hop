package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind

/** chat lane (#109): live canvas strokes merge the same on every phone; the editor's undo. */
class DoodlesTest {
    private var seq = 0L
    private fun rec(author: String, kind: Int, data: String) = ChatApp(author, false, ++seq, seq, kind, data)
    private val card = rec("ana", ChatAppKind.CANVAS, LiveCanvas.card())
    private fun pts(vararg xy: Float) = xy.toList().chunked(2).map { it[0] to it[1] }
    private val pen = Stroke(emptyList(), 0xFF2F7DF6, 0.014f)

    @Test
    fun piecesJoinIntoOneStroke() {
        val all = pts(0.1f, 0.1f, 0.2f, 0.2f, 0.3f, 0.3f, 0.4f, 0.4f)
        val apps = listOf(
            card,
            rec("ben", ChatAppKind.STROKES, LiveCanvas.piece("s1", 1, pen, all.subList(1, 4))),
            rec("ben", ChatAppKind.STROKES, LiveCanvas.piece("s1", 0, pen, all.subList(0, 2))), // arrives late
        )
        val s = LiveCanvas.resolve("ana", apps)!!.single()
        assertEquals(4, s.points.size)
        assertEquals(0.1f, s.points[0].first, 0.0001f)
        assertEquals(0.4f, s.points[3].second, 0.0001f)
        assertEquals("ben", s.author)
        assertEquals(0.014f, s.width, 0.0001f)
    }

    @Test
    fun splittingKeepsTheLineJoined() {
        val many = (0 until 500).map { it / 500f to 0.5f }
        val pieces = LiveCanvas.split(many, 240)
        assertTrue(pieces.all { it.size <= 240 })
        for (i in 1 until pieces.size) assertEquals(pieces[i - 1].last(), pieces[i].first())
        val apps = listOf(card) + pieces.mapIndexed { i, p -> rec("ben", ChatAppKind.STROKES, LiveCanvas.piece("x", i, pen, p)) }
        assertEquals(500, LiveCanvas.resolve("ana", apps)!!.single().points.size)
        assertEquals(1, LiveCanvas.split(many.take(10)).size)
    }

    @Test
    fun onlyTheCreatorWipesAndPeopleUndoTheirOwn() {
        val line = pts(0f, 0f, 1f, 1f)
        val base = listOf(
            card,
            rec("ben", ChatAppKind.STROKES, LiveCanvas.piece("b", 0, pen, line)),
            rec("cy", ChatAppKind.STROKES, LiveCanvas.piece("c", 0, pen, line)),
        )
        assertEquals(2, LiveCanvas.resolve("ana", base + rec("ben", ChatAppKind.STROKES, LiveCanvas.clear()))!!.size)
        assertEquals(0, LiveCanvas.resolve("ana", base + rec("ana", ChatAppKind.STROKES, LiveCanvas.clear()))!!.size)
        assertEquals(listOf("c"), LiveCanvas.resolve("ana", base + rec("ben", ChatAppKind.STROKES, LiveCanvas.undo("b")))!!.map { it.id })
        assertEquals(2, LiveCanvas.resolve("ana", base + rec("ben", ChatAppKind.STROKES, LiveCanvas.undo("c")))!!.size)
        // Strokes after a wipe stay.
        val after = base + rec("ana", ChatAppKind.STROKES, LiveCanvas.clear()) + rec("cy", ChatAppKind.STROKES, LiveCanvas.piece("d", 0, pen, line))
        assertEquals(listOf("d"), LiveCanvas.resolve("ana", after)!!.map { it.id })
    }

    @Test
    fun badPiecesAreIgnored() {
        val apps = listOf(
            card,
            rec("ben", ChatAppKind.STROKES, """{"id":"a","i":0,"c":1,"w":140,"p":[1,2,3]}"""), // odd
            rec("ben", ChatAppKind.STROKES, """{"id":"b","i":0,"c":1,"w":140,"p":[1,2,99999,3]}"""), // outside
            rec("ben", ChatAppKind.STROKES, """{"id":"c","i":0,"c":1,"w":0,"p":[1,2,3,4]}"""), // no width
            rec("ben", ChatAppKind.STROKES, """{"id":"","i":0,"c":1,"w":140,"p":[1,2,3,4]}"""),
            rec("ben", ChatAppKind.STROKES, "nope"),
            rec("ben", ChatAppKind.STROKES, """{"id":"ok","i":0,"c":1,"w":140,"p":[1,2,3,4]}"""),
        )
        assertEquals(listOf("ok"), LiveCanvas.resolve("ana", apps)!!.map { it.id })
        assertNull(LiveCanvas.resolve("ben", apps))
    }

    @Test
    fun undoInTheEditor() {
        val h = DoodleHistory()
        assertFalse(h.undo())
        h.add(pen.copy(points = pts(0.1f, 0.1f)))
        h.add(DoodleMark("🔥", 0.5f, 0.5f, 0.1f, 0xFF000000))
        h.add(DoodleMark("  ", 0.5f, 0.5f, 0.1f, 0xFF000000)) // blank: not added
        h.add(pen.copy(points = emptyList())) // empty: not added
        assertEquals(2, h.size)
        assertTrue(h.undo())
        assertEquals(0, h.marks.size)
        assertEquals(1, h.strokes.size)
    }
}
