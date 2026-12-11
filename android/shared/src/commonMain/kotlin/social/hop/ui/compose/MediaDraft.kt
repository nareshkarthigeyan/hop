package social.hop.ui.compose

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import social.hop.media.CropSpec

/** What the composer is making: a post (text, pictures attached, a poll, a thread) or a media post (photos first). */
enum class ComposeMode { Post, Media }

/** One photo in a media post: shown at once, cropped to the post's shape with [crop] when it is shared. */
data class MediaItem(val key: Long, val bitmap: Bitmap, val crop: CropSpec = CropSpec()) {
    /** Width over height of the photo as picked. */
    val aspect: Float get() = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
}

/** List moves for the media strip. Pure, unit-tested. */
object Reorder {
    /** [list] with the item at [from] moved to [to] (both clamped to the list). */
    fun <T> moved(list: List<T>, from: Int, to: Int): List<T> {
        if (list.isEmpty()) return list
        val f = from.coerceIn(0, list.lastIndex)
        val t = to.coerceIn(0, list.lastIndex)
        if (f == t) return list
        return list.toMutableList().apply { add(t, removeAt(f)) }
    }

    /**
     * While dragging the item at [index] of [size] by [dx] px, with [step] px between neighbours: once it is more
     * than half a step past a neighbour it swaps with it. Returns the new index and the drag left over (so the item
     * stays under the finger).
     */
    fun step(index: Int, size: Int, dx: Float, step: Float): Pair<Int, Float> {
        if (step <= 0f) return index to dx
        return when {
            dx > step / 2f && index < size - 1 -> (index + 1) to (dx - step)
            dx < -step / 2f && index > 0 -> (index - 1) to (dx + step)
            else -> index to dx
        }
    }
}
