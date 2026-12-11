package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.JamCommand

/**
 * 0.9.2: the player never stays up for a room the core isn't in. A control that fails because
 * the room went away under us closes the player and says so (instead of "not in a Jam" over a
 * Jam that still shows), and Live now no longer lists my old room once nobody is in it.
 */
class JamGoneTest {
    @Test
    fun aControlForARoomTheCoreLostClosesThePlayer() = runTest {
        val d = StandardTestDispatcher(testScheduler)
        var now = 1_000_000_000L
        val b = FakeBackend({ now }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val maya = b.feedOf("maya")
        b.jamStart(maya, "Friday")
        val job = Job()
        val m = JamManager(b, CoroutineScope(d + job), clock = { now })
        m.start()
        advanceTimeBy(200)
        assertNotNull(m.jam.value)

        b.simulateJamKilled() // the room is gone from under the app, without an event
        val said = ArrayList<String>()
        val collect = CoroutineScope(d + job).launch { m.messages.collect { said += it } }
        advanceTimeBy(50)
        m.command(JamCommand.Pause)
        advanceTimeBy(500)
        assertNull("no player for a room the core isn't in", m.jam.value)
        assertEquals(listOf("You're not in this Jam any more. Join it again from the chat"), said)
        collect.cancel()

        // Listing and joining agree once the quiet window has passed: not listed, and the chat
        // has no Jam to join (Start a Jam starts a new one).
        now += FakeBackend.JAM_QUIET_MS + 60_000
        assert(LiveJams.read(b, now).isEmpty())
        assertNull(JamChats.active(b.chatMessages(maya, 60)))
        job.cancel()
    }
}
