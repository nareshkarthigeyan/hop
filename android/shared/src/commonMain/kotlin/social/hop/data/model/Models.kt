package social.hop.data.model

/*
 * App-side mirrors of the records in docs/ARCHITECTURE.md (HopNode API).
 * They are plain immutable Kotlin types so the UI never depends on uniffi.
 */

/** A feed id string: "@" + lowercase base32 of the ed25519 public key. */
typealias FeedId = String

/** A message id string: "%" + base32 of the blake3 hash. */
typealias MsgId = String

data class NodeConfig(
    val pubs: List<String> = emptyList(),
    val relayMode: Boolean = false,
)

data class Profile(
    val feed: FeedId,
    val handle: String,
    val generatedName: String,
    val displayName: String?,
    val bio: String?,
    /** 32 bytes: blake3("hop-avatar" || pubkey). Drives the procedural avatar. */
    val avatarSeed: ByteArray,
    /** 0 = me, 1 = I follow, 2 = they follow. Null when outside the replication set. */
    val hop: Int?,
    val followingCount: Int,
    val followersCount: Int,
    val postsCount: Int,
    /** Of [postsCount], the photos. Posts and photos are counted apart on a profile. */
    val photosCount: Int = 0,
    val isMe: Boolean,
    val iFollow: Boolean,
    val followsMe: Boolean,
    val blocked: Boolean,
    /** Profile photo (WebP/JPEG/PNG, at most 4096 bytes), or null for the generated avatar. */
    val avatarImage: ByteArray? = null,
) {
    /** What to show as the person's name. */
    val name: String get() = displayName?.takeIf { it.isNotBlank() } ?: generatedName

    val atHandle: String get() = "@$handle"

    /** Within the replication set, so DMs are possible. */
    val reachable: Boolean get() = hop != null && hop <= 2 && !blocked

    /** Posts without the photos: what the Posts count shows. */
    val textPostsCount: Int get() = (postsCount - photosCount).coerceAtLeast(0)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Profile) return false
        return feed == other.feed && handle == other.handle && generatedName == other.generatedName &&
            displayName == other.displayName && bio == other.bio &&
            avatarSeed.contentEquals(other.avatarSeed) && hop == other.hop &&
            followingCount == other.followingCount && followersCount == other.followersCount &&
            postsCount == other.postsCount && photosCount == other.photosCount && isMe == other.isMe && iFollow == other.iFollow &&
            followsMe == other.followsMe && blocked == other.blocked &&
            (avatarImage?.contentEquals(other.avatarImage) ?: (other.avatarImage == null))
    }

    override fun hashCode(): Int {
        var result = feed.hashCode()
        result = 31 * result + (displayName?.hashCode() ?: 0)
        result = 31 * result + (bio?.hashCode() ?: 0)
        result = 31 * result + avatarSeed.contentHashCode()
        result = 31 * result + (hop ?: -1)
        result = 31 * result + followingCount
        result = 31 * result + followersCount
        result = 31 * result + postsCount
        result = 31 * result + photosCount
        result = 31 * result + iFollow.hashCode()
        result = 31 * result + followsMe.hashCode()
        result = 31 * result + blocked.hashCode()
        result = 31 * result + (avatarImage?.contentHashCode() ?: 0)
        return result
    }
}

data class QuotedPost(
    val id: MsgId,
    val author: Profile,
    /** Null when the post was deleted (tombstone). */
    val text: String?,
    val ts: Long,
    /** The quoted post's images, shown in the quote card. */
    val images: List<PostImage> = emptyList(),
)

