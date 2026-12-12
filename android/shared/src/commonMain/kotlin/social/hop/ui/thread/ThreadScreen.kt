package social.hop.ui.thread

import social.hop.platform.DeviceWords
import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.MascotEmptyState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.data.model.Post
import social.hop.data.model.Thread
import social.hop.ui.LocalNavigator
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PostActions
import social.hop.ui.components.quickTaps
import social.hop.ui.components.PostBody
import social.hop.ui.components.wantsLinkCard
import social.hop.ui.components.PostRow
import social.hop.ui.components.QuoteCard
import social.hop.ui.components.opensProfile
import social.hop.ui.components.shared
import social.hop.ui.avatar.Avatar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

data class ThreadState(
    val thread: Thread? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

class ThreadViewModel(container: AppContainer, val id: String) : PostListViewModel(container) {
    private val _state = MutableStateFlow(ThreadState())
    val state = _state.asStateFlow()

    override fun pagers(): List<PostPager> = emptyList()

    override fun updateLocal(id: String, transform: (Post) -> Post) {
        _state.update { s ->
            val t = s.thread ?: return@update s
            fun f(p: Post) = if (p.id == id) transform(p) else p
            s.copy(thread = Thread(t.ancestors.map(::f), f(t.post), t.replies.map(::f)))
        }
    }

    init {
        load()
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged }.collect { load(silent = true) }
        }
    }

    fun load(silent: Boolean = false) {
        if (!silent) _state.update { it.copy(loading = it.thread == null, error = null) }
        viewModelScope.launch {
            runCatching { backend.thread(id) }
                .onSuccess { t -> _state.value = ThreadState(thread = t, loading = false) }
                .onFailure { e -> if (!silent) _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }
}

@Composable
fun ThreadScreen(id: String, sharedKey: String?) {
    val vm = hopViewModel(key = "thread-$id") { ThreadViewModel(it, id) }
    val nav = LocalNavigator.current
    val state by vm.state.collectAsStateWithLifecycle()
    val actions = rememberPostActions(vm)
    val listState = rememberLazyListState()
    val c = HopTheme.colors

    val ancestorCount = state.thread?.ancestors?.size ?: 0
    LaunchedEffect(ancestorCount) {
        if (ancestorCount > 0) listState.scrollToItem(ancestorCount)
    }

    Column(Modifier.fillMaxSize().background(c.background)) {
        HopTopBar("Post", onBack = nav::back)
        Box(Modifier.weight(1f)) {
            val t = state.thread
            when {
                state.loading -> CenteredLoader()
                t == null -> MascotEmptyState(MascotPose.Worried, "Couldn't load this", state.error ?: "This post isn't on ${DeviceWords.yourDevice}.", action = "Try again", onAction = { vm.load() })
                else -> LazyColumn(Modifier.fillMaxSize().testTag("thread"), state = listState) {
                    items(t.ancestors, key = { "a-" + it.id }) { p ->
                        PostRow(p, actions, connectBelow = true, connectAbove = p != t.ancestors.first(), divider = false, showReplyContext = false)
                    }
                    item(key = "focal-" + t.post.id) {
                        FocalPost(t.post, actions, sharedKey, connectAbove = t.ancestors.isNotEmpty())
                    }
                    if (t.replies.isEmpty()) {
                        item("no-replies") {
                            Text(
                                "No replies yet. Replies from people within two hops of you will appear here as they sync.",
                                style = HopTheme.type.callout,
                                color = c.secondary,
                                modifier = Modifier.padding(horizontal = Space.page + 4.dp, vertical = Space.xl),
                            )
                        }
                    }
                    items(t.replies, key = { "r-" + it.id }) { p ->
                        PostRow(p, actions, showReplyContext = false, modifier = Modifier.animateItem())
                    }
                    item("end") { Spacer(Modifier.height(120.dp)) }
                }
            }
        }
        state.thread?.let { t ->
            ReplyBar(t.post, onClick = { nav.compose(replyTo = t.post.id) })
        }
    }
}

@Composable
private fun FocalPost(post: Post, actions: PostActions, sharedKey: String?, connectAbove: Boolean) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    Column(Modifier.fillMaxWidth().testTag("focal-${post.id}")) {
        Row(Modifier.padding(start = Space.page, end = Space.s, top = if (connectAbove) 0.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(Space.gutter + 8.dp)) {
                if (connectAbove) Box(Modifier.width(2.dp).height(12.dp).background(c.hairline))
                Avatar(post.author,
                    48.dp,
                    Modifier
                        .shared(sharedKey)
                        .opensProfile(post.author, bounded = false) { actions.openProfile(post.author, sharedKey) }
                        .testTag("focal-avatar"),
                )
            }
            Spacer(Modifier.width(Space.m))
            // Name and @handle (39dp tall) open the profile too, reaching into the row's padding to 48dp.
            Column(Modifier.weight(1f).padding(top = if (connectAbove) 12.dp else 0.dp)) {
                Column(
                    Modifier
                        .opensProfile(post.author, outsetTop = 5.dp, outsetBottom = 5.dp) { actions.openProfile(post.author, sharedKey) }
                        .testTag("focal-author"),
                ) {
                    Text(post.author.name, style = HopTheme.type.headline, color = c.text, maxLines = 1)
                    Text("@${post.author.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1)
                }
            }
            Box {
                var menu by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                social.hop.ui.components.HopIconButton(HopIcons.More, "More", { menu = true }, tint = c.tertiary, size = 20.dp)
                HopMenu(menu, onDismiss = { menu = false }) {
                    if (post.text != null) HopMenuItem("Copy text", HopIcons.Copy) { menu = false; actions.copy(post) }
                    if (post.author.isMe && post.text != null) HopMenuItem("Delete", HopIcons.Trash, destructive = true) { menu = false; actions.delete(post) }
                    if (!post.author.isMe) actions.block?.let { block ->
                        HopMenuItem("Block @${post.author.handle}", HopIcons.Block, destructive = true) { menu = false; block(post) }
                    }
                }
            }
        }
        // Double tap the post or its pictures to like it (never to unlike).
        var hearts by remember(post.id) { androidx.compose.runtime.mutableIntStateOf(0) }
        val likeOnce: () -> Unit = {
            if (!post.likedByMe) actions.like(post)
            haptics.tick()
            hearts++
        }
        Box {
        Column(
            Modifier
                .then(if (post.text != null) Modifier.quickTaps(onTap = null, onDoubleTap = likeOnce) else Modifier)
                .padding(horizontal = Space.page)
                .padding(top = Space.m),
        ) {
            if (post.replyToHandle != null && !connectAbove) {
                Text("Replying to @${post.replyToHandle}", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(bottom = 4.dp))
            }
            if (post.text != "" || post.images.isEmpty()) PostBody(post.poll?.question ?: post.text, actions.mention, large = true, linkCard = post.wantsLinkCard) // feed; links: card
            post.poll?.let { social.hop.ui.feed.PollCard(post, it) } // feed
            if (post.images.isNotEmpty() && post.text != null) {
                Spacer(Modifier.height(Space.m))
                social.hop.ui.components.PostImages(post.images, postId = post.id, post = post, onDoubleTap = likeOnce)
            }
            post.quote?.let { q ->
                Spacer(Modifier.height(Space.m))
                QuoteCard(q, onClick = { actions.open(post.copy(id = q.id)) }, onAuthor = { actions.openProfile(q.author, null) })
            }
            Spacer(Modifier.height(Space.m))
            Text(Format.full(post.ts), style = HopTheme.type.callout, color = c.secondary)
            Spacer(Modifier.height(Space.m))
        }
        social.hop.ui.components.HeartBurst(hearts, Modifier.align(Alignment.Center), size = 72.dp, tint = c.accent)
        }
        if (post.likeCount + post.repostCount + post.replyCount > 0) {
            Hairline(Modifier.padding(horizontal = Space.page))
            Row(Modifier.padding(horizontal = Space.page, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                Stat(post.replyCount, if (post.replyCount == 1) "Reply" else "Replies")
                Stat(post.repostCount, if (post.repostCount == 1) "Repost" else "Reposts")
                Stat(post.likeCount, if (post.likeCount == 1) "Like" else "Likes")
            }
        }
        Hairline(Modifier.padding(horizontal = Space.page))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.s, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceAround,
        ) {
            BigAction(HopIcons.Reply, "Reply", c.secondary) { actions.reply(post) }
            var repostMenu by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            Box {
                BigAction(HopIcons.Repost, if (post.repostedByMe) "Undo repost" else "Repost", if (post.repostedByMe) c.text else c.secondary) { repostMenu = true }
                HopMenu(repostMenu, onDismiss = { repostMenu = false }) {
                    HopMenuItem(if (post.repostedByMe) "Undo repost" else "Repost", HopIcons.Repost) { repostMenu = false; actions.repost(post) }
                    HopMenuItem("Quote", HopIcons.Quote) { repostMenu = false; actions.quote(post) }
                }
            }
            BigAction(
                if (post.likedByMe) HopIcons.HeartFilled else HopIcons.Heart,
                if (post.likedByMe) "Unlike" else "Like",
                if (post.likedByMe) c.accent else c.secondary,
                Modifier.testTag("focal-like"),
            ) { haptics.tick(); actions.like(post) }
            BigAction(HopIcons.Share, "Share", c.secondary) { actions.share(post) }
            social.hop.ui.feed.BookmarkAction(post, size = 22.dp, touch = 48.dp) // feed
        }
        Hairline()
    }
}

@Composable
private fun Stat(n: Int, label: String) {
    if (n == 0) return
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = HopTheme.colors.text, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")) { append(Format.count(n, true)) }
            append(" ")
            append(label)
        },
        style = HopTheme.type.callout,
        color = HopTheme.colors.secondary,
    )
}

@Composable
private fun BigAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(48.dp)
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 22.dp), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
    }
}

@Composable
private fun ReplyBar(post: Post, onClick: () -> Unit) {
    val c = HopTheme.colors
    val me = social.hop.ui.common.LocalAppContainer.current
    Column(Modifier.fillMaxWidth().background(c.background).navigationBarsPadding()) {
        Hairline()
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.page, vertical = 10.dp)
                .border(1.dp, c.hairline, CircleShape)
                .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 11.dp)
                .testTag("reply-bar"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Reply to ${post.author.name}", style = HopTheme.type.callout, color = c.tertiary, modifier = Modifier.weight(1f), maxLines = 1)
        }
    }
}
