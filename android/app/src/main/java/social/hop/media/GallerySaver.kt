package social.hop.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Saves a photo to the phone's gallery, in Pictures/Hop. */
object GallerySaver {
    /** Below Android 10 saving needs a storage permission the app doesn't ask for, so it isn't offered. */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** [mime] is the image's own type (Hop stores WebP unless the sender chose JPEG or PNG). */
    suspend fun save(context: Context, bytes: ByteArray, name: String, mime: String = "image/webp"): Boolean {
        if (!supported) return false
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
