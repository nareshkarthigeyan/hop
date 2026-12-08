package social.hop.ui.settings

import android.content.Context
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

    fun load(context: Context): List<Contributor> =
        runCatching { context.assets.open(ASSET).bufferedReader().use { it.readText() } }
            .map(::parse)
            .getOrDefault(emptyList())

    fun caption(c: Contributor): String = if (c.contributions == 1) "1 contribution" else "${c.contributions} contributions"
}
