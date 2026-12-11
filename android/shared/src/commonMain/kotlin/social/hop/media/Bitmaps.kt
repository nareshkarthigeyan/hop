package social.hop.media

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import social.hop.data.model.ImageInput

/**
 * A decoded picture in memory (Android: `android.graphics.Bitmap`; desktop: a Skia bitmap).
 * Shared code decodes, scales and encodes through [ImageCodec] and draws [asImageBitmap].
 */
expect class Bitmap

expect val Bitmap.width: Int
expect val Bitmap.height: Int

/** For drawing with Compose. */
expect fun Bitmap.asImageBitmap(): ImageBitmap

/** Back from Compose (a copy where the platform needs one). */
expect fun ImageBitmap.asBitmap(): Bitmap

/** Frees the pixels early where the platform supports it. */
expect fun Bitmap.recycle()

/** Encoded image bytes of a bitmap, for saving (WebP on Android, PNG on the desktop). */
expect fun Bitmap.encodeForStorage(): ByteArray

/** Decode, crop, scale and encode to WebP, within [ImageBudget]'s sizes. */
expect object ImageCodec {
    fun webp(bitmap: Bitmap, quality: Int): ByteArray

    /** The [crop] window (x, y, width, height in [source] pixels) as its own bitmap. */
    fun crop(source: Bitmap, crop: IntArray): Bitmap

    fun decodeBytes(bytes: ByteArray, maxEdge: Int): Bitmap?

    /** Decodes the picture at [uri] (a content: or file: URI), long edge near [maxEdge]. */
    fun decodeUri(context: social.hop.platform.PlatformContext, uri: String, maxEdge: Int): Bitmap?

    fun scaleToFit(bitmap: Bitmap, maxEdge: Int): Bitmap

    /** A post image: WebP, long edge ≤ 1280, ≤ 200 KB, plus a ≤ 32 px preview ≤ 1200 bytes. */
    fun postImage(source: Bitmap): ImageInput

    /** A 640×640 group photo from [crop] (in [source] pixels). */
    fun groupPhoto(source: Bitmap, crop: Rect): ImageInput

    /** A 96×96 avatar from [crop] (in [source] pixels), WebP under 4096 bytes. */
    fun avatar(source: Bitmap, crop: Rect): Encoded

    /** A tiny post preview made smooth for showing large (where the platform cannot blur on draw). */
    fun softPreview(decoded: Bitmap): Bitmap
}
