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

/**
 * A row of a watch queue (YouTube's radio for a video). [type] is YouTube Music's
 * `musicVideoType`: `MUSIC_VIDEO_TYPE_ATV` (a song), `_OMV` (its official video), `_UGC` (any
 * other upload); null from youtube.com, which doesn't say.
 */
data class RadioRow(val track: FoundTrack, val type: String?)

/** A page's list of tracks: a playlist, an album or one song. */
data class FoundList(val title: String, val tracks: List<FoundTrack>)

/**
 * One page of a YouTube playlist: its videos, and [continuation], the token that asks YouTube's
 * own web API (`youtubei/v1/browse`, what the playlist page itself calls as you scroll) for the
 * next page; null on the last page.
 */
data class PlaylistPage(val title: String, val tracks: List<FoundTrack>, val continuation: String?)

/**
 * Pure parsers for the pages Jam reads to fill a queue: YouTube search results and
 * playlists (`ytInitialData`), Spotify's embed page (`__NEXT_DATA__`) and Apple Music
 * (`serialized-server-data`). No network here: [JamResolver] fetches, these read.
 * Each returns null (or an empty list) on a page it doesn't understand, never throws.
 */
object JamParsers {

    /**
     * A video's length in ms from YouTube's player data (`youtubei/v1/player`); null when it
     * doesn't say (a removed video, a live stream).
     */
    fun youtubePlayerLengthMs(json: String): Long? = runCatching {
        JSONObject(json).optJSONObject("videoDetails")?.optString("lengthSeconds")?.toLongOrNull()
    }.getOrNull()?.takeIf { it > 0 }?.times(1000)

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
    fun youtubePlaylist(html: String): FoundList? = youtubePlaylistPage(html)?.let { FoundList(it.title, it.tracks) }

    /** A YouTube playlist page: its title, the first ~100 videos and the token for more. */
    fun youtubePlaylistPage(html: String): PlaylistPage? {
        val data = ytInitialData(html) ?: return null
        val title = data.optJSONObject("metadata")?.optJSONObject("playlistMetadataRenderer")?.optString("title")
            ?.takeIf { it.isNotBlank() } ?: "YouTube playlist"
        return PlaylistPage(title, playlistVideos(data), listContinuation(data))
    }

