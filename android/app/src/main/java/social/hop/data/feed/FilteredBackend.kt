package social.hop.data.feed

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import social.hop.data.HopBackend
import social.hop.data.model.ChatMessage
import social.hop.data.model.Conversation
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.data.model.MsgId
import social.hop.data.model.Notification
import social.hop.data.model.NotificationGroup
import social.hop.data.model.Post
import social.hop.data.model.SearchResults
import social.hop.data.model.Thread

/**
 * The backend the UI sees: [inner] with local moderation applied. Posts,
 * replies, notifications and conversations involving accounts blocked on
 * this phone, and posts containing muted words, never reach a screen or a
 * system notification. Everything else passes straight through.
 */
class FilteredBackend(
    /** The real backend (core or demo network). */
    val inner: HopBackend,
    private val local: FeedLocalStore,
) : HopBackend by inner {

    private val moderation: Moderation get() = Moderation(local.state.value)

    /** A change to the block or mute lists refreshes every list on screen. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val events: Flow<HopEvent> = merge(
        inner.events,
        local.state.map { it.blocked to it.mutedWords }.distinctUntilChanged().drop(1).flatMapConcat {
            flowOf(HopEvent.TimelineChanged, HopEvent.NotificationsChanged, HopEvent.MessagesChanged(""))
        },
    )

    /**
     * A page of [limit] visible posts: pages that lost rows to filtering are
     * topped up from older pages, so a short page still means the end.
     */
    private suspend fun page(limit: Int, before: Long?, load: suspend (Int, Long?) -> List<Post>): List<Post> {
        val m = moderation
        if (m.isEmpty) return load(limit, before)
        val out = ArrayList<Post>()
        var cursor = before
        repeat(MAX_ROUNDS) {
            val raw = load(limit, cursor)
            out += m.posts(raw)
            if (raw.size < limit || out.size >= limit) return out
            cursor = raw.minOf { it.cursorTs }
        }
        return out
    }

    override suspend fun homeTimeline(limit: Int, beforeTs: Long?) = page(limit, beforeTs, inner::homeTimeline)
    override suspend fun networkTimeline(limit: Int, beforeTs: Long?) = page(limit, beforeTs, inner::networkTimeline)
    override suspend fun friendsTimeline(limit: Int, beforeTs: Long?) = page(limit, beforeTs, inner::friendsTimeline)
    override suspend fun friendRequests() = inner.friendRequests().filter { !local.isBlocked(it.feed) }
    override suspend fun friends(feed: FeedId) = inner.friends(feed).filter { !local.isBlocked(it.feed) }
    override suspend fun postsBy(feed: FeedId, limit: Int, beforeTs: Long?) = page(limit, beforeTs) { l, b -> inner.postsBy(feed, l, b) }
    override suspend fun repliesBy(feed: FeedId, limit: Int, beforeTs: Long?) = page(limit, beforeTs) { l, b -> inner.repliesBy(feed, l, b) }
    override suspend fun likesBy(feed: FeedId, limit: Int, beforeTs: Long?) = page(limit, beforeTs) { l, b -> inner.likesBy(feed, l, b) }

    override suspend fun thread(id: MsgId): Thread = moderation.thread(inner.thread(id))
    override suspend fun search(query: String): SearchResults = moderation.search(inner.search(query))
    override suspend fun profilesByHandle(handles: Collection<String>): Map<String, social.hop.data.model.Profile> = // links
        inner.profilesByHandle(handles).filterValues { !moderation.isBlocked(it.feed) }
    override suspend fun notifications(limit: Int): List<Notification> = moderation.notifications(inner.notifications(limit))
    override suspend fun notificationsGrouped(limit: Int): List<NotificationGroup> =
        moderation.notificationGroups(inner.notificationsGrouped(limit))

    override suspend fun conversations(): List<Conversation> = moderation.conversations(inner.conversations())
    override suspend fun messages(withFeed: FeedId, limit: Int): List<ChatMessage> =
        moderation.messages(withFeed, inner.messages(withFeed, limit))

    /**
     * chat: the core leaves locally blocked accounts out of every chat view itself (thread,
     * inbox line, unread counts, group last message), so a group's inbox line can never show a
     * message its thread hides. The list is memory-only in the core: it is sent before each read.
     */
    private suspend fun hideBlockedInChats() {
        runCatching { inner.setChatHidden(local.state.value.blocked) }
    }

    // chat: the 0.4 chat API hides locally blocked accounts the same way.
    override suspend fun chatMessages(chat: String, limit: Int): List<social.hop.data.model.ChatItem> {
        val m = moderation
        if (m.isBlocked(chat)) return emptyList()
        hideBlockedInChats()
        return inner.chatMessages(chat, limit)
            .filterNot { m.isBlocked(it.author.feed) }
            .map { item -> item.copy(reactions = item.reactions.filterNot { m.isBlocked(it.author.feed) }) }
    }

    override suspend fun chatPreviews(): List<social.hop.data.model.ChatPreview> {
        hideBlockedInChats()
        return moderation.let { m -> inner.chatPreviews().filterNot { m.isBlocked(it.chat) } }
    }

    override suspend fun chatUnreadTotal(exclude: Set<String>): Int {
        hideBlockedInChats()
        return inner.chatUnreadTotal(exclude + local.state.value.blocked)
    }

    override suspend fun groups(): List<social.hop.data.model.Group> {
        hideBlockedInChats()
        return inner.groups()
    }

    companion object {
        const val MAX_ROUNDS = 5
    }
}
