package social.hop.jam

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.JamInviteLinks
import social.hop.data.fake.FakeBackend
import social.hop.data.fake.FakeJamLinkChange
import social.hop.data.model.HopException
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControlMode
import social.hop.ui.common.friendly
import social.hop.ui.jam.JamLinkState

/** #130 in demo mode: joining by a Jam link (adding the sharer as a friend), sharing one, and private Jams. */
class JamLinkFlowTest {
    private fun TestScope.backend(activity: Boolean = false): FakeBackend {
        val d = StandardTestDispatcher(testScheduler)
        return FakeBackend({ 1_000_000L }, simulateActivity = activity, dispatcher = d, startOnboarded = true, activityDispatcher = d)
    }

    private suspend fun FakeBackend.isFriend(slug: String) = friends(me().feed).any { it.feed == feedOf(slug) }

    /** What the app shows when joining with [code] fails. */
    private suspend fun FakeBackend.refusal(code: String): String = try {
        jamJoinLink(code)
        fail("joined with $code")
        ""
    } catch (e: HopException.Invalid) {
        e.friendly()
    }

    @Test
    fun someoneWhoIsNotAFriendJoinsAndBecomesOne() = runTest {
        val b = backend()
        val code = b.simulateJamLink("rowan", "Late set")
        assertFalse(b.isFriend("rowan"))
        val p = b.jamLinkPreview(code)
        assertEquals("Late set", p.title)
        assertEquals(b.feedOf("rowan"), p.from.feed)
        assertFalse(p.friends)
        assertFalse(p.joined)

        val j = b.jamJoinLink(code)
        assertEquals(p.room, j.room)
        assertEquals(b.feedOf("rowan"), j.host.feed)
        assertTrue(j.members.any { it.isMe })
        assertTrue(b.isFriend("rowan"))
        b.jamLinkPreview(code).let {
            assertTrue(it.friends)
            assertTrue(it.joined)
        }
        // Opening it again while in it is the Jam, not a second join.
        assertEquals(j.room, b.jamJoinLink(code).room)
    }

    @Test
    fun aFriendsLinkJoinsStraightAway() = runTest {
        val b = backend()
        val code = b.simulateJamLink("maya")
        assertTrue(b.jamLinkPreview(code).friends)
        assertEquals(b.feedOf("maya"), b.jamJoinLink(code).host.feed)
    }

    @Test
    fun openingALinkJoinsAFriendsJamAtOnceAndAsksFirstOtherwise() = runTest {
        val b = backend()
        val friend = b.jamLinkPreview(b.simulateJamLink("maya"))
        val stranger = b.jamLinkPreview(b.simulateJamLink("rowan"))
        assertEquals(JamLinkState.Joining(friend), JamLinkState.after(friend, inRoom = null))
        assertEquals(JamLinkState.Ask(stranger), JamLinkState.after(stranger, inRoom = null))
        assertEquals("in it already: it opens", JamLinkState.Done, JamLinkState.after(stranger, inRoom = stranger.room))
        assertEquals(JamLinkState.Done, JamLinkState.after(stranger.copy(joined = true), inRoom = null))
    }

    @Test
    fun anEndedJamsLinkFails() = runTest {
        val b = backend()
        val code = b.simulateJamLink("rowan")
        b.simulateJamLinkChange(code, FakeJamLinkChange.Ended)
        assertEquals("This Jam has ended.", b.refusal(code))
        assertFalse("nobody was added", b.isFriend("rowan"))
        assertNull(b.jamCurrent())
    }

    @Test
    fun aPrivateJamsLinkFailsUntilItIsPublicAgain() = runTest {
        val b = backend()
        val code = b.simulateJamLink("maya")
        val room = b.jamLinkPreview(code).room
        b.simulateJamPrivate(room, true)
        assertEquals("This Jam is private now.", b.refusal(code))
        b.simulateJamPrivate(room, false)
        assertEquals(room, b.jamJoinLink(code).room)
    }

