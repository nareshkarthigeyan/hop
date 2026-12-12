package social.hop.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The scrollbar beside a long list. A computer wants one: a mouse gives no sense of how far down
 * a feed you are, and a tall window makes a list look endless (docs/DESKTOP.md). A phone has
 * never shown one and still doesn't, so this is a no-op there.
 */
@Composable
expect fun ListScrollbar(state: LazyListState, modifier: Modifier = Modifier)
