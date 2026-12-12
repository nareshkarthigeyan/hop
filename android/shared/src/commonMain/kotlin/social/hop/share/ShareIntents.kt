package social.hop.share

import social.hop.data.InviteCodes
import social.hop.data.model.Limits

/** Text and pictures another app shared into Hop. [images] are URI strings (staged copies once accepted). */
data class SharePayload(
    val text: String,
    val images: List<String> = emptyList(),
    /** Pictures beyond what one post can carry, left out. */
    val droppedImages: Int = 0,
) {
    val hasImages: Boolean get() = images.isNotEmpty()
}

/** What a share intent asks Hop to do. */
sealed interface ShareInbound {
    /** The shared text carries a Hop invite: accept it rather than post it. */
    data class Invite(val code: String) : ShareInbound

    /** Something to post or send in a chat. */
    data class Content(val payload: SharePayload) : ShareInbound

    /** A share Hop can't use (no text, no pictures), with a message for the person. */
    data class Unsupported(val message: String) : ShareInbound
}

/**
 * Reads ACTION_SEND / ACTION_SEND_MULTIPLE. Pure: MainActivity pulls the extras
 * out of the Intent and passes them in, so this is unit-tested on the JVM.
 */
object ShareIntents {
    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"

    /** Null when [action] is not a share. */
    fun parse(
        action: String?,
        type: String?,
        text: CharSequence?,
        subject: CharSequence?,
        streams: List<String>,
    ): ShareInbound? {
        if (action != ACTION_SEND && action != ACTION_SEND_MULTIPLE) return null
        val body = combine(text?.toString(), subject?.toString())
        // Only other apps' content:// URIs: a file:// URI, or one of Hop's own providers,
        // could point into Hop's private storage.
        val images = if (isImageType(type)) streams.filter(::isContentUri).distinct() else emptyList()
        if (images.isEmpty()) {
            InviteCodes.find(body)?.let { return ShareInbound.Invite(it) }
        }
        if (body.isEmpty() && images.isEmpty()) {
            return ShareInbound.Unsupported(
                if (streams.isNotEmpty()) "Hop can share text, links and photos. That file type isn't supported."
                else "There was nothing to share.",
            )
        }
        val kept = images.take(Limits.IMAGES_PER_POST)
        return ShareInbound.Content(SharePayload(body, kept, images.size - kept.size))
    }

    /**
     * Apps sharing a link often put the page title in the subject and the bare URL in the text.
     * Keep both, title first; drop a subject the text already contains.
     */
    fun combine(text: String?, subject: String?): String {
        val t = text?.trim().orEmpty()
        val s = subject?.trim().orEmpty()
        return when {
            s.isEmpty() -> t
            t.isEmpty() -> s
            t.contains(s) -> t
            isBareUrl(t) -> "$s\n$t"
            else -> t
        }
    }

    fun isContentUri(uri: String): Boolean =
        uri.startsWith("content://", ignoreCase = true) && !uri.startsWith("content://social.hop", ignoreCase = true)

    fun isBareUrl(text: String): Boolean = URL.matches(text.trim())

    /** image/png, image/\*, and the multi-type "image/\*" of mixed galleries. */
    fun isImageType(type: String?): Boolean = type != null && type.lowercase().startsWith("image/")

    private val URL = Regex("""(?i)https?://\S+""")
}
