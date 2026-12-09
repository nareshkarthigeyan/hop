package social.hop.jam

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import social.hop.data.model.JamTrackInput
import social.hop.links.SafeFetcher
import social.hop.links.YouTube

/** Where a resolve stands: [done] of [total] looked up, [matched] found on YouTube. */
data class JamProgress(val done: Int, val total: Int, val matched: Int)

/** What a pasted link became. [unmatched]: tracks with no YouTube video found. */
data class JamResolved(
    val title: String,
    val tracks: List<JamTrackInput>,
    val unmatched: List<FoundTrack> = emptyList(),
)

/**
 * Turns what someone pasted into YouTube videos, on this phone, through [SafeFetcher]
 * (https only, public hosts, timeouts and byte caps). Spotify and Apple Music tracks are
 * matched by searching YouTube for "title artist" and taking the first video.
 */
class JamResolver(
    private val fetch: (url: String) -> String? = defaultFetch(SafeFetcher()),
    /** A single video's title (YouTube oEmbed). */
    private val videoTitle: (id: String) -> Pair<String, String>? = { id -> defaultTitle(id, fetch) },
) {
    suspend fun resolve(source: JamSource, progress: (JamProgress) -> Unit = {}): JamResolved = withContext(Dispatchers.IO) {
        when (source) {
            is JamSource.YouTubeVideo -> {
                val (title, artist) = videoTitle(source.id) ?: ("YouTube video" to "")
                JamResolved(title, listOf(JamTrackInput(source.id, title.take(100), artist.take(60))))
            }
            is JamSource.YouTubePlaylist -> {
                val page = fetch(JamLinks.playlistUrl(source.list)) ?: throw JamResolveException("Couldn't open that playlist")
                val list = JamParsers.youtubePlaylist(page)?.takeIf { it.tracks.isNotEmpty() }
                    ?: throw JamResolveException("That playlist is empty or private")
                JamResolved(list.title, list.tracks.mapNotNull { it.toInput() })
            }
            is JamSource.Search -> {
                val hit = search(source.query) ?: throw JamResolveException("Nothing found on YouTube")
                JamResolved(hit.title, listOfNotNull(hit.toInput()))
            }
            is JamSource.Spotify -> {
                val page = fetch(source.embedUrl) ?: throw JamResolveException("Couldn't open that Spotify link")
                val list = JamParsers.spotifyEmbed(page)?.takeIf { it.tracks.isNotEmpty() }
                    ?: throw JamResolveException("Couldn't read that Spotify link")
                match(list, progress)
            }
            is JamSource.AppleMusic -> {
                val page = fetch(source.url) ?: throw JamResolveException("Couldn't open that Apple Music link")
                val list = JamParsers.appleMusic(page, source.track)?.takeIf { it.tracks.isNotEmpty() }
                    ?: throw JamResolveException("Couldn't read that Apple Music link")
                match(list, progress)
            }
        }
    }

    private fun search(query: String): FoundTrack? = fetch(JamLinks.searchUrl(query))?.let(JamParsers::youtubeSearchFirst)

    /** Looks each track up on YouTube, 4 at a time, keeping the list's order. */
    private suspend fun match(list: FoundList, progress: (JamProgress) -> Unit): JamResolved = coroutineScope {
        val tracks = list.tracks.take(social.hop.data.model.JamLimits.QUEUE_MAX)
        val gate = Semaphore(4)
        var done = 0
        var matched = 0
        progress(JamProgress(0, tracks.size, 0))
        val found = tracks.map { t ->
            async {
                gate.withPermit {
                    val hit = runCatching { search(query(t)) }.getOrNull()
                    synchronized(this@JamResolver) {
                        done++
                        if (hit != null) matched++
                        progress(JamProgress(done, tracks.size, matched))
                    }
                    hit?.let {
                        // Keep the song's own name and artist; the video is how it plays.
                        JamTrackInput(it.videoId!!, t.title.take(100), t.artist.take(60), if (t.durationMs > 0) t.durationMs else it.durationMs)
                    }
                }
            }
        }.awaitAll()
        JamResolved(
            list.title,
            found.filterNotNull(),
            tracks.filterIndexed { i, _ -> found[i] == null },
        )
    }

    companion object {
        /** Pages run to ~2 MB (YouTube's are big); the data we need is in the first few. */
        const val PAGE_MAX_BYTES = 4 * 1024 * 1024

        fun query(t: FoundTrack): String = listOf(t.title, t.artist.substringBefore(',')).filter { it.isNotBlank() }.joinToString(" ")

        fun defaultFetch(fetcher: SafeFetcher): (String) -> String? = { url ->
            fetcher.get(url, PAGE_MAX_BYTES, "text/html,application/json;q=0.9,*/*;q=0.5", truncate = true)
                ?.bytes?.toString(Charsets.UTF_8)
        }

        private fun defaultTitle(id: String, fetch: (String) -> String?): Pair<String, String>? {
            val json = fetch(YouTube.oembed(id)) ?: return null
            val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
            val title = o.optString("title").takeIf { it.isNotBlank() } ?: return null
            return title to o.optString("author_name")
        }
    }
}

class JamResolveException(message: String) : Exception(message)

private fun FoundTrack.toInput(): JamTrackInput? =
    videoId?.let { JamTrackInput(it, title.take(100), artist.take(60), durationMs) }
