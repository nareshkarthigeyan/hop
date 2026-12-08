package social.hop.links

import java.net.URI

/** What a card shows for a page. Every field is optional; all are plain text. */
data class PageMeta(
    val title: String? = null,
    val description: String? = null,
    /** Absolute http(s) URL of the preview image. */
    val image: String? = null,
    val siteName: String? = null,
) {
    val isEmpty: Boolean get() = title == null && description == null && image == null
}

/**
 * Reads Open Graph, Twitter card and plain `<title>`/description tags from the
 * start of an HTML page. A small forgiving scanner, not a full parser: it
 * only looks at `<meta>` and `<title>` tags in the head.
 */
object PageMetaParser {
    private val META = Regex("""<meta\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val ATTR = Regex("""([A-Za-z_:][-A-Za-z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val TITLE = Regex("""<title\b[^>]*>([\s\S]*?)</title\s*>""", RegexOption.IGNORE_CASE)
    private val COMMENT = Regex("""<!--[\s\S]*?-->""")
    private val SCRIPT = Regex("""<(script|style)\b[^>]*>[\s\S]*?</\1\s*>""", RegexOption.IGNORE_CASE)
    private val HEAD_END = Regex("""</head\s*>|<body\b""", RegexOption.IGNORE_CASE)

    const val TITLE_MAX = 200
    const val DESCRIPTION_MAX = 300

    fun parse(html: String, pageUrl: String): PageMeta {
        val headEnd = HEAD_END.find(html)?.range?.first ?: html.length
        val head = html.substring(0, headEnd).replace(COMMENT, " ").replace(SCRIPT, " ")
        val tags = metaTags(head).ifEmpty { metaTags(html.replace(COMMENT, " ").replace(SCRIPT, " ")) }
        val title = text(tags["og:title"], TITLE_MAX)
            ?: text(tags["twitter:title"], TITLE_MAX)
            ?: text(TITLE.find(head)?.groupValues?.get(1), TITLE_MAX)
        val description = text(tags["og:description"], DESCRIPTION_MAX)
            ?: text(tags["twitter:description"], DESCRIPTION_MAX)
            ?: text(tags["description"], DESCRIPTION_MAX)
        val image = listOf("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src", "image")
            .firstNotNullOfOrNull { k -> tags[k]?.let { resolve(pageUrl, decode(it).trim()) } }
        val site = text(tags["og:site_name"], 80)
        return PageMeta(title, description, image, site)
    }

    private fun metaTags(head: String): Map<String, String> {
        val tags = HashMap<String, String>()
        for (m in META.findAll(head)) {
            val attrs = HashMap<String, String>()
            for (a in ATTR.findAll(m.groupValues[1])) {
                val value = a.groups[2]?.value ?: a.groups[3]?.value ?: a.groups[4]?.value ?: ""
                attrs.putIfAbsent(a.groupValues[1].lowercase(), value)
            }
            val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"])?.lowercase()?.trim() ?: continue
            val content = attrs["content"] ?: continue
            tags.putIfAbsent(key, content) // the first of each wins, as crawlers do
        }
        return tags
    }

    /** Decodes entities, flattens whitespace, trims and caps; null if empty. */
    fun text(raw: String?, max: Int): String? {
        if (raw == null) return null
        val s = decode(raw).replace(Regex("""<[^>]*>"""), " ").replace(Regex("""[\s\p{Cc}]+"""), " ").trim()
        if (s.isEmpty()) return null
        return if (s.length <= max) s else s.take(max - 1).trimEnd() + "…"
    }

    /** An absolute http(s) URL for [ref] on [base], or null. */
    fun resolve(base: String, ref: String): String? {
        if (ref.isEmpty()) return null
        val abs = runCatching { URI(base).resolve(ref.replace(" ", "%20")) }.getOrNull() ?: return null
        val scheme = abs.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (abs.host.isNullOrEmpty()) return null
        return abs.toString()
    }

    private val ENTITY = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});?""")
    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’",
        "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»", "middot" to "·",
        "bull" to "•", "copy" to "©", "reg" to "®", "trade" to "™", "eacute" to "é", "egrave" to "è",
        "aacute" to "á", "agrave" to "à", "oacute" to "ó", "uacute" to "ú", "iacute" to "í",
        "ntilde" to "ñ", "ccedil" to "ç", "uuml" to "ü", "ouml" to "ö", "auml" to "ä", "szlig" to "ß",
        "euro" to "€", "pound" to "£", "times" to "×",
    )

    fun decode(s: String): String {
        if ('&' !in s) return s
        return ENTITY.replace(s) { m ->
            val body = m.groupValues[1]
            val code = when {
                body.startsWith("#x") || body.startsWith("#X") -> body.substring(2).toIntOrNull(16)
                body.startsWith("#") -> body.substring(1).toIntOrNull()
                else -> null
            }
            when {
                code != null && Character.isValidCodePoint(code) && code != 0 -> String(Character.toChars(code))
                code != null -> "�"
                else -> NAMED[body] ?: NAMED[body.lowercase()] ?: m.value
            }
        }
    }

    private val META_CHARSET = Regex("""<meta[^>]+charset\s*=\s*["']?\s*([A-Za-z0-9_.:-]+)""", RegexOption.IGNORE_CASE)

    /** The page's charset: the Content-Type header's, else a `<meta charset>` near the top, else UTF-8. */
    fun charset(contentType: String?, head: ByteArray): java.nio.charset.Charset {
        val fromHeader = contentType?.let { Regex("""charset\s*=\s*["']?([A-Za-z0-9_.:-]+)""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        val sniff = String(head, 0, minOf(head.size, 2048), Charsets.ISO_8859_1)
        val name = fromHeader ?: META_CHARSET.find(sniff)?.groupValues?.get(1)
        return name?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    }
}
