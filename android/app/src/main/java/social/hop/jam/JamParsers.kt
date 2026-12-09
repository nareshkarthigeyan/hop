package social.hop.jam

import org.json.JSONArray
import org.json.JSONObject

/** A track found on a page: a YouTube video when [videoId] is set, otherwise one to look up. */
data class FoundTrack(
    val title: String,
    val artist: String,
    val durationMs: Long = 0,
    val videoId: String? = null,
)

/** A page's list of tracks: a playlist, an album or one song. */
data class FoundList(val title: String, val tracks: List<FoundTrack>)

/**
 * Pure parsers for the pages Jam reads to fill a queue: YouTube search results and
 * playlists (`ytInitialData`), Spotify's embed page (`__NEXT_DATA__`) and Apple Music
 * (`serialized-server-data`). No network here: [JamResolver] fetches, these read.
 * Each returns null (or an empty list) on a page it doesn't understand, never throws.
 */
object JamParsers {

    /** The first video of a YouTube search results page. */
    fun youtubeSearchFirst(html: String): FoundTrack? = youtubeSearch(html).firstOrNull()

    /** The videos of a YouTube search results page, in order. */
    fun youtubeSearch(html: String): List<FoundTrack> {
        val data = ytInitialData(html) ?: return emptyList()
        val out = ArrayList<FoundTrack>()
        walk(data) { o ->
            val v = o.optJSONObject("videoRenderer") ?: return@walk
            val id = v.optString("videoId").takeIf(JamLinks::isVideoId) ?: return@walk
            out += FoundTrack(
                title = runs(v.optJSONObject("title")) ?: return@walk,
                artist = runs(v.optJSONObject("ownerText")) ?: runs(v.optJSONObject("longBylineText")).orEmpty(),
                durationMs = clock(v.optJSONObject("lengthText")?.optString("simpleText")),
                videoId = id,
            )
        }
        return out.distinctBy { it.videoId }
    }

