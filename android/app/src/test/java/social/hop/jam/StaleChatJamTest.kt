package social.hop.jam

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.LiveJamKind

/**
 * A chat or group Jam is live only while someone is in it: an invite with nothing in its room
 * for the quiet window (its phones dropped out without saying so) shows as ended everywhere:
 * the card, Live now / Discover ([LiveJams.read]) and the chat's Jam ([JamChats.active]).
 */
class StaleChatJamTest {
    private var now = 1_000_000_000L
    private val minute = 60_000L

    private fun backend(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler): FakeBackend {
        val d = StandardTestDispatcher(scheduler)
        return FakeBackend({ now }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
    }

    @Test
    fun aGroupJamNobodyIsInEndsAfterTheQuietWindow() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        val g = b.createGroup("Band", listOf(maya))
        b.simulateJamInviteFrom(g.id, "maya", "Friday night")
        assertEquals(LiveJamKind.Group, LiveJams.read(b, now).single().kind)
        assertNotNull(JamChats.active(b.chatMessages(g.id, 60)))

        // Maya's phone died with it; people keep chatting in the group.
        now += FakeBackend.JAM_QUIET_MS + minute
        b.sendGroupMessage(g.id, "anyone?")
        val items = b.chatMessages(g.id, 60)
        assertTrue("the card says ended", items.single { it.jam != null }.jam!!.ended)
        assertNull("no Jam to join in the chat: Start a Jam starts a new one", JamChats.active(items))
        assertTrue("not in Live now / Discover", LiveJams.read(b, now).isEmpty())
        val e = runCatching { b.jamJoin(g.id, items.single { it.jam != null }.id) }.exceptionOrNull()
        assertTrue("${e?.message}", e?.message.orEmpty().contains("ended"))

        val fresh = b.jamStart(g.id, "New one")
        val active = JamChats.active(b.chatMessages(g.id, 60))
        assertEquals(fresh.room, active?.jam?.room)
        assertFalse(active!!.jam!!.ended)
    }

    @Test
    fun aGroupJamSomeoneIsInStaysLive() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        val g = b.createGroup("Band", listOf(maya))
        b.simulateJamInviteFrom(g.id, "maya")
        val room = JamChats.active(b.chatMessages(g.id, 60))!!.jam!!.room
        // Maya says "still here" every 8 minutes, for well past twice the quiet window.
        repeat(6) {
            now += 8 * minute
            b.simulateJamActivity(room)
            assertEquals(room, JamChats.active(b.chatMessages(g.id, 60))?.jam?.room)
            assertEquals(room, LiveJams.read(b, now).single().id)
        }
    }

    @Test
    fun myOwnChatJamEndsAfterTheAppWasKilled() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        val first = b.jamStart(maya, "Us two")
        b.simulateJamKilled()
        // Inside the window it still counts (the app may be back in a moment).
        now += 5 * minute
        assertEquals(first.room, JamChats.active(b.chatMessages(maya, 60))?.jam?.room)
        now += FakeBackend.JAM_QUIET_MS
        assertNull(JamChats.active(b.chatMessages(maya, 60)))
        assertTrue(LiveJams.read(b, now).isEmpty())
        val fresh = b.jamStart(maya, "Again")
        assertEquals(fresh.room, JamChats.active(b.chatMessages(maya, 60))?.jam?.room)
        assertEquals(fresh.room, LiveJams.read(b, now).single().id)
    }
}
