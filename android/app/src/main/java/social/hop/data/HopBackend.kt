package social.hop.data

import kotlinx.coroutines.flow.Flow
import social.hop.data.model.CallMediaListener
import social.hop.data.model.CallStats
import social.hop.data.model.ChatMessage
import social.hop.data.model.Group
import social.hop.data.model.GroupMessage
import social.hop.data.model.ImageInput
import social.hop.data.model.NotificationGroup
import social.hop.data.model.ReplySummary
import social.hop.data.model.StorageUsage
import social.hop.data.model.Conversation
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.data.model.MsgId
import social.hop.data.model.NodeConfig
import social.hop.data.model.NodeStatus
import social.hop.data.model.Notification
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.SearchResults
import social.hop.data.model.Thread

/**
 * Everything the app needs from a Hop node. Mirrors the `HopNode` uniffi API in
 * docs/ARCHITECTURE.md one to one, plus the identity lifecycle that the core
 * expresses as `HopNode.open` / `HopNode.restore`.
 *
 * Every call suspends and implementations run blocking work on Dispatchers.IO.
 * Failures are thrown as [social.hop.data.model.HopException].
 */
interface HopBackend {

    /** Node events: timeline, notifications, messages, status. Hot, never completes. */
    val events: Flow<HopEvent>

    // ---- Identity lifecycle -------------------------------------------------

    /** True if an identity exists on this device (the node can be opened). */
    suspend fun hasIdentity(): Boolean

    /** `HopNode.open` on an empty data dir: creates a new key pair. */
    suspend fun createIdentity(config: NodeConfig): Profile

    /** `HopNode.open` on an existing data dir. */
    suspend fun open(config: NodeConfig): Profile

    /** `HopNode.restore`: rebuilds the identity from 24 BIP39 words. */
    suspend fun restoreIdentity(mnemonic: String, config: NodeConfig): Profile

    /** `start()`: begin networking. */
    suspend fun start()

    /** `stop()`: stop networking (the store stays open). */
    suspend fun stop()

    suspend fun me(): Profile

    suspend fun exportMnemonic(): String

    // ---- Writing ------------------------------------------------------------

    suspend fun post(text: String, replyTo: MsgId? = null, quote: MsgId? = null): Post
    suspend fun like(id: MsgId)
    suspend fun unlike(id: MsgId)
    suspend fun repost(id: MsgId)
    suspend fun deletePost(id: MsgId)
    suspend fun follow(feed: FeedId)
    suspend fun unfollow(feed: FeedId)
    suspend fun block(feed: FeedId)
    suspend fun unblock(feed: FeedId)
    suspend fun setProfile(displayName: String?, bio: String?)

    // ---- Reading ------------------------------------------------------------

    /** Hops 0..1, including reposts. Newest first; page with [beforeTs]. */
    suspend fun homeTimeline(limit: Int, beforeTs: Long? = null): List<Post>

    /** Hop 2 only ("friends of friends"). */
    suspend fun networkTimeline(limit: Int, beforeTs: Long? = null): List<Post>

    suspend fun thread(id: MsgId): Thread
    suspend fun profile(feed: FeedId): Profile
    suspend fun postsBy(feed: FeedId, limit: Int, beforeTs: Long? = null): List<Post>
    suspend fun repliesBy(feed: FeedId, limit: Int, beforeTs: Long? = null): List<Post>
    suspend fun likesBy(feed: FeedId, limit: Int, beforeTs: Long? = null): List<Post>
    suspend fun following(feed: FeedId): List<Profile>
    suspend fun followers(feed: FeedId): List<Profile>

    /** Hop 2, not followed, ranked by mutuals. */
    suspend fun suggestions(limit: Int): List<Profile>
    suspend fun search(query: String): SearchResults
    suspend fun notifications(limit: Int): List<Notification>
    suspend fun markNotificationsRead()

    // ---- Private messages -----------------------------------------------------

    suspend fun conversations(): List<Conversation>
    suspend fun messages(withFeed: FeedId, limit: Int): List<ChatMessage>
    suspend fun sendMessage(toFeed: FeedId, text: String): ChatMessage

    // ---- Invites and status -------------------------------------------------

    suspend fun createInvite(): String

    /** Returns the inviter. Both sides follow each other. */
    suspend fun acceptInvite(code: String): Profile

    suspend fun status(): NodeStatus

    // ---- 0.2: profile photos ----------------------------------------------------

    /** Sets (or with null, clears) the profile photo. At most 4096 bytes. */
    suspend fun setAvatar(image: ByteArray?)

    // ---- 0.2: images in posts -------------------------------------------------

    suspend fun postWithImages(text: String, replyTo: MsgId?, quote: MsgId?, images: List<ImageInput>): Post

    /** The full image if it is on this phone. Never touches the network. */
    suspend fun image(hash: String): ByteArray?

    /** Asks peers for the image; [HopEvent.ImageReady] follows on success. */
    suspend fun fetchImage(hash: String)
    suspend fun setImageCacheLimit(bytes: Long)
    suspend fun setNetworkMetered(metered: Boolean)
    suspend fun setAutoDownloadNetwork(on: Boolean)
    suspend fun storageUsage(): StorageUsage

