package social.hop.ui.discover.graph

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.ui.LocalNavigator
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.CenteredLoader
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * profile (#97): the people graph at the foot of Discover, as a live preview. It settles on its own; a tap opens it
 * full screen, where it pans and zooms. The cover takes the touches so the list above still scrolls through it.
 */
@Composable
fun InlinePeopleGraph(modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val vm = hopViewModel(key = "discover-graph") { PeopleGraphViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val data = state.data
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.padding(horizontal = Space.page).clip(shape).background(c.surface).border(1.dp, c.hairline, shape)) {
        when {
            data != null -> GraphContent(data, state.updated, vm::follow, showHint = false)
            state.loading -> CenteredLoader()
        }
        Box(Modifier.fillMaxSize().clickable { nav.go(GraphRoutes.PEOPLE_GRAPH) }.testTag("discover-graph-open"))
    }
}

private val Int.dp get() = androidx.compose.ui.unit.Dp(this.toFloat())
