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
import social.hop.ui.invite.InviteQr
import social.hop.ui.invite.QrCode
import java.io.File
import javax.imageio.ImageIO

/** The invite QR, with the two friends in the middle, still scans: rendered, then decoded with ZXing. */
class InviteQrScanTest : ScreenshotTest() {

    private fun decode(file: File): String {
        val img = ImageIO.read(file)
        val px = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, px, 0, img.width)
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(img.width, img.height, px)))
        val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
        return QRCodeReader().decode(bitmap, hints).text
    }

    @Test
    fun scansWithTheMascotMark() {
        // A realistic invite: long enough to need a dense code.
        val text = InviteQr.content("hop1." + "q".repeat(60) + ".x7k2")
        for (dark in listOf(false, true)) {
            for (size in listOf(180, 280)) {
                val name = "invite-qr-$size-${if (dark) "dark" else "light"}"
                shot(name, dark = dark, frame = Frame.Component) { QrCode(text, "Invite QR code", Modifier.size(size.dp)) }
                val file = outputFile(name)
                assertEquals("$name decodes", text, decode(file))
            }
        }
    }
}
