package social.hop.ui

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.InviteCodes
import social.hop.ui.invite.InviteQr

/** The invite QR code: encode → decode with a real QR reader → InviteCodes finds the code. */
class InviteQrTest {
    private val code = "hop1." + "abcdefghijklmnopqrstuvwxyz234567".repeat(5)

    /** Renders the matrix with a quiet zone and [scale] pixels per module, then reads it back. */
    private fun decode(matrix: BitMatrix, scale: Int = 4, quiet: Int = 4, hole: Boolean = false): String {
        val n = matrix.width
        val size = (n + 2 * quiet) * scale
        val pixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        val logo = (n * 0.22f).toInt()
        val logoStart = (n - logo) / 2
        for (y in 0 until n) for (x in 0 until n) {
            // Like the drawn code: the centre is covered by the Hop mark.
            val covered = hole && x in logoStart until logoStart + logo && y in logoStart until logoStart + logo
            if (!matrix[x, y] || covered) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[((y + quiet) * scale + dy) * size + (x + quiet) * scale + dx] = 0xFF000000.toInt()
            }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels)))
        return QRCodeReader().decode(bitmap).text
    }

    @Test fun holdsTheLink() = assertEquals(InviteCodes.webLink(code), InviteQr.content(code))

    @Test fun roundTripsToTheInviteCode() {
        val scanned = decode(InviteQr.encode(InviteQr.content(code)))
        assertEquals(InviteCodes.webLink(code), scanned)
        assertEquals(code, InviteCodes.find(scanned))
    }

    @Test fun stillScansWithTheMarkOverTheCentre() {
        val scanned = decode(InviteQr.encode(InviteQr.content(code)), hole = true)
        assertEquals(code, InviteCodes.find(scanned))
    }

    @Test fun usesHighErrorCorrectionWithoutMargin() {
        val m = InviteQr.encode(InviteQr.content(code))
        assertTrue(m[0, 0]) // finder pattern corner: no quiet zone in the matrix
    }
}
