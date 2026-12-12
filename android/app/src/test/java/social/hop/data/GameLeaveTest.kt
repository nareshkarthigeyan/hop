package social.hop.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** #124: leaving a game and pinging, checked the same way on every phone. */
class GameLeaveTest {
    private fun at(who: String, at: Int) = who to JSONObject().put("at", at)
    private fun leave(who: String, type: GameType) = who to GameRecords.leave(type)
    private fun ping(who: String, type: GameType, next: String?) = who to GameRecords.ping(type, next)

    @Test
    fun aPlayerLeavingEndsAGridGameWithNoWinnerAndNoTurn() {
        val s = GridState.play(GameType.TTT, "ana", listOf(at("ana", 4), at("ben", 0), leave("ben", GameType.TTT), at("ana", 8)))
        assertEquals("ben", s.leftBy)
        assertTrue(s.over)
        assertFalse(s.draw)
        assertEquals(0, s.winner)
        assertEquals(0, s.turn)
        assertEquals(2, s.moves) // ana's move after it is ignored
        assertFalse(s.canMove("ana"))
    }

    @Test
    fun onlyPlayersOrTheOpenSidesTakerCanLeave() {
        // A third person can't end a game they aren't in once both sides are taken.
        val s = GridState.play(GameType.C4, "ana", listOf(at("ana", 3), at("ben", 3), leave("cat", GameType.C4)))
        assertNull(s.leftBy)
        assertFalse(s.over)
        // While the second side is open, the other person may turn the game down.
        val open = GridState.play(GameType.TTT, "ana", listOf(at("ana", 4), leave("ben", GameType.TTT)))
        assertEquals("ben", open.leftBy)
        // Leaving a game that's already over changes nothing.
        val won = GridState.play(GameType.TTT, "ana", listOf(at("ana", 0), at("ben", 3), at("ana", 1), at("ben", 4), at("ana", 2), leave("ben", GameType.TTT)))
        assertEquals(1, won.winner)
        assertNull(won.leftBy)
    }

    @Test
    fun pingsAreNotMoves() {
        val s = GridState.play(GameType.TTT, "ana", listOf(at("ana", 4), ping("ana", GameType.TTT, "ben"), ping("ana", GameType.TTT, "ben"), at("ben", 0)))
        assertEquals(2, s.moves)
        assertEquals(1, s.turn)
        val day = LocalDate.of(2026, 12, 11)
        assertTrue(HopWords.play(day, 1, listOf(ping("ana", GameType.WORDS, null))).isEmpty())
        assertTrue(Trivia.play(listOf(ping("ana", GameType.TRIVIA, null))).isEmpty())
        val g = ChessGame.play("ana", true, 0, 0, listOf(Triple("ana", GameRecords.ping(GameType.CHESS, "ben"), 1L)))
        assertNull(g.end)
        assertTrue(g.ucis.isEmpty())
    }

    @Test
    fun leavingHopWordsStopsOnlyMyRound() {
        val day = LocalDate.of(2026, 12, 11)
        val answer = HopWords.wordFor(day, 1)!!
        val other = HopWords.ANSWERS_V1.first { it != answer }
        val w = { who: String, word: String -> who to JSONObject().put("w", word) }
        val players = HopWords.play(day, 1, listOf(w("ana", other), leave("ana", GameType.WORDS), w("ana", answer), w("ben", answer)))
        val ana = players.getValue("ana")
        assertTrue(ana.left)
        assertTrue(ana.done)
        assertEquals(1, ana.guesses.size)
        assertEquals("left", ana.result)
        assertTrue(players.getValue("ben").solved)
        // The board puts whoever left after the rest.
        assertEquals(listOf("ben", "ana"), HopWords.ranking(players.values).map { it.feed })
    }

    @Test
    fun leavingTriviaStopsOnlyMyRound() {
        val players = Trivia.play(listOf("ana" to JSONObject().put("q", 0).put("a", 1), leave("ana", GameType.TRIVIA), "ana" to JSONObject().put("q", 1).put("a", 1)))
        val ana = players.getValue("ana")
        assertTrue(ana.left)
        assertTrue(ana.done)
        assertEquals(-1, ana.next)
        assertEquals(-1, ana.answers[1])
    }

    @Test
    fun chessResignAndLeave() {
        val e4 = Triple("ana", JSONObject().put("m", "e2e4").put("ply", 0), 1L)
        val e5 = Triple("ben", JSONObject().put("m", "e7e5").put("ply", 1), 2L)
        // A seated player's leave is a resignation: the other player wins.
        val r = ChessGame.play("ana", true, 0, 0, listOf(e4, e5, Triple("ben", GameRecords.leave(GameType.CHESS), 3L)))
        assertEquals("ana", r.end?.winner)
        assertEquals(ChessGame.Reason.RESIGN, r.end?.reason)
        assertEquals("ben", r.end?.by)
        assertFalse(r.end!!.abandoned)
        // The other person turns down a game whose seat they never took: it ends with no winner.
        val open = ChessGame.play("ana", true, 0, 0, listOf(e4, Triple("ben", GameRecords.leave(GameType.CHESS), 2L)))
        assertEquals(ChessGame.Reason.LEFT, open.end?.reason)
        assertEquals("ben", open.end?.by)
        assertNull(open.end?.winner)
        assertTrue(open.end!!.abandoned)
        // Nobody else can end it once both seats are taken.
        val full = ChessGame.play("ana", true, 0, 0, listOf(e4, e5, Triple("cat", GameRecords.leave(GameType.CHESS), 3L)))
        assertNull(full.end)
        // The creator resigning before anyone sat down leaves the game, too.
        val alone = ChessGame.play("ana", true, 0, 0, listOf(Triple("ana", JSONObject().put("resign", true), 1L)))
        assertTrue(alone.end!!.abandoned)
        assertEquals("ana", alone.end?.by)
    }
}
