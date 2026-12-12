package social.hop.media

import kotlin.math.max
import kotlin.math.roundToInt
import social.hop.data.model.ImageInput
import social.hop.data.model.Limits

/** The result of squeezing an image under a byte budget. */
class Encoded(val bytes: ByteArray, val quality: Int)

/**
 * Size rules for everything Hop encodes, kept free of Android types so the
 * bounds are unit-tested on the JVM.
 */
object ImageBudget {

    /** Scales (w, h) so the long edge is at most [maxEdge], keeping the aspect ratio. Never upscales. */
    fun fitWithin(w: Int, h: Int, maxEdge: Int): Pair<Int, Int> {
        require(w > 0 && h > 0 && maxEdge > 0)
        val long = max(w, h)
        if (long <= maxEdge) return w to h
        val s = maxEdge.toDouble() / long
        return (w * s).roundToInt().coerceAtLeast(1) to (h * s).roundToInt().coerceAtLeast(1)
    }

    /**
     * Encodes at decreasing quality until the result fits in [limit] bytes. Returns
     * the first (highest-quality) result that fits, or null if even the lowest
     * quality is too big (the caller then shrinks the image).
     */
    fun encodeUnder(limit: Int, qualities: List<Int>, encode: (quality: Int) -> ByteArray): Encoded? {
        for (q in qualities) {
            val bytes = encode(q)
            if (bytes.size <= limit) return Encoded(bytes, q)
        }
        return null
    }

    /** Avatars aim for 2–3 KB: start high and step down until under the 4096-byte cap. */
    val AVATAR_QUALITIES: List<Int> = (90 downTo 10 step 5).toList()
    val IMAGE_QUALITIES: List<Int> = listOf(88, 82, 76, 70, 62, 54, 46, 38, 30)
    val PREVIEW_QUALITIES: List<Int> = listOf(60, 45, 30, 20, 10, 5)

    /**
     * Full image: long edge ≤ [Limits.IMAGE_LONG_EDGE], ≤ [Limits.IMAGE_MAX_BYTES]. If the
     * lowest quality still doesn't fit, the long edge shrinks by 20 % and it tries again.
     * [encode] gets (width, height, quality).
     */
    fun encodeImage(w: Int, h: Int, encode: (Int, Int, Int) -> ByteArray): Triple<Encoded, Int, Int> {
        var edge = Limits.IMAGE_LONG_EDGE
        while (true) {
            val (tw, th) = fitWithin(w, h, edge)
            encodeUnder(Limits.IMAGE_MAX_BYTES, IMAGE_QUALITIES) { q -> encode(tw, th, q) }?.let { return Triple(it, tw, th) }
            check(edge > 64) { "image can't be made small enough" }
            edge = (edge * 0.8).toInt()
        }
    }

    fun encodePreview(w: Int, h: Int, encode: (Int, Int, Int) -> ByteArray): Encoded {
        var edge = Limits.PREVIEW_LONG_EDGE
        while (true) {
            val (tw, th) = fitWithin(w, h, edge)
            encodeUnder(Limits.PREVIEW_MAX_BYTES, PREVIEW_QUALITIES) { q -> encode(tw, th, q) }?.let { return it }
            check(edge > 4)
            edge -= 4
        }
    }

    fun encodeAvatar(encode: (Int) -> ByteArray): Encoded =
        encodeUnder(Limits.AVATAR_MAX_BYTES, AVATAR_QUALITIES, encode) ?: Encoded(encode(1), 1).also {
            check(it.bytes.size <= Limits.AVATAR_MAX_BYTES) { "avatar too large" }
        }
}
