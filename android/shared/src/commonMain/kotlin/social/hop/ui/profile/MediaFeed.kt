package social.hop.ui.profile

import social.hop.platform.DeviceWords
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import social.hop.data.model.Post
import social.hop.ui.common.PagedState
import social.hop.ui.common.PostList
import social.hop.ui.components.EmptyState
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PostActions
import social.hop.ui.theme.HopTheme

/** Where a media feed opened at [startKey] (a row key) starts: that post's row, or the top if it is gone. */
internal fun mediaFeedStart(items: List<Post>, startKey: String): Int =
    items.indexOfFirst { it.rowKey == startKey }.coerceAtLeast(0)

/**
 * A tapped tile of the profile grid opens this: the same media as a vertical feed, Instagram-style, starting at
 * that tile. It is the list Home shows when filtered to Media ([PostList] with post rows): media shows as large
 * photo cards (picture full width, caption, like and reply), anything else as an ordinary post. It pages with the
 * grid, so scrolling on loads the next media too.
 */
@Composable
fun ProfileMediaFeed(
    title: String?,
    state: PagedState,
    startKey: String,
    actions: PostActions,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    BackHandler(onBack = onBack)
    // Saved with the screen, so turning the phone keeps the place; the start is only read the first time.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = mediaFeedStart(state.items, startKey))
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
        HopTopBar(title = title, onBack = onBack, showDivider = true)
        PostList(
            state = state,
            actions = actions,
            onRefresh = onRefresh,
            onLoadMore = onLoadMore,
            onRetry = onRetry,
            listState = list,
            contentPadding = PaddingValues(bottom = 24.dp),
            testTag = "media-feed",
            empty = { EmptyState(title = "No media yet", body = "Nothing here has reached ${DeviceWords.yourDevice} yet.") },
        )
    }
}
