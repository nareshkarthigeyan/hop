package social.hop.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.model.Post
import social.hop.data.model.QuotedPost
import social.hop.data.model.ReplySummary
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.LocalNow
import social.hop.ui.components.PostActions
import social.hop.ui.components.PostRow
import social.hop.ui.components.ProfileTap
import social.hop.ui.components.opensProfile
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

/** A minimal post for navigation from a compact parent. */
internal fun QuotedPost.asPost() = Post(id, author, text, ts, null, null, null, 0, 0, 0, false, false, null)

/**
 * A post with its replies. New replies show expanded beneath the parent; once a
 * reply has been on screen for [FeedFolding.FOLD_DELAY_MS] it folds, springing
 * into the summary row while its author's avatar slides into the stack.
 */
@Composable
fun FeedThreadRow(
    item: FeedItem.Thread,
    actions: PostActions,
    isVisible: () -> Boolean,
    onSeen: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    justPosted: String? = null,
    onTrailFinished: () -> Unit = {},
) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val backend = LocalAppContainer.current.backend
    var expanded by rememberSaveable(item.parentId) { mutableStateOf(false) }
    val freshIds = item.fresh.map { it.id }

    // The fold clock: starts when the row is on screen, restarts if it scrolls away.
    LaunchedEffect(freshIds) {
        if (freshIds.isEmpty()) return@LaunchedEffect
        FeedFolding.awaitSeen(snapshotFlow { isVisible() })
        onSeen(freshIds)
    }

    val summary by produceState<ReplySummary?>(null, item.parentId, item.replies.size) {
        value = runCatching { backend.replySummary(item.parentId) }.getOrNull()
    }
    val shownReplies = item.replies.filter { r -> expanded || item.fresh.any { it.id == r.id } }
    val hasFolded = item.folded.isNotEmpty()

    val motion = if (reduced) snapSpec() else spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.9f, stiffness = Spring.StiffnessLow)
    Column(modifier.fillMaxWidth().background(c.background).testTag("thread-${item.parentId}")) {
        val head = item.parentPost
        // A deleted parent is left out (no "deleted" line) unless Settings → Show deleted posts is on.
        val showDeleted = social.hop.ui.common.showDeletedPosts()
        if (head != null) {
            if (!head.deleted || showDeleted) {
                PostRow(head, actions, connectBelow = shownReplies.isNotEmpty() || hasFolded, divider = false, justPosted = head.id == justPosted, onTrailFinished = onTrailFinished)
            }
        } else if (item.parent.text != null || showDeleted) {
            CompactParent(
                item.parent,
                connectBelow = true,
                onClick = { actions.open(item.parent.asPost()) },
                onAuthor = { actions.openProfile(item.parent.author, null) },
            )
        }
        for (reply in item.replies) {
            val show = reply in shownReplies
            AnimatedVisibility(
                visible = show,
                enter = if (reduced) fadeIn(snapSpec()) else expandVertically(motion) + fadeIn(spring(stiffness = Spring.StiffnessLow)),
                exit = if (reduced) fadeOut(snapSpec()) else shrinkVertically(motion) + fadeOut(spring(stiffness = Spring.StiffnessMediumLow)),
                label = "reply",
            ) {
                PostRow(
                    reply,
                    actions,
                    connectAbove = true,
                    connectBelow = reply != shownReplies.lastOrNull() || hasFolded,
                    showReplyContext = false,
                    divider = false,
                    justPosted = reply.id == justPosted,
                    onTrailFinished = onTrailFinished,
                    modifier = Modifier.testTag("reply-row-${reply.id}"),
                )
            }
        }
        AnimatedVisibility(
            visible = hasFolded,
            enter = if (reduced) fadeIn(snapSpec()) else expandVertically(motion) + fadeIn(spring(stiffness = Spring.StiffnessLow)),
            exit = if (reduced) fadeOut(snapSpec()) else shrinkVertically(motion) + fadeOut(),
            label = "summary",
        ) {
            SummaryRow(item, summary, expanded, startSpread = item.folded.isEmpty()) { expanded = !expanded }
        }
        Hairline()
    }
}

private fun <T> snapSpec() = androidx.compose.animation.core.snap<T>()

