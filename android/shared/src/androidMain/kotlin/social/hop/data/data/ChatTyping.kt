package social.hop.data

/**
 * chat: the typing indicator's timing, kept pure so it can be tested.
 *
 * Sending: one signal at most every [SEND_EVERY_MS] while the text changes ([TypingThrottle]).
 * Showing: someone is "typing…" until [SHOW_FOR_MS] pass without another signal from them, or a
 * new message of theirs arrives ([TypingTracker]).
 */
object ChatTyping {
    const val SEND_EVERY_MS = 3_000L
    const val SHOW_FOR_MS = 6_000L

    /**
     * The line for the people typing, by name, or null when nobody is. A private chat says only
     * "typing…"; a group names them: "Aria is typing…", "Aria and Ben are typing…",
     * "3 people are typing…".
     */
    fun label(names: List<String>, group: Boolean): String? = when {
        names.isEmpty() -> null
        !group -> "typing…"
        names.size == 1 -> "${names[0]} is typing…"
        names.size == 2 -> "${names[0]} and ${names[1]} are typing…"
        else -> "${names.size} people are typing…"
    }
}

/** When to tell the chat I'm typing: on a change to the text, at most every [ChatTyping.SEND_EVERY_MS]. */
class TypingThrottle(private val every: Long = ChatTyping.SEND_EVERY_MS) {
    private var last = Long.MIN_VALUE / 2
    private var text = ""

    /** The draft is now [draft]: true when a typing signal should go out now. */
    fun onDraft(draft: String, now: Long): Boolean {
        val changed = draft != text
        text = draft
        if (!changed || draft.isBlank() || now - last < every) return false
        last = now
        return true
    }

    /** The message went out (or the draft was cleared): the next keystroke may signal at once. */
    fun reset() {
        last = Long.MIN_VALUE / 2
        text = ""
    }
}

/** Who is typing in one chat, and until when. */
class TypingTracker(private val showFor: Long = ChatTyping.SHOW_FOR_MS) {
    private data class Entry(val until: Long, val newestAtStart: String?)

    private val typing = LinkedHashMap<String, Entry>()

    /** [from] says they're typing; [newest] is the id of their newest message on screen now. */
    fun onTyping(from: String, now: Long, newest: String?) {
        val prior = typing[from]
        typing.remove(from)
        // Keep the message they were answering from the first signal, so their reply clears it.
        typing[from] = Entry(now + showFor, prior?.newestAtStart ?: newest)
    }

    /** The chat reloaded; [newestByAuthor]: each author's newest message id. Someone who sent a message stops typing. */
    fun onItems(newestByAuthor: Map<String, String>) {
        typing.entries.removeAll { (feed, e) -> newestByAuthor[feed] != null && newestByAuthor[feed] != e.newestAtStart }
    }

    /** People typing at [now], first to start first; lapsed ones are dropped. */
    fun active(now: Long): List<String> {
        typing.entries.removeAll { it.value.until <= now }
        return typing.keys.toList()
    }

    /** When the next person stops showing as typing, or null when nobody is. */
    fun nextExpiry(): Long? = typing.values.minOfOrNull { it.until }

    fun clear() = typing.clear()
}
