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

    /** Where a friend downloads the app. */
    const val RELEASES_URL = "https://github.com/nareshkarthigeyan/hop/releases/latest"

    /** The text sent through the share sheet. Pasting all of it into Hop works too. */
    fun shareMessage(code: String, name: String?): String = buildString {
        append(if (name != null) "$name invited you to Hop" else "Join me on Hop")
        append(", a social network that runs on our phones, with no servers in between.\n\n")
        append("Install Hop, then copy this whole message and open the app. It finds the invite by itself.\n\n")
        append(code)
    }
}
