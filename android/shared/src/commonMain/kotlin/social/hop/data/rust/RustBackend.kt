package social.hop.data.rust

import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import social.hop.data.HopBackend
import social.hop.data.InviteCodes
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
import social.hop.data.model.HopException
import social.hop.data.model.MsgId
import social.hop.data.model.NodeConfig
import social.hop.data.model.NodeStatus
import social.hop.data.model.Notification
import social.hop.data.model.NotificationKind
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.QuotedPost
import social.hop.data.model.SearchResults
import social.hop.data.model.Thread
import uniffi.hop.ChatMessageView
import uniffi.hop.ConversationView
import uniffi.hop.HopListener
import uniffi.hop.HopNode
import uniffi.hop.NotificationView
import uniffi.hop.PostView
import uniffi.hop.ProfileView
import uniffi.hop.ThreadView
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.HopException as CoreException
import uniffi.hop.NodeConfig as CoreConfig
import uniffi.hop.NodeStatus as CoreStatus
import uniffi.hop.NotificationKind as CoreKind
import uniffi.hop.QuotedPost as CoreQuoted
import uniffi.hop.SearchResults as CoreResults

/**
 * [HopBackend] over the uniffi `HopNode` from hop-core.
 *
 * Every HopNode call blocks (the node runs its own tokio runtime), so each one
 * hops to [io]. Core errors become the app's [HopException]s, and a missing
 * native library becomes [HopException.Unavailable] instead of a crash.
 */
