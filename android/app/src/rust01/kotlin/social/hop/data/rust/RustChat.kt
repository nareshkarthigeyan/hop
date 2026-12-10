package social.hop.data.rust

import social.hop.data.model.ChatItem
import social.hop.data.model.ChatPreview
import social.hop.data.model.ChatSend
import social.hop.data.model.HopException
import uniffi.hop.HopNode

/** Compiled with bindings older than 0.4: chat features report that the core is too old. */
internal object RustChat {
    const val AVAILABLE = false

    private fun old(): Nothing = throw HopException.Unavailable("This feature needs Hop core 0.4.")

    fun messages(n: HopNode, chat: String, limit: Int): List<ChatItem> = old()
    fun send(n: HopNode, chat: String, input: ChatSend): ChatItem = old()
    fun react(n: HopNode, chat: String, id: String, emoji: String): Unit = old()
    fun edit(n: HopNode, chat: String, id: String, text: String): Unit = old()
    fun unsend(n: HopNode, chat: String, id: String): Unit = old()
    fun forward(n: HopNode, chat: String, id: String, to: List<String>): List<social.hop.data.model.ChatForwardResult> = old()
    fun setHidden(n: HopNode, feeds: Set<String>) {}
    fun media(n: HopNode, hash: String): ByteArray? = null
    fun fetchMedia(n: HopNode, hash: String) {}
    fun previews(n: HopNode): List<ChatPreview> = emptyList()
    fun unreadTotal(n: HopNode, exclude: Set<String>): Int? = null
    fun receipts(n: HopNode, chat: String, id: String): social.hop.data.model.ChatReceipts? = null
    fun setReadReceipts(n: HopNode, on: Boolean) {}
    fun readReceipts(n: HopNode): Boolean = false
    fun typing(n: HopNode, chat: String) {}
    fun cardSend(n: HopNode, chat: String, kind: Int, text: String, data: String): ChatItem = old()
    fun appSend(n: HopNode, chat: String, target: String, kind: Int, data: String): Unit = old()
    fun viewOnceSend(n: HopNode, chat: String, media: ByteArray, details: String): ChatItem = old()
    fun viewOnceHeld(n: HopNode, hash: String): Boolean = false
    fun viewOnceFetch(n: HopNode, hash: String, size: Int, author: String) = Unit
    fun viewOnceOpen(n: HopNode, hash: String, key: ByteArray): ByteArray? = null
    fun viewOnceForget(n: HopNode, hash: String) = Unit
}
