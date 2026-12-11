package social.hop.ui.photo

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width

/**
 * The shapes a media post can take, like Instagram's. [value] is width over height; null keeps each photo's own
 * shape. Each photo is then moved and zoomed inside that frame (social.hop.media.MediaCrop).
 */
enum class PhotoRatio(val label: String, val value: Float?) {
    Original("Original", null),
    Square("1:1", 1f),
    Portrait("4:5", 0.8f),
    Landscape("16:9", 16f / 9f),
}

object PhotoCrop {
    /** The largest centred rectangle of [ratio] (width / height) inside a [w] x [h] image: x, y, width, height. */
    fun centerRect(w: Int, h: Int, ratio: Float): IntArray {
        if (w <= 0 || h <= 0 || ratio <= 0f) return intArrayOf(0, 0, w.coerceAtLeast(0), h.coerceAtLeast(0))
        val cw: Int
        val ch: Int
        if (w.toFloat() / h > ratio) {
            ch = h
            cw = (h * ratio).toInt().coerceIn(1, w)
        } else {
            cw = w
            ch = (w / ratio).toInt().coerceIn(1, h)
        }
        return intArrayOf((w - cw) / 2, (h - ch) / 2, cw, ch)
    }

    /** Crops to [ratio] around the centre; null keeps the photo whole. */
    fun apply(src: Bitmap, ratio: Float?): Bitmap {
        if (ratio == null) return src
        val r = centerRect(src.width, src.height, ratio)
        return social.hop.media.ImageCodec.crop(src, r)
    }
}
