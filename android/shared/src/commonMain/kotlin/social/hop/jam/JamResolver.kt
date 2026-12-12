package social.hop.jam

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import social.hop.data.model.JamLimits
import social.hop.data.model.JamTrackInput
import social.hop.links.SafeFetcher
import social.hop.links.YouTube

/**
 * Where a resolve stands: [done] of [total] tracks looked up ([total] 0 while unknown, as for a
 * YouTube playlist still being paged through), [matched] of them found on YouTube.
 */
data class JamProgress(val done: Int, val total: Int, val matched: Int)

/**
 * What a pasted link became. [unmatched]: tracks with no YouTube video found. [note]: why fewer
 * tracks came than the source has, when that is known (Spotify shares only the first 100 of a
 * playlist; the queue is full).
 */
data class JamResolved(
    val title: String,
    val tracks: List<JamTrackInput>,
    val unmatched: List<FoundTrack> = emptyList(),
    val note: String? = null,
)

/**
 * Turns what someone pasted into YouTube videos, on this phone, through [SafeFetcher]
 * (https only, public hosts, timeouts and byte caps). Spotify and Apple Music tracks are
 * matched by searching YouTube for "title artist" and taking the first video.
 *
 * Long lists come in batches ([stream]): a YouTube playlist page by page (the page holds ~100
 * videos; the rest come from YouTube's own continuation API, as when scrolling the page), and
 * Spotify or Apple Music tracks a few at a time as they are matched, in the list's order.
 */
