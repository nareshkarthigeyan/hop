package social.hop.ui.messages

import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Compose Multiplatform has no Modifier.contentReceiver on the desktop yet (it logs and breaks
 * layout), so the chat field takes plain text; pasting pictures comes with phase 2.
 */
internal actual fun chatContentReceiver(
    context: social.hop.platform.PlatformContext,
    enabled: Boolean,
    onError: (String) -> Unit,
    onPictures: (List<ByteArray>) -> Unit,
): ReceiveContentListener? = null

/**
 * Enter sends and Shift+Enter starts a new line, as in other desktop chat apps; Cmd/Ctrl+V with a
 * picture (or picture files) on the clipboard sends them like the phone's pasted pictures.
 */
internal actual fun androidx.compose.ui.Modifier.chatFieldKeys(onSend: () -> Boolean, onPictures: (List<ByteArray>) -> Unit): androidx.compose.ui.Modifier =
    this.onPreviewKeyEvent { e ->
        if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when {
            (e.key == androidx.compose.ui.input.key.Key.Enter || e.key == androidx.compose.ui.input.key.Key.NumPadEnter) && !e.isShiftPressed && !e.isAltPressed -> onSend()
            e.key == androidx.compose.ui.input.key.Key.V && (e.isMetaPressed || e.isCtrlPressed) -> {
                val pictures = DesktopClipboard.pictures()
                if (pictures.isEmpty()) false else { onPictures(pictures); true }
            }
            else -> false
        }
    }

/** Pictures on the system clipboard, as encoded bytes (PNG for a copied image). */
internal object DesktopClipboard {
    private val pictureExt = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp")

    fun pictures(): List<ByteArray> = runCatching {
        val clip = java.awt.Toolkit.getDefaultToolkit().systemClipboard
        val t = clip.getContents(null) ?: return emptyList()
        when {
            t.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.javaFileListFlavor) -> {
                @Suppress("UNCHECKED_CAST")
                val files = t.getTransferData(java.awt.datatransfer.DataFlavor.javaFileListFlavor) as List<java.io.File>
                files.filter { it.extension.lowercase() in pictureExt && it.length() < 25L * 1024 * 1024 }.map { it.readBytes() }
            }
            t.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.imageFlavor) -> {
                val img = t.getTransferData(java.awt.datatransfer.DataFlavor.imageFlavor) as java.awt.Image
                val w = img.getWidth(null); val h = img.getHeight(null)
                if (w <= 0 || h <= 0) return emptyList()
                val b = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                b.createGraphics().apply { drawImage(img, 0, 0, null); dispose() }
                val out = java.io.ByteArrayOutputStream()
                javax.imageio.ImageIO.write(b, "png", out)
                listOf(out.toByteArray())
            }
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
}
