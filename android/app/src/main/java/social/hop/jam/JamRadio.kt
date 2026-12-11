package social.hop.jam

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import social.hop.data.model.JamTrackInput
import social.hop.links.SafeFetcher

/**
 * What to play next, worked out on this phone from YouTube's own radio for a video, the same
 * request YouTube Music makes for "Start radio": `youtubei/v1/next` with the playlist
 * `RDAMVM<id>` on music.youtube.com, or `RD<id>` on youtube.com for a plain video. No Hop server
 * and no key: the phone asks YouTube, as it does to play. Derived from BitChord's radio and
 * AutoPlay (kushagrasinghx/BitChord, `YtMusicRepository.radio`, `InnertubeParser.parseWatchQueue`,
 * `playback/Autoplay.kt`; GPL-3.0).
 *
 * A song (YouTube Music calls it an ATV or OMV) suggests songs; any other video suggests videos.
 * What comes back is kept for [CACHE_MS] per seed. When YouTube can't be reached, or answers
 * in a way this doesn't understand, [suggest] says null and the suggestions quietly hide.
 */
class JamRadio(
    /** POSTs a JSON body; null when it fails. */
    private val post: (url: String, json: String) -> String? = JamResolver.defaultPost(SafeFetcher()),
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    private class Entry(val at: Long, val tracks: List<JamTrackInput>?)

    private val cache = ConcurrentHashMap<String, Entry>()

    /**
     * Up to [count] songs (or videos) to play after [seed], without anything in [exclude]
     * (video ids: what's queued or played) or the seed itself. [seedDurationMs] decides whether
     * long videos fit (see [fits]). Null when YouTube couldn't be asked or understood.
     */
    suspend fun suggest(seed: String, seedDurationMs: Long, exclude: Set<String>, count: Int = SHEET_ROWS): List<JamTrackInput>? {
        if (!JamLinks.isVideoId(seed)) return null
        val now = clock()
        val hit = cache[seed]?.takeIf { now - it.at < if (it.tracks == null) FAILED_MS else CACHE_MS }
        val all = if (hit != null) hit.tracks else withContext(io) { fetch(seed, seedDurationMs) }.also {
            if (cache.size >= CACHE_MAX) cache.entries.removeIf { e -> now - e.value.at >= CACHE_MS }
            if (cache.size >= CACHE_MAX) cache.clear()
            cache[seed] = Entry(now, it)
        }
        return all?.filter { it.videoId != seed && it.videoId !in exclude }?.take(count)
    }

    /** What YouTube Music's search box would complete [input] to; empty when it can't say. */
    suspend fun typeahead(input: String): List<String> {
        val q = input.trim()
        if (q.length < 2 || q.length > 100) return emptyList()
        return withContext(io) {
            val body = JSONObject().put("context", context(MUSIC_CLIENT, MUSIC_VERSION)).put("input", q).toString()
            runCatching { post(SUGGEST_URL, body) }.getOrNull()?.let(JamParsers::searchSuggestions).orEmpty().take(TYPEAHEAD_MAX)
        }
    }

    /** Everything worth suggesting after [seed], best first; null if nothing could be read. */
    private fun fetch(seed: String, seedDurationMs: Long): List<JamTrackInput>? {
        val music = runCatching { post(MUSIC_NEXT_URL, nextBody(MUSIC_CLIENT, MUSIC_VERSION, seed, "RDAMVM$seed")) }.getOrNull()
            ?.let(JamParsers::watchQueue)
        val seedType = music?.firstOrNull { it.track.videoId == seed }?.type
        val rows: List<FoundTrack> = if (seedType in SONG_TYPES) {
            // A song plays on with songs, as YouTube Music does.
            val rest = music.orEmpty().filter { it.track.videoId != seed }
            (rest.filter { it.type in SONG_TYPES }.ifEmpty { rest }).map { it.track }
        } else {
            // Any other video plays on with videos: youtube.com's mix for it, then what it shows beside it.
            val web = runCatching { post(WEB_NEXT_URL, nextBody("WEB", JamResolver.FALLBACK_CLIENT_VERSION, seed, "RD$seed")) }.getOrNull()
            val mix = web?.let(JamParsers::watchQueue)
            val related = web?.let(JamParsers::relatedVideos).orEmpty()
            if (mix == null && related.isEmpty()) {
                // youtube.com couldn't be read: YouTube Music's answer is better than nothing.
                music?.map { it.track } ?: return null
            } else {
                mix.orEmpty().map { it.track } + related
            }
        }
        return rows
            .filter { it.videoId != null && fits(it.durationMs, seedDurationMs) }
            .distinctBy { it.videoId }
            .map { JamTrackInput(it.videoId!!, it.title.take(100), it.artist.take(59), it.durationMs) }
    }

    companion object {
        /** How long one seed's suggestions are kept. */
        const val CACHE_MS = 30 * 60 * 1000L
        /** A failed lookup isn't tried again for this long (the sheet may open and close often). */
        const val FAILED_MS = 2 * 60 * 1000L
        const val CACHE_MAX = 64
        /** Rows the add sheet's "Because …" shows. */
        const val SHEET_ROWS = 6
        const val TYPEAHEAD_MAX = 6
        /** Videos longer than this are left out unless the seed is as long. */
        const val LONG_MS = 20 * 60 * 1000L
        const val MUSIC_NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
        const val WEB_NEXT_URL = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false"
        const val SUGGEST_URL = "https://music.youtube.com/youtubei/v1/music/get_search_suggestions?prettyPrint=false"
        const val MUSIC_CLIENT = "WEB_REMIX"
        /** YouTube Music's web client version (it accepts older ones). */
        const val MUSIC_VERSION = "1.20251201.01.00"
        /** A song (ATV), its official video (OMV), or a label's upload of it. */
        val SONG_TYPES = setOf("MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC")

        /**
         * Live streams (no length) never fit; a video over [LONG_MS] fits only after a seed that
         * long too (long-form plays on with long-form).
         */
        fun fits(durationMs: Long, seedDurationMs: Long): Boolean =
            durationMs > 0 && (durationMs <= LONG_MS || seedDurationMs > LONG_MS)

        private fun context(client: String, version: String) =
            JSONObject().put("client", JSONObject().put("clientName", client).put("clientVersion", version).put("hl", "en"))

        fun nextBody(client: String, version: String, videoId: String, playlistId: String): String = JSONObject()
            .put("context", context(client, version))
            .put("videoId", videoId)
            .put("playlistId", playlistId)
            .toString()

        /** For tests and screenshots: never asks anyone. */
        val Offline: JamRadio get() = JamRadio(post = { _, _ -> null })
    }
}
