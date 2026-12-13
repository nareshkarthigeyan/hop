package social.hop.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import social.hop.links.LinkText
import social.hop.links.TextToken
import androidx.compose.ui.unit.dp
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.QuotedPost
import social.hop.ui.avatar.Avatar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

/** Everything a post row can ask for. Screens wire these to their ViewModel and navigator. */
class PostActions(
    val open: (Post) -> Unit = {},
    val openProfile: (Profile, String?) -> Unit = { _, _ -> },
    val reply: (Post) -> Unit = {},
    val like: (Post) -> Unit = {},
    val repost: (Post) -> Unit = {},
    val quote: (Post) -> Unit = {},
    val share: (Post) -> Unit = {},
    val delete: (Post) -> Unit = {},
    val copy: (Post) -> Unit = {},
    val mention: (String) -> Unit = {},
    /** "Send in chat": null hides it. */
    val sendInChat: ((Post) -> Unit)? = null,
    /** "Block" in the ⋯ menu of other people's posts: null hides it. */
    val block: ((Post) -> Unit)? = null,
)

/** A post in a list: the backbone of Hop. */
@Composable
fun PostRow(
    post: Post,
    actions: PostActions,
    modifier: Modifier = Modifier,
    /** Shows the hop trail under a post you just sent. */
    justPosted: Boolean = false,
    onTrailFinished: () -> Unit = {},
    /** Draws the thread line down from the avatar to the next row. */
    connectBelow: Boolean = false,
    connectAbove: Boolean = false,
    showReplyContext: Boolean = true,
    divider: Boolean = true,
) {
    val c = HopTheme.colors
    // A photo shared with the photo flow is a card of its own, in the same lists as posts.
    if (post.isPhoto && !post.deleted && post.images.isNotEmpty() && post.repostedBy == null) {
        PhotoCard(post, actions, modifier, divider)
        return
    }
    val sharedKey = "avatar-${LocalSharedKeyScope.current}-${post.rowKey}"
    // Double tap anywhere on the post to like it (never to unlike); a single tap opens the thread. Links,
    // @mentions, the avatar, the ⋯ menu and the buttons take their own taps first.
    var rowHearts by remember(post.id) { mutableStateOf(0) }
    var imageHearts by remember(post.id) { mutableStateOf(0) }
    val haptics = rememberHaptics()
    val canLike = post.text != null
    fun likeOnce() {
        if (!post.likedByMe) actions.like(post)
        haptics.tick()
    }
    Box(
        modifier
            .fillMaxWidth()
            .background(c.background)
            .quickTaps(
                onTap = { actions.open(post) },
                onDoubleTap = if (canLike) ({ likeOnce(); rowHearts++ }) else null,
                ripple = c.text,
            )
            .testTag("post-${post.id}"),
    ) {
    Column(Modifier.fillMaxWidth()) {
        if (post.repostedBy != null) {
            Row(
                Modifier
                    .padding(start = Space.page + Space.gutter - 18.dp, top = 10.dp, end = Space.page)
                    // The reposter's name opens their profile too; the line keeps its place.
                    .opensProfile(post.repostedBy, outsetTop = 10.dp, outsetBottom = 10.dp) { actions.openProfile(post.repostedBy, null) }
                    .testTag("post-reposter-${post.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(HopIcons.Repost, null, Modifier.size(14.dp), tint = c.secondary)
                Spacer(Modifier.width(Space.s))
                Text(
                    if (post.repostedBy.isMe) "You reposted" else "${post.repostedBy.name} reposted",
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            Modifier
                .then(if (connectBelow) Modifier.height(IntrinsicSize.Min) else Modifier)
                .padding(start = Space.page, end = Space.s),
        ) {
            // Avatar gutter, with optional thread connectors.
            Column(
                Modifier.width(Space.gutter).then(if (connectBelow) Modifier.fillMaxHeight() else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.width(2.dp).height(10.dp).background(if (connectAbove) c.hairline else Color.Transparent))
                Avatar(post.author,
                    40.dp,
                    Modifier
                        .shared(sharedKey)
                        .opensProfile(post.author, ProfileTap.outset(40.dp), ProfileTap.outset(40.dp), bounded = false) { actions.openProfile(post.author, sharedKey) }
                        .testTag("post-avatar-${post.id}"),
                )
                if (connectBelow) {
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.width(2.dp).weight(1f).background(c.hairline))
                }
            }
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f).padding(top = 10.dp)) {
                PostHeader(post.author, post.ts, post = post, actions = actions, sharedKey = sharedKey)
                if (showReplyContext && post.replyToHandle != null) {
                    Text(
                        buildAnnotatedString {
                            append("Replying to ")
                            pushStyle(SpanStyle(color = c.text, fontWeight = FontWeight.Medium))
                            append("@${post.replyToHandle}")
                            pop()
                        },
                        style = HopTheme.type.caption,
                        color = c.secondary,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
                Spacer(Modifier.height(3.dp))
                if (post.text != "" || post.images.isEmpty()) PostBody(post.poll?.question ?: post.text, actions.mention, linkCard = post.wantsLinkCard, fold = true) // feed: a poll shows its question
                post.poll?.let { social.hop.ui.feed.PollCard(post, it) } // feed
                if (post.images.isNotEmpty() && post.text != null) {
                    Spacer(Modifier.height(Space.s))
                    Box {
                        PostImages(post.images, postId = post.id, post = post, onDoubleTap = { likeOnce(); imageHearts++ })
                        HeartBurst(imageHearts, Modifier.align(Alignment.Center), size = 72.dp)
                    }
                }
                post.quote?.takeIf { it.text != null || social.hop.ui.common.showDeletedPosts() }?.let { q ->
                    Spacer(Modifier.height(Space.s))
                    QuoteCard(
                        q,
                        onClick = { actions.open(post.copy(id = q.id, text = q.text, quote = null, repostedBy = null)) },
                        onAuthor = { actions.openProfile(q.author, null) },
                    )
                }
                ActionBar(post, actions)
                if (justPosted) {
                    HopTrail(Modifier.fillMaxWidth(0.55f).padding(bottom = 6.dp), onFinished = onTrailFinished)
                }
            }
        }
        if (divider) Hairline()
    }
    HeartBurst(rowHearts, Modifier.align(Alignment.Center), size = 64.dp, tint = c.accent)
    }
}

/**
 * A photo post: who shared it, the picture(s) edge to edge, then the actions and the
 * caption. Several photos swipe. Tapping a picture opens the viewer; tapping elsewhere
 * opens the post.
 */
@Composable
private fun PhotoCard(post: Post, actions: PostActions, modifier: Modifier, divider: Boolean) {
    val c = HopTheme.colors
    val container = social.hop.ui.common.LocalAppContainer.current
    val sharedKey = "avatar-${LocalSharedKeyScope.current}-${post.rowKey}"
    val first = post.images.first()
    // Keep the shape of the first photo within Instagram's range (4:5 up to 1.91:1).
    val ratio = (first.width.toFloat() / first.height.coerceAtLeast(1)).coerceIn(0.8f, 1.91f)
    val open: (Int) -> Unit = { i -> container.images.viewer.value = social.hop.media.ViewerRequest(post.images, i, post) }
    // Double tap a photo to like it (never to unlike), with a heart that pops over it.
    var hearts by remember(post.id) { mutableStateOf(0) }
    val haptics = social.hop.util.rememberHaptics()
    val doubleTap: () -> Unit = {
        if (!post.likedByMe) actions.like(post)
        haptics.tick()
        hearts++
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(c.background)
            .quickTaps(onTap = { actions.open(post) }, onDoubleTap = doubleTap, ripple = c.text)
            .testTag("post-${post.id}"),
    ) {
        Row(
            Modifier.padding(start = Space.page, end = Space.s, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(
                post.author, 36.dp,
                Modifier
                    .shared(sharedKey)
                    .opensProfile(post.author, ProfileTap.outset(36.dp), ProfileTap.outset(36.dp), bounded = false) { actions.openProfile(post.author, sharedKey) }
                    .testTag("post-avatar-${post.id}"),
            )
            Spacer(Modifier.width(Space.m))
            Box(Modifier.weight(1f)) { PostHeader(post.author, post.ts, post = post, actions = actions, sharedKey = sharedKey) }
        }
        Box(Modifier.fillMaxWidth().background(c.raised)) {
            if (post.images.size == 1) {
                ImageTile(first, Modifier.fillMaxWidth().heightFromWidth { w -> w / ratio }, 0, protect = true, onDoubleTap = doubleTap, onOpen = open)
            } else {
                val pager = androidx.compose.foundation.pager.rememberPagerState { post.images.size }
                androidx.compose.foundation.pager.HorizontalPager(pager, Modifier.fillMaxWidth().heightFromWidth { w -> w / ratio }) { i ->
                    ImageTile(post.images[i], Modifier.fillMaxSize(), i, protect = true, onDoubleTap = doubleTap, onOpen = open)
                }
                Text(
                    "${pager.currentPage + 1}/${post.images.size}",
                    style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                    color = HopTheme.colors.onStage,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .background(HopTheme.colors.mediaScrim, androidx.compose.foundation.shape.CircleShape)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
            HeartBurst(hearts, Modifier.align(Alignment.Center))
        }
        Column(Modifier.padding(horizontal = Space.page)) {
            // The caption sits above the buttons, under the picture.
            post.text?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(Space.m))
                PostBody(it, actions.mention, linkCard = false)
                Spacer(Modifier.height(2.dp))
            }
            ActionBar(post, actions)
            if (post.replyCount > 0) {
                Text(
                    if (post.replyCount == 1) "View 1 comment" else "View all ${post.replyCount} comments",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    modifier = Modifier.clickable(remember { MutableInteractionSource() }, null) { actions.open(post) }.padding(vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(Space.s))
        }
        if (divider) Hairline()
    }
}

@Composable
private fun PostHeader(author: Profile, ts: Long, post: Post, actions: PostActions, sharedKey: String?) {
    val c = HopTheme.colors
    val now = LocalNow.current
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Name, karma pill and @handle are one tap target that opens the author's profile (the karma
        // sheet is on the profile). It reaches up into the row's top padding (and a little down) without
        // moving the line, but not over the first line of the post: that still opens the thread.
        Row(
            Modifier
                .weight(1f, fill = false)
                .opensProfile(author, outsetTop = 14.dp, outsetBottom = 6.dp) { actions.openProfile(author, sharedKey) }
                .testTag("post-author-${post.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                author.name,
                style = HopTheme.type.headline,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            social.hop.ui.karma.FeedKarmaPill(author.feed, author.isMe, Modifier.padding(start = 5.dp), opensSheet = false)
            Spacer(Modifier.width(5.dp))
            Text(
                "@${author.handle}",
                style = HopTheme.meta(HopTheme.type.callout),
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        Text(" · ${Format.relative(ts, now)}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1)
        Spacer(Modifier.weight(0.001f))
        Box {
            Box(
                Modifier
                    .size(28.dp)
                    .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 16.dp)) { menu = true }
                    .semantics { contentDescription = "More" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(HopIcons.More, null, Modifier.size(18.dp), tint = c.tertiary)
            }
            HopMenu(menu, onDismiss = { menu = false }) {
                // Sending and sharing live in the share sheet (the action bar's share button).
                if (post.text != null) HopMenuItem("Copy text", HopIcons.Copy) { menu = false; actions.copy(post) }
                if (author.isMe && post.text != null) {
                    HopMenuItem("Delete", HopIcons.Trash, destructive = true) { menu = false; actions.delete(post) }
                }
                if (!author.isMe) actions.block?.let { block ->
                    HopMenuItem("Block @${author.handle}", HopIcons.Block, destructive = true) { menu = false; block(post) }
                }
            }
        }
    }
}

/**
 * Post text with @mentions (shown by display name when known) and links
 * emphasised and tappable. Deleted posts show a tombstone. With [linkCard], the
 * first link gets a card under the text, and a link that ends the text is
 * left out of it (links: the card stands for it).
 */
@Composable
fun PostBody(text: String?, onMention: (String) -> Unit, large: Boolean = false, linkCard: Boolean = false, fold: Boolean = false) {
    val c = HopTheme.colors
    if (text == null) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(c.raised, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text("This post was deleted by its author.", style = HopTheme.type.callout, color = c.secondary)
        }
        return
    }
    val nav = social.hop.ui.LocalNavigator.current
    val cardUrl = remember(text, linkCard) { if (linkCard) LinkText.firstUrl(text) else null }
    val shown = remember(text, cardUrl) { LinkText.withoutTrailingUrl(text, cardUrl) }
    val names = rememberMentionNames(text)
    val annotated = remember(shown, c, names) { linkify(shown, c.text, onMention, names) { nav.browser(it) } }
    if (shown.isNotEmpty() || cardUrl == null) {
        // karma: a long post folds in a list, so one post can't take the page.
        // Opening it is this row's own business, and it stays open while scrolled past.
        var open by rememberSaveable(shown) { mutableStateOf(false) }
        var longer by remember(shown) { mutableStateOf(false) }
        Text(
            annotated,
            style = if (large) HopTheme.type.bodyLarge else HopTheme.type.body,
            color = c.text,
            maxLines = if (fold && !open) FOLD_LINES else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (it.hasVisualOverflow) longer = true },
        )
        if (fold && !open && longer) {
            Text(
                "Show more",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp).clickable { open = true }.testTag("post-show-more"),
            )
        }
    }
    if (cardUrl != null) {
        if (shown.isNotEmpty()) Spacer(Modifier.height(Space.s))
        LinkCard(cardUrl)
    }
}

/** karma: lines a long post shows in a list before "Show more". */
private const val FOLD_LINES = 8

/** links: one card per post, and only when nothing else (pictures, a poll, a quote) fills that space. */
val Post.wantsLinkCard: Boolean get() = images.isEmpty() && poll == null && quote == null

/**
 * Text with tappable @mentions and links. A mention of someone in [names]
 * (handle to display name) reads "@Display Name"; the tap still goes to
 * [onMention] with the handle. Links go to [onLink].
 */
internal fun linkify(
    text: String,
    mentionColor: Color,
    onMention: (String) -> Unit,
    names: Map<String, String> = emptyMap(),
    onLink: ((String) -> Unit)? = null,
): AnnotatedString = buildAnnotatedString {
    for (t in LinkText.tokens(text, names)) {
        when (t) {
            is TextToken.Plain -> append(t.shown)
            is TextToken.Mention -> withLink(
                LinkAnnotation.Clickable(
                    tag = "mention:${t.handle}",
                    styles = TextLinkStyles(SpanStyle(color = mentionColor, fontWeight = FontWeight.SemiBold)),
                    linkInteractionListener = { onMention(t.handle) },
                ),
            ) { append(t.shown) }
            is TextToken.Link -> {
                val style = TextLinkStyles(SpanStyle(color = mentionColor, textDecoration = TextDecoration.Underline))
                val link = if (onLink != null) {
                    LinkAnnotation.Clickable(tag = "link:${t.url}", styles = style, linkInteractionListener = { onLink(t.url) })
                } else {
                    LinkAnnotation.Url(t.url, style)
                }
                withLink(link) { append(t.shown) }
            }
        }
    }
}

@Composable
fun QuoteCard(
    q: QuotedPost,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Tapping the quoted author's avatar or name: null leaves the whole card opening the post. */
    onAuthor: (() -> Unit)? = null,
) {
    val c = HopTheme.colors
    val now = LocalNow.current
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .padding(12.dp),
    ) {
        Row(
            if (onAuthor != null) {
                Modifier.opensProfile(q.author, outsetTop = 12.dp, outsetBottom = 4.dp, onOpen = onAuthor).testTag("quote-author-${q.id}")
            } else {
                Modifier
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(q.author, 18.dp)
            Spacer(Modifier.width(6.dp))
            Text(q.author.name, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(" @${q.author.handle} · ${Format.relative(q.ts, now)}", style = HopTheme.meta(HopTheme.type.caption), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // links: like a post, a quoted post with no pictures shows its first link as a card
        // (a YouTube video, a picture, or a page preview), and the trailing URL is left out of the text.
        val cardUrl = remember(q.text, q.images) { if (q.text != null && q.images.isEmpty()) LinkText.firstUrl(q.text) else null }
        val shown = remember(q.text, cardUrl) { q.text?.let { LinkText.withoutTrailingUrl(it, cardUrl) } }
        if (shown == null || shown.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                shown ?: "This post was deleted by its author.",
                style = HopTheme.type.callout,
                color = if (shown == null) c.secondary else c.text,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (q.text != null && q.images.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            PostImages(q.images, postId = "quote-" + q.id)
        }
        if (cardUrl != null) {
            Spacer(Modifier.height(8.dp))
            LinkCard(cardUrl)
        }
    }
}

@Composable
private fun ActionBar(post: Post, actions: PostActions) {
    val c = HopTheme.colors
    var repostMenu by remember { mutableStateOf(false) }
    // Four equal slots, each icon at its slot's start (counts to its right), and the
    // bookmark flush with the right edge: icons line up with the text above.
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            CountAction(HopIcons.Reply, post.replyCount, c.secondary, "Reply", Modifier.testTag("reply-${post.id}")) { actions.reply(post) }
        }
        Box(Modifier.weight(1f)) {
            CountAction(
                HopIcons.Repost,
                post.repostCount,
                if (post.repostedByMe) c.text else c.secondary,
                if (post.repostedByMe) "Undo repost" else "Repost",
                bold = post.repostedByMe,
            ) { repostMenu = true }
            HopMenu(repostMenu, onDismiss = { repostMenu = false }) {
                HopMenuItem(if (post.repostedByMe) "Undo repost" else "Repost", HopIcons.Repost) { repostMenu = false; actions.repost(post) }
                HopMenuItem("Quote", HopIcons.Quote) { repostMenu = false; actions.quote(post) }
            }
        }
        Box(Modifier.weight(1f)) { LikeAction(post, actions) }
        Box(Modifier.weight(1f)) { CountAction(HopIcons.Share, 0, c.secondary, "Share") { actions.share(post) } }
        Box(Modifier.offset(x = 9.dp)) { social.hop.ui.feed.BookmarkAction(post) } // feed: icon flush right
    }
}

@Composable
private fun CountAction(
    icon: ImageVector,
    count: Int,
    tint: Color,
    description: String,
    modifier: Modifier = Modifier,
    bold: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .heightIn(min = 36.dp)
            .widthIn(min = 52.dp)
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 18.dp), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Spacer(Modifier.width(5.dp))
        RollingCount(count, tint, bold)
    }
}

/** Numbers roll up or down when they change. */
@Composable
fun RollingCount(count: Int, color: Color, bold: Boolean = false) {
    val reduced = HopTheme.reducedMotion
    AnimatedContent(
        targetState = count,
        transitionSpec = {
            if (reduced) {
                fadeIn() togetherWith fadeOut()
            } else if (targetState > initialState) {
                (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut())
            } else {
                (slideInVertically { -it / 2 } + fadeIn()) togetherWith (slideOutVertically { it / 2 } + fadeOut())
            }
        },
        label = "count",
    ) { n ->
        Text(
            Format.count(n),
            style = HopTheme.type.numeric.copy(fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal),
            color = color,
        )
    }
}

@Composable
private fun LikeAction(post: Post, actions: PostActions) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val reduced = HopTheme.reducedMotion
    val scale = remember { Animatable(1f) }
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(post.likedByMe) {
        if (armed && post.likedByMe && !reduced) {
            scale.snapTo(0.6f)
            scale.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 700f))
        }
    }
    val tint by animateColorAsState(if (post.likedByMe) c.accent else c.secondary, label = "like")
    Row(
        Modifier
            .heightIn(min = 36.dp)
            .widthIn(min = 52.dp)
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 18.dp), role = Role.Button) {
                armed = true
                haptics.tick()
                actions.like(post)
            }
            .semantics { contentDescription = if (post.likedByMe) "Unlike" else "Like" }
            .testTag("like-${post.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (post.likedByMe) HopIcons.HeartFilled else HopIcons.Heart,
            null,
            Modifier.size(18.dp).scale(scale.value),
            tint = tint,
        )
        Spacer(Modifier.width(5.dp))
        RollingCount(post.likeCount, tint, bold = post.likedByMe)
    }
}

