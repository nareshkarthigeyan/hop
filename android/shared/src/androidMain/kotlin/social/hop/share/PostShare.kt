package social.hop.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.InviteCodes
import social.hop.data.model.Post
import java.io.File

/**
 * Sharing a post to other apps: its text, its pictures as real image files, who
 * wrote it, and a link that brings the reader into Hop (your invite, or the
 * download page when there is no invite to give).
 */
object PostShare {

    /** The text that goes with the post. */
    fun text(post: Post, inviteCode: String?): String = buildString {
        post.text?.takeIf { it.isNotBlank() }?.let { append(it).append("\n\n") }
        append("— ${post.author.name} (@${post.author.handle}) on Hop\n\n")
        append(InviteCodes.joinLine(inviteCode))
    }

    /**
     * Opens the system share sheet. Pictures already on this phone go as files;
     * the rest of the post still goes as text.
     */
    suspend fun toApps(context: Context, container: AppContainer, post: Post) {
        val code = container.invites.codeOrNull()
        val uris = withContext(Dispatchers.IO) { imageFiles(context, container, post) }
        val text = text(post, code)
        val send = when {
            uris.isEmpty() -> Intent(Intent.ACTION_SEND).setType("text/plain")
            uris.size == 1 -> Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, uris[0])
            else -> Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }.putExtra(Intent.EXTRA_TEXT, text)
        if (uris.isNotEmpty()) {
            // The grant travels with the clip, so the receiving app can read every picture.
            send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private suspend fun imageFiles(context: Context, container: AppContainer, post: Post): List<Uri> {
        val dir = File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
        // Earlier shares are done with by now; keep the folder from growing.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > STALE_MS }?.forEach { it.delete() }
        return post.images.filter { it.available }.mapNotNull { image ->
            val bytes = runCatching { container.backend.image(image.hash) }.getOrNull() ?: return@mapNotNull null
            val file = File(dir, "hop-${image.hash.take(16)}.${extension(bytes)}")
            runCatching { file.writeBytes(bytes) }.getOrNull() ?: return@mapNotNull null
            FileProvider.getUriForFile(context, authority(context), file)
        }
    }

    /** Hop stores WebP, JPEG or PNG; name the file so other apps know which. */
    internal fun extension(bytes: ByteArray): String = when {
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "png"
        else -> "jpg"
    }

    fun authority(context: Context) = "${context.packageName}.files"

    private const val SHARED_DIR = "shared"
    private const val STALE_MS = 60 * 60_000L
}
