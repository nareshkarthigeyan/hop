package social.hop.screenshots

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.ui.invite.QrCode
import java.io.File
import javax.imageio.ImageIO

/**
 * multi-device (#126): the code a new device shows scans off a screen. Drawn by the composable
 * the app draws with (soft round modules, error correction H, the Hop mark over about 5 % of
 * the grid), then read back with ZXing at the sizes a laptop would show it. 180 dp is the
 * smallest the onboarding screen ever draws it; 220 dp is what it draws.
 */
class LinkQrScanTest : ScreenshotTest() {

    /** A real request code's shape: `hopr1.` and 88 base32 characters, uppercase for the QR. */
    private val payload = ("hopr1." + "k3m7q2x5vb4n6c7ztra5ws2dfg7hj4kl".repeat(3)).take(94).uppercase()

    private fun decode(file: File): String {
        val img = ImageIO.read(file)
        val px = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, px, 0, img.width)
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(img.width, img.height, px)))
        val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
        return QRCodeReader().decode(bitmap, hints).text
    }

    @Test
    fun theCodeANewDeviceShowsStillScans() {
        assertEquals(94, payload.length)
        for (dark in listOf(false, true)) {
            for (size in listOf(180, 220)) {
                val name = "link-request-qr-$size-${if (dark) "dark" else "light"}"
                shot(name, dark = dark, frame = Frame.Component) {
                    QrCode(payload, "The code this device shows, as a QR code", Modifier.size(size.dp))
                }
                assertEquals("$name decodes", payload, decode(outputFile(name)))
            }
        }
    }
}
