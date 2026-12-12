package social.hop.data

import java.net.URI
import java.net.URLDecoder

/** One link on a profile (#106). An empty [title] shows the site's own label. */
data class ProfileLink(val url: String, val title: String = "")

/** Sites Hop recognises by address, each with a bundled icon (no favicon is ever fetched). */
enum class LinkSite(val title: String, internal val hosts: List<String>) {
    GitHub("GitHub", listOf("github.com")),
    LinkedIn("LinkedIn", listOf("linkedin.com", "lnkd.in")),
    YouTube("YouTube", listOf("youtube.com", "youtu.be", "m.youtube.com")),
    Instagram("Instagram", listOf("instagram.com", "instagr.am")),
    X("X", listOf("x.com", "twitter.com")),
    Letterboxd("Letterboxd", listOf("letterboxd.com", "boxd.it")),
    Spotify("Spotify", listOf("spotify.com", "spotify.link")),
    AppleMusic("Apple Music", listOf("music.apple.com")),
    SoundCloud("SoundCloud", listOf("soundcloud.com", "on.soundcloud.com")),
    Behance("Behance", listOf("behance.net")),
    Dribbble("Dribbble", listOf("dribbble.com")),
    Medium("Medium", listOf("medium.com")),
    Substack("Substack", listOf("substack.com")),
    Twitch("Twitch", listOf("twitch.tv")),
    Discord("Discord", listOf("discord.gg", "discord.com")),
    Reddit("Reddit", listOf("reddit.com", "redd.it")),
    Steam("Steam", listOf("steamcommunity.com", "steampowered.com")),
    Strava("Strava", listOf("strava.com", "strava.app.link")),
    Goodreads("Goodreads", listOf("goodreads.com")),
    /** Any other web address: shown by its domain with a link icon. */
    Website("Website", emptyList()),
    Email("Email", emptyList()),
    Upi("UPI", emptyList()),
}

/** What a link shows: its site, a clean label ("GitHub · naresh") and where it goes ("github.com"). */
data class LinkInfo(val site: LinkSite, val label: String, val destination: String)

/** Where opening a link goes. */
sealed interface LinkTarget {
    /** Hop's in-app browser, always https. */
    data class Browser(val url: String) : LinkTarget
    data class Email(val uri: String) : LinkTarget
    data class Upi(val uri: String) : LinkTarget
    /** An unsafe or unsupported link: never opened. */
    data object Refused : LinkTarget
}

/** Why a pasted link can't be added, in words for the person adding it. */
class LinkProblem(message: String) : Exception(message)

/**
 * Profile links (#106): turning what someone pastes into a link, recognising the site, and opening links safely.
 * The rules mirror the core's (`hop_proto::profile_ext`): web, mail and UPI only, at most [MAX] links of at most
 * [URL_MAX_BYTES] bytes, titles of at most [TITLE_MAX] characters.
 */
object ProfileLinks {
    const val MAX = 10
    const val URL_MAX_BYTES = 512
    const val TITLE_MAX = 40
    private val SCHEMES = setOf("https", "http", "mailto", "upi")
    private val EMAIL = Regex("^[^@\\s/:]+@[^@\\s/:]+\\.[^@\\s/:]+$")
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")
    private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

