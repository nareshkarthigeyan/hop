package social.hop.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter

/** Moving pictures (animated WebP, GIF) for chats and posts. */
expect object AnimatedPictures {
    /** Hashes seen to be moving pictures. */
    fun known(hash: String): Boolean

    /** Notes [hash] as moving if [bytes] are; true when they are and this platform can animate them. */
    fun check(hash: String, bytes: ByteArray): Boolean
}

/** A painter that animates [bytes] when they are a moving picture this platform can play; null otherwise. */
@Composable
expect fun rememberAnimatedPainter(hash: String, bytes: ByteArray?): Painter?
