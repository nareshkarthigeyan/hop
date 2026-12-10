package social.hop.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.Group
import social.hop.data.model.GroupExit
import social.hop.data.model.HopEvent
import social.hop.ui.messages.ChatRefresh
import social.hop.ui.messages.InboxPreview
import social.hop.ui.messages.SerialReload

/** chat: why a group's inbox line could show a message its open thread didn't, and the fix. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRefreshTest {
    /**
     * A load reads the chat, then takes a while to hand the result back. The first read is slow
     * (the store was busy); the message lands while it runs, and its event asks for a reload.
     */
    private class Store {
        var messages = listOf("hi")
        var reads = 0
        suspend fun read(): List<String> {
            val snapshot = messages
            reads++
            delay(if (reads == 1) 500 else 10)
            return snapshot
        }
    }

    @Test
    fun parallelLoadsCanLeaveTheThreadStale() = runTest {
        // What the thread did before: every event launched its own load.
        val store = Store()
        var shown = emptyList<String>()
        launch { shown = store.read() }
        delay(50)
        store.messages = listOf("hi", "the new one")
        launch { shown = store.read() }
        advanceUntilIdle()
        assertEquals(listOf("hi"), shown) // the old read landed last: the new message is gone
    }

    @Test
    fun serialReloadsAlwaysEndOnTheLatest() = runTest {
        val store = Store()
        var shown = emptyList<String>()
        val job = kotlinx.coroutines.Job()
        val reload = SerialReload(kotlinx.coroutines.CoroutineScope(coroutineContext + job)) { shown = store.read() }
        reload.request()
        delay(50)
        store.messages = listOf("hi", "the new one")
        reload.request()
        reload.request() // coalesced with the one already waiting
        advanceUntilIdle()
        assertEquals(listOf("hi", "the new one"), shown)
        assertEquals(2, store.reads)
        job.cancel()
    }

    @Test
    fun wildcardEventsReloadEveryChat() {
        val chat = "g-1"
        assertTrue(ChatRefresh.concerns(chat, HopEvent.GroupsChanged(chat)))
        assertTrue(ChatRefresh.concerns(chat, HopEvent.GroupsChanged("")))
        assertTrue(ChatRefresh.concerns(chat, HopEvent.MessagesChanged("")))
        assertFalse(ChatRefresh.concerns(chat, HopEvent.GroupsChanged("g-2")))
        assertFalse(ChatRefresh.concerns(chat, HopEvent.MessagesChanged("someone")))
        assertTrue(ChatRefresh.concerns(chat, HopEvent.ImageReady("h")) { setOf("h") })
        assertFalse(ChatRefresh.concerns(chat, HopEvent.ImageReady("x")) { setOf("h") })
    }

    @Test
    fun groupsIAmOutOfStayListedAndMarked() {
        val g = Group(id = "g", name = "Choir", members = emptyList(), admin = "a", lastText = null, lastTs = null, unread = 0, iAmMember = true)
        assertTrue(InboxPreview.listed(g))
        assertNull(InboxPreview.exitLine(g.exit))
        val left = g.copy(iAmMember = false, exit = GroupExit.Left)
        assertTrue(InboxPreview.listed(left))
        assertEquals("You left", InboxPreview.exitLine(left.exit)!!.text)
        val removed = g.copy(iAmMember = false, exit = GroupExit.Removed)
        assertTrue(InboxPreview.listed(removed))
        assertEquals("You were removed", InboxPreview.exitLine(removed.exit)!!.text)
        assertFalse(InboxPreview.listed(g.copy(iAmMember = false, exit = GroupExit.Out)))
    }
}
