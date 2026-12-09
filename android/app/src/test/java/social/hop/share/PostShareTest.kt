package social.hop.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.InviteCodes
import social.hop.feed.person
import social.hop.feed.post

class PostShareTest {
    private val code = "hop1.abcdefghijklmnopqrstuvwxyz234567"
    private val author = person("aria.abcd").copy(displayName = "Aria")

    @Test fun textCarriesThePostTheAuthorAndAWayIn() {
        val t = PostShare.text(post("p", author, "Sunset from the roof"), code)
        assertTrue(t.startsWith("Sunset from the roof\n\n— Aria (@aria.abcd) on Hop"))
        assertTrue(t.endsWith(InviteCodes.webLink(code)))
        // Pasting the shared text into Hop still finds the invite.
        assertEquals(code, InviteCodes.find(t))
    }

    @Test fun withoutAnInviteItLinksTheDownload() {
        val t = PostShare.text(post("p", author, null), null)
        assertTrue(t.startsWith("— Aria"))
        assertTrue(t.endsWith(InviteCodes.RELEASES))
    }

    @Test fun picturesGetTheRightExtension() {
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)
        assertEquals("webp", PostShare.extension(webp))
        assertEquals("png", PostShare.extension(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 0, 0, 0)))
        assertEquals("jpg", PostShare.extension(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0, 0, 0, 0, 0)))
    }

    @Test fun webLinkKeepsTheCodeOutOfTheServerRequest() {
        assertEquals("https://nareshkarthigeyan.github.io/hop/i/#$code", InviteCodes.webLink(code))
    }
}
