package social.hop.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.InviteCodes
import social.hop.data.model.Limits

class ShareIntentsTest {
    private val send = ShareIntents.ACTION_SEND
    private val multiple = ShareIntents.ACTION_SEND_MULTIPLE
    private val code = "hop1.abcdefghijklmnopqrstuvwxyz234567abcdefgh"

    private fun content(r: ShareInbound?): SharePayload = (r as ShareInbound.Content).payload

    @Test fun ignoresOtherActions() {
        assertNull(ShareIntents.parse("android.intent.action.VIEW", "text/plain", "hi", null, emptyList()))
        assertNull(ShareIntents.parse(null, "text/plain", "hi", null, emptyList()))
    }

    @Test fun plainText() {
        val p = content(ShareIntents.parse(send, "text/plain", "  Look at this  ", null, emptyList()))
        assertEquals("Look at this", p.text)
        assertTrue(p.images.isEmpty())
    }

    @Test fun linkWithTitleKeepsBoth() {
        val p = content(ShareIntents.parse(send, "text/plain", "https://example.com/a", "A page title", emptyList()))
        assertEquals("A page title\nhttps://example.com/a", p.text)
    }

    @Test fun subjectAlreadyInTextIsNotRepeated() {
        val p = content(ShareIntents.parse(send, "text/plain", "A page title https://example.com/a", "A page title", emptyList()))
        assertEquals("A page title https://example.com/a", p.text)
    }

    @Test fun subjectIgnoredForProse() {
        val p = content(ShareIntents.parse(send, "text/plain", "Some words to share", "Email subject", emptyList()))
        assertEquals("Some words to share", p.text)
    }

    @Test fun subjectAloneIsUsed() {
        val p = content(ShareIntents.parse(send, "text/plain", null, "Only a subject", emptyList()))
        assertEquals("Only a subject", p.text)
    }

    @Test fun inviteInTextOpensInvite() {
        val r = ShareIntents.parse(send, "text/plain", InviteCodes.shareMessage(code, "Maya"), null, emptyList())
        assertEquals(ShareInbound.Invite(code), r)
        assertEquals(ShareInbound.Invite(code), ShareIntents.parse(send, "text/plain", InviteCodes.link(code), null, emptyList()))
    }

    @Test fun singleImageWithCaption() {
        val p = content(ShareIntents.parse(send, "image/jpeg", "caption", null, listOf("content://media/1")))
        assertEquals("caption", p.text)
        assertEquals(listOf("content://media/1"), p.images)
        assertEquals(0, p.droppedImages)
    }

    @Test fun inviteTextWithImagesIsContent() {
        val r = ShareIntents.parse(send, "image/png", code, null, listOf("content://media/1"))
        assertTrue(r is ShareInbound.Content)
    }

    @Test fun multipleImagesCappedAtOnePost() {
        val uris = (1..6).map { "content://media/$it" }
        val p = content(ShareIntents.parse(multiple, "image/*", null, null, uris))
        assertEquals(uris.take(Limits.IMAGES_PER_POST), p.images)
        assertEquals(6 - Limits.IMAGES_PER_POST, p.droppedImages)
        assertEquals("", p.text)
    }

    @Test fun duplicateStreamsCountOnce() {
        val p = content(ShareIntents.parse(multiple, "image/*", null, null, listOf("content://m/1", "content://m/1")))
        assertEquals(listOf("content://m/1"), p.images)
    }

    @Test fun fileAndOwnProviderUrisAreRefused() {
        val r = ShareIntents.parse(send, "image/png", null, null, listOf("file:///data/data/social.hop/files/identity.key", "content://social.hop.provider/x"))
        assertTrue(r is ShareInbound.Unsupported)
    }

    @Test fun nonImageStreamsAreUnsupported() {
        val r = ShareIntents.parse(send, "application/pdf", null, null, listOf("content://docs/1"))
        assertTrue(r is ShareInbound.Unsupported)
        assertTrue((r as ShareInbound.Unsupported).message.contains("text, links and photos"))
    }

    @Test fun emptyShareIsUnsupported() {
        assertTrue(ShareIntents.parse(send, "text/plain", "   ", null, emptyList()) is ShareInbound.Unsupported)
    }
}
