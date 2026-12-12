package social.hop.ui.notifications

import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.MascotEmptyState
import social.hop.ui.tabSwipe
import social.hop.ui.Routes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import social.hop.ui.components.opensProfile
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.HopTabs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.data.model.NotificationGroup
import social.hop.data.model.NotificationKind
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.ErrorState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopRefreshBox
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.components.UnreadDot
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

data class NotificationsState(
    val items: List<NotificationGroup> = emptyList(),
    /** Unread when this screen first loaded them: they stay under "New" for the session. */
    val fresh: Set<String> = emptySet(),
    val filter: NotificationFilter = NotificationFilter.All,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    /** 0.6: friend requests waiting (declined ones left out). */
    val requests: List<social.hop.data.model.Profile> = emptyList(),
) {
    val sections: List<NotificationSection> get() = NotificationLogic.sections(items, filter, fresh)
}

class NotificationsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(NotificationsState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events.filter {
                it is HopEvent.NotificationsChanged || it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged
            }.collect { load(silent = true) }
        }
    }

    fun setFilter(f: NotificationFilter) = _state.update { it.copy(filter = f) }

    fun load(silent: Boolean = false, refreshing: Boolean = false) {
        if (refreshing) _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            runCatching { container.backend.notificationsGrouped(100) }
                .onSuccess { list ->
                    if (refreshing) kotlinx.coroutines.delay((650 - (System.currentTimeMillis() - t0)).coerceAtLeast(0))
                    _state.update { st ->
                        st.copy(
                            items = list,
                            fresh = st.fresh + list.filter { !it.read }.map { it.id },
                            loading = false,
                            refreshing = false,
                            error = null,
                        )
                    }
                    if (list.any { !it.read }) runCatching { container.backend.markNotificationsRead() }
                }
                .onFailure { e -> _state.update { it.copy(loading = false, refreshing = false, error = if (silent) it.error else e.friendly()) } }
        }
        loadRequests()
    }

    /** 0.6: the "Friend requests · N" row. */
    private fun loadRequests() {
        viewModelScope.launch {
            val incoming = runCatching { container.backend.friendRequests() }.getOrNull() ?: return@launch
            container.friendPrefs.keepDeclined(incoming.map { it.feed })
            _state.update { it.copy(requests = social.hop.data.FriendRules.visibleRequests(incoming, container.friendPrefs.declined.value)) }
        }
    }
}

