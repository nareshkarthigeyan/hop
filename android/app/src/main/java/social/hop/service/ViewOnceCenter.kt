package social.hop.service

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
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

/** Per-item AES-GCM keys in the Android Keystore (StrongBox when there is one); never exportable. */
class KeystoreKeyWrap : KeyWrap {
    private val ks: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newKey(alias: String): SecretKey {
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .apply { if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return runCatching { gen.init(spec(true)); gen.generateKey() }.getOrElse { gen.init(spec(false)); gen.generateKey() }
    }

    override fun wrap(alias: String, key: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, newKey(alias))
        val ct = c.doFinal(key)
        return byteArrayOf(c.iv.size.toByte()) + c.iv + ct
    }

    override fun unwrap(alias: String, wrapped: ByteArray): ByteArray? {
        val k = ks.getKey(alias, null) as? SecretKey ?: return null
        val n = wrapped[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, wrapped, 1, n))
        return c.doFinal(wrapped, 1 + n, wrapped.size - 1 - n)
    }

    override fun delete(alias: String) {
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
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
