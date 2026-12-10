package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import social.hop.data.GroupInviteLink
import social.hop.data.GroupJoinState
import social.hop.data.GroupLinks
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopException
import social.hop.ui.groups.GroupJoinCopy

/** #68, #97: group invite links, joining by one, and public groups. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupLinksTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var backend: FakeBackend
    private val code = "hopg1." + "abcdefghijklmnopqrstuvwxyz234567".repeat(3)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    // ---- link parsing ---------------------------------------------------------------------------

    @Test
    fun aSharedLinkRoundTrips() {
        val link = GroupLinks.link(code)
        assertEquals("https://hop.nareshkarthigeyan.com/g#$code", link)
        assertEquals(code, GroupLinks.parse(link))
        assertEquals(code, GroupLinks.parse(code))
        assertEquals(code, GroupLinks.parse("  ${code.uppercase()}\n"))
        assertEquals(code, GroupLinks.parse("HTTPS://www.Hop.NareshKarthigeyan.com/g/#$code"))
        // Inside a message, as the share sheet sends it.
        assertEquals(code, GroupLinks.parse(GroupLinks.shareMessage("Sunday ride", code)))
        assertEquals(code, GroupLinks.parse("join us! $code"))
    }

    @Test
    fun otherHostsSchemesAndPathsAreRefused() {
        listOf(
            "https://evil.com/g#$code",
            "https://hop.nareshkarthigeyan.com.evil.com/g#$code",
            "https://hop.nareshkarthigeyan.com@evil.com/g#$code",
            "https://hop.nareshkarthigeyan.com/i#$code",
            "https://hop.nareshkarthigeyan.com/g/x#$code",
            "https://hop.nareshkarthigeyan.com/g",
            "javascript:alert(1)//hop.nareshkarthigeyan.com/g#$code",
            "intent://hop.nareshkarthigeyan.com/g#$code",
            "hop1.abcdefghijklmnopqrstuvwxyz",
            "hopg1.short",
            "xhopg1.${code.removePrefix("hopg1.")}",
            "",
            null,
        ).forEach { assertNull(it, GroupLinks.parse(it)) }
    }

    // ---- copy ----------------------------------------------------------------------------------

    @Test
    fun theJoinButtonSaysWhatHappens() {
        assertEquals("Join", GroupJoinCopy.joinButton(GroupJoinState.None, approval = false, expired = false))
        assertEquals("Ask to join", GroupJoinCopy.joinButton(GroupJoinState.None, approval = true, expired = false))
        assertEquals("Requested", GroupJoinCopy.joinButton(GroupJoinState.Requested, approval = true, expired = false))
        assertEquals("Open group", GroupJoinCopy.joinButton(GroupJoinState.Member, approval = true, expired = true))
        assertNull(GroupJoinCopy.joinButton(GroupJoinState.None, approval = true, expired = true))
        assertEquals("This link has expired. Ask Maya for a new one.", GroupJoinCopy.joinNote(GroupJoinState.None, true, true, "Maya"))
        assertTrue(GroupJoinCopy.joinNote(GroupJoinState.None, true, false, "Maya").contains("doesn't make you anyone's friend"))
    }

    @Test
    fun theInviteRowPutsWaitingPeopleFirst() {
        val me = TestData.person("me", hop = 0)
        val on = GroupInviteLink(code, approval = true, expiresAt = 0, maxUses = 0, uses = 2, open = true, createdBy = me, createdAt = 0)
        assertEquals("Off", GroupJoinCopy.linkRow(null, 0))
        assertEquals("Off", GroupJoinCopy.linkRow(on.copy(open = false), 0))
        assertEquals("On, admins approve", GroupJoinCopy.linkRow(on, 0))
        assertEquals("On, anyone can join", GroupJoinCopy.linkRow(on.copy(approval = false), 0))
        assertEquals("1 person waiting", GroupJoinCopy.linkRow(on, 1))
        assertEquals("3 people waiting", GroupJoinCopy.linkRow(on, 3))
        assertEquals("2 people joined with this link.", GroupJoinCopy.uses(on))
        assertEquals("Nobody has joined with this link yet.", GroupJoinCopy.uses(on.copy(uses = 0)))
    }

    // ---- flows (demo backend) ------------------------------------------------------------------

    @Test
    fun anAdminMakesALinkAndLetsSomeoneIn() = runTest(dispatcher) {
        val friends = backend.friends(backend.me().feed).map { it.feed }
        val g = backend.createGroup("Plant swap", friends.take(2))
        assertNull(backend.groupInviteLink(g.id))
        val link = backend.createGroupInviteLink(g.id, approval = true)
        assertTrue(link.open && link.approval && link.code.startsWith("hopg1."))
        assertEquals(link.code, GroupLinks.parse(GroupLinks.link(link.code)))
        // My own link previews as mine; I can't ask to join my own group.
        assertEquals(GroupJoinState.Member, backend.groupLinkPreview(link.code).state)
        assertEquals(GroupJoinState.Member, backend.joinGroupByLink(link.code))
        // A new link replaces it: the old code no longer opens anything.
        val next = backend.createGroupInviteLink(g.id, approval = false)
        try {
            backend.groupLinkPreview(link.code)
            fail("the old link still works")
        } catch (_: HopException.Invalid) {
        }
        assertFalse(next.approval)
        backend.revokeGroupInviteLink(g.id)
        assertNull(backend.groupInviteLink(g.id))
    }

    @Test
    fun publicGroupsAroundMeJoinStraightAwayOrWaitForAnAdmin() = runTest(dispatcher) {
        val listed = backend.publicGroups(20)
        assertTrue("demo groups are listed", listed.size >= 2)
        assertEquals(listed.sortedByDescending { it.listedAt }, listed)
        val open = listed.first { !it.approval && it.state == GroupJoinState.None }
        val asks = listed.first { it.approval && it.state == GroupJoinState.None }

        // No approval: in at once, and the group is in Messages.
        assertEquals(GroupJoinState.Member, backend.joinGroupByLink(open.code))
        assertTrue(backend.groups().any { it.id == open.groupId && it.iAmMember })
        assertEquals(GroupJoinState.Member, backend.publicGroups(20).first { it.groupId == open.groupId }.state)

        // Approval: waiting, until I cancel.
        assertEquals(GroupJoinState.Requested, backend.joinGroupByLink(asks.code))
        assertEquals(GroupJoinState.Requested, backend.groupLinkPreview(asks.code).state)
        assertFalse(backend.groups().any { it.id == asks.groupId && it.iAmMember })
        backend.cancelGroupJoin(asks.groupId)
        assertEquals(GroupJoinState.None, backend.groupLinkPreview(asks.code).state)
    }

    @Test
    fun onlyAdminsMakeAGroupPublicAndPrivateGroupsAreNeverListed() = runTest(dispatcher) {
        val friends = backend.friends(backend.me().feed).map { it.feed }
        val g = backend.createGroup("Book club", friends.take(1))
        assertFalse(backend.groupPublic(g.id))
        assertTrue(backend.publicGroups(50).none { it.groupId == g.id })
        backend.setGroupPublic(g.id, true)
        assertTrue(backend.groupPublic(g.id))
        // Public needs a link: one that asks an admin was made.
        assertTrue(backend.groupInviteLink(g.id)!!.approval)
        assertTrue(backend.publicGroups(50).any { it.groupId == g.id && it.state == GroupJoinState.Member })
        backend.setGroupPublic(g.id, false)
        assertTrue(backend.publicGroups(50).none { it.groupId == g.id })
        // A group I'm only a member of: not mine to change.
        val ride = backend.groups().first { it.name == "Sunday ride" }
        try {
            backend.setGroupPublic(ride.id, false)
            fail("a member changed who can find the group")
        } catch (_: HopException.Invalid) {
        }
    }
}
