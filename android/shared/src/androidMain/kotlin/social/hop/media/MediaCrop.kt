package social.hop.media

import kotlin.math.min

/**
 * Where a photo sits in its post's frame: [zoom] (1 = the largest window of the frame's shape that fits the photo)
 * and the window's centre ([cx], [cy], as fractions of the photo's width and height). Independent of screen size and
 * of the frame's shape, so it survives a change of aspect ratio and is applied to the full photo when encoding.
 */
data class CropSpec(val zoom: Float = 1f, val cx: Float = 0.5f, val cy: Float = 0.5f)

/**
 * Pan and pinch-zoom inside a fixed frame, the same idea as the avatar crop ([CropFrame]) but for any aspect ratio.
 * Pure math, unit-tested.
 */
object MediaCrop {
    const val MAX_ZOOM = 5f

    /** The largest window of [ratio] (width / height) inside a [w] x [h] photo: width, height. */
    fun baseWindow(w: Int, h: Int, ratio: Float): Pair<Float, Float> {
        val fw = w.coerceAtLeast(1).toFloat()
        val fh = h.coerceAtLeast(1).toFloat()
        if (ratio <= 0f) return fw to fh
        return if (fw / fh > ratio) (fh * ratio) to fh else fw to (fw / ratio)
    }

    /** The crop in photo pixels for [spec] in a frame of [ratio]: left, top, right, bottom. Always inside the photo. */
    fun rect(w: Int, h: Int, ratio: Float, spec: CropSpec): FloatArray {
        val c = clamp(w, h, ratio, spec)
        val (bw, bh) = baseWindow(w, h, ratio)
        val ww = bw / c.zoom
        val wh = bh / c.zoom
        val l = c.cx * w - ww / 2f
        val t = c.cy * h - wh / 2f
        return floatArrayOf(l, t, l + ww, t + wh)
    }

    /** Keeps the zoom in 1..[MAX_ZOOM] and the window inside the photo. */
    fun clamp(w: Int, h: Int, ratio: Float, spec: CropSpec): CropSpec {
        val fw = w.coerceAtLeast(1).toFloat()
        val fh = h.coerceAtLeast(1).toFloat()
        val z = spec.zoom.coerceIn(1f, MAX_ZOOM)
        val (bw, bh) = baseWindow(w, h, ratio)
        val hx = bw / z / 2f / fw
        val hy = bh / z / 2f / fh
        return CropSpec(z, spec.cx.coerceIn(hx, 1f - hx), spec.cy.coerceIn(hy, 1f - hy))
    }

    /**
     * A gesture in a frame [viewW] px wide: pan by ([dx], [dy]) px and zoom by [zoomBy] about the frame point
     * ([fx], [fy]), which stays over the same spot of the photo.
     */
    fun transform(
        w: Int,
        h: Int,
        ratio: Float,
        spec: CropSpec,
        viewW: Float,
        dx: Float,
        dy: Float,
        zoomBy: Float,
        fx: Float,
        fy: Float,
    ): CropSpec {
        if (viewW <= 0f) return spec
        val now = clamp(w, h, ratio, spec)
        val r = rect(w, h, ratio, now)
        val perPx = (r[2] - r[0]) / viewW // photo pixels per frame pixel
        // The photo point under the focus.
        val px = r[0] + fx * perPx
        val py = r[1] + fy * perPx
        val z = (now.zoom * zoomBy).coerceIn(1f, MAX_ZOOM)
        val (bw, bh) = baseWindow(w, h, ratio)
        val nPerPx = bw / z / viewW
        val left = px - fx * nPerPx - dx * nPerPx
        val top = py - fy * nPerPx - dy * nPerPx
        val cx = (left + bw / z / 2f) / w.coerceAtLeast(1)
        val cy = (top + bh / z / 2f) / h.coerceAtLeast(1)
        return clamp(w, h, ratio, CropSpec(z, cx, cy))
    }

    /** Where to draw the photo in a [viewW] x [viewH] frame: left, top, width, height in frame pixels. */
    fun placement(w: Int, h: Int, ratio: Float, spec: CropSpec, viewW: Float): FloatArray {
        val r = rect(w, h, ratio, spec)
        val s = viewW / (r[2] - r[0]).coerceAtLeast(1e-3f)
        return floatArrayOf(-r[0] * s, -r[1] * s, w * s, h * s)
    }

    /** The crop as whole pixels inside the photo: x, y, width, height (each at least 1). */
    fun pixels(w: Int, h: Int, ratio: Float, spec: CropSpec): IntArray {
        val r = rect(w, h, ratio, spec)
        val x = r[0].toInt().coerceIn(0, (w - 1).coerceAtLeast(0))
        val y = r[1].toInt().coerceIn(0, (h - 1).coerceAtLeast(0))
        val cw = (r[2] - r[0]).toInt().coerceIn(1, (w - x).coerceAtLeast(1))
        val ch = (r[3] - r[1]).toInt().coerceIn(1, (h - y).coerceAtLeast(1))
        return intArrayOf(x, y, min(cw, w), min(ch, h))
    }
}
