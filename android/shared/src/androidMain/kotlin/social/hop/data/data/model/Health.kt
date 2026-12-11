package social.hop.data.model

/** One pub as seen from this phone (core: `PubHealth`). */
data class PubHealth(
    val feed: FeedId,
    val name: String?,
    /** Chosen automatically from a pub directory. */
    val auto: Boolean,
    /** A sync connection is open right now. */
    val connected: Boolean,
    /** When the last sync round with it finished, if ever. */
    val lastSyncMs: Long?,
    /** Highest seq of my feed the pub is known to hold (0 = nothing). */
    val mySeq: Long,
)

/** The "How reachable am I" snapshot (core: `NetworkHealth`). */
data class NetworkHealth(
    val online: Boolean,
    /** Live sync connections right now. */
    val peers: Int,
    /** Hop 1. */
    val following: Int,
    /** Hop 2: followed by people I follow, not by me. */
    val friendsOfFriends: Int,
    val pubs: List<PubHealth>,
    /** Seq of my newest post or reply; null if I never posted. */
    val latestPostSeq: Long?,
    val latestPostTs: Long?,
    /** Pubs known to hold that post. */
    val latestPostPubs: Int,
)
