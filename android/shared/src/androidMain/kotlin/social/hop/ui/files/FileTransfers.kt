package social.hop.ui.files

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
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
import java.io.File

/**
 * money lane (#94): the app's side of direct file transfer. The core moves verified chunks phone
 * to phone; this hands it file descriptors (to send from, to save into), remembers where each
 * file lives so a transfer survives an app restart, and publishes finished downloads.
 *
 * Saved files go to Downloads/Hop (MediaStore, hidden while incomplete) or a folder the person
 * picked (Storage Access Framework).
 */
class FileTransfers private constructor(private val container: AppContainer) {
    private val _all = MutableStateFlow<List<FileTransfer>>(emptyList())
    val all: StateFlow<List<FileTransfer>> = _all.asStateFlow()
    private val context: Context? get() = container.context
    private val prefs get() = context?.getSharedPreferences("files", Context.MODE_PRIVATE)
    private val reload = social.hop.ui.messages.SerialReload(container.scope) { refresh() }

    init {
        container.scope.launch {
            container.backend.events.collect { e ->
                if (e is HopEvent.FileTransfer || e is HopEvent.StatusChanged) reload.request()
            }
        }
        reload.request()
    }

    /** Transfers about the offer on [card] (one per phone). */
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

    /** Offers each of [uris] (from the system picker) to friend [chat]. Returns how many went. */
    suspend fun send(chat: FeedId, uris: List<Uri>): Int {
        val ctx = context ?: return 0
        var sent = 0
        for (uri in uris) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val (name, _) = nameAndSize(ctx, uri)
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            val fd = withContext(Dispatchers.IO) { ctx.contentResolver.openFileDescriptor(uri, "r")?.detachFd() } ?: continue
            val t = container.backend.fileOffer(chat, fd, name, mime)
            remember(t.id, JSONObject().put("s", uri.toString()))
            sent++
        }
        reload.request()
        return sent
    }

    // ---- receiving ----

    /** Where new files go: a picked folder (tree uri), or null for Downloads/Hop. */
    fun saveFolder(): Uri? = prefs?.getString("folder", null)?.let(Uri::parse)

    fun setSaveFolder(tree: Uri?) {
        val ctx = context ?: return
        if (tree != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
        prefs?.edit()?.apply { if (tree == null) remove("folder") else putString("folder", tree.toString()) }?.apply()
    }

    /** A short name for where files are saved: "Downloads/Hop" or the folder's name. */
    fun saveFolderLabel(): String = saveFolder()?.let { DocumentsContract.getTreeDocumentId(it).substringAfterLast(':').ifBlank { "Chosen folder" } } ?: DOWNLOADS_LABEL

    /** Accepts [offer] (on [card] from friend [chat]): makes the destination, then starts. */
    suspend fun accept(chat: FeedId, card: String, offer: FileOfferCard) {
        val ctx = context ?: throw social.hop.data.model.HopException.Unavailable("Can't save files right now")
        val (uri, pending) = withContext(Dispatchers.IO) { createDestination(ctx, offer.name, offer.mime) }
        val fd = withContext(Dispatchers.IO) { ctx.contentResolver.openFileDescriptor(uri, "rw")?.detachFd() }
            ?: throw social.hop.data.model.HopException.Unavailable("Couldn't create the file")
        remember(offer.id, JSONObject().put("d", uri.toString()).put("p", pending).put("w", saveFolderLabel()))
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

    /** The saved file of a finished download, to open or share. */
    fun savedUri(id: String): Uri? = record(id)?.optString("d")?.takeIf { it.isNotEmpty() }?.let(Uri::parse)

    /** Where a download was saved ("Downloads/Hop" or the picked folder's name). */
    fun savedWhere(id: String): String = record(id)?.optString("w")?.takeIf { it.isNotEmpty() } ?: DOWNLOADS_LABEL

    /** The file on this phone: the saved download, or the one being sent. */
    fun localUri(id: String): Uri? = savedUri(id) ?: record(id)?.optString("s")?.takeIf { it.isNotEmpty() }?.let(Uri::parse)

    /**
     * A small preview of an image or video on this phone (null for other files, or when it
     * can't be read). Slow: call off the main thread.
     */
    fun thumbnail(id: String, mime: String, px: Int = 320): android.graphics.Bitmap? {
        val ctx = context ?: return null
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) return null
        val uri = localUri(id) ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ctx.contentResolver.loadThumbnail(uri, android.util.Size(px, px), null)
            } else if (mime.startsWith("video/")) {
                android.media.MediaMetadataRetriever().run {
                    try { setDataSource(ctx, uri); frameAtTime } finally { release() }
                }
            } else {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) sample *= 2
                ctx.contentResolver.openInputStream(uri)?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                }
            }
        }.getOrNull()
    }

    // ---- where files live ----

    private fun record(id: String): JSONObject? = prefs?.getString(id, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun remember(id: String, o: JSONObject) {
        val merged = record(id) ?: JSONObject()
        o.keys().forEach { merged.put(it, o.get(it)) }
        prefs?.edit()?.putString(id, merged.toString())?.apply()
    }

    private fun createDestination(ctx: Context, name: String, mime: String): Pair<Uri, Boolean> {
        val safe = name.replace('/', '_').replace('\u0000', '_').take(120).ifBlank { "file" }
        val type = mime.ifBlank { "application/octet-stream" }
        saveFolder()?.let { tree ->
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            DocumentsContract.createDocument(ctx.contentResolver, parent, type, safe)?.let { return it to false }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Hop")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw social.hop.data.model.HopException.Unavailable("Couldn't save to Downloads")
            return uri to true
        }
        // Before Android 10: the app's own Downloads/Hop (no storage permission needed).
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, "Hop").apply { mkdirs() }
        var f = File(dir, safe)
        var n = 1
        while (f.exists()) f = File(dir, safe.substringBeforeLast('.', safe) + " ($n)" + (safe.substringAfterLast('.', "").let { if (it.isEmpty() || it == safe) "" else ".$it" })).also { n++ }
        f.createNewFile()
        return Uri.fromFile(f) to false
    }

    /** A finished download shows up in Downloads. */
    private fun publish(id: String, saved: JSONObject) {
        val ctx = context ?: return
        val uri = saved.optString("d").takeIf { it.isNotEmpty() }?.let(Uri::parse) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) }
        }
        remember(id, JSONObject().put("p", false))
    }

    /** A cancelled or failed download leaves nothing half-written behind. */
    private fun discard(id: String, saved: JSONObject) {
        val ctx = context ?: return
        saved.optString("d").takeIf { it.isNotEmpty() }?.let { runCatching { ctx.contentResolver.delete(Uri.parse(it), null, null) } }
        remember(id, JSONObject().put("p", false).put("d", ""))
    }

    /** After an app restart the core asks for its file again: hand it back, once. */
    private suspend fun reopen(t: FileTransfer, saved: JSONObject) {
        val ctx = context ?: return
        remember(t.id, JSONObject().put("tried", true))
        val uri = (if (t.incoming) saved.optString("d") else saved.optString("s")).takeIf { it.isNotEmpty() }?.let(Uri::parse) ?: return
        val fd = withContext(Dispatchers.IO) {
            runCatching { ctx.contentResolver.openFileDescriptor(uri, if (t.incoming) "rw" else "r")?.detachFd() }.getOrNull()
        } ?: return
        runCatching { container.backend.fileReopen(t.id, fd) }
        remember(t.id, JSONObject().put("tried", false))
    }

    companion object {
        const val DOWNLOADS_LABEL = "Downloads/Hop"

        @Volatile private var instance: FileTransfers? = null

        /** The one for [container] (made on first use; started from app start). */
        fun of(container: AppContainer): FileTransfers =
            instance?.takeIf { it.container === container } ?: synchronized(this) {
                instance?.takeIf { it.container === container } ?: FileTransfers(container).also { instance = it }
            }

        fun nameAndSize(ctx: Context, uri: Uri): Pair<String, Long> {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            var size = -1L
            runCatching {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.let { name = it }
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            }
            return name to size
        }
    }
}
