package social.hop.data.rust

import social.hop.data.model.CallMediaListener
import social.hop.data.model.CallState
import social.hop.data.model.CallStats
import social.hop.data.model.CallUpdate
import social.hop.data.model.FeedId
import social.hop.data.model.Group
import social.hop.data.model.GroupMessage
import social.hop.data.model.HopEvent
import social.hop.data.model.ImageInput
import social.hop.data.model.NotificationGroup
import social.hop.data.model.NotificationKind
import social.hop.data.model.NotificationPriority
import social.hop.data.model.Post
import social.hop.data.model.PostImage
import social.hop.data.model.Profile
import social.hop.data.model.ReplySummary
import social.hop.data.model.StorageUsage
import uniffi.hop.HopNode
import uniffi.hop.PostView
import uniffi.hop.ProfileView
import uniffi.hop.CallMediaListener as CoreMediaListener
import uniffi.hop.CallState as CoreCallState
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.ImageInput as CoreImageInput
import uniffi.hop.NotificationGroup as CoreGroupedNotification
import uniffi.hop.NotificationKind as CoreKind
import uniffi.hop.NotificationPriority as CorePriority
import uniffi.hop.GroupView as CoreGroup
import uniffi.hop.GroupMessageView as CoreGroupMessage

/** The 0.2 API over the uniffi `HopNode` (docs/V0.2.md). */
internal object RustV02 {
    const val AVAILABLE = true

    fun event(e: CoreEvent): HopEvent? = when (e) {
        is CoreEvent.TimelineChanged -> HopEvent.TimelineChanged
        is CoreEvent.NotificationsChanged -> HopEvent.NotificationsChanged
        is CoreEvent.MessagesChanged -> HopEvent.MessagesChanged(e.withFeed)
        is CoreEvent.StatusChanged -> HopEvent.StatusChanged
        is CoreEvent.ProfilesChanged -> HopEvent.ProfilesChanged(e.feeds)
        is CoreEvent.ImageReady -> HopEvent.ImageReady(e.hash)
        is CoreEvent.GroupsChanged -> HopEvent.GroupsChanged(e.groupId)
        is CoreEvent.Nudged -> HopEvent.Nudged(e.fromFeed, e.ts)
        is CoreEvent.KarmaChanged -> RustKarma.event(e)
        is CoreEvent.CallState -> HopEvent.CallChanged(
            CallUpdate(
                callId = e.callId,
                peer = e.peer,
                state = e.state.toApp(),
                video = e.video,
                remoteMuted = e.remoteMuted,
                remoteCameraOn = e.remoteCameraOn,
                session = e.session,
            ),
        )
        is CoreEvent.JamChanged, is CoreEvent.JamChat, is CoreEvent.JamAction, is CoreEvent.JamEnded, is CoreEvent.JamInvited, is CoreEvent.FriendsJamsChanged -> RustJam.event(e)
        is CoreEvent.Typing -> HopEvent.Typing(e.chat, e.fromFeed)
        is CoreEvent.ChatApp -> HopEvent.ChatApp(e.chat, e.fromFeed, e.kind.toInt(), e.target, RustChat.appData(e.kind.toInt(), e.data))
        is CoreEvent.GroupJoinRequested -> HopEvent.GroupJoinRequested(e.groupId, e.groupName, e.from.toApp()) // profile (#68)
        is CoreEvent.FileTransfer -> HopEvent.FileTransfer(e.id) // money lane (#94)
        // multi-device (#126): mapped in RustDevices.
        is CoreEvent.DeviceLinkRequest, is CoreEvent.DevicesChanged, is CoreEvent.DeviceRequestsChanged, is CoreEvent.HandoverState, is CoreEvent.Wiped -> null
    }

    private fun CoreCallState.toApp(): CallState = when (this) {
        is CoreCallState.Outgoing -> CallState.Outgoing
        is CoreCallState.Ringing -> CallState.Ringing
        is CoreCallState.Incoming -> CallState.Incoming
        is CoreCallState.Connecting -> CallState.Connecting
        is CoreCallState.Active -> CallState.Active
        is CoreCallState.Ended -> CallState.Ended(reason.toString())
    }

    fun kind(k: CoreKind): NotificationKind = when (k) {
        CoreKind.LIKE -> NotificationKind.Like
        CoreKind.REPLY -> NotificationKind.Reply
        CoreKind.REPOST -> NotificationKind.Repost
        CoreKind.MENTION -> NotificationKind.Mention
        CoreKind.FOLLOW -> NotificationKind.Follow
        CoreKind.QUOTE -> NotificationKind.Quote
        CoreKind.INVITE_ACCEPTED -> NotificationKind.InviteAccepted
        CoreKind.GROUP_MESSAGE -> NotificationKind.GroupMessage
        CoreKind.FRIEND_ACCEPTED -> NotificationKind.FriendAccepted
    }

    private fun CorePriority.toApp(): NotificationPriority = when (this) {
        CorePriority.HIGH -> NotificationPriority.High
        CorePriority.MEDIUM -> NotificationPriority.Medium
        CorePriority.LOW -> NotificationPriority.Low
    }

