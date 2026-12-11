package social.hop.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.compose.ui.geometry.Rect
import java.io.ByteArrayOutputStream
import kotlin.math.max
import social.hop.data.model.ImageInput
import social.hop.data.model.Limits

/** Android side: decode, crop, scale and encode to WebP. */
actual object ImageCodec {

    @Suppress("DEPRECATION")
    actual fun webp(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        bitmap.compress(format, quality.coerceIn(0, 100), out)
        return out.toByteArray()
    }

    /** Decodes [uri] with its long edge near [maxEdge] (respecting EXIF rotation on API 28+). */
    actual fun decodeUri(context: Context, uri: String, maxEdge: Int): Bitmap? = runCatching { decode(context, Uri.parse(uri), maxEdge) }.getOrNull()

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
    actual fun crop(source: Bitmap, crop: IntArray): Bitmap {
        if (crop[0] == 0 && crop[1] == 0 && crop[2] == source.width && crop[3] == source.height) return source
        return Bitmap.createBitmap(source, crop[0], crop[1], crop[2], crop[3])
    }

    actual fun decodeBytes(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    actual fun scaleToFit(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val (w, h) = ImageBudget.fitWithin(bitmap.width, bitmap.height, maxEdge)
        return if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    /** A post image: WebP, long edge ≤ 1280, ≤ 200 KB, plus a ≤ 32 px preview ≤ 1200 bytes. */
    actual fun postImage(source: Bitmap): ImageInput {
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
    actual fun groupPhoto(source: Bitmap, crop: Rect): ImageInput = groupPhoto(source, crop.toRectF())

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
    actual fun avatar(source: Bitmap, crop: Rect): Encoded = avatar(source, crop.toRectF())

    fun avatar(source: Bitmap, crop: RectF): Encoded {
        val side = Limits.AVATAR_SIDE
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val m = Matrix().apply { setRectToRect(crop, RectF(0f, 0f, side.toFloat(), side.toFloat()), Matrix.ScaleToFit.FILL) }
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(source, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG))
        return ImageBudget.encodeAvatar { q -> webp(out, q) }
    }

    actual fun softPreview(decoded: Bitmap): Bitmap = if (Build.VERSION.SDK_INT >= 31) decoded else softened(decoded)

    private fun softened(src: Bitmap): Bitmap {
        // Upscale a little first so the blur has room, then blur the pixels.
        val w = (src.width * 2).coerceAtMost(96)
        val h = (src.height * w / src.width.coerceAtLeast(1)).coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        StackBlur.blur(px, w, h, radius = 6)
        scaled.setPixels(px, 0, w, 0, 0, w, h)
        return scaled
    }
}

private fun Rect.toRectF() = RectF(left, top, right, bottom)
