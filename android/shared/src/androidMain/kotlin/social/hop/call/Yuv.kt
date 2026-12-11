package social.hop.call

import java.nio.ByteBuffer

/** A YUV 4:2:0 plane as the camera hands it over. */
class PlaneIn(val buffer: ByteBuffer, val rowStride: Int, val pixelStride: Int)

/**
 * Turns a camera frame into an upright I420 frame of a fixed size: rotate by the
 * sensor's [rotation], centre-crop to the target aspect, scale (nearest). With [mirror] the
 * picture is flipped left to right, like a mirror. Pure, unit-tested.
 */
object Yuv {
    fun toUprightI420(
        y: PlaneIn, u: PlaneIn, v: PlaneIn,
        srcW: Int, srcH: Int, rotation: Int,
        dstW: Int, dstH: Int,
        outY: ByteArray, outU: ByteArray, outV: ByteArray,
        mirror: Boolean = false,
    ) {
        val swap = rotation == 90 || rotation == 270
        val rw = if (swap) srcH else srcW
        val rh = if (swap) srcW else srcH
        // Centre crop of the upright image to dstW:dstH.
        val cropW: Int
        val cropH: Int
        if (rw.toLong() * dstH > rh.toLong() * dstW) { cropH = rh; cropW = (rh.toLong() * dstW / dstH).toInt() } else { cropW = rw; cropH = (rw.toLong() * dstH / dstW).toInt() }
        val ox = (rw - cropW) / 2
        val oy = (rh - cropH) / 2

        fun src(rx: Int, ry: Int, out: IntArray) {
            when (rotation) {
                90 -> { out[0] = ry; out[1] = srcH - 1 - rx }
                180 -> { out[0] = srcW - 1 - rx; out[1] = srcH - 1 - ry }
                270 -> { out[0] = srcW - 1 - ry; out[1] = rx }
                else -> { out[0] = rx; out[1] = ry }
            }
        }

        val p = IntArray(2)
        for (dy in 0 until dstH) {
            val ry = oy + dy * cropH / dstH
            val row = dy * dstW
            for (dx in 0 until dstW) {
                val rx = ox + (if (mirror) dstW - 1 - dx else dx) * cropW / dstW
                src(rx, ry, p)
                outY[row + dx] = y.buffer.get(p[1] * y.rowStride + p[0] * y.pixelStride)
            }
        }
        val cw = dstW / 2
        val ch = dstH / 2
        for (dy in 0 until ch) {
            val ry = oy + (dy * 2) * cropH / dstH
            val row = dy * cw
            for (dx in 0 until cw) {
                val rx = ox + ((if (mirror) cw - 1 - dx else dx) * 2) * cropW / dstW
                src(rx, ry, p)
                val sx = p[0] / 2
                val sy = p[1] / 2
                outU[row + dx] = u.buffer.get(sy * u.rowStride + sx * u.pixelStride)
                outV[row + dx] = v.buffer.get(sy * v.rowStride + sx * v.pixelStride)
            }
        }
    }
}
