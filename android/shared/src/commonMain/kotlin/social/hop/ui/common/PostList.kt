package social.hop.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import social.hop.ui.home.FeedFolding
import social.hop.ui.home.FeedItem
import social.hop.ui.home.FeedThreadRow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.ErrorState
import social.hop.ui.components.HopRefreshBox
import social.hop.ui.components.PostActions
import social.hop.ui.components.PostRow

/** Calls [onLoadMore] when the list is within [threshold] rows of its end. */
@Composable
fun InfiniteScroll(state: LazyListState, threshold: Int = 5, onLoadMore: () -> Unit) {
    val nearEnd by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 1 - threshold
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { nearEnd }.distinctUntilChanged().filter { it }.collect { onLoadMore() }
    }
}

/**
 * A refreshable, paginated list of posts with loading, empty and error states.
 * [header] sits above the posts and scrolls with them.
 */
@Composable
fun PostList(
    state: PagedState,
    actions: PostActions,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    justPosted: String? = null,
    onTrailFinished: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    header: LazyListScope.() -> Unit = {},
    empty: @Composable () -> Unit,
    testTag: String = "post-list",
    /** Fold replies into their parents (home feeds). */
    fold: Boolean = false,
    /** When > 0, posts are laid out as rows of this many tiles ([gridRow]) instead of post rows. */
    gridColumns: Int = 0,
    gridRow: @Composable (List<social.hop.data.model.Post>) -> Unit = {},
) {
    val container = LocalAppContainer.current
    val seen by container.seen.seen.collectAsState()
    val feed = remember(state.items, seen, fold) { if (fold) FeedFolding.build(state.items, seen) else null }
    val visibleKeys by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key } }
    }
    InfiniteScroll(listState, onLoadMore = onLoadMore)
    val keys: List<Any> = remember(feed, state.items) { feed?.map { it.key } ?: state.items.map { it.rowKey } }
    val authors = remember(feed, state.items) {
        feed?.associate { item ->
            item.key to when (item) {
                is FeedItem.Single -> item.post.author
                is FeedItem.Thread -> item.replies.lastOrNull()?.author ?: item.parentPost?.author
            }
        } ?: state.items.associate { it.rowKey to it.author }
    }
    val newPosts = rememberNewPosts(listState, keys) { authors[it] }
    Box(modifier.fillMaxSize()) {
    HopRefreshBox(refreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().testTag(testTag), state = listState, contentPadding = contentPadding) {
            header()
            when {
                state.body == PagedBody.Loading -> item("loading") { CenteredLoader() }
                state.body == PagedBody.Error -> item("error") { ErrorState(state.error.orEmpty(), onRetry) }
                state.body == PagedBody.Empty -> item("empty") { empty() }
                feed != null -> {
                    items(feed, key = { it.key }, contentType = { if (it is FeedItem.Thread) "thread" else "post" }) { item ->
                        when (item) {
                            is FeedItem.Single -> PostRow(
                                post = item.post,
                                actions = actions,
                                justPosted = item.post.id == justPosted && item.post.repostedBy == null,
                                onTrailFinished = onTrailFinished,
                                modifier = Modifier.animateItem(),
                            )
                            is FeedItem.Thread -> FeedThreadRow(
                                item = item,
                                actions = actions,
                                isVisible = { item.key in visibleKeys },
                                onSeen = { container.seen.markSeen(it) },
                                justPosted = justPosted,
                                onTrailFinished = onTrailFinished,
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                    if (state.loadingMore) item("more") { CenteredLoader() }
                }
                gridColumns > 0 -> {
                    // Rows are keyed by position, not by their first post: a post arriving or leaving above moves
                    // every later post to another row, and keys taken from posts would then all change at once,
                    // recreating every row on screen (each tile starting over from its preview) mid-scroll.
                    val rows = state.items.chunked(gridColumns)
                    items(rows.size, key = { i -> "grid-row-$i" }, contentType = { "grid" }) { i -> gridRow(rows[i]) }
                    if (state.loadingMore) item("more") { CenteredLoader() }
                }
                else -> {
                    items(state.items, key = { it.rowKey }, contentType = { "post" }) { post ->
                        PostRow(
                            post = post,
                            actions = actions,
                            justPosted = post.id == justPosted && post.repostedBy == null,
                            onTrailFinished = onTrailFinished,
                            modifier = Modifier.animateItem(),
                        )
                    }
                    if (state.loadingMore) item("more") { CenteredLoader() }
                }
            }
        }
    }
    NewPostsPill(newPosts, Modifier.align(Alignment.TopCenter))
    // Home, Discover, bookmarks and the profile grids all scroll through here, so one bar covers them.
    social.hop.ui.components.ListScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
fun FullScreenBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) { content() }
}
