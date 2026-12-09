package social.hop.data.feed

import java.util.Locale
import social.hop.data.model.ChatMessage
import social.hop.data.model.Conversation
import social.hop.data.model.FeedId
import social.hop.data.model.Notification
import social.hop.data.model.NotificationGroup
import social.hop.data.model.Post
import social.hop.data.model.SearchResults
import social.hop.data.model.Thread

/** Muted words and phrases: case-insensitive, whole words. */
object MutedWords {
    fun normalize(word: String): String = word.trim().replace(Regex("\\s+"), " ")

    /** The first muted word or phrase in [text], or null. */
    fun firstMatch(text: String?, words: List<String>): String? {
        if (text.isNullOrEmpty() || words.isEmpty()) return null
        val hay = text.lowercase(Locale.ROOT)
        return words.firstOrNull { matches(hay, it.lowercase(Locale.ROOT)) }
    }

    private fun matches(hay: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        // Scripts written without spaces between words match anywhere.
        if (needle.any { unspaced(it) }) return hay.contains(needle)
        var from = 0
        while (true) {
            val i = hay.indexOf(needle, from)
            if (i < 0) return false
            val end = i + needle.length
            val before = hay.getOrNull(i - 1)
            val after = hay.getOrNull(end)
            // "#word" and "@word" also match "word"; "word" does not match "words" or "sword".
            if (!wordChar(before, needle.first()) && !wordChar(after, needle.last())) return true
            from = i + 1
        }
    }

    private fun wordChar(c: Char?, edge: Char): Boolean =
        c != null && (c.isLetterOrDigit() || c == '_') && (edge.isLetterOrDigit() || edge == '_')

    private fun unspaced(c: Char): Boolean = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR -> true
        else -> false
    }
}

/**
 * Local moderation: what blocked accounts and muted words hide. Pure, so the
 * rules are tested directly; [social.hop.data.feed.FilteredBackend] applies
 * them to everything the UI reads.
 */
class Moderation(private val blocked: Set<FeedId>, private val muted: List<String>, private val hideDeleted: Boolean = false) {
    constructor(state: FeedLocalState) : this(state.blocked, state.mutedWords, !state.showDeleted)

    val isEmpty: Boolean get() = blocked.isEmpty() && muted.isEmpty() && !hideDeleted

    fun isBlocked(feed: FeedId) = feed in blocked

    /** Why [post] is hidden, or null if it shows. Your own posts are never hidden. */
    fun hides(post: Post): Boolean {
        // Deleted posts go entirely (yours too), unless Settings → Show deleted posts is on.
        if (hideDeleted && post.deleted) return true
        if (post.author.isMe) return false
        if (post.author.feed in blocked) return true
        if (post.repostedBy?.let { it.feed in blocked } == true) return true
        if (post.quote?.author?.feed in blocked) return true
        val text = post.poll?.let { p -> (listOf(p.question) + p.options).joinToString("\n") } ?: post.text
        return MutedWords.firstMatch(text, muted) != null || MutedWords.firstMatch(post.quote?.text, muted) != null
    }

    fun posts(list: List<Post>): List<Post> = if (isEmpty) list else list.filterNot(::hides)

    /** Keeps the thread's own post; hides blocked or muted ancestors and replies. */
    fun thread(t: Thread): Thread = if (isEmpty) t else t.copy(ancestors = posts(t.ancestors), replies = posts(t.replies))

    fun search(r: SearchResults): SearchResults =
        if (isEmpty) r else r.copy(people = r.people.filterNot { it.feed in blocked }, posts = posts(r.posts))

    fun notifications(list: List<Notification>): List<Notification> =
        if (isEmpty) list else list.filterNot { it.actor.feed in blocked || it.post?.let(::hides) == true }

    /** Whether quotes and parents of deleted posts are left out rather than shown as "deleted". */
    val hidesDeleted: Boolean get() = hideDeleted

    fun notificationGroups(list: List<NotificationGroup>): List<NotificationGroup> {
        if (isEmpty) return list
        return list.mapNotNull { g ->
            if (g.post?.let(::hides) == true) return@mapNotNull null
            val actors = g.actors.filterNot { it.feed in blocked }
            val removed = g.actors.size - actors.size
            when {
                removed == 0 -> g
                actors.isEmpty() -> null
                else -> g.copy(actors = actors, actorCount = (g.actorCount - removed).coerceAtLeast(actors.size))
            }
        }
    }

    /** DMs from blocked accounts are refused: their conversations disappear. */
    fun conversations(list: List<Conversation>): List<Conversation> =
        if (blocked.isEmpty()) list else list.filterNot { it.peer.feed in blocked }

    fun messages(withFeed: FeedId, list: List<ChatMessage>): List<ChatMessage> =
        if (withFeed in blocked) emptyList() else list
}
