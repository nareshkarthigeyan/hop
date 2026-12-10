package social.hop.data.rust

import social.hop.data.model.CallMediaListener
import social.hop.data.model.CallStats
import social.hop.data.model.FeedId
import social.hop.data.model.Group
import social.hop.data.model.GroupMessage
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.ImageInput
import social.hop.data.model.NotificationGroup
import social.hop.data.model.NotificationKind
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.ReplySummary
import social.hop.data.model.StorageUsage
import uniffi.hop.HopNode
import uniffi.hop.PostView
import uniffi.hop.ProfileView
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.NotificationKind as CoreKind

/**
 * Compiled when the bundled bindings predate the 0.2 API (see app/build.gradle.kts):
 * 0.1 behaviour is unchanged and every 0.2 feature reports that the core is too old.
 * The real mapping lives in src/rust02.
 */
internal object RustV02 {
    const val AVAILABLE = false

    private fun old(): Nothing = throw HopException.Unavailable("This feature needs Hop core 0.2.")

    fun event(e: CoreEvent): HopEvent? = when (e) {
        is CoreEvent.TimelineChanged -> HopEvent.TimelineChanged
        is CoreEvent.NotificationsChanged -> HopEvent.NotificationsChanged
        is CoreEvent.MessagesChanged -> HopEvent.MessagesChanged(e.withFeed)
        is CoreEvent.StatusChanged -> HopEvent.StatusChanged
    }

    fun kind(k: CoreKind): NotificationKind = when (k) {
        CoreKind.LIKE -> NotificationKind.Like
        CoreKind.REPLY -> NotificationKind.Reply
        CoreKind.REPOST -> NotificationKind.Repost
        CoreKind.MENTION -> NotificationKind.Mention
        CoreKind.FOLLOW -> NotificationKind.Follow
        CoreKind.QUOTE -> NotificationKind.Quote
        CoreKind.INVITE_ACCEPTED -> NotificationKind.InviteAccepted
    }

    fun profileExtras(p: Profile, v: ProfileView): Profile = p
    fun postExtras(p: Post, v: PostView): Post = p
    fun quotedExtras(q: social.hop.data.model.QuotedPost, v: uniffi.hop.QuotedPost): social.hop.data.model.QuotedPost = q

    fun setAvatar(n: HopNode, image: ByteArray?): Unit = old()
    fun postWithImages(n: HopNode, text: String, replyTo: String?, quote: String?, images: List<ImageInput>): Post =
        if (images.isEmpty()) n.post(text, replyTo, quote).toApp() else old()
    fun postPhoto(n: HopNode, text: String, images: List<ImageInput>, quiet: Boolean): Post = old()
    fun image(n: HopNode, hash: String): ByteArray? = null
    fun fetchImage(n: HopNode, hash: String): Unit = old()
    fun setImageCacheLimit(n: HopNode, bytes: Long) = Unit
    fun setNetworkMetered(n: HopNode, metered: Boolean) = Unit
    fun setAutoDownloadNetwork(n: HopNode, on: Boolean) = Unit
    fun storageUsage(n: HopNode): StorageUsage = old()
    fun replySummary(n: HopNode, id: String): ReplySummary = old()
    fun notificationsGrouped(n: HopNode, limit: Int): List<NotificationGroup> = old()
    fun createGroup(n: HopNode, name: String, members: List<FeedId>): Group = old()
    fun groupAdd(n: HopNode, groupId: String, members: List<FeedId>): Unit = old()
    fun groupRemove(n: HopNode, groupId: String, members: List<FeedId>): Unit = old()
    fun groupRename(n: HopNode, groupId: String, name: String): Unit = old()
    fun leaveGroup(n: HopNode, groupId: String): Unit = old()
    fun deleteGroupChat(n: HopNode, groupId: String): Unit = old()
    fun groups(n: HopNode): List<Group> = emptyList()
    fun groupMessages(n: HopNode, groupId: String, limit: Int): List<GroupMessage> = old()
    fun sendGroupMessage(n: HopNode, groupId: String, text: String): GroupMessage = old()
    fun groupPromote(n: HopNode, groupId: String, members: List<FeedId>): Unit = old()
    fun groupDemote(n: HopNode, groupId: String, members: List<FeedId>): Unit = old()
    fun groupTransferOwnership(n: HopNode, groupId: String, to: FeedId): Unit = old()
    fun groupSetDescription(n: HopNode, groupId: String, description: String): Unit = old()
    fun groupSetPhoto(n: HopNode, groupId: String, photo: social.hop.data.model.ChatMediaInput?): Unit = old()
    fun groupSetSettings(n: HopNode, groupId: String, s: social.hop.data.model.GroupSettings): Unit = old()
    fun callStart(n: HopNode, feed: FeedId, video: Boolean, session: String?): String = old()
    fun callAccept(n: HopNode, callId: String, video: Boolean): Unit = old()
    fun callDecline(n: HopNode, callId: String): Unit = old()
    fun callEnd(n: HopNode, callId: String): Unit = old()
    fun callSetMuted(n: HopNode, callId: String, muted: Boolean): Unit = old()
    fun callSetCamera(n: HopNode, callId: String, on: Boolean): Unit = old()
    fun callStats(n: HopNode, callId: String): CallStats = old()
    fun callProbeGroup(n: HopNode, groupId: String): social.hop.data.model.LiveGroupCall? = null
    fun callSendAudio(n: HopNode, callId: String, pcm: ShortArray) = Unit
    fun callSendVideo(n: HopNode, callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) = Unit
    fun callRequestKeyframe(n: HopNode, callId: String) = Unit
    fun setCallMediaListener(n: HopNode, listener: () -> CallMediaListener?) = Unit
}
