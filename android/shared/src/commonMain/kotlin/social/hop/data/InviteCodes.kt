package social.hop.data

/**
 * Hop invite codes in the wild: pasted on their own, inside a forwarded
 * message, or as a `hop:` link. Everything that accepts an invite goes
 * through [find], so a friend can paste the whole message they received.
 */
object InviteCodes {
    /** `hop1.` + base32 (either case), as produced by hop-core. */
    private val CODE = Regex("hop1\\.[A-Za-z2-7]{16,}")

    /** The first invite code in [text], or null. */
    fun find(text: String?): String? = text?.let { CODE.find(it)?.value }

    /** [find], or the trimmed input so the core can explain what's wrong with it. */
    fun normalize(text: String): String = find(text) ?: text.trim()

    /** A link that opens Hop straight on the invite (works where apps linkify custom schemes). */
    fun link(code: String): String = "hop://invite/$code"

    /** Hop's web pages (site/ in the repo, on GitHub Pages). */
    const val WEB = "https://nareshkarthigeyan.github.io/hop"

    /** Where the latest app is. */
    const val RELEASES = "https://github.com/nareshkarthigeyan/hop/releases/latest"

    /**
     * A link that works everywhere links work: the invite page opens Hop if it's
     * installed and offers the download if not. The code rides in the fragment,
     * so it never reaches a server.
     */
    fun webLink(code: String): String = "$NEW_WEB/i#$code"

    /** profile (#105): the invite page on Hop's own domain (the old one redirects there once the site moves). */
    const val NEW_WEB = HandleLinks.SITE

    /** True for a link to the web invite page, old or new (the code itself is in the fragment). */
    fun isWebLink(url: String?): Boolean = url != null &&
        listOf(WEB, NEW_WEB).any { url.startsWith("$it/i/") || url.startsWith("$it/i#") }

    /** The text sent through the share sheet. Pasting all of it into Hop works too. */
    fun shareMessage(code: String, name: String?): String = buildString {
        append(if (name != null) "$name invited you to Hop" else "Join me on Hop")
        append(", a social network that runs on our phones, with no servers in between.\n\n")
        append("Tap to join: ${webLink(code)}\n\n")
        append("Or install Hop ($RELEASES), then copy this whole message and open the app. It finds the invite by itself.\n\n")
        append(code)
    }

    /** The line added under a post shared to other apps. */
    fun joinLine(code: String?): String =
        if (code != null) "Join me on Hop: ${webLink(code)}" else "Get Hop: $RELEASES"
}
