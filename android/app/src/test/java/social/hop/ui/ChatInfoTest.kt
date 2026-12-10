package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatMedia
import social.hop.data.model.ChatMediaKind
import social.hop.ui.messages.ChatJump
import social.hop.ui.messages.info.ChatInfoContext
import social.hop.ui.messages.info.ChatInfoTabs
import social.hop.ui.messages.info.ChatShared

class ChatInfoTest {
    private val maya = TestData.person("maya")
    private val me = TestData.person("me", hop = 0)

    private fun photo(hash: String) = ChatMedia(hash, ChatMediaKind.IMAGE, "image/webp", 10, 10, 0, 100, ByteArray(0), true)
    private fun voice(hash: String) = ChatMedia(hash, ChatMediaKind.VOICE, "audio/mp4", 0, 0, 2000, 100, ByteArray(0), true)
    private fun msg(id: String, ts: Long, text: String? = "", media: List<ChatMedia> = emptyList(), removed: Boolean = false, fromMe: Boolean = false) =
        ChatItem(id, if (fromMe) me else maya, fromMe, ts, text, media = media, removed = removed)

    @Test fun photosNewestFirstSkippingVoiceAndRemoved() {
        val items = listOf(
            msg("a", 1, media = listOf(photo("p1"), photo("p2"))),
            msg("b", 2, media = listOf(voice("v1"))),
            msg("c", 3, media = listOf(photo("p3")), removed = true),
            msg("d", 4, media = listOf(photo("p4")), fromMe = true),
        )
        val s = ChatShared.of(items)
        assertEquals(listOf("p4", "p1", "p2"), s.photos.map { it.media.hash })
        assertEquals("d", s.photos.first().item.id)
    }

    @Test fun linksNewestFirstOncePerUrl() {
        val items = listOf(
            msg("a", 1, "see https://example.com/a and www.hop.social"),
            msg("b", 2, "again https://example.com/a/ please"),
            msg("c", 3, "no links here"),
            msg("e", 5, "gone https://removed.example", removed = true),
        )
        val s = ChatShared.of(items)
        assertEquals(listOf("https://example.com/a/", "https://www.hop.social"), s.links.map { it.url })
        assertEquals("b", s.links.first().item.id)
        assertEquals("example.com", s.links.first().domain)
    }

    @Test fun eventsAreNotShared() {
        val items = listOf(ChatItem("x", maya, false, 1, null, event = "Maya added Kenji"))
        val s = ChatShared.of(items)
        assertTrue(s.photos.isEmpty() && s.links.isEmpty())
    }

    @Test fun filesAndSplitsShowEvenWhenEmpty() {
        // money lane (#94, #95): both have real empty states (send a file, add an expense).
        val ctx = ChatInfoContext("@maya.ed25519", emptyList())
        val ids = ChatInfoTabs.visible(ctx).map { it.id }
        assertEquals(listOf("media", "files", "links", "splits", "lists"), ids)
        assertEquals(listOf("media", "files", "links", "splits", "lists"), ChatInfoTabs.all.map { it.id })
    }

    @Test fun selectionFallsBackToTheFirstVisibleTab() {
        val visible = ChatInfoTabs.visible(ChatInfoContext("@maya.ed25519", emptyList()))
        assertEquals("media", ChatInfoTabs.selected(null, visible)?.id)
        assertEquals("media", ChatInfoTabs.selected("gone", visible)?.id)
        assertEquals("media", ChatInfoTabs.selected("splits", visible.filter { it.id != "splits" })?.id)
        assertEquals("links", ChatInfoTabs.selected("links", visible)?.id)
        assertNull(ChatInfoTabs.selected("links", emptyList()))
    }

    @Test fun aJumpIsTakenOnceAndOnlyByItsChat() {
        ChatJump.request("@maya.ed25519", "m1")
        assertNull(ChatJump.take("@kenji.ed25519"))
        assertEquals("m1", ChatJump.take("@maya.ed25519"))
        assertNull(ChatJump.take("@maya.ed25519"))
    }
}
