package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.NotificationKind
import social.hop.data.model.NotificationPriority
import social.hop.data.model.priority
import social.hop.ui.TestData.group
import social.hop.ui.TestData.person
import social.hop.ui.notifications.NotificationFilter
import social.hop.ui.notifications.NotificationLogic
import social.hop.ui.notifications.NotificationStyle

class NotificationLogicTest {
    private val kenji = person("kenji", "Kenji Sato")
    private val ines = person("ines", "Inês Duarte")
    private val maya = person("maya", "Maya Okafor")

    @Test
    fun priorityByKind() {
        assertEquals(NotificationPriority.High, NotificationKind.Reply.priority)
        assertEquals(NotificationPriority.High, NotificationKind.Mention.priority)
        assertEquals(NotificationPriority.High, NotificationKind.Quote.priority)
        assertEquals(NotificationPriority.Medium, NotificationKind.Follow.priority)
        assertEquals(NotificationPriority.Medium, NotificationKind.InviteAccepted.priority)
        assertEquals(NotificationPriority.Low, NotificationKind.Like.priority)
        assertEquals(NotificationPriority.Low, NotificationKind.Repost.priority)
    }

    @Test
    fun styleFollowsPriority() {
        assertEquals(NotificationStyle.Card, NotificationLogic.style(group("a", NotificationKind.Mention, 1, false, maya)))
        assertEquals(NotificationStyle.Row, NotificationLogic.style(group("b", NotificationKind.Follow, 1, false, maya)))
        assertEquals(NotificationStyle.Quiet, NotificationLogic.style(group("c", NotificationKind.Like, 1, false, maya)))
    }

    @Test
    fun sectionsSplitNewFromEarlierAndKeepFreshItemsInNew() {
        val items = listOf(
            group("old", NotificationKind.Like, 1, read = true, kenji),
            group("unread", NotificationKind.Reply, 3, read = false, maya),
            group("justRead", NotificationKind.Follow, 2, read = true, ines),
        )
        val sections = NotificationLogic.sections(items, NotificationFilter.All, fresh = setOf("justRead"))
        assertEquals(listOf("New", "Earlier"), sections.map { it.title })
        assertEquals(listOf("unread", "justRead"), sections[0].items.map { it.id })
        assertEquals(listOf("old"), sections[1].items.map { it.id })
    }

    @Test
    fun emptySectionsAreDropped() {
        val items = listOf(group("old", NotificationKind.Like, 1, read = true, kenji))
        assertEquals(listOf("Earlier"), NotificationLogic.sections(items, NotificationFilter.All, emptySet()).map { it.title })
        assertTrue(NotificationLogic.sections(emptyList(), NotificationFilter.All, emptySet()).isEmpty())
    }

    @Test
    fun mentionsFilterKeepsConversationOnly() {
        val items = listOf(
            group("1", NotificationKind.Like, 1, false, kenji),
            group("2", NotificationKind.Mention, 2, false, maya),
            group("3", NotificationKind.Reply, 3, false, maya),
            group("4", NotificationKind.Follow, 4, false, ines),
        )
        val ids = NotificationLogic.sections(items, NotificationFilter.Mentions, emptySet()).flatMap { it.items }.map { it.id }
        assertEquals(listOf("3", "2"), ids)
    }

    @Test
    fun groupedHeadlines() {
        assertEquals("Kenji Sato liked your post", NotificationLogic.headline(group("a", NotificationKind.Like, 1, false, kenji)))
        assertEquals("Kenji and Inês liked your post", NotificationLogic.headline(group("a", NotificationKind.Like, 1, false, kenji, ines)))
        assertEquals("Kenji and 4 others liked your post", NotificationLogic.headline(group("a", NotificationKind.Like, 1, false, kenji, ines, maya, count = 5)))
        assertEquals("Maya Okafor sent you a friend request", NotificationLogic.headline(group("a", NotificationKind.Follow, 1, false, maya)))
    }
}