data class Post(
    val id: MsgId,
    val author: Profile,
    /** Null when the post was deleted (tombstone). */
    val text: String?,
    val ts: Long,
    val replyTo: MsgId?,
    val replyToHandle: String?,
    val quote: QuotedPost?,
    val replyCount: Int,
    val likeCount: Int,
    val repostCount: Int,
    val likedByMe: Boolean,
    val repostedByMe: Boolean,
    /** Set when this entry appears in a timeline because someone reposted it. */
    val repostedBy: Profile?,
    /** When [repostedBy] is set: the time of the repost. */
    val repostTs: Long? = null,
    /**
     * The core's paging key for the list this row came from (`PostView.sort_ts`):
     * `min(ts, received_at)` for posts, the repost time for reposts, the like time
     * in a likes list. Null (fake data) falls back to [repostTs] or [ts].
     */
    val sortTs: Long? = null,
    /** Up to four images, in order. */
    val images: List<PostImage> = emptyList(),
    /** For replies: the parent post when it is held locally (feeds fold replies into it). */
    val parent: QuotedPost? = null,
    /** Thread root id, for replies. */
    val root: MsgId? = null,
    /** 0.4: set when the post is a poll. */
    val poll: Poll? = null, // feed
    /** Shared with the photo flow (not a text post with pictures attached): shown as a photo card and listed under Photos. */
    val isPhoto: Boolean = false,
    /** A photo shared quietly: on the author's profile, left out of Home unless it's filtered to photos. */
    val isQuiet: Boolean = false,
    /** The album the author put this photo in, if any. */
    val album: String? = null,
) {
    /** Pagination cursor: pass the smallest value of a page as `beforeTs`. */
    val cursorTs: Long get() = sortTs ?: repostTs ?: ts

    val deleted: Boolean get() = text == null

    /** Unique per timeline row: the same post can appear once as itself and once as a repost. */
    val rowKey: String get() = repostedBy?.let { "$id/r/${it.feed}" } ?: id
}

data class Thread(
    val ancestors: List<Post>,
    val post: Post,
    val replies: List<Post>,
)

data class SearchResults(
    val people: List<Profile>,
    val posts: List<Post>,
)

/**
 * [Follow] reads as a friend request to me; [FriendAccepted] is a follow from someone I had
 * already followed: they accepted my request (0.6).
 */
enum class NotificationKind { Like, Reply, Repost, Mention, Follow, Quote, InviteAccepted, GroupMessage, FriendAccepted }

/** How loudly a notification is shown: High = full card, Medium = row, Low = grouped and quiet. */
enum class NotificationPriority { High, Medium, Low }

val NotificationKind.priority: NotificationPriority
    get() = when (this) {
        NotificationKind.Reply, NotificationKind.Mention, NotificationKind.Quote, NotificationKind.GroupMessage -> NotificationPriority.High
        NotificationKind.Follow, NotificationKind.FriendAccepted, NotificationKind.InviteAccepted -> NotificationPriority.Medium
        NotificationKind.Like, NotificationKind.Repost -> NotificationPriority.Low
    }

data class Notification(
    val id: String,
    val kind: NotificationKind,
    val actor: Profile,
    val post: Post?,
    val ts: Long,
    val read: Boolean,
    val priority: NotificationPriority = kind.priority,
)

/**
 * `notifications_grouped`: likes, reposts and follows on the same target within
 * 24 h become one group; High items are never grouped.
 */
data class NotificationGroup(
    val id: String,
    val kind: NotificationKind,
    val priority: NotificationPriority,
    /** Most recent first, at most 5. */
    val actors: List<Profile>,
    val actorCount: Int,
    val post: Post?,
    val ts: Long,
    val read: Boolean,
)

/** One of a person's photo albums, shown as a tab on their profile. */
data class PhotoAlbum(val name: String, val count: Int)

/** An image attached to a post. [preview] is a tiny WebP (≤ 32 px) the client blurs. */
data class PostImage(
    val hash: String,
    val width: Int,
    val height: Int,
    val preview: ByteArray,
    /** The full image is on this phone. */
    val available: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        other is PostImage && hash == other.hash && available == other.available && width == other.width && height == other.height

    override fun hashCode(): Int = hash.hashCode() * 31 + available.hashCode()
}

