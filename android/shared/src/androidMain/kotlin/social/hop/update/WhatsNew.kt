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
        "0.6" to """
            ## Jam
            - Listen and watch together. Start a Jam from any chat or group and everyone gets an invite.
            - Paste YouTube, YouTube Music, Spotify or Apple Music links. Hop finds every song on YouTube.
            - Play, pause, skip, reorder and remove together, with a live chat beside the player.
            - Nothing is saved unless you choose to keep the chat when you leave.
            ## Friends
            - Follows are now friends: send a request, and once they accept you're friends.
            - Nudge a friend from their profile. They can nudge you back from the notification.
            - Home shows posts from your friends.
            ## Karma
            - Posting, liking, replying and making friends earns karma, shown as a pill next to your name.
            - Tap any pill to see how it adds up. It counts your activity from before this update too.
            ## Media
            - Photos is now Media, with one composer: switch between Post and Media.
            - Crop, zoom and reorder your pictures before you share. The camera takes full-size photos.
            - Double-tap any post to like it.
            ## Messages
            - Links open with a tap and show a preview.
            - Unread counts on the Messages tab, each chat and each tab.
            - Long-press a message for reactions, or double-tap for a heart. See who read it in groups.
            ## Groups
            - People added to a group now always see it.
            - Several admins, a group photo and description, and settings for who can add people, edit or send.
            ## Sharing and getting started
            - One share sheet: send a post to a chat, or share it with its pictures and an invite to other apps.
            - Invite links open Hop, or show the download if your friend doesn't have it yet.
            - A quicker start: name and photo, your first friend, then a short checklist on Home.
            - The app is about half the size.
        """.trimIndent(),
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