@Composable
fun HopMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val c = HopTheme.colors
    social.hop.ui.jam.JamCover.While(expanded)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(14.dp),
        containerColor = c.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, c.hairline),
    ) { content() }
}

@Composable
fun HopMenuItem(text: String, icon: ImageVector?, destructive: Boolean = false, onClick: () -> Unit) {
    val c = HopTheme.colors
    val color = if (destructive) c.danger else c.text
    DropdownMenuItem(
        text = { Text(text, style = HopTheme.type.label, color = color) },
        leadingIcon = icon?.let { { Icon(it, null, Modifier.size(18.dp), tint = color) } },
        onClick = onClick,
        modifier = Modifier.widthIn(min = 180.dp),
    )
}

/** The heart that pops over a photo when it's double-tapped; [count] going up plays it once. */
@Composable
internal fun HeartBurst(count: Int, modifier: Modifier, size: androidx.compose.ui.unit.Dp = 96.dp, tint: Color = HopTheme.colors.onStage) {
    if (count == 0) return
    val scale = remember { androidx.compose.animation.core.Animatable(0f) }
    val alpha = remember { androidx.compose.animation.core.Animatable(0f) }
    val reduced = HopTheme.reducedMotion
    LaunchedEffect(count) {
        alpha.snapTo(1f)
        if (reduced) {
            scale.snapTo(1f)
            kotlinx.coroutines.delay(500)
        } else {
            scale.snapTo(0.4f)
            scale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 500f))
            kotlinx.coroutines.delay(350)
        }
        alpha.animateTo(0f, androidx.compose.animation.core.tween(220))
    }
    Icon(
        HopIcons.HeartFilled, null,
        modifier.size(size).graphicsLayer { scaleX = scale.value; scaleY = scale.value; this.alpha = alpha.value },
        tint = tint,
    )
}
