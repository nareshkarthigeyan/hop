package social.hop.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.ChatResolver.Body
import social.hop.data.ChatResolver.Entry
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatSend
import social.hop.data.model.GroupExit
import social.hop.data.model.HopException

/** chat: forwarding, leaving with the history kept, deleting, and hiding blocked people, on the demo backend. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeBackendChatsTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = { 1_765_190_000_000L }
    private fun backend() = FakeBackend(clock, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)

    @Test
    fun forwardedLabelsCountOnlyFromTheAuthor() {
        val r = ChatResolver.resolve(
            listOf(
                Entry("m1", "a", 1, 1, Body.Message("hi")),
                Entry("m2", "b", 1, 2, Body.Message("yo")),
                Entry("f1", "a", 2, 3, Body.Forwarded("m1")),
                Entry("f2", "a", 3, 4, Body.Forwarded("m2")), // not a's message
            ),
        ).associateBy { it.id }
        assertTrue(r.getValue("m1").forwarded)
        assertFalse(r.getValue("m2").forwarded)
    }

    @Test
    fun forwardToADirectChatAndAGroup() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val theo = b.feedOf("theo")
        val g = b.createGroup("Plot 14", listOf(maya, theo))
        val sent = b.chatSend(maya, ChatSend("see you at 6"))
        val results = b.chatForward(maya, sent.id, listOf(theo, g.id, theo))
        assertEquals(listOf(theo, g.id), results.map { it.chat })
        assertTrue(results.all { it.error == null })
        for (chat in listOf(theo, g.id)) {
            val last = b.chatMessages(chat, 50).last()
            assertEquals("see you at 6", last.text)
            assertTrue(last.fromMe)
            assertTrue(last.forwarded)
        }
        assertFalse(b.chatMessages(maya, 50).last().forwarded)
        // Events can't be forwarded.
        val event = b.chatMessages(g.id, 50).first { it.event != null }
        try {
            b.chatForward(g.id, event.id, listOf(maya)); fail()
        } catch (_: HopException.Invalid) { }
    }

    @Test
    fun leavingKeepsTheChatUntilDeleted() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val g = b.createGroup("Choir", listOf(maya))
        b.chatSend(g.id, ChatSend("before I go"))
        try {
            b.deleteGroupChat(g.id); fail()
        } catch (_: HopException.Invalid) { }
        b.leaveGroup(g.id)
        val left = b.groups().first { it.id == g.id }
        assertEquals(GroupExit.Left, left.exit)
        assertFalse(left.canSend)
        assertTrue(b.chatMessages(g.id, 50).any { it.text == "before I go" })
        // Forwarding into it is refused, but the other chats still get it.
        val sent = b.chatSend(maya, ChatSend("hey"))
        val results = b.chatForward(maya, sent.id, listOf(g.id, b.feedOf("theo")))
        assertNotNull(results.first { it.chat == g.id }.error)
        assertNull(results.last().error)
        b.deleteGroupChat(g.id)
        assertTrue(b.groups().none { it.id == g.id })
    }

    @Test
    fun beingRemovedNamesWhoDidIt() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val g = b.createGroup("Kiln", listOf(maya))
        b.groupTransferOwnership(g.id, maya)
        b.simulateRemovedFrom(g.id, "maya")
        val out = b.groups().first { it.id == g.id }
        assertEquals(GroupExit.Removed, out.exit)
        assertEquals(maya, out.removedBy?.feed)
        assertTrue(b.chatMessages(g.id, 50).isNotEmpty())
    }

    @Test
    fun hiddenPeopleLeaveEveryChatView() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val theo = b.feedOf("theo")
        val g = b.createGroup("Plot 14", listOf(maya, theo))
        b.simulateGroupMessage(g.id, "maya", "from maya")
        assertEquals("from maya", b.chatMessages(g.id, 50).last().text)
        assertTrue(b.chatPreviews().first { it.chat == g.id }.lastText.orEmpty().contains("from maya"))
        b.setChatHidden(setOf(maya))
        val thread = b.chatMessages(g.id, 50)
        assertTrue(thread.none { it.author.feed == maya })
        // The inbox line agrees with the thread.
        assertFalse(b.chatPreviews().first { it.chat == g.id }.lastText.orEmpty().contains("from maya"))
    }
}
