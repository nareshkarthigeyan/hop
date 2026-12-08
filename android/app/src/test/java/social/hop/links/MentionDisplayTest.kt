package social.hop.links

import org.junit.Assert.assertEquals
import org.junit.Test

class MentionDisplayTest {
    private val names = mapOf("maya.ab2c" to "Maya Okafor", "theo" to "Theo")

    @Test
    fun knownHandlesShowTheirName() {
        val t = LinkText.tokens("hi @maya.ab2c and @someone", names)
        assertEquals(
            listOf(
                TextToken.Plain("hi "),
                TextToken.Mention("maya.ab2c", "@Maya Okafor"),
                TextToken.Plain(" and "),
                TextToken.Mention("someone", "@someone"),
            ),
            t,
        )
    }

    @Test
    fun displayTextJoinsUp() {
        val shown = LinkText.tokens("@theo, look: https://a.com/@theo (by @maya.ab2c)", names).joinToString("") { it.shown }
        assertEquals("@Theo, look: https://a.com/@theo (by @Maya Okafor)", shown)
    }

    @Test
    fun mentionsInsideLinksAndEmailsAreNotMentions() {
        assertEquals(emptyList<String>(), LinkText.mentionHandles("mail me@example.com or https://medium.com/@writer"))
        assertEquals(listOf("theo", "maya.ab2c"), LinkText.mentionHandles("@theo @maya.ab2c @theo"))
    }

    @Test
    fun theTapStillCarriesTheHandle() {
        val m = LinkText.tokens("@maya.ab2c", names).single() as TextToken.Mention
        assertEquals("maya.ab2c", m.handle)
    }

    @Test
    fun namesAreCleanedAndCapped() {
        assertEquals("@Maya Okafor", LinkText.mentionLabel("m", mapOf("m" to "  Maya\n\tOkafor ")))
        assertEquals("@m", LinkText.mentionLabel("m", mapOf("m" to "   ")))
        val long = LinkText.mentionLabel("m", mapOf("m" to "x".repeat(80)))
        assertEquals(41, long.length) // "@" + 39 + "…"
    }
}
