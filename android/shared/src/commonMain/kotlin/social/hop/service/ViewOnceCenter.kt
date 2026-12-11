package social.hop.service

import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.KeyWrap
import social.hop.data.ViewOnce
import social.hop.data.ViewOnceVault
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.HopEvent
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * chat lane (#121): view-once keys and receipts. Keys arrive in `ChatApp` events and are wrapped at
 * once ([ViewOnceVault]); "opened" receipts let the sender drop its ciphertext; anything I sent is
 * dropped after 14 days regardless.
 */
class ViewOnceCenter(private val container: AppContainer, val vault: ViewOnceVault) {
    sealed interface Opened {
        class Photo(val bytes: ByteArray) : Opened
        data object NotYet : Opened
        data object Gone : Opened
    }

    fun onEvent(event: HopEvent) {
        if (event !is HopEvent.ChatApp) return
        when (event.kind) {
            ViewOnce.KIND -> {
                val card = ViewOnce.parse(event.data) ?: return
                card.key?.let { vault.received(card.hash, it) }
            }
            ViewOnce.OPENED -> container.scope.launch { runCatching { receipt(event.chat, event.target) } }
        }
    }

    /** Someone opened one of mine: in a private chat, or once every member has, drop the ciphertext. */
    private suspend fun receipt(chat: String, target: String) {
        val item = container.backend.chatMessages(chat, 200).firstOrNull { it.id == target } ?: return
        if (!item.fromMe) return
        val card = ViewOnce.of(item) ?: return
        val openers = ViewOnce.openedBy(item.apps)
        val everyone = if (ChatIds.isGroup(chat)) {
            container.backend.groups().firstOrNull { it.id == chat }?.members?.count { !it.isMe } ?: Int.MAX_VALUE
        } else 1
        if (openers.size >= everyone) container.backend.viewOnceForget(card.hash)
    }

    /** I sent one. */
    fun sent(item: ChatItem) {
        ViewOnce.of(item)?.let { vault.sent(it.hash) }
    }

    /**
     * Opens [item] once. The ciphertext must be here first (else it's fetched and [Opened.NotYet]
     * comes back, the key untouched). Then the key is taken (destroyed on disk), the core deletes
     * the ciphertext and decrypts in memory, and an "opened" receipt goes out.
     */
    suspend fun open(chat: String, item: ChatItem): Opened {
        val card = ViewOnce.of(item) ?: return Opened.Gone
        if (vault.state(card.hash) != ViewOnceVault.State.Ready) return Opened.Gone
        if (!container.backend.viewOnceHeld(card.hash)) {
            runCatching { container.backend.viewOnceFetch(card.hash, card.size, item.author.feed) }
            return Opened.NotYet
        }
        val key = vault.take(card.hash) ?: return Opened.Gone
        val bytes = try {
            container.backend.viewOnceOpen(card.hash, key)
        } finally {
            key.fill(0)
        }
        runCatching { container.backend.chatAppSend(chat, item.id, ViewOnce.OPENED, "{}") }
        return bytes?.let { Opened.Photo(it) } ?: Opened.Gone
    }

    /** The screen was captured (or recorded) while it was open: tell the sender. */
    suspend fun captured(chat: String, id: String) {
        runCatching { container.backend.chatAppSend(chat, id, ViewOnce.CAPTURED, "{}") }
    }

    /** Drops my ciphertexts older than 14 days. */
    suspend fun sweep() {
        for (h in vault.expiredSent()) {
            runCatching { container.backend.viewOnceForget(h) }
            vault.markOpened(h)
        }
    }

    companion object {
        fun dir(filesDir: File) = File(filesDir, "viewonce")
    }
}

/** Tests and the demo: the same contract without secure hardware. */
class MemoryKeyWrap : KeyWrap {
    val keys = HashMap<String, ByteArray>()

    override fun wrap(alias: String, key: ByteArray): ByteArray {
        val k = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        keys[alias] = k
        return ByteArray(key.size) { (key[it].toInt() xor k[it % 32].toInt()).toByte() }
    }

    override fun unwrap(alias: String, wrapped: ByteArray): ByteArray? {
        val k = keys[alias] ?: return null
        return ByteArray(wrapped.size) { (wrapped[it].toInt() xor k[it % 32].toInt()).toByte() }
    }

    override fun delete(alias: String) {
        keys.remove(alias)?.fill(0)
    }
}
