package social.hop.ui.profile

import social.hop.platform.DeviceWords
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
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
import social.hop.data.FriendRules
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendToast
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.toggleFollow
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.ErrorState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PersonRow
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** What a friends list shows (the `which` of [Routes.FOLLOWS]). */
enum class FriendsList(val key: String) {
    /** Someone's friends (mutual follows). */
    Friends("friends"),
    /** Friend requests to me, with Accept and Decline. */
    Requests("requests"),
    /** My requests still waiting for an answer. */
    Sent("sent");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: Friends
    }
}

data class FriendsState(
    val owner: Profile? = null,
    val people: List<Profile> = emptyList(),
    /** Friends lists only: this phone can't know their friends (not someone I follow). */
    val unknown: Boolean = false,
    /** Requests only: how many of mine are waiting. */
    val sentCount: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
)

class FriendsViewModel(private val container: AppContainer, private val feed: String, val list: FriendsList) : ViewModel() {
    private val backend = container.backend
    private val _state = MutableStateFlow(FriendsState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.NotificationsChanged || it is HopEvent.ProfilesChanged }
                .collect { load(silent = true) }
        }
    }

    fun load(silent: Boolean = false) {
        viewModelScope.launch {
            runCatching {
                val me = backend.me()
                val f = if (feed == "me") me.feed else feed
                when (list) {
                    FriendsList.Friends -> {
                        val owner = if (f == me.feed) me else backend.profile(f)
                        val count = backend.friendsCount(f)
                        FriendsState(owner = owner, people = backend.friends(f), unknown = count == null, loading = false)
                    }
                    FriendsList.Requests -> {
                        val incoming = backend.friendRequests()
                        container.friendPrefs.keepDeclined(incoming.map { it.feed })
                        FriendsState(
                            owner = me,
                            people = FriendRules.visibleRequests(incoming, container.friendPrefs.declined.value),
                            sentCount = runCatching { backend.friendRequestsSent().size }.getOrDefault(0),
                            loading = false,
                        )
                    }
                    FriendsList.Sent -> FriendsState(owner = me, people = backend.friendRequestsSent(), loading = false)
                }
            }.onSuccess { _state.value = it }
                .onFailure { e -> if (!silent) _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }

    /** Add friend / Accept / Remove friend / cancel request from a list row. */
    fun toggle(p: Profile) = viewModelScope.toggleFollow(container, p) { f -> _state.update { it.copy(people = it.people.map(f)) } }

    fun accept(p: Profile) {
        _state.update { s -> s.copy(people = s.people.filter { it.feed != p.feed }) }
        viewModelScope.launch {
            runCatching { backend.follow(p.feed) }
                .onSuccess { container.toast(friendToast(p)) }
                .onFailure { e -> container.toast(e.friendly()); load(silent = true) }
        }
    }

    /** Hides the request on this phone. It comes back only if they unfollow and ask again. */
    fun decline(p: Profile) {
        container.friendPrefs.decline(p.feed)
        _state.update { s -> s.copy(people = s.people.filter { it.feed != p.feed }) }
        container.toast("Request from ${p.name} declined. They aren't told.")
    }
}

@Composable
fun FriendsScreen(feed: String, which: String) {
    val list = FriendsList.of(which)
    val vm = hopViewModel(key = "friends-$feed-${list.key}") { FriendsViewModel(it, feed, list) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val title = when (list) {
        FriendsList.Friends -> state.owner?.let { if (it.isMe) "Your friends" else "${it.name}'s friends" } ?: "Friends"
        FriendsList.Requests -> "Friend requests"
        FriendsList.Sent -> "Requests sent"
    }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).testTag("friends-${list.key}")) {
        HopTopBar(title, onBack = nav::back)
        when {
            state.loading -> CenteredLoader()
            state.error != null -> ErrorState(state.error!!, { vm.load() })
            else -> LazyColumn(Modifier.fillMaxSize()) {
                if (list == FriendsList.Requests) {
                    item("sent") {
                        LinkRow("Requests sent", if (state.sentCount > 0) "${state.sentCount}" else null, Modifier.testTag("requests-sent")) { nav.go(Routes.requestsSent) }
                    }
                }
                if (state.people.isEmpty()) {
                    item("empty") {
                        when (list) {
                            FriendsList.Friends -> EmptyState(
                                if (state.unknown) "Not on ${DeviceWords.yourDevice}" else "No friends yet",
                                if (state.unknown) "You can see the friends of people you're friends with, or have asked to be."
                                else "Friends are people who added each other. Invite someone, or add a friend of a friend.",
                            )
                            FriendsList.Requests -> EmptyState("No friend requests", "When someone adds you as a friend, they show up here.")
                            FriendsList.Sent -> EmptyState("No requests waiting", "People you've asked to be friends show up here until they accept.")
                        }
                    }
                }
                items(state.people, key = { it.feed }) { p ->
                    if (list == FriendsList.Requests) {
                        RequestRow(
                            p,
                            onOpen = { nav.profile(p.feed) },
                            onAccept = { haptics.tick(); vm.accept(p) },
                            onDecline = { haptics.select(); vm.decline(p) },
                        )
                    } else {
                        PersonRow(
                            p,
                            onClick = { nav.profile(p.feed) },
                            onFollow = { haptics.tick(); vm.toggle(p) },
                            context = social.hop.util.Format.hops(p.hop)?.takeIf { p.hop != 0 },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkRow(title: String, trailing: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.page, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
            if (trailing != null) Text(trailing, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary)
            androidx.compose.material3.Icon(HopIcons.Chevron, null, Modifier.padding(start = 6.dp).width(16.dp), tint = c.tertiary)
        }
        Hairline()
    }
}

/** A friend request: who, and Accept / Decline. */
@Composable
private fun RequestRow(p: Profile, onOpen: () -> Unit, onAccept: () -> Unit, onDecline: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().testTag("request-${p.handle}")) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.page, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(p, 44.dp, contentDescription = p.name)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Wants to be friends", style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Decline", onDecline, style = ButtonStyle.Outline, small = true, modifier = Modifier.widthIn(min = 88.dp).testTag("decline-${p.handle}"))
                PillButton("Accept", onAccept, style = ButtonStyle.Ink, small = true, modifier = Modifier.widthIn(min = 88.dp).testTag("accept-${p.handle}"))
            }
        }
        Hairline(Modifier.padding(start = Space.page + 44.dp + Space.m))
    }
}
