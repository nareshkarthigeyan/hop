package social.hop.update

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** A published release with its APK and checksum file. */
data class Release(
    val tag: String,
    val name: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    val sumsUrl: String?,
    val pageUrl: String,
) {
    val version: String get() = tag.removePrefix("v").removePrefix("V")
}

/** Where releases come from: GitHub in the app, a fixed answer in tests. */
interface ReleaseSource {
    /** The latest release, or null when there is none or it can't be reached right now. */
    suspend fun latest(): Release?

    /** Opens a download stream (GitHub asset URLs redirect to a CDN). */
    fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = true
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", USER_AGENT)
    }

    companion object {
        const val USER_AGENT = "Hop-Android-Updater"
    }
}

/** Remembers the last answer so conditional requests can be answered with 304. */
interface ReleaseCache {
    var etag: String?
    var body: String?
    /** Don't ask again before this time (rate limited). */
    var retryAfter: Long
}

class MemoryReleaseCache : ReleaseCache {
    override var etag: String? = null
    override var body: String? = null
    override var retryAfter: Long = 0
}

/**
 * `GET /repos/{repo}/releases/latest`, unauthenticated: sends If-None-Match, treats
 * 304 as "same as last time", and backs off when the rate limit is used up.
 */
class GitHubReleaseSource(
    private val repo: String,
    private val cache: ReleaseCache,
    private val clock: () -> Long = System::currentTimeMillis,
) : ReleaseSource {

    override suspend fun latest(): Release? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (clock() < cache.retryAfter) return@withContext cache.body?.let(::parse)
        val conn = open("https://api.github.com/repos/$repo/releases/latest").apply {
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            cache.etag?.let { setRequestProperty("If-None-Match", it) }
        }
        try {
            when (conn.responseCode) {
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    cache.etag = conn.getHeaderField("ETag")
                    cache.body = body
                    parse(body)
                }
                304 -> cache.body?.let(::parse)
                403, 429 -> {
                    val reset = conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
                    val after = conn.getHeaderField("Retry-After")?.toLongOrNull()?.times(1000)?.plus(clock())
                    cache.retryAfter = after ?: reset ?: (clock() + 60 * 60_000L)
                    cache.body?.let(::parse)
                }
                else -> null
            }
        } catch (e: java.io.IOException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private fun primaryAbi(): String = runCatching { android.os.Build.SUPPORTED_ABIS?.firstOrNull() }.getOrNull().orEmpty()

        /**
         * Picks the APK for this device and `SHA256SUMS` from the release's assets.
         * Since 0.5.1 a release has one APK per ABI: `hop-X.apk` (arm64, the name
         * older updaters look for) and `x86_64-hop-X.apk`. An x86_64 device takes
         * the latter when it is there; anything else takes `hop-*.apk`.
         */
        fun parse(json: String, abi: String = primaryAbi()): Release? = runCatching {
            val o = JSONObject(json)
            if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
            val assets = o.optJSONArray("assets") ?: return null
            var apk: JSONObject? = null
            var x86: JSONObject? = null
            var sums: JSONObject? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name")
                if (name.startsWith("hop-") && name.endsWith(".apk") && apk == null) apk = a
                if (name.startsWith("x86_64-hop-") && name.endsWith(".apk") && x86 == null) x86 = a
                if (name == "SHA256SUMS") sums = a
            }
            val a = (if (abi == "x86_64") x86 ?: apk else apk) ?: return null
            Release(
                tag = o.getString("tag_name"),
                name = o.optString("name").ifEmpty { o.getString("tag_name") },
                notes = o.optString("body"),
                apkName = a.getString("name"),
                apkUrl = a.getString("browser_download_url"),
                apkSize = a.optLong("size"),
                sumsUrl = sums?.getString("browser_download_url"),
                pageUrl = o.optString("html_url"),
            )
        }.getOrNull()
    }
}

/**
 * Reads a GitHub-format "latest release" JSON from a fixed URL. Only the
 * `updateTest` build type uses it (BuildConfig.UPDATE_FEED_URL), to test the
 * updater end to end against a local server; release builds use GitHub.
 */
class UrlReleaseSource(private val url: String) : ReleaseSource {
    override suspend fun latest(): Release? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val conn = open(url)
        try {
            if (conn.responseCode != 200) return@withContext null
            GitHubReleaseSource.parse(conn.inputStream.bufferedReader().use { it.readText() })
        } catch (e: java.io.IOException) {
            null
        } finally {
            conn.disconnect()
        }
    }
}

/** Tests and previews: always answers with [release]. */
class FakeReleaseSource(var release: Release?) : ReleaseSource {
    var calls = 0
        private set

    override suspend fun latest(): Release? {
        calls++
        return release
    }
}
