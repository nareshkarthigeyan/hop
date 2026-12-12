package social.hop.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatTick
import java.time.LocalDate

/**
 * fix091: moves never vanish. The records come from the core in (author's clock, author, seq)
 * order; these tests build them that way, with the two phones' clocks apart, as on real phones.
 */
class GameOrderTest {
    private val ana = "@ana.ed25519"
    private val ben = "@ben.ed25519"
    private val cy = "@cy.ed25519"
    private val seqs = HashMap<String, Long>()

    /** A record by [who] at [ts] on their own clock. */
    private fun rec(who: String, ts: Long, m: JSONObject) = ChatApp(who, who == ana, ts, seqs.merge(who, 1L, Long::plus)!!, ChatAppKind.GAME_MOVE, m.toString())

    /** What the core hands the app: sorted by (ts, author, seq). */
    private fun core(vararg r: ChatApp) = r.sortedWith(compareBy<ChatApp>({ it.ts }, { it.author }, { it.seq }))

    private fun at(cell: Int, ply: Int?) = JSONObject().put("g", "ttt").put("at", cell).apply { if (ply != null) put("ply", ply) }

    @Test
    fun theRootCause_oldMovesOrderedByClockLoseTheReply() {
        // Ben's phone runs 60 s ahead. Ana opens (her clock 0), Ben answers (his clock 70 s,
        // really 10 s later), Ana replies 20 s after that: her clock says 30 s, before Ben's.
        val apps = core(rec(ana, 0, at(4, null)), rec(ben, 70_000, at(0, null)), rec(ana, 30_000, at(8, null)))
        val s = GridState.play(GameType.TTT, ana, GameOrder.records(apps))
        // Without a ply (0.9.0 moves) Ana's reply is played before Ben's move: not her turn,
        // dropped on every phone. This is the vanishing move.
        assertEquals(2, s.moves)
        assertEquals(0, s.cells[8])
    }

    @Test
    fun movesWithAPlyAreKeptWhateverTheClocks() {
        val apps = core(rec(ana, 0, at(4, 0)), rec(ben, 70_000, at(0, 1)), rec(ana, 30_000, at(8, 2)), rec(ben, 90_000, at(2, 3)), rec(ana, 40_000, at(6, 4)))
        val s = GridState.play(GameType.TTT, ana, GameOrder.records(apps))
        assertEquals(5, s.moves)
        assertEquals(listOf(1, 0, 1), listOf(s.cells[4], s.cells[1], s.cells[8]))
        assertEquals(1, s.cells[6])
        assertEquals(2, s.cells[2])
        // Every phone gets the same: the order the core hands them over in doesn't matter.
        assertEquals(s, GridState.play(GameType.TTT, ana, GameOrder.records(apps.reversed())))
    }

    @Test
    fun aMoveSentTwiceOrForAPassedTurnCountsOnce() {
        val first = at(4, 0).put("mid", "m1")
        val apps = core(
            rec(ana, 0, first),
            rec(ana, 5, JSONObject(first.toString())), // the outbox retried after a restart
            rec(ana, 6, at(5, 0)), // a second tap for the same turn
            rec(ben, 10, at(0, 1)),
        )
        val s = GridState.play(GameType.TTT, ana, GameOrder.records(apps))
        assertEquals(2, s.moves)
        assertEquals(0, s.cells[5])
        assertEquals(2, s.cells[0])
    }

    @Test
    fun theOpenSideGoesToOneTakerOnEveryPhone() {
        val apps = core(rec(ana, 0, at(4, 0)), rec(cy, 20, at(0, 1)), rec(ben, 10, at(1, 1)), rec(ana, 30, at(8, 2)))
        val s = GridState.play(GameType.TTT, ana, GameOrder.records(apps))
        assertEquals(listOf(ana, ben), s.players)
        assertEquals(0, s.cells[0])
        assertEquals(3, s.moves)
    }

    @Test
    fun aLeaveSentAfterAMoveWaitsForIt() {
        // Ben moved, saw Ana's reply, then left; his clock is behind, so his records sort first.
        val leave = GameRecords.stamp(GameRecords.leave(GameType.TTT), 3)
        val apps = core(rec(ana, 100, at(4, 0)), rec(ben, 50, at(0, 1)), rec(ana, 300, at(8, 2)), rec(ben, 60, leave))
        val s = GridState.play(GameType.TTT, ana, GameOrder.records(apps))
        assertEquals(ben, s.leftBy)
        assertEquals(3, s.moves)
    }

