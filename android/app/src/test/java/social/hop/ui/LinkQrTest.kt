package social.hop.ui

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import social.hop.ui.invite.InviteQr
import org.junit.Test

/**
 * multi-device (#126): what the two link codes cost a QR reader.
 *
 * The code a new device shows is 94 characters (`hop_proto::device_link`'s
 * `a_request_code_is_smaller_than_a_link_code` pins that), and `qr_payload` hands it over
 * uppercase, which is the whole point: a QR encoder then packs it 5.5 bits to a character
 * instead of 8. Today's link code is 165 lowercase characters, which no encoder can read as
 * anything but bytes. The module counts below are the difference that makes, measured through
 * the encoder the app actually draws with, so a change that gives it back fails here.
 */
class LinkQrTest {
    /** 88 base32 characters after `hopr1.`, as [social.hop.data.fake.FakeDevices] mints. */
    private val request = ("hopr1." + "k3m7q2x5vb4n6c7ztra5ws2dfg7hj4kl".repeat(3)).take(94).uppercase()

    /** A link code the main device mints with its relay URL: 165 characters, lowercase. */
    private val linkCode = ("hopd1." + "q7x2m9c4k8v3n5b6zrtaw2sdfg7hjkl4".repeat(6)).take(165)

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

    @Test fun theCodeToScanIsBothShorterAndCheaperToEncode() {
        assertEquals(94, request.length)
        assertEquals(165, linkCode.length)
        // Measured: 49 x 49 modules against 69 x 69. Printed the same size on a laptop screen,
        // every module of the new code is 69/49 = 1.4x wider for a phone camera to resolve.
        // 94 characters at 5.5 bits are 517 bits of data; 165 at 8 are 1320, 2.6x as many, and
        // a QR's side grows with the square root of what it carries.
        assertEquals("modules for the code a new device shows", 49, InviteQr.encode(request).width)
        assertEquals("modules for today's link code", 69, InviteQr.encode(linkCode).width)
    }

    @Test fun itStillReadsWithTheMarkOverTheCentre() {
        assertEquals(request, decode(InviteQr.encode(request), hole = true))
    }

    @Test fun lowercasingItWouldCostModules() {
        // Why qr_payload uppercases: the same code in byte mode needs a denser grid.
        assertTrue(InviteQr.encode(request.lowercase()).width > InviteQr.encode(request).width)
    }
}
