package social.hop.ui.messages

import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.hasMediaType

/** Biggest picture read from the keyboard or the clipboard (it is shrunk before sending). */
private const val RECEIVED_MAX_BYTES = 25L * 1024 * 1024

internal actual fun chatContentReceiver(
    context: social.hop.platform.PlatformContext,
    enabled: Boolean,
    onError: (String) -> Unit,
    onPictures: (List<ByteArray>) -> Unit,
): androidx.compose.foundation.content.ReceiveContentListener? = androidx.compose.foundation.content.ReceiveContentListener { content ->
    if (!enabled || !content.hasMediaType(androidx.compose.foundation.content.MediaType.Image)) return@ReceiveContentListener content
    val read = ArrayList<ByteArray>()
    val rest = content.consume { item ->
        val uri = item.uri ?: return@consume false
        val type = context.contentResolver.getType(uri).orEmpty()
        if (type.isNotEmpty() && !type.startsWith("image/")) return@consume false
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > RECEIVED_MAX_BYTES) return@use null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()
        if (bytes == null) onError("Couldn't read that picture") else read += bytes
        true
    }
    if (read.isNotEmpty()) onPictures(read)
    rest
}

internal actual fun androidx.compose.ui.Modifier.chatFieldKeys(onSend: () -> Boolean, onPictures: (List<ByteArray>) -> Unit): androidx.compose.ui.Modifier = this
