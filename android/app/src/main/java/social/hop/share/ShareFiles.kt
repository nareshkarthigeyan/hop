package social.hop.share

import android.content.Context
import androidx.core.net.toUri
import java.io.File

/**
 * Copies shared pictures into Hop's cache as soon as they arrive. The read grant
 * that came with the share ends with the activity that received it; a copy
 * survives onboarding, rotation and the composer opening later.
 */
object ShareFiles {
    /** Larger files are skipped: post images are re-encoded to ≤ 200 KB anyway. */
    private const val MAX_BYTES = 40L * 1024 * 1024
    private const val DIR = "shared"

    /** Returns file:// URIs of the copies, in order; unreadable or oversized items are skipped. */
    fun stage(context: Context, uris: List<String>): List<String> {
        val dir = File(context.cacheDir, DIR)
        dir.deleteRecursively()
        dir.mkdirs()
        return uris.mapIndexedNotNull { i, s ->
            runCatching {
                val out = File(dir, "share-$i-${System.nanoTime()}")
                val copied = context.contentResolver.openInputStream(s.toUri())?.use { input ->
                    out.outputStream().use { output -> copyCapped(input, output) }
                } ?: return@runCatching null
                if (copied < 0) {
                    out.delete()
                    null
                } else {
                    out.toUri().toString()
                }
            }.getOrNull()
        }
    }

    /** Bytes copied, or -1 if the input was larger than [MAX_BYTES]. */
    private fun copyCapped(input: java.io.InputStream, output: java.io.OutputStream): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return total
            total += n
            if (total > MAX_BYTES) return -1
            output.write(buf, 0, n)
        }
    }
}