    @Test
    fun aReplacedLinkFailsAndTheNewOneWorks() = runTest {
        val b = backend()
        val old = b.simulateJamLink("rowan")
        val fresh = b.simulateJamLinkChange(old, FakeJamLinkChange.NewLink)
        assertNotEquals(old, fresh)
        assertEquals("This link doesn't work anymore. Ask for a new one.", b.refusal(old))
        assertEquals(b.jamLinkPreview(fresh).room, b.jamJoinLink(fresh).room)
    }

    @Test
    fun aSharerOutOfReachFails() = runTest {
        val b = backend()
        val code = b.simulateJamLink("rowan")
        b.simulateJamLinkChange(code, FakeJamLinkChange.Unreachable)
        assertEquals("Couldn't reach the person who shared this link. Try again in a moment.", b.refusal(code))
    }

    @Test
    fun aCodeNobodyMadeIsNotALink() = runTest {
        val b = backend()
        val made = "hopj1." + "a".repeat(40)
        assertTrue(runCatching { b.jamLinkPreview(made) }.exceptionOrNull() is HopException.Invalid)
        assertTrue(b.refusal(made).startsWith("That isn't a Hop Jam link"))
    }

    @Test
    fun myLinkStaysTheSameUntilANewOneAndOpensInHop() = runTest {
        val b = backend()
        b.jamStartPersonal("Sunday", friendsCanJoin = true, showToFriends = true)
        assertTrue(b.jamCurrent()!!.canShare)
        val code = b.jamShareLink(false)
        assertEquals(code, b.jamShareLink(false))
        assertEquals("the app's parser takes the core's codes", code, JamInviteLinks.parse(JamInviteLinks.link(code)))
        val fresh = b.jamShareLink(true)
        assertNotEquals(code, fresh)
        assertEquals(fresh, b.jamShareLink(false))
    }

    @Test
    fun aPrivateJamHasNoLinkAndSaysSo() = runTest {
        val b = backend()
        b.jamStart(b.feedOf("maya"), "Friday")
        b.jamCommand(JamCommand.SetPrivate(true))
        val j = b.jamCurrent()!!
        assertTrue(j.isPrivate)
        assertFalse(j.canShare)
        val e = runCatching { b.jamShareLink(false) }.exceptionOrNull()
        assertEquals("Make the Jam public to share a link.", e?.friendly())
        b.jamCommand(JamCommand.SetPrivate(false))
        assertTrue(b.jamCurrent()!!.canShare)
    }

    @Test
    fun withoutControlThereIsNoLink() = runTest {
        val b = backend(activity = true)
        val maya = b.feedOf("maya")
        b.jamStart(maya, "Friday")
        advanceTimeBy(3_000) // the demo friend joins
        b.jamSetControl(JamControlMode.HostOnly)
        b.jamMakeHost(maya)
        val j = b.jamCurrent()!!
        assertFalse(j.canControl)
        assertFalse(j.canShare)
        assertEquals("Only people who can control the Jam can share a link.", runCatching { b.jamShareLink(false) }.exceptionOrNull()?.friendly())
        // Nor can I make it private.
        assertTrue(runCatching { b.jamCommand(JamCommand.SetPrivate(true)) }.isFailure)
        assertFalse(b.jamCurrent()!!.isPrivate)
    }

    @Test
    fun aJamMadePrivateCantBeJoinedFromItsCardNorFoundInLiveNow() = runTest {
        val b = backend()
        val maya = b.feedOf("maya")
        val id = b.simulateJamInviteFrom(maya, "maya")
        val room = b.chatMessages(maya, 60).single { it.id == id }.jam!!.room
        assertEquals(room, LiveJams.read(b, 1_000_000L).single().id)

        b.simulateJamPrivate(room, true)
        val items = b.chatMessages(maya, 60)
        assertTrue(items.single { it.id == id }.jam!!.isPrivate)
        assertNull("the chat has no Jam to join", JamChats.active(items))
        assertTrue("not in Live now / Discover", LiveJams.read(b, 1_000_000L).isEmpty())
        assertEquals("This Jam is private now.", runCatching { b.jamJoin(maya, id) }.exceptionOrNull()?.friendly())

        b.simulateJamPrivate(room, false)
        assertFalse(b.chatMessages(maya, 60).single { it.id == id }.jam!!.isPrivate)
        assertEquals(room, b.jamJoin(maya, id).room)
    }
}
