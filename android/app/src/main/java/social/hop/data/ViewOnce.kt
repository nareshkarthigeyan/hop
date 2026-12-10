package social.hop.data

import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import java.io.File
import java.io.FileOutputStream

/**
 * chat lane (#121): view-once photos.
 *
 * The photo is sealed by the core under a fresh random key; only ciphertext is ever stored or
 * relayed. The key reaches the recipient once, inside the end-to-end sealed card record (kind
 * [KIND]); the core stores that record with the key zeroed and hands the key to the app in the
 * `ChatApp` event, where [ViewOnceVault] immediately wraps it with a non-exportable keystore key.
 * Opening destroys the wrapped key and the keystore entry first, then the core deletes the
 * ciphertext and decrypts in memory. See docs/SECURITY.md for the threat model.
 */
object ViewOnce {
    const val KIND = 34
    const val OPENED = 45
    const val CAPTURED = 46

    /** A sender keeps the ciphertext this long for people who haven't opened it. */
    const val KEEP_MS = 14L * 24 * 60 * 60 * 1000

    const val PHOTO = "photo"

    /** The card's line for apps that predate view-once. */
    fun fallback(): String = "📷 Photo · view once\nUpdate Hop to open it"

    /** The app's details inside the sealed record (never a preview or thumbnail). */
    fun details(type: String, width: Int, height: Int): String =
        JSONObject().put("t", type).put("w", width).put("h", height).toString()

    /**
     * The core's record bytes (`key(32) ‖ hash(32) ‖ size(u32 LE) ‖ details JSON`) as the JSON
     * the app's records use. A zeroed key (stored copies) becomes "".
     */
    fun recordJson(bytes: ByteArray): String {
        if (bytes.size < 68) return "{}"
        val key = bytes.copyOfRange(0, 32)
        val hasKey = key.any { it.toInt() != 0 }
        val size = (bytes[64].toLong() and 0xff) or ((bytes[65].toLong() and 0xff) shl 8) or
            ((bytes[66].toLong() and 0xff) shl 16) or ((bytes[67].toLong() and 0xff) shl 24)
        val details = runCatching { JSONObject(bytes.copyOfRange(68, bytes.size).decodeToString()) }.getOrDefault(JSONObject())
        val out = JSONObject().put("k", if (hasKey) hex(key) else "").put("h", hex(bytes.copyOfRange(32, 64))).put("n", size).put("d", details)
        key.fill(0)
        return out.toString()
    }

    data class Card(val hash: String, val size: Int, val key: ByteArray?, val type: String, val width: Int, val height: Int) {
        val isVideo get() = type == "video"
        override fun equals(other: Any?) = other is Card && other.hash == hash
        override fun hashCode() = hash.hashCode()
    }

    fun parse(data: String): Card? = runCatching {
        val o = JSONObject(data)
        val h = o.getString("h")
        if (h.length != 64) return null
        val k = o.optString("k").takeIf { it.length == 64 }?.let(::unhex)
        val d = o.optJSONObject("d") ?: JSONObject()
        Card(h, o.optInt("n"), k, d.optString("t", PHOTO), d.optInt("w"), d.optInt("h"))
    }.getOrNull()

    /** The card of a view-once message: the record from its author. */
    fun of(item: ChatItem): Card? =
        if (item.appCard != KIND) null else item.apps.firstOrNull { it.kind == KIND && it.author == item.author.feed }?.let { parse(it.data) }

    fun isViewOnce(item: ChatItem) = item.appCard == KIND

    /** Who opened it (each person once), from the "opened" records on the card. */
    fun openedBy(apps: List<ChatApp>): Set<String> = apps.filter { it.kind == OPENED }.map { it.author }.toSet()

