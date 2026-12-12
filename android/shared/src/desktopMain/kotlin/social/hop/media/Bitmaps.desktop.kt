package social.hop.media

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import social.hop.data.model.ImageInput
import social.hop.data.model.Limits

/** A decoded picture: an immutable Skia image. */
actual class Bitmap(val image: Image)

actual val Bitmap.width: Int get() = image.width
actual val Bitmap.height: Int get() = image.height

actual fun Bitmap.asImageBitmap(): ImageBitmap = image.toComposeImageBitmap()

actual fun ImageBitmap.asBitmap(): Bitmap = Bitmap(Image.makeFromBitmap(asSkiaBitmap()))

actual fun Bitmap.recycle() = image.close()

actual fun Bitmap.encodeForStorage(): ByteArray = image.encodeToData(EncodedImageFormat.PNG)!!.bytes

private val smooth: SamplingMode = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

/** Draws [source]'s [src] rectangle into a new [w]×[h] image over [background] (if any). */
private fun draw(source: Image, src: Rect, w: Int, h: Int, background: Int? = null): Image {
    val surface = Surface.makeRasterN32Premul(w, h)
    val canvas: Canvas = surface.canvas
    background?.let { canvas.clear(it) }
    canvas.drawImageRect(
        source,
        org.jetbrains.skia.Rect.makeLTRB(src.left, src.top, src.right, src.bottom),
        org.jetbrains.skia.Rect.makeWH(w.toFloat(), h.toFloat()),
        smooth, Paint().apply { isAntiAlias = true }, true,
    )
    return surface.makeImageSnapshot()
}

actual object ImageCodec {
    actual fun webp(bitmap: Bitmap, quality: Int): ByteArray =
        bitmap.image.encodeToData(EncodedImageFormat.WEBP, quality.coerceIn(0, 100))!!.bytes

    actual fun crop(source: Bitmap, crop: IntArray): Bitmap {
        if (crop[0] == 0 && crop[1] == 0 && crop[2] == source.width && crop[3] == source.height) return source
        val r = Rect(crop[0].toFloat(), crop[1].toFloat(), (crop[0] + crop[2]).toFloat(), (crop[1] + crop[3]).toFloat())
        return Bitmap(draw(source.image, r, crop[2], crop[3]))
    }

    actual fun decodeBytes(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val img = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return null
        if (img.width <= 0) return null
        return scaleToFit(Bitmap(img), maxEdge)
    }

    actual fun decodeUri(context: social.hop.platform.PlatformContext, uri: String, maxEdge: Int): Bitmap? = runCatching {
        val file = if (uri.startsWith("file:")) java.io.File(java.net.URI(uri)) else java.io.File(uri)
        decodeBytes(file.readBytes(), maxEdge)
    }.getOrNull()

    actual fun scaleToFit(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val (w, h) = ImageBudget.fitWithin(bitmap.width, bitmap.height, maxEdge)
        return if (w == bitmap.width && h == bitmap.height) bitmap else scaled(bitmap, w, h)
    }

    private fun scaled(src: Bitmap, w: Int, h: Int): Bitmap =
        if (w == src.width && h == src.height) src
        else Bitmap(draw(src.image, Rect(0f, 0f, src.width.toFloat(), src.height.toFloat()), w, h))

    actual fun postImage(source: Bitmap): ImageInput {
        val (full, w, h) = ImageBudget.encodeImage(source.width, source.height) { tw, th, q -> webp(scaled(source, tw, th), q) }
        val preview = ImageBudget.encodePreview(w, h) { tw, th, q -> webp(scaled(source, tw, th), q) }
        return ImageInput(full.bytes, preview.bytes, w, h, "image/webp")
    }

    actual fun groupPhoto(source: Bitmap, crop: Rect): ImageInput =
        postImage(Bitmap(draw(source.image, crop, 640, 640, Color.WHITE)))

    actual fun avatar(source: Bitmap, crop: Rect): Encoded {
        val out = Bitmap(draw(source.image, crop, Limits.AVATAR_SIDE, Limits.AVATAR_SIDE, Color.WHITE))
        return ImageBudget.encodeAvatar { q -> webp(out, q) }
    }

    /** Skia filters smoothly when it scales up, so previews need no extra blur. */
    actual fun softPreview(decoded: Bitmap): Bitmap = decoded
}
