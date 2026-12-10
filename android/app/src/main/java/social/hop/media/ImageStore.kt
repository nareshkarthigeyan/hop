package social.hop.media

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import social.hop.data.HopBackend
import social.hop.data.model.HopEvent
import social.hop.data.model.PostImage

/** A set of images to show full screen, starting at [index]. */
/** [post] is the post the images belong to, when there is one: the viewer then shows its caption and actions. */
data class ViewerRequest(val images: List<PostImage>, val index: Int, val post: social.hop.data.model.Post? = null) {
    /** Saving to the gallery is only for my own photos; other people's can be viewed, not saved. */
    val canSave: Boolean get() = post?.author?.isMe == true
}

/**
 * Decoded post images for the whole app: blurred previews (instant) and full
 * images (from the core's blob store), with an in-memory LRU over both.
 */
class ImageStore(private val backend: HopBackend, private val scope: CoroutineScope) {

    private val full = object : LruCache<String, ImageBitmap>(FULL_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val previews = LruCache<String, ImageBitmap>(400)
    /** Decoded chat photos, so scrolling back through a chat doesn't decode them again. */
    private val chatPhotos = object : LruCache<String, ImageBitmap>(CHAT_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    private val _ready = MutableSharedFlow<String>(extraBufferCapacity = 64)
    /** Hashes whose full image just arrived on this phone. */
    val ready: SharedFlow<String> = _ready.asSharedFlow()

    private val _fetching = MutableStateFlow<Set<String>>(emptySet())
    val fetching: StateFlow<Set<String>> = _fetching.asStateFlow()

    /** Images the user has fetched this session (the post rows may still say unavailable until they reload). */
    private val _arrived = MutableStateFlow<Set<String>>(emptySet())
    val arrived: StateFlow<Set<String>> = _arrived.asStateFlow()

    /** The full-screen viewer, shown over everything by the root. */
    val viewer = MutableStateFlow<ViewerRequest?>(null)

    /** Wakes images waiting to retry a read: a hash when that image arrived, null when the node (re)started. */
    private val nudges = MutableSharedFlow<String?>(extraBufferCapacity = 64)

    fun start() {
        scope.launch {
            backend.events.collect { e ->
                when (e) {
                    is HopEvent.ImageReady -> {
                        _fetching.update { it - e.hash }
                        _arrived.update { it + e.hash }
                        _ready.emit(e.hash)
                        nudges.emit(e.hash)
                    }
                    is HopEvent.StatusChanged -> nudges.emit(null)
                    else -> Unit
                }
            }
        }
    }

    /**
     * The preview, decoded and ready to draw blurred. On API 31+ the caller blurs
     * with a RenderEffect; below that the pixels are stack-blurred here.
     */
    fun preview(image: PostImage): ImageBitmap? {
        previews.get(image.hash)?.let { return it }
        val decoded = runCatching { ImageCodec.decodeBytes(image.preview, 64) }.getOrNull() ?: return null
        val bmp = if (Build.VERSION.SDK_INT >= 31) decoded else softened(decoded)
        return bmp.asImageBitmap().also { previews.put(image.hash, it) }
    }

    private fun softened(src: Bitmap): Bitmap {
        // Upscale a little first so the blur has room, then blur the pixels.
        val w = (src.width * 2).coerceAtMost(96)
        val h = (src.height * w / src.width.coerceAtLeast(1)).coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        StackBlur.blur(px, w, h, radius = 6)
        scaled.setPixels(px, 0, w, 0, 0, w, h)
        return scaled
    }

    fun cachedFull(hash: String): ImageBitmap? = full.get(hash)

    fun cachedChatPhoto(hash: String): ImageBitmap? = chatPhotos.get(hash)

    /** A chat photo decoded off the main thread, at most [maxEdge] px, and kept for the next time it scrolls by. */
    suspend fun chatPhoto(hash: String, bytes: ByteArray, maxEdge: Int = 1200): ImageBitmap? {
        chatPhotos.get(hash)?.let { return it }
        val bmp = withContext(Dispatchers.Default) { runCatching { ImageCodec.decodeBytes(bytes, maxEdge) }.getOrNull() } ?: return null
        return bmp.asImageBitmap().also { chatPhotos.put(hash, it) }
    }

    /** The stored bytes of a full image, if it's on this phone. */
    suspend fun bytes(hash: String): ByteArray? = runCatching { backend.image(hash) }.getOrNull()

    /** The full image if it's on this phone, decoded to at most [maxEdge] px. */
    suspend fun full(hash: String, maxEdge: Int = 1280): ImageBitmap? {
        full.get(hash)?.let { if (maxOf(it.width, it.height) >= maxEdge || maxEdge > 1280) return it }
        val bytes = runCatching { backend.image(hash) }.getOrNull() ?: return null
        social.hop.ui.common.AnimatedPictures.check(hash, bytes) // a GIF: the tile animates it over this first frame
        val bmp = withContext(Dispatchers.Default) { runCatching { ImageCodec.decodeBytes(bytes, maxEdge) }.getOrNull() } ?: return null
        return bmp.asImageBitmap().also { full.put(hash, it) }
    }

    /**
     * The full image, trying again until it can be read: right away, then after [retryDelayMs] back-off, and early
     * when the image arrives or the node starts. Gives up (null) after [MAX_ATTEMPTS] tries.
     */
    suspend fun awaitFull(hash: String, maxEdge: Int = 1280): ImageBitmap? {
        for (attempt in 0 until MAX_ATTEMPTS) {
            full(hash, maxEdge)?.let { return it }
            withTimeoutOrNull(retryDelayMs(attempt)) { nudges.first { it == null || it == hash } }
        }
        return full(hash, maxEdge)
    }

    /** Asks friends' phones for a hop-2 image. Progress shows until [HopEvent.ImageReady]. */
    fun fetch(hash: String, onError: (Throwable) -> Unit = {}) {
        if (hash in _fetching.value) return
        _fetching.update { it + hash }
        scope.launch {
            runCatching { backend.fetchImage(hash) }.onFailure { e ->
                _fetching.update { it - hash }
                onError(e)
            }
        }
    }

    companion object {
        /** A sixth of the app's heap, between 48 and 128 MB: enough that scrolling back doesn't decode again. */
        private val FULL_CACHE_BYTES: Int =
            (Runtime.getRuntime().maxMemory() / 6).coerceIn(48L * 1024 * 1024, 128L * 1024 * 1024).toInt()
        private const val CHAT_CACHE_BYTES = 32 * 1024 * 1024
        const val MAX_ATTEMPTS = 8

        /** Wait before retry [attempt]: 0.5 s doubling up to 30 s (0.5, 1, 2, 4, 8, 16, 30, 30). */
        fun retryDelayMs(attempt: Int): Long = (500L shl attempt.coerceIn(0, 10)).coerceAtMost(30_000L)
    }
}
