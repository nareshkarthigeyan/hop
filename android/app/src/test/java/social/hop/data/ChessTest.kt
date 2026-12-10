package social.hop.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** chat lane (#104): the chess rules against the standard perft counts, and the game over records. */
class ChessTest {
    private fun perft(fen: String, vararg counts: Long) {
        val p = Chess.Position.fromFen(fen)
        counts.forEachIndexed { i, n -> assertEquals("$fen depth ${i + 1}", n, Chess.perft(p, i + 1)) }
    }

    @Test
    fun perftStartPosition() = perft(Chess.START, 20, 400, 8_902, 197_281)

    @Test
    fun perftKiwipete() = perft("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", 48, 2_039, 97_862, 4_085_603)

    @Test
    fun perftEnPassantAndPins() = perft("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", 14, 191, 2_812, 43_238)

    @Test
    fun perftPromotions() = perft("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1", 6, 264, 9_467, 422_333)

    @Test
    fun fenRoundTrips() {
        val f = "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"
        assertEquals(f, Chess.Position.fromFen(f).fen())
    }

    private var ts = 1_000L
    private fun mv(who: String, ply: Int, m: String) = Triple(who, JSONObject().put("m", m).put("ply", ply), ++ts)
    private fun act(who: String, o: JSONObject, at: Long = ++ts) = Triple(who, o, at)
    private fun game(vararg ms: String, perMove: Long = 0): List<Triple<String, JSONObject, Long>> =
        ms.mapIndexed { i, m -> mv(if (i % 2 == 0) "w" else "b", i, m) }

    @Test
    fun scholarsMate() {
        val g = ChessGame.play("w", true, 0, 0, game("e2e4", "e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7"))
        assertEquals(ChessGame.Reason.MATE, g.end!!.reason)
        assertEquals("w", g.end!!.winner)
        assertEquals(listOf("e4", "e5", "Bc4", "Nc6", "Qh5", "Nf6", "Qxf7#"), g.sans)
        assertEquals("b", g.black)
        val pgn = g.pgn("Ana", "Ben", java.time.LocalDate.of(2026, 12, 11))
        assertTrue(pgn.endsWith("1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7# 1-0"))
        assertTrue(pgn.contains("[White \"Ana\"]"))
        assertEquals(listOf(Chess.PAWN), g.captured(-1))
    }

    @Test
    fun illegalOutOfTurnAndWrongPlyAreIgnored() {
        val moves = listOf(
            mv("b", 0, "e7e5"), // black can't start
            mv("w", 0, "e2e5"), // illegal
            mv("w", 1, "e2e4"), // wrong ply
            mv("w", 0, "e2e4"),
            mv("w", 1, "d2d4"), // white twice
            mv("x", 1, "zz"), // junk
            mv("c", 1, "c7c5"), // c takes black
            mv("b", 2, "g1f3"), // b isn't playing
        )
        val g = ChessGame.play("w", true, 0, 0, moves)
        assertEquals(listOf("e4", "c5"), g.sans)
        assertEquals("c", g.black)
        assertTrue(g.canMove("w"))
        assertFalse(g.canMove("b"))
    }

    @Test
    fun creatorAsBlackWaitsForWhite() {
        val g = ChessGame.play("ana", false, 0, 0, listOf(mv("ana", 0, "e2e4"), mv("ben", 0, "e2e4"), mv("ana", 1, "e7e5")))
        assertEquals("ben", g.white)
        assertEquals("ana", g.black)
        assertEquals(2, g.sans.size)
    }

    @Test
    fun castlingEnPassantAndPromotion() {
        val p = Chess.Position.fromFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1")
        assertTrue(p.find(Chess.Move(4, 6)) != null && p.find(Chess.Move(4, 2)) != null)
        assertEquals("O-O", p.san(Chess.Move(4, 6)))
        val after = p.play(Chess.Move(4, 6))
        assertEquals(Chess.ROOK, after.at(5))
        // Castling through an attacked square is not allowed.
        val attacked = Chess.Position.fromFen("4kr2/8/8/8/8/8/8/R3K2R w KQ - 0 1")
        assertNull(attacked.find(Chess.Move(4, 6)))
        // En passant, and only right after the double step.
        val g = ChessGame.play("w", true, 0, 0, game("e2e4", "a7a6", "e4e5", "d7d5", "e5d6"))
        assertEquals("exd6", g.sans.last())
        assertEquals(0, g.position.at(Chess.parseSquare("d5")))
        val late = ChessGame.play("w", true, 0, 0, game("e2e4", "a7a6", "e4e5", "d7d5", "h2h3", "h7h6", "e5d6"))
        assertEquals(6, late.sans.size)
        // Promotion needs its piece; underpromotion works.
        val pr = Chess.Position.fromFen("8/P6k/8/8/8/8/8/K7 w - - 0 1")
        assertNull(pr.find(Chess.Move(48, 56)))
        assertEquals("a8=N", pr.san(Chess.Move(48, 56, Chess.KNIGHT)))
        assertEquals(Chess.Move(48, 56, Chess.QUEEN), Chess.Move.parse("a7a8q"))
    }

    @Test
    fun drawsByRule() {
        // Stalemate.
        val st = ChessGame.play("w", true, 0, 0, listOf(Triple("w", JSONObject(), 0L)))
        assertNull(st.end)
        val stale = Chess.Position.fromFen("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")
        assertTrue(stale.legal().isEmpty() && !stale.inCheck())
        // Threefold: knights out and back twice.
        val rep = ChessGame.play("w", true, 0, 0, game("g1f3", "g8f6", "f3g1", "f6g8", "g1f3", "g8f6", "f3g1", "f6g8"))
        assertEquals(ChessGame.Reason.REPETITION, rep.end!!.reason)
        assertEquals(8, rep.sans.size)
        // Too little material.
        assertTrue(Chess.Position.fromFen("8/8/4k3/8/8/2B5/4K3/8 w - - 0 1").insufficient())
        assertTrue(Chess.Position.fromFen("8/8/4k3/4b3/8/2B5/4K3/8 w - - 0 1").insufficient()) // same-colour bishops
        assertFalse(Chess.Position.fromFen("8/8/4k3/3b4/8/2B5/4K3/8 w - - 0 1").insufficient())
        assertFalse(Chess.Position.fromFen("8/8/4k3/8/8/2N5/4KN2/8 w - - 0 1").insufficient())
        assertFalse(Chess.Position.fromFen("8/8/4k3/8/8/8/4KP2/8 w - - 0 1").insufficient())
    }

    @Test
    fun fiftyMoveRule() {
        val p = Chess.Position.fromFen("7k/8/8/8/8/8/8/R6K w - - 99 80")
        val g = p.play(Chess.Move(0, 1))
        assertEquals(100, g.halfmove)
    }

    @Test
    fun resignDrawsAndTime() {
        val base = game("e2e4", "e7e5")
        val resigned = ChessGame.play("w", true, 0, 0, base + act("b", JSONObject().put("resign", true)))
        assertEquals("w", resigned.end!!.winner)
        assertEquals(ChessGame.Reason.RESIGN, resigned.end!!.reason)
        // A stranger can't resign for anyone.
        assertNull(ChessGame.play("w", true, 0, 0, base + act("z", JSONObject().put("resign", true))).end)
        // Draw offers: accepted by the other player only.
        val offer = act("w", JSONObject().put("draw", "offer"))
        assertNull(ChessGame.play("w", true, 0, 0, base + offer + act("w", JSONObject().put("draw", "accept"))).end)
        assertEquals(ChessGame.Reason.AGREED, ChessGame.play("w", true, 0, 0, base + offer + act("b", JSONObject().put("draw", "accept"))).end!!.reason)
        assertNull(ChessGame.play("w", true, 0, 0, base + offer + act("b", JSONObject().put("draw", "decline"))).drawOffer)
        // Moving instead of accepting declines it.
        val moved = ChessGame.play("w", true, 0, 0, game("e2e4", "e7e5") + act("b", JSONObject().put("draw", "offer")) + mv("w", 2, "g1f3"))
        assertNull(moved.drawOffer)
        // A day per move: a late move loses, and the other side can claim it.
        val day = ChessGame.DAY
        val slow = listOf(Triple("w", JSONObject().put("m", "e2e4").put("ply", 0), 0L), Triple("b", JSONObject().put("m", "e7e5").put("ply", 1), day + 5))
        val lost = ChessGame.play("w", true, day, 0, slow)
        assertEquals(ChessGame.Reason.TIME, lost.end!!.reason)
        assertEquals("w", lost.end!!.winner)
        val onTime = ChessGame.play("w", true, day, 0, listOf(slow[0], Triple("b", slow[1].second, day - 5)))
        assertNull(onTime.end)
        val claim = ChessGame.play("w", true, day, 0, listOf(slow[0], Triple("w", JSONObject().put("claim", "time"), day + 9)))
        assertEquals("w", claim.end!!.winner)
        assertNull(ChessGame.play("w", true, day, 0, listOf(slow[0], Triple("w", JSONObject().put("claim", "time"), day - 9))).end)
        assertTrue(ChessGame.play("w", true, day, 0, listOf(slow[0])).flagged(day + 1))
    }

    @Test
    fun capturedAndMaterial() {
        val g = ChessGame.play("w", true, 0, 0, game("e2e4", "d7d5", "e4d5", "d8d5", "b1c3", "d5a2", "a1a2"))
        assertEquals(listOf(Chess.QUEEN, Chess.PAWN), g.captured(-1))
        assertEquals(listOf(Chess.PAWN, Chess.PAWN), g.captured(1))
        assertEquals(8, g.material())
    }

    @Test
    fun sanDisambiguates() {
        val p = Chess.Position.fromFen("4k3/8/8/8/8/8/4K3/R6R w - - 0 1")
        assertEquals("Rad1", p.san(Chess.Move(0, 3)))
        val q = Chess.Position.fromFen("4k3/8/8/R7/8/8/8/R3K3 w - - 0 1")
        assertEquals("R1a3", q.san(Chess.Move(0, 16)))
    }

    @Test
    fun chessCardsRoundTrip() {
        val c = GameCard(GameType.CHESS, creatorWhite = false, perMove = ChessGame.DAY)
        val back = GameCard.decode(c.encode())!!
        assertEquals(false, back.creatorWhite)
        assertEquals(ChessGame.DAY, back.perMove)
        // Odd time controls fall back to none.
        assertEquals(0L, GameCard.decode("""{"g":"chess","tc":5}""")!!.perMove)
    }
}
