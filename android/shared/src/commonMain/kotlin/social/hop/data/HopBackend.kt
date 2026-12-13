package social.hop.data

import kotlinx.coroutines.flow.Flow
import social.hop.data.model.CallMediaListener
import social.hop.data.model.CallStats
import social.hop.data.model.ChatMessage
import social.hop.data.model.Group
import social.hop.data.model.GroupMessage
import social.hop.data.model.ImageInput
import social.hop.data.model.LinkHealth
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
interface HopBackend : DeviceBackend { // multi-device (#126): Devices.kt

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

    // ---- reconnect (#124): self-healing networking --------------------------

    /** Android saw a network change, or the app came back: re-check paths and redial pubs now. */
    suspend fun networkChanged() {}

    /** Whether the running node reaches anything; null when the node is not running. */
    suspend fun linkHealth(): LinkHealth? = null

    /** Rebuilds the networking layer in-process, as a cold start does (identity and data stay). */
    suspend fun restartNetwork() {
        stop()
        start()
    }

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
    /** Leaves; the chat and its history stay on this phone, read-only, until [deleteGroupChat]. */
    suspend fun leaveGroup(groupId: String)
    /** Deletes a group I'm no longer in from this phone (0.7). Fails while I'm a member. */
    suspend fun deleteGroupChat(groupId: String): Unit = needs06()
    suspend fun groups(): List<Group>
    suspend fun groupMessages(groupId: String, limit: Int): List<GroupMessage>
    suspend fun sendGroupMessage(groupId: String, text: String): GroupMessage

    // ---- 0.6: group roles, info and settings ---------------------------------------

    /** Owner only: makes members admins. */
    suspend fun groupPromote(groupId: String, members: List<FeedId>): Unit = needs06()
    /** The owner demotes admins; an admin may step down (demote themselves). */
    suspend fun groupDemote(groupId: String, members: List<FeedId>): Unit = needs06()
    /** Owner only: makes another member the owner; I stay an admin. */
    suspend fun groupTransferOwnership(groupId: String, to: FeedId): Unit = needs06()
    /** Up to [social.hop.data.model.Limits.GROUP_DESCRIPTION_MAX] characters; "" clears it. */
    suspend fun groupSetDescription(groupId: String, description: String): Unit = needs06()
    /** A square image ([social.hop.data.model.ChatMediaKind.IMAGE]), or null to remove the photo. */
    suspend fun groupSetPhoto(groupId: String, photo: social.hop.data.model.ChatMediaInput?): Unit = needs06()
    suspend fun groupSetSettings(groupId: String, settings: social.hop.data.model.GroupSettings): Unit = needs06()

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

    // chat ---- 0.4 chat: replies, reactions, edits, unsends, media, shared posts, ticks ----
    // The defaults fall back to the 0.3 text API, so a backend without them still shows chats.

    /** The last [limit] items of a chat ([social.hop.data.model.ChatIds]), oldest first. Marks it read. */
    suspend fun chatMessages(chat: String, limit: Int): List<social.hop.data.model.ChatItem> =
        if (social.hop.data.model.ChatIds.isGroup(chat)) {
            groupMessages(chat, limit).map { social.hop.data.model.ChatItem(it.id, it.author, it.fromMe, it.ts, it.text, it.event) }
        } else {
            val peer = profile(chat)
            val me = me()
            messages(chat, limit).map { social.hop.data.model.ChatItem(it.id, if (it.fromMe) me else peer, it.fromMe, it.ts, it.text) }
        }

    /** Plain text goes out in the 0.3 format; anything else needs 0.4. */
    suspend fun chatSend(chat: String, input: social.hop.data.model.ChatSend): social.hop.data.model.ChatItem {
        if (!input.isPlainText) throw social.hop.data.model.HopException.Invalid("This version can only send text.")
        return if (social.hop.data.model.ChatIds.isGroup(chat)) {
            sendGroupMessage(chat, input.text).let { social.hop.data.model.ChatItem(it.id, it.author, true, it.ts, it.text) }
        } else {
            sendMessage(chat, input.text).let { social.hop.data.model.ChatItem(it.id, me(), true, it.ts, it.text) }
        }
    }

