package social.hop.ui.messages

import social.hop.ui.common.LocalAppContainer
import social.hop.ui.tabSwipe
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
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
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatPreview
import social.hop.data.model.ChatTick
import social.hop.data.model.Conversation
import social.hop.data.model.Group
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.ErrorState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopRefreshBox
import social.hop.ui.components.HopTabs
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.components.PersonRow
import social.hop.ui.components.UnreadDot
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

/** A row in Messages: a one-to-one conversation or a group. */
sealed interface Inbox {
    val key: String
    /** The chat id (feed id or group id). */
    val chat: String
    val ts: Long
    data class Direct(val convo: Conversation) : Inbox {
        override val key get() = "dm-" + convo.peer.feed
        override val chat get() = convo.peer.feed
        override val ts get() = convo.lastTs
    }
    data class InGroup(val group: Group) : Inbox {
        override val key get() = "group-" + group.id
        override val chat get() = group.id
        override val ts get() = group.lastTs ?: 0L
    }
}

/** The tabs over the messages list. */
enum class InboxTab(val label: String, val tag: String) {
    All("All", "messages-tab-all"),
    Direct("DMs", "messages-tab-dms"),
    Groups("Groups", "messages-tab-groups"),
}

/** [rows] (already pinned-first, newest-first) narrowed to [tab]; the order is kept. */
fun filterInbox(rows: List<Inbox>, tab: InboxTab): List<Inbox> = when (tab) {
    InboxTab.All -> rows
    InboxTab.Direct -> rows.filterIsInstance<Inbox.Direct>()
    InboxTab.Groups -> rows.filterIsInstance<Inbox.InGroup>()
}

data class MessagesState(
    val conversations: List<Conversation> = emptyList(),
    val groups: List<Group> = emptyList(),
    /** 0.4 inbox lines (resolved last message, unread, tick), by chat id. */
    val previews: Map<String, ChatPreview> = emptyMap(),
    val pinned: Set<String> = emptySet(),
    val muted: Set<String> = emptySet(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    /** Kept in the ViewModel, so it survives opening a chat and coming back. */
    val tab: InboxTab = InboxTab.All,
) {
    /** The rows of the selected tab. */
    val shown: List<Inbox> get() = filterInbox(inbox, tab)

    val inbox: List<Inbox> get() {
        val direct = conversations.map { c ->
            val p = previews[c.peer.feed]
            Inbox.Direct(if (p == null) c else c.copy(lastText = p.lastText ?: c.lastText, lastTs = p.lastTs ?: c.lastTs, unread = p.unread))
        }
        val inGroups = groups.filter { it.iAmMember }.map { g ->
            val p = previews[g.id]
            Inbox.InGroup(if (p == null) g else g.copy(lastText = p.lastText ?: g.lastText, lastTs = p.lastTs ?: g.lastTs, unread = p.unread))
        }
        // Pinned chats first, then newest first.
        return (direct + inGroups).sortedWith(compareByDescending<Inbox> { it.chat in pinned }.thenByDescending { it.ts })
    }
}

class MessagesViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(MessagesState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events.filter { it is HopEvent.MessagesChanged || it is HopEvent.GroupsChanged }.collect { load(silent = true) }
        }
        viewModelScope.launch { container.chatPrefs.pinned.collect { p -> _state.update { it.copy(pinned = p) } } }
        viewModelScope.launch { container.chatPrefs.muted.collect { m -> _state.update { it.copy(muted = m) } } }
    }

    fun load(silent: Boolean = false, refreshing: Boolean = false) {
        if (refreshing) _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            runCatching {
                Triple(
                    container.backend.conversations(),
                    runCatching { container.backend.groups() }.getOrDefault(emptyList()),
                    runCatching { container.backend.chatPreviews() }.getOrDefault(emptyList()),
                )
            }
                .onSuccess { (convos, groups, previews) ->
                    if (refreshing) kotlinx.coroutines.delay((650 - (System.currentTimeMillis() - t0)).coerceAtLeast(0))
                    // A private chat with only 0.4 messages has no 0.3 conversation row yet.
                    val missing = previews.filter { p -> !ChatIds.isGroup(p.chat) && convos.none { it.peer.feed == p.chat } && p.lastTs != null }
                    val extra = missing.mapNotNull { p ->
                        runCatching { container.backend.profile(p.chat) }.getOrNull()?.let { Conversation(it, p.lastText.orEmpty(), p.lastTs!!, p.unread) }
                    }
                    _state.update {
                        it.copy(conversations = convos + extra, groups = groups, previews = previews.associateBy { p -> p.chat }, loading = false, refreshing = false, error = null)
                    }
                }
                .onFailure { e -> _state.update { it.copy(loading = false, refreshing = false, error = if (silent) it.error else e.friendly()) } }
        }
    }

    fun selectTab(tab: InboxTab) = _state.update { it.copy(tab = tab) }

    fun togglePin(chat: String) = container.chatPrefs.setPinned(chat, chat !in container.chatPrefs.pinned.value)
    fun toggleMute(chat: String) = container.chatPrefs.setMuted(chat, chat !in container.chatPrefs.muted.value)
}

