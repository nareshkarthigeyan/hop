package social.hop.ui.messages

import social.hop.call.CallLogEntry
import social.hop.call.CallOutcome
import social.hop.data.model.ChatPreview
import social.hop.data.model.ChatPreviewKind
import social.hop.data.model.Group
import social.hop.data.model.GroupExit
import social.hop.links.LinkKind
import social.hop.links.LinkText
import social.hop.ui.call.callLogLabel

/** The glyph in front of an inbox line that isn't plain text. */
enum class PreviewIcon { Photo, Voice, Post, Link, Video, Call, VideoCall, MissedCall, Attachment, Removed }

/**
 * One inbox line: "[prefix: ][icon ]text". [label] marks text Hop wrote ("Photo",
 * "Voice message 0:12", "Missed call") rather than words someone typed, so it is drawn
 * differently.
 */
data class PreviewLine(val prefix: String?, val icon: PreviewIcon?, val text: String, val label: Boolean)

/** chat: how a chat's last message reads in the Messages list. Pure, so it is unit tested. */
object InboxPreview {
    /** "Aria" from "Aria Lee"; "You" stays "You". */
    /** "Post by Kenji"; the core names my own posts "You", which reads better as "Your post". */
    fun postBy(author: String): String = if (author == "You") "Your post" else "Post by ${shortName(author)}"

    fun shortName(name: String): String = name.trim().substringBefore(' ').ifEmpty { name.trim() }

    /** "0:12", "1:05". */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    /**
     * The line for a chat whose newest message is described by [p] (null on cores
     * before 0.4: [fallback] is shown as it is). A [call] newer than the last message
     * takes its place.
     */
    fun line(p: ChatPreview?, fallback: String?, group: Boolean, call: CallLogEntry? = null): PreviewLine {
        val lastTs = p?.lastTs
        if (call != null && (lastTs == null || call.startedAt >= lastTs)) {
            val icon = when {
                call.outcome == CallOutcome.Missed -> PreviewIcon.MissedCall
                call.video -> PreviewIcon.VideoCall
                else -> PreviewIcon.Call
            }
            return PreviewLine(null, icon, callLogLabel(call), label = true)
        }
        if (p == null || p.lastTs == null) return PreviewLine(null, null, fallback.orEmpty(), label = false)
        val text = p.lastText.orEmpty()
        val prefix = when {
            p.lastKind == ChatPreviewKind.EVENT -> null
            p.lastFromMe -> "You"
            group -> p.lastAuthor?.let(::shortName)
            else -> null
        }
        return when (p.lastKind) {
            ChatPreviewKind.PHOTO -> PreviewLine(prefix, PreviewIcon.Photo, if (p.lastMediaCount > 1) "${p.lastMediaCount} photos" else "Photo", true)
            ChatPreviewKind.VOICE -> PreviewLine(
                prefix,
                PreviewIcon.Voice,
                if (p.lastDurationMs > 0) "Voice message ${clock(p.lastDurationMs)}" else "Voice message",
                true,
            )
            ChatPreviewKind.POST -> PreviewLine(prefix, PreviewIcon.Post, p.lastPostAuthor?.let { postBy(it) } ?: "Shared a post", true)
            ChatPreviewKind.REMOVED -> PreviewLine(prefix, PreviewIcon.Removed, "Message removed", true)
            ChatPreviewKind.ATTACHMENT -> PreviewLine(prefix, PreviewIcon.Attachment, "Attachment", true)
            ChatPreviewKind.EVENT -> PreviewLine(null, null, text, true)
            else -> linkOnly(text)?.let { (icon, shown) -> PreviewLine(prefix, icon, shown, true) }
                ?: PreviewLine(prefix, null, text, false)
        }
    }

    /** chat: whether a group is in the Messages list: groups I'm in, and ones I left or was removed from. */
    fun listed(g: Group): Boolean = g.iAmMember || g.exit == GroupExit.Left || g.exit == GroupExit.Removed

    /** chat: the line of a group I'm out of ("You left", "You were removed"); null while I'm in it. */
    fun exitLine(exit: GroupExit?): PreviewLine? = when (exit) {
        GroupExit.Left -> PreviewLine(null, null, "You left", label = true)
        GroupExit.Removed -> PreviewLine(null, null, "You were removed", label = true)
        GroupExit.Out -> PreviewLine(null, null, "You're not in this group", label = true)
        null -> null
    }

    /** A message that is nothing but a link reads as the link: "▶ YouTube video", "🔗 example.com". */
    private fun linkOnly(text: String): Pair<PreviewIcon, String>? {
        val url = LinkText.firstUrl(text) ?: return null
        if (LinkText.withoutTrailingUrl(text.trim(), url).isNotBlank()) return null
        return when (LinkKind.of(url)) {
            is LinkKind.YouTubeVideo -> PreviewIcon.Video to "YouTube video"
            is LinkKind.Image -> PreviewIcon.Photo to "Picture · ${LinkText.domain(url)}"
            else -> PreviewIcon.Link to LinkText.domain(url)
        }
    }
}