    @Test
    fun chessMovesPlayInPlyOrderAcrossClocks() {
        fun mv(uci: String, ply: Int) = JSONObject().put("g", "chess").put("m", uci).put("ply", ply)
        // Ben's clock is 10 minutes behind: his replies sort before Ana's moves.
        val apps = core(rec(ana, 600_000, mv("e2e4", 0)), rec(ben, 5_000, mv("e7e5", 1)), rec(ana, 620_000, mv("g1f3", 2)), rec(ben, 30_000, mv("b8c6", 3)))
        val g = ChessGame.play(ana, true, 0, 0, GameOrder.records(apps))
        assertEquals(listOf("e2e4", "e7e5", "g1f3", "b8c6"), g.ucis)
        assertEquals(ben, g.black)
    }

    @Test
    fun oneSendersRecordsKeepTheirOrderWhenTheirClockJumpsBack() {
        val day = LocalDate.of(2026, 12, 11)
        val answer = HopWords.wordFor(day, 1)!!
        val other = HopWords.ANSWERS_V1.first { it != answer }
        // Ana's clock went back a minute between her two guesses.
        val apps = core(rec(ana, 120_000, JSONObject().put("w", other)), rec(ana, 60_000, JSONObject().put("w", answer)))
        val p = HopWords.play(day, 1, gameMoves(apps))
        assertEquals(listOf(other, answer), p.getValue(ana).guesses)
        assertTrue(p.getValue(ana).solved)
    }

    @Test
    fun stampAddsAnIdAndPlyOnce() {
        val m = GameRecords.stamp(JSONObject().put("at", 1), 3)
        val mid = m.getString("mid")
        GameRecords.stamp(m, 5)
        assertEquals(mid, m.getString("mid"))
        assertEquals(3, m.getInt("ply"))
        assertFalse(GameRecords.stamp(JSONObject(), null).has("ply"))
    }
}

/** fix091: one game per chat, and quiet games. */
class GameSessionsTest {
    private val ana = "@ana.ed25519"
    private val ben = "@ben.ed25519"
    private var seq = 0L
    private val day = GameSessions.DAY

    private fun rec(who: String, ts: Long, m: JSONObject) = ChatApp(who, who == ana, ts, ++seq, ChatAppKind.GAME_MOVE, m.toString())

    private fun card(id: String, who: String, ts: Long, type: GameType = GameType.TTT, moves: List<ChatApp> = emptyList(), wordsDay: Long = 0): GameSessions.Card {
        val c = GameCard(type, day = wordsDay)
        val apps = listOf(ChatApp(who, who == ana, ts, ++seq, ChatAppKind.GAME, c.encode())) + moves
        return GameSessions.Card(id, who, ts, c, apps) { t ->
            if (type == GameType.WORDS) return@Card true
            val upTo = apps.filter { it.kind != ChatAppKind.GAME_MOVE || it.ts <= t }
            !GridState.play(type, who, GameOrder.records(upTo)).over
        }
    }

    private fun at(cell: Int, ply: Int) = JSONObject().put("g", "ttt").put("at", cell).put("ply", ply)

    @Test
    fun twoCardsStartedAtOnceSettleOnTheEarlierOnEveryPhone() {
        val a = card("a", ana, 1_000, moves = listOf(rec(ana, 1_500, at(4, 0))))
        val b = card("b", ben, 1_200, moves = listOf(rec(ben, 1_600, at(0, 0))))
        assertEquals(mapOf("b" to "a"), GameSessions.duplicates(listOf(a, b)))
        assertEquals(mapOf("b" to "a"), GameSessions.duplicates(listOf(b, a)))
        assertEquals("a", GameSessions.going(listOf(a, b), GameType.TTT)?.id)
        // Same time: the smaller id wins.
        val c = card("c", ben, 1_000)
        assertEquals(mapOf("c" to "a"), GameSessions.duplicates(listOf(c, a)))
    }

    @Test
    fun aLaterCardSomeoneElsePlayedInIsAGameOfItsOwn() {
        val a = card("a", ana, 1_000)
        val b = card("b", ben, 2_000, moves = listOf(rec(ben, 2_100, at(4, 0)), rec(ana, 2_200, at(0, 1))))
        assertTrue(GameSessions.duplicates(listOf(a, b)).isEmpty())
    }