class RustBackend(
    private val dataDir: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : HopBackend {

    @Volatile private var node: HopNode? = null
    private val openLock = Mutex()

    private val _events = MutableSharedFlow<HopEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: Flow<HopEvent> = _events.asSharedFlow()

    private val listener = object : HopListener {
        override fun onEvent(event: CoreEvent) {
            (RustV02.event(event) ?: RustDevices.event(event))?.let { _events.tryEmit(it) }
        }
    }

    // ---- lifecycle -------------------------------------------------------

    override suspend fun hasIdentity(): Boolean = withContext(io) {
        try {
            uniffi.hop.hasIdentity(dataDir.path)
        } catch (e: UnsatisfiedLinkError) {
            // Without the native library nothing can be opened anyway; fall back to the file check.
            File(dataDir, IDENTITY_FILE).isFile
        }
    }

    override suspend fun createIdentity(config: NodeConfig): Profile =
        openWith { HopNode.open(dataDir.path, config.toCore()) }

    override suspend fun open(config: NodeConfig): Profile =
        openWith { HopNode.open(dataDir.path, config.toCore()) }

    override suspend fun restoreIdentity(mnemonic: String, config: NodeConfig): Profile {
        val words = mnemonic.trim().lowercase().split(Regex("\\s+")).joinToString(" ")
        return openWith(replace = true) { HopNode.restore(dataDir.path, words, config.toCore()) }
    }

    private suspend fun openWith(replace: Boolean = false, open: () -> HopNode): Profile = openLock.withLock {
        withContext(io) {
            guard {
                val current = node
                if (current != null && !replace) return@guard current.me().toApp()
                if (current != null) {
                    runCatching { current.stop() }
                    current.close()
                    node = null
                }
                dataDir.mkdirs()
                val opened = open()
                opened.setListener(listener)
                runCatching { RustV02.setCallMediaListener(opened) { mediaListener } }
                node = opened
                opened.me().toApp()
            }
        }
    }

    /** Stops networking and releases the node (tests; the app keeps one node per process). */
    suspend fun close() = openLock.withLock {
        withContext(io) {
            node?.let { n ->
                runCatching { n.stop() }
                n.close()
            }
            node = null
        }
    }

    override suspend fun start() = call { start() }
    override suspend fun stop() = call { stop() }

    // reconnect (#124)
    override suspend fun networkChanged() = call { networkChanged() }
    override suspend fun linkHealth(): social.hop.data.model.LinkHealth? = call {
        linkHealth()?.let { social.hop.data.model.LinkHealth(it.relayConnected, it.peers.toInt(), it.pubs.toInt(), it.pubConnected) }
    }
    override suspend fun restartNetwork() = call { restartNetwork() }
    override suspend fun me(): Profile = call { me().toApp() }
    override suspend fun exportMnemonic(): String = call { exportMnemonic() }
    override suspend fun ownFeed(): social.hop.data.OwnFeed = call {
        when {
            ownFeedRefetching() -> social.hop.data.OwnFeed.REFETCHING
            ownFeedApart() -> social.hop.data.OwnFeed.APART
            else -> social.hop.data.OwnFeed.OK
        }
    }
    override suspend fun refetchOwnFeed() { call { refetchOwnFeed() } }

    // ---- writing ---------------------------------------------------------

    override suspend fun post(text: String, replyTo: MsgId?, quote: MsgId?): Post = call { post(text, replyTo, quote).toApp() }
    override suspend fun like(id: MsgId) = call { like(id) }
    override suspend fun unlike(id: MsgId) = call { unlike(id) }
    override suspend fun repost(id: MsgId) = call { repost(id) }
    override suspend fun deletePost(id: MsgId) = call { deletePost(id) }
    override suspend fun follow(feed: FeedId) = call { follow(feed) }
    override suspend fun unfollow(feed: FeedId) = call { unfollow(feed) }
    override suspend fun block(feed: FeedId) = call { block(feed) }
    override suspend fun unblock(feed: FeedId) = call { unblock(feed) }
    override suspend fun setProfile(displayName: String?, bio: String?) = call { setProfile(displayName, bio) }

    // ---- reading ---------------------------------------------------------

    override suspend fun homeTimeline(limit: Int, beforeTs: Long?): List<Post> =
        call { homeTimeline(limit.u(), beforeTs).map { it.toApp() } }

    override suspend fun networkTimeline(limit: Int, beforeTs: Long?): List<Post> =
        call { networkTimeline(limit.u(), beforeTs).map { it.toApp() } }

    override suspend fun thread(id: MsgId): Thread = call { thread(id).toApp() }
    override suspend fun profile(feed: FeedId): Profile = call { profile(feed).toApp() }

    override suspend fun postsBy(feed: FeedId, limit: Int, beforeTs: Long?): List<Post> =
        call { postsBy(feed, limit.u(), beforeTs).map { it.toApp() } }

    override suspend fun repliesBy(feed: FeedId, limit: Int, beforeTs: Long?): List<Post> =
        call { repliesBy(feed, limit.u(), beforeTs).map { it.toApp() } }

    override suspend fun likesBy(feed: FeedId, limit: Int, beforeTs: Long?): List<Post> =
        call { likesBy(feed, limit.u(), beforeTs).map { it.toApp() } }

    override suspend fun following(feed: FeedId): List<Profile> = call { following(feed).map { it.toApp() } }
    override suspend fun followers(feed: FeedId): List<Profile> = call { followers(feed).map { it.toApp() } }
    override suspend fun suggestions(limit: Int): List<Profile> = call { suggestions(limit.u()).map { it.toApp() } }
    override suspend fun search(query: String): SearchResults = call { search(query).toApp() }

    override suspend fun notifications(limit: Int): List<Notification> = call { notifications(limit.u()).map { it.toApp() } }
    override suspend fun markNotificationsRead() = call { markNotificationsRead() }

    override suspend fun conversations(): List<Conversation> = call { conversations().map { it.toApp() } }

    override suspend fun messages(withFeed: FeedId, limit: Int): List<ChatMessage> =
        call { messages(withFeed, limit.u()).map { it.toApp() } }

    override suspend fun sendMessage(toFeed: FeedId, text: String): ChatMessage = call { sendMessage(toFeed, text).toApp() }

    override suspend fun createInvite(): String = call { createInvite() }
    override suspend fun acceptInvite(code: String): Profile = call { acceptInvite(InviteCodes.normalize(code)).toApp() }
    override suspend fun status(): NodeStatus = call { status().toApp() }

    // ---- 0.2 (mapped in RustV02, which matches the bindings this build carries) ----

    override suspend fun setAvatar(image: ByteArray?) = call { RustV02.setAvatar(this, image) }
    override suspend fun postWithImages(text: String, replyTo: MsgId?, quote: MsgId?, images: List<ImageInput>): Post =
        call { RustV02.postWithImages(this, text, replyTo, quote, images) }
    override suspend fun image(hash: String): ByteArray? = call { RustV02.image(this, hash) }
    override suspend fun fetchImage(hash: String) = call { RustV02.fetchImage(this, hash) }
    override suspend fun setImageCacheLimit(bytes: Long) = call { RustV02.setImageCacheLimit(this, bytes) }
    override suspend fun setNetworkMetered(metered: Boolean) = call { RustV02.setNetworkMetered(this, metered) }
    override suspend fun setAutoDownloadNetwork(on: Boolean) = call { RustV02.setAutoDownloadNetwork(this, on) }
    override suspend fun storageUsage(): StorageUsage = call { RustV02.storageUsage(this) }
    override suspend fun replySummary(id: MsgId): ReplySummary = call { RustV02.replySummary(this, id) }
    override suspend fun notificationsGrouped(limit: Int): List<NotificationGroup> = call { RustV02.notificationsGrouped(this, limit) }
    override suspend fun createGroup(name: String, members: List<FeedId>): Group = call { RustV02.createGroup(this, name, members) }
    override suspend fun groupAdd(groupId: String, members: List<FeedId>) = call { RustV02.groupAdd(this, groupId, members) }
    override suspend fun groupRemove(groupId: String, members: List<FeedId>) = call { RustV02.groupRemove(this, groupId, members) }
    override suspend fun groupRename(groupId: String, name: String) = call { RustV02.groupRename(this, groupId, name) }
    override suspend fun leaveGroup(groupId: String) = call { RustV02.leaveGroup(this, groupId) }
    override suspend fun deleteGroupChat(groupId: String) = call { RustV02.deleteGroupChat(this, groupId) }
    override suspend fun groups(): List<Group> = call { RustV02.groups(this) }
    override suspend fun groupMessages(groupId: String, limit: Int): List<GroupMessage> = call { RustV02.groupMessages(this, groupId, limit) }
    override suspend fun sendGroupMessage(groupId: String, text: String): GroupMessage = call { RustV02.sendGroupMessage(this, groupId, text) }
    override suspend fun groupPromote(groupId: String, members: List<FeedId>) = call { RustV02.groupPromote(this, groupId, members) }
    override suspend fun groupDemote(groupId: String, members: List<FeedId>) = call { RustV02.groupDemote(this, groupId, members) }
    override suspend fun groupTransferOwnership(groupId: String, to: FeedId) = call { RustV02.groupTransferOwnership(this, groupId, to) }
    override suspend fun groupSetDescription(groupId: String, description: String) = call { RustV02.groupSetDescription(this, groupId, description) }
    override suspend fun groupSetPhoto(groupId: String, photo: social.hop.data.model.ChatMediaInput?) = call { RustV02.groupSetPhoto(this, groupId, photo) }
    override suspend fun groupSetSettings(groupId: String, settings: social.hop.data.model.GroupSettings) = call { RustV02.groupSetSettings(this, groupId, settings) }
    override suspend fun callStart(feed: FeedId, video: Boolean, session: String?): String = call { RustV02.callStart(this, feed, video, session) }
    override suspend fun callAccept(callId: String, video: Boolean) = call { RustV02.callAccept(this, callId, video) }
    override suspend fun callDecline(callId: String) = call { RustV02.callDecline(this, callId) }
    override suspend fun callEnd(callId: String) = call { RustV02.callEnd(this, callId) }
    override suspend fun callSetMuted(callId: String, muted: Boolean) = call { RustV02.callSetMuted(this, callId, muted) }
    override suspend fun callSetCamera(callId: String, on: Boolean) = call { RustV02.callSetCamera(this, callId, on) }
    override suspend fun callStats(callId: String): CallStats = call { RustV02.callStats(this, callId) }
    // calls
    override suspend fun callProbeGroup(groupId: String): social.hop.data.model.LiveGroupCall? = call { RustV02.callProbeGroup(this, groupId) }

    // Media frames: called from the audio/codec threads, so no dispatcher hop; errors are dropped.
    override fun callSendAudio(callId: String, pcm: ShortArray) {
        node?.let { n -> runCatching { RustV02.callSendAudio(n, callId, pcm) } }
    }

    override fun callSendVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) {
        node?.let { n -> runCatching { RustV02.callSendVideo(n, callId, frame, keyframe, tsUs) } }
    }

    override fun callRequestKeyframe(callId: String) {
        node?.let { n -> runCatching { RustV02.callRequestKeyframe(n, callId) } }
    }

    @Volatile private var mediaListener: CallMediaListener? = null

    override fun setCallMediaListener(listener: CallMediaListener?) {
        mediaListener = listener
        node?.let { n -> runCatching { RustV02.setCallMediaListener(n) { mediaListener } } }
    }

    // ---- pubs ------------------------------------------------------------

    override suspend fun bakedDefaultPubs(): List<social.hop.data.model.DefaultPub> = withContext(io) {
        guard { uniffi.hop.bakedDefaultPubs().map { social.hop.data.model.DefaultPub(it.name, it.invite, it.feed) } }
    }

    override suspend fun parsePubsJson(text: String): List<social.hop.data.model.DefaultPub> = withContext(io) {
        guard { uniffi.hop.parsePubsJson(text).map { social.hop.data.model.DefaultPub(it.name, it.invite, it.feed) } }
    }

    override suspend fun inviteFeed(code: String): FeedId? = withContext(io) {
        try {
            uniffi.hop.parseInvite(InviteCodes.normalize(code)).inviter
        } catch (e: CoreException) {
            null
        } catch (e: UnsatisfiedLinkError) {
            null
        }
    }

    override suspend fun pubs(): List<social.hop.data.model.PubInfo> = call {
        pubsInfo().map { social.hop.data.model.PubInfo(it.feed, it.name, it.auto, it.connected) }
    }

    override suspend fun joinPub(feed: FeedId) = call { joinPub(feed) }
    override suspend fun removePub(feed: FeedId) = call { removePub(feed) }
    override suspend fun setAutoPubs(on: Boolean) = call { setAutoPubs(on) }
    override suspend fun autoPubsEnabled(): Boolean = call { autoPubsEnabled() }

    // chat ---- 0.4 chat (mapped in RustChat; older bindings fall back to the 0.3 text API) ----

    override suspend fun chatMessages(chat: String, limit: Int): List<social.hop.data.model.ChatItem> =
        if (RustChat.AVAILABLE) call { RustChat.messages(this, chat, limit) } else super.chatMessages(chat, limit)

    override suspend fun chatSend(chat: String, input: social.hop.data.model.ChatSend): social.hop.data.model.ChatItem =
        if (RustChat.AVAILABLE) call { RustChat.send(this, chat, input) } else super.chatSend(chat, input)

    override suspend fun chatReact(chat: String, messageId: String, emoji: String) = call { RustChat.react(this, chat, messageId, emoji) }
    override suspend fun chatEdit(chat: String, messageId: String, text: String) = call { RustChat.edit(this, chat, messageId, text) }
    override suspend fun chatUnsend(chat: String, messageId: String) = call { RustChat.unsend(this, chat, messageId) }
    override suspend fun chatForward(chat: String, messageId: String, to: List<String>) = call { RustChat.forward(this, chat, messageId, to) }
    override suspend fun setChatHidden(feeds: Set<FeedId>) = call { RustChat.setHidden(this, feeds) }
    override suspend fun chatMedia(hash: String): ByteArray? = call { RustChat.media(this, hash) }
    override suspend fun fetchChatMedia(hash: String) = call { RustChat.fetchMedia(this, hash) }
    override suspend fun chatPreviews(): List<social.hop.data.model.ChatPreview> = call { RustChat.previews(this) }
    override suspend fun chatUnreadTotal(exclude: Set<String>): Int =
        if (RustChat.AVAILABLE) call { RustChat.unreadTotal(this, exclude) } ?: 0 else super.chatUnreadTotal(exclude)
    override suspend fun chatReceipts(chat: String, messageId: String): social.hop.data.model.ChatReceipts? =
        if (RustChat.AVAILABLE) call { RustChat.receipts(this, chat, messageId) } else null
    override suspend fun setReadReceipts(on: Boolean) = call { RustChat.setReadReceipts(this, on) }
    override suspend fun readReceipts(): Boolean = call { RustChat.readReceipts(this) }
    override suspend fun chatTyping(chat: String) = call { RustChat.typing(this, chat) }

    // ---- 0.6: friends and nudges (mapped in RustFriends; older bindings use the defaults) ----

    override suspend fun friends(feed: FeedId): List<Profile> =
        if (RustFriends.AVAILABLE) call { RustFriends.friends(this, feed) } else super.friends(feed)
    override suspend fun friendsCount(feed: FeedId): Int? =
        if (RustFriends.AVAILABLE) call { RustFriends.friendsCount(this, feed) } else super.friendsCount(feed)
    override suspend fun friendRequests(): List<Profile> =
        if (RustFriends.AVAILABLE) call { RustFriends.requests(this) } else super.friendRequests()
    override suspend fun friendRequestsSent(): List<Profile> =
        if (RustFriends.AVAILABLE) call { RustFriends.requestsSent(this) } else super.friendRequestsSent()
    override suspend fun friendsTimeline(limit: Int, beforeTs: Long?): List<Post> =
        if (RustFriends.AVAILABLE) call { RustFriends.timeline(this, limit, beforeTs) } else super.friendsTimeline(limit, beforeTs)
    override suspend fun nudge(feed: FeedId): Long =
        if (RustFriends.AVAILABLE) call { RustFriends.nudge(this, feed) } else super.nudge(feed)
    override suspend fun nudgeWith(feed: FeedId, kind: Int, data: String): Long =
        if (RustFriends.AVAILABLE) call { RustFriends.nudgeWith(this, feed, kind, data) } else super.nudgeWith(feed, kind, data)
    override suspend fun chatCardSend(chat: String, kind: Int, text: String, data: String) = call { RustChat.cardSend(this, chat, kind, text, data) }
    override suspend fun chatAppSend(chat: String, target: String, kind: Int, data: String) = call { RustChat.appSend(this, chat, target, kind, data) }
    override suspend fun viewOnceSend(chat: String, media: ByteArray, details: String) = call { RustChat.viewOnceSend(this, chat, media, details) }
    override suspend fun viewOnceHeld(hash: String): Boolean = call { RustChat.viewOnceHeld(this, hash) }
    override suspend fun viewOnceFetch(hash: String, size: Int, author: FeedId) = call { RustChat.viewOnceFetch(this, hash, size, author) }
    override suspend fun viewOnceOpen(hash: String, key: ByteArray): ByteArray? = call { RustChat.viewOnceOpen(this, hash, key) }
    override suspend fun viewOnceForget(hash: String) = call { RustChat.viewOnceForget(this, hash) }

    // money lane (#94): direct file transfer
    override suspend fun fileOffer(chat: FeedId, fd: Int, name: String, mime: String) =
        if (RustFiles.AVAILABLE) call { RustFiles.offer(this, chat, fd, name, mime) } else super.fileOffer(chat, fd, name, mime)
    override suspend fun filePeek(chat: FeedId, card: String) =
        if (RustFiles.AVAILABLE) call { RustFiles.peek(this, chat, card) } else super.filePeek(chat, card)
    override suspend fun fileAccept(chat: FeedId, card: String, fd: Int) =
        if (RustFiles.AVAILABLE) call { RustFiles.accept(this, chat, card, fd) } else super.fileAccept(chat, card, fd)
    override suspend fun fileOfferPath(chat: FeedId, path: String, name: String, mime: String) =
        if (RustFiles.AVAILABLE) call { RustFiles.offerPath(this, chat, path, name, mime) } else super.fileOfferPath(chat, path, name, mime)
    override suspend fun fileAcceptPath(chat: FeedId, card: String, path: String) =
        if (RustFiles.AVAILABLE) call { RustFiles.acceptPath(this, chat, card, path) } else super.fileAcceptPath(chat, card, path)
    override suspend fun fileReopenPath(id: String, path: String) =
        if (RustFiles.AVAILABLE) call { RustFiles.reopenPath(this, id, path) } else super.fileReopenPath(id, path)
    override suspend fun fileDecline(chat: FeedId, card: String) =
        if (RustFiles.AVAILABLE) call { RustFiles.decline(this, chat, card) } else super.fileDecline(chat, card)
    override suspend fun fileReopen(id: String, fd: Int) =
        if (RustFiles.AVAILABLE) call { RustFiles.reopen(this, id, fd) } else super.fileReopen(id, fd)
    override suspend fun filePause(id: String) { if (RustFiles.AVAILABLE) call<Unit> { RustFiles.pause(this, id) } }
    override suspend fun fileResume(id: String) { if (RustFiles.AVAILABLE) call<Unit> { RustFiles.resume(this, id) } }
    override suspend fun fileCancel(id: String) { if (RustFiles.AVAILABLE) call<Unit> { RustFiles.cancel(this, id) } }
    override suspend fun fileTransfers() = if (RustFiles.AVAILABLE) call { RustFiles.transfers(this) } else super.fileTransfers()
    override suspend fun fileForget(id: String) { if (RustFiles.AVAILABLE) call<Unit> { RustFiles.forget(this, id) } }
    override suspend fun lastNudgeSent(feed: FeedId): Long? =
        if (RustFriends.AVAILABLE) call { RustFriends.lastNudgeSent(this, feed) } else super.lastNudgeSent(feed)

    override suspend fun nudgesWith(feed: FeedId, limit: Int): List<social.hop.data.NudgeMark> =
        if (RustFriends.AVAILABLE) call { RustFriends.nudgesWith(this, feed, limit) } else super.nudgesWith(feed, limit)

    // jam
    override suspend fun jamStart(chat: String, title: String) = call { RustJam.start(this, chat, title) }
    override suspend fun jamJoin(chat: String, messageId: String) = call { RustJam.join(this, chat, messageId) }
    override suspend fun jamInvite(chat: String) = call { RustJam.invite(this, chat) }
    override suspend fun jamCommand(command: social.hop.data.model.JamCommand) = call { RustJam.command(this, command) }
    override suspend fun jamChat(text: String) = call { RustJam.chat(this, text) }
    override suspend fun jamLeave(endForEveryone: Boolean) = call { RustJam.leave(this, endForEveryone) }
    override suspend fun jamSetControl(mode: social.hop.data.model.JamControlMode) = call { RustJam.setControl(this, mode) }
    override suspend fun jamGrantControl(member: String, granted: Boolean) = call { RustJam.grantControl(this, member, granted) }
    override suspend fun jamMakeHost(member: String) = call { RustJam.makeHost(this, member) }
    override suspend fun jamCurrent() = if (RustJam.AVAILABLE) call { RustJam.current(this) } else null
    override suspend fun jamChatLog() = if (RustJam.AVAILABLE) call { RustJam.chatLog(this) } else emptyList()
    override suspend fun jamStartPersonal(title: String, friendsCanJoin: Boolean, showToFriends: Boolean) =
        call { RustJam.startPersonal(this, title, friendsCanJoin, showToFriends) }
    override suspend fun friendsJams() = if (RustJam.AVAILABLE) call { RustJam.friendsJams(this) } else emptyList()
    override suspend fun jamJoinFriend(host: String) = call { RustJam.joinFriend(this, host) }
    // #130: links to a Jam.
    override suspend fun jamShareLink(fresh: Boolean) = call { RustJam.shareLink(this, fresh) }
    override suspend fun jamLinkPreview(code: String) = call { RustJam.linkPreview(this, code) }
    override suspend fun jamJoinLink(code: String) = call { RustJam.joinLink(this, code) }
    override fun liveJams() = if (RustJam.AVAILABLE) social.hop.jam.LiveJams.flow(this) else kotlinx.coroutines.flow.flowOf(emptyList())
    override val personalJams: Boolean get() = RustJam.AVAILABLE

    // ---- growth: network health --------------------------------------------

    // account: delete account.
    override suspend fun checkBackupWords(words: String): Boolean = call { checkMnemonic(words) }

    override suspend fun deleteAccount(words: String, waitSecs: Int): social.hop.data.model.AccountDeletion = openLock.withLock {
        val n = node ?: throw HopException.Unavailable("Hop hasn't started yet.")
        val done = withContext(io) { guard { RustAccount.delete(n, words, waitSecs) } }
        // The core stopped the node and removed its files: drop it so nothing touches it again.
        node = null
        withContext(io) { runCatching { n.close() } }
        done
    }

    override suspend fun karma(feed: FeedId): social.hop.data.model.Karma = call { RustKarma.karma(this, feed) }
    override suspend fun myPostLimit(): Int = call { myPostLimit().toInt() }
    override suspend fun karmaMany(feeds: List<FeedId>): List<social.hop.data.model.KarmaBrief> =
        if (feeds.isEmpty()) emptyList() else call { RustKarma.karmaMany(this, feeds) }

    override suspend fun networkHealth(): social.hop.data.model.NetworkHealth = call { // growth
        val h = networkHealth()
        social.hop.data.model.NetworkHealth(
            online = h.online,
            peers = h.peers.toInt(),
            following = h.following.toInt(),
            friendsOfFriends = h.friendsOfFriends.toInt(),
            pubs = h.pubs.map {
                social.hop.data.model.PubHealth(it.feed, it.name, it.auto, it.connected, it.lastSyncMs, it.mySeq.toLong())
            },
            latestPostSeq = h.latestPostSeq?.toLong(),
            latestPostTs = h.latestPostTs,
            latestPostPubs = h.latestPostPubs.toInt(),
        )
    }
    // ---- 0.4: polls (feed; mapped in RustFeed) ----
    override suspend fun postPoll(question: String, options: List<String>, durationSecs: Int): Post =
        call { RustFeed.postPoll(this, question, options, durationSecs) }
    override suspend fun votePoll(postId: MsgId, choice: Int): Post = call { RustFeed.votePoll(this, postId, choice) }

    // ---- photo archive (feed) ----
    override suspend fun setPhotoAlbum(id: MsgId, album: String?) = call { RustFeed.setPhotoAlbum(this, id, album) }
    override suspend fun renamePhotoAlbum(from: String, to: String) = call { RustFeed.renamePhotoAlbum(this, from, to) }
    override suspend fun deletePhotoAlbum(name: String) = call { RustFeed.deletePhotoAlbum(this, name) }
    override suspend fun setDefaultAlbum(album: String?) = call { RustFeed.setDefaultAlbum(this, album) }
    override suspend fun defaultAlbum(feed: FeedId): String? = call { RustFeed.defaultAlbum(this, feed) }
    override suspend fun setProfileGrid(style: Int) = call { RustFeed.setProfileGrid(this, style) }
    override suspend fun profileGrid(feed: FeedId): Int? = call { RustFeed.profileGrid(this, feed) }
    // profile: links (#106).
    override suspend fun setProfileLinks(links: List<social.hop.data.ProfileLink>) =
        call { setProfileLinks(links.map { uniffi.hop.ProfileLinkView(it.url, it.title) }) }
    override suspend fun profileLinks(feed: FeedId): List<social.hop.data.ProfileLink> =
        call { profileLinks(feed).map { social.hop.data.ProfileLink(it.url, it.title) } }
    // profile: birthdays (#101).
    override suspend fun setBirthday(date: social.hop.data.Birthday?) =
        call { setBirthday(date?.let { uniffi.hop.BirthdayView(it.day.toUByte(), it.month.toUByte()) }) }
    override suspend fun birthday(feed: FeedId): social.hop.data.Birthday? =
        call { birthday(feed)?.let { social.hop.data.Birthday.orNull(it.day.toInt(), it.month.toInt()) } }
    override suspend fun friendBirthdays(): List<Pair<FeedId, social.hop.data.Birthday>> =
        call { friendBirthdays().mapNotNull { b -> social.hop.data.Birthday.orNull(b.day.toInt(), b.month.toInt())?.let { b.feed to it } } }
    // profile: private profiles (#76).
    override suspend fun setProfilePrivate(private: Boolean) = call { setProfilePrivate(private) }

    // profile (#68, #97): group invite links and public groups.
    override suspend fun groupInviteLink(groupId: String) = call { groupInviteLink(groupId)?.toApp() }
    override suspend fun createGroupInviteLink(groupId: String, approval: Boolean, expiresAt: Long, maxUses: Int) =
        call { createGroupInviteLink(groupId, approval, expiresAt, maxUses.coerceAtLeast(0).toUInt()).toApp() }
    override suspend fun revokeGroupInviteLink(groupId: String) = call { revokeGroupInviteLink(groupId) }
    override suspend fun groupLinkPreview(code: String) = call {
        groupLinkPreview(code).let {
            social.hop.data.GroupLinkPreview(it.groupId, it.name, it.memberCount.toInt(), it.approval, it.admin.toApp(), it.expiresAt, it.expired, it.state.toApp())
        }
    }
    override suspend fun joinGroupByLink(code: String) = call { joinGroupByLink(code).toApp() }
    override suspend fun cancelGroupJoin(groupId: String) = call { cancelGroupJoin(groupId) }
    override suspend fun groupJoinRequests(groupId: String) = call {
        groupJoinRequests(groupId).map { social.hop.data.GroupJoinRequest(it.groupId, it.from.toApp(), it.ts) }
    }
    override suspend fun approveGroupJoin(groupId: String, feed: FeedId) = call { approveGroupJoin(groupId, feed) }
    override suspend fun declineGroupJoin(groupId: String, feed: FeedId) = call { declineGroupJoin(groupId, feed) }
    override suspend fun groupPublic(groupId: String) = call { groupPublic(groupId) }
    override suspend fun setGroupPublic(groupId: String, public: Boolean) = call { setGroupPublic(groupId, public) }
    override suspend fun popularWithFriends(limit: Int, refresh: Boolean) = call {
        popularWithFriends(limit.coerceAtLeast(0).toUInt(), refresh).map { p ->
            social.hop.ui.discover.PopularPost(p.post.toApp(), p.likedBy.map { it.toApp() }, p.repostedBy.map { it.toApp() })
        }
    }
    override suspend fun friendsOnline() = call { friendsOnline().map { it.toApp() } }

    override suspend fun publicGroups(limit: Int) = call {
        publicGroups(limit.coerceAtLeast(0).toUInt()).map {
            social.hop.data.PublicGroup(it.groupId, it.name, it.memberCount.toInt(), it.approval, it.listedBy.toApp(), it.listedAt, it.state.toApp(), it.code)
        }
    }
    override suspend fun profilePrivate(feed: FeedId): Boolean = call { profilePrivate(feed) }
    override suspend fun sealedPhotoCount(feed: FeedId): Int = call { sealedPhotoCount(feed).toInt() }
    override suspend fun photoAlbums(feed: FeedId): List<social.hop.data.model.PhotoAlbum> = call { RustFeed.photoAlbums(this, feed) }
    override suspend fun albumPhotos(feed: FeedId, album: String, limit: Int, beforeTs: Long?): List<Post> =
        call { RustFeed.albumPhotos(this, feed, album, limit, beforeTs) }
    override suspend fun postPhoto(text: String, images: List<ImageInput>, quiet: Boolean): Post = call { RustV02.postPhoto(this, text, images, quiet) }
    override suspend fun archivePost(id: MsgId) = call { RustFeed.archivePost(this, id) }
    override suspend fun unarchivePost(id: MsgId) = call { RustFeed.unarchivePost(this, id) }
    override suspend fun archivedPosts(limit: Int, beforeTs: Long?): List<Post> = call { RustFeed.archivedPosts(this, limit, beforeTs) }

    // ---- multi-device (#126; mapped in RustDevices) -----------------------

    override suspend fun isLinkedDevice(): Boolean = call { RustDevices.isLinked(this) }
    override suspend fun linkCode(): String = call { RustDevices.linkCode(this) }
    override suspend fun linkApprove(device: String, history: Int, session: social.hop.data.SessionChoice) =
        call { RustDevices.approve(this, device, history, session) }
    override suspend fun linkDeny(device: String) = call { RustDevices.deny(this, device) }
    override suspend fun devices(): List<social.hop.data.DeviceInfo> = call { RustDevices.devices(this) }
    override suspend fun deviceRevoke(device: String) = call { RustDevices.revoke(this, device) }
    override suspend fun deviceRename(device: String, name: String) = call { RustDevices.rename(this, device, name) }
    override suspend fun deviceSession(device: String, session: social.hop.data.SessionChoice) =
        call { RustDevices.session(this, device, session) }
    override suspend fun handoverStart(device: String) = call { RustDevices.handoverStart(this, device) }
    override suspend fun handoverCancel() = call { RustDevices.handoverCancel(this) }
    override suspend fun sessionLeftMs(): Long? = call { RustDevices.sessionLeft(this) }
    override suspend fun appUsed() { runCatching { call { RustDevices.appUsed(this) } } }
    override suspend fun appClosing(): Boolean = runCatching { call { RustDevices.appClosing(this) } }.getOrDefault(false)
    override suspend fun signOutDevice() = call { RustDevices.signOut(this) }
    override suspend fun pendingRequests(): List<social.hop.data.PendingRequest> = call { RustDevices.pending(this) }
    override suspend fun retryRequest(id: String) = call { RustDevices.retry(this, id) }
    override suspend fun discardRequest(id: String) = call { RustDevices.discard(this, id) }
    override suspend fun linkPrepare(code: String): social.hop.data.LinkPreview = withContext(io) {
        dataDir.mkdirs()
        guard { RustDevices.prepare(dataDir.path, code.trim()) }
    }
    override suspend fun linkThisDevice(code: String, name: String, kind: Int, config: NodeConfig): Profile =
        openWith(replace = true) { RustDevices.link(dataDir.path, code.trim(), name, kind, config.toCore()) }
    override suspend fun linkScan(code: String) = call { RustDevices.scan(this, code.trim()) }
    override suspend fun linkRequestCode(): social.hop.data.LinkRequest = withContext(io) {
        dataDir.mkdirs()
        guard { RustDevices.requestCode(dataDir.path) }
    }
    override suspend fun linkAwaiting(
        name: String,
        kind: Int,
        waitMs: Long,
        config: NodeConfig,
        onDialed: (account: String, digits: String) -> Unit,
    ): Profile = openWith(replace = true) {
        RustDevices.awaiting(dataDir.path, name, kind, waitMs, config.toCore(), onDialed)
    }

    // Deliberately outside [openWith] and off [io]: the wait this stops is holding openLock and
    // one io thread until it comes back, so anything this took would be the thing it waits for.
    // The core only sets a flag here, and returns.
    override suspend fun linkCancel() = guard { RustDevices.cancelAwaiting(dataDir.path) }

    // ---- plumbing --------------------------------------------------------

    private suspend fun <T> call(block: HopNode.() -> T): T = withContext(io) {
        val n = node ?: throw HopException.Unavailable("Hop hasn't started yet.")
        guard { n.block() }
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: CoreException) {
        throw e.toApp()
    } catch (e: UnsatisfiedLinkError) {
        throw HopException.Unavailable("The Hop core library isn't installed for this device.")
    }

    private companion object {
        /** Written by hop-core next to its database; its presence means an identity exists. */
        const val IDENTITY_FILE = "identity.key"
    }
}

