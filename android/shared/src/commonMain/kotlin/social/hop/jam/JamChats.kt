package social.hop.jam

import social.hop.data.model.ChatItem

/** A chat has one Jam at a time: its newest invite, while that hasn't ended or gone private (#130; older ones are superseded). */
object JamChats {
    fun active(items: List<ChatItem>): ChatItem? = items.lastOrNull { it.jam != null }?.takeIf { it.jam?.ended == false && it.jam?.isPrivate == false }

    /**
     * Starting a Jam where one is on joins it. If joining says it has ended (its host said
     * so), or it is my own old invite nobody answers for, a new one starts instead.
     */
    fun startInstead(error: String, mine: Boolean): Boolean =
        "ended" in error || (mine && "reach" in error)
}
