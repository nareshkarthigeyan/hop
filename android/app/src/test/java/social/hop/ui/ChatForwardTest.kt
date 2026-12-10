package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.ChatForward
import social.hop.data.model.ChatForwardResult
import social.hop.data.model.ChatItem

/** chat: what can be forwarded, picking chats, and what the toast says. */
class ChatForwardTest {
    private fun item(f: (ChatItem) -> ChatItem = { it }): ChatItem = f(ChatItem("m1", TestData.person("maya"), fromMe = false, ts = 1L, text = "hello"))

    @Test
    fun onlyRealMessagesForward() {
        assertTrue(ChatForward.canForward(item()))
        assertFalse(ChatForward.canForward(item { it.copy(removed = true, text = null) }))
        assertFalse(ChatForward.canForward(item { it.copy(event = "Maya joined") }))
        assertFalse(ChatForward.canForward(item { it.copy(nudge = true) }))
        assertFalse(ChatForward.canForward(item { it.copy(id = "pending-1") }))
        assertFalse(ChatForward.canForward(item { it.copy(text = "  ") }))
    }

    @Test
    fun pickingStopsAtTheLimit() {
        var picked = emptyList<String>()
        repeat(ChatForward.MAX_TARGETS) { picked = ChatForward.toggle(picked, "c$it")!! }
        assertNull(ChatForward.toggle(picked, "one more"))
        assertEquals(ChatForward.MAX_TARGETS - 1, ChatForward.toggle(picked, "c0")!!.size)
    }

    @Test
    fun outcomeNamesFailures() {
        assertEquals("Forwarded", ChatForward.outcome(listOf(ChatForwardResult("a")), emptyMap()))
        assertEquals("Forwarded to 2 chats", ChatForward.outcome(listOf(ChatForwardResult("a"), ChatForwardResult("b")), emptyMap()))
        assertEquals(
            "Forwarded to 1; couldn't send to Choir",
            ChatForward.outcome(listOf(ChatForwardResult("a"), ChatForwardResult("g", "not a member")), mapOf("g" to "Choir")),
        )
        assertEquals("Not a member", ChatForward.outcome(listOf(ChatForwardResult("g", "not a member")), emptyMap()))
    }
}
