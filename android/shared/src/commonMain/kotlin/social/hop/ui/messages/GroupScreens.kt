package social.hop.ui.messages

import social.hop.platform.DeviceWords
import social.hop.media.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.hopLength
import social.hop.data.model.Group
import social.hop.data.model.GroupPhoto
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.media.ImageCodec
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.components.PillButton
import social.hop.ui.components.linkify
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

// ---- Shared pieces -------------------------------------------------------------

/** Decoded group photos by hash (the full image once it is on this phone). */
private val groupPhotoCache = social.hop.util.LruCache<String, ImageBitmap>(32)

/**
 * A group's photo: the tiny inline preview at once, the full (encrypted) image once
 * it is on this phone; asks peers for it if it isn't. Null if the group has none.
 */
@Composable
fun rememberGroupPhoto(photo: GroupPhoto?): ImageBitmap? {
    if (photo == null) return null
    val container = LocalAppContainer.current
    val preview = remember(photo.hash) {
        photo.preview.takeIf { it.isNotEmpty() }?.let { ImageCodec.decodeBytes(it, 96)?.asImageBitmap() }
    }
    val full by produceState(groupPhotoCache.get(photo.hash), photo.hash) {
        if (value != null) return@produceState
        suspend fun load(): ImageBitmap? {
            val bytes = runCatching { container.backend.chatMedia(photo.hash) }.getOrNull() ?: return null
            return withContext(Dispatchers.Default) { ImageCodec.decodeBytes(bytes, 640)?.asImageBitmap() }
        }
        var loaded = load()
        if (loaded == null) {
            val ready = async { container.backend.events.first { it is HopEvent.ImageReady && it.hash == photo.hash } }
            runCatching { container.backend.fetchChatMedia(photo.hash) }
            ready.await()
            loaded = load()
        }
        loaded?.let { groupPhotoCache.put(photo.hash, it) }
        value = loaded
    }
    return full ?: preview
}

/** A group's photo if it has one; otherwise two overlapping faces, the way a group reads at a glance. */
@Composable
fun GroupFace(group: Group, size: Dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val photo = rememberGroupPhoto(group.photo)
    if (photo != null) {
        Image(
            photo,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape).background(c.raised, CircleShape).testTag("group-photo"),
        )
        return
    }
    val faces = group.members.filterNot { it.isMe }.take(2).ifEmpty { group.members.take(1) }
    val small = size * 0.68f
    Box(modifier.size(size)) {
        faces.getOrNull(1)?.let { Avatar(it, small, Modifier.align(Alignment.TopEnd)) }
        faces.getOrNull(0)?.let {
            Box(
                Modifier
                    .align(if (faces.size > 1) Alignment.BottomStart else Alignment.Center)
                    .background(c.background, CircleShape)
                    .padding(2.dp),
            ) { Avatar(it, if (faces.size > 1) small else size) }
        }
    }
}

