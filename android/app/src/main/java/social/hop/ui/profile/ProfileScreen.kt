package social.hop.ui.profile

import social.hop.ui.tabSwipe
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.PostList
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.ErrorState
import social.hop.ui.components.FollowButton
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopBadge
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTabs
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.components.ReachDiagram
import social.hop.ui.components.shared
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

data class ProfileState(
    val profile: Profile? = null,
    val me: Profile? = null,
    /** People two hops from me (for the reach diagram). */
    val networkSize: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
)

class ProfileViewModel(container: AppContainer, private val feedArg: String?) : PostListViewModel(container) {
    private val _state = MutableStateFlow(ProfileState())
    val state = _state.asStateFlow()
    private var feed: String? = feedArg

    val posts = PostPager(viewModelScope) { l, b -> backend.postsBy(requireFeed(), l, b) }
    val replies = PostPager(viewModelScope) { l, b -> backend.repliesBy(requireFeed(), l, b) }
    val likes = PostPager(viewModelScope) { l, b -> backend.likesBy(requireFeed(), l, b) }

    override fun pagers() = listOf(posts, replies, likes)

    private fun requireFeed(): String = feed ?: error("profile not loaded")

    init {
        load()
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged }.collect {
                load(silent = true)
                pagers().forEach { it.reloadSilently() }
            }
        }
    }

    fun load(silent: Boolean = false) {
        viewModelScope.launch {
            runCatching {
                val me = backend.me()
                val f = feed ?: me.feed
                feed = f
                val p = (if (f == me.feed) me else backend.profile(f))
                    .let { it.copy(blocked = it.blocked || container.feedLocal.isBlocked(it.feed)) } // feed: local blocks
                val status = runCatching { backend.status() }.getOrNull()
                val network = status?.let { (it.feeds - me.followingCount - 1).coerceAtLeast(0) } ?: 0
                ProfileState(profile = p, me = me, networkSize = network, loading = false)
            }.onSuccess { s ->
                _state.value = s
                posts.start()
            }.onFailure { e ->
                if (!silent) _state.update { it.copy(loading = false, error = e.friendly()) }
            }
        }
    }

    fun startTab(i: Int) = pagers()[i].start()

    fun toggleFollow() {
        val p = _state.value.profile ?: return
        val now = !p.iFollow
        _state.update { it.copy(profile = p.copy(iFollow = now, followersCount = p.followersCount + if (now) 1 else -1, hop = if (now) 1 else p.hop)) }
        viewModelScope.launch {
            runCatching { if (now) backend.follow(p.feed) else backend.unfollow(p.feed) }
                .onSuccess { load(silent = true) }
                .onFailure { e -> _state.update { it.copy(profile = p) }; container.toast(e.friendly()) }
        }
    }

    // feed: blocking is local (no public Block message): unfollow, then hide them
    // everywhere and refuse their messages and calls. Unblocking also lifts a
    // block published by an older version of Hop.
    fun toggleBlock() {
        val p = _state.value.profile ?: return
        viewModelScope.launch {
            runCatching {
                if (p.blocked) {
                    container.feedLocal.unblock(p.feed)
                    if (backend.profile(p.feed).blocked) backend.unblock(p.feed)
                } else {
                    container.feedLocal.block(p.feed)
                    if (p.iFollow) backend.unfollow(p.feed)
                }
            }
                .onSuccess {
                    container.toast(if (p.blocked) "Unblocked ${p.name}" else "Blocked. You won't see ${p.name} anywhere, and their messages and calls won't reach you.")
                    load(silent = true)
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }
}

@Composable
fun ProfileScreen(feed: String?, sharedKey: String?, isTab: Boolean = false) {
    val vm = hopViewModel(key = "profile-${feed ?: "me"}") { ProfileViewModel(it, feed) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberPostActions(vm)
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pager = listOf(vm.posts, vm.replies, vm.likes)[tab]
    val paged by pager.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val c = HopTheme.colors
    var blockConfirm by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val startCall = social.hop.ui.call.rememberCallStarter()

    // Swiping onto the Profile tab opens Posts; the bar opens the tab you last picked here.
    val swipeState = social.hop.ui.common.LocalAppContainer.current.tabSwipe
    androidx.compose.runtime.LaunchedEffect(isTab) {
        if (isTab) {
            swipeState.profileTab.collect { t ->
                if (t != null) {
                    if (tab != t) {
                        tab = t
                        vm.startTab(t)
                    }
                    swipeState.profileTab.value = null
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(c.background).then(if (isTab) Modifier.tabSwipe(Routes.ME) else Modifier)) {
        val p = state.profile
        HopTopBar(
            title = if (list.firstVisibleItemIndex > 0) p?.name else null,
            onBack = if (isTab) null else nav::back,
            showDivider = list.firstVisibleItemIndex > 0,
            actions = {
                if (p?.isMe == true) {
                    HopIconButton(HopIcons.Qr, "Invite", { nav.go(Routes.INVITE) })
                    Box {
                        HopIconButton(HopIcons.Settings, "Settings", { nav.go(Routes.SETTINGS) }, modifier = Modifier.testTag("open-settings"))
                        social.hop.ui.update.UpdateDot(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp))
                    }
                } else if (p != null) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        HopIconButton(HopIcons.More, "More", { menu = true })
                        HopMenu(menu, { menu = false }) {
                            HopMenuItem(if (p.blocked) "Unblock" else "Block", HopIcons.Block, destructive = !p.blocked) {
                                menu = false
                                if (p.blocked) vm.toggleBlock() else blockConfirm = true
                            }
                        }
                    }
                }
            },
        )
        when {
            state.loading -> CenteredLoader()
            p == null -> ErrorState(state.error ?: "Couldn't find this person.", onRetry = { vm.load() })
            else -> PostList(
                state = paged,
                actions = actions,
                onRefresh = { pager.refresh(); vm.load(silent = true) },
                onLoadMore = pager::loadMore,
                onRetry = pager::retry,
                listState = list,
                testTag = "profile-list",
                header = {
                    item("header") {
                        ProfileHeader(
                            p = p,
                            me = state.me,
                            networkSize = state.networkSize,
                            sharedKey = sharedKey,
                            onFollow = { haptics.tick(); vm.toggleFollow() },
                            onMessage = { nav.chat(p.feed) },
                            onCall = { startCall(p, false) },
                            onEdit = { nav.go(Routes.EDIT_PROFILE) },
                            onFollowing = { nav.follows(p.feed, "following") },
                            onFollowers = { nav.follows(p.feed, "followers") },
                        )
                    }
                    stickyHeader("tabs") {
                        HopTabs(listOf("Posts", "Replies", "Likes"), tab, onSelect = { haptics.select(); if (isTab) swipeState.pick(Routes.ME, it); tab = it; vm.startTab(it) })
                    }
                },
                empty = {
                    val who = if (p.isMe) "You haven't" else "${p.name} hasn't"
                    EmptyState(
                        title = when (tab) { 0 -> "No posts yet"; 1 -> "No replies yet"; else -> "No likes yet" },
                        body = when (tab) {
                            0 -> if (p.isMe) "Your first post will travel to your followers the next time their phones meet yours." else "$who posted anything that has reached your phone."
                            1 -> "$who replied to anyone yet."
                            else -> "$who liked anything yet."
                        },
                    )
                },
            )
        }
    }

    if (blockConfirm) {
        val p = state.profile
        AlertDialog(
            onDismissRequest = { blockConfirm = false },
            containerColor = c.surface,
            title = { Text("Block ${p?.name}?", style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    "You'll unfollow them, and you won't see their posts, replies or notifications. Their messages and calls won't reach you. This stays on your phone; they aren't told.",
                    style = HopTheme.type.callout, color = c.secondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { blockConfirm = false; vm.toggleBlock() }) { Text("Block", color = c.danger, style = HopTheme.type.label) }
            },
            dismissButton = {
                TextButton(onClick = { blockConfirm = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) }
            },
        )
    }
}

@Composable
private fun ProfileHeader(
    p: Profile,
    me: Profile?,
    networkSize: Int,
    sharedKey: String?,
    onFollow: () -> Unit,
    onMessage: () -> Unit,
    onCall: () -> Unit,
    onEdit: () -> Unit,
    onFollowing: () -> Unit,
    onFollowers: () -> Unit,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var reachSheet by remember { mutableStateOf(false) }
    if (reachSheet && me != null) ReachSheet(p, me, networkSize, onDismiss = { reachSheet = false })
    Column(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 8.dp, bottom = Space.l)) {
        Row(verticalAlignment = Alignment.Top) {
            Avatar(p, 80.dp, Modifier.shared(sharedKey), contentDescription = p.name)
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(top = 8.dp)) {
                when {
                    p.isMe -> PillButton("Edit profile", onEdit, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("edit-profile"))
                    p.blocked -> Unit
                    else -> {
                        if (p.reachable) {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .border(1.dp, c.hairline, CircleShape)
                                    .clip(CircleShape)
                                    .clickable(onClick = onCall)
                                    .semantics { contentDescription = "Call ${p.name}" }
                                    .testTag("call-button"),
                                contentAlignment = Alignment.Center,
                            ) { Icon(HopIcons.Phone, null, Modifier.size(18.dp), tint = c.text) }
                            PillButton("Message", onMessage, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("message-button"))
                        }
                        FollowButton(p.iFollow, onFollow, followsYou = p.followsMe, modifier = Modifier.testTag("follow-button"))
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.m))
        Text(p.name, style = HopTheme.type.title, color = c.text)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Text("@${p.handle}", style = HopTheme.type.callout, color = c.secondary)
            if (p.followsMe && !p.isMe) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "Follows you",
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.secondary,
                    modifier = Modifier.background(c.raised, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (p.displayName != null && p.displayName != p.generatedName) {
            Text("Also known as ${p.generatedName}", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = 2.dp))
        }
        p.bio?.let {
            Spacer(Modifier.height(Space.m))
            Text(it, style = HopTheme.type.body, color = c.text)
        }
        Spacer(Modifier.height(Space.m))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically) {
            Count(p.followingCount, "Following", onFollowing)
            Count(p.followersCount, if (p.followersCount == 1) "Follower" else "Followers", onFollowers)
            if (me != null && !p.blocked && (p.isMe || p.hop != null)) {
                HopBadge(
                    p.hop ?: 0,
                    label = if (p.isMe) "Your reach" else null,
                    onClick = { haptics.select(); reachSheet = true },
                    modifier = Modifier.testTag("hops-chip"),
                )
            } else if (!p.isMe) {
                HopBadge(p.hop)
            }
        }
        if (p.blocked) {
            Spacer(Modifier.height(Space.m))
            Text("You blocked this person. Their posts aren't stored or shown.", style = HopTheme.type.callout, color = c.secondary)
        }
    }
    Hairline()
    }
}

