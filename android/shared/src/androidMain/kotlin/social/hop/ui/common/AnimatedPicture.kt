package social.hop.ui.common

import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import java.nio.ByteBuffer
import java.util.Collections
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import social.hop.media.AnimatedImage

/**
 * Moving pictures (animated WebP, GIF) for chats and posts: the platform's AnimatedImageDrawable
 * (Android 9+). Below that, or for a still, this gives null and the caller keeps its still bitmap,
 * which is the first frame.
 */
actual object AnimatedPictures {
    /** Hashes seen to be moving pictures, so a screen whose still is cached still loads the bytes to animate it. */
    private val moving: MutableSet<String> = Collections.synchronizedSet(HashSet())

    actual fun known(hash: String): Boolean = hash in moving

    /** Notes [hash] as moving if [bytes] are; true when they are and this phone can animate them. */
    actual fun check(hash: String, bytes: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        val yes = AnimatedImage.isAnimatedWebp(bytes) || (AnimatedImage.isGif(bytes) && AnimatedImage.isAnimated(bytes))
        if (yes) moving += hash
        return yes
    }
}

/** A painter that animates [bytes] when they are a moving picture this phone can play; null otherwise. */
@Composable
actual fun rememberAnimatedPainter(hash: String, bytes: ByteArray?): Painter? {
    val drawable by produceState<Drawable?>(null, hash, bytes) {
        val b = bytes ?: return@produceState
        if (!AnimatedPictures.check(hash, b) || Build.VERSION.SDK_INT < 28) return@produceState
        value = withContext(Dispatchers.IO) { if (Build.VERSION.SDK_INT >= 28) decodeAnimated(b) else null }
    }
    val d = drawable ?: return null
    return remember(d) { DrawablePainter(d) }
}

@androidx.annotation.RequiresApi(28)
private fun decodeAnimated(b: ByteArray): Drawable? =
    runCatching { android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(ByteBuffer.wrap(b))) }
        .getOrNull()?.takeIf { it is Animatable }

/** Draws a [Drawable] and redraws whenever it asks to (each animation frame); runs it while on screen. */
private class DrawablePainter(private val drawable: Drawable) : Painter(), RememberObserver {
    private var tick by mutableIntStateOf(0)
    private val handler = Handler(Looper.getMainLooper())
    private val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) { tick++ }
        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) { handler.postAtTime(what, `when`) }
        override fun unscheduleDrawable(who: Drawable, what: Runnable) { handler.removeCallbacks(what) }
    }

    override val intrinsicSize: Size
        get() = if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat()) else Size.Unspecified

    override fun DrawScope.onDraw() {
        tick // read, so each new frame redraws
        drawIntoCanvas { c ->
            drawable.setBounds(0, 0, size.width.roundToInt(), size.height.roundToInt())
            drawable.draw(c.nativeCanvas)
        }
    }

    override fun onRemembered() {
        drawable.callback = callback
        drawable.setVisible(true, true)
        (drawable as? Animatable)?.start()
    }

    override fun onForgotten() = stop()
    override fun onAbandoned() = stop()

    private fun stop() {
        (drawable as? Animatable)?.stop()
        drawable.setVisible(false, false)
        drawable.callback = null
        handler.removeCallbacksAndMessages(null)
    }
}
