package social.hop.ui.feed

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.data.model.Poll
import social.hop.data.model.Post
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.HopIcons
import social.hop.ui.components.LocalNow
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/** The bookmark toggle in a post's action bar. Bookmarks stay on this phone. */
@Composable
fun BookmarkAction(post: Post, size: androidx.compose.ui.unit.Dp = 18.dp, touch: androidx.compose.ui.unit.Dp = 36.dp) {
    if (post.deleted) return
    val container = LocalAppContainer.current
    val local by container.feedLocal.state.collectAsStateWithLifecycle()
    val marked = post.id in local.bookmarks
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    val tint by animateColorAsState(if (marked) c.text else c.secondary, label = "bookmark")
    Box(
        Modifier
            .heightIn(min = touch)
            .widthIn(min = touch)
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = touch / 2), role = Role.Button) {
                haptics.tick()
                val now = container.feedLocal.toggleBookmark(post.id)
                container.toast(if (now) "Bookmarked. Find it in Settings > Bookmarks." else "Bookmark removed")
            }
            .semantics { contentDescription = if (marked) "Remove bookmark" else "Bookmark" }
            .testTag("bookmark-${post.id}"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (marked) HopIcons.BookmarkFilled else HopIcons.Bookmark, null, Modifier.size(size), tint = tint)
    }
}

/**
 * A poll under its question. Before you vote (and while it is open) the
 * options are buttons; afterwards, or once it ends, they show the results.
 * Votes are public feed messages, like likes.
 */
@Composable
fun PollCard(post: Post, poll: Poll, modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    val now = LocalNow.current
    // The vote's result shows at once; the next reload of the list replaces it.
    var shown by remember(poll) { mutableStateOf(poll) }
    var voting by remember { mutableStateOf(false) }
    val ended = shown.ended || now > shown.closesAt
    val results = ended || shown.myVote != null
    fun vote(i: Int) {
        if (voting || ended || shown.myVote == i) return
        haptics.tick()
        voting = true
        scope.launch {
            runCatching { container.backend.votePoll(post.id, i) }
                .onSuccess { p -> p.poll?.let { shown = it } }
                .onFailure { e -> haptics.reject(); container.toast(e.friendly()) }
            voting = false
        }
    }
    Column(modifier.fillMaxWidth().padding(top = 8.dp).testTag("poll-${post.id}")) {
        shown.options.forEachIndexed { i, option ->
            PollOption(
                text = option,
                share = shown.share(i),
                results = results,
                mine = shown.myVote == i,
                leading = ended && i in shown.leaders,
                enabled = !ended && !voting,
                onClick = { vote(i) },
                modifier = Modifier.testTag("poll-option-$i"),
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            pollFooter(shown, ended, now),
            style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
            color = c.secondary,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun PollOption(
    text: String,
    share: Float,
    results: Boolean,
    mine: Boolean,
    leading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = HopTheme.colors
    val shape = RoundedCornerShape(10.dp)
    val fill by animateFloatAsState(
        if (results) share else 0f,
        animationSpec = if (HopTheme.reducedMotion) snap() else spring(dampingRatio = 0.85f, stiffness = 300f),
        label = "poll",
    )
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(shape)
            .border(1.dp, if (mine) c.text else c.hairline, shape)
            .clickable(remember { MutableInteractionSource() }, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (results) "$text, ${(share * 100).toInt()} percent" + (if (mine) ", your vote" else "") else "Vote for $text" },
    ) {
        if (results) {
            Box(Modifier.matchParentSize()) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fill.coerceIn(0f, 1f)).background(if (mine || leading) c.accentSoft else c.raised))
            }
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp).align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                style = HopTheme.type.callout.copy(fontWeight = if (mine || leading) FontWeight.SemiBold else FontWeight.Normal),
                color = c.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (mine) {
                Spacer(Modifier.width(6.dp))
                Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = c.text)
            }
            if (results) {
                Spacer(Modifier.width(8.dp))
                Text("${(share * 100).toInt()}%", style = HopTheme.type.numeric, color = c.text)
            }
        }
    }
}

internal fun pollFooter(p: Poll, ended: Boolean, now: Long): String {
    val votes = if (p.totalVotes == 1) "1 vote" else "${p.totalVotes} votes"
    val time = if (ended) "Final results" else "${timeLeft(p.closesAt - now)} left"
    val hint = if (!ended && p.myVote == null) " · Votes are visible to people in your network" else ""
    return "$votes · $time$hint"
}

internal fun timeLeft(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(1)
    return when {
        m < 60 -> "${m}m"
        m < 48 * 60 -> "${m / 60}h"
        else -> "${m / (24 * 60)}d"
    }
}