/** The parent drawn small, with the thread line running down to its replies. */
@Composable
private fun CompactParent(parent: QuotedPost, connectBelow: Boolean, onClick: () -> Unit, onAuthor: () -> Unit) {
    val c = HopTheme.colors
    val now = LocalNow.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clickable(remember { MutableInteractionSource() }, ripple(color = c.text), role = Role.Button, onClick = onClick)
            .padding(start = Space.page, end = Space.page)
            .testTag("compact-parent-${parent.id}"),
    ) {
        Column(Modifier.width(Space.gutter).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            Avatar(
                parent.author,
                26.dp,
                Modifier
                    .opensProfile(parent.author, ProfileTap.outset(26.dp), ProfileTap.outset(26.dp), bounded = false, onOpen = onAuthor)
                    .testTag("compact-parent-avatar-${parent.id}"),
            )
            if (connectBelow) {
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(2.dp).weight(1f).background(c.hairline))
            }
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f).padding(top = 12.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    parent.author.name,
                    style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold),
                    color = c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // Reaches up into the row's top padding, not down over the text.
                    modifier = Modifier.weight(1f, false).opensProfile(parent.author, outsetTop = 12.dp, outsetBottom = 2.dp, onOpen = onAuthor),
                )
                Text(" · ${Format.relative(parent.ts, now)}", style = HopTheme.meta(HopTheme.type.caption), color = c.tertiary, maxLines = 1)
            }
            Text(
                parent.text ?: "This post was deleted by its author.",
                style = HopTheme.type.callout,
                color = c.secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** "Maya and 2 others replied", with their avatars overlapping. Tap to unfold inline. */
@Composable
private fun SummaryRow(item: FeedItem.Thread, summary: ReplySummary?, expanded: Boolean, startSpread: Boolean, onToggle: () -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val local = FeedFolding.recentRepliers(item.replies)
    val people = (local + summary?.recentAuthors.orEmpty()).distinctBy { it.feed }
    val stackPeople = people.take(3)
    // The avatars arrive spread out (as they sat on the replies) and slide into a stack.
    val spread = remember(item.parentId) { Animatable(if (startSpread && !reduced) 1f else 0f) }
    LaunchedEffect(item.folded.size) {
        if (reduced) spread.snapTo(0f) else spread.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessLow))
    }
    val chevron by animateFloatAsState(if (expanded) -90f else 0f, label = "chevron")
    val total = maxOf(summary?.count ?: 0, item.replies.size)
    val text = FeedFolding.summaryText(people)
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clickable(remember { MutableInteractionSource() }, ripple(color = c.text), role = Role.Button, onClick = onToggle)
            .padding(start = Space.page, end = Space.page, bottom = 12.dp)
            .semantics { contentDescription = "$text. ${if (expanded) "Hide replies" else "Show replies"}" }
            .testTag("fold-${item.parentId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The thread line comes down from the post above and turns into the row.
        Box(Modifier.width(Space.gutter).fillMaxHeight()) {
            Box(Modifier.align(Alignment.TopCenter).width(2.dp).height(17.dp).background(c.hairline))
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 15.dp)
                    .width(Space.gutter / 2 + 1.dp)
                    .height(2.dp)
                    .background(c.hairline),
            )
        }
        Spacer(Modifier.width(6.dp))
        if (expanded) {
            // Open: the replies are right above, so the row only offers to fold them again.
            Text("Hide replies", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.padding(top = 4.dp).testTag("fold-text"))
            Spacer(Modifier.width(6.dp))
            Icon(HopIcons.Chevron, null, Modifier.padding(top = 4.dp).size(14.dp).rotate(chevron), tint = c.tertiary)
            return@Row
        }
        AvatarStack(stackPeople, 22.dp, spread = spread.value, ring = 1.dp, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                val verb = " replied"
                val names = text.removeSuffix(verb)
                pushStyle(androidx.compose.ui.text.SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold))
                append(names)
                pop()
                append(if (text.endsWith(verb)) verb else "")
            },
            style = HopTheme.type.label,
            color = c.secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, false).testTag("fold-text"),
        )
        if (total > 1) {
            Text(" · $total", style = HopTheme.type.numeric, color = c.secondary)
        }
        Spacer(Modifier.width(6.dp))
        Icon(HopIcons.Chevron, null, Modifier.size(14.dp).rotate(chevron), tint = c.tertiary)
    }
}
