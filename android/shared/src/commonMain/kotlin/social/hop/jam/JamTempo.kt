package social.hop.jam

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import social.hop.links.SafeFetcher

/**
 * A song's tempo, for the Jam mark's head-bob: looked up on Deezer's public API (no account, no
 * key) by title and artist, and nothing else: `search?q=<artist title>`, then `track/{id}` for its
 * `bpm`. Only for the song playing in the Jam I'm in ([JamManager] asks), once per track: the
 * answer (or that there is none) is kept for the session. Requests go through [SafeFetcher]
 * (https only, public addresses, a generic User-Agent, no cookies).
 *
 * Null when the song can't be found or Deezer has no tempo for it (it says 0): the mark then
 * nods at [DEFAULT_BPM].
 */
class JamTempo(
    private val fetch: (url: String) -> String? = defaultFetch(SafeFetcher()),
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    private val cache = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > CACHE_SIZE
    }

    /** What's known for [key] without asking: null when not looked up yet, [NONE] when there's no tempo. */
    fun cached(key: String): Int? = synchronized(cache) { cache[key] }

    /** The tempo of [title] by [artist], kept under [key] (the track's video id). */
    suspend fun bpm(key: String, title: String, artist: String): Int? {
        cached(key)?.let { return it.takeIf { b -> b != NONE } }
        val q = query(title, artist) ?: return null
        val found = withContext(io) {
            runCatching {
                val id = fetch(SEARCH + java.net.URLEncoder.encode(q, "UTF-8"))?.let(::firstTrackId)
                id?.let { fetch(TRACK + it) }?.let(::trackBpm)
            }.getOrNull()
        }
        synchronized(cache) { cache[key] = found ?: NONE }
        return found
    }

    companion object {
        /** A gentle nod when the tempo is unknown. */
        const val DEFAULT_BPM = 84
        private const val NONE = -1
        private const val CACHE_SIZE = 200
        private const val MAX_BYTES = 64 * 1024
        private const val SEARCH = "https://api.deezer.com/search?limit=1&q="
        private const val TRACK = "https://api.deezer.com/track/"

        fun defaultFetch(fetcher: SafeFetcher): (String) -> String? = { url ->
            fetcher.get(url, MAX_BYTES, "application/json", truncate = false)?.bytes?.toString(Charsets.UTF_8)
        }

        /** Words YouTube titles and channels add that aren't part of the song. */
        private val noise = Regex(
            """(?i)\s*[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|live|remaster|hd|4k|mv)[^)\]]*[)\]]""",
        )
        private val channelNoise = Regex("""(?i)\s*(-\s*topic|vevo|official)\s*$""")

        /**
         * The search for [title] by [artist]: YouTube's extras dropped ("(Official Video)",
         * "Artist - Topic", "VEVO"), and the artist left out when the title already names it
         * ("Artist - Song"). Null when nothing is left to look for.
         */
        fun query(title: String, artist: String): String? {
            val t = noise.replace(title, "").replace(Regex("""(?i)\s*\b(ft|feat)\.?\s.*$"""), "").trim()
            val a = channelNoise.replace(artist, "").trim()
            if (t.isBlank()) return null
            val q = if (a.isBlank() || t.contains(a, ignoreCase = true)) t else "$a $t"
            return q.take(120)
        }

        /** The first result's track id in a search answer. */
        fun firstTrackId(json: String): Long? {
            val data = runCatching { JSONObject(json).optJSONArray("data") }.getOrNull() ?: return null
            val first = data.optJSONObject(0) ?: return null
            return first.optLong("id", 0L).takeIf { it > 0 }
        }

        /**
         * The tempo in a track answer, null when unknown (0) or implausible. A very fast tempo is
         * halved: the mark nods on every other beat rather than racing.
         */
        fun trackBpm(json: String): Int? {
            val bpm = runCatching { JSONObject(json).optDouble("bpm", 0.0) }.getOrNull() ?: return null
            if (bpm.isNaN() || bpm < 40.0 || bpm > 250.0) return null
            var b = bpm
            while (b > 150.0) b /= 2
            return Math.round(b).toInt()
        }
    }
}