@Composable
private fun Count(n: Int, label: String, onClick: () -> Unit) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = HopTheme.colors.text, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")) {
                append(Format.count(n, showZero = true))
            }
            append(" $label")
        },
        style = HopTheme.type.callout,
        color = HopTheme.colors.secondary,
        modifier = Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onClick).padding(vertical = 4.dp),
    )
}

/** What the hops chip opens: the reach diagram with where this person sits, and why. */
@Composable
private fun ReachSheet(p: Profile, me: Profile, networkSize: Int, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val first = p.name.substringBefore(' ')
    HopSheet(onDismiss, tag = "hops-sheet") {
        Text(
            when {
                p.isMe -> "Your reach"
                p.hop == 1 -> "1 hop away"
                else -> "${p.hop} hops away"
            },
            style = HopTheme.type.title,
            color = c.text,
        )
        Spacer(Modifier.height(Space.l))
        ReachDiagram(
            centerSeed = me.avatarSeed,
            hop1 = me.followingCount,
            hop2 = networkSize,
            highlightHop = if (p.isMe) null else p.hop,
            highlightSeed = if (p.isMe) null else p.avatarSeed,
            diagramSize = 112.dp,
            caption = when {
                p.isMe -> "Your posts travel this far, phone to phone."
                p.hop == 1 -> "$first's posts come straight from their phone to yours."
                else -> "A friend's phone carries $first's posts to yours."
            },
        )
    }
}
