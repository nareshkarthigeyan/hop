package social.hop.desktop

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.Component
import java.awt.Container
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.ChatIds
import social.hop.ui.DesktopLayout
import social.hop.ui.files.FileTransfers

/** Hop's icon, for the tray and the window. */
val HopTrayIcon: BitmapPainter by lazy {
    val img = DesktopApp::class.java.getResourceAsStream("/hop-icon.png")!!.use { javax.imageio.ImageIO.read(it) }
    BitmapPainter(img.toComposeImageBitmap())
}

/**
 * Files dropped on the window go to the chat that's open: offered as files to a friend (as the
 * phone's "Send files"); pictures dropped on a group are sent as photos would be. Anywhere else
 * a drop says where to drop.
 */
object FileDrop {
    fun install(window: Container, container: AppContainer) {
        val listener = object : DropTargetAdapter() {
            override fun dragEnter(e: DropTargetDragEvent) {
                if (e.isDataFlavorSupported(DataFlavor.javaFileListFlavor) && DesktopLayout.openChat.value != null) e.acceptDrag(DnDConstants.ACTION_COPY) else e.rejectDrag()
            }

            override fun drop(e: DropTargetDropEvent) {
                val chat = DesktopLayout.openChat.value
                if (chat == null || !e.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    e.rejectDrop()
                    if (chat == null) container.toast("Open a chat, then drop files on it")
                    return
                }
                e.acceptDrop(DnDConstants.ACTION_COPY)
                @Suppress("UNCHECKED_CAST")
                val files = (runCatching { e.transferable.getTransferData(DataFlavor.javaFileListFlavor) }.getOrNull() as? List<File>).orEmpty().filter { it.isFile }
                e.dropComplete(files.isNotEmpty())
                if (files.isNotEmpty()) container.scope.launch { send(container, chat, files) }
            }
        }
        attach(window, listener)
    }

    private fun attach(c: Component, l: DropTargetAdapter) {
        c.dropTarget = DropTarget(c, DnDConstants.ACTION_COPY, l, true)
        if (c is Container) c.components.forEach { attach(it, l) }
    }

    internal suspend fun send(container: AppContainer, chat: String, files: List<File>) {
        if (ChatIds.isGroup(chat)) {
            // Groups don't take file offers yet (as on the phone): pictures go as photos.
            val pictures = files.filter { it.extension.lowercase() in PICTURES && it.length() < 25L * 1024 * 1024 }
            if (pictures.isEmpty()) { container.toast("Files go to one friend at a time. Pictures can go to the group."); return }
            social.hop.ui.messages.ChatDrops.send(chat, pictures.map { it.readBytes() })
            return
        }
        runCatching { FileTransfers.of(container).send(chat, files) }
            .onSuccess { n -> container.toast(if (n == 1) "Offered ${files.first().name}" else "Offered $n files") }
            .onFailure { container.toast(it.message ?: "Couldn't offer that") }
    }

    private val PICTURES = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp")
}
