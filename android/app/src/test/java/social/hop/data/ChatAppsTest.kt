package social.hop.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.ChatResolver.Body
import social.hop.data.ChatResolver.Entry
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatAppKind
import social.hop.data.model.HopException

/** chat lane: app records (cards, moves, nudge kinds) resolve like the core, and the nudge-war limits. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatAppsTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private fun backend() = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)

    private fun e(id: String, author: String, seq: Long, ts: Long, body: Body) = Entry(id, author, seq, ts, body)

    @Test
    fun recordsAttachAndCardsNeedTheAuthor() {
        val out = ChatResolver.resolve(
            listOf(
                e("m1", "a", 1, 10, Body.Text("Ana started tic-tac-toe\nUpdate Hop to play")),
                e("c1", "a", 2, 20, Body.App("m1", 32, "start")),
                e("mv2", "a", 4, 40, Body.App("m1", 43, "m2")),
                e("mv1", "b", 1, 30, Body.App("m1", 43, "m1")),
                e("m2", "a", 3, 50, Body.Text("mine")),
                e("c2", "b", 2, 60, Body.App("m2", 30, "list")), // not b's message
                e("ev", "a", 5, 70, Body.Event("renamed")),
                e("c3", "a", 6, 80, Body.App("ev", 31, "x")), // events take no records
                e("c4", "a", 7, 90, Body.App("zz", 31, "x")), // unknown target
                e("c5", "a", 8, 100, Body.App("m1", 33, "again")), // first card kind stays
            ),
        ).associateBy { it.id }
        assertEquals(3, out.size)
        val card = out.getValue("m1")
        assertEquals(32, card.appCard)
        assertEquals(listOf("start", "m1", "m2", "again"), card.apps.map { it.data })
        assertEquals("Ana started tic-tac-toe", ChatResolver.summary(card))
        assertNull(out.getValue("m2").appCard)
        assertEquals(1, out.getValue("m2").apps.size)
        assertTrue(out.getValue("ev").apps.isEmpty())
    }

    @Test
    fun unsendingACardDropsItsRecords() {
        val out = ChatResolver.resolve(
            listOf(
                e("m1", "a", 1, 1, Body.Text("card")),
                e("c1", "a", 2, 2, Body.App("m1", 30, "{}")),
                e("u", "a", 3, 3, Body.Unsend("m1")),
            ),
        ).single()
        assertTrue(out.removed)
        assertNull(out.appCard)
        assertTrue(out.apps.isEmpty())
    }

    @Test
    fun cardsAndRecordsOnTheDemoBackend() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val card = b.chatCardSend(maya, ChatAppKind.GAME, "You started a game\nUpdate Hop to play", """{"g":"ttt"}""")
        assertEquals(ChatAppKind.GAME, card.appCard)
        assertTrue(card.apps.single().fromMe)
        now += 1_000
        b.simulateChatApp(maya, maya, card.id, ChatAppKind.GAME_MOVE, """{"p":4}""")
        now += 1_000
        b.chatAppSend(maya, card.id, ChatAppKind.GAME_MOVE, """{"p":0}""")
        val again = b.chatMessages(maya, 100).first { it.id == card.id }
        assertEquals(listOf("""{"g":"ttt"}""", """{"p":4}""", """{"p":0}"""), again.apps.map { it.data })
        assertEquals(listOf(true, false, true), again.apps.map { it.fromMe })
        for (bad in listOf(29, 50)) {
            try {
                b.chatAppSend(maya, card.id, bad, "{}"); fail("kind $bad")
            } catch (_: HopException.Invalid) { }
        }
        try {
            b.chatAppSend(maya, "nope", ChatAppKind.GAME_MOVE, "{}"); fail("unknown target")
        } catch (_: HopException.NotFound) { }
        try {
            b.chatCardSend(maya, ChatAppKind.GAME, "x", "a".repeat(ChatAppKind.MAX_DATA + 1)); fail("too big")
        } catch (_: HopException.Invalid) { }
    }

    @Test
    fun nudgeWarRules() {
        val r = NudgeRules
        val t = 10 * NudgeRules.INTERVAL_MS
        // No war: hourly.
        assertEquals(0, r.waitMs(t, null, null))
        assertEquals(NudgeRules.INTERVAL_MS - 10_000, r.waitMs(t, t - 10_000, null))
        // Their fresh nudge is newer than mine: a reply, only the 5 s gap.
        assertTrue(r.isReply(t, t - 20_000, t - 10_000))
        assertEquals(0, r.waitMs(t, t - 20_000, t - 10_000))
        assertEquals(2_000, r.waitMs(t, t - 3_000, t - 2_000))
        assertEquals(0, r.waitMs(t, null, t - 1_000))
        // Mine is newer: not a reply.
        assertTrue(!r.isReply(t, t - 10_000, t - 20_000))
        // Theirs went stale (over 10 min): hourly again.
        assertTrue(!r.isReply(t, t - 30 * 60_000, t - NudgeRules.WAR_WINDOW_MS - 1))
        assertTrue(r.isReply(t, t - 30 * 60_000, t - NudgeRules.WAR_WINDOW_MS))
    }

    @Test
    fun nudgeWarsOnTheDemoBackend() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        b.nudgeWith(maya, ChatAppKind.NUDGE_KIND, """{"k":"wave"}""")
        try {
            b.nudge(maya); fail("hourly")
        } catch (e: HopException.Invalid) {
            assertTrue(e.message.orEmpty().contains("60 min"))
        }
        now += 3_000
        b.simulateNudgeFrom(maya, ChatAppKind.NUDGE_KIND, """{"k":"poke"}""")
        now += 3_000
        b.nudge(maya) // a reply, 6 s after my first
        try {
            b.nudge(maya); fail("my own nudge is newest")
        } catch (_: HopException.Invalid) { }
        now += 1_000
        b.simulateNudgeFrom(maya)
        try {
            b.nudge(maya); fail("within 5 s of my last")
        } catch (e: HopException.Invalid) {
            assertTrue(e.message.orEmpty().contains("few seconds"))
        }
        now += 4_000
        b.nudge(maya)
        val rows = b.chatMessages(maya, 100).filter { it.nudge }
        assertEquals(listOf(true, false, true, false, true), rows.map { it.fromMe })
        assertEquals("""{"k":"wave"}""", rows[0].apps.single().data)
        assertEquals("""{"k":"poke"}""", rows[1].apps.single().data)
        assertTrue(rows[2].apps.isEmpty())
    }
}
