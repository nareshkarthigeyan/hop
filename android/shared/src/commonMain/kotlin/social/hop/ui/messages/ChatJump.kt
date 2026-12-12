package social.hop.ui.messages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A message to bring into view when its chat next shows (from the info page, a reminder's
 * notification…). The chat takes it once its messages have loaded.
 */
object ChatJump {
    data class Target(val chat: String, val id: String)

    private val _pending = MutableStateFlow<Target?>(null)
    val pending: StateFlow<Target?> = _pending.asStateFlow()

    fun request(chat: String, id: String) {
        _pending.value = Target(chat, id)
    }

    /** The message to show in [chat], if one is waiting; it is cleared. */
    fun take(chat: String): String? {
        val t = _pending.value ?: return null
        if (t.chat != chat) return null
        _pending.compareAndSet(t, null)
        return t.id
    }
}
