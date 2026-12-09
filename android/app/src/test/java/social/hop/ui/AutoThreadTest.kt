package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.hopLength
import social.hop.ui.compose.AutoThread

class AutoThreadTest {
    @Test
    fun shortTextStaysInOnePost() {
        assertEquals("hello" to "", AutoThread.split("hello", 10))
    }

    @Test
    fun longTextBreaksAtTheLastSpaceNotMidWord() {
        val (a, b) = AutoThread.split("one two three four", 12)
        assertEquals("one two", a)
        assertEquals("three four", b)
    }

    @Test
    fun aWordLongerThanHalfAPostIsCutHard() {
        val (a, b) = AutoThread.split("abcdefghijkl", 5)
        assertEquals("abcde", a)
        assertEquals("fghijkl", b)
    }

    @Test
    fun emojiCountAsOneCharacterAndAreNeverCutInHalf() {
        val text = "😀".repeat(6)
        val (a, b) = AutoThread.split(text, 4)
        assertEquals(4, a.hopLength())
        assertEquals(2, b.hopLength())
    }

    @Test
    fun overflowCascadesAndTheCaretFollowsIt() {
        val (parts, moved) = AutoThread.flow(listOf("aaaa bbbb cccc", "dddd"), 9, edited = 0)
        assertTrue(parts.all { it.hopLength() <= 9 })
        assertEquals("aaaa bbbb", parts[0])
        assertEquals(1, moved)
        assertEquals("cccc dddd", parts[1])
        val (same, none) = AutoThread.flow(listOf("fits"), 9, edited = 0)
        assertEquals(listOf("fits"), same)
        assertNull(none)
    }
}
