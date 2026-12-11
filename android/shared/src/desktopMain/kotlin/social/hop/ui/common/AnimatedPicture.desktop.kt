package social.hop.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter

/** Phase 1 of the desktop shows the first frame of moving pictures (docs/DESKTOP.md). */
actual object AnimatedPictures {
    actual fun known(hash: String): Boolean = false
    actual fun check(hash: String, bytes: ByteArray): Boolean = false
}

@Composable
actual fun rememberAnimatedPainter(hash: String, bytes: ByteArray?): Painter? = null