    /**
     * What someone typed or pasted, as a link: "github.com/naresh" gets https, "maya@example.com" becomes a mailto
     * link. Throws [LinkProblem] for anything Hop won't keep (javascript:, data:, file:, apps' own schemes, …).
     */
    fun normalise(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) throw LinkProblem("Paste or type a link")
        if (s.any { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }) throw LinkProblem("A link can't contain spaces")
        val before = s.substringBefore(':', "")
        val after = s.substringAfter(':', "")
        // "example.com:8080/x" is a host and port, not a scheme.
        val hostPort = '.' in before && after.substringBefore('/').let { it.isNotEmpty() && it.all(Char::isDigit) }
        val hasScheme = before.isNotEmpty() && SCHEME.matches(before) && !hostPort
        val url = when {
            EMAIL.matches(s) -> "mailto:$s"
            hasScheme -> {
                val scheme = before.lowercase()
                if (scheme !in SCHEMES) throw LinkProblem("Hop only keeps web, email and UPI links")
                "$scheme:$after"
            }
            else -> "https://$s"
        }
        if (url.toByteArray().size > URL_MAX_BYTES) throw LinkProblem("That link is too long")
        when (url.substringBefore(':')) {
            "http", "https" -> {
                val host = webHost(url) ?: throw LinkProblem("That doesn't look like a web address")
                if (!HOST.matches(host)) throw LinkProblem("That doesn't look like a web address")
            }
            "mailto" -> if (!EMAIL.matches(url.removePrefix("mailto:").substringBefore('?'))) throw LinkProblem("That doesn't look like an email address")
            "upi" -> if (url.length <= "upi:".length) throw LinkProblem("That doesn't look like a UPI link")
        }
        return url
    }

    /** The lowercase host of a web link, or null if it has none or hides one (user info, as in "a.com@b.com"). */
    private fun webHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null) return null
        return uri.host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    }

    /** Checks a link already in a list (from a profile): the same rules as [normalise], without fixing anything. */
    fun isValid(url: String): Boolean =
        url.substringBefore(':', "").lowercase() in SCHEMES && runCatching { normalise(url).equals(url, ignoreCase = true) }.getOrDefault(false)

    /** Checks a title: at most [TITLE_MAX] characters, one line. Empty is fine. */
    fun cleanTitle(raw: String): String = raw.replace('\n', ' ').trim().take(TITLE_MAX)

    /** Checks a whole list the way the core does; null if fine, else what's wrong. */
    fun problem(links: List<ProfileLink>): String? = when {
        links.size > MAX -> "Up to $MAX links"
        links.any { !isValid(it.url) } -> "One of the links isn't a web, email or UPI link"
        links.any { it.title.length > TITLE_MAX || '\n' in it.title || it.title.trim() != it.title } -> "A title is too long"
        links.map { it.url }.toSet().size != links.size -> "The same link is there twice"
        else -> null
    }

    /** The site and label a link shows. */
    fun recognise(url: String): LinkInfo {
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme == "mailto") {
            val address = url.substringAfter(':').substringBefore('?')
            return LinkInfo(LinkSite.Email, address, address)
        }
        if (scheme == "upi") {
            val pa = query(url, "pa")
            return LinkInfo(LinkSite.Upi, if (pa != null) "UPI · $pa" else "UPI", "UPI")
        }
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase()?.removePrefix("www.")?.trimEnd('.') ?: return LinkInfo(LinkSite.Website, url, url)
        val site = siteOf(host)
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }.map { decode(it) }
        if (site == LinkSite.Website) {
            val path = segments.joinToString("/")
            return LinkInfo(LinkSite.Website, if (path.isEmpty()) host else "$host/$path".take(48), host)
        }
        val handle = handleOf(site, host, segments)
        return LinkInfo(site, if (handle != null) "${site.title} · $handle" else site.title, host)
    }

    /** What a profile shows for [link]: its own title, or the site's label. */
    fun label(link: ProfileLink): String = link.title.ifBlank { recognise(link.url).label }

    /** Where tapping [url] goes. http becomes https; anything not web, mail or UPI is refused. */
    fun target(url: String): LinkTarget {
        if (!isValid(url)) return LinkTarget.Refused
        return when (url.substringBefore(':').lowercase()) {
            "https" -> LinkTarget.Browser(url)
            "http" -> LinkTarget.Browser("https:" + url.substringAfter(':'))
            "mailto" -> LinkTarget.Email(url)
            "upi" -> LinkTarget.Upi(url)
            else -> LinkTarget.Refused
        }
    }

    private fun siteOf(host: String): LinkSite =
        LinkSite.entries.firstOrNull { s -> s.hosts.any { h -> host == h || host.endsWith(".$h") } } ?: LinkSite.Website

    private fun handleOf(site: LinkSite, host: String, path: List<String>): String? {
        fun clean(s: String?): String? = s?.removePrefix("@")?.takeIf { it.isNotEmpty() && it.length <= 30 }
        val first = path.firstOrNull()
        return when (site) {
            LinkSite.Substack -> host.removeSuffix(".substack.com").takeIf { it != host && it != "substack.com" && it != "www" }
                ?: clean(first)
            LinkSite.Medium -> if (host != "medium.com" && host.endsWith(".medium.com")) host.removeSuffix(".medium.com") else clean(first)
            LinkSite.LinkedIn -> if (first == "in" || first == "company") clean(path.getOrNull(1)) else null
            LinkSite.YouTube -> when {
                first?.startsWith("@") == true -> clean(first)
                first == "c" || first == "user" -> clean(path.getOrNull(1))
                else -> null
            }
            LinkSite.Reddit -> if (first == "u" || first == "user" || first == "r") path.getOrNull(1)?.let { (if (first == "r") "r/" else "u/") + it } else null
            LinkSite.Steam -> if (first == "id") clean(path.getOrNull(1)) else null
            LinkSite.Goodreads -> null
            LinkSite.Spotify, LinkSite.AppleMusic, LinkSite.Strava, LinkSite.Discord -> null
            else -> clean(first)?.takeUnless { it in GENERIC_PATHS }
        }
    }

    private val GENERIC_PATHS = setOf("home", "watch", "explore", "p", "status", "share", "i", "intent", "film", "films", "list", "sets", "tracks")

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun query(url: String, key: String): String? =
        url.substringAfter('?', "").split('&').firstNotNullOfOrNull { kv ->
            val (k, v) = kv.split('=', limit = 2).let { it[0] to it.getOrNull(1) }
            if (k == key) v?.let(::decode) else null
        }
}
