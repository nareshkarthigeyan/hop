package social.hop.ui.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.model.Post

data class PagedState(
    val items: List<Post> = emptyList(),
    /** First load, nothing to show yet. */
    val loading: Boolean = true,
    /** Pull to refresh in progress. */
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val endReached: Boolean = false,
    val error: String? = null,
) {
    val isEmpty: Boolean get() = !loading && error == null && items.isEmpty()

    /**
     * What the list shows below its header. Posts on screen always win: a refresh, a reload or a
     * late first page never swaps them for the loader, the error or the empty state.
     */
    val body: PagedBody get() = when {
        items.isNotEmpty() -> PagedBody.Items
        loading -> PagedBody.Loading
        error != null -> PagedBody.Error
        else -> PagedBody.Empty
    }
}

enum class PagedBody { Loading, Error, Empty, Items }

/**
 * Cursor pagination over a backend timeline (newest first, `beforeTs` cursors).
 * Local edits ([update]) let screens show optimistic likes and reposts.
 */
class PostPager(
    private val scope: CoroutineScope,
    private val pageSize: Int = PAGE_SIZE,
    private val load: suspend (limit: Int, beforeTs: Long?) -> List<Post>,
) {
    private val _state = MutableStateFlow(PagedState())
    val state: StateFlow<PagedState> = _state.asStateFlow()
    /** The first page or a pull to refresh. */
    private var job: Job? = null
    /** A silent re-read and a next page: tracked so a reset can cancel them before they land. */
    private var silentJob: Job? = null
    private var moreJob: Job? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        job = scope.launch {
            loadCatching { load(pageSize, null) }
                .onSuccess { items -> _state.value = PagedState(items = items, loading = false, endReached = items.size < pageSize) }
                .onFailure { e -> _state.value = PagedState(loading = false, error = e.friendly()) }
        }
    }

    /** Drops what is shown and loads again from the top (say, with a new filter). */
    fun retry() {
        // Loads still running (with an old filter) must not land after this one.
        cancelAll()
        started = false
        _state.value = PagedState()
        start()
    }

    /**
     * Pull to refresh. Keeps the indicator up long enough to be read as a gesture result, and no
     * longer than [maxIndicatorMs]: a load stuck behind a busy store must not leave the list
     * "refreshing" (which ignores further pulls) for good. The load itself still lands when done.
     */
    fun refresh(minDurationMs: Long = 650, maxIndicatorMs: Long = MAX_INDICATOR_MS) {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true, loadingMore = false) }
        cancelAll()
        started = true
        val load = scope.launch {
            val t0 = System.currentTimeMillis()
            val result = loadCatching { load(pageSize, null) }
            val left = minDurationMs - (System.currentTimeMillis() - t0)
            if (left > 0) delay(left)
            result
                .onSuccess { items -> _state.value = PagedState(items = items, loading = false, endReached = items.size < pageSize) }
                .onFailure { e -> _state.update { it.copy(refreshing = false, loading = false, error = if (it.items.isEmpty()) e.friendly() else null) } }
        }
        job = load
        val timer = scope.launch {
            delay(maxIndicatorMs)
            if (load.isActive) _state.update { it.copy(refreshing = false) }
        }
        load.invokeOnCompletion { timer.cancel() }
    }

    /** Re-reads what's on screen without a spinner, e.g. after the node received news. */
    fun reloadSilently() {
        val s = _state.value
        // A load already running will show fresh data; a second one would only race it.
        if (!started || s.loading || s.refreshing || s.loadingMore || job?.isActive == true || silentJob?.isActive == true) return
        val size = s.items.size.coerceAtLeast(pageSize)
        silentJob = scope.launch {
            loadCatching { load(size, null) }.onSuccess { items ->
                _state.update { it.copy(items = items, loading = false, error = null, endReached = it.endReached && items.size <= size) }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.loadingMore || s.endReached || s.refreshing || s.items.isEmpty()) return
        _state.update { it.copy(loadingMore = true) }
        moreJob = scope.launch {
            val cursor = s.items.minOf { it.cursorTs }
            loadCatching { load(pageSize, cursor) }
                .onSuccess { more ->
                    _state.update { st ->
                        val known = st.items.mapTo(HashSet()) { it.rowKey }
                        st.copy(items = st.items + more.filter { it.rowKey !in known }, loadingMore = false, endReached = more.size < pageSize)
                    }
                }
                .onFailure { _state.update { it.copy(loadingMore = false) } }
        }
    }

    private fun cancelAll() {
        job?.cancel()
        silentJob?.cancel()
        moreJob?.cancel()
        job = null
        silentJob = null
        moreJob = null
    }

    /** Applies a local change to every row showing post [id]. */
    fun update(id: String, transform: (Post) -> Post) {
        _state.update { s -> s.copy(items = s.items.map { if (it.id == id) transform(it) else it }) }
    }

    fun remove(id: String) {
        _state.update { s -> s.copy(items = s.items.filterNot { it.id == id }) }
    }

    fun prepend(post: Post) {
        _state.update { s -> if (s.items.any { it.rowKey == post.rowKey }) s else s.copy(items = listOf(post) + s.items, loading = false) }
    }

    companion object {
        const val PAGE_SIZE = 20
        /** Longest a pull to refresh shows its indicator. */
        const val MAX_INDICATOR_MS = 8_000L
    }
}

/**
 * Like [runCatching], but a cancelled load stays cancelled: [CancellationException] is rethrown, never turned into a
 * failure (which the pager would show as an error after it was reset).
 */
internal inline fun <T> loadCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
