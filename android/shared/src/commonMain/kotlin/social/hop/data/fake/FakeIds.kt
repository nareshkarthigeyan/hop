package social.hop.data.fake

import java.security.MessageDigest

/** Deterministic id and name helpers for the in-memory backend. */
internal object FakeIds {
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"

    fun sha256(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    /** RFC 4648 base32, lowercase, no padding. */
    fun base32(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    fun feedId(key: ByteArray): String = "@" + base32(key)

    fun msgId(label: String): String = "%" + base32(sha256("msg:$label"))

    /** Mirrors blake3("hop-avatar" || pubkey) in spirit: a 32-byte seed from the key. */
    fun avatarSeed(key: ByteArray): ByteArray = sha256("hop-avatar" + base32(key))

    private val adjectives = listOf(
        "Quiet", "Amber", "Slow", "Bright", "Paper", "Coral", "Velvet", "Silver", "Gentle", "Copper",
        "Linen", "Ochre", "Hollow", "Still", "Wild", "Distant", "Patient", "Soft", "Early", "Lucid",
        "Mellow", "Northern", "Rustic", "Steady", "Tidal", "Warm", "Woven", "Hazel", "Indigo", "Saffron",
        "Clever", "Brave",
    )
    private val nouns = listOf(
        "Fern", "Heron", "Comet", "Lantern", "Lynx", "Finch", "Moth", "Otter", "Ridge", "Wren",
        "Harbor", "Swift", "Pine", "Meadow", "Kestrel", "Orchard", "Cedar", "Pebble", "Thistle", "Willow",
        "Sparrow", "Delta", "Atlas", "Ember", "Quill", "Basin", "Lark", "Marten", "Reed", "Summit",
        "Tern", "Vale",
    )

    fun generatedName(key: ByteArray): String {
        val a = adjectives[(key[0].toInt() and 0xFF) % adjectives.size]
        val n = nouns[(key[1].toInt() and 0xFF) % nouns.size]
        return "$a $n"
    }

    fun handle(generatedName: String, key: ByteArray): String =
        generatedName.lowercase().replace(" ", "") + "." + base32(key).take(4)

    // A slice of the BIP39 English list, enough for believable demo backups.
    val mnemonicWords = listOf(
        "abandon", "ability", "absorb", "acoustic", "actress", "adapt", "advance", "aerobic", "afford", "agent",
        "alarm", "album", "almost", "amateur", "anchor", "angle", "animal", "antenna", "apart", "april",
        "arctic", "arena", "armor", "arrow", "artist", "asthma", "atom", "august", "autumn", "avocado",
        "bacon", "balance", "bamboo", "banner", "barrel", "basket", "beach", "before", "bicycle", "blossom",
        "border", "bridge", "bronze", "cabin", "cactus", "canal", "canvas", "carbon", "castle", "cedar",
        "chalk", "cherry", "citizen", "clay", "cliff", "cloud", "coconut", "comet", "copper", "coral",
        "cotton", "cradle", "crystal", "dawn",
    )
}
