package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.data.model.Conversation
import social.hop.data.model.Group
import social.hop.data.model.Profile
import social.hop.ui.messages.InboxTab
import social.hop.ui.messages.MessagesState
import social.hop.ui.messages.filterInbox

class InboxTabsTest {
    private fun person(feed: String) = Profile(
        feed = feed, handle = feed, generatedName = feed, displayName = null, bio = null,
        avatarSeed = ByteArray(32), hop = 1, followingCount = 0, followersCount = 0, postsCount = 0,
        isMe = false, iFollow = true, followsMe = true, blocked = false,
    )

    private fun dm(feed: String, ts: Long, unread: Int = 0) = Conversation(person(feed), "hi", ts, unread)
    private fun group(id: String, ts: Long, member: Boolean = true, unread: Int = 0, exit: social.hop.data.model.GroupExit? = null) =
        Group(id, id, emptyList(), "admin", "yo", ts, unread, member, exit = exit)

    private val state = MessagesState(
        conversations = listOf(dm("ana", 10), dm("ben", 50, unread = 2), dm("cy", 30)),
        groups = listOf(group("g1", 40), group("g2", 20, unread = 1), group("gone", 60, member = false, exit = social.hop.data.model.GroupExit.Out)),
        pinned = setOf("cy", "g2"),
    )

    @Test
    fun allKeepsPinnedFirstThenNewest() {
        assertEquals(listOf("cy", "g2", "ben", "g1", "ana"), filterInbox(state.inbox, InboxTab.All).map { it.chat })
    }

    @Test
    fun dmsOnlyDirectChatsPinnedFirst() {
        assertEquals(listOf("cy", "ben", "ana"), filterInbox(state.inbox, InboxTab.Direct).map { it.chat })
    }

    @Test
    fun groupsOnlyGroupsIAmInPinnedFirst() {
        assertEquals(listOf("g2", "g1"), filterInbox(state.inbox, InboxTab.Groups).map { it.chat })
    }

    @Test
    fun groupsILeftOrWasRemovedFromStay() {
        val s = state.copy(
            groups = state.groups + group("left", 70, member = false, exit = social.hop.data.model.GroupExit.Left) +
                group("removed", 5, member = false, exit = social.hop.data.model.GroupExit.Removed),
        )
        assertEquals(listOf("g2", "left", "g1", "removed"), filterInbox(s.inbox, InboxTab.Groups).map { it.chat })
    }

    @Test
    fun aGroupILeftNeverCountsAsUnread() {
        // A restore replays a left group's history as unread; neither the row nor the tab badges count it.
        val left = group("left", 70, member = false, unread = 1, exit = social.hop.data.model.GroupExit.Left)
        val s = state.copy(groups = state.groups + left, previews = mapOf("left" to social.hop.data.model.ChatPreview("left", "hi", 70, 3, null)))
        val row = s.inbox.first { it.chat == "left" }
        assertEquals(0, row.unread)
        assertEquals(listOf(3, 2, 1), s.tabCounts)
    }

    @Test
    fun shownFollowsTheSelectedTabAndUnreadIsUnchanged() {
        val groups = state.copy(tab = InboxTab.Groups).shown
        assertEquals(listOf("g2", "g1"), groups.map { it.chat })
        assertEquals(1, (groups[0] as social.hop.ui.messages.Inbox.InGroup).group.unread)
        assertEquals(state.inbox, state.copy(tab = InboxTab.All).shown)
    }

    @Test
    fun emptyTabIsEmpty() {
        assertEquals(emptyList<Any>(), MessagesState(conversations = listOf(dm("ana", 1)), tab = InboxTab.Groups).shown)
    }
}
