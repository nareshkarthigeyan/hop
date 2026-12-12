package social.hop.ui.settings

import social.hop.platform.PlatformContext
import social.hop.platform.readAsset
import social.hop.platform.openAsset
import org.json.JSONArray

/** One person in Settings → About & support → Credits. */
data class Contributor(val login: String, val name: String, val contributions: Int) {
    val profileUrl: String get() = "https://github.com/$login"
}

/**
 * The contributors list bundled as `assets/contributors.json` by `scripts/contributors.sh`
 * (bots and AI assistants already removed, most contributions first). Read from the APK
 * only: this screen never fetches anything.
 */
object Contributors {
    const val ASSET = "contributors.json"

    /** How many people the About screen lists before "Show all N". */
    const val PREVIEW = 12

    /** Parses the asset. Entries without a login are skipped; a broken file reads as empty. */
    fun parse(json: String): List<Contributor> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val login = o.optString("login").trim()
            if (login.isEmpty()) return@mapNotNull null
            val name = o.optString("name").trim().takeIf { it.isNotEmpty() && it != "null" } ?: login
            Contributor(login, name, o.optInt("contributions", 0).coerceAtLeast(0))
        }
    }

    fun load(context: PlatformContext): List<Contributor> =
        runCatching { context.readAsset(ASSET)!!.decodeToString() }
            .map(::parse)
            .getOrDefault(emptyList())

    /** Bundled pictures: `assets/contributors/<login>`, written next to the list by `scripts/contributors.sh`. */
    const val AVATAR_DIR = "contributors"

    /** Larger files are ignored (the script fetches 96 px pictures, a few KB). */
    const val AVATAR_MAX_BYTES = 64 * 1024

    private val LOGIN = Regex("^[A-Za-z0-9-]{1,39}$")

    /** The asset path of [login]'s picture, or null for a login that can't be a GitHub one. */
    fun avatarAsset(login: String): String? = if (LOGIN.matches(login)) "$AVATAR_DIR/$login" else null

    /** [login]'s bundled picture, if the build has one. Never fetched at runtime. */
    fun avatar(context: PlatformContext, login: String): ByteArray? {
        val path = avatarAsset(login) ?: return null
        return runCatching {
            context.openAsset(path)!!.use { input ->
                val bytes = input.readNBytesCompat(AVATAR_MAX_BYTES + 1)
                bytes.takeIf { it.isNotEmpty() && it.size <= AVATAR_MAX_BYTES }
            }
        }.getOrNull()
    }

    /** Seed for the generated avatar shown when there is no picture: stable per login. */
    fun seed(login: String): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest("github:${login.lowercase()}".toByteArray())

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun caption(c: Contributor): String = if (c.contributions == 1) "1 contribution" else "${c.contributions} contributions"
}
