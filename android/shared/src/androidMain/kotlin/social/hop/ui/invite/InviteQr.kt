package social.hop.ui.invite

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import social.hop.data.InviteCodes

/**
 * What the invite QR code holds: the web invite link, so any phone's camera opens
 * it (the page opens Hop, or offers the download), while Hop's scanner (and paste)
 * find the code inside it with [InviteCodes.find].
 */
object InviteQr {
    fun content(code: String): String = InviteCodes.webLink(code)

    /**
     * The module matrix, quiet zone excluded. Error correction H, so the Hop mark
     * drawn over the centre (about 5 % of the modules) never stops it scanning.
     */
    fun encode(text: String): BitMatrix = QRCodeWriter().encode(
        text,
        BarcodeFormat.QR_CODE,
        0,
        0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H, EncodeHintType.MARGIN to 0),
    )
}
