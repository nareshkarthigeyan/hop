package social.hop.data.rust

import social.hop.data.model.FeedId
import social.hop.data.model.Post
import social.hop.data.model.Profile
import uniffi.hop.HopNode

/** 0.6 friends and nudges over the uniffi `HopNode` (docs/ARCHITECTURE.md "Friends and nudges"). */
internal object RustFriends {
    const val AVAILABLE = true

    fun friends(n: HopNode, feed: FeedId): List<Profile> = n.friends(feed).map { it.toApp() }
    fun friendsCount(n: HopNode, feed: FeedId): Int? = n.friendsCount(feed)?.toInt()
    fun requests(n: HopNode): List<Profile> = n.friendRequests().map { it.toApp() }
    fun requestsSent(n: HopNode): List<Profile> = n.friendRequestsSent().map { it.toApp() }
    fun timeline(n: HopNode, limit: Int, beforeTs: Long?): List<Post> =
        n.friendsTimeline(limit.coerceAtLeast(0).toUInt(), beforeTs).map { it.toApp() }
    fun nudge(n: HopNode, feed: FeedId): Long = n.nudge(feed)
    fun nudgeWith(n: HopNode, feed: FeedId, kind: Int, data: String): Long = n.nudgeWith(feed, kind.toUByte(), data.toByteArray())
    fun lastNudgeSent(n: HopNode, feed: FeedId): Long? = n.lastNudgeSent(feed)
}
