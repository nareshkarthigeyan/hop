package social.hop.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.ChatSend
import social.hop.data.model.Group
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopTopBar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** A place a post can be sent: a private chat or a group. */
sealed interface ChatTarget {
    val chat: String
    val title: String
    data class Person(val profile: Profile) : ChatTarget {
        override val chat get() = profile.feed
        override val title get() = profile.name
    }
    data class InGroup(val group: Group) : ChatTarget {
        override val chat get() = group.id
        override val title get() = group.name
    }
}

data class ShareToChatState(
    val post: Post? = null,
    val targets: List<ChatTarget>? = null,
    val sending: String? = null,
)

class ShareToChatViewModel(private val container: AppContainer, private val postId: String) : ViewModel() {
    private val _state = MutableStateFlow(ShareToChatState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val post = runCatching { container.backend.thread(postId).post }.getOrNull()
            _state.update { it.copy(post = post, targets = chatTargets(container)) }
        }
    }

    fun send(target: ChatTarget, done: () -> Unit) {
        if (_state.value.sending != null) return
        _state.update { it.copy(sending = target.chat) }
        viewModelScope.launch {
            runCatching { container.backend.chatSend(target.chat, ChatSend("", sharedPostId = postId)) }
                .onSuccess {
                    container.toast("Sent to ${target.title}")
                    done()
                }
                .onFailure { e -> container.toast(e.friendly()) }
            _state.update { it.copy(sending = null) }
        }
    }
}

/**
 * Where a post can be sent, best first: recent chats and your groups (pinned
 * first), then people you follow that you haven't chatted with yet.
 */
suspend fun chatTargets(container: AppContainer): List<ChatTarget> {
    val pinned = container.chatPrefs.pinned.value
    val people = runCatching { container.backend.conversations() }.getOrDefault(emptyList())
        .filter { it.peer.reachable && !it.peer.blocked }
        .sortedByDescending { it.lastTs }
        .map { ChatTarget.Person(it.peer) }
    val groups = runCatching { container.backend.groups() }.getOrDefault(emptyList())
        .filter { it.iAmMember }
        .map { ChatTarget.InGroup(it) }
    val follows = runCatching {
        val me = container.backend.me()
        container.backend.following(me.feed).filter { it.reachable && !it.isMe }
    }.getOrDefault(emptyList())
        .filter { f -> people.none { it.chat == f.feed } }
        .map { ChatTarget.Person(it) }
    return (people + groups).sortedByDescending { it.chat in pinned } + follows
}

@Composable
fun ShareToChatScreen(postId: String) {
    val vm = hopViewModel(key = "share-$postId") { ShareToChatViewModel(it, postId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).testTag("share-to-chat")) {
        HopTopBar("Send in chat", onBack = nav::back)
        state.post?.let { p ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.page, vertical = 8.dp)
                    .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(p.author, 20.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(p.author.name, style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
                }
                Text(p.text.orEmpty(), style = HopTheme.type.callout, color = c.text, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Hairline()
        val targets = state.targets
        when {
            targets == null -> CenteredLoader()
            targets.isEmpty() -> EmptyState("No chats yet", "Follow someone or start a group first.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(targets, key = { it.chat }) { t ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = state.sending == null) { haptics.send(); vm.send(t) { nav.back() } }
                            .padding(horizontal = Space.page, vertical = 12.dp)
                            .testTag("share-target-${t.title}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (t) {
                            is ChatTarget.Person -> Avatar(t.profile, 40.dp)
                            is ChatTarget.InGroup -> GroupFace(t.group, 40.dp)
                        }
                        Spacer(Modifier.width(Space.m))
                        Column(Modifier.weight(1f)) {
                            Text(t.title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when (t) {
                                    is ChatTarget.Person -> "@${t.profile.handle}"
                                    is ChatTarget.InGroup -> "${t.group.members.size} people"
                                },
                                style = HopTheme.type.caption,
                                color = c.secondary,
                            )
                        }
                        if (state.sending == t.chat) social.hop.ui.components.ThinSpinner(16.dp, c.secondary)
                    }
                }
            }
        }
    }
}
