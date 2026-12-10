package social.hop.ui.mascot

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/*
 * Drop-in mascot moments, ready for other screens (#114). Not wired in yet: the
 * screens that use them belong to other lanes. Suggested poses:
 *   no posts            LookingAround      no friends yet   Lonely
 *   no messages         Friends            offline          Sleeping
 *   error               Worried            friend added     Hugging
 *   onboarding hello    Waving             Jam              Headphones
 */

/**
 * A calm, centred empty state with the mascot in [pose] above a title and one
 * sentence; an optional ink [action] button. Same layout and type as
 * components.EmptyState, so the two can be swapped.
 */
@Composable
fun MascotEmptyState(
    pose: MascotPose,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    count: Int = 2,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.xxl, vertical = 40.dp).testTag("mascot-empty-${pose.name.lowercase()}"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Heads about 96 dp across: big enough to carry a full-screen empty state.
        Mascot(pose, width = 240.dp, height = 220.dp, count = count)
        Spacer(Modifier.height(Space.l))
        Text(title, style = HopTheme.type.title, color = HopTheme.colors.text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.s))
        Text(body, style = HopTheme.type.callout, color = HopTheme.colors.secondary, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(Space.xl))
            PillButton(action, onAction, style = ButtonStyle.Ink)
        }
    }
}

/**
 * Pull to refresh: three friends peek over the top edge as the list is pulled
 * ([pull] 0..1, how far towards the refresh threshold) and nod while [refreshing].
 * Put it in the indicator slot of a pull-to-refresh box; it is 56 dp tall.
 */
@Composable
fun MascotRefresh(pull: Float, refreshing: Boolean, modifier: Modifier = Modifier) {
    val shown = if (refreshing) 1f else pull.coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .clipToBounds()
            .semantics { if (refreshing) contentDescription = "Refreshing" }
            .testTag("mascot-refresh"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Mascot(
            MascotPose.Friends,
            width = 120.dp,
            height = 72.dp,
            count = 3,
            animate = refreshing,
            contentDescription = "",
            // The heads rise from behind the top edge (their tops sit 24 dp down when fully out).
            modifier = Modifier.graphicsLayer {
                translationY = -(1f - shown) * 52.dp.toPx() - 8.dp.toPx()
                alpha = (shown * 2f).coerceAtMost(1f)
            },
        )
    }
}
