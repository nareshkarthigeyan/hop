package social.hop.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.call.CallDirection
import social.hop.call.CallLogEntry
import social.hop.call.CallOutcome
import social.hop.data.EmojiCatalog
import social.hop.data.EmojiRecents
import social.hop.data.model.ChatPreview
import social.hop.data.model.ChatPreviewKind
import social.hop.data.model.ChatReaction
import social.hop.ui.components.BadgeCount
import social.hop.ui.messages.DoubleTapTracker
import social.hop.ui.messages.InboxPreview
import social.hop.ui.messages.PreviewIcon
import social.hop.ui.messages.TAG_LINK
import social.hop.ui.messages.TAG_MENTION
import social.hop.ui.messages.annotationAt
import social.hop.ui.messages.chatLinkify
import social.hop.ui.messages.groupReactions
import social.hop.ui.messages.nextReaction

/** chat: badges, inbox lines, emoji search and recents, double tap, chat links, reaction grouping. */
class ChatUiLogicTest {
    @Test
    fun badgeCounts() {
        assertEquals("", BadgeCount.text(0))
        assertEquals("", BadgeCount.text(-3))
        assertEquals("1", BadgeCount.text(1))
        assertEquals("99", BadgeCount.text(99))
        assertEquals("99+", BadgeCount.text(100))
        assertEquals("99+", BadgeCount.text(12_345))
        assertEquals("3 unread", BadgeCount.spoken(3))
        assertEquals("More than 99 unread", BadgeCount.spoken(150))
    }

    private fun preview(kind: Int, text: String? = null, fromMe: Boolean = false, author: String? = "Aria Lee", count: Int = 0, durationMs: Long = 0, postAuthor: String? = null) =
        ChatPreview("chat", text, 1_000L, 0, null, kind, fromMe, if (fromMe) "You" else author, count, durationMs, postAuthor)

    @Test
    fun inboxLinesNameTheSenderAndDescribeAttachments() {
        // Private chat: their text as is; mine with "You".
        val theirs = InboxPreview.line(preview(ChatPreviewKind.TEXT, "see you"), null, group = false)
        assertEquals(null, theirs.prefix)
        assertEquals("see you", theirs.text)
        assertFalse(theirs.label)
        assertEquals("You", InboxPreview.line(preview(ChatPreviewKind.TEXT, "ok", fromMe = true), null, group = false).prefix)
        // Groups: the sender's first name, "You" for me.
        assertEquals("Aria", InboxPreview.line(preview(ChatPreviewKind.TEXT, "hi"), null, group = true).prefix)
        assertEquals("You", InboxPreview.line(preview(ChatPreviewKind.TEXT, "hi", fromMe = true), null, group = true).prefix)
        // Attachments get an icon and a label.
        val voice = InboxPreview.line(preview(ChatPreviewKind.VOICE, "Voice message", durationMs = 12_400), null, group = true)
        assertEquals(PreviewIcon.Voice, voice.icon)
        assertEquals("Voice message 0:12", voice.text)
        assertTrue(voice.label)
        assertEquals("Photo", InboxPreview.line(preview(ChatPreviewKind.PHOTO, count = 1), null, false).text)
        assertEquals("2 photos", InboxPreview.line(preview(ChatPreviewKind.PHOTO, count = 2), null, false).text)
        val post = InboxPreview.line(preview(ChatPreviewKind.POST, postAuthor = "Kenji Mori"), null, false)
        assertEquals(PreviewIcon.Post to "Post by Kenji", post.icon to post.text)
        assertEquals("Shared a post", InboxPreview.line(preview(ChatPreviewKind.POST), null, false).text)
        assertEquals("Your post", InboxPreview.line(preview(ChatPreviewKind.POST, postAuthor = "You"), null, false).text)
        assertEquals(PreviewIcon.Removed, InboxPreview.line(preview(ChatPreviewKind.REMOVED), null, false).icon)
        // Group events read on their own.
        val event = InboxPreview.line(preview(ChatPreviewKind.EVENT, "Maya added Kenji"), null, true)
        assertNull(event.prefix)
        assertEquals("Maya added Kenji", event.text)
        // A message that is only a link reads as the link.
        val yt = InboxPreview.line(preview(ChatPreviewKind.TEXT, "https://youtu.be/dQw4w9WgXcQ"), null, false)
        assertEquals(PreviewIcon.Video, yt.icon)
        val page = InboxPreview.line(preview(ChatPreviewKind.TEXT, "example.com/a", fromMe = true), null, false)
        assertEquals(Triple("You", PreviewIcon.Link, "example.com"), Triple(page.prefix, page.icon, page.text))
        assertNull(InboxPreview.line(preview(ChatPreviewKind.TEXT, "read example.com/a later"), null, false).icon)
        // Older cores: the 0.3 text as it is.
        assertEquals(InboxPreview.line(null, "hello", false).text, "hello")
    }

