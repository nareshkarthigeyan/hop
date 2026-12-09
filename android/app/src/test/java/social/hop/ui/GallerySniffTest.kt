package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.media.GallerySaver

class GallerySniffTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun savedPhotosKeepTheirOwnType() {
        assertEquals("image/jpeg" to "jpg", GallerySaver.sniff(bytes(0xff, 0xd8, 0xff, 0xe0)))
        assertEquals("image/png" to "png", GallerySaver.sniff(bytes(0x89, 0x50, 0x4e, 0x47, 0x0d)))
        assertEquals("image/webp" to "webp", GallerySaver.sniff("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray()))
        assertEquals("image/webp" to "webp", GallerySaver.sniff(ByteArray(0)))
    }
}
