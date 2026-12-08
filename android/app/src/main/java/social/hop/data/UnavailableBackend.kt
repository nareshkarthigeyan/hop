package social.hop.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import social.hop.data.model.*
import social.hop.data.model.ChatMessage
import social.hop.data.model.Conversation
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.NodeConfig
import social.hop.data.model.NodeStatus
import social.hop.data.model.Notification
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.SearchResults
import social.hop.data.model.Thread

/** Used when this build carries no native core. Every call explains why it can't work. */
class UnavailableBackend(private val reason: String) : HopBackend {
    override val events: Flow<HopEvent> = emptyFlow()
    private fun no(): Nothing = throw HopException.Unavailable(reason)

    override suspend fun hasIdentity() = false
    override suspend fun createIdentity(config: NodeConfig): Profile = no()
    override suspend fun open(config: NodeConfig): Profile = no()
    override suspend fun restoreIdentity(mnemonic: String, config: NodeConfig): Profile = no()
    override suspend fun start() = Unit
    override suspend fun stop() = Unit
    override suspend fun me(): Profile = no()
    override suspend fun exportMnemonic(): String = no()
    override suspend fun post(text: String, replyTo: String?, quote: String?): Post = no()
    override suspend fun like(id: String) = no()
    override suspend fun unlike(id: String) = no()
    override suspend fun repost(id: String) = no()
    override suspend fun deletePost(id: String) = no()
    override suspend fun follow(feed: String) = no()
    override suspend fun unfollow(feed: String) = no()
    override suspend fun block(feed: String) = no()
    override suspend fun unblock(feed: String) = no()
    override suspend fun setProfile(displayName: String?, bio: String?) = no()
    override suspend fun homeTimeline(limit: Int, beforeTs: Long?): List<Post> = no()
    override suspend fun networkTimeline(limit: Int, beforeTs: Long?): List<Post> = no()
    override suspend fun thread(id: String): Thread = no()
    override suspend fun profile(feed: String): Profile = no()
    override suspend fun postsBy(feed: String, limit: Int, beforeTs: Long?): List<Post> = no()
    override suspend fun repliesBy(feed: String, limit: Int, beforeTs: Long?): List<Post> = no()
    override suspend fun likesBy(feed: String, limit: Int, beforeTs: Long?): List<Post> = no()
    override suspend fun following(feed: String): List<Profile> = no()
    override suspend fun followers(feed: String): List<Profile> = no()
    override suspend fun suggestions(limit: Int): List<Profile> = no()
    override suspend fun search(query: String): SearchResults = no()
    override suspend fun notifications(limit: Int): List<Notification> = no()
    override suspend fun markNotificationsRead() = no()
    override suspend fun conversations(): List<Conversation> = no()
    override suspend fun messages(withFeed: String, limit: Int): List<ChatMessage> = no()
    override suspend fun sendMessage(toFeed: String, text: String): ChatMessage = no()
    override suspend fun createInvite(): String = no()
    override suspend fun acceptInvite(code: String): Profile = no()
    override suspend fun status(): NodeStatus = no()

    override suspend fun setAvatar(image: ByteArray?) = no()
    override suspend fun postWithImages(text: String, replyTo: String?, quote: String?, images: List<ImageInput>): Post = no()
    override suspend fun image(hash: String): ByteArray? = null
    override suspend fun fetchImage(hash: String) = no()
    override suspend fun setImageCacheLimit(bytes: Long) = Unit
    override suspend fun setNetworkMetered(metered: Boolean) = Unit
    override suspend fun setAutoDownloadNetwork(on: Boolean) = Unit
    override suspend fun storageUsage(): StorageUsage = no()
    override suspend fun replySummary(id: String): ReplySummary = no()
    override suspend fun notificationsGrouped(limit: Int): List<NotificationGroup> = no()
    override suspend fun createGroup(name: String, members: List<String>): Group = no()
    override suspend fun groupAdd(groupId: String, members: List<String>) = no()
    override suspend fun groupRemove(groupId: String, members: List<String>) = no()
    override suspend fun groupRename(groupId: String, name: String) = no()
    override suspend fun leaveGroup(groupId: String) = no()
    override suspend fun groups(): List<Group> = no()
    override suspend fun groupMessages(groupId: String, limit: Int): List<GroupMessage> = no()
    override suspend fun sendGroupMessage(groupId: String, text: String): GroupMessage = no()
    override suspend fun callStart(feed: String, video: Boolean, session: String?): String = no()
    override suspend fun callAccept(callId: String, video: Boolean) = no()
    override suspend fun callDecline(callId: String) = no()
    override suspend fun callEnd(callId: String) = no()
    override suspend fun callSetMuted(callId: String, muted: Boolean) = no()
    override suspend fun callSetCamera(callId: String, on: Boolean) = no()
    override suspend fun callStats(callId: String): CallStats = no()
    override fun callSendAudio(callId: String, pcm: ShortArray) = Unit
    override fun callSendVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) = Unit
    override fun callRequestKeyframe(callId: String) = Unit
    override fun setCallMediaListener(listener: CallMediaListener?) = Unit
    // calls
    override suspend fun callProbeGroup(groupId: String): social.hop.data.model.LiveGroupCall? = null
}
