package social.hop.ui.files

import com.sun.jna.Library
import com.sun.jna.Native
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import social.hop.AppContainer
import social.hop.data.FileOfferCard
import social.hop.data.FileState
import social.hop.data.FileTransfer
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.platform.keyValues

/**
 * Direct file transfer on the computer: the phone's FileTransfers with files instead of content
 * URIs. The core takes file descriptors (opened here with the C library, so the core owns and
 * closes them); downloads go to ~/Downloads/Hop or a folder the person picked, as
 * "name.part" until complete. Windows needs the core's path functions (after the 0.9.1 merge).
 */
class FileTransfers private constructor(private val container: AppContainer) {
    private val _all = MutableStateFlow<List<FileTransfer>>(emptyList())
    val all: StateFlow<List<FileTransfer>> = _all.asStateFlow()
    private val prefs = container.context?.keyValues("files")
    private val reload = social.hop.ui.messages.SerialReload(container.scope) { refresh() }

    init {
        container.scope.launch {
            container.backend.events.collect { e ->
                if (e is HopEvent.FileTransfer || e is HopEvent.StatusChanged) reload.request()
            }
        }
        reload.request()
    }

    fun forCard(card: String): FileTransfer? = _all.value.firstOrNull { it.card == card }

    private suspend fun refresh() {
        val list = runCatching { container.backend.fileTransfers() }.getOrNull() ?: return
        _all.value = list
        for (t in list) {
            val saved = record(t.id) ?: continue
            when {
                t.state == FileState.Done && t.incoming && saved.optBoolean("p") -> publish(t.id, saved)
                (t.state == FileState.Cancelled || t.state == FileState.Failed || t.state == FileState.Declined) && t.incoming && saved.optBoolean("p") -> discard(t.id, saved)
                t.state == FileState.NeedsFile && !saved.optBoolean("tried") -> reopen(t, saved)
            }
        }
    }

    // ---- sending ----

    /** Offers each of [files] (picked, or dropped on the chat) to friend [chat]. Returns how many went. */
    suspend fun send(chat: FeedId, files: List<File>): Int {
        var sent = 0
        for (f in files) {
            if (!f.isFile) continue
            val mime = withContext(Dispatchers.IO) { runCatching { Files.probeContentType(f.toPath()) }.getOrNull() } ?: mimeOf(f.name)
            val fd = withContext(Dispatchers.IO) { openFd(f, write = false) } ?: continue
            val t = container.backend.fileOffer(chat, fd, f.name, mime)
            remember(t.id, JSONObject().put("s", f.path))
            sent++
        }
        reload.request()
        return sent
    }

    // ---- receiving ----

    fun saveFolder(): File? = prefs?.getString("folder", null)?.let(::File)?.takeIf { it.isDirectory }

    fun setSaveFolder(dir: File?) {
        prefs?.edit()?.apply { if (dir == null) remove("folder") else putString("folder", dir.path) }?.apply()
    }

    fun saveFolderLabel(): String = saveFolder()?.name ?: DOWNLOADS_LABEL

    suspend fun accept(chat: FeedId, card: String, offer: FileOfferCard) {
        val part = withContext(Dispatchers.IO) { createDestination(offer.name) }
        val fd = withContext(Dispatchers.IO) { openFd(part, write = true) }
            ?: throw social.hop.data.model.HopException.Unavailable("Couldn't create the file")
        remember(offer.id, JSONObject().put("d", part.path).put("p", true).put("w", saveFolderLabel()))
        try {
            container.backend.fileAccept(chat, card, fd)
        } catch (e: Exception) {
            discard(offer.id, record(offer.id) ?: JSONObject())
            throw e
        }
        reload.request()
    }

    suspend fun decline(chat: FeedId, card: String) {
        container.backend.fileDecline(chat, card)
        reload.request()
    }

    suspend fun pause(id: String) { container.backend.filePause(id); reload.request() }
    suspend fun resume(id: String) { container.backend.fileResume(id); reload.request() }
    suspend fun cancel(id: String) { container.backend.fileCancel(id); reload.request() }

    fun savedFile(id: String): File? = record(id)?.optString("d")?.takeIf { it.isNotEmpty() }?.let(::File)

    fun savedWhere(id: String): String = record(id)?.optString("w")?.takeIf { it.isNotEmpty() } ?: DOWNLOADS_LABEL