@Composable
internal fun GroupRow(group: Group, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}, muted: Boolean = false, preview: PreviewLine? = null) {
    val c = HopTheme.colors
    val now = LocalNow.current
    // A group I'm out of (left or removed) never shows an unread count.
    val count = if (group.iAmMember) group.unread else 0
    val unread = count > 0
    Column(Modifier.fillMaxWidth().combinedClickable(remember { MutableInteractionSource() }, ripple(), onLongClick = onLongClick, onClick = onClick).testTag("group-row-${group.name}")) {
        Row(Modifier.padding(horizontal = Space.page, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            GroupFace(group, 48.dp)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(group.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    Text(" · ${group.members.size}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
                    group.lastTs?.let { Text(" · ${Format.relative(it, now)}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1) }
                }
                PreviewText(preview ?: PreviewLine(null, null, group.lastText ?: "New group", false), unread, Modifier.padding(top = 2.dp))
            }
            trailing()
            // chat: how many are unread; neutral when the group is muted.
            if (unread) Spacer(Modifier.width(Space.m))
            social.hop.ui.components.CountBadge(count, quiet = muted, tag = "unread-group-${group.name}")
        }
        Hairline(Modifier.padding(start = Space.page + 48.dp + Space.m))
    }
}

/**
 * People you can add to a group: your friends (whom you can message), never strangers, minus [exclude]. A friend is
 * listed even when the hop count isn't known yet: being friends is what makes a DM, and a group, work.
 */
internal suspend fun reachablePeople(container: AppContainer, exclude: Set<String>): List<Profile> {
    val me = container.backend.me()
    return GroupPicker.candidates(container.backend.friends(me.feed), exclude)
}

object GroupPicker {
    /** Friends who aren't blocked, aren't me and aren't in [exclude], by name. */
    fun candidates(friends: List<Profile>, exclude: Set<String>): List<Profile> =
        friends
            .filter { !it.blocked && !it.isMe && it.feed !in exclude }
            .distinctBy { it.feed }
            .sortedBy { it.name.lowercase() }
}

internal fun matches(p: Profile, query: String): Boolean {
    val q = query.trim().removePrefix("@").lowercase()
    return q.isEmpty() || p.name.lowercase().contains(q) || p.handle.lowercase().contains(q)
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Space.page, vertical = Space.s)
            .background(c.raised, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Search, null, Modifier.size(16.dp), tint = c.secondary)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text("Search people within two hops", style = HopTheme.type.callout, color = c.tertiary)
            BasicTextField(query, onQuery, singleLine = true, textStyle = HopTheme.type.callout.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth().testTag("people-search"))
        }
    }
}

@Composable
private fun SelectRow(p: Profile, selected: Boolean, onToggle: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onToggle)
            .padding(horizontal = Space.page, vertical = 10.dp)
            .testTag("pick-${p.handle}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(p, 40.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("@${p.handle}" + (Format.hops(p.hop)?.let { " · $it" } ?: ""), style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1)
        }
        Box(
            Modifier
                .size(22.dp)
                .then(if (selected) Modifier.background(c.text, CircleShape) else Modifier.border(1.5.dp, c.tertiary, CircleShape)),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = c.background)
        }
    }
}