    /**
     * The answer to a continuation request: the next videos and the token after them. Only the
     * appended items count (the answer may repeat the page's other parts). Null if unreadable.
     */
    fun youtubePlaylistContinuation(json: String): PlaylistPage? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val actions = root.optJSONArray("onResponseReceivedActions") ?: return null
        val items = objects(actions).firstNotNullOfOrNull {
            (it.optJSONObject("appendContinuationItemsAction") ?: it.optJSONObject("reloadContinuationItemsCommand"))
                ?.optJSONArray("continuationItems")
        } ?: return null
        return PlaylistPage("", playlistVideos(items), continuationAtEnd(items))
    }

    /** The web client version a YouTube page names (continuation requests send it back). */
    fun innertubeClientVersion(html: String): String? =
        Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([0-9.]{1,40})"""").find(html)?.groupValues?.get(1)

    /** How many songs an open.spotify.com page says its playlist or album has (its `music:song_count`). */
    fun spotifySongCount(html: String): Int? =
        Regex("""<meta[^>]*name="music:song_count"[^>]*content="(\d{1,6})"""").find(html)?.groupValues?.get(1)?.toIntOrNull()

    /** The playlist videos under [data], in order. */
    private fun playlistVideos(data: Any): List<FoundTrack> {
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
            o.optJSONObject("lockupViewModel")?.let { v -> lockupVideo(v)?.let { out += it } }
        }
        return out.distinctBy { it.videoId }
    }

    /** A video in the new lockup layout (playlists, related videos); null for anything else. */
    private fun lockupVideo(v: JSONObject): FoundTrack? {
        if (v.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val id = v.optString("contentId").takeIf(JamLinks::isVideoId) ?: return null
        val meta = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val name = meta.optJSONObject("title")?.optString("content")?.takeIf { it.isNotBlank() } ?: return null
        val channel = meta.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")
            ?.optJSONArray("metadataRows")?.optJSONObject(0)?.optJSONArray("metadataParts")
            ?.optJSONObject(0)?.optJSONObject("text")?.optString("content").orEmpty()
        var dur = 0L
        walk(v.optJSONObject("contentImage") ?: JSONObject()) { b ->
            val t = b.optJSONObject("thumbnailBadgeViewModel")?.optString("text")
            if (dur == 0L && t != null) dur = clock(t)
        }
        return FoundTrack(name, channel, dur, id)
    }

    /**
     * The rows of a watch queue: the answer to `youtubei/v1/next` with a radio playlist
     * (`RDAMVM<id>` on YouTube Music, `RD<id>` on youtube.com), the seed first. YouTube Music
     * says what each row is ([RadioRow.type]); youtube.com doesn't. Null when [json] isn't JSON.
     */
    fun watchQueue(json: String): List<RadioRow>? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val out = ArrayList<RadioRow>()
        walk(root) { o ->
            val v = o.optJSONObject("playlistPanelVideoRenderer") ?: return@walk
            if (v.has("unplayableText")) return@walk
            val id = v.optString("videoId").takeIf(JamLinks::isVideoId) ?: return@walk
            val title = runs(v.optJSONObject("title")) ?: return@walk
            // YouTube Music packs "Artist • Album • Year" (or "• 9B views") into the byline: the
            // runs before the first bullet are the credit. youtube.com's is the channel alone.
            val byline = (v.optJSONObject("longBylineText") ?: v.optJSONObject("shortBylineText"))?.let { b ->
                b.optString("simpleText").takeIf { it.isNotBlank() }
                    ?: b.optJSONArray("runs")?.let { r -> objects(r).map { it.optString("text") }.takeWhile { "•" !in it }.joinToString("") }
            }.orEmpty().trim()
            val type = v.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")
                ?.optJSONObject("watchEndpointMusicSupportedConfigs")?.optJSONObject("watchEndpointMusicConfig")
                ?.optString("musicVideoType")?.takeIf { it.isNotBlank() }
            val length = v.optJSONObject("lengthText")?.let { runs(it) }
            out += RadioRow(FoundTrack(title, byline, clock(length), id), type)
        }
        return out.distinctBy { it.track.videoId }
    }

    /**
     * The videos youtube.com suggests beside a video (a `youtubei/v1/next` answer's side column),
     * in order. Empty when there are none or the layout is unknown.
     */
    fun relatedVideos(json: String): List<FoundTrack> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val side = root.optJSONObject("contents")?.optJSONObject("twoColumnWatchNextResults")?.optJSONObject("secondaryResults")
            ?: return emptyList()
        val out = ArrayList<FoundTrack>()
        walk(side) { o -> o.optJSONObject("lockupViewModel")?.let { v -> lockupVideo(v)?.let { out += it } } }
        return out.distinctBy { it.videoId }
    }

    /** What YouTube Music's search box offers for a half-typed query (`music/get_search_suggestions`). */
    fun searchSuggestions(json: String): List<String> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>()
        walk(root) { o ->
            val r = o.optJSONObject("searchSuggestionRenderer") ?: return@walk
            val q = r.optJSONObject("navigationEndpoint")?.optJSONObject("searchEndpoint")?.optString("query")?.takeIf { it.isNotBlank() }
                ?: runs(r.optJSONObject("suggestion"))
            if (q != null && q.length <= 200) out += q
        }
        return out.distinct()
    }

    /**
     * A playlist as `youtubei/v1/browse` with `VL<id>` answers it: the same data as the page's
     * `ytInitialData`, as JSON. Null if unreadable.
     */
    fun youtubePlaylistBrowse(json: String): PlaylistPage? {
        val data = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val title = data.optJSONObject("metadata")?.optJSONObject("playlistMetadataRenderer")?.optString("title")
            ?.takeIf { it.isNotBlank() } ?: "YouTube playlist"
        return PlaylistPage(title, playlistVideos(data), listContinuation(data))
    }

    /** A video entry of a playlist (either layout). */
    private fun isVideo(o: JSONObject): Boolean =
        o.has("playlistVideoRenderer") ||
            o.optJSONObject("lockupViewModel")?.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO"

    /**
     * The token that continues the list of videos: the one at the end of the array that holds
     * them (a page has others, for more sections).
     */
    private fun listContinuation(data: JSONObject): String? {
        var found: String? = null
        walkArrays(data) { a ->
            if (found == null && objects(a).any(::isVideo)) found = continuationAtEnd(a)
        }
        return found
    }

    /** The continuation token of [items]' last entry, in the old or the new layout. */
    private fun continuationAtEnd(items: JSONArray): String? {
        val last = items.optJSONObject(items.length() - 1) ?: return null
        val cmd = last.optJSONObject("continuationItemRenderer")?.let { r ->
            r.optJSONObject("continuationEndpoint")?.let { e ->
                e.optJSONObject("continuationCommand")
                    ?: e.optJSONObject("commandExecutorCommand")?.optJSONArray("commands")?.let { cs ->
                        objects(cs).firstNotNullOfOrNull { it.optJSONObject("continuationCommand") }
                    }
            }
        } ?: last.optJSONObject("continuationItemViewModel")?.optJSONObject("continuationCommand")?.let { c ->
            c.optJSONObject("innertubeCommand")?.optJSONObject("continuationCommand") ?: c.optJSONObject("continuationCommand")
        }
        return cmd?.optString("token")?.takeIf { it.isNotBlank() && it.length <= 2_000 }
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

    /** Visits every array under [o] (itself included), depth first, in document order. */
    private fun walkArrays(o: Any, visit: (JSONArray) -> Unit) {
        val stack = ArrayDeque<Any>()
        stack.addLast(o)
        while (stack.isNotEmpty()) {
            val x = stack.removeLast()
            val children = when (x) {
                is JSONObject -> x.keys().asSequence().toList().mapNotNull { x.opt(it) }
                is JSONArray -> { visit(x); (0 until x.length()).mapNotNull { x.opt(it) } }
                else -> emptyList()
            }
            for (c in children.asReversed()) if (c is JSONObject || c is JSONArray) stack.addLast(c)
        }
    }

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
