package social.hop.ui.compose

import social.hop.data.model.Profile

/** The `@word` the cursor is currently inside, while the person is still typing it. */
data class ActiveMention(
    /** Index of the `@`. */
    val start: Int,
    /** What has been typed after the `@`, possibly empty. */
    val query: String,
)

/** Pure logic for tagging people in the composer: find the token, rank people, insert a handle. */
object MentionSuggest {
    const val MAX_SUGGESTIONS = 5

    private fun isHandleChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '.'

    /**
     * The mention being typed at [cursor], or null. The `@` must start the text or follow
     * whitespace, so an email address such as `me@example.com` is not a mention.
     */
    fun active(text: String, cursor: Int): ActiveMention? {
        val end = cursor.coerceIn(0, text.length)
        var i = end
        while (i > 0 && isHandleChar(text[i - 1])) i--
        if (i == 0 || text[i - 1] != '@') return null
        val at = i - 1
        if (at > 0 && !text[at - 1].isWhitespace()) return null
        return ActiveMention(at, text.substring(i, end))
    }

    /**
     * People who match [query] (handle, name or display name), best first: those whose
     * handle or name starts with the query before those that merely contain it, then people
     * the user follows, then the rest. [first] (the author being replied to) leads the list.
     */
    fun rank(people: List<Profile>, query: String, first: String? = null, limit: Int = MAX_SUGGESTIONS): List<Profile> {
        val q = query.lowercase()
        fun names(p: Profile) = listOf(p.handle, p.name, p.generatedName).map { it.lowercase() }
        return people
            .filter { !it.isMe && !it.blocked }
            .distinctBy { it.feed }
            .mapNotNull { p ->
                val n = names(p)
                val score = when {
                    q.isEmpty() -> 2
                    n.any { it.startsWith(q) } || n.any { name -> name.split(' ').any { it.startsWith(q) } } -> 2
                    n.any { it.contains(q) } -> 1
                    else -> return@mapNotNull null
                }
                p to score
            }
            .sortedWith(
                compareByDescending<Pair<Profile, Int>> { it.first.feed == first }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.iFollow }
                    .thenByDescending { it.first.followsMe }
                    .thenBy { it.first.name.lowercase() },
            )
            .take(limit)
            .map { it.first }
    }

    /** The text and cursor after the chosen person replaces the token: `@handle` plus a space. */
    fun insert(text: String, mention: ActiveMention, cursor: Int, handle: String): Pair<String, Int> {
        val end = cursor.coerceIn(mention.start, text.length)
        val tail = text.substring(end)
        val token = "@$handle"
        val spacer = if (tail.startsWith(" ") || tail.startsWith("\n")) "" else " "
        val out = text.substring(0, mention.start) + token + spacer + tail
        return out to mention.start + token.length + spacer.length + (if (spacer.isEmpty() && tail.isNotEmpty()) 1 else 0)
    }
}