@Composable
private fun PickedStrip(picked: List<Profile>, onRemove: (Profile) -> Unit) {
    if (picked.isEmpty()) return
    val c = HopTheme.colors
    LazyRow(
        contentPadding = PaddingValues(horizontal = Space.page, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        modifier = Modifier.testTag("picked"),
    ) {
        items(picked, key = { it.feed }) { p ->
            Column(
                Modifier.width(56.dp).animateItem().clickable(remember { MutableInteractionSource() }, null) { onRemove(p) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    Avatar(p, 44.dp)
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp).size(18.dp).background(c.background, CircleShape).padding(2.dp).background(c.secondary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Close, "Remove", Modifier.size(9.dp), tint = c.background) }
                }
                Text(p.name.substringBefore(' '), style = HopTheme.type.caption, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
    Hairline()
}

// ---- New group -----------------------------------------------------------------

data class NewGroupState(
    val people: List<Profile>? = null,
    val picked: List<Profile> = emptyList(),
    val query: String = "",
    val naming: Boolean = false,
    val name: String = "",
    val creating: Boolean = false,
    val created: String? = null,
)

class NewGroupViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(NewGroupState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val people = runCatching { reachablePeople(container, emptySet()) }.getOrDefault(emptyList())
            _state.update { it.copy(people = people) }
        }
    }

    fun onQuery(q: String) = _state.update { it.copy(query = q) }
    fun onName(n: String) = _state.update { it.copy(name = n.take(Limits.GROUP_NAME_MAX)) }

    fun toggle(p: Profile) = _state.update { s ->
        when {
            s.picked.any { it.feed == p.feed } -> s.copy(picked = s.picked.filterNot { it.feed == p.feed })
            s.picked.size + 1 >= Limits.GROUP_MAX_MEMBERS -> { container.toast("A group holds up to ${Limits.GROUP_MAX_MEMBERS} people"); s }
            else -> s.copy(picked = s.picked + p, query = "")
        }
    }

    fun next() = _state.update { it.copy(naming = true) }
    fun backToPicking() = _state.update { it.copy(naming = false) }

    fun create() {
        val s = _state.value
        if (s.creating || s.picked.isEmpty() || s.name.isBlank()) return
        _state.update { it.copy(creating = true) }
        viewModelScope.launch {
            runCatching { container.backend.createGroup(s.name.trim(), s.picked.map { it.feed }) }
                .onSuccess { g -> _state.update { it.copy(creating = false, created = g.id) } }
                .onFailure { e -> _state.update { it.copy(creating = false) }; container.toast(e.friendly()) }
        }
    }
}

@Composable
fun NewGroupScreen() {
    val vm = hopViewModel { NewGroupViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(state.created) {
        state.created?.let { id ->
            nav.controller.popBackStack()
            nav.group(id)
        }
    }
    androidx.compose.ui.backhandler.BackHandler(enabled = state.naming, onBack = vm::backToPicking)

    Column(Modifier.fillMaxSize().background(c.background).imePadding().testTag("new-group-screen")) {
        if (!state.naming) {
            HopTopBar("New group", onBack = nav::back, actions = {
                PillButton("Next", vm::next, small = true, style = ButtonStyle.Ink, enabled = state.picked.isNotEmpty(), modifier = Modifier.padding(end = 8.dp).testTag("group-next"))
            })
            SearchField(state.query, vm::onQuery)
            PickedStrip(state.picked, vm::toggle)
            val people = state.people
            when {
                people == null -> CenteredLoader()
                people.isEmpty() -> EmptyState("No one to add yet", "Groups are for people within two hops. Add a few friends first.")
                else -> LazyColumn(Modifier.weight(1f)) {
                    item("hint") {
                        Text(
                            "Pick people within two hops. Everyone in the group can read it; the phones that carry it can't.",
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s),
                        )
                    }
                    items(people.filter { matches(it, state.query) }, key = { it.feed }) { p ->
                        SelectRow(p, state.picked.any { it.feed == p.feed }) { vm.toggle(p) }
                    }
                }
            }
        } else {
            HopTopBar("Name the group", onBack = vm::backToPicking, actions = {
                PillButton(if (state.creating) "Creating…" else "Create", vm::create, small = true, style = ButtonStyle.Accent, enabled = !state.creating && state.name.isNotBlank(), modifier = Modifier.padding(end = 8.dp).testTag("group-create"))
            })
            Column(Modifier.fillMaxWidth().padding(Space.page), horizontalAlignment = Alignment.CenterHorizontally) {
                val preview = Group("preview", state.name, state.picked, "", null, null, 0, true)
                GroupFace(preview, 72.dp)
                Spacer(Modifier.height(Space.l))
                Box(Modifier.fillMaxWidth().border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = Space.l, vertical = Space.m)) {
                    if (state.name.isEmpty()) Text("Group name", style = HopTheme.type.bodyLarge, color = c.tertiary)
                    BasicTextField(
                        state.name, vm::onName,
                        singleLine = true,
                        textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().testTag("group-name"),
                    )
                }
                Spacer(Modifier.height(Space.m))
                Text(
                    "You and ${state.picked.size} " + (if (state.picked.size == 1) "other" else "others") + ": " + state.picked.joinToString { it.name.substringBefore(' ') },
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

// ---- Group chat ----------------------------------------------------------------

data class GroupChatState(
    val group: Group? = null,
    val loading: Boolean = true,
    val error: String? = null,
    /** Deleted from this phone: the screen goes back to Messages. */
    val deleted: Boolean = false,
)

/** The group itself (name, members); the timeline is [ChatThreadViewModel]. */
class GroupChatViewModel(private val container: AppContainer, private val id: String) : ViewModel() {
    private val _state = MutableStateFlow(GroupChatState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events.filter { (it is HopEvent.GroupsChanged && (it.groupId == id || it.groupId.isEmpty())) || it is HopEvent.ProfilesChanged }.collect { load() }
        }
    }

    /** Deletes the chat of a group I'm no longer in, from this phone. */
    fun delete() {
        viewModelScope.launch {
            runCatching { container.backend.deleteGroupChat(id) }
                .onSuccess {
                    container.chatPrefs.setPinned(id, false)
                    container.chatPrefs.setMuted(id, false)
                    container.toast("Chat deleted")
                    _state.update { it.copy(deleted = true) }
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun load() {
        viewModelScope.launch {
            runCatching { container.backend.groups().firstOrNull { it.id == id } ?: throw social.hop.data.model.HopException.NotFound("This group is gone") }
                .onSuccess { g -> _state.update { it.copy(group = g, loading = false, error = null) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }
}

@Composable
fun GroupChatScreen(id: String) {
    val vm = hopViewModel(key = "group-$id") { GroupChatViewModel(it, id) }
    val thread = hopViewModel(key = "group-thread-$id") { ChatThreadViewModel(it, id) }
    val state by vm.state.collectAsStateWithLifecycle()
    val ts by thread.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val startGroupCall = social.hop.ui.call.rememberGroupCallStarter()
    var deleting by remember { mutableStateOf(false) }
    LaunchedEffect(state.deleted) {
        if (state.deleted) nav.controller.popBackStack(Routes.MESSAGES, inclusive = false)
    }

    ChatScaffold(modifier = Modifier.testTag("group-chat"), header = {
        if (ts.searchOpen) {
            ChatSearchBar(ts, thread::onQuery, onOlder = { thread.step(older = true) }, onNewer = { thread.step(older = false) }, onClose = thread::closeSearch)
        } else {
            val typing = state.group?.let { g ->
                social.hop.data.ChatTyping.label(ts.typing.mapNotNull { f -> g.members.firstOrNull { it.feed == f }?.name?.substringBefore(' ') }, group = true)
            }
            GroupHeader(state.group, typing, onBack = nav::back, onInfo = { nav.go(Routes.groupInfo(id)) }, onCall = { video -> state.group?.let { startGroupCall(it, video) } }, onSearch = thread::openSearch)
        }
    }) {
        if (state.group?.iAmMember == true) social.hop.ui.call.OngoingGroupCallBanner(id)
        when {
            state.loading || (ts.loading && state.group != null) -> Box(Modifier.weight(1f)) { CenteredLoader() }
            state.group == null -> Box(Modifier.weight(1f)) { EmptyState("Group not found", state.error ?: "It may have been left on ${DeviceWords.thisDevice}.") }
            else -> ChatThread(
                thread,
                ts,
                enabled = state.group?.iAmMember == true,
                modifier = Modifier.weight(1f).testTag("group-messages"),
                members = state.group?.members.orEmpty(),
                intro = { GroupIntro(state.group!!) },
                footer = when {
                    // chat: out of the group, the history stays, read-only; deleting it is a separate step.
                    state.group?.iAmMember == false -> {
                        {
                            Hairline()
                            Column(
                                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.l, vertical = Space.m).testTag("group-read-only"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(exitNote(state.group!!), style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
                                Text(
                                    "Delete chat",
                                    style = HopTheme.type.label,
                                    color = c.danger,
                                    modifier = Modifier.padding(top = Space.xs).clip(RoundedCornerShape(50)).clickable { deleting = true }.padding(horizontal = 12.dp, vertical = 6.dp).testTag("group-delete-chat"),
                                )
                            }
                        }
                    }
                    // 0.6 announcement mode: only admins write; everyone can still react.
                    state.group?.canSend == false -> {
                        {
                            Hairline()
                            Text(
                                "Only admins can send messages",
                                style = HopTheme.type.callout,
                                color = c.secondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(Space.l).testTag("admins-only-send"),
                            )
                        }
                    }
                    else -> null
                },
            )
        }
    }
    if (deleting) {
        state.group?.let { g -> DeleteChatSheet(g.name, onDismiss = { deleting = false }) { deleting = false; vm.delete() } }
    }
}

@Composable
private fun GroupHeader(group: Group?, typing: String?, onBack: () -> Unit, onInfo: () -> Unit, onCall: (video: Boolean) -> Unit, onSearch: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.background(c.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(HopIcons.Back, "Back", onBack)
            if (group != null) {
                Row(
                    Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, null, onClick = onInfo).testTag("group-header"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GroupFace(group, 34.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(group.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // chat: "Aria is typing…" while someone types, else who's in the group.
                        Text(
                            typing ?: group.members.sortedBy { !it.isMe }.joinToString { if (it.isMe) "You" else it.name.substringBefore(' ') },
                            style = HopTheme.type.caption,
                            color = if (typing != null) c.accentText else c.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (typing != null) Modifier.testTag("chat-typing") else Modifier,
                        )
                    }
                }
                ChatMoreButton(group.id, onSearch)
                if (group.iAmMember && group.members.size > 1) {
                    social.hop.ui.jam.JamHeaderButton(group.id, Modifier.testTag("group-jam-top"))
                    HopIconButton(HopIcons.Phone, "Voice call", { onCall(false) }, modifier = Modifier.testTag("group-call-voice"))
                    HopIconButton(HopIcons.Video, "Video call", { onCall(true) }, modifier = Modifier.testTag("group-call-video"))
                }
                HopIconButton(HopIcons.Info, "Group info", onInfo, modifier = Modifier.testTag("group-info"))
            }
        }
        Hairline()
    }
}

@Composable
private fun GroupIntro(group: Group) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        GroupFace(group, 64.dp)
        Spacer(Modifier.size(10.dp))
        Text(group.name, style = HopTheme.type.title, color = c.text)
        Text(if (group.members.size == 1) "1 person" else "${group.members.size} people", style = HopTheme.type.callout, color = c.secondary)
        if (group.description.isNotBlank()) {
            Text(
                group.description,
                style = HopTheme.type.callout,
                color = c.text,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Space.s, start = Space.page, end = Space.page).widthIn(max = 320.dp),
            )
        }
        Spacer(Modifier.size(12.dp))
        Text(
            "Sealed for the people in this group. Phones in between carry it but can't open it.",
            style = HopTheme.type.caption,
            color = c.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 280.dp),
        )
    }
}

// ---- Add people ----------------------------------------------------------------

class GroupAddViewModel(private val container: AppContainer, private val id: String) : ViewModel() {
    val people = MutableStateFlow<List<Profile>?>(null)
    val picked = MutableStateFlow<List<Profile>>(emptyList())
    val query = MutableStateFlow("")
    val done = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            val g = runCatching { container.backend.groups().firstOrNull { it.id == id } }.getOrNull()
            val existing = g?.members?.map { it.feed }?.toSet().orEmpty()
            people.value = runCatching { reachablePeople(container, existing) }.getOrDefault(emptyList())
        }
    }

    fun toggle(p: Profile) = picked.update { l -> if (l.any { it.feed == p.feed }) l.filterNot { it.feed == p.feed } else l + p }

    fun add() = viewModelScope.launch {
        val l = picked.value
        if (l.isEmpty()) return@launch
        runCatching { container.backend.groupAdd(id, l.map { it.feed }) }
            .onSuccess { done.value = true }
            .onFailure { e -> container.toast(e.friendly()) }
    }
}

@Composable
fun GroupAddScreen(id: String) {
    val vm = hopViewModel(key = "groupAdd-$id") { GroupAddViewModel(it, id) }
    val people by vm.people.collectAsStateWithLifecycle()
    val picked by vm.picked.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    LaunchedEffect(done) { if (done) nav.back() }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).imePadding()) {
        HopTopBar("Add people", onBack = nav::back, actions = {
            PillButton("Add", { vm.add() }, small = true, style = ButtonStyle.Ink, enabled = picked.isNotEmpty(), modifier = Modifier.padding(end = 8.dp).testTag("group-add-confirm"))
        })
        SearchField(query, { vm.query.value = it })
        PickedStrip(picked, vm::toggle)
        val list = people
        when {
            list == null -> CenteredLoader()
            list.isEmpty() -> EmptyState("Everyone's here", "Everyone within two hops is already in this group.")
            else -> LazyColumn(Modifier.weight(1f)) {
                items(list.filter { matches(it, query) }, key = { it.feed }) { p ->
                    SelectRow(p, picked.any { it.feed == p.feed }) { vm.toggle(p) }
                }
            }
        }
    }
}