// ---- mapping: core records -> app models -----------------------------------

private fun Int.u(): UInt = coerceAtLeast(0).toUInt()

private fun NodeConfig.toCore() = CoreConfig(pubs = pubs, relayMode = relayMode)

internal fun CoreException.toApp(): HopException = when (this) {
    is CoreException.Invalid -> HopException.Invalid(msg)
    is CoreException.NotFound -> HopException.NotFound()
    is CoreException.Network -> HopException.Network(msg)
    is CoreException.Storage -> HopException.Storage(msg)
    is CoreException.Crypto -> HopException.Crypto(msg)
}

internal fun ProfileView.toApp() = Profile(
    feed = feed,
    handle = handle,
    generatedName = generatedName,
    displayName = displayName,
    bio = bio,
    avatarSeed = avatarSeed,
    hop = hop?.toInt(),
    followingCount = followingCount.toInt(),
    followersCount = followersCount.toInt(),
    postsCount = postsCount.toInt(),
    isMe = isMe,
    iFollow = iFollow,
    followsMe = followsMe,
    blocked = blocked,
).let { RustV02.profileExtras(it, this) }

internal fun CoreQuoted.toApp() = RustV02.quotedExtras(QuotedPost(id = id, author = author.toApp(), text = text, ts = ts), this)