/** An encoded image ready to attach to a post. */
class ImageInput(
    val data: ByteArray,
    val preview: ByteArray,
    val width: Int,
    val height: Int,
    val mime: String,
)

data class StorageUsage(
    val feedsBytes: Long,
    val imagesBytes: Long,
    val ownImagesBytes: Long,
    val limitBytes: Long,
)

data class ReplySummary(
    val count: Int,
    /** Up to 3, most recent first. */
    val recentAuthors: List<Profile>,
    val lastTs: Long,
)

// ---- Groups ------------------------------------------------------------------

/** chat: how I came to be out of a group. */
enum class GroupExit {
    Left,
    Removed,
    /** Not in it as far as this phone knows (never added). */
    Out,
}

data class Group(
    val id: String,
    val name: String,
    val members: List<Profile>,
    /** Feed id of the owner (the creator until ownership moves). */
    val admin: FeedId,
    val lastText: String?,
    val lastTs: Long?,
    val unread: Int,
    val iAmMember: Boolean,
    /** Admins besides the owner, longest-serving first. */
    val admins: List<FeedId> = emptyList(),
    val myRole: GroupRole = if (iAmMember) GroupRole.Member else GroupRole.None,
    val description: String = "",
    val photo: GroupPhoto? = null,
    val settings: GroupSettings = GroupSettings(),
    val canSend: Boolean = iAmMember,
    val canAdd: Boolean = false,
    val canEdit: Boolean = false,
    /** Roles, info or settings only Hop 0.6 understands are in use. */
    val uses06: Boolean = false,
    /** Who added me, if someone did. */
    val addedBy: Profile? = null,
    /** chat: why I'm out of the group (null while I'm in it). The chat stays, read-only, until deleted. */
    val exit: GroupExit? = if (iAmMember) null else GroupExit.Left,
    /** chat: the admin who removed me ([exit] is [GroupExit.Removed]). */
    val removedBy: Profile? = null,
) {
    val owner: FeedId get() = admin
    val isAdmin: Boolean get() = myRole == GroupRole.Owner || myRole == GroupRole.Admin

    fun roleOf(feed: FeedId): GroupRole = when {
        members.none { it.feed == feed } -> GroupRole.None
        feed == admin -> GroupRole.Owner
        feed in admins -> GroupRole.Admin
        else -> GroupRole.Member
    }

    /** Owner, then admins (longest-serving first), then everyone else by name; me first among equals. */
    fun membersByRole(): List<Profile> = members.sortedWith(
        compareBy<Profile>({ roleOf(it.feed).ordinal }, { if (roleOf(it.feed) == GroupRole.Admin) admins.indexOf(it.feed) else 0 }, { !it.isMe }, { it.name.lowercase() }),
    )

    /** May I remove [feed]? Admins remove members; only the owner removes admins; nobody removes the owner. */
    fun canRemove(feed: FeedId): Boolean = isAdmin && iAmMember && feed != admin && members.any { it.feed == feed } &&
        (myRole == GroupRole.Owner || feed !in admins)
}

enum class GroupRole { Owner, Admin, Member, None }

/** A group photo: an encrypted chat attachment ([hash]) plus a tiny inline [preview]. */
data class GroupPhoto(val hash: String, val preview: ByteArray, val width: Int, val height: Int) {
    override fun equals(other: Any?) = other is GroupPhoto && other.hash == hash
    override fun hashCode() = hash.hashCode()
}

data class GroupSettings(
    /** Everyone may add members (otherwise admins only). */
    val membersCanAdd: Boolean = false,
    /** Everyone may change the name, photo and description. */
    val membersCanEdit: Boolean = false,
    /** Announcement mode: only admins send messages. */
    val adminsOnlySend: Boolean = false,
)

data class GroupMessage(
    val id: String,
    val author: Profile,
    val fromMe: Boolean,
    /** Null for membership events. */
    val text: String?,
    /** A system line such as "Maya added Kenji". */
    val event: String?,
    val ts: Long,
)

