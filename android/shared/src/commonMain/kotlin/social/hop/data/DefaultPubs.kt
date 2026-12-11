package social.hop.data

import social.hop.platform.PlatformContext
import social.hop.platform.keyValues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import social.hop.data.model.DefaultPub
import social.hop.data.model.FeedId
import java.net.HttpURLConnection
import java.net.URL

/**
 * The default pubs: the list baked into the core (the repository's `pubs.json`
 * at build time), refreshed from GitHub at most once a day.
 *
 * - New users join every default pub as soon as their identity exists (onboarding).
 * - Existing users get newly listed default pubs added.
 * - A default pub the user removed stays removed.
 * Anything wrong with the download (network, HTTP status, size, JSON, an invite
 * the core rejects) is ignored and the last good list is kept.
 */
class DefaultPubs(
    private val backend: HopBackend,
    private val prefs: Prefs,
    private val store: DefaultPubsStore,
    private val fetcher: PubsFetcher?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** The current default list: the last good download, else the baked one. */
    suspend fun list(): List<DefaultPub> {
        store.json?.let { json ->
            runCatching { backend.parsePubsJson(json) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return runCatching { backend.bakedDefaultPubs() }.getOrDefault(emptyList())
    }

    /** Downloads the list if the last check is a day old (or [force]). True if it changed. */
    suspend fun refreshIfDue(force: Boolean = false): Boolean {
        val f = fetcher ?: return false
        if (!force && clock() - store.lastCheck < DAY_MS) return false
        store.lastCheck = clock()
        val result = runCatching { f.fetch(URL_PUBS_JSON, store.etag) }.getOrNull() ?: return false
        if (result !is PubsFetcher.Result.Fresh) return false
        // Strict validation by the core: any bad invite rejects the whole document.
        val parsed = runCatching { backend.parsePubsJson(result.body) }.getOrNull() ?: return false
        if (parsed.isEmpty()) return false
        val changed = result.body != store.json
        store.json = result.body
        store.etag = result.etag
        return changed
    }

    /**
     * Adds default pubs the user doesn't have yet (and hasn't removed): they go
     * into the configured pubs (used on every start) and are joined now.
     * Returns the pubs added.
     */
    suspend fun apply(): List<DefaultPub> = mutex.withLock {
        val defaults = list()
        val removed = store.removed
        val current = prefs.current().pubs
        val have = current.mapNotNull { backend.inviteFeed(it) }.toSet()
        val add = defaults.filter { it.feed !in removed && it.feed !in have }
        if (add.isEmpty()) return@withLock emptyList()
        prefs.setPubs((current + add.map { it.invite }).distinct())
        for (p in add) runCatching { backend.acceptInvite(p.invite) }
        add
    }

    /** The user removes a pub (default, automatic or their own). */
    suspend fun remove(feed: FeedId) = mutex.withLock {
        if (list().any { it.feed == feed }) store.removed = store.removed + feed
        val current = prefs.current().pubs
        prefs.setPubs(current.filter { backend.inviteFeed(it) != feed })
        runCatching { backend.removePub(feed) }
    }

    /**
     * The user adds a pub: an invite code (`hop1.…`) or a node id (`@…`) of an
     * open pub. Returns a short confirmation, or throws with a readable message.
     */
    suspend fun add(text: String): String = mutex.withLock {
        val code = InviteCodes.find(text)
        if (code != null) {
            val feed = backend.inviteFeed(code) ?: throw IllegalArgumentException("That invite code isn't valid.")
            store.removed = store.removed - feed
            prefs.setPubs((prefs.current().pubs + code).distinct())
            val p = backend.acceptInvite(code)
            return@withLock "Added ${p.name}"
        }
        val id = text.trim()
        if (id.startsWith("@") && id.length > 10) {
            store.removed = store.removed - id
            backend.joinPub(id)
            return@withLock "Pub added"
        }
        throw IllegalArgumentException("Paste a pub's invite (hop1.…) or its node id (@…).")
    }

    companion object {
        const val URL_PUBS_JSON = "https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/pubs.json"
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val MAX_BYTES = 64 * 1024
    }
}

/** Where the downloaded list, its ETag, the last check and removed defaults are kept. */
interface DefaultPubsStore {
    var json: String?
    var etag: String?
    var lastCheck: Long
    var removed: Set<FeedId>
}

class MemoryDefaultPubsStore : DefaultPubsStore {
    override var json: String? = null
    override var etag: String? = null
    override var lastCheck: Long = 0
    override var removed: Set<FeedId> = emptySet()
}

class PrefsDefaultPubsStore(context: PlatformContext) : DefaultPubsStore {
    private val sp = context.keyValues("hop_default_pubs")
    override var json: String?
        get() = sp.getString("json", null)
        set(v) = sp.edit().putString("json", v).apply()
    override var etag: String?
        get() = sp.getString("etag", null)
        set(v) = sp.edit().putString("etag", v).apply()
    override var lastCheck: Long
        get() = sp.getLong("last_check", 0)
        set(v) = sp.edit().putLong("last_check", v).apply()
    override var removed: Set<FeedId>
        get() = sp.getStringSet("removed", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("removed", v).apply()
}

/** Fetches the list over HTTPS. */
fun interface PubsFetcher {
    sealed class Result {
        data class Fresh(val body: String, val etag: String?) : Result()
        data object NotModified : Result()
    }

    suspend fun fetch(url: String, etag: String?): Result?
}

/** HttpURLConnection with timeouts, ETag and a size cap; null on any error. */
class HttpPubsFetcher : PubsFetcher {
    override suspend fun fetch(url: String, etag: String?): PubsFetcher.Result? = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "application/json")
            etag?.let { conn.setRequestProperty("If-None-Match", it) }
            when (conn.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> PubsFetcher.Result.NotModified
                HttpURLConnection.HTTP_OK -> {
                    val bytes = conn.inputStream.use { input ->
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            buf.write(chunk, 0, n)
                            if (buf.size() > DefaultPubs.MAX_BYTES) return@use null
                        }
                        buf.toByteArray()
                    } ?: return@withContext null
                    PubsFetcher.Result.Fresh(String(bytes, Charsets.UTF_8), conn.getHeaderField("ETag"))
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
