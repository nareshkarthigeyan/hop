package social.hop.data

import social.hop.data.model.ChatForwardResult
import social.hop.data.model.ChatItem

/** chat: the rules for forwarding a message, the same as the core's (`chat_forward`). Pure, so tested. */
object ChatForward {
    /** Most chats one forward goes to. */
    const val MAX_TARGETS = 20

    /**
     * Text, photos, voice messages, links and shared posts can be forwarded. Events, nudges,
     * Jam invites and removed messages can't, nor anything not sent yet.
     */
    fun canForward(item: ChatItem): Boolean =
        !item.removed && item.event == null && !item.nudge && item.jam == null && !item.id.startsWith("pending-") &&
            !ViewOnce.isViewOnce(item) && // chat lane (#121)
            (!item.text.isNullOrBlank() || item.media.isNotEmpty() || item.sharedPost != null)

    /** Picks or unpicks [chat]; refuses to go past [MAX_TARGETS]. Returns the new selection, or null when full. */
    fun toggle(picked: List<String>, chat: String): List<String>? = when {
        chat in picked -> picked - chat
        picked.size >= MAX_TARGETS -> null
        else -> picked + chat
    }

    /**
     * What to say once it's done: "Forwarded", "Forwarded to 3 chats", or which chats failed
     * ([names] maps chat ids to their names).
     */
    fun outcome(results: List<ChatForwardResult>, names: Map<String, String>): String {
        val failed = results.filter { it.error != null }
        val sent = results.size - failed.size
        return when {
            failed.isEmpty() -> if (sent == 1) "Forwarded" else "Forwarded to $sent chats"
            sent == 0 && failed.size == 1 -> failed[0].error!!.replaceFirstChar { it.uppercase() }
            sent == 0 -> "Couldn't forward it"
            else -> "Forwarded to $sent; couldn't send to " + failed.joinToString { names[it.chat] ?: "a chat" }
        }
    }
}