@Composable
fun NotificationsScreen() {
    val vm = hopViewModel { NotificationsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    // Opening this tab starts on All from the bar; swiping into it opens All or Mentions, whichever comes next.
    val swipeState = social.hop.ui.common.LocalAppContainer.current.tabSwipe
    androidx.compose.runtime.LaunchedEffect(Unit) {
        swipeState.notificationFilter.collect { i ->
            if (i != null) {
                vm.setFilter(NotificationFilter.entries[i.coerceIn(0, NotificationFilter.entries.lastIndex)])
                swipeState.notificationFilter.value = null
            }
        }
    }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).tabSwipe(Routes.NOTIFICATIONS, state.filter.ordinal)) {
        // The rail names the tab on the computer, so a bar that only repeats "Notifications"
        // is phone chrome: the All/Mentions tabs below are the screen's real heading there.
        if (social.hop.ui.LocalRootFrame.current != social.hop.ui.RootFrame.Desktop) {
            HopTopBar("Notifications", showDivider = false)
        }
        HopTabs(
            tabs = listOf("All", "Mentions"),
            selected = state.filter.ordinal,
            onSelect = { swipeState.pick(Routes.NOTIFICATIONS, it); vm.setFilter(NotificationFilter.entries[it]) },
            modifier = Modifier.testTag("notification-filter"),
        )
        when {
            state.loading -> CenteredLoader()
            state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, { vm.load() })
            else -> HopRefreshBox(state.refreshing, { vm.load(refreshing = true) }) {
                val sections = state.sections
                val requestsTitle = NotificationLogic.requestsTitle(state.requests.size)?.takeIf { state.filter == NotificationFilter.All }
                if (sections.isEmpty() && requestsTitle != null) {
                    Column(Modifier.fillMaxSize()) { FriendRequestsRow(requestsTitle, state.requests) { nav.go(Routes.friendRequests) } }
                } else if (sections.isEmpty()) {
                    if (state.filter == NotificationFilter.Mentions) {
                        MascotEmptyState(MascotPose.LookingAround, "No mentions yet", "Replies, mentions and quotes of your posts gather here.")
                    } else {
                        MascotEmptyState(MascotPose.Sleeping, "No notifications yet", "Likes, replies and friend requests arrive here as your friends' phones sync with yours.")
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize().testTag("notifications"), contentPadding = PaddingValues(bottom = 24.dp)) {
                        if (requestsTitle != null) {
                            item("friend-requests") {
                                Box(Modifier.animateItem()) { FriendRequestsRow(requestsTitle, state.requests) { nav.go(Routes.friendRequests) } }
                            }
                        }
                        for (section in sections) {
                            item("header-${section.title}") {
                                SectionHeader(section.title, Modifier.animateItem())
                            }
                            items(section.items, key = { it.id }) { n ->
                                val open = {
                                    val post = n.post
                                    if (post != null) nav.thread(post.id) else n.actors.firstOrNull()?.let { nav.profile(it.feed) }
                                    Unit
                                }
                                Box(Modifier.animateItem()) {
                                    when (NotificationLogic.style(n)) {
                                        NotificationStyle.Card -> NotificationCard(n, n.id in state.fresh, open, onActor = { nav.profile(it.feed) })
                                        NotificationStyle.Row -> NotificationMediumRow(n, open)
                                        NotificationStyle.Quiet -> NotificationQuietRow(n, open)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        style = HopTheme.type.section,
        color = HopTheme.colors.secondary,
        modifier = modifier.fillMaxWidth().padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.s).testTag("section-$title"),
    )
}

/** Icon and colour for each kind of notification. */
@Composable
fun kindIcon(kind: NotificationKind): Pair<ImageVector, Color> {
    val k = HopTheme.colors.kind
    return when (kind) {
        NotificationKind.Like -> HopIcons.HeartFilled to k.like
        NotificationKind.Reply -> HopIcons.Reply to k.reply
        NotificationKind.Repost -> HopIcons.Repost to k.repost
        NotificationKind.Mention -> HopIcons.At to k.mention
        NotificationKind.Follow -> HopIcons.PersonAdd to k.follow
        NotificationKind.FriendAccepted -> HopIcons.PersonAdd to k.follow
        NotificationKind.Quote -> HopIcons.Quote to k.quote
        NotificationKind.InviteAccepted -> HopIcons.Qr to k.follow
        NotificationKind.GroupMessage -> HopIcons.People to k.reply
    }
}

/** High: a full card with the post text, marked with a persimmon rule while new. */
@Composable
private fun NotificationCard(n: NotificationGroup, isNew: Boolean, onClick: () -> Unit, onActor: (social.hop.data.model.Profile) -> Unit) {
    val c = HopTheme.colors
    val now = LocalNow.current
    val (icon, tint) = kindIcon(n.kind)
    val shape = RoundedCornerShape(16.dp)
    val actor = n.actors.firstOrNull()
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.hairline, shape)
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .testTag("notification-card-${n.kind}"),
    ) {
        // The leading marker: persimmon while new, a hairline once seen.
        Box(
            Modifier
                .padding(start = 6.dp, top = 14.dp, bottom = 14.dp)
                .width(3.dp)
                .fillMaxHeight()
                .background(if (isNew) c.accent else c.hairline, RoundedCornerShape(2.dp))
                .testTag(if (isNew) "marker-new" else "marker-seen"),
        )
        Row(Modifier.padding(start = 10.dp, end = 14.dp, top = 14.dp, bottom = 14.dp)) {
            // The person who replied, mentioned or quoted: their avatar opens their profile.
            if (actor != null) {
                val o = social.hop.ui.components.ProfileTap.outset(36.dp)
                Avatar(
                    actor,
                    36.dp,
                    Modifier
                        .opensProfile(actor, o, o, bounded = false) { onActor(actor) }
                        .testTag("notification-actor-${actor.handle}"),
                )
            }
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, Modifier.size(15.dp), tint = tint)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.text)) { append(NotificationLogic.actors(n)) }
                            append(" ${NotificationLogic.verb(n.kind)}")
                        },
                        style = HopTheme.type.callout,
                        color = c.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, false),
                    )
                    Text(" · ${Format.relative(n.ts, now)}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1)
                }
                n.post?.let { post ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        post.text ?: "This post was deleted by its author.",
                        style = HopTheme.type.body,
                        color = if (post.text == null) c.secondary else c.text,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                    post.parent?.let { parent ->
                        Text(
                            "On your post: " + (parent.text ?: "deleted"),
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    post.quote?.takeIf { n.kind == NotificationKind.Quote }?.let { q ->
                        Text(
                            "Quoting: " + (q.text ?: "deleted"),
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 0.6: "Friend requests · N", the first row of Notifications; opens the requests list. */
@Composable
private fun FriendRequestsRow(title: String, people: List<social.hop.data.model.Profile>, onClick: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
                .padding(horizontal = Space.page, vertical = 14.dp)
                .testTag("friend-requests-row"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarStack(people, 30.dp, max = 3)
            Spacer(Modifier.width(Space.m))
            Text(title, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = c.text, modifier = Modifier.weight(1f))
            UnreadDot()
            Icon(HopIcons.Chevron, null, Modifier.padding(start = 8.dp).size(16.dp), tint = c.tertiary)
        }
        Hairline()
    }
}

/** Medium: follows and invites as a calm row. */
@Composable
private fun NotificationMediumRow(n: NotificationGroup, onClick: () -> Unit) {
    val c = HopTheme.colors
    val now = LocalNow.current
    val (icon, tint) = kindIcon(n.kind)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .padding(horizontal = Space.page, vertical = 12.dp)
            .testTag("notification-row-${n.kind}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(20.dp), tint = tint) }
        Spacer(Modifier.width(10.dp))
        AvatarStack(n.actors, 30.dp, max = 3)
        Spacer(Modifier.width(Space.m))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.text)) { append(NotificationLogic.actors(n)) }
                append(" ${NotificationLogic.verb(n.kind)}")
                withStyle(SpanStyle(color = c.secondary)) { append(" · ${Format.relative(n.ts, now)}") }
            },
            style = HopTheme.type.callout,
            color = c.text,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Low: likes and reposts, grouped and quiet. */
@Composable
private fun NotificationQuietRow(n: NotificationGroup, onClick: () -> Unit) {
    val c = HopTheme.colors
    val now = LocalNow.current
    val (icon, tint) = kindIcon(n.kind)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .padding(horizontal = Space.page, vertical = 9.dp)
            .testTag("notification-quiet-${n.kind}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(16.dp), tint = tint) }
        Spacer(Modifier.width(10.dp))
        AvatarStack(n.actors, 22.dp, max = 3, ring = 1.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = c.text)) { append(NotificationLogic.actors(n)) }
                    append(" ${NotificationLogic.verb(n.kind)}")
                    withStyle(SpanStyle(color = c.tertiary)) { append(" · ${Format.relative(n.ts, now)}") }
                },
                style = HopTheme.type.callout,
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            n.post?.text?.let {
                Text(it, style = HopTheme.type.caption, color = c.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