internal fun PostView.toApp() = Post(
    id = id,
    author = author.toApp(),
    text = text,
    ts = ts,
    replyTo = replyTo,
    replyToHandle = replyToHandle,
    quote = quote?.toApp(),
    replyCount = replyCount.toInt(),
    likeCount = likeCount.toInt(),
    repostCount = repostCount.toInt(),
    likedByMe = likedByMe,
    repostedByMe = repostedByMe,
    repostedBy = repostedBy?.toApp(),
    repostTs = repostTs,
    sortTs = sortTs,
).let { RustV02.postExtras(it, this) }

internal fun ThreadView.toApp() = Thread(
    ancestors = ancestors.map { it.toApp() },
    post = post.toApp(),
    replies = replies.map { it.toApp() },
)

internal fun CoreResults.toApp() = SearchResults(people = people.map { it.toApp() }, posts = posts.map { it.toApp() })

internal fun CoreKind.toApp(): NotificationKind = RustV02.kind(this)

internal fun NotificationView.toApp() = Notification(
    id = id,
    kind = kind.toApp(),
    actor = actor.toApp(),
    post = post?.toApp(),
    ts = ts,
    read = read,
)

internal fun ConversationView.toApp() = Conversation(peer = peer.toApp(), lastText = lastText, lastTs = lastTs, unread = unread.toInt())

internal fun ChatMessageView.toApp() = ChatMessage(id = id, fromMe = fromMe, text = text, ts = ts)

internal fun CoreStatus.toApp() = NodeStatus(
    online = online,
    peers = peers.toInt(),
    feeds = feeds.toInt(),
    messages = messages.toLong(),
    nodeId = nodeId,
    relayUrl = relayUrl,
)

// profile (#68): group link conversions.
private fun uniffi.hop.GroupJoinState.toApp() = when (this) {
    uniffi.hop.GroupJoinState.NONE -> social.hop.data.GroupJoinState.None
    uniffi.hop.GroupJoinState.REQUESTED -> social.hop.data.GroupJoinState.Requested
    uniffi.hop.GroupJoinState.MEMBER -> social.hop.data.GroupJoinState.Member
}

private fun uniffi.hop.GroupInviteLinkView.toApp() = social.hop.data.GroupInviteLink(
    code = code,
    approval = approval,
    expiresAt = expiresAt,
    maxUses = maxUses.toInt(),
    uses = uses.toInt(),
    open = open,
    createdBy = createdBy.toApp(),
    createdAt = createdAt,
)
