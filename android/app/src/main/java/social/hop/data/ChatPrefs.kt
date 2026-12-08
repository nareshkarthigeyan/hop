package social.hop.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Per-chat choices kept on this phone only: muted chats (no notifications) and pinned chats (top of the list). */
interface ChatPrefs {
    val muted: StateFlow<Set<String>>
    val pinned: StateFlow<Set<String>>
    fun setMuted(chat: String, on: Boolean)
    fun setPinned(chat: String, on: Boolean)
    fun isMuted(chat: String): Boolean = chat in muted.value
}

class MemoryChatPrefs : ChatPrefs {
    private val _muted = MutableStateFlow<Set<String>>(emptySet())
    private val _pinned = MutableStateFlow<Set<String>>(emptySet())
    override val muted: StateFlow<Set<String>> = _muted.asStateFlow()
    override val pinned: StateFlow<Set<String>> = _pinned.asStateFlow()
    override fun setMuted(chat: String, on: Boolean) = _muted.update { if (on) it + chat else it - chat }
    override fun setPinned(chat: String, on: Boolean) = _pinned.update { if (on) it + chat else it - chat }
}

private val Context.chatPrefsStore: DataStore<Preferences> by preferencesDataStore(name = "hop_chats")

class DataStoreChatPrefs(private val context: Context, private val scope: CoroutineScope) : ChatPrefs {
    private val mutedKey = stringSetPreferencesKey("muted")
    private val pinnedKey = stringSetPreferencesKey("pinned")
    private val _muted = MutableStateFlow<Set<String>>(emptySet())
    private val _pinned = MutableStateFlow<Set<String>>(emptySet())
    override val muted: StateFlow<Set<String>> = _muted.asStateFlow()
    override val pinned: StateFlow<Set<String>> = _pinned.asStateFlow()

    init {
        scope.launch {
            val p = runCatching { context.chatPrefsStore.data.first() }.getOrNull() ?: return@launch
            _muted.update { it + p[mutedKey].orEmpty() }
            _pinned.update { it + p[pinnedKey].orEmpty() }
        }
    }

    override fun setMuted(chat: String, on: Boolean) {
        _muted.update { if (on) it + chat else it - chat }
        save(mutedKey, _muted.value)
    }

    override fun setPinned(chat: String, on: Boolean) {
        _pinned.update { if (on) it + chat else it - chat }
        save(pinnedKey, _pinned.value)
    }

    private fun save(key: Preferences.Key<Set<String>>, value: Set<String>) {
        scope.launch { runCatching { context.chatPrefsStore.edit { it[key] = value } } }
    }
}