    @Test
    fun aFinishedOrStaleGameDoesNotMakeTheNextOneADuplicate() {
        val leave = GameRecords.stamp(GameRecords.leave(GameType.TTT), 0)
        val left = card("a", ana, 1_000, moves = listOf(rec(ben, 1_500, leave)))
        val next = card("b", ana, 2_000)
        assertTrue(GameSessions.duplicates(listOf(left, next)).isEmpty())
        // Untouched for 3 days: stale, and a new card stands on its own.
        val old = card("c", ana, 1_000, moves = listOf(rec(ana, 1_100, at(4, 0))))
        assertTrue(old.staleAt(1_100 + 3 * day))
        assertFalse(old.staleAt(1_100 + 3 * day - 1))
        val fresh = card("d", ben, 1_100 + 3 * day + 5)
        assertTrue(GameSessions.duplicates(listOf(old, fresh)).isEmpty())
        // A day later it would have been a duplicate.
        val soon = card("e", ben, 1_100 + day)
        assertEquals(mapOf("e" to "c"), GameSessions.duplicates(listOf(old, soon)))
        // Finished games are never stale; Hop Words never is.
        assertFalse(left.staleAt(Long.MAX_VALUE / 2))
        assertNull(GameSessions.staleAfter(GameType.WORDS))
        assertEquals(7 * day, GameSessions.staleAfter(GameType.CHESS))
    }

    @Test
    fun hopWordsCardsForOneDayAreOneGame() {
        val a = card("a", ana, 1_000, GameType.WORDS, wordsDay = 20_000)
        val b = card("b", ben, 1_100, GameType.WORDS, moves = listOf(rec(ben, 1_200, JSONObject().put("w", "crane"))), wordsDay = 20_000)
        val c = card("c", ben, 1_300, GameType.WORDS, wordsDay = 20_001)
        assertEquals(mapOf("b" to "a"), GameSessions.duplicates(listOf(a, b, c)))
        assertEquals("a", GameSessions.going(listOf(a, b, c), GameType.WORDS, 20_000)?.id)
        assertEquals("c", GameSessions.going(listOf(a, b, c), GameType.WORDS, 20_001)?.id)
    }
}

/** fix091: a move's ticks and the turn line. */
class GameDeliveryTest {
    private val me = "@me.ed25519"
    private val maya = "@maya.ed25519"

    private fun mine(seq: Long, tick: ChatTick?, to: List<String> = emptyList(), of: Int = 1, m: JSONObject = JSONObject().put("at", 1)) =
        ChatApp(me, true, seq, seq, ChatAppKind.GAME_MOVE, m.toString(), tick, to, of)

    @Test
    fun statesFollowTheTicksAndTheOutbox() {
        val apps = listOf(mine(1, ChatTick.Delivered, listOf(maya)), mine(2, ChatTick.Pending))
        assertEquals(MoveState.Sending, GameDelivery.mine("c", apps, emptyList()))
        assertEquals(MoveState.Sent, GameDelivery.mine("c", listOf(mine(2, ChatTick.Sent)), emptyList()))
        assertEquals(MoveState.Delivered(listOf(maya), 1), GameDelivery.mine("c", listOf(mine(2, ChatTick.Delivered, listOf(maya))), emptyList()))
        assertEquals(MoveState.Seen, GameDelivery.mine("c", listOf(mine(2, ChatTick.Seen, listOf(maya))), emptyList()))
        // Pings don't count as moves.
        val ping = mine(3, ChatTick.Pending, m = GameRecords.ping(GameType.TTT, maya))
        assertEquals(MoveState.Seen, GameDelivery.mine("c", listOf(mine(2, ChatTick.Seen, listOf(maya)), ping), emptyList()))
        // Queued, then refused.
        val q = GameOutbox.Entry("m1", maya, "c", "{}", 5)
        assertEquals(MoveState.Sending, GameDelivery.mine("c", apps, listOf(q)))
        assertEquals(MoveState.Failed("m1", "no"), GameDelivery.mine("c", apps, listOf(q.copy(failed = true, error = "no"))))
        assertNull(GameDelivery.mine("c", emptyList(), emptyList()))
    }

    @Test
    fun groupDeliveryCountsMembers() {
        val s = GameDelivery.mine("c", listOf(mine(1, ChatTick.Sent, listOf(maya), of = 3)), emptyList())
        assertEquals(MoveState.Delivered(listOf(maya), 3), s)
        assertEquals("Delivered to 1 of 3", GameDelivery.label(s!!))
        assertTrue(GameDelivery.reached(s, maya))
        assertFalse(GameDelivery.reached(s, "@sam.ed25519"))
        assertTrue(GameDelivery.reached(s, null))
        assertEquals("Delivered", GameDelivery.label(MoveState.Delivered(listOf(maya), 1)))
    }
}
