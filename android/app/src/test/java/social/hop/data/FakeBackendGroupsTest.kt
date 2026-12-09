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
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatMediaInput
import social.hop.data.model.ChatMediaKind
import social.hop.data.model.Group
import social.hop.data.model.GroupRole
import social.hop.data.model.GroupSettings
import social.hop.data.model.HopException
import social.hop.data.model.Profile

/** 0.6 group roles, info and settings on the demo backend, and the model helpers the UI uses. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeBackendGroupsTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = { 1_765_190_000_000L }
    private fun backend() = FakeBackend(clock, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)

    private suspend fun FakeBackend.group(id: String) = groups().first { it.id == id }

    @Test
    fun ownerPromotesAndAdminsManage() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val theo = b.feedOf("theo")
        val g = b.createGroup("Plot 14", listOf(maya, theo))
        assertEquals(GroupRole.Owner, g.myRole)
        assertFalse(g.uses06)
        b.groupPromote(g.id, listOf(maya))
        val after = b.group(g.id)
        assertEquals(listOf(maya), after.admins)
        assertEquals(GroupRole.Admin, after.roleOf(maya))
        assertTrue(after.uses06)
        // Owner first, then admins, then members.
        assertEquals(listOf(b.me().feed, maya, theo), after.membersByRole().map { it.feed })
        assertTrue(after.canRemove(maya))
        assertFalse(after.canRemove(b.me().feed))
        b.groupDemote(g.id, listOf(maya))
        assertTrue(b.group(g.id).admins.isEmpty())
        assertTrue(b.groupMessages(g.id, 50).any { it.event?.contains("an admin") == true })
    }

    @Test
    fun descriptionPhotoAndAnnouncementMode() = runTest(dispatcher) {
        val b = backend()
        val g = b.createGroup("Kiln", listOf(b.feedOf("maya")))
        b.groupSetDescription(g.id, "  Firing on Fridays  ")
        assertEquals("Firing on Fridays", b.group(g.id).description)
        val bytes = ByteArray(5000) { it.toByte() }
        b.groupSetPhoto(g.id, ChatMediaInput(ChatMediaKind.IMAGE, bytes, "image/webp", 640, 640, preview = ByteArray(10)))
        val photo = b.group(g.id).photo
        assertNotNull(photo)
        assertTrue(b.chatMedia(photo!!.hash)!!.contentEquals(bytes))
        b.groupSetPhoto(g.id, null)
        assertNull(b.group(g.id).photo)
        b.groupSetSettings(g.id, GroupSettings(adminsOnlySend = true))
        val s = b.group(g.id)
        assertTrue(s.settings.adminsOnlySend)
        assertTrue(s.canSend) // I am the owner
        try {
            b.groupSetDescription(g.id, "x".repeat(301)); fail()
        } catch (e: HopException.Invalid) { }
    }

    @Test
    fun ownerLeavingHandsTheGroupOn() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val theo = b.feedOf("theo")
        val g = b.createGroup("Choir", listOf(maya, theo))
        b.groupPromote(g.id, listOf(theo))
        b.leaveGroup(g.id)
        val left = b.group(g.id)
        assertFalse(left.iAmMember)
        assertEquals(theo, left.admin) // the longest-serving admin
        assertEquals(GroupRole.None, left.myRole)
    }

    @Test
    fun onlyTheOwnerTransfersAndPromotes() = runTest(dispatcher) {
        val b = backend()
        val theirs = b.groups().first { it.admin != b.me().feed && it.iAmMember }
        try {
            b.groupPromote(theirs.id, listOf(theirs.admin)); fail()
        } catch (e: HopException.Invalid) { }
        try {
            b.groupTransferOwnership(theirs.id, b.me().feed); fail()
        } catch (e: HopException.Invalid) { }
        assertNotNull(theirs.addedBy)
        val mine = b.createGroup("Mine", listOf(b.feedOf("maya")))
        b.groupTransferOwnership(mine.id, b.feedOf("maya"))
        val now = b.group(mine.id)
        assertEquals(GroupRole.Admin, now.myRole)
        assertEquals(b.feedOf("maya"), now.admin)
    }

    @Test
    fun defaultsDescribeA05Group() {
        val me = Profile("me", "me", "Me", null, null, ByteArray(32), 0, 0, 0, 0, isMe = true, iFollow = false, followsMe = false, blocked = false)
        val g = Group("g", "x", listOf(me), "someone-else", null, null, 0, true)
        assertEquals(GroupRole.Member, g.myRole)
        assertTrue(g.canSend)
        assertFalse(g.isAdmin)
    }
}