    /** People who tried to capture the screen while it was open. */
    fun capturedBy(apps: List<ChatApp>): Set<String> = apps.filter { it.kind == CAPTURED }.map { it.author }.toSet()

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** Wraps item keys with a key that never leaves secure hardware (Android Keystore on phones). */
interface KeyWrap {
    fun wrap(alias: String, key: ByteArray): ByteArray
    fun unwrap(alias: String, wrapped: ByteArray): ByteArray?
    fun delete(alias: String)
}

/**
 * The view-once keys on this phone. Each item has at most a wrapped key (`<hash>.k`) and a state
 * marker (`<hash>.s`: "opened", or "sent <ts>" on the sender). Plaintext keys and media never
 * touch the disk.
 */
class ViewOnceVault(private val dir: File, private val wrap: KeyWrap, private val clock: () -> Long = System::currentTimeMillis) {
    enum class State { Waiting, Ready, Opened, Sent }

    private fun keyFile(h: String) = File(dir, "$h.k")
    private fun stateFile(h: String) = File(dir, "$h.s")
    private fun alias(h: String) = "hop-vo-$h"

    private fun safe(h: String) = h.length == 64 && h.all { it in '0'..'9' || it in 'a'..'f' }

    @Synchronized
    fun state(hash: String): State {
        if (!safe(hash)) return State.Opened
        val s = stateFile(hash).takeIf { it.exists() }?.readText().orEmpty()
        return when {
            s == "opened" -> State.Opened
            s.startsWith("sent") -> State.Sent
            keyFile(hash).exists() -> State.Ready
            else -> State.Waiting
        }
    }

    /** A view-once key arrived: wrap it at once and zero the caller's copy. */
    @Synchronized
    fun received(hash: String, key: ByteArray) {
        try {
            if (!safe(hash) || state(hash) != State.Waiting) return
            dir.mkdirs()
            writeSynced(keyFile(hash), wrap.wrap(alias(hash), key))
        } finally {
            key.fill(0)
        }
    }

    /** I sent one: remember when, so its ciphertext goes after [ViewOnce.KEEP_MS]. */
    @Synchronized
    fun sent(hash: String) {
        if (!safe(hash)) return
        dir.mkdirs()
        writeSynced(stateFile(hash), "sent ${clock()}".toByteArray())
    }

    /**
     * Takes the key for its only use: it's unwrapped into memory, then the item is marked opened
     * and the wrapped key and keystore entry are destroyed, all before anything is decrypted. So a
     * crash while it's on screen still counts as opened. Null if it isn't here (or was opened).
     */
    @Synchronized
    fun take(hash: String): ByteArray? {
        if (state(hash) != State.Ready) return null
        val wrapped = runCatching { keyFile(hash).readBytes() }.getOrNull()
        val key = wrapped?.let { runCatching { wrap.unwrap(alias(hash), it) }.getOrNull() }
        wrapped?.fill(0)
        markOpened(hash)
        return key
    }

    /** Marks it opened and destroys its key material (opened, unsent, or the card went away). */
    @Synchronized
    fun markOpened(hash: String) {
        if (!safe(hash)) return
        dir.mkdirs()
        writeSynced(stateFile(hash), "opened".toByteArray())
        shred(keyFile(hash))
        runCatching { wrap.delete(alias(hash)) }
    }

    /** Sent items whose ciphertext is due to go (older than [ViewOnce.KEEP_MS]). */
    @Synchronized
    fun expiredSent(): List<String> {
        val now = clock()
        return dir.listFiles { f -> f.name.endsWith(".s") }.orEmpty().mapNotNull { f ->
            val ts = f.readText().takeIf { it.startsWith("sent ") }?.removePrefix("sent ")?.toLongOrNull() ?: return@mapNotNull null
            f.name.removeSuffix(".s").takeIf { now - ts >= ViewOnce.KEEP_MS }
        }
    }

    private fun shred(f: File) {
        if (!f.exists()) return
        runCatching { FileOutputStream(f).use { out -> out.write(ByteArray(f.length().toInt())); out.fd.sync() } }
        f.delete()
    }

    private fun writeSynced(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }
}
