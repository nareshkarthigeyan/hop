package social.hop.ui.messages.info

import social.hop.ui.str
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.messages.ChatJump
import social.hop.ui.messages.ChatRefresh
import social.hop.ui.messages.SerialReload
import social.hop.ui.messages.WallpaperSheet
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

/** How many recent messages the info page looks through. */
private const val INFO_SCAN = 2_000

data class ChatSharedState(val items: List<ChatItem> = emptyList(), val me: Profile? = null, val loaded: Boolean = false)

/** The chat's own messages, for the info page's tabs; reloads when the chat changes. */
class ChatSharedViewModel(private val container: AppContainer, val chat: String) : ViewModel() {
    private val _state = MutableStateFlow(ChatSharedState())
    val state = _state.asStateFlow()
    private val reloads = SerialReload(viewModelScope) {
        val me = _state.value.me ?: runCatching { container.backend.me() }.getOrNull()
        runCatching { container.backend.chatMessages(chat, INFO_SCAN) }
            .onSuccess { m -> _state.update { it.copy(items = m, me = me, loaded = true) } }
            .onFailure { _state.update { it.copy(me = me, loaded = true) } }
    }

    init {
        reloads.request()
        viewModelScope.launch {
            container.backend.events.collect { e -> if (ChatRefresh.concerns(chat, e)) reloads.request() }
        }
        viewModelScope.launch {
            social.hop.ui.messages.ChatApps.changed.collect { if (it == chat) reloads.request() }
        }
    }

    fun reload() = reloads.request()
}

/** Opens [chat] at message [id]: back to it if it's the screen underneath, else a fresh visit. */
fun Navigator.openChatAt(chat: String, id: String) {
    ChatJump.request(chat, id)
    val prev = controller.previousBackStackEntry
    val arg = prev?.arguments.let { it.str("feed") ?: it.str("id") }
    val under = prev?.destination?.route.let { it == Routes.CHAT || it == Routes.GROUP } && arg == chat
    if (under) back() else go(if (ChatIds.isGroup(chat)) Routes.group(chat) else Routes.chat(chat))
}

/** The tabs (Media, Files, Links, Splits, Lists) as items of an info page's list. */
@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.chatInfoTabs(ctx: ChatInfoContext, selectedId: String?, onSelect: (String) -> Unit) {
    val visible = ChatInfoTabs.visible(ctx)
    val selected = ChatInfoTabs.selected(selectedId, visible) ?: return
    val counts = visible.associate { it.id to it.count(ctx) }
    item("info-rows") { ChatInfoRows(ctx) }
    stickyHeader("info-tabbar") { ChatInfoTabBar(visible, selected, counts) { onSelect(it.id) } }
    with(selected) { content(ctx) }
    item("info-tabs-end") { Spacer(Modifier.height(Space.xxl)) }
}

/** The actions every info page gives its tabs. */
@Composable
fun rememberChatInfoActions(chat: String): ChatInfoActions {
    val nav = LocalNavigator.current
    return androidx.compose.runtime.remember(chat, nav) {
        ChatInfoActions(showInChat = { id -> nav.openChatAt(chat, id) }, openLink = { nav.browser(it) })
    }
}

/**
 * A private chat's info page (tap the name at the top of the chat): the person, quick actions
 * (profile, mute, wallpaper), then everything shared in the chat, in tabs.
 */
@Composable
fun ChatInfoScreen(feed: String) {
    val container = LocalAppContainer.current
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val shared = hopViewModel(key = "chat-shared-$feed") { ChatSharedViewModel(it, feed) }
    val state by shared.state.collectAsStateWithLifecycle()
    val peerState = androidx.compose.runtime.produceState<Profile?>(null, feed) { value = runCatching { container.backend.profile(feed) }.getOrNull() }
    val peer = peerState.value
    val muted by container.chatPrefs.muted.collectAsStateWithLifecycle()
    var wallpaper by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf<String?>(null) }
    val actions = rememberChatInfoActions(feed)

    Column(Modifier.fillMaxSize().background(c.background).testTag("chat-info-screen")) {
        HopTopBar("Chat info", onBack = nav::back)
        if (peer == null || !state.loaded) {
            CenteredLoader()
            return@Column
        }
        val ctx = ChatInfoContext(feed, state.items, state.me, actions = actions)
        LazyColumn(Modifier.weight(1f)) {
            item("head") {
                Column(Modifier.fillMaxWidth().padding(top = Space.xl, bottom = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(peer, 96.dp)
                    Spacer(Modifier.height(Space.m))
                    Text(peer.name, style = HopTheme.type.title, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = Space.page).testTag("chat-info-name"))
                    Text(
                        "@${peer.handle}" + (Format.hops(peer.hop)?.let { " · $it" } ?: ""),
                        style = HopTheme.type.callout,
                        color = c.secondary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.height(Space.l))
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        QuickAction(HopIcons.People, "Profile", "chat-info-profile") { nav.profile(peer.feed) }
                        val isMuted = feed in muted
                        QuickAction(if (isMuted) HopIcons.Bell else HopIcons.BellOff, if (isMuted) "Unmute" else "Mute", "chat-info-mute") {
                            container.chatPrefs.setMuted(feed, !isMuted)
                            container.toast(if (isMuted) "Notifications on" else "Muted. No notifications from this chat")
                        }
                        QuickAction(HopIcons.Palette, "Wallpaper", "chat-info-wallpaper") { wallpaper = true }
                    }
                }
                Hairline()
            }
            chatInfoTabs(ctx, tab) { tab = it }
        }
    }
    if (wallpaper) WallpaperSheet(feed) { wallpaper = false }
}

/**
 * Rows under an info page's header, above the tabs (private chats and groups), such as this
 * chat's reminders. Each draws nothing when it has nothing to say.
 */
@Composable
fun ChatInfoRows(ctx: ChatInfoContext) {
    social.hop.ui.messages.ChatReminders(ctx.chat, ctx.actions.showInChat)
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Column(
        Modifier
            .width(88.dp)
            .background(c.raised, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = c.text) }
        Spacer(Modifier.height(4.dp))
        Text(label, style = HopTheme.type.caption, color = c.text, maxLines = 1)
    }
}
