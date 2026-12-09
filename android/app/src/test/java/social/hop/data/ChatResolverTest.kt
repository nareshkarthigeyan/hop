package social.hop.data

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.ChatResolver.Ack
import social.hop.data.ChatResolver.Body
import social.hop.data.ChatResolver.Entry
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatSend
import social.hop.data.model.ChatTick

class ChatResolverTest {
    private fun e(id: String, author: String, seq: Long, body: Body, ts: Long = seq) = Entry(id, author, seq, ts, body)

    @Test
    fun latestReactionPerPersonWins() {
        val out = ChatResolver.resolve(
            listOf(
                e("m", "a", 1, Body.Text("hello")),
                e("r1", "b", 5, Body.Reaction("m", "❤️")),
                e("r2", "b", 7, Body.Reaction("m", "😂")), // replaces ❤️
                e("r3", "c", 2, Body.Reaction("m", "🔥")),
                e("r4", "c", 3, Body.Reaction("m", "")), // removes 🔥
                e("r5", "d", 9, Body.Reaction("m", "👍")),
                e("r6", "d", 8, Body.Reaction("m", "older")), // arrives later, older seq
                e("r7", "e", 1, Body.Reaction("nope", "x")), // unknown target
            ),
        )
        assertEquals(1, out.size)
        assertEquals(listOf("b" to "😂", "d" to "👍"), out[0].reactions)
    }

    @Test
    fun editsAndUnsendsResolveByAuthorAndOrder() {
        val out = ChatResolver.resolve(
            listOf(
                e("m1", "a", 1, Body.Message("first")),
                e("m2", "b", 1, Body.Message("theirs", replyTo = "m1")),
                e("e1", "a", 3, Body.Edit("m1", "second")),
                e("e0", "a", 2, Body.Edit("m1", "older edit")),
                e("hijack", "b", 4, Body.Edit("m1", "hijack")), // not the author
                e("u-other", "a", 5, Body.Unsend("m2")), // not the author
                e("u", "b", 6, Body.Unsend("m2")),
                e("e-after", "b", 7, Body.Edit("m2", "back")), // unsend is final
                e("r", "a", 6, Body.Reaction("m2", "x")),
            ),
        )
        assertEquals("second", out[0].text)
        assertTrue(out[0].edited)
        assertTrue(out[1].removed)
        assertNull(out[1].text)
        assertNull(out[1].replyTo)
        assertTrue(out[1].reactions.isEmpty())
        assertEquals("Message removed", ChatResolver.summary(out[1]))
    }

    @Test
    fun eventsCannotBeEditedOrUnsent() {
        val out = ChatResolver.resolve(
            listOf(
                e("ev", "a", 1, Body.Event("Maya added Kenji")),
                e("x", "a", 2, Body.Edit("ev", "no")),
                e("y", "a", 3, Body.Unsend("ev")),
                e("z", "b", 4, Body.Reaction("ev", "❤️")),
            ),
        )
        assertEquals("Maya added Kenji", out.single().event)
        assertTrue(!out.single().removed && out.single().reactions.isEmpty())
    }

    @Test
    fun tickInference() {
        val acks = HashMap<String, Ack>()
        assertEquals(ChatTick.Pending, ChatResolver.tick(5, listOf("bob"), acks))
        acks["pub"] = Ack(seq = 5)
        assertEquals(ChatTick.Sent, ChatResolver.tick(5, listOf("bob"), acks))
        assertEquals(ChatTick.Pending, ChatResolver.tick(6, listOf("bob"), acks))
        acks["bob"] = Ack(seq = 7)
        assertEquals(ChatTick.Delivered, ChatResolver.tick(6, listOf("bob"), acks))
        acks["bob"] = Ack(seq = 7, seen = 6)
        assertEquals(ChatTick.Seen, ChatResolver.tick(6, listOf("bob"), acks))
        // Receipts are mutual: with mine off, theirs shows as delivered.
        assertEquals(ChatTick.Delivered, ChatResolver.tick(6, listOf("bob"), acks, receipts = false))
        // Groups: delivered once every member holds it; never seen.
        assertEquals(ChatTick.Sent, ChatResolver.tick(5, listOf("bob", "carol"), acks))
        acks["carol"] = Ack(seq = 5, seen = 5)
        assertEquals(ChatTick.Delivered, ChatResolver.tick(5, listOf("bob", "carol"), acks))
    }

    @Test
    fun fakeBackendChatsResolveTheSameWay() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 1_765_190_000_000L
        val b = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)
        val maya = b.feedOf("maya")
        val first = b.chatMessages(maya, 100)
        // The demo seeds Maya's reaction to my message.
        assertTrue(first.any { m -> m.fromMe && m.reactions.any { it.emoji == "❤️" } })
        val theirs = first.first { !it.fromMe }
        val reply = b.chatSend(maya, ChatSend("Sure", replyTo = theirs.id))
        assertEquals(theirs.id, reply.reply?.id)
        b.chatReact(maya, theirs.id, "🔥")
        b.chatReact(maya, theirs.id, "👍")
        b.chatEdit(maya, reply.id, "Sure thing")
        now += 10_000
        var items = b.chatMessages(maya, 100)
        assertEquals(listOf("👍"), items.first { it.id == theirs.id }.reactions.filter { it.author.isMe }.map { it.emoji })
        val edited = items.first { it.id == reply.id }
        assertEquals("Sure thing", edited.text)
        assertTrue(edited.edited)
        // Read receipts are on by default (0.4.1), so after a while the demo reads it.
        assertEquals(ChatTick.Seen, edited.tick)
        b.chatUnsend(maya, reply.id)
        items = b.chatMessages(maya, 100)
        assertTrue(items.first { it.id == reply.id }.removed)
        assertEquals("Message removed", b.chatPreviews().first { it.chat == maya }.lastText)
    }

    @Test
    fun fakeBackendUnreadTotalAndReceipts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 1_765_190_000_000L
        val b = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)
        val previews = b.chatPreviews()
        val total = b.chatUnreadTotal()
        assertEquals(previews.sumOf { it.unread }, total)
        val unreadChat = previews.firstOrNull { it.unread > 0 }
        if (unreadChat != null) {
            // Muted chats are left out of the badge.
            assertEquals(total - unreadChat.unread, b.chatUnreadTotal(setOf(unreadChat.chat)))
        }
        val maya = b.feedOf("maya")
        val sent = b.chatSend(maya, ChatSend("Info?"))
        val fresh = b.chatReceipts(maya, sent.id)!!
        assertEquals(sent.ts, fresh.sentAt)
        assertTrue(fresh.seen.isEmpty())
        now += 60_000
        val later = b.chatReceipts(maya, sent.id)!!
        assertEquals(ChatTick.Seen, later.tick)
        assertEquals(1, later.seen.size)
        assertNotNull(later.seen.first().seenAt)
    }
}
