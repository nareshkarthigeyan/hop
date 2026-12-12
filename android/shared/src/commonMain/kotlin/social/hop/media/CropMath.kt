package social.hop.media

import kotlin.math.max
import kotlin.math.min

/**
 * Square crop over an image: the image is scaled by [scale] and placed with its
 * top-left at ([x], [y]) relative to a square viewport of side [side]. The image
 * always covers the viewport. Pure math, unit-tested.
 */
data class CropFrame(
    val imageW: Int,
    val imageH: Int,
    val side: Float,
    val scale: Float,
    val x: Float,
    val y: Float,
) {
    val minScale: Float get() = side / min(imageW, imageH)
    val maxScale: Float get() = minScale * MAX_ZOOM

    /** The crop in image pixels: left, top, right, bottom. */
    fun cropRect(): FloatArray {
        val l = -x / scale
        val t = -y / scale
        return floatArrayOf(l, t, l + side / scale, t + side / scale)
    }

    /** Pans by (dx, dy) and zooms by [zoom] about the viewport point (fx, fy), then clamps. */
    fun transform(dx: Float, dy: Float, zoom: Float, fx: Float, fy: Float): CropFrame {
        val newScale = (scale * zoom).coerceIn(minScale, maxScale)
        val k = newScale / scale
        // Keep the image point under the focus fixed while zooming.
        val nx = fx - (fx - x) * k + dx
        val ny = fy - (fy - y) * k + dy
        return copy(scale = newScale, x = nx, y = ny).clamped()
    }

    fun clamped(): CropFrame {
        val s = scale.coerceIn(minScale, maxScale)
        val w = imageW * s
        val h = imageH * s
        return copy(scale = s, x = x.coerceIn(min(0f, side - w), 0f), y = y.coerceIn(min(0f, side - h), 0f))
    }

    companion object {
        const val MAX_ZOOM = 5f

        /** Fills the viewport, centred. */
        fun initial(imageW: Int, imageH: Int, side: Float): CropFrame {
            val s = side / min(imageW, imageH)
            return CropFrame(imageW, imageH, side, s, (side - imageW * s) / 2f, (side - imageH * s) / 2f)
        }
    }
}

/** Guards against a degenerate viewport while layout is still measuring. */
internal fun safeSide(px: Float): Float = max(1f, px)