    fun profileExtras(p: Profile, v: ProfileView): Profile = p.copy(avatarImage = v.avatarImage, photosCount = v.photosCount.toInt())

    fun quotedExtras(q: social.hop.data.model.QuotedPost, v: uniffi.hop.QuotedPost): social.hop.data.model.QuotedPost = q.copy(
        images = v.images.map { PostImage(it.hash, it.width.toInt(), it.height.toInt(), it.preview, it.available) },
    )

    fun postExtras(p: Post, v: PostView): Post = p.copy(
        images = v.images.map { PostImage(it.hash, it.width.toInt(), it.height.toInt(), it.preview, it.available) },
        parent = v.parent?.toApp(),
        root = v.root,
        poll = RustFeed.poll(v), // feed
        isPhoto = v.isPhoto,
        isQuiet = v.isQuiet,
        album = v.album,
    )

    // ---- profile photo ---------------------------------------------------------

    fun setAvatar(n: HopNode, image: ByteArray?) = n.setAvatar(image)

    // ---- images -----------------------------------------------------------------

    fun postWithImages(n: HopNode, text: String, replyTo: String?, quote: String?, images: List<ImageInput>): Post =
        n.postWithImages(
            text,
            replyTo,
            quote,
            images.map { CoreImageInput(it.data, it.preview, it.width.toUShort(), it.height.toUShort(), it.mime) },
        ).toApp()

    fun postPhoto(n: HopNode, text: String, images: List<ImageInput>, quiet: Boolean): Post =
        n.postPhoto(text, images.map { CoreImageInput(it.data, it.preview, it.width.toUShort(), it.height.toUShort(), it.mime) }, quiet).toApp()

    fun image(n: HopNode, hash: String): ByteArray? = n.image(hash)
    fun fetchImage(n: HopNode, hash: String) = n.fetchImage(hash)
    fun setImageCacheLimit(n: HopNode, bytes: Long) = n.setImageCacheLimit(bytes.coerceAtLeast(0).toULong())
    fun setNetworkMetered(n: HopNode, metered: Boolean) = n.setNetworkMetered(metered)
    fun setAutoDownloadNetwork(n: HopNode, on: Boolean) = n.setAutoDownloadNetwork(on)

    fun storageUsage(n: HopNode): StorageUsage = n.storageUsage().let {
        StorageUsage(it.feedsBytes.toLong(), it.imagesBytes.toLong(), it.ownImagesBytes.toLong(), it.limitBytes.toLong())
    }

    // ---- replies and notifications ----------------------------------------------

    fun replySummary(n: HopNode, id: String): ReplySummary = n.replySummary(id).let { s ->
        ReplySummary(s.count.toInt(), s.recentAuthors.map { it.toApp() }, s.lastTs)
    }

    fun notificationsGrouped(n: HopNode, limit: Int): List<NotificationGroup> =
        n.notificationsGrouped(limit.coerceAtLeast(0).toUInt()).map { it.toApp() }

    private fun CoreGroupedNotification.toApp() = NotificationGroup(
        id = id,
        kind = kind(kind),
        priority = priority.toApp(),
        actors = actors.map { it.toApp() },
        actorCount = actorCount.toInt(),
        post = post?.toApp(),
        ts = ts,
        read = read,
    )

    // ---- groups ---------------------------------------------------------------------

    private fun CoreGroup.toApp() = Group(
        id = id,
        name = name,
        members = members.map { it.toApp() },
        admin = admin,
        lastText = lastText,
        lastTs = lastTs,
        unread = unread.toInt(),
        iAmMember = iAmMember,
        admins = admins,
        myRole = when (myRole) {
            uniffi.hop.GroupRole.OWNER -> social.hop.data.model.GroupRole.Owner
            uniffi.hop.GroupRole.ADMIN -> social.hop.data.model.GroupRole.Admin
            uniffi.hop.GroupRole.MEMBER -> social.hop.data.model.GroupRole.Member
            uniffi.hop.GroupRole.NONE -> social.hop.data.model.GroupRole.None
        },
        description = description,
        photo = photo?.let { social.hop.data.model.GroupPhoto(it.hash, it.preview, it.width.toInt(), it.height.toInt()) },
        settings = social.hop.data.model.GroupSettings(settings.membersCanAdd, settings.membersCanEdit, settings.adminsOnlySend),
        canSend = canSend,
        canAdd = canAdd,
        canEdit = canEdit,
        uses06 = uses06,
        addedBy = addedBy?.toApp(),
        exit = when (exit) {
            null -> null
            uniffi.hop.GroupExitKind.LEFT -> social.hop.data.model.GroupExit.Left
            uniffi.hop.GroupExitKind.REMOVED -> social.hop.data.model.GroupExit.Removed
            uniffi.hop.GroupExitKind.OUT -> social.hop.data.model.GroupExit.Out
        },
        removedBy = removedBy?.toApp(),
    )

