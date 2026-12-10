package social.hop.data

import java.util.Locale

/**
 * #105: links to a profile, `https://hop.nareshkarthigeyan.com/@maya.fx6j#<key>`.
 *
 * There's no server with profiles, so the link carries the person's public key, in the fragment: browsers never send
 * it to the site, and the static page there reads it to show the handle and offer "Open in Hop". With Hop installed,
 * Android opens the link in the app (verified app links), which goes straight to the profile.
 *
 * The key is what counts. The handle in the path is for people reading the link; Hop shows the handle that comes
 * from the key, so a link can't pass one person off as another.
 */
object HandleLinks {
    const val HOST = "hop.nareshkarthigeyan.com"
    const val SITE = "https://$HOST"

    /** A feed key: 52 base32 characters (32 bytes), as in `@<key>` feed ids. */
    private val KEY = Regex("[a-z2-7]{52}")
    /** A handle: lower-case letters, digits and dots, as Hop makes them (`lemonpaddle.xv4d`). */
    private val HANDLE = Regex("[a-z0-9][a-z0-9.]{0,62}")

    /** Who a profile link points at. [feed] is the feed id (`@<key>`); [handle] is what the link says. */
    data class Target(val feed: String, val handle: String)

    /** The link for the profile with [handle] and feed id [feed]. */
    fun link(handle: String, feed: String): String = "$SITE/@${handle.removePrefix("@")}#${feed.removePrefix("@")}"

    /**
     * The profile a link points at, or null if it isn't a Hop profile link. Only `https` links to [HOST] count
     * (plain `http` too, as people type it); anything else, or a missing or malformed key, is null.
     */
    fun parse(url: String?): Target? {
        val s = url?.trim() ?: return null
        val rest = when {
            s.startsWith("https://", ignoreCase = true) -> s.substring(8)
            s.startsWith("http://", ignoreCase = true) -> s.substring(7)
            else -> return null
        }
        val hash = rest.indexOf('#')
        if (hash < 0) return null
        val beforeHash = rest.substring(0, hash)
        val key = rest.substring(hash + 1).lowercase(Locale.ROOT).removePrefix("@")
        val slash = beforeHash.indexOf('/')
        if (slash < 0) return null
        val host = beforeHash.substring(0, slash).lowercase(Locale.ROOT)
        if (host != HOST && host != "www.$HOST") return null
        // Path: "/@handle", maybe with a trailing slash; no query.
        val path = beforeHash.substring(slash).removeSuffix("/")
        if (!path.startsWith("/@") || path.contains('?')) return null
        val handle = path.substring(2).lowercase(Locale.ROOT)
        if (!HANDLE.matches(handle) || !KEY.matches(key)) return null
        return Target("@$key", handle)
    }

    /** The text sent with the share sheet. */
    fun shareMessage(name: String, handle: String, feed: String): String =
        "$name on Hop: ${link(handle, feed)}"
}
