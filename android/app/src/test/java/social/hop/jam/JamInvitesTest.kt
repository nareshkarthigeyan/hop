package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.Conversation
import social.hop.data.model.Group
import social.hop.data.model.Jam
import social.hop.ui.TestData
import social.hop.ui.messages.ChatTarget

/** #130: the Jam's Invite sheet: who's listed, where each stands, picking, and sending. */
class JamInvitesTest {
    private val me = TestData.person("me", "Me", hop = 0)
    private val maya = TestData.person("maya", "Maya Fern")
    private val theo = TestData.person("theo", "Theo Park")
    private val kenji = TestData.person("kenji", "Kenji Oak", hop = 2)
    private val ama = TestData.person("ama", "Ama Lee")

    private fun group(id: String, name: String, member: Boolean = true, canSend: Boolean = member) =
        Group(id, name, listOf(me, maya), admin = maya.feed, lastText = null, lastTs = 1L, unread = 0, iAmMember = member, canSend = canSend)

    private fun chat(p: social.hop.data.model.Profile, ts: Long) = Conversation(p, "hi", ts, 0)

    private val band = group("band", "Band practice")
    private val targets = JamInviteModel.targets(
        friends = listOf(me, theo, maya, ama),
        chats = listOf(chat(maya, 10), chat(kenji, 30)),
        groups = listOf(band, group("old", "Left this one", member = false), group("ann", "Announcements", canSend = false)),
    )

    private fun jam(members: List<social.hop.data.model.Profile> = listOf(me, ama), chat: String = "") = Jam(
        room = "room1", chat = chat, title = "Friday night", host = me, amHost = true, members = members,
        queue = emptyList(), current = null, playing = false, positionMs = 0, atMs = 0, rev = 1, connected = true,
    )

    @Test
    fun friendsAndChatsAreListedOnceEachThenGroups() {
        // Recent chats first (a DM with someone who isn't a friend yet too), then the other friends by name.
        assertEquals(listOf("Kenji Oak", "Maya Fern", "Ama Lee", "Theo Park", "Band practice"), targets.map { it.title })
        assertEquals(1, targets.count { it.chat == maya.feed })
        assertTrue(targets.none { it.chat == me.feed })
    }

    @Test
    fun whereEachStands() {
        val m = JamInviteModel(targets)
        val rows = m.rows(jam(chat = maya.feed), invited = JamSent("room1", setOf(band.id)).of(jam(chat = maya.feed)))
            .associate { it.target.title to it.status }
        assertEquals(JamInviteStatus.InJam, rows["Ama Lee"])
        assertEquals("the Jam's own chat", JamInviteStatus.Invited, rows["Maya Fern"])
        assertEquals("sent from here", JamInviteStatus.Invited, rows["Band practice"])
        assertEquals(JamInviteStatus.Open, rows["Theo Park"])
        assertEquals(JamInviteStatus.Open, rows["Kenji Oak"])
    }

    @Test
    fun aNewRoomStartsWithNobodyInvited() {
        val sent = JamSent("room1", setOf(theo.feed))
        assertEquals(setOf(theo.feed), sent.of(jam()))
        assertEquals(emptySet<String>(), sent.of(jam().copy(room = "room2")))
        assertEquals(setOf(band.id), sent.of(jam().copy(room = "room2", chat = band.id)))
    }

    @Test
    fun searchFindsNamesHandlesAndGroups() {
        fun found(q: String) = JamInviteModel(targets, query = q).rows(jam(), emptySet()).map { it.target.title }
        assertEquals(listOf("Theo Park"), found("THEO"))
        assertEquals(listOf("Kenji Oak"), found("@kenji.te"))
        assertEquals(listOf("Band practice"), found("practice"))
        assertEquals(targets.size, found("  ").size)
        assertTrue(found("zzz").isEmpty())
    }

    @Test
    fun pickingSeveralButNeverSomeoneInTheJamOrInvited() {
        val j = jam(chat = band.id)
        val invited = JamSent().of(j)
        var m = JamInviteModel(targets)
        fun row(title: String) = m.rows(j, invited).single { it.target.title == title }
        m = m.toggle(row("Theo Park")).toggle(row("Kenji Oak")).toggle(row("Maya Fern"))
        assertEquals(listOf(theo.feed, kenji.feed, maya.feed), m.picked)
        assertTrue(row("Theo Park").picked)
        // In the Jam, or invited: nothing happens.
        assertEquals(m, m.toggle(row("Ama Lee")))
        assertEquals(m, m.toggle(row("Band practice")))
        // Unpicking.
        m = m.toggle(row("Kenji Oak"))
        assertEquals(listOf(theo.feed, maya.feed), m.toSend(j, invited))
        // Maya joined meanwhile, Theo was invited by then: nothing left to send.
        assertEquals(emptyList<String>(), m.toSend(j.copy(members = j.members + maya), invited + theo.feed))
    }

    @Test
    fun sendingInvitesEachChatOnceAndMarksThem() = runTest {
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val j = b.jamStartPersonal("Friday night", friendsCanJoin = true, showToFriends = true)
        val theoFeed = b.feedOf("theo")
        val g = b.createGroup("Band", listOf(b.feedOf("maya")))
        val job = Job()
        val scope = CoroutineScope(d + job)
        val said = MutableStateFlow<String?>(null)
        val inviter = JamInviter(b, scope, MutableStateFlow(j)) { said.value = it }
        val line = scope.async { said.first { it != null } }

        inviter.send(listOf(theoFeed, g.id, theoFeed))
        advanceUntilIdle()

        assertEquals("2 invites sent", line.await())
        assertEquals(1, b.chatMessages(theoFeed, 60).count { it.jam?.room == j.room })
        assertEquals(1, b.chatMessages(g.id, 60).count { it.jam?.room == j.room })
        assertEquals(setOf(theoFeed, g.id), inviter.sent.value.of(j))
        assertFalse(inviter.sending.value)
        // Everyone listed: my friends, my chats, and the group.
        val listed = inviter.targets()
        assertTrue(listed.any { it.chat == theoFeed })
        assertTrue(listed.any { it is ChatTarget.InGroup && it.chat == g.id })
        job.cancel()
    }
}
