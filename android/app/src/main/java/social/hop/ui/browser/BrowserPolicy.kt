package social.hop.ui.browser

import java.net.URI

/**
 * The in-app browser's rules, kept free of Android so they can be unit tested:
 * which site a host belongs to, which schemes may load, which hosts are ads
 * or trackers, and what to say when a link lands somewhere unexpected.
 */
object Sites {
    /**
     * Registrable domain (eTLD+1) by a heuristic: a host under one of
     * [MULTI_LABEL_SUFFIXES] (a hand-picked subset of the Public Suffix List:
     * common second-level country suffixes and hosting platforms that give
     * every user a subdomain) keeps one more label; anything else keeps its
     * last two labels. IP literals are their own site. It can be wrong for an
     * unusual suffix, which only costs a needless or a missing heads-up toast.
     */
    fun registrable(host: String): String {
        val h = host.lowercase().trim().trimEnd('.').removePrefix("[").removeSuffix("]")
        if (h.isEmpty() || ':' in h || h.all { it.isDigit() || it == '.' }) return h
        val labels = h.split('.')
        if (labels.size <= 2) return h
        val lastTwo = labels.takeLast(2).joinToString(".")
        val lastThree = labels.takeLast(3).joinToString(".")
        return when {
            labels.size >= 4 && labels.takeLast(3).joinToString(".") in MULTI_LABEL_SUFFIXES -> labels.takeLast(4).joinToString(".")
            lastTwo in MULTI_LABEL_SUFFIXES -> lastThree
            else -> lastTwo
        }
    }

    fun host(url: String): String? = runCatching { URI(url).host }.getOrNull()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** One site, after folding known aliases (youtu.be is youtube.com). */
    fun site(host: String): String = registrable(host).let { ALIASES[it] ?: it }

    fun sameSite(a: String, b: String): Boolean = site(a) == site(b)

    fun isShortener(host: String): Boolean {
        val h = host.lowercase().removePrefix("www.")
        return h in SHORTENERS || registrable(h) in SHORTENERS
    }

    /** Registrable domains that are one site. */
    private val ALIASES = mapOf(
        "youtu.be" to "youtube.com",
        "youtube-nocookie.com" to "youtube.com",
        "twitter.com" to "x.com",
        "fb.me" to "facebook.com",
        "fb.com" to "facebook.com",
        "instagr.am" to "instagram.com",
        "redd.it" to "reddit.com",
        "wa.me" to "whatsapp.com",
        "spoti.fi" to "spotify.com",
    )

    val SHORTENERS = setOf(
        "t.co", "bit.ly", "bitly.com", "tinyurl.com", "goo.gl", "ow.ly", "buff.ly", "is.gd", "v.gd",
        "rebrand.ly", "cutt.ly", "shorturl.at", "tiny.cc", "lnkd.in", "amzn.to", "amzn.eu", "a.co",
        "fb.me", "trib.al", "dlvr.it", "t.ly", "s.id", "rb.gy", "bl.ink", "short.io", "spoti.fi",
        "apple.co", "g.co", "aka.ms", "youtu.be", "redd.it", "wp.me", "flip.it", "ift.tt", "lnk.to",
        "x.gd", "surl.li", "qr.ae", "shorturl.com", "tinyurl.is", "go.microsoft.com", "msft.it",
        "nyti.ms", "bbc.in", "cnn.it", "wapo.st", "reut.rs", "on.ft.com", "econ.st", "trib.in",
        "mtr.cool", "chng.it", "linktr.ee", "geni.us", "smarturl.it", "pin.it", "vm.tiktok.com",
    )

