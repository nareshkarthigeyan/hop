package social.hop.links

import java.net.URI
import java.net.URLDecoder

/** What kind of card a link gets. */
sealed interface LinkKind {
    val url: String

    /** A YouTube video: thumbnail and play button; playing opens the in-app Watch screen with the privacy-enhanced embed. */
    data class YouTubeVideo(override val url: String, val id: String, val startSeconds: Int = 0) : LinkKind {
        val thumbnail: String get() = YouTube.thumbnail(id)
        val embed: String get() = YouTube.embed(id, startSeconds)
        val watch: String get() = YouTube.watch(id, startSeconds)
    }

    /** A link straight to a picture: the picture is the card. */
    data class Image(override val url: String) : LinkKind

    /** Any other page: Open Graph / Twitter card / <title>. */
    data class Page(override val url: String) : LinkKind

    companion object {
        private val IMAGE_EXT = Regex("""(?i)\.(jpe?g|png|webp|gif)$""")

        fun of(url: String): LinkKind {
            YouTube.parse(url)?.let { (id, start) -> return YouTubeVideo(url, id, start) }
            val path = runCatching { URI(url).rawPath }.getOrNull().orEmpty()
            return if (IMAGE_EXT.containsMatchIn(path)) Image(url) else Page(url)
        }
    }
}

/** YouTube video ids and the URLs Hop builds from them. */
object YouTube {
    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val HOSTS = setOf("youtube.com", "youtube-nocookie.com")
    private val PATH_FORMS = setOf("shorts", "embed", "live", "v", "e")

    /** [raw] if it is a well-formed video id (11 letters, digits, - or _), else null. */
    fun cleanId(raw: String?): String? = raw?.trim()?.takeIf { ID.matches(it) }

    /** The video id in [url], or null if it isn't a YouTube video link. */
    fun id(url: String): String? = parse(url)?.first

    /** (video id, start in seconds) for any of YouTube's video URL forms. */
    fun parse(url: String): Pair<String, Int>? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.")?.removePrefix("music.") ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val query = params(uri.rawQuery)
        val id = when {
            host == "youtu.be" -> segments.firstOrNull()
            host in HOSTS -> when {
                segments.firstOrNull() == "watch" -> query["v"]
                segments.size >= 2 && segments[0] in PATH_FORMS -> segments[1]
                else -> null
            }
            else -> null
        } ?: return null
        if (!ID.matches(id)) return null
        val start = (query["t"] ?: query["start"])?.let(::seconds) ?: 0
        return id to start
    }

    /** "90", "90s", "1m30s", "1h2m3s" to seconds; 0 if unreadable. */
    fun seconds(t: String): Int {
        t.toIntOrNull()?.let { return it.coerceIn(0, 86_400) }
        val m = Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?$""").matchEntire(t) ?: return 0
        val (h, min, s) = m.destructured
        val total = (h.toIntOrNull() ?: 0) * 3600 + (min.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
        return total.coerceIn(0, 86_400)
    }

    fun thumbnail(id: String) = "https://img.youtube.com/vi/$id/hqdefault.jpg"

    /** The privacy-enhanced player: no cookies until the viewer plays. */
    fun embed(id: String, start: Int = 0) =
        "https://www.youtube-nocookie.com/embed/$id?autoplay=1&playsinline=1&rel=0&fs=1&controls=1" + if (start > 0) "&start=$start" else ""

    fun watch(id: String, start: Int = 0) = "https://www.youtube.com/watch?v=$id" + if (start > 0) "&t=${start}s" else ""

    /** The oEmbed endpoint for the title. */
    fun oembed(id: String) = "https://www.youtube.com/oembed?format=json&url=" +
        java.net.URLEncoder.encode(watch(id), "UTF-8")

    private fun params(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        for (pair in raw.split('&')) {
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            val key = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrNull() ?: continue
            if (key !in out) out[key] = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
        }
        return out
    }
}
