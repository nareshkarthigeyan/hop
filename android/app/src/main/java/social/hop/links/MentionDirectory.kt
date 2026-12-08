package social.hop.links

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.HopBackend
import social.hop.data.model.HopEvent

/**
 * handle → display name for the people this phone knows, so mentions read
 * "@Display Name". Rows ask for the handles in their text; the asks are
 * gathered for a moment and looked up in one batch ([HopBackend.profilesByHandle]).
 * Answers (and misses) are remembered for a while, and a profile change
 * refreshes them.
 */
class MentionDirectory(
    private val backend: HopBackend,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _names = MutableStateFlow<Map<String, String>>(emptyMap())

    /** handle (without `@`) → display name. */
    val names: StateFlow<Map<String, String>> = _names.asStateFlow()

    private val lock = Any()
    private val asked = HashMap<String, Long>()
    private val pending = LinkedHashSet<String>()
    private val feeds = HashMap<String, String>() // feed → handle, to refresh on profile changes
    private var scheduled = false

    fun start() {
        scope.launch {
            backend.events.collect { e ->
                if (e is HopEvent.ProfilesChanged) {
                    val stale = synchronized(lock) { e.feeds.mapNotNull { feeds[it] }.onEach { asked.remove(it) } }
                    if (stale.isNotEmpty()) request(stale)
                }
            }
        }
    }

    /** Looks up any of [handles] not known (or asked about) recently. */
    fun request(handles: Collection<String>) {
        if (handles.isEmpty()) return
        val now = clock()
        val launch = synchronized(lock) {
            for (h in handles) {
                val at = asked[h]
                if (at == null || now - at > TTL_MS) {
                    asked[h] = now
                    pending += h
                }
            }
            (pending.isNotEmpty() && !scheduled).also { if (it) scheduled = true }
        }
        if (launch) runBatch()
    }

    private fun runBatch() {
        scope.launch {
            delay(BATCH_DELAY_MS)
            val batch = synchronized(lock) { pending.take(BATCH_MAX).also { pending.removeAll(it.toSet()) } }
            val found = runCatching { backend.profilesByHandle(batch) }.getOrDefault(emptyMap())
            if (found.isNotEmpty()) {
                synchronized(lock) { found.values.forEach { feeds[it.feed] = it.handle } }
                _names.update { it + found.mapValues { (_, p) -> p.name } }
            }
            val again = synchronized(lock) { pending.isNotEmpty().also { scheduled = it } }
            if (again) runBatch()
        }
    }

    companion object {
        const val TTL_MS = 10 * 60 * 1000L
        const val BATCH_DELAY_MS = 60L
        const val BATCH_MAX = 64
    }
}
