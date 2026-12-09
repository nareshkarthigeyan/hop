package social.hop.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Whether deleted posts show as "deleted" placeholders (quotes, parents). Off by default: they are
 * left out entirely, as the lists already leave out deleted posts.
 */
@Composable
fun showDeletedPosts(): Boolean {
    val state by LocalAppContainer.current.feedLocal.state.collectAsStateWithLifecycle()
    return state.showDeleted
}