    private fun CoreGroupMessage.toApp() = GroupMessage(
        id = id,
        author = author.toApp(),
        fromMe = fromMe,
        text = text,
        event = event,
        ts = ts,
    )

    fun createGroup(n: HopNode, name: String, members: List<FeedId>): Group = n.createGroup(name, members).toApp()
    fun groupAdd(n: HopNode, groupId: String, members: List<FeedId>) = n.groupAdd(groupId, members)
    fun groupRemove(n: HopNode, groupId: String, members: List<FeedId>) = n.groupRemove(groupId, members)
    fun groupRename(n: HopNode, groupId: String, name: String) = n.groupRename(groupId, name)
    fun leaveGroup(n: HopNode, groupId: String) = n.leaveGroup(groupId)
    fun deleteGroupChat(n: HopNode, groupId: String) = n.deleteGroupChat(groupId)
    fun groups(n: HopNode): List<Group> = n.groups().map { it.toApp() }
    fun groupMessages(n: HopNode, groupId: String, limit: Int): List<GroupMessage> =
        n.groupMessages(groupId, limit.coerceAtLeast(0).toUInt()).map { it.toApp() }
    fun sendGroupMessage(n: HopNode, groupId: String, text: String): GroupMessage = n.sendGroupMessage(groupId, text).toApp()

    // 0.6: group roles, info and settings
    fun groupPromote(n: HopNode, groupId: String, members: List<FeedId>) = n.groupPromote(groupId, members)
    fun groupDemote(n: HopNode, groupId: String, members: List<FeedId>) = n.groupDemote(groupId, members)
    fun groupTransferOwnership(n: HopNode, groupId: String, to: FeedId) = n.groupTransferOwnership(groupId, to)
    fun groupSetDescription(n: HopNode, groupId: String, description: String) = n.groupSetDescription(groupId, description)
    fun groupSetPhoto(n: HopNode, groupId: String, photo: social.hop.data.model.ChatMediaInput?) = n.groupSetPhoto(
        groupId,
        photo?.let {
            uniffi.hop.ChatMediaInput(
                kind = it.kind.toUByte(),
                data = it.data,
                mime = it.mime,
                width = it.width.toUShort(),
                height = it.height.toUShort(),
                durationMs = it.durationMs.toUInt(),
                preview = it.preview,
            )
        },
    )
    fun groupSetSettings(n: HopNode, groupId: String, s: social.hop.data.model.GroupSettings) =
        n.groupSetSettings(groupId, uniffi.hop.GroupSettingsView(s.membersCanAdd, s.membersCanEdit, s.adminsOnlySend))

    // ---- calls ----------------------------------------------------------------------

    fun callStart(n: HopNode, feed: FeedId, video: Boolean, session: String?): String =
        if (session == null) n.callStart(feed, video) else n.callStartSession(feed, video, session)
    fun callAccept(n: HopNode, callId: String, video: Boolean) = n.callAccept(callId, video)
    fun callDecline(n: HopNode, callId: String) = n.callDecline(callId)
    fun callEnd(n: HopNode, callId: String) = n.callEnd(callId)
    fun callSetMuted(n: HopNode, callId: String, muted: Boolean) = n.callSetMuted(callId, muted)
    fun callSetCamera(n: HopNode, callId: String, on: Boolean) = n.callSetCamera(callId, on)

    fun callStats(n: HopNode, callId: String): CallStats = n.callStats(callId).let {
        CallStats(
            rttMs = it.rttMs.toInt(),
            lossPct = it.lossPct.toFloat(),
            jitterMs = it.jitterMs.toInt(),
            audioKbps = it.audioKbps.toInt(),
            videoKbps = it.videoKbps.toInt(),
            direct = it.direct,
        )
    }

    // calls: group-call presence (0.4)
    fun callProbeGroup(n: HopNode, groupId: String): social.hop.data.model.LiveGroupCall? =
        n.callProbeGroup(groupId)?.let { social.hop.data.model.LiveGroupCall(it.session, it.video, it.participants) }

    fun callSendAudio(n: HopNode, callId: String, pcm: ShortArray) = n.callSendAudio(callId, pcm.asList())
    fun callSendVideo(n: HopNode, callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) =
        n.callSendVideo(callId, frame, keyframe, tsUs)
    fun callRequestKeyframe(n: HopNode, callId: String) = n.callRequestKeyframe(callId)

    /** Installs one core listener that forwards to whichever app listener is current. */
    fun setCallMediaListener(n: HopNode, listener: () -> CallMediaListener?) {
        n.setCallMediaListener(
            object : CoreMediaListener {
                override fun onAudio(callId: String, pcm: List<Short>) {
                    listener()?.onAudio(callId, pcm.toShortArray())
                }

                override fun onVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) {
                    listener()?.onVideo(callId, frame, keyframe, tsUs)
                }

                override fun onBitrateHint(callId: String, kbps: UInt) {
                    listener()?.onBitrateHint(callId, kbps.toInt())
                }

                override fun onKeyframeRequest(callId: String) {
                    listener()?.onKeyframeRequest(callId)
                }
            },
        )
    }
}
