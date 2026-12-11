package social.hop.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatAppKind
import social.hop.data.model.HopException

/** fix091: a move, once made, is never lost: not when the game closes, not when the app is killed. */
@OptIn(ExperimentalCoroutinesApi::class)
class GameOutboxTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private fun backend() = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)

    private suspend fun FakeBackend.moves(chat: String, card: String) =
        chatMessages(chat, 100).first { it.id == card }.apps.filter { it.kind == ChatAppKind.GAME_MOVE }

    private fun move(cell: Int) = JSONObject().put("g", "ttt").put("at", cell).put("ply", 0)

    @Test
    fun closingTheGameMidSendDoesNotCancelTheMove() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val card = b.chatCardSend(maya, ChatAppKind.GAME, GameType.TTT.fallback("You"), GameCard(GameType.TTT).encode())
        val app = CoroutineScope(dispatcher + Job())
        val outbox = GameOutbox(b, app, tmp.newFile("o.json"), { now })
        // The network is slow: the send is in flight when the screen goes away.
        val gate = CompletableDeferred<Unit>().also { b.chatAppGate = it }
        val screen = CoroutineScope(dispatcher + Job())
        screen.launch { outbox.send(maya, card.id, move(4)) }
        advanceUntilIdle()
        assertEquals(1, outbox.entries.value.size)
        // The board already plays it (as sending).
        val shown = b.chatMessages(maya, 100).first { it.id == card.id }.withOutbox(outbox.entries.value, b.me().feed)
        assertEquals(1, GameOrder.records(shown.apps).size)
        assertEquals(MoveState.Sending, GameDelivery.mine(card.id, shown.apps, outbox.entries.value))
        screen.cancel() // the game screen closes
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, b.moves(maya, card.id).size)
        assertTrue(outbox.entries.value.isEmpty())
        app.cancel()
    }

    @Test
    fun aMoveMadeJustBeforeTheAppIsKilledGoesOutAfterTheRestartOnce() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val card = b.chatCardSend(maya, ChatAppKind.GAME, GameType.TTT.fallback("You"), GameCard(GameType.TTT).encode())
        val file = tmp.newFile("outbox.json")
        // The app is killed before the core gets the move: only the outbox file has it.
        b.chatAppGate = CompletableDeferred()
        val first = CoroutineScope(dispatcher + Job())
        GameOutbox(b, first, file, { now }).send(maya, card.id, move(4))
        advanceUntilIdle()
        first.cancel()
        b.chatAppGate = null
        assertTrue(b.moves(maya, card.id).isEmpty())

        // Next launch: the node opens and the outbox sends what was waiting.
        val second = CoroutineScope(dispatcher + Job())
        val again = GameOutbox(b, second, file, { now })
        assertEquals(1, again.entries.value.size)
        assertTrue(again.entries.value.single().restored)
        again.resume()
        advanceUntilIdle()
        assertEquals(1, b.moves(maya, card.id).size)
        assertTrue(again.entries.value.isEmpty())

        // Killed after the core had it but before the outbox noted that: no second copy.
        b.chatAppGate = null
        val third = CoroutineScope(dispatcher + Job())
        val m = move(0).put("mid", "already")
        b.chatAppSend(maya, card.id, ChatAppKind.GAME_MOVE, m.toString())
        file.writeText("""[{"mid":"already","chat":"$maya","card":"${card.id}","data":${JSONObject.quote(m.toString())},"at":1,"failed":false,"error":""}]""")
        val fourth = GameOutbox(b, third, file, { now })
        fourth.resume()
        advanceUntilIdle()
        assertEquals(2, b.moves(maya, card.id).size)
        assertTrue(fourth.entries.value.isEmpty())
        second.cancel()
        third.cancel()
    }

    @Test
    fun aRefusedMoveStaysWithRetry() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val card = b.chatCardSend(maya, ChatAppKind.GAME, GameType.TTT.fallback("You"), GameCard(GameType.TTT).encode())
        val app = CoroutineScope(dispatcher + Job())
        val outbox = GameOutbox(b, app, tmp.newFile("o.json"), { now })
        b.chatAppFailure = HopException.Invalid("Still restoring your feed")
        val e = outbox.send(maya, card.id, move(4))
        advanceUntilIdle()
        val state = GameDelivery.mine(card.id, emptyList(), outbox.entries.value)
        assertTrue(state is MoveState.Failed)
        assertTrue(b.moves(maya, card.id).isEmpty())
        // A failed move isn't played on the board.
        val shown = b.chatMessages(maya, 100).first { it.id == card.id }.withOutbox(outbox.entries.value, b.me().feed)
        assertTrue(GameOrder.records(shown.apps).isEmpty())
        b.chatAppFailure = null
        outbox.retry(e.mid)
        advanceUntilIdle()
        assertEquals(1, b.moves(maya, card.id).size)
        assertFalse(outbox.entries.value.any { it.failed })
        app.cancel()
    }

    @Test
    fun movesGoOutInTheOrderTheyWereMade() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val card = b.chatCardSend(maya, ChatAppKind.GAME, GameType.WORDS.fallback("You"), GameCard(GameType.WORDS).encode())
        val app = CoroutineScope(dispatcher + Job())
        val outbox = GameOutbox(b, app, null, { now })
        listOf("crane", "slate", "pious").forEach { outbox.send(maya, card.id, JSONObject().put("g", "words").put("w", it)) }
        advanceUntilIdle()
        assertEquals(listOf("crane", "slate", "pious"), b.moves(maya, card.id).sortedBy { it.seq }.map { JSONObject(it.data).getString("w") })
        app.cancel()
    }
}