    /** The file on this computer: the saved download, or the one being sent. */
    fun localFile(id: String): File? = savedFile(id)?.takeIf { it.isFile } ?: record(id)?.optString("s")?.takeIf { it.isNotEmpty() }?.let(::File)

    /** A small preview of a picture on this computer. Slow: call off the main thread. */
    fun thumbnail(id: String, mime: String, px: Int = 320): social.hop.media.Bitmap? {
        if (!mime.startsWith("image/")) return null
        val f = localFile(id)?.takeIf { it.isFile && it.length() < 40L * 1024 * 1024 } ?: return null
        return runCatching { social.hop.media.ImageCodec.decodeBytes(f.readBytes(), px) }.getOrNull()
    }

    // ---- where files live ----

    private fun record(id: String): JSONObject? = prefs?.getString(id, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun remember(id: String, o: JSONObject) {
        val merged = record(id) ?: JSONObject()
        o.keys().forEach { merged.put(it, o.get(it)) }
        prefs?.edit()?.putString(id, merged.toString())?.apply()
    }

    private fun createDestination(name: String): File {
        val dir = (saveFolder() ?: File(System.getProperty("user.home"), "Downloads/Hop")).apply { mkdirs() }
        val safe = safeName(name)
        val final = unique(dir, safe)
        return File(dir, final.name + ".part").also { it.createNewFile() }
    }

    /** A finished download loses its ".part". */
    private fun publish(id: String, saved: JSONObject) {
        val part = saved.optString("d").takeIf { it.isNotEmpty() }?.let(::File) ?: return
        val dest = if (part.name.endsWith(".part")) unique(part.parentFile, part.name.removeSuffix(".part")) else part
        if (part != dest) runCatching { Files.move(part.toPath(), dest.toPath()) }
        remember(id, JSONObject().put("p", false).put("d", dest.path))
    }

    private fun discard(id: String, saved: JSONObject) {
        saved.optString("d").takeIf { it.isNotEmpty() }?.let { runCatching { File(it).delete() } }
        remember(id, JSONObject().put("p", false).put("d", ""))
    }

    private suspend fun reopen(t: FileTransfer, saved: JSONObject) {
        remember(t.id, JSONObject().put("tried", true))
        val f = (if (t.incoming) saved.optString("d") else saved.optString("s")).takeIf { it.isNotEmpty() }?.let(::File) ?: return
        val fd = withContext(Dispatchers.IO) { openFd(f, write = t.incoming) } ?: return
        runCatching { container.backend.fileReopen(t.id, fd) }
        remember(t.id, JSONObject().put("tried", false))
    }

    private interface LibC : Library {
        fun open(path: String, flags: Int, mode: Int): Int
    }

    companion object {
        const val DOWNLOADS_LABEL = "Downloads/Hop"

        @Volatile private var instance: FileTransfers? = null

        fun of(container: AppContainer): FileTransfers =
            instance?.takeIf { it.container === container } ?: synchronized(this) {
                instance?.takeIf { it.container === container } ?: FileTransfers(container).also { instance = it }
            }

        private val libc: LibC? by lazy {
            if (System.getProperty("os.name").startsWith("Windows")) null else runCatching { Native.load("c", LibC::class.java) }.getOrNull()
        }

        /** A file descriptor the core takes over (and closes). Null on Windows for now. */
        fun openFd(f: File, write: Boolean): Int? {
            val c = libc ?: return null
            val mac = System.getProperty("os.name").startsWith("Mac")
            // O_RDONLY 0, O_RDWR 2, O_CLOEXEC: 0x1000000 on macOS, 0x80000 on Linux.
            val flags = (if (write) 2 else 0) or (if (mac) 0x1000000 else 0x80000)
            return c.open(f.path, flags, 420).takeIf { it >= 0 }
        }

        fun safeName(name: String): String =
            name.replace('/', '_').replace('\\', '_').replace('\u0000', '_').trim().trimStart('.').take(120).ifBlank { "file" }

        /** [name] in [dir], or "name (1).ext", "name (2).ext"… if taken (".part" files count). */
        fun unique(dir: File, name: String): File {
            val base = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
            var f = File(dir, name)
            var n = 1
            while (f.exists() || File(dir, f.name + ".part").exists()) f = File(dir, "$base ($n)$ext").also { n++ }
            return f
        }

        fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}
