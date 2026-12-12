package social.hop.data

import social.hop.platform.PlatformContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import social.hop.platform.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Replies the user has already seen in the feed, so they load folded into their
 * parent next time. Kept on this phone only; capped at the most recent [CAP] ids.
 */
interface SeenStore {
    val seen: StateFlow<Set<String>>
    /** True once the stored set has been read (before that, nothing is folded or unfolded by mistake). */
    val loaded: StateFlow<Boolean>
    fun markSeen(ids: Collection<String>)

    companion object {
        const val CAP = 4000
    }
}

class MemorySeenStore(initial: Set<String> = emptySet()) : SeenStore {
    private val _seen = MutableStateFlow(initial)
    override val seen: StateFlow<Set<String>> = _seen.asStateFlow()
    override val loaded: StateFlow<Boolean> = MutableStateFlow(true)
    override fun markSeen(ids: Collection<String>) = _seen.update { it + ids }
}

private val PlatformContext.seenStore: DataStore<Preferences> get() = preferencesDataStore("hop_seen")

class DataStoreSeenStore(private val context: PlatformContext, private val scope: CoroutineScope) : SeenStore {
    private val key = stringPreferencesKey("seen_replies")
    private val order = ArrayDeque<String>()
    private val _seen = MutableStateFlow<Set<String>>(emptySet())
    override val seen: StateFlow<Set<String>> = _seen.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    init {
        scope.launch {
            val stored = runCatching { context.seenStore.data.first()[key] }.getOrNull().orEmpty()
            val ids = stored.split('\n').filter { it.isNotEmpty() }
            synchronized(order) { order.addAll(ids) }
            _seen.update { it + ids }
            _loaded.value = true
        }
    }

    override fun markSeen(ids: Collection<String>) {
        val fresh = ids.filter { it !in _seen.value }
        if (fresh.isEmpty()) return
        _seen.update { it + fresh }
        val snapshot = synchronized(order) {
            order.addAll(fresh)
            while (order.size > SeenStore.CAP) order.removeFirst()
            order.joinToString("\n")
        }
        scope.launch { runCatching { context.seenStore.edit { it[key] = snapshot } } }
    }
}
