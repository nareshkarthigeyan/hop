package social.hop.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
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

/** Android side: decode, crop, scale and encode to WebP. */
object ImageCodec {

    @Suppress("DEPRECATION")
    fun webp(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        bitmap.compress(format, quality.coerceIn(0, 100), out)
        return out.toByteArray()
    }

    /** Decodes [uri] with its long edge near [maxEdge] (respecting EXIF rotation on API 28+). */
    fun decode(context: Context, uri: Uri, maxEdge: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val (w, h) = ImageBudget.fitWithin(info.size.width, info.size.height, maxEdge)
                decoder.setTargetSize(w, h)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error("Couldn't read that image")
        // Below API 28 the camera's EXIF rotation isn't applied by the decoder.
        val degrees = runCatching {
            context.contentResolver.openInputStream(uri)?.use { exifDegrees(android.media.ExifInterface(it)) }
        }.getOrNull() ?: 0
        val upright = if (degrees == 0) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        return scaleToFit(upright, maxEdge)
    }

    private fun exifDegrees(exif: android.media.ExifInterface): Int = when (exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    /** The [crop] window (x, y, width, height in [source] pixels) as its own bitmap. */
    fun crop(source: Bitmap, crop: IntArray): Bitmap {
        if (crop[0] == 0 && crop[1] == 0 && crop[2] == source.width && crop[3] == source.height) return source
        return Bitmap.createBitmap(source, crop[0], crop[1], crop[2], crop[3])
    }

    fun decodeBytes(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun scaleToFit(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val (w, h) = ImageBudget.fitWithin(bitmap.width, bitmap.height, maxEdge)
        return if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    /** A post image: WebP, long edge ≤ 1280, ≤ 200 KB, plus a ≤ 32 px preview ≤ 1200 bytes. */
    fun postImage(source: Bitmap): ImageInput {
        val (full, w, h) = ImageBudget.encodeImage(source.width, source.height) { tw, th, q ->
            webp(scaled(source, tw, th), q)
        }
        val preview = ImageBudget.encodePreview(w, h) { tw, th, q -> webp(scaled(source, tw, th), q) }
        return ImageInput(full.bytes, preview.bytes, w, h, "image/webp")
    }

    private val scaledCache = HashMap<Long, Bitmap>()

    private fun scaled(src: Bitmap, w: Int, h: Int): Bitmap = synchronized(scaledCache) {
        if (w == src.width && h == src.height) return src
        val key = (System.identityHashCode(src).toLong() shl 32) or (w.toLong() shl 16) or h.toLong()
        scaledCache.getOrPut(key) {
            if (scaledCache.size > 6) scaledCache.clear()
            Bitmap.createScaledBitmap(src, w, h, true)
        }
    }

    /**
     * A group photo: [crop] (in [source] pixels) scaled to a 640×640 square and encoded
     * like a post image (WebP ≤ 200 KB plus a tiny preview). It travels as an encrypted
     * chat attachment, so only members can see it.
     */
    fun groupPhoto(source: Bitmap, crop: RectF): ImageInput {
        val side = 640
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val m = Matrix().apply { setRectToRect(crop, RectF(0f, 0f, side.toFloat(), side.toFloat()), Matrix.ScaleToFit.FILL) }
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(source, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG))
        return postImage(out)
    }

    /**
     * Crops [crop] (in [source] pixels) and scales it to a 96×96 avatar, encoded as
     * WebP under 4096 bytes.
     */
    fun avatar(source: Bitmap, crop: RectF): Encoded {
        val side = Limits.AVATAR_SIDE
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val m = Matrix().apply { setRectToRect(crop, RectF(0f, 0f, side.toFloat(), side.toFloat()), Matrix.ScaleToFit.FILL) }
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(source, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG))
        return ImageBudget.encodeAvatar { q -> webp(out, q) }
    }
}
