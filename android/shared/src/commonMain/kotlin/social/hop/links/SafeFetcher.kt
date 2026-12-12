package social.hop.links

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * A deliberately small HTTP GET for link previews, run on the reader's phone:
 *
 * - https only. A plain `http://` link is fetched over https (Android blocks
 *   cleartext anyway); TLS also defeats DNS rebinding to a LAN device, which
 *   can't present a certificate for the linked name.
 * - every host, including each redirect target, must resolve only to public
 *   addresses ([AddressGuard]);
 * - at most [MAX_REDIRECTS] redirects, followed by hand;
 * - connect and read timeouts plus an overall deadline;
 * - a byte cap on the body;
 * - no cookies (the app installs no CookieHandler), no HTTP cache, no referrer,
 *   and a generic User-Agent.
 *
 * Blocking: call it on Dispatchers.IO.
 */
class SafeFetcher(
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class Response(val url: String, val contentType: String?, val bytes: ByteArray, val truncated: Boolean)

    /**
     * GETs [url]. With [truncate] the body is cut at [maxBytes] (fine for HTML,
     * whose head comes first); without it a larger body fails. Null on any
     * failure or refusal.
     */
    fun get(url: String, maxBytes: Int, accept: String, truncate: Boolean): Response? =
        request(url, maxBytes, accept, truncate, null)

    /**
     * POSTs [body] ([contentType]) to [url], under the same rules; a redirect is a failure.
     * For APIs a page itself calls (Jam reads long YouTube playlists this way).
     */
    fun post(url: String, body: ByteArray, contentType: String, maxBytes: Int, accept: String, deadlineMs: Long = DEADLINE_MS): Response? =
        request(url, maxBytes, accept, truncate = false, body = body to contentType, deadlineMs = deadlineMs)

    private fun request(url: String, maxBytes: Int, accept: String, truncate: Boolean, body: Pair<ByteArray, String>?, deadlineMs: Long = DEADLINE_MS): Response? {
        val deadline = clock() + deadlineMs.coerceIn(1_000L, MAX_DEADLINE_MS)
        var current = upgrade(url) ?: return null
        repeat(MAX_REDIRECTS + 1) {
            if (clock() > deadline) return null
            val target = runCatching { URL(current) }.getOrNull() ?: return null
            if (!allowed(target)) return null
            val conn = runCatching { target.openConnection() as HttpURLConnection }.getOrNull() ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", accept)
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", body.second)
                    conn.setFixedLengthStreamingMode(body.first.size)
                    conn.outputStream.use { it.write(body.first) }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    if (body != null) return null
                    val location = conn.getHeaderField("Location") ?: return null
                    val next = runCatching { URI(current).resolve(location.trim().replace(" ", "%20")).toString() }.getOrNull() ?: return null
                    current = upgrade(next) ?: return null
                    return@repeat
                }
                if (code != HttpURLConnection.HTTP_OK) return null
                val length = conn.contentLengthLong
                if (!truncate && length > maxBytes) return null
                val (bytes, cut) = conn.inputStream.use { read(it, maxBytes, deadline) } ?: return null
                if (cut && !truncate) return null
                return Response(current, conn.contentType, bytes, cut)
            } catch (e: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null // too many redirects
    }

    private fun read(input: java.io.InputStream, max: Int, deadline: Long): Pair<ByteArray, Boolean>? {
        val buf = ByteArrayOutputStream(minOf(max, 64 * 1024))
        val chunk = ByteArray(16 * 1024)
        while (true) {
            if (clock() > deadline) return null
            val room = max - buf.size()
            if (room <= 0) return buf.toByteArray() to true
            val n = input.read(chunk, 0, minOf(chunk.size, room))
            if (n < 0) return buf.toByteArray() to false
            buf.write(chunk, 0, n)
        }
    }

    /** Scheme, port and every resolved address checked. */
    internal fun allowed(url: URL): Boolean {
        if (url.protocol != "https") return false
        if (url.userInfo != null) return false
        if (url.port != -1 && url.port !in ALLOWED_PORTS) return false
        val host = url.host ?: return false
        if (!AddressGuard.isAllowedHost(host)) return false
        val addresses = runCatching { resolve(host.removePrefix("[").removeSuffix("]")) }.getOrNull() ?: return false
        return addresses.isNotEmpty() && addresses.all(AddressGuard::isPublic)
    }

    companion object {
        const val MAX_REDIRECTS = 3
        const val TIMEOUT_MS = 6_000
        const val DEADLINE_MS = 12_000L

        /** Longest any caller may wait (long YouTube playlists on a slow phone). */
        const val MAX_DEADLINE_MS = 30_000L
        val ALLOWED_PORTS = setOf(443, 8443)

        /** Generic, so the linked site learns nothing about the app or phone beyond the IP. */
        const val USER_AGENT = "Mozilla/5.0 (compatible; LinkPreview/1.0)"

        /** https for http(s) URLs; null for anything else. */
        fun upgrade(url: String): String? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            return when (uri.scheme?.lowercase()) {
                "https" -> url
                "http" -> "https" + url.substring(url.indexOf(':'))
                else -> null
            }
        }
    }
}
