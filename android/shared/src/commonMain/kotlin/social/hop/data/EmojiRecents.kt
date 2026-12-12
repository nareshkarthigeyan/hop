package social.hop.data

import social.hop.platform.PlatformContext
import social.hop.platform.keyValues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** chat: the emoji I reacted with most recently (newest first), kept on this phone only. */
interface EmojiRecents {
    val recent: StateFlow<List<String>>
    fun used(emoji: String)

    companion object {
        const val MAX = 24

        /** [list] with [emoji] moved (or added) to the front, at most [max] long. */
        fun push(list: List<String>, emoji: String, max: Int = MAX): List<String> {
            if (emoji.isBlank()) return list
            return (listOf(emoji) + list.filter { it != emoji }).take(max)
        }

        /** Stored form: one emoji per line (an emoji never contains a newline). */
        fun encode(list: List<String>): String = list.joinToString("\n")
        fun decode(s: String?): List<String> = s.orEmpty().split('\n').filter { it.isNotBlank() }.take(MAX)
    }
}

class MemoryEmojiRecents(initial: List<String> = emptyList()) : EmojiRecents {
    private val _recent = MutableStateFlow(initial)
    override val recent: StateFlow<List<String>> = _recent.asStateFlow()
    override fun used(emoji: String) {
        _recent.value = EmojiRecents.push(_recent.value, emoji)
    }
}

class SharedPrefsEmojiRecents(context: PlatformContext) : EmojiRecents {
    private val sp = context.keyValues("hop_emoji")
    private val _recent = MutableStateFlow(EmojiRecents.decode(sp.getString(KEY, null)))
    override val recent: StateFlow<List<String>> = _recent.asStateFlow()

    override fun used(emoji: String) {
        val next = EmojiRecents.push(_recent.value, emoji)
        _recent.value = next
        sp.edit().putString(KEY, EmojiRecents.encode(next)).apply()
    }

    private companion object {
        const val KEY = "recent"
    }
}