    /** A YouTube playlist page: its title and the videos it shows (the first ~100). */
    fun youtubePlaylist(html: String): FoundList? {
        val data = ytInitialData(html) ?: return null
        val title = data.optJSONObject("metadata")?.optJSONObject("playlistMetadataRenderer")?.optString("title")
            ?.takeIf { it.isNotBlank() } ?: "YouTube playlist"
        val out = ArrayList<FoundTrack>()
        walk(data) { o ->
            o.optJSONObject("playlistVideoRenderer")?.let { v ->
                val id = v.optString("videoId").takeIf(JamLinks::isVideoId) ?: return@let
                out += FoundTrack(
                    title = runs(v.optJSONObject("title")) ?: return@let,
                    artist = runs(v.optJSONObject("shortBylineText")).orEmpty(),
                    durationMs = v.optString("lengthSeconds").toLongOrNull()?.times(1000)
                        ?: clock(v.optJSONObject("lengthText")?.optString("simpleText")),
                    videoId = id,
                )
            }
            o.optJSONObject("lockupViewModel")?.let { v ->
                if (v.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return@let
                val id = v.optString("contentId").takeIf(JamLinks::isVideoId) ?: return@let
                val meta = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return@let
                val name = meta.optJSONObject("title")?.optString("content")?.takeIf { it.isNotBlank() } ?: return@let
                val channel = meta.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")
                    ?.optJSONArray("metadataRows")?.optJSONObject(0)?.optJSONArray("metadataParts")
                    ?.optJSONObject(0)?.optJSONObject("text")?.optString("content").orEmpty()
                var dur = 0L
                walk(v.optJSONObject("contentImage") ?: JSONObject()) { b ->
                    val t = b.optJSONObject("thumbnailBadgeViewModel")?.optString("text")
                    if (dur == 0L && t != null) dur = clock(t)
                }
                out += FoundTrack(name, channel, dur, id)
            }
        }
        return FoundList(title, out.distinctBy { it.videoId })
    }

    /** Spotify's embed page for a track, album or playlist. */
    fun spotifyEmbed(html: String): FoundList? {
        val json = scriptJson(html, "__NEXT_DATA__") ?: return null
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val entity = root.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
            ?.optJSONObject("data")?.optJSONObject("entity") ?: return null
        val name = entity.optString("name").ifBlank { entity.optString("title") }
        val list = entity.optJSONArray("trackList")
        if (list != null) {
            val tracks = objects(list).mapNotNull { t ->
                val title = t.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                FoundTrack(title, t.optString("subtitle").replace(' ', ' ').trim(), t.optLong("duration"))
            }
            return FoundList(name.ifBlank { "Spotify" }, tracks)
        }
        // One track.
        val title = entity.optString("title").ifBlank { entity.optString("name") }.takeIf { it.isNotBlank() } ?: return null
        val artists = entity.optJSONArray("artists")?.let { a -> objects(a).map { it.optString("name") }.filter { it.isNotBlank() } }.orEmpty()
        return FoundList(title, listOf(FoundTrack(title, artists.joinToString(", "), entity.optLong("duration"))))
    }

    /** An Apple Music album, playlist or song page. [track]: only the song with this id. */
    fun appleMusic(html: String, track: String? = null): FoundList? {
        val json = scriptJson(html, "serialized-server-data") ?: return null
        // {"data": [{"data": {"sections": [...]}}]} (older pages: the inner array at the top).
        val outer = runCatching { JSONObject(json) }.getOrNull()?.optJSONArray("data")
            ?: runCatching { JSONArray(json) }.getOrNull() ?: return null
        val sections = outer.optJSONObject(0)?.optJSONObject("data")?.optJSONArray("sections") ?: return null
        var title = ""
        val tracks = ArrayList<Pair<String?, FoundTrack>>()
        for (s in objects(sections)) {
            val items = s.optJSONArray("items") ?: continue
            when (s.optString("itemKind")) {
                "containerDetailHeaderLockup" -> title = objects(items).firstOrNull()?.optString("title").orEmpty()
                "trackLockup" -> for (i in objects(items)) {
                    val name = i.optString("title").takeIf { it.isNotBlank() } ?: continue
                    val artist = i.optString("artistName").ifBlank {
                        i.optJSONArray("subtitleLinks")?.let { l -> objects(l).map { it.optString("title") }.filter { it.isNotBlank() }.joinToString(", ") }.orEmpty()
                    }
                    val id = i.optJSONObject("contentDescriptor")?.optJSONObject("identifiers")?.optString("storeAdamID")
                    tracks += id to FoundTrack(name, artist, i.optLong("duration"))
                }
            }
        }
        val picked = if (track != null) tracks.filter { it.first == track }.ifEmpty { tracks } else tracks
        if (picked.isEmpty()) return null
        val list = picked.map { it.second }
        return FoundList(if (track != null && list.size == 1) list[0].title else title.ifBlank { "Apple Music" }, list)
    }

    /** "3:45", "1:02:03" to milliseconds; 0 if unreadable. */
    fun clock(text: String?): Long {
        val parts = text?.trim()?.split(':') ?: return 0
        if (parts.size !in 2..3 || parts.any { p -> p.isEmpty() || !p.all(Char::isDigit) || p.length > 3 }) return 0
        return parts.fold(0L) { acc, p -> acc * 60 + p.toLong() } * 1000
    }

    // ---- helpers ----

    private fun ytInitialData(html: String): JSONObject? {
        for (marker in listOf("var ytInitialData = ", "window[\"ytInitialData\"] = ", "ytInitialData = ")) {
            val at = html.indexOf(marker)
            if (at < 0) continue
            val start = at + marker.length
            val end = jsonEnd(html, start) ?: continue
            return runCatching { JSONObject(html.substring(start, end)) }.getOrNull() ?: continue
        }
        return null
    }

    /** The index just past the JSON object starting at [start] (string-aware brace matching). */
    private fun jsonEnd(s: String, start: Int): Int? {
        if (start >= s.length || s[start] != '{') return null
        var depth = 0
        var inString = false
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i + 1
            }
            i++
        }
        return null
    }

    /** The body of `<script id="[id]" ...>`. */
    private fun scriptJson(html: String, id: String): String? {
        val m = Regex("""<script[^>]*\bid="${Regex.escape(id)}"[^>]*>""").find(html) ?: return null
        val end = html.indexOf("</script>", m.range.last + 1).takeIf { it > 0 } ?: return null
        return html.substring(m.range.last + 1, end).trim()
    }

    private fun runs(o: JSONObject?): String? {
        o ?: return null
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val r = o.optJSONArray("runs") ?: return null
        return objects(r).joinToString("") { it.optString("text") }.takeIf { it.isNotBlank() }
    }

    private fun objects(a: JSONArray): List<JSONObject> = (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    /** Visits every object under [o], depth first, in document order. */
    private fun walk(o: Any, visit: (JSONObject) -> Unit) {
        val stack = ArrayDeque<Any>()
        stack.addLast(o)
        while (stack.isNotEmpty()) {
            when (val x = stack.removeLast()) {
                is JSONObject -> {
                    visit(x)
                    val keys = x.keys().asSequence().toList()
                    for (k in keys.asReversed()) x.opt(k)?.let { if (it is JSONObject || it is JSONArray) stack.addLast(it) }
                }
                is JSONArray -> for (i in x.length() - 1 downTo 0) x.opt(i)?.let { if (it is JSONObject || it is JSONArray) stack.addLast(it) }
            }
        }
    }
}