@Composable
fun MessagesScreen() {
    val vm = hopViewModel { MessagesViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val haptics = social.hop.util.rememberHaptics()
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        vm.load(silent = true)
        onPauseOrDispose { }
    }
    // Sideways swipes walk All, DMs, Groups, and then on to the next tab; arriving here opens the right one.
    val swipe = LocalAppContainer.current.tabSwipe
    androidx.compose.runtime.LaunchedEffect(Unit) {
        swipe.inboxTab.collect { i ->
            if (i != null) {
                vm.selectTab(InboxTab.entries[i.coerceIn(0, InboxTab.entries.lastIndex)])
                swipe.inboxTab.value = null
            }
        }
    }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).tabSwipe(Routes.MESSAGES, state.tab.ordinal)) {
        HopTopBar("Messages", actions = {
            HopIconButton(HopIcons.People, "New group", { nav.go(Routes.NEW_GROUP) }, modifier = Modifier.testTag("new-group"))
            HopIconButton(HopIcons.Pen, "New message", { nav.go(Routes.NEW_MESSAGE) })
        })
        when {
            state.loading -> CenteredLoader()
            state.error != null && state.inbox.isEmpty() -> ErrorState(state.error!!, { vm.load() })
            else -> HopRefreshBox(state.refreshing, { vm.load(refreshing = true) }) {
                LazyColumn(Modifier.fillMaxSize().testTag("conversations")) {
                    stickyHeader("tabs") {
                        HopTabs(
                            InboxTab.entries.map { it.label },
                            state.tab.ordinal,
                            onSelect = { haptics.select(); swipe.pick(Routes.MESSAGES, it); vm.selectTab(InboxTab.entries[it]) },
                            tags = InboxTab.entries.map { it.tag },
                        )
                    }
                    item("privacy") { PrivacyNote() }
                    if (state.shown.isEmpty()) {
                        item("empty-${state.tab.name}") {
                            when (state.tab) {
                                InboxTab.Groups -> EmptyState(
                                    "No groups yet",
                                    "Start a group with people within two hops. Only members can read it.",
                                    action = "New group",
                                    onAction = { nav.go(Routes.NEW_GROUP) },
                                )
                                InboxTab.Direct -> EmptyState(
                                    "No direct messages yet",
                                    "Message anyone within two hops. Only you and they can read it; the friends who carry it can't.",
                                    action = "New message",
                                    onAction = { nav.go(Routes.NEW_MESSAGE) },
                                )
                                InboxTab.All -> EmptyState(
                                    "No messages yet",
                                    "Message anyone within two hops. Only you and they can read it; the friends who carry it can't.",
                                    action = "New message",
                                    onAction = { nav.go(Routes.NEW_MESSAGE) },
                                )
                            }
                        }
                    }
                    items(state.shown, key = { it.key }) { row ->
                        InboxRow(
                            row,
                            pinned = row.chat in state.pinned,
                            muted = row.chat in state.muted,
                            tick = state.previews[row.chat]?.lastTick,
                            onOpen = { if (row is Inbox.Direct) nav.chat(row.chat) else nav.group(row.chat) },
                            onPin = { vm.togglePin(row.chat) },
                            onMute = { vm.toggleMute(row.chat) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyNote() {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(HopIcons.Lock, null, Modifier.size(14.dp), tint = c.secondary)
        Spacer(Modifier.width(8.dp))
        Text(
            "Messages are sealed for one person. Friends' phones carry them without being able to read them.",
            style = HopTheme.type.caption,
            color = c.secondary,
        )
    }
    Hairline()
}

/** A chat in the list; long-press to pin or mute it. */
@Composable
private fun InboxRow(row: Inbox, pinned: Boolean, muted: Boolean, tick: ChatTick?, onOpen: () -> Unit, onPin: () -> Unit, onMute: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val haptics = social.hop.util.rememberHaptics()
    val c = HopTheme.colors
    val onLong = { haptics.longPress(); menu = true }
    val marks: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tick != null) Ticks(tick, Modifier.padding(start = 6.dp))
            if (muted) Icon(HopIcons.BellOff, "Muted", Modifier.padding(start = 6.dp).size(15.dp).testTag("muted-${row.chat}"), tint = c.tertiary)
            if (pinned) Icon(HopIcons.Pin, "Pinned", Modifier.padding(start = 6.dp).size(15.dp).testTag("pinned-${row.chat}"), tint = c.tertiary)
        }
    }
    Box {
        when (row) {
            is Inbox.Direct -> ConversationRow(row.convo, onOpen, onLong, marks)
            is Inbox.InGroup -> GroupRow(row.group, onOpen, onLong, marks)
        }
        social.hop.ui.components.HopMenu(menu, { menu = false }) {
            social.hop.ui.components.HopMenuItem(if (pinned) "Unpin" else "Pin to top", HopIcons.Pin) { menu = false; onPin() }
            social.hop.ui.components.HopMenuItem(if (muted) "Unmute" else "Mute notifications", HopIcons.BellOff) { menu = false; onMute() }
        }
    }
}

@Composable
private fun ConversationRow(convo: Conversation, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    val c = HopTheme.colors
    val now = LocalNow.current
    val unread = convo.unread > 0
    Column(Modifier.fillMaxWidth().combinedClickable(remember { MutableInteractionSource() }, ripple(), onLongClick = onLongClick, onClick = onClick).testTag("conversation-${convo.peer.handle}")) {
        Row(Modifier.padding(horizontal = Space.page, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(convo.peer, 48.dp)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(convo.peer.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    Text(" @${convo.peer.handle}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    Text(" · ${Format.relative(convo.lastTs, now)}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
                }
                Text(
                    convo.lastText,
                    style = HopTheme.type.callout.copy(fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal),
                    color = if (unread) c.text else c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            trailing()
            if (unread) {
                Spacer(Modifier.width(Space.m))
                UnreadDot()
            }
        }
        Hairline(Modifier.padding(start = Space.page + 48.dp + Space.m))
    }
}

class NewMessageViewModel(private val container: AppContainer) : ViewModel() {
    val people = MutableStateFlow<List<Profile>?>(null)

    init {
        viewModelScope.launch {
            people.value = runCatching {
                val me = container.backend.me()
                (container.backend.following(me.feed) + container.backend.suggestions(50))
                    .filter { it.reachable && !it.isMe }
                    .distinctBy { it.feed }
            }.getOrDefault(emptyList())
        }
    }
}

@Composable
fun NewMessageScreen() {
    val vm = hopViewModel { NewMessageViewModel(it) }
    val people by vm.people.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
        HopTopBar("New message", onBack = nav::back)
        val list = people
        when {
            list == null -> CenteredLoader()
            list.isEmpty() -> EmptyState("No one to message yet", "Follow someone first. You can message anyone within two hops.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.feed }) { p ->
                    PersonRow(p, onClick = {
                        nav.controller.popBackStack()
                        nav.chat(p.feed)
                    }, onFollow = null, context = Format.hops(p.hop), showBio = false)
                }
            }
        }
    }
}
