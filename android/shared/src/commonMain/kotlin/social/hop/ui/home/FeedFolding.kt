package social.hop.ui.home

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay
import social.hop.data.model.MsgId
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.QuotedPost

/** One row of a folding feed. */
sealed interface FeedItem {
    val key: String

    data class Single(val post: Post) : FeedItem {
        override val key: String get() = post.rowKey
    }

    /**
     * A post with replies gathered under it. [parentPost] is set when the parent is
     * itself in the feed (drawn in full); otherwise [parent] is drawn compactly.
     * [fresh] replies are new to the user and shown expanded; [folded] ones have
     * been seen and live in the summary row.
     */
    data class Thread(
        val parentId: MsgId,
        val parent: QuotedPost,
        val parentPost: Post?,
        val fresh: List<Post>,
        val folded: List<Post>,
    ) : FeedItem {
        override val key: String get() = "thread-$parentId"
        val replies: List<Post> get() = (fresh + folded).sortedBy { it.ts }
    }
}

/** Pure folding rules (unit-tested). */
object FeedFolding {
    /** How long a new reply stays expanded on screen before it folds into its parent. */
    const val FOLD_DELAY_MS = 6_000L

    /**
     * Groups replies (whose parent is known) under their parent. The group takes the
     * position of its newest member, and a parent that is also in the feed is drawn
     * once, inside the group. Reposts are never folded.
     */
    fun build(posts: List<Post>, seen: Set<String>): List<FeedItem> {
        val foldable = posts.filter { it.repostedBy == null && it.replyTo != null && it.parent != null && it.text != null }
        val byParent = foldable.groupBy { it.replyTo!! }
        // A parent that is in the list is drawn as the group's head.
        val heads = posts.filter { it.repostedBy == null && it.id in byParent }.associateBy { it.id }
        val consumed = HashSet<String>()
        val out = ArrayList<FeedItem>()
        for (p in posts) {
            if (p.rowKey in consumed) continue
            val parentId = when {
                p.repostedBy == null && p.id in byParent -> p.id
                p in foldable -> p.replyTo!!
                else -> null
            }
            if (parentId == null) {
                out += FeedItem.Single(p)
                consumed += p.rowKey
                continue
            }
            val replies = byParent.getValue(parentId).filter { it.rowKey !in consumed }
            val head = heads[parentId]?.takeIf { it.rowKey !in consumed }
            replies.forEach { consumed += it.rowKey }
            head?.let { consumed += it.rowKey }
            val parent = head?.let { QuotedPost(it.id, it.author, it.text, it.ts) } ?: replies.first().parent!!
            if (replies.isEmpty()) {
                out += FeedItem.Single(head ?: p)
                continue
            }
            val (fresh, folded) = replies.sortedBy { it.ts }.partition { it.id !in seen }
            out += FeedItem.Thread(parentId, parent, head, fresh, folded)
        }
        return out
    }

    /** "Maya replied", "Maya and Theo replied", "Maya and 2 others replied". */
    fun summaryText(people: List<Profile>): String {
        val names = people.distinctBy { it.feed }.map { it.name.substringBefore(' ') }
        return when (names.size) {
            0 -> "Replies"
            1 -> "${names[0]} replied"
            2 -> "${names[0]} and ${names[1]} replied"
            else -> "${names[0]} and ${names.size - 1} others replied"
        }
    }

    /** Most recent repliers first, distinct, at most [max]. */
    fun recentRepliers(replies: List<Post>, max: Int = 3): List<Profile> =
        replies.sortedByDescending { it.ts }.map { it.author }.distinctBy { it.feed }.take(max)

    /**
     * Suspends until [visible] has stayed true for [delayMs] without interruption.
     * Scrolling a reply off screen restarts its clock.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitSeen(visible: Flow<Boolean>, delayMs: Long = FOLD_DELAY_MS) {
        visible.distinctUntilChanged().transformLatest { v ->
            if (v) {
                delay(delayMs)
                emit(Unit)
            }
        }.first()
    }
}
