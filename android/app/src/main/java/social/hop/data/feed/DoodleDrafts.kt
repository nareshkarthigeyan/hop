package social.hop.data.feed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * #124: the doodle of a saved post draft, as a PNG in the app's own files (never published,
 * never backed up elsewhere). One file per draft id; files of drafts that are gone are removed
 * whenever one is saved.
 */
class DoodleDrafts(private val dir: File?) {
    private fun file(id: String): File? = dir?.let { File(it, id.filter { c -> c.isLetterOrDigit() || c == '-' || c == '_' } + ".png") }

    fun save(id: String, bitmap: Bitmap, keep: Collection<String>) {
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            file(id)?.outputStream()?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val wanted = (keep + id).mapNotNull { file(it)?.name }.toSet()
            d.listFiles()?.filter { it.name !in wanted }?.forEach { it.delete() }
        }
    }

    fun load(id: String): Bitmap? = file(id)?.takeIf { it.isFile }?.let { f -> runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() }

    fun delete(id: String) {
        runCatching { file(id)?.delete() }
    }
}