// ---- Calls -------------------------------------------------------------------

sealed interface CallState {
    data object Outgoing : CallState
    data object Ringing : CallState
    data object Incoming : CallState
    data object Connecting : CallState
    data object Active : CallState
    data class Ended(val reason: String) : CallState
}

/** `HopEvent::CallState`. */
data class CallUpdate(
    val callId: String,
    val peer: FeedId,
    val state: CallState,
    val video: Boolean,
    val remoteMuted: Boolean,
    val remoteCameraOn: Boolean,
    /** The group call this call is one leg of (24 hex characters), or null for a one-to-one call. */
    val session: String? = null,
)

data class CallStats(
    val rttMs: Int,
    val lossPct: Float,
    val jitterMs: Int,
    val audioKbps: Int,
    val videoKbps: Int,
    val direct: Boolean,
)

/** Media from the core during a call. Called on a core thread: never block. */
interface CallMediaListener {
    /** 20 ms of 48 kHz mono PCM (960 samples). */
    fun onAudio(callId: String, pcm: ShortArray)
    /** One encoded H.264 access unit (Annex B). */
    fun onVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long)
    fun onBitrateHint(callId: String, kbps: Int)
    /** The peer needs a keyframe (lost sync, or frames dropped under congestion). */
    fun onKeyframeRequest(callId: String) {}
}

data class Conversation(
    val peer: Profile,
    val lastText: String,
    val lastTs: Long,
    val unread: Int,
)

data class ChatMessage(
    val id: String,
    val fromMe: Boolean,
    val text: String,
    val ts: Long,
)

data class NodeStatus(
    val online: Boolean,
    val peers: Int,
    val feeds: Int,
    val messages: Long,
    val nodeId: String,
    val relayUrl: String?,
)

/** reconnect (#124): what the running node reaches right now (core: `LinkHealth`). */
data class LinkHealth(
    /** Connected to its home relay (reachable by anyone who knows its id). */
    val relayConnected: Boolean,
    /** Live sync connections. */
    val peers: Int,
    /** Pubs this phone uses. */
    val pubs: Int,
    /** At least one of them is connected. */
    val pubConnected: Boolean,
)

sealed interface HopEvent {
    data object TimelineChanged : HopEvent
    data object NotificationsChanged : HopEvent
    data class MessagesChanged(val withFeed: FeedId) : HopEvent
    data object StatusChanged : HopEvent
    /** Newer profiles (name, bio, photo) arrived for these feeds. */
    data class ProfilesChanged(val feeds: List<FeedId>) : HopEvent
    /** A full image is now on this phone. */
    data class ImageReady(val hash: String) : HopEvent
    data class GroupsChanged(val groupId: String) : HopEvent
    data class CallChanged(val update: CallUpdate) : HopEvent
    /** A friend nudged me; [ts] is when they sent it. Once per nudge, as it arrives (0.6). */
    data class Nudged(val fromFeed: FeedId, val ts: Long) : HopEvent
    /** jam: the Jam I am in changed (queue, player, people, host). */
    data class JamChanged(val jam: Jam) : HopEvent
    /** jam: someone said something in the Jam's chat. */
    data class JamChat(val line: JamChatLine) : HopEvent
    /** jam: who did what. */
    data class JamAction(val action: social.hop.data.model.JamAction) : HopEvent
    /** jam: I am no longer in the Jam. [reason]: "left", "ended" (for everyone), "lost" (nobody reached) or "gone" (the network dropped the room). */
    data class JamEnded(val room: String, val chat: String, val reason: String) : HopEvent
    /** jam: a friend's personal Jam started, changed or ended (re-read [social.hop.data.HopBackend.friendsJams]). */
    data object FriendsJamsChanged : HopEvent
    /** jam: someone invited me to a Jam: ring like a call. */
    data class JamInvited(val chat: String, val messageId: String, val from: Profile, val title: String) : HopEvent
    /** chat: [fromFeed] is typing in [chat] (their feed for a private chat, or a group id). Lapses after a few seconds. */
    data class Typing(val chat: String, val fromFeed: FeedId) : HopEvent
    /** chat lane: [fromFeed] sent an app record (a move, a list edit, a nudge's kind) about [target] in [chat]. */
    data class ChatApp(val chat: String, val fromFeed: FeedId, val kind: Int, val target: String, val data: String) : HopEvent
    /** profile (#68): [from] asked to join [groupId] (I'm an admin) through its link and waits for approval. */
    data class GroupJoinRequested(val groupId: String, val groupName: String, val from: Profile) : HopEvent
    /** money lane (#94): file transfer [id] changed (progress or state); see `fileTransfers`. */
    data class FileTransfer(val id: String) : HopEvent
    /** multi-device (#126), main device: a new device asks to link; show [confirmCode]. */
    data class DeviceLinkRequest(val device: String, val name: String, val kind: Int, val confirmCode: String) : HopEvent
    /** multi-device (#126): my devices or their sessions changed. */
    data object DevicesChanged : HopEvent
    /** multi-device (#126), linked: pending requests changed. */
    data object DeviceRequestsChanged : HopEvent
    /** multi-device (#126): moving the main role. "restart": reopen the node (this is the main device now). */
    data class HandoverState(val state: String) : HopEvent
    /** multi-device (#126), linked: this device signed out and erased itself. */
    data class Wiped(val reason: String) : HopEvent
}

