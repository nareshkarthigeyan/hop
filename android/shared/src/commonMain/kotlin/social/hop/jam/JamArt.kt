package social.hop.jam

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import social.hop.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A video's YouTube thumbnail, the artwork of audio mode (mini-player, notification), kept for a while. */
object JamArt {
    private val cache = LruCache<String, Bitmap>(24) // the queue around now, and a search's results

    fun cached(videoId: String): Bitmap? = cache.get(videoId)

    /** Screenshots and tests: a thumbnail as though it had been fetched. */
    @androidx.annotation.VisibleForTesting
    fun put(videoId: String, bitmap: Bitmap) {
        cache.put(videoId, bitmap)
    }

    /** Small thumbnails for lists (the library, suggestions): many of them, at a quarter of the size. */
    private val small = LruCache<String, Bitmap>(120)

    /** A list row's thumbnail: the big one if it's here already, else YouTube's 320 x 180 one. */
    fun cachedSmall(videoId: String): Bitmap? = cache.get(videoId) ?: small.get(videoId)

    suspend fun loadSmall(videoId: String): Bitmap? {
        cachedSmall(videoId)?.let { return it }
        if (!JamLinks.isVideoId(videoId)) return null
        val b = withContext(Dispatchers.IO) { fetch("https://i.ytimg.com/vi/$videoId/mqdefault.jpg", 320) }
        if (b != null) small.put(videoId, b)
        return b
    }

    private fun fetch(url: String, maxEdge: Int = Int.MAX_VALUE): Bitmap? = runCatching {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 8_000
        try {
            c.inputStream.use { social.hop.media.ImageCodec.decodeBytes(it.readBytes(), maxEdge) }
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    /** Null if it isn't a video id or the picture can't be fetched. */
    suspend fun load(videoId: String): Bitmap? {
        cache.get(videoId)?.let { return it }
        if (!JamLinks.isVideoId(videoId)) return null
        val b = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL("https://i.ytimg.com/vi/$videoId/hqdefault.jpg").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8_000
                c.readTimeout = 8_000
                try {
                    c.inputStream.use { social.hop.media.ImageCodec.decodeBytes(it.readBytes(), Int.MAX_VALUE) }
                } finally {
                    c.disconnect()
                }
            }.getOrNull()
        }
        if (b != null) cache.put(videoId, b)
        return b
    }
}