    @Test
    fun newerCallsReplaceTheLastMessage() {
        val call = CallLogEntry("c1", "@x", null, CallDirection.Incoming, video = false, startedAt = 2_000L, durationMs = 0, outcome = CallOutcome.Missed)
        val line = InboxPreview.line(preview(ChatPreviewKind.TEXT, "hi"), null, false, call)
        assertEquals(PreviewIcon.MissedCall, line.icon)
        assertEquals("Missed call", line.text)
        val older = call.copy(startedAt = 500L)
        assertEquals("hi", InboxPreview.line(preview(ChatPreviewKind.TEXT, "hi"), null, false, older).text)
        val video = call.copy(video = true, outcome = CallOutcome.Answered, durationMs = 65_000)
        assertEquals(PreviewIcon.VideoCall, InboxPreview.line(preview(ChatPreviewKind.TEXT, "hi"), null, false, video).icon)
    }

    @Test
    fun emojiSearchAndRecents() {
        assertEquals("❤️", EmojiCatalog.search("red heart").first().glyph)
        assertTrue(EmojiCatalog.search("laugh").any { it.glyph == "😂" })
        assertTrue(EmojiCatalog.search("thumbs").first().glyph == "👍")
        assertTrue(EmojiCatalog.search("zzzqqq").isEmpty())
        assertTrue(EmojiCatalog.search("  ").isEmpty())
        // Every glyph appears once and every category has some.
        assertEquals(EmojiCatalog.all.size, EmojiCatalog.all.map { it.glyph }.toSet().size)
        assertTrue(EmojiCatalog.categories.all { it.emoji.size >= 20 })
        var r = emptyList<String>()
        r = EmojiRecents.push(r, "🔥")
        r = EmojiRecents.push(r, "😂")
        r = EmojiRecents.push(r, "🔥")
        assertEquals(listOf("🔥", "😂"), r)
        assertEquals(EmojiRecents.MAX, (0 until 40).fold(emptyList<String>()) { acc, i -> EmojiRecents.push(acc, "e$i") }.size)
        assertEquals(r, EmojiRecents.decode(EmojiRecents.encode(r)))
    }

    @Test
    fun doubleTapNeedsTwoQuickNearbyTaps() {
        val t = DoubleTapTracker(windowMs = 200, slopPx = 40f)
        assertFalse(t.tap(1_000, Offset(10f, 10f)))
        assertTrue(t.tap(1_150, Offset(20f, 15f)))
        // A third tap starts over.
        assertFalse(t.tap(1_250, Offset(20f, 15f)))
        assertFalse(t.tap(1_500, Offset(20f, 15f))) // too slow
        assertFalse(t.tap(1_600, Offset(200f, 15f))) // too far
    }

    @Test
    fun chatTextMarksLinksAndMentions() {
        val text = chatLinkify("hi @maya see example.com/x now", Color.Black, emptyMap())
        assertEquals("hi @maya see example.com/x now", text.text)
        assertEquals(TAG_MENTION to "maya", annotationAt(text, 4))
        assertEquals(TAG_LINK to "https://example.com/x", annotationAt(text, 15))
        assertNull(annotationAt(text, 0))
        assertNull(annotationAt(text, text.length + 5))
    }

    private fun person(handle: String, me: Boolean = false) = TestData.person(handle, hop = if (me) 0 else 1)

    @Test
    fun reactionsGroupMostFirstAndToggle() {
        val rs = listOf(ChatReaction("🔥", person("a")), ChatReaction("❤️", person("b")), ChatReaction("❤️", person("c", me = true)))
        assertEquals(listOf("❤️", "🔥"), groupReactions(rs).map { it.first })
        assertEquals("", nextReaction("❤️", "❤️"))
        assertEquals("🔥", nextReaction("❤️", "🔥"))
        assertEquals("👍", nextReaction(null, "👍"))
    }
}
