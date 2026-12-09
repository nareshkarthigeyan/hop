package social.hop.jam

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.ChatResolver
import social.hop.data.fake.FakeBackend
import social.hop.data.model.JamCommand
import social.hop.data.model.JamTrackInput

/** Demo mode's Jam, and the chat resolution of invites (the same rules as hop-store). */
class FakeJamTest {
    @Test
    fun invitesResolveAndEnd() {
        val r = ChatResolver.resolve(
            listOf(
                ChatResolver.Entry("1", "@a", 1, 1, ChatResolver.Body.JamInvite("room1", "Friday", "@a")),
                ChatResolver.Entry("2", "@b", 1, 2, ChatResolver.Body.Text("hi")),
                ChatResolver.Entry("3", "@b", 2, 3, ChatResolver.Body.JamEnded("room1")),
                ChatResolver.Entry("4", "@a", 2, 4, ChatResolver.Body.JamInvite("room2", "Later", "@a")),
            ),
        )
        assertEquals(3, r.size)
        assertTrue(r[0].jam!!.ended)
        assertFalse(r[2].jam!!.ended)
        assertEquals("Started a Jam: Friday", ChatResolver.summary(r[0]))
    }

    @Test
    fun startCommandAndLeaveInDemoMode() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val maya = b.feedOf("maya")
        val jam = b.jamStart(maya, "  Friday  ")
        assertEquals("Friday", jam.title)
        assertTrue(jam.amHost)
        val card = b.chatMessages(maya, 50).last()
        assertNotNull(card.jam)
        assertTrue(card.jam!!.joined)
        b.jamCommand(JamCommand.Add(listOf(JamTrackInput("dQw4w9WgXcQ", "Never", "Rick", 213_000), JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"))))
        b.jamCommand(JamCommand.Move(1, 0))
        val now = b.jamCurrent()!!
        assertEquals(listOf("Get Lucky", "Never"), now.queue.map { it.title })
        assertEquals(0, now.current)
        b.jamChat("hello")
        assertEquals(listOf("hello"), b.jamChatLog().map { it.text })
        b.jamLeave(endForEveryone = false)
        assertNull(b.jamCurrent())
        assertTrue(b.chatMessages(maya, 50).first { it.id == card.id }.jam!!.ended)
    }

    @Test
    fun joiningAnInvite() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val maya = b.feedOf("maya")
        val id = b.simulateJamInviteFrom(maya, "maya")
        val j = b.jamJoin(maya, id)
        assertFalse(j.amHost)
        assertEquals(2, j.members.size)
        assertTrue(j.queue.isNotEmpty())
        b.jamLeave(false)
        assertFalse(b.chatMessages(maya, 50).first { it.id == id }.jam!!.ended)
    }
}
