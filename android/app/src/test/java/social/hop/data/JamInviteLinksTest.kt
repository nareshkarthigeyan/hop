package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #130: Jam links: what opens one, and what never does. */
class JamInviteLinksTest {
    private val code = "hopj1." + "abcdefghijklmnopqrstuvwxyz234567".repeat(2)

    @Test
    fun aSharedLinkRoundTrips() {
        val link = JamInviteLinks.link(code)
        assertEquals("https://hop.nareshkarthigeyan.com/j#$code", link)
        assertEquals(code, JamInviteLinks.parse(link))
        assertEquals(code, JamInviteLinks.parse("http://www.hop.nareshkarthigeyan.com/j/#$code"))
        assertEquals(code, JamInviteLinks.parse("HTTPS://Hop.NareshKarthigeyan.com/j#${code.uppercase()}"))
        assertEquals(code, JamInviteLinks.parse("  $code\n"))
        assertEquals(code, JamInviteLinks.parse(code.uppercase()))
    }

    @Test
    fun aLinkOrCodeInsideAMessage() {
        assertEquals(code, JamInviteLinks.parse(JamInviteLinks.shareMessage("Friday night", code)))
        assertEquals("Join “Friday night” on Hop: https://hop.nareshkarthigeyan.com/j#$code", JamInviteLinks.shareMessage("Friday night", code))
        assertEquals(code, JamInviteLinks.parse("come in! ${JamInviteLinks.link(code)}."))
        assertEquals(code, JamInviteLinks.parse("see https://example.com/x then ${JamInviteLinks.link(code)}"))
        assertEquals(code, JamInviteLinks.parse("join with $code, it's on"))
    }

    @Test
    fun otherHostsPathsAndSchemesAreRefused() {
        listOf(
            "https://evil.com/j#$code",
            "https://hop.nareshkarthigeyan.com.evil.com/j#$code",
            "https://hop.nareshkarthigeyan.com@evil.com/j#$code",
            "https://evil.com/?u=hop.nareshkarthigeyan.com/j#$code",
            "https://hop.nareshkarthigeyan.com/g#$code",
            "https://hop.nareshkarthigeyan.com/jam#$code",
            "https://hop.nareshkarthigeyan.com/j/x#$code",
            "https://hop.nareshkarthigeyan.com/j?x=1#$code",
            "https://hop.nareshkarthigeyan.com#$code",
            "https://hop.nareshkarthigeyan.com/j",
            "ftp://hop.nareshkarthigeyan.com/j#$code",
            "javascript:alert(1)//$code",
            "evil.com/j#$code",
            "look: evil.com/j#$code",
            "x$code",
        ).forEach { assertNull(it, JamInviteLinks.parse(it)) }
    }

    @Test
    fun malformedCodesAreRefused() {
        listOf(
            "",
            "   ",
            null,
            "hopj1.",
            "hopj1.abc",
            "hopj1." + "a".repeat(19),
            "hopj1." + "a".repeat(1001),
            JamInviteLinks.link("hopj1." + "a".repeat(1001)),
            "hopj1." + "abcdefgh01".repeat(3),
            "hopg1." + "a".repeat(40),
            "hop1." + "a".repeat(40),
            JamInviteLinks.link("hopj1." + "abcdefgh18".repeat(3)),
        ).forEach { assertNull(it, JamInviteLinks.parse(it)) }
        // The longest code still counts.
        val longest = "hopj1." + "a".repeat(1000)
        assertEquals(longest, JamInviteLinks.parse(JamInviteLinks.link(longest)))
    }
}
