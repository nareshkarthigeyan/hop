package social.hop.data.rust

import social.hop.data.model.FeedId
import social.hop.data.model.HopException
import social.hop.data.model.Post
import social.hop.data.model.Profile
import uniffi.hop.HopNode

/** Compiled with bindings older than 0.6: [RustBackend] falls back to [social.hop.data.HopBackend]'s defaults. */
internal object RustFriends {
    const val AVAILABLE = false

    private fun old(): Nothing = throw HopException.Unavailable("This feature needs a newer Hop core.")

    fun friends(n: HopNode, feed: FeedId): List<Profile> = old()
    fun friendsCount(n: HopNode, feed: FeedId): Int? = null
    fun requests(n: HopNode): List<Profile> = old()
    fun requestsSent(n: HopNode): List<Profile> = old()
    fun timeline(n: HopNode, limit: Int, beforeTs: Long?): List<Post> = old()
    fun nudge(n: HopNode, feed: FeedId): Long = old()
    fun nudgeWith(n: HopNode, feed: FeedId, kind: Int, data: String): Long = old()
    fun lastNudgeSent(n: HopNode, feed: FeedId): Long? = null
    fun nudgesWith(n: HopNode, feed: FeedId, limit: Int): List<social.hop.data.NudgeMark> = emptyList()
}
