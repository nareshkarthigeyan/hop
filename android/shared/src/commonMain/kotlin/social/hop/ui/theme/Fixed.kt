package social.hop.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The few colours that stay the same in every theme, on purpose. Everything else on screen
 * comes from [HopColors].
 */
object Fixed {
    /** QR codes must stay dark on light to scan reliably, so the plate is always Hop paper. */
    val QrInk = Color(0xFF111214)
    val QrPaper = Color(0xFFFAF8F5)

    /** The QR's centre mark: the icon's dark disc. */
    val QrMarkDisc = Color(0xFF141414)

    /** A doodle is a picture on white paper (its strokes keep their colours); the hint on the empty page. */
    val DoodlePaper = Color(0xFFFFFFFF)
    val DoodleHint = Color(0xFF888888)

    /**
     * The tint Android puts on Hop's notifications (the small icon, the app name). Hop orange
     * everywhere: notifications are drawn by the system outside the app, like the launcher icon.
     */
    const val NOTIFICATION_ACCENT: Int = 0xFFFF5B2E.toInt()
}
