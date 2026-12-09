package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InviteCodesTest {
    private val code = "hop1.abcdefghijklmnopqrstuvwxyz234567abcdefgh"

    @Test fun findsBareCode() = assertEquals(code, InviteCodes.find(code))

    @Test fun findsCodeInsideAMessage() =
        assertEquals(code, InviteCodes.find(InviteCodes.shareMessage(code, "Quiet Fern")))

    @Test fun shareMessageLinksTheReleasePage() =
        assertEquals(true, InviteCodes.shareMessage(code, null).contains(InviteCodes.RELEASES_URL))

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
}