class JamResolver(
    private val fetch: (url: String) -> String? = defaultFetch(SafeFetcher()),
    /** POSTs a JSON body, for YouTube's continuation API. */
    private val post: (url: String, json: String) -> String? = defaultPost(SafeFetcher()),
    /** A single video's title (YouTube oEmbed). */
    private val videoTitle: (id: String) -> Pair<String, String>? = { id -> defaultTitle(id, fetch) },
    /** A single video's length in ms (YouTube's player data), null when unknown. */
    private val videoLength: (id: String) -> Long? = { id -> defaultLength(id, post) },
    /** Where the blocking fetches run. */
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    /** Everything [source] lists (up to [limit] tracks), at once. */
    suspend fun resolve(source: JamSource, limit: Int = JamLimits.QUEUE_MAX, progress: (JamProgress) -> Unit = {}): JamResolved =
        stream(source, limit, onTracks = {}, progress = progress)

    /**
     * Resolves [source], handing each batch of found tracks to [onTracks] as soon as it is ready
     * (in the source's order), up to [limit] tracks. Returns everything found.
     */
    suspend fun stream(
        source: JamSource,
        limit: Int = JamLimits.QUEUE_MAX,
        onTitle: (String) -> Unit = {},
        onTracks: suspend (List<JamTrackInput>) -> Unit,
        progress: (JamProgress) -> Unit = {},
    ): JamResolved = withContext(io) {
        when (source) {
            is JamSource.YouTubeVideo -> coroutineScope {
                // Its length too, so the room can end it on time whatever the players do (#129).
                val length = async { runCatching { videoLength(source.id) }.getOrNull() ?: 0L }
                val (title, artist) = videoTitle(source.id) ?: ("YouTube video" to "")
                val tracks = listOf(JamTrackInput(source.id, title.take(100), artist.take(60), length.await()))
                onTracks(tracks)
                JamResolved(title, tracks)
            }
            is JamSource.YouTubePlaylist -> playlist(source, limit, onTitle, onTracks, progress)
            is JamSource.Search -> {
                val hit = search(source.query) ?: throw JamResolveException("Nothing found on YouTube")
                val tracks = listOfNotNull(hit.toInput())
                onTracks(tracks)
                JamResolved(hit.title, tracks)
            }
            is JamSource.Spotify -> {
                val page = fetch(source.embedUrl) ?: throw JamResolveException("Couldn't open that Spotify link")
                val list = JamParsers.spotifyEmbed(page)?.takeIf { it.tracks.isNotEmpty() }
                    ?: throw JamResolveException("Couldn't read that Spotify link")
                onTitle(list.title)
                // A hard limit: Spotify shares no more than this without signing in (Hop doesn't sign in).
                val shared = list.copy(tracks = list.tracks.take(SPOTIFY_EMBED_MAX))
                match(shared, limit, spotifyNote(source, list), onTracks, progress)
            }
            is JamSource.AppleMusic -> {
                val page = fetch(source.url) ?: throw JamResolveException("Couldn't open that Apple Music link")
                val list = JamParsers.appleMusic(page, source.track)?.takeIf { it.tracks.isNotEmpty() }
                    ?: throw JamResolveException("Couldn't read that Apple Music link")
                onTitle(list.title)
                match(list, limit, null, onTracks, progress)
            }
        }
    }

    /**
     * The top [count] videos YouTube finds for [query], in its order, for the person to pick
     * from (the Add sheet's search). Empty when nothing is found; null when YouTube couldn't be
     * reached.
     */
    suspend fun choices(query: String, count: Int = SEARCH_CHOICES): List<JamTrackInput>? = withContext(io) {
        val page = fetch(JamLinks.searchUrl(query)) ?: return@withContext null
        JamParsers.youtubeSearch(page).mapNotNull { it.toInput() }.take(count)
    }

    private fun search(query: String): FoundTrack? = fetch(JamLinks.searchUrl(query))?.let(JamParsers::youtubeSearchFirst)

    /** A YouTube playlist, page after page, until its end or [limit]. */
    private suspend fun playlist(
        source: JamSource.YouTubePlaylist,
        limit: Int,
        onTitle: (String) -> Unit,
        onTracks: suspend (List<JamTrackInput>) -> Unit,
        progress: (JamProgress) -> Unit,
    ): JamResolved = coroutineScope {
        // YouTube's web API first (`browse` with `VL<id>`, the playlist page's own data as JSON,
        // and no cookie wall); the page itself if that doesn't answer.
        val browsed = runCatching { post(CONTINUATION_URL, browseBody(FALLBACK_CLIENT_VERSION, "VL" + source.list)) }.getOrNull()
            ?.let(JamParsers::youtubePlaylistBrowse)?.takeIf { it.tracks.isNotEmpty() }
        val html = if (browsed == null) fetch(JamLinks.playlistUrl(source.list)) ?: throw JamResolveException("Couldn't open that playlist") else null
        val first = browsed ?: html?.let(JamParsers::youtubePlaylistPage)?.takeIf { it.tracks.isNotEmpty() }
            ?: throw JamResolveException("That playlist is empty or private")
        onTitle(first.title)
        val version = html?.let(JamParsers::innertubeClientVersion) ?: FALLBACK_CLIENT_VERSION
        val seen = HashSet<String>()
        val all = ArrayList<JamTrackInput>()
        var page: PlaylistPage? = first
        var note: String? = null
        var pages = 0
        while (page != null) {
            val fresh = page.tracks.mapNotNull { it.toInput() }.filter { seen.add(it.videoId) }
            // A later page with nothing new would only repeat itself: stop.
            if (fresh.isEmpty() && pages > 0) break
            val room = limit - all.size
            val take = fresh.take(room)
            all += take
            if (take.isNotEmpty()) onTracks(take)
            progress(JamProgress(all.size, 0, all.size))
            pages++
            if (fresh.size > room || (all.size >= limit && page.continuation != null)) {
                note = FULL
                break
            }
            val token = page.continuation ?: break
            if (pages >= MAX_PAGES) break
            ensureActive()
            page = post(CONTINUATION_URL, continuationBody(version, token))?.let(JamParsers::youtubePlaylistContinuation)
            if (page == null) note = "YouTube stopped answering after ${all.size} videos"
        }
        JamResolved(first.title, all, note = note)
    }

    /**
     * Looks each track up on YouTube, [PARALLEL] at a time, handing matches on in the list's
     * order every [BATCH] tracks.
     */
    private suspend fun match(
        list: FoundList,
        limit: Int,
        note: String?,
        onTracks: suspend (List<JamTrackInput>) -> Unit,
        progress: (JamProgress) -> Unit,
    ): JamResolved = coroutineScope {
        val tracks = list.tracks.take(limit)
        val gate = Semaphore(PARALLEL)
        var done = 0
        var matched = 0
        progress(JamProgress(0, tracks.size, 0))
        val found = ArrayList<JamTrackInput>()
        val unmatched = ArrayList<FoundTrack>()
        for (batch in tracks.chunked(BATCH)) {
            val hits = batch.map { t ->
                async {
                    gate.withPermit {
                        val hit = runCatching { search(query(t)) }.getOrNull()
                        synchronized(this@JamResolver) {
                            done++
                            if (hit?.videoId != null) matched++
                            progress(JamProgress(done, tracks.size, matched))
                        }
                        // Keep the song's own name and artist; the video is how it plays, so its
                        // length is the video's (the catalogue's only when YouTube doesn't say).
                        hit?.videoId?.let { JamTrackInput(it, t.title.take(100), t.artist.take(60), if (hit.durationMs > 0) hit.durationMs else t.durationMs) }
                    }
                }
            }.awaitAll()
            val ok = hits.filterNotNull()
            found += ok
            unmatched += batch.filterIndexed { i, _ -> hits[i] == null }
            if (ok.isNotEmpty()) onTracks(ok)
        }
        JamResolved(list.title, found, unmatched, note ?: FULL.takeIf { list.tracks.size > limit })
    }

    /**
     * Spotify's embed page lists at most [SPOTIFY_EMBED_MAX] tracks, and Spotify shares no more
     * without signing in. When a list fills the embed, its public page says how many it has: a
     * longer one (or one that doesn't say) gets a plain note.
     */
    private fun spotifyNote(source: JamSource.Spotify, list: FoundList): String? {
        if (source.kind == "track" || list.tracks.size < SPOTIFY_EMBED_MAX) return null
        val count = fetch("https://open.spotify.com/${source.kind}/${source.id}")?.let(JamParsers::spotifySongCount)
        return if (count == null || count > SPOTIFY_EMBED_MAX) SPOTIFY_NOTE else null
    }

    companion object {
        /** Pages run to ~2 MB (YouTube's are big); the data we need is in the first few. */
        const val PAGE_MAX_BYTES = 4 * 1024 * 1024
        /** Lookups at once when matching to YouTube. */
        const val PARALLEL = 4
        /** Matched tracks are added this many at a time. */
        const val BATCH = 12
        const val SPOTIFY_EMBED_MAX = 100

        /** How many search results the Add sheet offers. */
        const val SEARCH_CHOICES = 4
        const val SPOTIFY_NOTE = "Added the first 100 songs. Spotify only shares 100 without signing in."
        /** A playlist page holds ~100 videos: enough pages for a full queue, and a stop if YouTube loops. */
        const val MAX_PAGES = JamLimits.QUEUE_MAX / 50
        const val CONTINUATION_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        /** What YouTube's own player asks about a video; its answer says the video's length. */
        const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        /** Used when the page doesn't name its version (YouTube accepts older ones). */
        const val FALLBACK_CLIENT_VERSION = "2.20251201.00.00"
        val FULL = "The queue is full: it holds ${String.format(java.util.Locale.US, "%,d", JamLimits.QUEUE_MAX)} songs"

        fun query(t: FoundTrack): String = listOf(t.title, t.artist.substringBefore(',')).filter { it.isNotBlank() }.joinToString(" ")

        /** What the playlist page itself sends to get its next videos. */
        fun continuationBody(clientVersion: String, token: String): String = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", clientVersion).put("hl", "en")))
            .put("continuation", token)
            .toString()

        /** Asks for a video's player data, as the watch page does. */
        fun playerBody(clientVersion: String, videoId: String): String = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", clientVersion).put("hl", "en")))
            .put("videoId", videoId)
            .toString()

        /** Asks for a whole playlist ([browseId] `VL<id>`), as its page does. */
        fun browseBody(clientVersion: String, browseId: String): String = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", clientVersion).put("hl", "en")))
            .put("browseId", browseId)
            .toString()

        fun defaultFetch(fetcher: SafeFetcher): (String) -> String? = { url ->
            fetcher.get(url, PAGE_MAX_BYTES, "text/html,application/json;q=0.9,*/*;q=0.5", truncate = true)
                ?.bytes?.toString(Charsets.UTF_8)
        }

        fun defaultPost(fetcher: SafeFetcher): (String, String) -> String? = { url, json ->
            fetcher.post(url, json.toByteArray(Charsets.UTF_8), "application/json", PAGE_MAX_BYTES, "application/json", deadlineMs = SafeFetcher.MAX_DEADLINE_MS)
                ?.bytes?.toString(Charsets.UTF_8)
        }

        private fun defaultLength(id: String, post: (String, String) -> String?): Long? =
            post(PLAYER_URL, playerBody(FALLBACK_CLIENT_VERSION, id))?.let(JamParsers::youtubePlayerLengthMs)

        private fun defaultTitle(id: String, fetch: (String) -> String?): Pair<String, String>? {
            val json = fetch(YouTube.oembed(id)) ?: return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val title = o.optString("title").takeIf { it.isNotBlank() } ?: return null
            return title to o.optString("author_name")
        }
    }
}

class JamResolveException(message: String) : Exception(message)

private fun FoundTrack.toInput(): JamTrackInput? =
    videoId?.let { JamTrackInput(it, title.take(100), artist.take(60), durationMs) }
