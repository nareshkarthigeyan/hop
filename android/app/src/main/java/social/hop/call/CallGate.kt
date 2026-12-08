package social.hop.call

import social.hop.data.model.Profile

/**
 * Who may call whom one to one: only people who follow each other. Pure, so both sides of the
 * rule are unit tested. The core enforces the callee side too (hop-net refuses a 1:1 offer from
 * someone who isn't a mutual follow, before it rings, and both phones end the call
 * [NOT_FOLLOWING]); [CallManager] checks again in case the app's view and the core's differ.
 *
 * Group calls are not gated here: members chose to be in the group, so any two current members
 * may be on a call together whether or not they follow each other (the core checks membership).
 */
object CallGate {
    /** End reason of a one-to-one call refused because the two people don't follow each other. */
    const val NOT_FOLLOWING = "not following"

    /** What happens when I press a call button for [peer]. */
    sealed interface Outgoing {
        /** We follow each other: place the call. */
        data object Call : Outgoing

        /**
         * Not mutual: show the sheet instead. [follow]: I don't follow them (offer Follow).
         * [ask]: they don't follow me (offer "Ask to call").
         */
        data class Explain(val follow: Boolean, val ask: Boolean) : Outgoing

        /** Blocked, or outside my network: calls can't reach them at all. */
        data object Unreachable : Outgoing
    }

    fun outgoing(peer: Profile): Outgoing = when {
        peer.isMe || peer.blocked || !peer.reachable -> Outgoing.Unreachable
        peer.iFollow && peer.followsMe -> Outgoing.Call
        else -> Outgoing.Explain(follow = !peer.iFollow, ask = !peer.followsMe)
    }

    /**
     * Whether an incoming call from [caller] (as this phone knows them right now; null when the
     * profile couldn't be read) may ring. [session] is set for a leg of a group call.
     */
    fun mayRing(caller: Profile?, session: String?): Boolean = when {
        // Group calls: membership, not follows (members chose to be in the group).
        session != null -> true
        caller == null -> false
        else -> !caller.blocked && caller.iFollow && caller.followsMe
    }

    /** The plain DM sent by "Ask to call": readable by every version of Hop. */
    fun askText(me: Profile): String = "📞 ${me.name} would like to call you. Follow them back to take calls."

    /** Shown on the caller's call screen when the callee turned the call away. */
    fun refusedStatus(peer: Profile): String = "${peer.name} takes calls from people they follow"

    /** The quiet notification on the callee's phone. */
    fun triedToCall(caller: Profile): String = "${caller.name} tried to call you — follow them back to take calls"
}
