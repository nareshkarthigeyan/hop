package social.hop.ui.discover.graph

import social.hop.platform.DeviceWords
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.ErrorState
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * #96: the "hops away" pill opens this: the people graph in a sheet (half the screen, drag up for all of it),
 * centred on me, with the way to [p] lit and the rest dimmed, and who connects us ("Via Maya and Arjun", each name
 * opens that profile). On my own profile, the whole graph. Pan, pinch and Reset work as on the full graph.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HopsGraphSheet(p: Profile, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val vm = hopViewModel(key = "hops-graph-${p.feed}") { PeopleGraphViewModel(it, focus = p.feed.takeIf { !p.isMe }) }
    val state by vm.state.collectAsStateWithLifecycle()
    val data = state.data
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        containerColor = c.surface,
        contentColor = c.text,
        scrimColor = c.scrim,
        tonalElevation = 0.dp,
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = Space.s).size(width = 36.dp, height = 4.dp).background(c.hairline, CircleShape))
        },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).testTag("hops-sheet")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title(p), style = HopTheme.type.title, color = c.text)
                    val names = data?.route?.via.orEmpty().mapNotNull { i -> data?.graph?.nodes?.getOrNull(i)?.id?.let { id -> data.profiles[id] } }
                    ViaLine(p, names, data != null) { nav.profile(it.feed) }
                }
                if (data != null && data.graph.size > 1) {
                    PillButton("Reset", { data.controller.reset(); data.controller.showRoute(data.route) }, style = ButtonStyle.Quiet, small = true, modifier = Modifier.testTag("graph-reset"))
                }
            }
            Spacer(Modifier.height(Space.s))
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    data != null -> GraphContent(data, state.updated, vm::follow, showHint = false)
                    state.loading -> CenteredLoader()
                    else -> ErrorState(state.error ?: "Something went wrong", onRetry = vm::load)
                }
            }
        }
    }
}

private fun title(p: Profile): String = when {
    p.isMe -> "Your network"
    p.hop == 1 -> "1 hop away"
    p.hop != null -> "${p.hop} hops away"
    else -> "Your network"
}

/** Under the title: who connects us, each name a link to their profile. */
@Composable
private fun ViaLine(p: Profile, via: List<Profile>, loaded: Boolean, onOpen: (Profile) -> Unit) {
    val c = HopTheme.colors
    val first = p.name.substringBefore(' ')
    val plain = when {
        p.isMe -> "You in the middle, your friends around you, and theirs further out."
        p.hop == 1 -> "You're friends: $first's posts come straight to ${DeviceWords.yourDevice}."
        !loaded -> " "
        via.isEmpty() -> "A friend's phone carries $first's posts to yours."
        else -> null
    }
    if (plain != null) {
        Text(plain, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        return
    }
    val named = via.take(GraphRoute.MAX_NAMED)
    val line = GraphRoute.viaLine(via.map { it.name }) ?: return
    val linkStyle = TextLinkStyles(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold))
    val text = buildAnnotatedString {
        // Rebuild the sentence with the named friends as links; "N others" stays plain.
        var rest = line
        for (f in named) {
            val at = rest.indexOf(f.name)
            if (at < 0) continue
            append(rest.substring(0, at))
            withLink(LinkAnnotation.Clickable("via-${f.feed}", linkStyle) { onOpen(f) }) { append(f.name) }
            rest = rest.substring(at + f.name.length)
        }
        append(rest)
    }
    Text(text, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp).testTag("hops-via"))
}
