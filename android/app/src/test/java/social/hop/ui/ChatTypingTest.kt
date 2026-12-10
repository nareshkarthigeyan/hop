package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.ChatTyping
import social.hop.data.TypingThrottle
import social.hop.data.TypingTracker

class ChatTypingTest {
    @Test
    fun sendsAtMostEveryThreeSecondsWhileTheTextChanges() {
        val t = TypingThrottle()
        assertTrue(t.onDraft("h", 1_000))
        assertFalse(t.onDraft("he", 2_000))
        assertFalse(t.onDraft("hel", 3_999))
        assertTrue(t.onDraft("hell", 4_000))
        // No change (a cursor move, a recomposition): nothing goes out.
        assertFalse(t.onDraft("hell", 9_000))
        // Clearing the field is not typing.
        assertFalse(t.onDraft("", 20_000))
        assertTrue(t.onDraft("x", 20_001))
    }

    @Test
    fun sendingTheMessageLetsTheNextKeystrokeSignalAtOnce() {
        val t = TypingThrottle()
        assertTrue(t.onDraft("hi", 0))
        t.reset()
        assertTrue(t.onDraft("n", 500))
    }

    @Test
    fun typingLapsesAfterSixSecondsWithoutAnother() {
        val k = TypingTracker()
        k.onTyping("@a", 0, null)
        assertEquals(listOf("@a"), k.active(5_999))
        assertEquals(6_000L, k.nextExpiry())
        k.onTyping("@a", 3_000, null)
        assertEquals(listOf("@a"), k.active(8_000))
        assertEquals(emptyList<String>(), k.active(9_000))
        assertNull(k.nextExpiry())
    }

    @Test
    fun aNewMessageFromThemEndsIt() {
        val k = TypingTracker()
        k.onTyping("@a", 0, "m1")
        k.onTyping("@b", 0, null)
        // Reloads that don't change their newest message keep them typing.
        k.onItems(mapOf("@a" to "m1"))
        assertEquals(listOf("@a", "@b"), k.active(1_000))
        // A later signal keeps the message they were answering.
        k.onTyping("@a", 1_000, "m1")
        k.onItems(mapOf("@a" to "m2", "@b" to "m9"))
        assertEquals(emptyList<String>(), k.active(1_000))
    }

    @Test
    fun labels() {
        assertNull(ChatTyping.label(emptyList(), group = true))
        assertEquals("typing…", ChatTyping.label(listOf("Aria"), group = false))
        assertEquals("Aria is typing…", ChatTyping.label(listOf("Aria"), group = true))
        assertEquals("Aria and Ben are typing…", ChatTyping.label(listOf("Aria", "Ben"), group = true))
        assertEquals("3 people are typing…", ChatTyping.label(listOf("A", "B", "C"), group = true))
    }
}
