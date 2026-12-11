package social.hop.media

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import social.hop.platform.PlatformContext

/** Saves into ~/Pictures/Hop. */
actual object GallerySaver {
    actual val supported: Boolean get() = true

    actual suspend fun save(context: PlatformContext, bytes: ByteArray, baseName: String): Boolean = withContext(Dispatchers.IO) {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xff else -1
        val ext = when {
            at(0) == 0xff && at(1) == 0xd8 -> "jpg"
            at(0) == 0x89 && at(1) == 0x50 -> "png"
            else -> "webp"
        }
        runCatching {
            val dir = File(System.getProperty("user.home"), "Pictures/Hop").apply { mkdirs() }
            var f = File(dir, "$baseName.$ext")
            var n = 1
            while (f.exists()) f = File(dir, "$baseName-${n++}.$ext")
            f.writeBytes(bytes)
            true
        }.getOrDefault(false)
    }
}
