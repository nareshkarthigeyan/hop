package social.hop.update

/**
 * The "What's new" shown once after an update. Notes ship inside the app (keyed by
 * major.minor), so they show offline; a release without bundled notes falls back to
 * the release notes Hop last downloaded, if they are for this version.
 */
object WhatsNew {
    data class Notes(val version: String, val markdown: String)

    /** True when [current] is a newer feature release (major.minor) than [seen]; null [seen] = before this existed. */
    fun isNewerRelease(current: String, seen: String?): Boolean {
        val c = Version.parse(current) ?: return false
        val s = seen?.let(Version::parse) ?: return true
        return c.major > s.major || (c.major == s.major && c.minor > s.minor)
    }

    fun notesFor(version: String): Notes? {
        val v = Version.parse(version) ?: return null
        return BUNDLED["${v.major}.${v.minor}"]?.let { Notes(version, it) }
    }

    private val BUNDLED = mapOf(
        "0.5" to """
            ## Photos on your profile
            - A Photos tab next to your posts, with albums you can swipe through and four grid styles.
            - Pick the album people see first when they visit you.
            - Share a photo quietly: it goes on your profile, not into your followers' Home.
            ## Home
            - Filter Home to Everything, Posts or Photos from the top bar.
            - Double-tap a photo to like it.
            - YouTube links play right in the feed. Go fullscreen whenever you like.
            - Deleted posts stay out of the way. Turn them back on in Settings > Privacy.
            ## Writing
            - Keep typing past the limit and Hop starts the next post of a thread for you.
            ## Getting started
            - New accounts can pick a photo and a name right away.
        """.trimIndent(),
    )
}
