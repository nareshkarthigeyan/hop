package social.hop.jam

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import social.hop.links.YouTube

/**
 * What someone pasted into a Jam's "Add" field. Only YouTube plays; Spotify and Apple Music
 * links are converted track by track to YouTube videos (see [JamResolver]). Anything that is
 * not a link is a YouTube search.
 */
sealed interface JamSource {
    data class YouTubeVideo(val id: String) : JamSource
    data class YouTubePlaylist(val list: String) : JamSource
    data class Spotify(val kind: String, val id: String) : JamSource {
        /** The embed page, whose JSON names the tracks. */
        val embedUrl: String get() = "https://open.spotify.com/embed/$kind/$id"
    }
    /** [track]: the `?i=` song id of a link to one song on an album page. */
    data class AppleMusic(val url: String, val track: String?) : JamSource
    data class Search(val query: String) : JamSource
}

object JamLinks {
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val LIST_ID = Regex("^[A-Za-z0-9_-]{10,64}$")
    private val SPOTIFY_ID = Regex("^[A-Za-z0-9]{22}$")
    private val SPOTIFY_KINDS = setOf("track", "playlist", "album")
    private val APPLE_KINDS = setOf("album", "playlist", "song")

    fun isVideoId(s: String): Boolean = VIDEO_ID.matches(s)

    /** What [input] is, or null when it's empty or a link Jam can't use. */
    fun parse(input: String): JamSource? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("spotify:")) {
            val parts = text.split(':')
            if (parts.size == 3 && parts[1] in SPOTIFY_KINDS && SPOTIFY_ID.matches(parts[2])) return JamSource.Spotify(parts[1], parts[2])
            return null
        }
        val url = firstUrl(text) ?: return if (text.length <= 200) JamSource.Search(text.replace(Regex("\\s+"), " ")) else null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val query = params(uri.rawQuery)
        return when (host) {
            "youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com" -> {
                val list = query["list"]?.takeIf { LIST_ID.matches(it) }
                when {
                    segments.firstOrNull() == "playlist" && list != null -> JamSource.YouTubePlaylist(list)
                    else -> YouTube.id(url)?.let { JamSource.YouTubeVideo(it) }
                        ?: list?.let { JamSource.YouTubePlaylist(it) }
                }
            }
            "open.spotify.com", "play.spotify.com" -> {
                // open.spotify.com/intl-de/track/<id>, /embed/playlist/<id>
                val rest = segments.dropWhile { it.startsWith("intl-") || it == "embed" }
                val kind = rest.getOrNull(0)
                val id = rest.getOrNull(1)
                if (kind in SPOTIFY_KINDS && id != null && SPOTIFY_ID.matches(id)) JamSource.Spotify(kind!!, id) else null
            }
            "music.apple.com", "itunes.apple.com" -> {
                // music.apple.com/us/album/<slug>/<id>?i=<song id>, /us/playlist/<slug>/pl.<id>, /us/song/<slug>/<id>
                val kind = segments.getOrNull(1)
                if (segments.size < 3 || kind !in APPLE_KINDS) return null
                val track = query["i"]?.takeIf { it.all(Char::isDigit) && it.length in 1..20 }
                val clean = "https://music.apple.com/" + segments.joinToString("/") + (track?.let { "?i=$it" } ?: "")
                JamSource.AppleMusic(clean, track)
            }
            else -> null
        }
    }

    /** The YouTube page that lists a playlist's videos. */
    fun playlistUrl(list: String) = "https://www.youtube.com/playlist?list=$list"

    /** A YouTube search for [query] (videos only). */
    fun searchUrl(query: String) = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8") + "&sp=EgIQAQ%253D%253D"

    private fun firstUrl(text: String): String? =
        Regex("""https?://[^\s<>"]+""").find(text)?.value?.trimEnd('.', ',', ')', '!', '?')

    private fun params(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        for (pair in raw.split('&')) {
            val k = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }.getOrNull() ?: continue
            val v = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: continue
            out.putIfAbsent(k, v)
        }
        return out
    }
}
