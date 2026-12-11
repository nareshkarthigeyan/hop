package social.hop.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Saves a photo to the phone's gallery, in Pictures/Hop. */
actual object GallerySaver {
    /** Below Android 10 saving needs a storage permission the app doesn't ask for, so it isn't offered. */
    actual val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** The image's type from its first bytes: Hop sends WebP, but a peer may send JPEG or PNG. */
    fun sniff(bytes: ByteArray): Pair<String, String> {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xff else -1
        return when {
            at(0) == 0xff && at(1) == 0xd8 -> "image/jpeg" to "jpg"
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4e && at(3) == 0x47 -> "image/png" to "png"
            else -> "image/webp" to "webp"
        }
    }

    /** Saves [bytes] as `[baseName].<ext>`, the extension and type taken from the bytes themselves. */
    actual suspend fun save(context: Context, bytes: ByteArray, baseName: String): Boolean {
        if (!supported) return false
        val (mime, ext) = sniff(bytes)
        val name = "$baseName.$ext"
        return withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Hop")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no gallery")
                try {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
                    resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            }.isSuccess
        }
    }
}