    val MULTI_LABEL_SUFFIXES = setOf(
        // Country second levels.
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "ltd.uk", "plc.uk", "net.uk", "sch.uk", "nhs.uk", "police.uk",
        "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp", "ed.jp", "gr.jp", "lg.jp",
        "com.au", "net.au", "org.au", "edu.au", "gov.au", "asn.au", "id.au",
        "co.nz", "org.nz", "net.nz", "govt.nz", "ac.nz", "school.nz",
        "com.br", "net.br", "org.br", "gov.br", "edu.br",
        "co.in", "net.in", "org.in", "gov.in", "ac.in", "edu.in", "firm.in", "gen.in", "ind.in", "nic.in",
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
        "com.hk", "org.hk", "gov.hk", "edu.hk", "com.tw", "org.tw", "gov.tw", "edu.tw",
        "co.kr", "or.kr", "go.kr", "ac.kr", "ne.kr",
        "com.sg", "edu.sg", "gov.sg", "org.sg", "com.my", "gov.my", "edu.my",
        "co.id", "go.id", "ac.id", "or.id", "com.ph", "gov.ph", "edu.ph",
        "co.th", "in.th", "go.th", "ac.th", "com.vn", "gov.vn", "edu.vn",
        "com.pk", "gov.pk", "edu.pk", "com.bd", "gov.bd", "com.np", "gov.np", "com.lk", "gov.lk",
        "co.za", "org.za", "gov.za", "ac.za", "com.ng", "gov.ng", "edu.ng", "co.ke", "or.ke", "go.ke", "ac.ke",
        "com.eg", "gov.eg", "edu.eg", "com.sa", "gov.sa", "edu.sa", "co.il", "org.il", "ac.il", "gov.il",
        "com.tr", "gov.tr", "edu.tr", "org.tr", "com.ua", "gov.ua", "org.ua", "com.pl", "gov.pl", "org.pl",
        "com.mx", "gob.mx", "org.mx", "edu.mx", "com.ar", "gob.ar", "gov.ar", "org.ar", "com.co", "gov.co",
        "com.pe", "gob.pe", "com.ve", "com.uy", "com.ec", "gob.ec", "gob.cl",
        "co.at", "or.at", "gv.at", "ac.at", "com.es", "org.es", "gob.es", "com.pt", "gov.pt", "com.gr", "gov.gr",
        "com.ru", "org.ru", "net.ru", "gov.ru", "com.de", "co.it", "gov.it",
        // Hosting where every account is its own site.
        "github.io", "gitlab.io", "blogspot.com", "herokuapp.com", "appspot.com", "netlify.app", "vercel.app",
        "pages.dev", "workers.dev", "web.app", "firebaseapp.com", "azurewebsites.net", "cloudfront.net",
        "s3.amazonaws.com", "neocities.org", "glitch.me", "fly.dev", "onrender.com", "ngrok.io", "ngrok-free.app",
        "repl.co", "codeberg.page", "surge.sh", "translate.goog", "myshopify.com", "wixsite.com", "carrd.co",
    )
}

/** What a main-frame navigation to a URL may do. */
enum class SchemeVerdict { Load, Blocked }

object Schemes {
    /** Web pages load; `about:blank` is harmless. Everything else (intent:, market:, tel:, mailto:, file:, javascript:, custom schemes…) is blocked. */
    fun verdict(url: String): SchemeVerdict {
        val scheme = url.substringBefore(':', "").lowercase()
        return when {
            scheme == "http" || scheme == "https" -> SchemeVerdict.Load
            url.equals("about:blank", ignoreCase = true) -> SchemeVerdict.Load
            else -> SchemeVerdict.Blocked
        }
    }

    /** A short name for a toast: "mailto", "tel", or "app link" for custom schemes. */
    fun describe(url: String): String = when (val s = url.substringBefore(':', "").lowercase()) {
        "tel" -> "phone"
        "sms", "smsto", "mms" -> "SMS"
        "mailto" -> "email"
        "intent", "market" -> "app"
        "" -> "unknown"
        else -> s
    }
}

/** Ads and trackers by host. A host is blocked if it, or any parent domain of it, is listed. */
class Blocklist(hosts: Collection<String>) {
    private val set: Set<String> = hosts.map { it.trim().lowercase().trimEnd('.') }.filter { it.isNotEmpty() }.toHashSet()

    val size: Int get() = set.size

    fun blocks(host: String?): Boolean {
        var h = host?.lowercase()?.trimEnd('.') ?: return false
        while (true) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if ('.' !in h) return h in set // a bare TLD is never listed, but check anyway
        }
    }

    companion object {
        /** One host per line; `#` starts a comment. */
        fun parse(text: String): Blocklist = Blocklist(
            text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() && ' ' !in it }.toList(),
        )
    }
}

object RedirectNotice {
    /**
     * What to tell the reader when a navigation they didn't tap lands on [landed]
     * after they asked for [tapped]; null when it's the same site.
     */
    fun message(tapped: String, landed: String): String? {
        val from = Sites.host(tapped) ?: return null
        val to = Sites.host(landed) ?: return null
        if (Sites.sameSite(from, to)) return null
        val newSite = Sites.registrable(to)
        return if (Sites.isShortener(from)) {
            "This short link opened $newSite."
        } else {
            "Heads up: this link took you to $newSite, not ${Sites.registrable(from)}. Check the address before you sign in or share anything."
        }
    }
}

/**
 * Counts navigations nobody tapped (redirects, script navigations). A tap,
 * or a quiet spell of [quietMs], starts a new chain; more than [max] in a
 * chain is a redirect loop.
 */
class RedirectChain(private val max: Int = 5, private val quietMs: Long = 4_000) {
    private var count = 0
    private var last = Long.MIN_VALUE / 2

    /** Records a navigation; true when the chain is now too long. */
    fun record(userTapped: Boolean, now: Long): Boolean {
        if (userTapped || now - last > quietMs) count = 0
        last = now
        if (userTapped) return false
        count++
        return count > max
    }

    fun reset() {
        count = 0
    }
}
