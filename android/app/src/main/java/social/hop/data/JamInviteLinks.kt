package social.hop.data

import java.util.Locale

/**
 * #130: Jam links. The core makes `hopj1.<base32>` codes; shared, they're wrapped as
 * `https://hop.nareshkarthigeyan.com/j#hopj1.…`. The code rides in the fragment, which browsers never send to the
 * site. The link grants nothing by itself: the phone of whoever shared it lets people in, while the Jam is on and
 * public, and only with the link it made last.
 */
object JamInviteLinks {
    const val PREFIX = "hopj1."
    private const val MAX_CODE = 1006
    private val CODE = Regex("hopj1\\.[a-z2-7]{20,1000}")
    private val URL = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    /** The link to share for [code]. */
    fun link(code: String): String = "${HandleLinks.SITE}/j#$code"

    /** The text sent with the share sheet. */
    fun shareMessage(title: String, code: String): String = "Join “$title” on Hop: ${link(code)}"

    /**
     * The `hopj1.` code in [text]: a shared link, a bare code, or a message with either in it. Null if there's none.
     * Only https/http links to Hop's site at `/j` count; the code itself is checked by the core when it's opened.
     */
    fun parse(text: String?): String? {
        val s = text?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_CODE + 600 } ?: return null
        val lower = s.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return fromUrl(s)
        URL.findAll(s).firstNotNullOfOrNull { fromUrl(it.value.trimEnd('.', ',', '!', '?', ')')) }?.let { return it }
        // A bare code stands on its own: never one inside some other address (`evil.com/j#hopj1.…`).
        return CODE.findAll(lower).firstOrNull { m ->
            val i = m.range.first
            val end = m.range.last + 1
            (i == 0 || lower[i - 1].isWhitespace()) && (end == lower.length || lower[end].isWhitespace() || lower[end] in ".,!?)")
        }?.value
    }

    private fun fromUrl(url: String): String? {
        val rest = url.substringAfter("://")
        val hash = rest.indexOf('#')
        if (hash < 0) return null
        val beforeHash = rest.substring(0, hash)
        val slash = beforeHash.indexOf('/')
        if (slash < 0) return null
        val host = beforeHash.substring(0, slash).lowercase(Locale.ROOT)
        if (host != HandleLinks.HOST && host != "www.${HandleLinks.HOST}") return null
        if (beforeHash.substring(slash).removeSuffix("/") != "/j") return null
        val code = rest.substring(hash + 1).trim().lowercase(Locale.ROOT)
        return code.takeIf { CODE.matches(it) }
    }
}
