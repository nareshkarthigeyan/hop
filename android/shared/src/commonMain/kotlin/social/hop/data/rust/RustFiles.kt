package social.hop.data.rust

import social.hop.data.FileState
import social.hop.data.FileTransfer
import uniffi.hop.FileTransferView
import uniffi.hop.HopNode

/** money lane (#94): direct file transfer over the uniffi `HopNode`. */
internal object RustFiles {
    const val AVAILABLE = true

    fun offer(n: HopNode, chat: String, fd: Int, name: String, mime: String) = n.fileOffer(chat, fd, name, mime).toApp()
    fun peek(n: HopNode, chat: String, card: String): ByteArray = n.filePeek(chat, card)
    fun accept(n: HopNode, chat: String, card: String, fd: Int) = n.fileAccept(chat, card, fd).toApp()
    fun decline(n: HopNode, chat: String, card: String) = n.fileDecline(chat, card)
    fun reopen(n: HopNode, id: String, fd: Int) = n.fileReopen(id, fd).toApp()
    fun offerPath(n: HopNode, chat: String, path: String, name: String, mime: String) = n.fileOfferPath(chat, path, name, mime).toApp()
    fun acceptPath(n: HopNode, chat: String, card: String, path: String) = n.fileAcceptPath(chat, card, path).toApp()
    fun reopenPath(n: HopNode, id: String, path: String) = n.fileReopenPath(id, path).toApp()
    fun pause(n: HopNode, id: String) = n.filePause(id)
    fun resume(n: HopNode, id: String) = n.fileResume(id)
    fun cancel(n: HopNode, id: String) = n.fileCancel(id)
    fun transfers(n: HopNode): List<FileTransfer> = n.fileTransfers().map { it.toApp() }
    fun forget(n: HopNode, id: String) = n.fileForget(id)

    private fun FileTransferView.toApp() = FileTransfer(
        id = id,
        chat = chat,
        card = card,
        incoming = incoming,
        name = name,
        size = size.toLong(),
        mime = mime,
        done = done.toLong(),
        bytesPerSec = bytesPerSec.toLong(),
        state = FileState.of(state),
        direct = direct,
        error = error,
        wire = wire.toLong(),
    )
}
