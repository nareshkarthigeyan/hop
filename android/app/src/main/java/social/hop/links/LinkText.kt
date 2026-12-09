package social.hop.links

import java.net.URI

/** A piece of post or chat text: plain words, a @mention or a link. */
sealed interface TextToken {
    /** What the reader sees. */
    val shown: String

    data class Plain(override val shown: String) : TextToken

    /** [handle] without the `@`; [shown] is "@Display Name" when the phone knows them, else "@handle". */
    data class Mention(val handle: String, override val shown: String) : TextToken

    /** [url] is normalised (a `www.` link or bare domain gains `https://`); [shown] is the text as written. */
    data class Link(val url: String, override val shown: String) : TextToken
}

/** A link found in text: [range] covers it as written, [url] is normalised. */
data class UrlMatch(val range: IntRange, val url: String)

/**
 * Finding links and mentions in post text. Pure Kotlin, no Android: the rules
 * live here so they can be unit tested.
 */
object LinkText {
    // Common endings for a bare domain ("example.com/page"); anything else needs https:// or www.
    private const val TLDS = "com|org|net|be|to|gl|sh|so|cc|ch|se|no|pl|nz|za|mx|kr|edu|gov|io|dev|app|co|me|ai|in|uk|us|ca|de|fr|es|it|nl|eu|au|jp|br|info|xyz|tv|ly|gg|fm|social|blog|news|site|online|page|link"

    // A scheme or www., then anything up to whitespace or a character that can't be in a link;
    // or a bare domain with a known ending, optionally followed by a path.
    private val URL = Regex(
        """(?i)(?<![\p{L}\p{N}@._/-])(?:(?:https?://|www\.)[^\s<>"“”‘’«»\u0000-\u001f]+""" +
            """|(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:$TLDS)(?![\p{L}\p{N}_-])(?:[/?#][^\s<>"“”‘’«»\u0000-\u001f]*)?)""",
    )

    // Same patterns as before 0.4 (a full handle, or a word), but never inside an email or a link path.
    private val MENTION = Regex("""(?<![\p{L}\p{N}_.@/])@(?:[a-z0-9]+\.[a-z2-7]{4}(?![\p{L}\p{N}_])|[A-Za-z0-9_]{2,})""")

    private const val TRAILING = ".,;:!?'\"*~…。、，！？"
    private val CLOSERS = mapOf(')' to '(', ']' to '[', '}' to '{')

    /** Every link in [text], in order. Trailing punctuation and unbalanced closing brackets are left out. */
    fun urls(text: String): List<UrlMatch> = URL.findAll(text).mapNotNull { m ->
        var end = m.range.last + 1
        val start = m.range.first
        while (end > start) {
            val ch = text[end - 1]
            val open = CLOSERS[ch]
            if (ch in TRAILING) {
                end--
            } else if (open != null) {
                val piece = text.substring(start, end)
                if (piece.count { it == ch } > piece.count { it == open }) end-- else break
            } else {
                break
            }
        }
        val raw = text.substring(start, end)
        val url = normalise(raw) ?: return@mapNotNull null
        UrlMatch(start until end, url)
    }.toList()

    /** The link a card is shown for: the first one. */
    fun firstUrl(text: String?): String? = text?.let { urls(it).firstOrNull()?.url }

    /** A well-formed http(s) URL with a host, or null. `www.` links and bare domains gain `https://`. */
    fun normalise(raw: String): String? {
        // www. and bare domains ("example.com/x") gain https://.
        val withScheme = if (raw.contains("://")) raw else "https://$raw"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host ?: return null
        if (host.isEmpty() || host.startsWith(".") || host.endsWith("..")) return null
        // Lower-case the scheme and host; keep the rest exactly as written.
        val schemeEnd = withScheme.indexOf("://") + 3
        val hostStart = withScheme.indexOf(host, schemeEnd, ignoreCase = true).takeIf { it >= 0 } ?: return withScheme
        return scheme + "://" + withScheme.substring(schemeEnd, hostStart) + host.lowercase() + withScheme.substring(hostStart + host.length)
    }

    /** The site's name for a card: the host without `www.` (or `m.`). */
    fun domain(url: String): String {
        val host = runCatching { URI(url).host }.getOrNull()?.lowercase() ?: return url
        return host.removePrefix("www.").removePrefix("m.")
    }

    /** The handles mentioned in [text], without `@`, in order and without repeats. */
    fun mentionHandles(text: String?): List<String> {
        if (text.isNullOrEmpty() || '@' !in text) return emptyList()
        val links = urls(text)
        return MENTION.findAll(text)
            .filter { m -> links.none { m.range.first in it.range } }
            .map { it.value.substring(1) }
            .distinct()
            .toList()
    }

    /**
     * Splits [text] into plain runs, mentions and links. A mention of someone in
     * [names] (handle to display name) reads "@Display Name"; others stay "@handle".
     */
    fun tokens(text: String, names: Map<String, String> = emptyMap()): List<TextToken> {
        val out = ArrayList<TextToken>()
        var last = 0
        fun plain(until: Int) {
            if (until > last) out += TextToken.Plain(text.substring(last, until))
        }
        val links = urls(text)
        val mentions = MENTION.findAll(text).filter { m -> links.none { m.range.first in it.range } }
        val all = (links.map { it.range to (it as Any) } + mentions.map { it.range to (it as Any) }).sortedBy { it.first.first }
        for ((range, item) in all) {
            if (range.first < last) continue
            plain(range.first)
            out += when (item) {
                is UrlMatch -> TextToken.Link(item.url, text.substring(range))
                else -> {
                    val handle = (item as MatchResult).value.substring(1)
                    TextToken.Mention(handle, mentionLabel(handle, names))
                }
            }
            last = range.last + 1
        }
        plain(text.length)
        return out
    }

    /** "@Display Name" for a known handle, "@handle" otherwise. */
    fun mentionLabel(handle: String, names: Map<String, String>): String {
        val name = names[handle]?.let(::cleanName)
        return if (name.isNullOrEmpty()) "@$handle" else "@$name"
    }

    /** One line, no control characters, at most 40 characters. */
    fun cleanName(name: String): String {
        val one = name.replace(Regex("""[\p{Cc}\p{Cf}\s]+"""), " ").trim()
        return if (one.length <= 40) one else one.take(39).trimEnd() + "…"
    }

    /**
     * [text] without its last link, when that link is the very last thing in it
     * and is [cardUrl] (the one a card shows). Otherwise [text] unchanged.
     */
    fun withoutTrailingUrl(text: String, cardUrl: String?): String {
        if (cardUrl == null) return text
        val last = urls(text).lastOrNull() ?: return text
        if (last.url != cardUrl) return text
        if (text.substring(last.range.last + 1).isNotBlank()) return text
        return text.substring(0, last.range.first).trimEnd()
    }
}
