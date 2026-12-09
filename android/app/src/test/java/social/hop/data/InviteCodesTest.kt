package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InviteCodesTest {
    private val code = "hop1.abcdefghijklmnopqrstuvwxyz234567abcdefgh"

    @Test fun findsBareCode() = assertEquals(code, InviteCodes.find(code))

    @Test fun findsCodeInsideAMessage() =
        assertEquals(code, InviteCodes.find(InviteCodes.shareMessage(code, "Quiet Fern")))

    @Test fun findsCodeInLink() = assertEquals(code, InviteCodes.find(InviteCodes.link(code)))

    @Test fun findsUppercasePayload() {
        val up = "hop1." + code.removePrefix("hop1.").uppercase()
        assertEquals(up, InviteCodes.find("  $up\n"))
    }

    @Test fun ignoresTextWithoutCode() {
        assertNull(InviteCodes.find("hello there"))
        assertNull(InviteCodes.find("hop1.short"))
        assertNull(InviteCodes.find(null))
    }

    @Test fun normalizeFallsBackToTrimmedInput() = assertEquals("hop2.nope", InviteCodes.normalize("  hop2.nope "))

    @Test fun recognisesTheWebInviteLink() {
        val web = InviteCodes.webLink(code)
        assertEquals(true, InviteCodes.isWebLink(web))
        assertEquals(code, InviteCodes.find(web))
        assertEquals(false, InviteCodes.isWebLink("https://nareshkarthigeyan.github.io/hop/"))
        assertEquals(false, InviteCodes.isWebLink("https://example.com/hop/i/#$code"))
        assertEquals(false, InviteCodes.isWebLink(null))
    }
}