    /** One reaction per person; "" removes mine. */
    suspend fun chatReact(chat: String, messageId: String, emoji: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Reactions need a newer version.")
    suspend fun chatEdit(chat: String, messageId: String, text: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Editing needs a newer version.")
    suspend fun chatUnsend(chat: String, messageId: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Unsending needs a newer version.")

    /**
     * Forwards a message to other chats (0.7): its text, photos, voice note or shared post go out
     * as a new message from me, labelled "Forwarded". One result per target, in order.
     */
    suspend fun chatForward(chat: String, messageId: String, to: List<String>): List<social.hop.data.model.ChatForwardResult> =
        throw social.hop.data.model.HopException.Invalid("Forwarding needs a newer Hop core.")

    /** People whose messages every chat view leaves out, on top of core blocks (the local block list). */
    suspend fun setChatHidden(feeds: Set<FeedId>) {}

    /** Decrypted attachment bytes if on this phone. */
    suspend fun chatMedia(hash: String): ByteArray? = null

    /** Downloads an attachment; [HopEvent.ImageReady] follows. */
    suspend fun fetchChatMedia(hash: String) {}

    /** Inbox lines (resolved last message, unread, tick) for every chat. Empty: use [conversations]/[groups]. */
    suspend fun chatPreviews(): List<social.hop.data.model.ChatPreview> = emptyList()

    /**
     * Unread messages across private chats and groups, leaving out [exclude] (muted chat ids).
     * The default sums [chatPreviews], or the 0.3 inbox and groups for older cores.
     */
    suspend fun chatUnreadTotal(exclude: Set<String> = emptySet()): Int {
        val previews = chatPreviews()
        if (previews.isNotEmpty()) return previews.filter { it.chat !in exclude }.sumOf { it.unread }
        return conversations().filter { it.peer.feed !in exclude }.sumOf { it.unread } +
            groups().filter { it.id !in exclude && it.iAmMember }.sumOf { it.unread }
    }

    /** Message info for one of my messages; null when this core can't tell. */
    suspend fun chatReceipts(chat: String, messageId: String): social.hop.data.model.ChatReceipts? = null

    /** "Seen" read receipts: on by default (0.4.1), mutual. */
    suspend fun setReadReceipts(on: Boolean) {}
    suspend fun readReceipts(): Boolean = false

    /** chat: tells the people in [chat] I'm typing (ephemeral, live connections only); [HopEvent.Typing] on their side. */
    suspend fun chatTyping(chat: String) {}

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

    // ---- photo archive (feed) -----------------------------------------------

    /** Hides my post from my profile, timelines and search on every phone that understands archiving. */
    suspend fun archivePost(id: MsgId): Unit =
        throw social.hop.data.model.HopException.Invalid("Archiving isn't supported here")

    suspend fun unarchivePost(id: MsgId): Unit =
        throw social.hop.data.model.HopException.Invalid("Archiving isn't supported here")

    /**
     * Shares 1 to 4 photos with a caption as a photo post (shown as a photo card and listed under Media).
     * A [quiet] photo goes on my profile but not into followers' Home.
     */
    suspend fun postPhoto(text: String, images: List<ImageInput>, quiet: Boolean = false): Post =
        throw social.hop.data.model.HopException.Invalid("Media posts aren't supported here")

    // ---- photo albums (feed) ----

    /** Puts my photo in the album [album] (created by its first photo), or out of any album when null or blank. */
    suspend fun setPhotoAlbum(id: MsgId, album: String?): Unit =
        throw social.hop.data.model.HopException.Invalid("Albums aren't supported here")

    /** Renames my album, relabelling its photos. */
    suspend fun renamePhotoAlbum(from: String, to: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Albums aren't supported here")

    /** Deletes my album: its photos stay on my profile, outside any album. */
    suspend fun deletePhotoAlbum(name: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Albums aren't supported here")

    /** Chooses the album others see first on my profile; null or blank means all photos. */
    suspend fun setDefaultAlbum(album: String?): Unit =
        throw social.hop.data.model.HopException.Invalid("Albums aren't supported here")

    /** The album [feed] chose for others to see first, if it still exists. */
    suspend fun defaultAlbum(feed: FeedId): String? = null

    /** Chooses how my media grid is laid out when others open my profile ([social.hop.data.PhotoGridStyle.code]). */
    suspend fun setProfileGrid(style: Int): Unit = Unit

    /** The media grid layout [feed] chose for others, or null if they haven't published one. */
    suspend fun profileGrid(feed: FeedId): Int? = null

    /** profile: publishes my link list (#106); [social.hop.data.ProfileLinks] has the rules. Empty clears it. */
    suspend fun setProfileLinks(links: List<social.hop.data.ProfileLink>): Unit =
        throw social.hop.data.model.HopException.Invalid("Links aren't supported here")

    /** profile: [feed]'s links, in their order. */
    suspend fun profileLinks(feed: FeedId): List<social.hop.data.ProfileLink> = emptyList()

    /** profile: shares my birthday with my friends (sealed to them), or stops sharing it (null). */
    suspend fun setBirthday(date: social.hop.data.Birthday?): Unit = Unit

    /** profile: [feed]'s birthday: mine, or a current friend's who shares it. */
    suspend fun birthday(feed: FeedId): social.hop.data.Birthday? = null

    /** profile: my current friends' birthdays. */
    suspend fun friendBirthdays(): List<Pair<FeedId, social.hop.data.Birthday>> = emptyList()

    /**
     * profile: makes my profile private (#76): media I share from now on is sealed so only my friends can open it.
     * Text posts stay public; going public again doesn't unseal anything.
     */
    suspend fun setProfilePrivate(private: Boolean): Unit =
        throw social.hop.data.model.HopException.Invalid("Private profiles aren't available here")

    /** profile: whether [feed]'s profile is private. */
    suspend fun profilePrivate(feed: FeedId): Boolean = false

    /** profile: [feed]'s private photos on this phone that I can't open (I'm not their friend, or not yet). */
    suspend fun sealedPhotoCount(feed: FeedId): Int = 0

    // ---- profile (#68, #97): group invite links and public groups ---------------------------

    /** The group's current invite link; null if it has none or I'm not an admin. */
    suspend fun groupInviteLink(groupId: String): GroupInviteLink? = null

    /** Makes a new link (admins), replacing the current one. [expiresAt]: Unix ms, 0 = never; [maxUses]: 0 = no limit. */
    suspend fun createGroupInviteLink(groupId: String, approval: Boolean, expiresAt: Long = 0, maxUses: Int = 0): GroupInviteLink =
        throw social.hop.data.model.HopException.Invalid(GROUP_LINKS_UNAVAILABLE)

    /** Turns the group's link off (admins). */
    suspend fun revokeGroupInviteLink(groupId: String): Unit = throw social.hop.data.model.HopException.Invalid(GROUP_LINKS_UNAVAILABLE)

    /** What a link says, for the join screen. Fails on anything that isn't a valid, signed group link. */
    suspend fun groupLinkPreview(code: String): GroupLinkPreview = throw social.hop.data.model.HopException.Invalid(GROUP_LINKS_UNAVAILABLE)

    /** Asks to join the group [code] is for: [GroupJoinState.Requested], or [GroupJoinState.Member] if I'm in. */
    suspend fun joinGroupByLink(code: String): GroupJoinState = throw social.hop.data.model.HopException.Invalid(GROUP_LINKS_UNAVAILABLE)

    /** Stops waiting to join. */
    suspend fun cancelGroupJoin(groupId: String) {}

    /** People waiting to join a group I'm an admin of, oldest first. */
    suspend fun groupJoinRequests(groupId: String): List<GroupJoinRequest> = emptyList()

    suspend fun approveGroupJoin(groupId: String, feed: FeedId): Unit = throw social.hop.data.model.HopException.Invalid(GROUP_LINKS_UNAVAILABLE)

    /** Hides a request on this phone; nothing is sent. */
    suspend fun declineGroupJoin(groupId: String, feed: FeedId) {}

    /** Whether the group is public (listed in Discover for people around its admins). */
    suspend fun groupPublic(groupId: String): Boolean = false

    /** Makes the group public or private (admins). Public makes a link that asks for approval if there's none. */
    suspend fun setGroupPublic(groupId: String, public: Boolean): Unit = throw social.hop.data.model.HopException.Invalid(GROUP_LINKS_UNAVAILABLE)

    /** Public groups listed by friends and friends of friends, newest first. */
    suspend fun publicGroups(limit: Int): List<PublicGroup> = emptyList()

    /**
     * profile (#97): posts friends liked or reposted lately, best first. Newer engagement weighs
     * more, posts already put in front of me step aside, and close scores take turns. [refresh]
     * marks a deliberate pull-to-refresh, which moves the list on instead of repeating it; a quiet
     * reload leaves the page as it is.
     */
    suspend fun popularWithFriends(limit: Int, refresh: Boolean = false): List<social.hop.ui.discover.PopularPost> = emptyList()

    /** profile (#97): friends whose phones are connected to mine right now. */
    suspend fun friendsOnline(): List<social.hop.data.model.Profile> = emptyList()

    /**
     * profile (#97): Jams I can join right now (in my groups, and friends' personal Jams, #92), for
     * Discover's Live now. Empty until the Jam lane provides them.
     */
    fun liveJams(): kotlinx.coroutines.flow.Flow<List<social.hop.data.model.LiveJam>> = kotlinx.coroutines.flow.flowOf(emptyList())

    /** profile (#97): whether this build can start a personal Jam (#92): `jamStart("", title)`. */
    val personalJams: Boolean get() = false

    /** [feed]'s albums, the one with the newest photo first. */
    suspend fun photoAlbums(feed: FeedId): List<social.hop.data.model.PhotoAlbum> = emptyList()

    /** [feed]'s photos in [album], newest first. */
    suspend fun albumPhotos(feed: FeedId, album: String, limit: Int, beforeTs: Long?): List<Post> = emptyList()

    /** My archived top-level posts, newest first. */
    suspend fun archivedPosts(limit: Int, beforeTs: Long?): List<Post> = emptyList()

    // calls: group-call presence (0.4) ---------------------------------------------------

    /**
     * Asks the other members of [groupId] whether a call is running in it, and who is in it.
     * Takes up to ~6 s; members on 0.3 can't answer. Null when nobody knows of one (or the
     * core is too old).
     */
    suspend fun callProbeGroup(groupId: String): social.hop.data.model.LiveGroupCall? = null

    // ---- 0.6: friends and nudges ------------------------------------------------
    // A friend is a mutual follow. Following someone who doesn't follow me is a pending
    // request; someone who follows me and whom I don't follow has sent me one. The defaults
    // derive all of it from older calls, so a backend without them still works.

    /** [feed]'s friends. Empty when this phone can't know them (see [friendsCount]). */
    suspend fun friends(feed: FeedId): List<Profile> {
        if (feed != me().feed) return emptyList()
        return following(feed).filter { it.followsMe && !it.blocked }
    }

    /** How many friends [feed] has: known for me and for people I follow; null otherwise. */
    suspend fun friendsCount(feed: FeedId): Int? = if (feed == me().feed) friends(feed).size else null

    /** Friend requests to me (they follow me, I don't follow them), newest first. */
    suspend fun friendRequests(): List<Profile> = me().let { m -> followers(m.feed).filter { !it.iFollow && !it.blocked } }

    /** My pending requests (I follow them, they don't follow me), newest first. */
    suspend fun friendRequestsSent(): List<Profile> = me().let { m -> following(m.feed).filter { !it.followsMe } }

    /**
     * Home → Friends: posts and reposts by me, my friends and the people I asked to be friends
     * (their posts show while the request waits), newest first. Requests to me are left out.
     */
    suspend fun friendsTimeline(limit: Int, beforeTs: Long? = null): List<Post> =
        homeTimeline(limit, beforeTs).filter { p -> p.author.isMe || p.author.iFollow || p.repostedBy?.let { it.isMe || it.iFollow } == true }

    /** Nudges a friend (a nudge in our chat). Friends only, once an hour each. Returns when it was sent. */
    suspend fun nudge(feed: FeedId): Long = throw social.hop.data.model.HopException.Invalid("Nudges need a newer version.")

    /**
     * chat lane: a nudge with a kind ([social.hop.data.model.ChatAppKind.NUDGE_KIND] record, [data]
     * JSON). Older cores send a plain nudge. Besides the hourly nudge, replying to their fresh nudge
     * is allowed (nudge wars).
     */
    suspend fun nudgeWith(feed: FeedId, kind: Int, data: String): Long = nudge(feed)

    /**
     * chat lane: starts a card ([kind] 30-39) in [chat]: [text] is what older apps show (its first
     * line is the card's title in the inbox), [data] the card's JSON.
     */
    suspend fun chatCardSend(chat: String, kind: Int, text: String, data: String): social.hop.data.model.ChatItem =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    /** chat lane: an app record ([kind] 30-49) about message [target] in [chat]: a move, a list edit. */
    suspend fun chatAppSend(chat: String, target: String, kind: Int, data: String): Unit =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    /**
     * chat lane (#121): sends [media] (plaintext, sealed by the core; only ciphertext is kept) as a
     * view-once card in [chat]. [details] is [social.hop.data.ViewOnce.details]. The returned card's
     * record carries no key.
     */
    suspend fun viewOnceSend(chat: String, media: ByteArray, details: String): social.hop.data.model.ChatItem =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    /** chat lane (#121): the view-once ciphertext [hash] is on this phone. */
    suspend fun viewOnceHeld(hash: String): Boolean = false

    /** chat lane (#121): asks [author] for the ciphertext again. */
    suspend fun viewOnceFetch(hash: String, size: Int, author: FeedId): Unit = Unit

    /**
     * chat lane (#121): opens it once: the core deletes the ciphertext, then decrypts in memory.
     * Null if it isn't here or [key] doesn't match. Nothing is written anywhere.
     */
    suspend fun viewOnceOpen(hash: String, key: ByteArray): ByteArray? = null

    /** chat lane (#121): deletes the ciphertext (sender: once opened, or after 14 days). */
    suspend fun viewOnceForget(hash: String): Unit = Unit

    /** When I last nudged [feed], if ever. */
    suspend fun lastNudgeSent(feed: FeedId): Long? = null

    /**
     * chat lane (#99): the newest [limit] nudges in my private chat with [feed], oldest first,
     * with their kinds. Unlike [chatMessages] it marks nothing read.
     */
    suspend fun nudgesWith(feed: FeedId, limit: Int): List<social.hop.data.NudgeMark> = emptyList()

    // ---- money lane (#94): direct file transfer between friends --------------------
    // The bytes go phone to phone (directly, or through a relay that sees only encrypted
    // packets); the pub never gets them. Only the offer and answers travel in the chat.

    /** Offers the open file [fd] (handed over, closed when done) to friend [chat]. */
    suspend fun fileOffer(chat: FeedId, fd: Int, name: String, mime: String): FileTransfer =
        throw social.hop.data.model.HopException.Unavailable("Sending files needs a newer Hop core.")

    /** The first bytes of the file offered on [card], fetched before accepting (for its real type). */
    suspend fun filePeek(chat: FeedId, card: String): ByteArray =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    /** Accepts the offer on [card], writing into [fd] (read-write, from the app's chosen place). */
    suspend fun fileAccept(chat: FeedId, card: String, fd: Int): FileTransfer =
        throw social.hop.data.model.HopException.Unavailable("Receiving files needs a newer Hop core.")

    /**
     * [fileOffer], [fileAccept] and [fileReopen] with a path instead of an open file (the
     * desktop: Windows has no file descriptors to hand over). Android uses the fd versions.
     */
    suspend fun fileOfferPath(chat: FeedId, path: String, name: String, mime: String): FileTransfer =
        throw social.hop.data.model.HopException.Unavailable("Sending files needs a newer Hop core.")

    suspend fun fileAcceptPath(chat: FeedId, card: String, path: String): FileTransfer =
        throw social.hop.data.model.HopException.Unavailable("Receiving files needs a newer Hop core.")

    suspend fun fileReopenPath(id: String, path: String): FileTransfer =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    suspend fun fileDecline(chat: FeedId, card: String): Unit =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    /** After an app restart: hands transfer [id] its file again so it can go on. */
    suspend fun fileReopen(id: String, fd: Int): FileTransfer =
        throw social.hop.data.model.HopException.Unavailable("This needs a newer Hop core.")

    suspend fun filePause(id: String): Unit = Unit
    suspend fun fileResume(id: String): Unit = Unit
    suspend fun fileCancel(id: String): Unit = Unit

    /** Every transfer this phone knows, newest first. */
    suspend fun fileTransfers(): List<FileTransfer> = emptyList()

    /** Removes a finished transfer from the list (the saved file stays). */
    suspend fun fileForget(id: String): Unit = Unit

    // ---- account: one account on two installations -----------------------------

    /**
     * Where my feed stands against the copy friends hold. [OwnFeed.APART]: my backup words were
     * restored on another device (instead of linking it), the two copies went apart and posts
     * from here reach no one.
     */
    suspend fun ownFeed(): OwnFeed = OwnFeed.OK

    /** Drops my feed here and fetches the copy friends hold; posting waits until it's back. */
    suspend fun refetchOwnFeed(): Unit = Unit

    // ---- account: delete account (docs/ARCHITECTURE.md) --------------------------

    /** Whether [words] are this identity's 24 backup words (case and spacing don't matter). */
    suspend fun checkBackupWords(words: String): Boolean =
        social.hop.data.model.BackupWords.normalise(words) == social.hop.data.model.BackupWords.normalise(exportMnemonic())

    /**
     * Withdraws everything I published (posts, reposts, likes, profile, follows), waits up to
     * [waitSecs] for connected peers to take it, and removes the identity, database and images.
     * The backend has no identity afterwards.
     */
    suspend fun deleteAccount(words: String, waitSecs: Int): social.hop.data.model.AccountDeletion = needs06()

    // ---- karma ----------------------------------------------------------------

    /** [feed]'s karma as computed on this phone (exact for me, partial for far feeds). */
    suspend fun karma(feed: FeedId): social.hop.data.model.Karma = social.hop.data.model.Karma.empty(feed)

    /**
     * karma: the longest post I may write right now. Grows with my karma tier, from
     * [Limits.POST_MAX_CHARS] at Bronze to [Limits.POST_MAX_CHARS_TOP] at the top.
     */
    suspend fun myPostLimit(): Int = social.hop.data.model.Limits.POST_MAX_CHARS

    /** Totals and tiers for lists, in order; cheap (cached by the core). At most 500 feeds. */
    suspend fun karmaMany(feeds: List<FeedId>): List<social.hop.data.model.KarmaBrief> = emptyList()

    // ---- jam: listen and watch together (docs/ARCHITECTURE.md "Jam") ----------------------

    /** Starts a Jam hosted on this phone and posts its invite to [chat]. */
    suspend fun jamStart(chat: String, title: String): social.hop.data.model.Jam =
        throw social.hop.data.model.HopException.Invalid("Jam needs a newer version of Hop")

    /** Joins the Jam of the invite [messageId] in [chat] (finds the host; can take a while). */
    suspend fun jamJoin(chat: String, messageId: String): social.hop.data.model.Jam =
        throw social.hop.data.model.HopException.Invalid("Jam needs a newer version of Hop")

    /** Posts my Jam's invite to another chat. */
    suspend fun jamInvite(chat: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Jam needs a newer version of Hop")

    suspend fun jamCommand(command: social.hop.data.model.JamCommand): Unit =
        throw social.hop.data.model.HopException.Invalid("Jam needs a newer version of Hop")

    /** Says something in the Jam's chat (never stored). */
    suspend fun jamChat(text: String): Unit =
        throw social.hop.data.model.HopException.Invalid("Jam needs a newer version of Hop")

    /** Leaves; a host hands over unless [endForEveryone]. */
    suspend fun jamLeave(endForEveryone: Boolean) {}

    /** Hosting: who may play, pause, seek, skip and reorder. */
    suspend fun jamSetControl(mode: social.hop.data.model.JamControlMode): Unit =
        throw social.hop.data.model.HopException.Invalid("This needs a newer version of Hop")

    /** Hosting: gives [member] control (or takes it back); counts in [social.hop.data.model.JamControlMode.Chosen]. */
    suspend fun jamGrantControl(member: FeedId, granted: Boolean): Unit =
        throw social.hop.data.model.HopException.Invalid("This needs a newer version of Hop")

    /** Hosting: hands the host role to [member]; I stay in the Jam. */
    suspend fun jamMakeHost(member: FeedId): Unit =
        throw social.hop.data.model.HopException.Invalid("This needs a newer version of Hop")

    suspend fun jamCurrent(): social.hop.data.model.Jam? = null

    /**
     * Starts a personal Jam (#92), not tied to a chat. With [showToFriends] my friends see it;
     * with [friendsCanJoin] any of them can join.
     */
    suspend fun jamStartPersonal(title: String, friendsCanJoin: Boolean, showToFriends: Boolean): social.hop.data.model.Jam =
        throw social.hop.data.model.HopException.Invalid("This needs a newer version of Hop")

    /** My friends' personal Jams going on now, most recently active first. */
    suspend fun friendsJams(): List<social.hop.data.model.FriendJam> = emptyList()


    /** Joins [host]'s personal Jam (finds someone in it; can take a while). */
    suspend fun jamJoinFriend(host: FeedId): social.hop.data.model.Jam =
        throw social.hop.data.model.HopException.Invalid("This needs a newer version of Hop")

    suspend fun jamChatLog(): List<social.hop.data.model.JamChatLine> = emptyList()

    /**
     * #130: the link code (`hopj1.…`, wrapped by [JamInviteLinks.link]) to the Jam I'm in. The same
     * one each time, until [fresh] makes a new one and the old one stops working. Needs the Jam to be
     * public and me to be allowed to share it ([social.hop.data.model.Jam.canShare]).
     */
    suspend fun jamShareLink(fresh: Boolean): String =
        throw social.hop.data.model.HopException.Invalid("Jam links need a newer version of Hop")

    /** #130: what a Jam link says, checked on this phone (nothing is sent). */
    suspend fun jamLinkPreview(code: String): social.hop.data.model.JamLinkPreview =
        throw social.hop.data.model.HopException.Invalid("Jam links need a newer version of Hop")

    /**
     * #130: joins through a Jam link. Asks the person who shared it (adding them as a friend when we
     * aren't), waits for their invite and joins with it. Takes a while (up to about a minute); fails
     * with what to say when the Jam ended, went private, the link was replaced, or they can't be reached.
     */
    suspend fun jamJoinLink(code: String): social.hop.data.model.Jam =
        throw social.hop.data.model.HopException.Invalid("Jam links need a newer version of Hop")

    // ---- links ----------------------------------------------------------------

    /**
     * The profiles this phone knows for [handles] (without `@`), keyed by handle;
     * unknown handles are left out. Used to show mentions as "@Display Name".
     * The default looks among me, my follows and followers, then searches for up
     * to [SEARCH_LOOKUPS] stragglers by exact handle. No core API needed.
     */
    suspend fun profilesByHandle(handles: Collection<String>): Map<String, Profile> {
        val want = handles.toSet()
        if (want.isEmpty()) return emptyMap()
        val me = runCatching { me() }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, Profile>()
        val known = listOf(me) +
            runCatching { following(me.feed) }.getOrDefault(emptyList()) +
            runCatching { followers(me.feed) }.getOrDefault(emptyList())
        for (p in known) if (p.handle in want) out.putIfAbsent(p.handle, p)
        for (h in want.filter { it !in out }.take(SEARCH_LOOKUPS)) {
            runCatching { search(h).people.firstOrNull { it.handle == h } }.getOrNull()?.let { out[h] = it }
        }
        return out
    }

    companion object {
        /** How many unknown handles one [profilesByHandle] call searches for. */
        const val SEARCH_LOOKUPS = 8
    }
}

/** Number of user-perceived characters, as counted against the 500 limit. */
fun String.hopLength(): Int = codePointCount(0, length)

private const val GROUP_LINKS_UNAVAILABLE = "Group links need a newer Hop."

private fun needs06(): Nothing = throw social.hop.data.model.HopException.Invalid("This needs a newer Hop core.")

/** See [HopBackend.ownFeed]. */
enum class OwnFeed { OK, APART, REFETCHING }
