package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.HandleLinks
import social.hop.data.InviteCodes

class HandleLinksTest {
    private val key = "a".repeat(26) + "b2c3d4e5f6g7h2i3j4k5l6m7n2"
    private val feed = "@$key"

    @Test
    fun aLinkRoundTrips() {
        val link = HandleLinks.link("maya.fx6j", feed)
        assertEquals("https://hop.nareshkarthigeyan.com/@maya.fx6j#$key", link)
        assertEquals(HandleLinks.Target(feed, "maya.fx6j"), HandleLinks.parse(link))
        // A handle given with its @ still makes one @ in the path.
        assertEquals(link, HandleLinks.link("@maya.fx6j", key))
    }

    @Test
    fun caseHttpTrailingSlashAndWwwAreForgiven() {
        val t = HandleLinks.Target(feed, "maya.fx6j")
        assertEquals(t, HandleLinks.parse("HTTPS://Hop.NareshKarthigeyan.com/@Maya.FX6J#${key.uppercase()}"))
        assertEquals(t, HandleLinks.parse("http://hop.nareshkarthigeyan.com/@maya.fx6j/#$key"))
        assertEquals(t, HandleLinks.parse("  https://www.hop.nareshkarthigeyan.com/@maya.fx6j#@$key  "))
    }

    @Test
    fun otherHostsAndLookalikesAreNotProfileLinks() {
        listOf(
            "https://evil.com/@maya.fx6j#$key",
            "https://hop.nareshkarthigeyan.com.evil.com/@maya.fx6j#$key",
            "https://hop.nareshkarthigeyan.com@evil.com/@maya.fx6j#$key",
            "https://evil.com/hop.nareshkarthigeyan.com/@maya.fx6j#$key",
            "https://hop.nareshkarthigeyan.com:8443/@maya.fx6j#$key",
            "https://nareshkarthigeyan.github.io/@maya.fx6j#$key",
        ).forEach { assertNull(it, HandleLinks.parse(it)) }
    }

    @Test
    fun unsafeSchemesAreRefused() {
        listOf(
            "javascript:alert(1)//hop.nareshkarthigeyan.com/@maya#$key",
            "intent://hop.nareshkarthigeyan.com/@maya#$key",
            "file:///hop.nareshkarthigeyan.com/@maya#$key",
            "content://hop.nareshkarthigeyan.com/@maya#$key",
            "hop.nareshkarthigeyan.com/@maya#$key",
            "ftp://hop.nareshkarthigeyan.com/@maya#$key",
        ).forEach { assertNull(it, HandleLinks.parse(it)) }
    }

    @Test
    fun aMissingOrMalformedKeyOrPathIsNotALink() {
        listOf(
            null,
            "",
            "https://hop.nareshkarthigeyan.com/@maya.fx6j",
            "https://hop.nareshkarthigeyan.com/@maya.fx6j#",
            "https://hop.nareshkarthigeyan.com/@maya.fx6j#${key.dropLast(1)}",
            "https://hop.nareshkarthigeyan.com/@maya.fx6j#${key}a",
            "https://hop.nareshkarthigeyan.com/@maya.fx6j#${key.dropLast(1)}1", // 1 isn't base32
            "https://hop.nareshkarthigeyan.com/maya.fx6j#$key",
            "https://hop.nareshkarthigeyan.com/@#$key",
            "https://hop.nareshkarthigeyan.com/@maya.fx6j?ref=x#$key",
            "https://hop.nareshkarthigeyan.com/@maya/posts#$key",
            "https://hop.nareshkarthigeyan.com/@-maya#$key",
            "https://hop.nareshkarthigeyan.com#$key",
        ).forEach { assertNull(it, HandleLinks.parse(it)) }
    }

    @Test
    fun shareTextNamesThePersonAndCarriesTheLink() {
        val msg = HandleLinks.shareMessage("Maya Rao", "maya.fx6j", feed)
        assertTrue(msg.startsWith("Maya Rao on Hop: "))
        assertEquals(HandleLinks.Target(feed, "maya.fx6j"), HandleLinks.parse(msg.substringAfter(": ")))
    }

    @Test
    fun invitePagesOnBothDomainsCount() {
        assertTrue(InviteCodes.isWebLink("${InviteCodes.WEB}/i/#abc"))
        assertTrue(InviteCodes.isWebLink("https://hop.nareshkarthigeyan.com/i#abc"))
        assertTrue(!InviteCodes.isWebLink("https://evil.com/i#abc"))
    }
}