/** Mirrors `HopError` from the core. */
/** A pub from the default list (`pubs.json`), validated by the core. */
data class DefaultPub(val name: String, val invite: String, val feed: FeedId)

/** A pub this node uses. [auto]: chosen automatically from a pub directory. */
data class PubInfo(val feed: FeedId, val name: String?, val auto: Boolean, val connected: Boolean)

sealed class HopException(message: String) : Exception(message) {
    class Invalid(message: String) : HopException(message)
    class NotFound(message: String = "Not found") : HopException(message)
    class Network(message: String) : HopException(message)
    class Storage(message: String) : HopException(message)
    class Crypto(message: String) : HopException(message)
    /** The native core is not bundled in this build. */
    class Unavailable(message: String) : HopException(message)
}

object Limits {
    /** What every tier may write, and what every version of Hop has always taken. */
    const val POST_MAX_CHARS = 500
    /** karma: the longest post of all, at the top tier (hop_proto MAX_POST_CHARS_EXT). */
    const val POST_MAX_CHARS_TOP = 2000
    const val DM_MAX_CHARS = 2000
    const val DISPLAY_NAME_MAX = 50
    const val BIO_MAX = 160
    const val AVATAR_MAX_BYTES = 4096
    const val AVATAR_SIDE = 96
    const val IMAGES_PER_POST = 4
    const val ALBUM_NAME_MAX = 30
    const val ALBUMS_MAX = 12
    const val IMAGE_LONG_EDGE = 1280
    /**
     * 16 bytes under the core's 200 KiB image limit, so the same picture also fits an encrypted blob (a private
     * profile's media, #76, is stored encrypted, and encryption adds a 16-byte tag).
     */
    const val IMAGE_MAX_BYTES = 200 * 1024 - 16
    const val PREVIEW_LONG_EDGE = 32
    const val PREVIEW_MAX_BYTES = 1200
    const val GROUP_MAX_MEMBERS = 32
    const val GROUP_NAME_MAX = 60
    const val GROUP_DESCRIPTION_MAX = 300
    const val CALL_FRAME_SAMPLES = 960
    const val CALL_SAMPLE_RATE = 48_000
}

// calls: a group call running without me (0.4) ------------------------------------------

/**
 * A group call that other members say is running. [participants] are feed ids of the members
 * in it (never mine). Join by dialling each of them in [session].
 */
data class LiveGroupCall(
    val session: String,
    val video: Boolean,
    val participants: List<FeedId>,
)
