package social.hop.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.theme.HopTheme

/**
 * Live feeds, Twitter-style. A LazyColumn keeps its first visible item anchored, so a post that
 * arrives at the top while you're reading the top lands just above the viewport and you never see
 * it. This tracks whether *you* left the top (only scroll gestures and programmatic scrolls count,
 * not index shifts caused by inserts):
 * - at the top: new posts scroll into view;
 * - scrolled down: the list stays put and a "New posts" pill offers the way up.
 */
@Stable
class NewPostsState internal constructor(private val listState: LazyListState) {
    /** Did the last scroll end at the top of the list? */
    internal var atTop by mutableStateOf(true)

    /** Authors of posts that arrived above while scrolled down, newest first. */
    var authors by mutableStateOf<List<Profile>>(emptyList())
        internal set

    internal var lastTopKey: Any? = null

    val showPill: Boolean get() = authors.isNotEmpty()

    internal fun clear() {
        authors = emptyList()
    }

    suspend fun jumpToTop() {
        clear()
        listState.animateScrollToItem(0)
        atTop = true
    }
}

/**
 * [keys] are the post rows in list order; [authorOf] maps a key to its author.
 */
@Composable
fun rememberNewPosts(listState: LazyListState, keys: List<Any>, authorOf: (Any) -> Profile?): NewPostsState {
    val state = remember(listState) { NewPostsState(listState) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) {
                state.atTop = listState.firstVisibleItemIndex == 0
                if (state.atTop) state.clear()
            }
        }
    }
    val top = keys.firstOrNull()
    LaunchedEffect(top) {
        val prev = state.lastTopKey
        state.lastTopKey = top
        if (prev == null || top == null || prev == top) return@LaunchedEffect
        val idx = keys.indexOf(prev)
        if (idx <= 0) return@LaunchedEffect // not an insert above what was the top (e.g. a refresh)
        if (state.atTop) {
            listState.scrollToItem(0)
        } else {
            val fresh = keys.take(idx).mapNotNull(authorOf)
            state.authors = (fresh + state.authors).distinctBy { it.feed }
        }
    }
    return state
}

/** The pill: up to three author avatars and "New posts". Tap to go to the top. */
@Composable
fun NewPostsPill(state: NewPostsState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val c = HopTheme.colors
    AnimatedVisibility(
        visible = state.showPill,
        modifier = modifier,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it },
    ) {
        Row(
            Modifier
                .padding(top = 10.dp)
                .shadow(6.dp, CircleShape)
                .clip(CircleShape)
                .background(c.accent)
                .clickable { scope.launch { state.jumpToTop() } }
                .semantics { contentDescription = "New posts. Go to the top." }
                .testTag("new-posts-pill")
                .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shown = state.authors.take(3)
            Box {
                shown.forEachIndexed { i, p ->
                    Avatar(
                        p,
                        size = 22.dp,
                        modifier = Modifier
                            .offset(x = (i * 14).dp)
                            .border(1.5.dp, c.accent, CircleShape),
                    )
                }
            }
            Spacer(Modifier.width(((shown.size - 1).coerceAtLeast(0) * 14 + 8).dp))
            Text("New posts", style = HopTheme.type.label, color = c.onAccent)
        }
    }
}
