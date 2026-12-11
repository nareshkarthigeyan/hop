package social.hop.data

import social.hop.platform.PlatformContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import social.hop.platform.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Per-chat choices kept on this phone only: muted chats (no notifications), pinned chats (top of
 * the list) and wallpapers; plus the chat-wide default wallpaper and the typing indicator setting.
 */
interface ChatPrefs {
    val muted: StateFlow<Set<String>>
    val pinned: StateFlow<Set<String>>
    fun setMuted(chat: String, on: Boolean)
    fun setPinned(chat: String, on: Boolean)
    fun isMuted(chat: String): Boolean = chat in muted.value

    /** chat: wallpaper ids chosen per chat (a chat not listed uses [defaultWallpaper]). */
    val wallpapers: StateFlow<Map<String, String>>
    /** chat: the wallpaper id for chats without their own ("" = plain). */
    val defaultWallpaper: StateFlow<String>
    /** [id] null: back to the default. */
    fun setWallpaper(chat: String, id: String?)
    fun setDefaultWallpaper(id: String)
    /** The wallpaper id [chat] shows. */
    fun wallpaperOf(chat: String): String = wallpapers.value[chat] ?: defaultWallpaper.value

    /** chat: send (and show) "typing…". On by default. */
    val typing: StateFlow<Boolean>
    fun setTyping(on: Boolean)
}

/** Wallpaper choices as stored: one "chat=id" string each. */
internal object WallpaperCodec {
    fun encode(m: Map<String, String>): Set<String> = m.map { (k, v) -> "$k=$v" }.toSet()
    fun decode(s: Set<String>): Map<String, String> = s.mapNotNull { e ->
        val i = e.lastIndexOf('=')
        if (i <= 0 || i == e.length - 1) null else e.substring(0, i) to e.substring(i + 1)
    }.toMap()
}

class MemoryChatPrefs : ChatPrefs {
    private val _muted = MutableStateFlow<Set<String>>(emptySet())
    private val _pinned = MutableStateFlow<Set<String>>(emptySet())
    private val _wallpapers = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _defaultWallpaper = MutableStateFlow("")
    private val _typing = MutableStateFlow(true)
    override val muted: StateFlow<Set<String>> = _muted.asStateFlow()
    override val pinned: StateFlow<Set<String>> = _pinned.asStateFlow()
    override val wallpapers: StateFlow<Map<String, String>> = _wallpapers.asStateFlow()
    override val defaultWallpaper: StateFlow<String> = _defaultWallpaper.asStateFlow()
    override val typing: StateFlow<Boolean> = _typing.asStateFlow()
    override fun setMuted(chat: String, on: Boolean) = _muted.update { if (on) it + chat else it - chat }
    override fun setPinned(chat: String, on: Boolean) = _pinned.update { if (on) it + chat else it - chat }
    override fun setWallpaper(chat: String, id: String?) = _wallpapers.update { if (id == null) it - chat else it + (chat to id) }
    override fun setDefaultWallpaper(id: String) { _defaultWallpaper.value = id }
    override fun setTyping(on: Boolean) { _typing.value = on }
}

private val PlatformContext.chatPrefsStore: DataStore<Preferences> get() = preferencesDataStore("hop_chats")

class DataStoreChatPrefs(private val context: PlatformContext, private val scope: CoroutineScope) : ChatPrefs {
    private val mutedKey = stringSetPreferencesKey("muted")
    private val pinnedKey = stringSetPreferencesKey("pinned")
    private val wallpapersKey = stringSetPreferencesKey("wallpapers")
    private val defaultWallpaperKey = stringPreferencesKey("wallpaper_default")
    private val typingKey = booleanPreferencesKey("typing")
    private val _muted = MutableStateFlow<Set<String>>(emptySet())
    private val _pinned = MutableStateFlow<Set<String>>(emptySet())
    private val _wallpapers = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _defaultWallpaper = MutableStateFlow("")
    private val _typing = MutableStateFlow(true)
    override val muted: StateFlow<Set<String>> = _muted.asStateFlow()
    override val pinned: StateFlow<Set<String>> = _pinned.asStateFlow()
    override val wallpapers: StateFlow<Map<String, String>> = _wallpapers.asStateFlow()
    override val defaultWallpaper: StateFlow<String> = _defaultWallpaper.asStateFlow()
    override val typing: StateFlow<Boolean> = _typing.asStateFlow()

    init {
        scope.launch {
            val p = runCatching { context.chatPrefsStore.data.first() }.getOrNull() ?: return@launch
            _muted.update { it + p[mutedKey].orEmpty() }
            _pinned.update { it + p[pinnedKey].orEmpty() }
            _wallpapers.update { WallpaperCodec.decode(p[wallpapersKey].orEmpty()) + it }
            p[defaultWallpaperKey]?.let { _defaultWallpaper.value = it }
            p[typingKey]?.let { _typing.value = it }
        }
    }

    override fun setWallpaper(chat: String, id: String?) {
        _wallpapers.update { if (id == null) it - chat else it + (chat to id) }
        save(wallpapersKey, WallpaperCodec.encode(_wallpapers.value))
    }

    override fun setDefaultWallpaper(id: String) {
        _defaultWallpaper.value = id
        scope.launch { runCatching { context.chatPrefsStore.edit { it[defaultWallpaperKey] = id } } }
    }

    override fun setTyping(on: Boolean) {
        _typing.value = on
        scope.launch { runCatching { context.chatPrefsStore.edit { it[typingKey] = on } } }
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