    // ---- 0.2: reply folding and notifications -----------------------------------

    suspend fun replySummary(id: MsgId): ReplySummary
    suspend fun notificationsGrouped(limit: Int): List<NotificationGroup>

    // ---- 0.2: group chats -------------------------------------------------------

    suspend fun createGroup(name: String, members: List<FeedId>): Group
    suspend fun groupAdd(groupId: String, members: List<FeedId>)
    suspend fun groupRemove(groupId: String, members: List<FeedId>)
    suspend fun groupRename(groupId: String, name: String)
    suspend fun leaveGroup(groupId: String)
    suspend fun groups(): List<Group>
    suspend fun groupMessages(groupId: String, limit: Int): List<GroupMessage>
    suspend fun sendGroupMessage(groupId: String, text: String): GroupMessage

    // ---- 0.2: calls ---------------------------------------------------------------

    /**
     * Returns the call id. Progress arrives as [HopEvent.CallChanged]. With a [session] this is one
     * leg of a group call: a phone may be in several calls at once only within one session.
     */
    suspend fun callStart(feed: FeedId, video: Boolean, session: String? = null): String

    suspend fun callAccept(callId: String, video: Boolean)
    suspend fun callDecline(callId: String)
    suspend fun callEnd(callId: String)
    suspend fun callSetMuted(callId: String, muted: Boolean)
    suspend fun callSetCamera(callId: String, on: Boolean)
    suspend fun callStats(callId: String): CallStats

    /** Hot path, not suspending: 960 samples of 48 kHz mono PCM. Must not block for long. */
    fun callSendAudio(callId: String, pcm: ShortArray)
    /** Hot path: one encoded H.264 access unit. */
    fun callSendVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long)
    fun callRequestKeyframe(callId: String)
    fun setCallMediaListener(listener: CallMediaListener?)

    // ---- Pubs (0.2) ---------------------------------------------------------

    /** Default pubs baked into this build (the repository's pubs.json). */
    suspend fun bakedDefaultPubs(): List<social.hop.data.model.DefaultPub> = emptyList()

    /** Strictly validates a downloaded pubs.json; throws on anything wrong. */
    suspend fun parsePubsJson(text: String): List<social.hop.data.model.DefaultPub> =
        throw social.hop.data.model.HopException.Invalid("pubs.json isn't supported here")

    /** Feed id of an invite's inviter, or null if the code is not valid. */
    suspend fun inviteFeed(code: String): FeedId? = null

    /** Pubs in use (configured and automatic). */
    suspend fun pubs(): List<social.hop.data.model.PubInfo> = emptyList()

    /** Joins an open pub by its node id. */
    suspend fun joinPub(feed: FeedId) {}

    /** Stops using a pub; it is never chosen automatically again. */
    suspend fun removePub(feed: FeedId) {}

    /** "Use community pubs automatically" (default on). */
    suspend fun setAutoPubs(on: Boolean) {}
    suspend fun autoPubsEnabled(): Boolean = true

    // ---- growth: network health (0.4) --------------------------------------

    /**
     * "How reachable am I": pubs with their last sync, peers, hop 1 / hop 2 reach,
     * and whether my latest post reached a pub. Cheap enough to poll.
     * The default composes what older backends already have.
     */
    suspend fun networkHealth(): social.hop.data.model.NetworkHealth { // growth
        val status = status()
        val me = me()
        return social.hop.data.model.NetworkHealth(
            online = status.online,
            peers = status.peers,
            following = me.followingCount,
            friendsOfFriends = 0,
            pubs = pubs().map { social.hop.data.model.PubHealth(it.feed, it.name, it.auto, it.connected, null, 0) },
            latestPostSeq = null,
            latestPostTs = null,
            latestPostPubs = 0,
        )
    }
    // ---- 0.4: polls (feed) ---------------------------------------------------

    /** Posts a poll: 2 to 4 options, open for [durationSecs] (5 minutes to 7 days). Votes are public. */
    suspend fun postPoll(question: String, options: List<String>, durationSecs: Int): Post =
        throw social.hop.data.model.HopException.Invalid("Polls aren't supported here")

    /** Votes for option [choice] (0-based); voting again changes the vote. Returns the updated post. */
    suspend fun votePoll(postId: MsgId, choice: Int): Post =
        throw social.hop.data.model.HopException.Invalid("Polls aren't supported here")

    // calls: group-call presence (0.4) ---------------------------------------------------

    /**
     * Asks the other members of [groupId] whether a call is running in it, and who is in it.
     * Takes up to ~6 s; members on 0.3 can't answer. Null when nobody knows of one (or the
     * core is too old).
     */
    suspend fun callProbeGroup(groupId: String): social.hop.data.model.LiveGroupCall? = null
}

/** Number of user-perceived characters, as counted against the 500 limit. */
fun String.hopLength(): Int = codePointCount(0, length)
