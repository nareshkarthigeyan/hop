package social.hop.links

import social.hop.media.asImageBitmap
import social.hop.platform.PlatformContext
import social.hop.platform.cacheDir
import social.hop.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import social.hop.data.Prefs
import social.hop.media.ImageCodec
import java.io.File
import java.security.MessageDigest

/**
 * Link cards' data: page metadata and thumbnails, fetched by this phone through
 * [SafeFetcher] and cached in memory and on disk. Nothing is fetched unless
 * Settings → Privacy → Link previews is on (and known to be on: until the
 * setting loads, nothing is fetched either).
 */
class LinkPreviews(
    context: PlatformContext?,
    prefs: Prefs,
    private val scope: CoroutineScope,
    private val fetcher: SafeFetcher = SafeFetcher(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Null until the setting has loaded. */
    val enabled: StateFlow<Boolean?> = prefs.settings.map { it.linkPreviews }.stateIn(scope, SharingStarted.Eagerly, null)

    private val dir: File? = context?.cacheDir?.resolve("link-previews")
    private val metaCache = MetaCache(dir, clock)
    private val images = object : LruCache<String, ImageBitmap>(IMAGE_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val gate = Semaphore(4)
    private val inflight = HashMap<String, Deferred<Any?>>()

    init {
        if (dir != null) scope.launch(Dispatchers.IO) { prune(dir) }
    }

    private val on: Boolean get() = enabled.value == true

    /** Metadata already in memory, for the first frame. */
    fun cachedMeta(url: String): PageMeta? = metaCache.memory(url)

    /** Metadata for [kind], or null if previews are off or the page gave nothing. */
    suspend fun meta(kind: LinkKind): PageMeta? {
        if (!on) return null
        if (kind is LinkKind.Image) return PageMeta(image = kind.url)
        metaCache.get(kind.url)?.let { return it.meta }
        val meta = once("meta:" + kind.url) {
            val m = withContext(Dispatchers.IO) { gate.withPermit { fetchMeta(kind) } }
            metaCache.put(kind.url, m)
            m
        } as PageMeta?
        return meta
    }

    fun cachedImage(url: String): ImageBitmap? = images.get(url)

    /** The picture at [url], decoded no larger than [maxEdge], or null. */
    suspend fun image(url: String, maxEdge: Int = 720): ImageBitmap? {
        if (!on) return null
        images.get(url)?.let { return it }
        return once("img:" + url) {
            val bmp = withContext(Dispatchers.IO) {
                val bytes = readDisk(url) ?: gate.withPermit {
                    fetcher.get(url, IMAGE_MAX_BYTES, "image/webp,image/png,image/jpeg,image/gif;q=0.8", truncate = false)
                        ?.takeIf { it.contentType?.startsWith("image/", ignoreCase = true) == true }
                        ?.bytes
                        ?.also { writeDisk(url, it) }
                } ?: return@withContext null
                runCatching { ImageCodec.decodeBytes(bytes, maxEdge)?.asImageBitmap() }.getOrNull()
            }
            bmp?.also { images.put(url, it) }
        } as ImageBitmap?
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun once(key: String, block: suspend () -> Any?): Any? {
        val job = synchronized(inflight) {
            inflight[key] ?: scope.async { try { block() } finally { synchronized(inflight) { inflight.remove(key) } } }.also { inflight[key] = it }
        }
        return job.await()
    }

    private fun fetchMeta(kind: LinkKind): PageMeta? = when (kind) {
        is LinkKind.YouTubeVideo -> {
            val title = fetcher.get(kind.id.let(YouTube::oembed), 64 * 1024, "application/json", truncate = false)
                ?.let { r -> runCatching { JSONObject(String(r.bytes, Charsets.UTF_8)) }.getOrNull() }
                ?.let { PageMetaParser.text(it.optString("title"), PageMetaParser.TITLE_MAX) to PageMetaParser.text(it.optString("author_name"), 80) }
            PageMeta(title = title?.first, description = title?.second, image = kind.thumbnail, siteName = "YouTube")
        }
        is LinkKind.Page -> fetcher.get(kind.url, HTML_MAX_BYTES, "text/html,application/xhtml+xml;q=0.9,*/*;q=0.1", truncate = true)
            ?.takeIf { r -> r.contentType == null || r.contentType.contains("html", ignoreCase = true) }
            ?.let { r -> PageMetaParser.parse(String(r.bytes, PageMetaParser.charset(r.contentType, r.bytes)), r.url) }
            ?.takeUnless { it.isEmpty }
        is LinkKind.Image -> PageMeta(image = kind.url)
    }

    // ---- disk -------------------------------------------------------------------

    private fun imageFile(url: String) = dir?.resolve(key(url) + ".img")

    private fun readDisk(url: String): ByteArray? {
        val f = imageFile(url) ?: return null
        if (!f.exists() || clock() - f.lastModified() > IMAGE_TTL_MS) return null
        return runCatching { f.readBytes() }.getOrNull()
    }

    private fun writeDisk(url: String, bytes: ByteArray) {
        val f = imageFile(url) ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
        }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles()?.toList() ?: return
        val now = clock()
        val keep = files.filter { f -> (now - f.lastModified() <= IMAGE_TTL_MS).also { fresh -> if (!fresh) f.delete() } }
        var total = keep.sumOf { it.length() }
        for (f in keep.sortedBy { it.lastModified() }) {
            if (total <= DISK_MAX_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    companion object {
        const val HTML_MAX_BYTES = 512 * 1024
        const val IMAGE_MAX_BYTES = 3 * 1024 * 1024
        const val IMAGE_MEMORY_BYTES = 16 * 1024 * 1024
        const val DISK_MAX_BYTES = 32L * 1024 * 1024
        const val META_TTL_MS = 24L * 3600 * 1000
        const val FAILED_TTL_MS = 3600L * 1000
        const val IMAGE_TTL_MS = 7L * 24 * 3600 * 1000

        fun key(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
    }
}

/** Page metadata by URL, in memory and as small JSON files, with a TTL. A failure is cached too, for less time. */
internal class MetaCache(private val dir: File?, private val clock: () -> Long, private val maxEntries: Int = 300) {
    class Entry(val meta: PageMeta?, val at: Long)

    private val mem = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }

    private fun fresh(e: Entry) = clock() - e.at <= if (e.meta == null) LinkPreviews.FAILED_TTL_MS else LinkPreviews.META_TTL_MS

    fun memory(url: String): PageMeta? = synchronized(mem) { mem[url]?.takeIf(::fresh)?.meta }

    fun get(url: String): Entry? {
        synchronized(mem) { mem[url] }?.let { return it.takeIf(::fresh) }
        val f = dir?.resolve(LinkPreviews.key(url) + ".json") ?: return null
        if (!f.exists()) return null
        val e = runCatching { decode(f.readText()) }.getOrNull() ?: return null
        if (!fresh(e)) return null
        synchronized(mem) { mem[url] = e }
        return e
    }

    fun put(url: String, meta: PageMeta?) {
        val e = Entry(meta, clock())
        synchronized(mem) { mem[url] = e }
        val f = dir?.resolve(LinkPreviews.key(url) + ".json") ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(encode(e))
        }
    }

    companion object {
        fun encode(e: Entry): String = JSONObject().apply {
            put("at", e.at)
            e.meta?.let { m ->
                put("ok", true)
                m.title?.let { put("title", it) }
                m.description?.let { put("description", it) }
                m.image?.let { put("image", it) }
                m.siteName?.let { put("site", it) }
            }
        }.toString()

        fun decode(s: String): Entry {
            val o = JSONObject(s)
            val meta = if (o.optBoolean("ok")) {
                PageMeta(
                    o.optString("title").ifEmpty { null },
                    o.optString("description").ifEmpty { null },
                    o.optString("image").ifEmpty { null }?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                    o.optString("site").ifEmpty { null },
                )
            } else null
            return Entry(meta, o.getLong("at"))
        }
    }
}
