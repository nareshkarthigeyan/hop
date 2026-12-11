package social.hop.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.data.model.KarmaBrief
import social.hop.data.model.KarmaChanged
import social.hop.data.model.KarmaTier

/**
 * Karma totals for whatever is on screen. Rows [observe] a feed; the feeds asked for
 * within one frame or so are loaded together with one `karmaMany` call (the core
 * caches totals until new messages arrive). When the timeline changes, the feeds
 * still observed are reloaded, at most every [refreshEveryMs]; the rest are
 * forgotten and reloaded when next shown.
 *
 * [tierUps] fires when my karma crosses into a higher tier (from the core's
 * `KarmaChanged` event).
 */
class KarmaRepository(
    private val backend: HopBackend,
    private val scope: CoroutineScope,
    private val batchDelayMs: Long = 40,
    private val refreshEveryMs: Long = 2_000,
) {
    private val _totals = MutableStateFlow<Map<FeedId, KarmaBrief>>(emptyMap())
    val totals: StateFlow<Map<FeedId, KarmaBrief>> = _totals.asStateFlow()

    private val _tierUps = MutableSharedFlow<KarmaTier>(extraBufferCapacity = 4)
    val tierUps: SharedFlow<KarmaTier> = _tierUps.asSharedFlow()

    /** Bumped whenever my karma changes, so an open sheet reloads the details. */
    private val _mineVersion = MutableStateFlow(0)
    val mineVersion: StateFlow<Int> = _mineVersion.asStateFlow()

    private val requests = Channel<FeedId>(Channel.UNLIMITED)
    private val refreshes = Channel<Unit>(Channel.CONFLATED)
    private val watchers = HashMap<FeedId, Int>()
    private var myFeed: FeedId? = null

    fun start() {
        scope.launch {
            while (true) {
                val first = requests.receive()
                delay(batchDelayMs)
                val batch = LinkedHashSet<FeedId>().apply { add(first) }
                while (true) batch += requests.tryReceive().getOrNull() ?: break
                load(batch.filter { it !in _totals.value })
            }
        }
        scope.launch {
            while (true) {
                refreshes.receive()
                val watched = synchronized(watchers) { watchers.keys.toList() }
                load(watched, keep = watched.toSet())
                delay(refreshEveryMs)
            }
        }
        scope.launch {
            backend.events.collect { e ->
                when (e) {
                    is KarmaChanged -> onMine(e)
                    HopEvent.TimelineChanged, is HopEvent.ProfilesChanged -> refreshes.trySend(Unit)
                    else -> Unit
                }
            }
        }
    }

    /** The feed's total (null until loaded). Keeps it fresh while collected. */
    fun observe(feed: FeedId): Flow<KarmaBrief?> = _totals
        .map { it[feed] }
        .distinctUntilChanged()
        .onStart {
            synchronized(watchers) { watchers[feed] = (watchers[feed] ?: 0) + 1 }
            if (feed !in _totals.value) requests.trySend(feed)
        }
        .onCompletion {
            synchronized(watchers) {
                val n = (watchers[feed] ?: 1) - 1
                if (n <= 0) watchers.remove(feed) else watchers[feed] = n
            }
        }

    /** The total already loaded for [feed], if any (a row's first frame, before collecting). */
    fun peek(feed: FeedId): KarmaBrief? = _totals.value[feed]

    /** Remembers which feed is mine (its changes come as events). */
    fun setMe(feed: FeedId) {
        myFeed = feed
    }

    private fun onMine(e: KarmaChanged) {
        myFeed?.let { me -> _totals.update { it + (me to KarmaBrief(me, e.total, e.tier)) } }
        _mineVersion.update { it + 1 }
        if (e.tierUp) _tierUps.tryEmit(e.tier)
    }

    /** Loads [feeds]. With [keep], everything else except those and mine is forgotten. */
    private suspend fun load(feeds: List<FeedId>, keep: Set<FeedId>? = null) {
        if (feeds.isEmpty() && keep == null) return
        val loaded = HashMap<FeedId, KarmaBrief>()
        for (chunk in feeds.chunked(CHUNK)) {
            runCatching { backend.karmaMany(chunk) }.getOrNull()?.forEach { loaded[it.feed] = it }
        }
        _totals.update { old ->
            if (keep != null) {
                // What is off screen goes stale: forget it, so it reloads when shown again.
                old.filterKeys { it == myFeed || it in keep } + loaded
            } else {
                old + loaded
            }
        }
    }

    companion object {
        const val CHUNK = 200
    }
}
