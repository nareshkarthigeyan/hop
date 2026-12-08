package social.hop.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.hopLength
import social.hop.data.model.Group
import social.hop.data.model.GroupMessage
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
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
import social.hop.ui.components.UnreadDot
import social.hop.ui.components.linkify
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

// ---- Shared pieces -------------------------------------------------------------

/** Two overlapping faces for a group, the way a group reads at a glance. */
@Composable
fun GroupFace(group: Group, size: Dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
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
internal fun GroupRow(group: Group, onClick: () -> Unit) {
    val c = HopTheme.colors
    val now = LocalNow.current
    val unread = group.unread > 0
    Column(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick).testTag("group-row-${group.name}")) {
        Row(Modifier.padding(horizontal = Space.page, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            GroupFace(group, 48.dp)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(group.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    Text(" · ${group.members.size}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
                    group.lastTs?.let { Text(" · ${Format.relative(it, now)}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1) }
                }
                Text(
                    group.lastText ?: "New group",
                    style = HopTheme.type.callout.copy(fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal),
                    color = if (unread) c.text else c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (unread) {
                Spacer(Modifier.width(Space.m))
                UnreadDot()
            }
        }
        Hairline(Modifier.padding(start = Space.page + 48.dp + Space.m))
    }
}

/** People you can add: anyone within two hops who isn't already in. */
internal suspend fun reachablePeople(container: AppContainer, exclude: Set<String>): List<Profile> {
    val me = container.backend.me()
    return (container.backend.following(me.feed) + container.backend.followers(me.feed) + container.backend.suggestions(50))
        .filter { it.reachable && !it.isMe && it.feed !in exclude }
        .distinctBy { it.feed }
        .sortedWith(compareBy({ it.hop ?: 9 }, { it.name.lowercase() }))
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
            Text("@${p.handle}" + (Format.hops(p.hop)?.let { " · $it" } ?: ""), style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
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
    androidx.activity.compose.BackHandler(enabled = state.naming, onBack = vm::backToPicking)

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
                people.isEmpty() -> EmptyState("No one to add yet", "Groups are for people within two hops. Follow a few friends first.")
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
                Box(Modifier.fillMaxWidth().border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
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
    val messages: List<GroupMessage> = emptyList(),
    val pending: List<GroupMessage> = emptyList(),
    val draft: String = "",
    val loading: Boolean = true,
    val error: String? = null,
) {
    val all: List<GroupMessage> get() = messages + pending.filter { p -> messages.none { it.id == p.id } }
    val canSend: Boolean get() = group?.iAmMember == true && draft.isNotBlank() && draft.trim().hopLength() <= Limits.DM_MAX_CHARS
}

class GroupChatViewModel(private val container: AppContainer, private val id: String) : ViewModel() {
    private val _state = MutableStateFlow(GroupChatState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events.filter { (it is HopEvent.GroupsChanged && it.groupId == id) || it is HopEvent.ProfilesChanged }.collect { load() }
        }
    }

    fun load() {
        viewModelScope.launch {
            runCatching {
                val g = container.backend.groups().firstOrNull { it.id == id } ?: throw social.hop.data.model.HopException.NotFound("This group is gone")
                g to container.backend.groupMessages(id, 500)
            }
                .onSuccess { (g, m) -> _state.update { it.copy(group = g, messages = m, loading = false, error = null) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }

    fun onDraft(t: String) = _state.update { it.copy(draft = t) }

    fun send() {
        val s = _state.value
        if (!s.canSend) return
        val text = s.draft.trim()
        val me = s.group?.members?.firstOrNull { it.isMe } ?: return
        val temp = GroupMessage("pending-${System.nanoTime()}", me, true, text, null, container.clock())
        _state.update { it.copy(draft = "", pending = it.pending + temp) }
        viewModelScope.launch {
            runCatching { container.backend.sendGroupMessage(id, text) }
                .onSuccess { sent -> _state.update { st -> st.copy(pending = st.pending - temp, messages = if (st.messages.any { it.id == sent.id }) st.messages else st.messages + sent) } }
                .onFailure { e -> _state.update { it.copy(pending = it.pending - temp, draft = text) }; container.toast(e.friendly()) }
        }
    }
}

@Composable
fun GroupChatScreen(id: String) {
    val vm = hopViewModel(key = "group-$id") { GroupChatViewModel(it, id) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    val list = rememberLazyListState()
    val messages = state.all
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(0) }

    Column(Modifier.fillMaxSize().background(c.background).imePadding().testTag("group-chat")) {
        GroupHeader(state.group, onBack = nav::back, onInfo = { nav.go(Routes.groupInfo(id)) })
        Box(Modifier.weight(1f)) {
            when {
                state.loading -> CenteredLoader()
                state.group == null -> EmptyState("Group not found", state.error ?: "It may have been left on this phone.")
                else -> LazyColumn(
                    Modifier.fillMaxSize().testTag("group-messages"),
                    state = list,
                    reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = Space.page, vertical = 12.dp),
                ) {
                    val reversed = messages.asReversed()
                    itemsIndexed(reversed, key = { _, m -> m.id }) { i, m ->
                        val older = reversed.getOrNull(i + 1)
                        val newer = reversed.getOrNull(i - 1)
                        fun same(a: GroupMessage?, b: GroupMessage) = a != null && a.event == null && b.event == null && a.author.feed == b.author.feed && kotlin.math.abs(a.ts - b.ts) <= 10 * 60_000
                        val startsGroup = !same(older, m)
                        val endsGroup = !same(newer, m)
                        val showTime = older == null || m.ts - older.ts > 30 * 60_000
                        Column(Modifier.fillMaxWidth().animateItem()) {
                            if (showTime) TimeDivider(m.ts)
                            if (m.event != null) SystemLine(m.event) else GroupBubble(m, startsGroup, endsGroup, pending = m.id.startsWith("pending-"))
                        }
                    }
                    item("intro") { GroupIntro(state.group!!) }
                }
            }
        }
        if (state.group?.iAmMember == false) {
            Hairline()
            Text("You left this group.", style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(Space.l))
        } else {
            Composer(
                draft = state.draft,
                enabled = state.group != null,
                canSend = state.canSend,
                onDraft = vm::onDraft,
                onSend = { haptics.send(); vm.send() },
                members = state.group?.members.orEmpty(),
            )
        }
    }
}

@Composable
private fun GroupHeader(group: Group?, onBack: () -> Unit, onInfo: () -> Unit) {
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
                        Text(
                            group.members.sortedBy { !it.isMe }.joinToString { if (it.isMe) "You" else it.name.substringBefore(' ') },
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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

@Composable
private fun SystemLine(text: String) {
    Text(
        text,
        style = HopTheme.type.caption,
        color = HopTheme.colors.secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("system-line"),
    )
}

@Composable
private fun GroupBubble(m: GroupMessage, startsGroup: Boolean, endsGroup: Boolean, pending: Boolean) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val onMention: (String) -> Unit = { nav.search("@$it") }
    val big = 20.dp
    val small = 6.dp
    val shape = if (m.fromMe) {
        RoundedCornerShape(topStart = big, topEnd = if (startsGroup) big else small, bottomEnd = if (endsGroup) big else small, bottomStart = big)
    } else {
        RoundedCornerShape(topStart = if (startsGroup) big else small, topEnd = big, bottomEnd = big, bottomStart = if (endsGroup) big else small)
    }
    if (m.fromMe) {
        Row(Modifier.fillMaxWidth().padding(top = if (startsGroup) 8.dp else 2.dp), horizontalArrangement = Arrangement.End) {
            Text(
                remember(m.text, c) { linkify(m.text.orEmpty(), c.background, onMention) },
                style = HopTheme.type.body,
                color = c.background,
                modifier = Modifier
                    .widthIn(max = 290.dp)
                    .background(c.text.copy(alpha = if (pending) 0.6f else 1f), shape)
                    .padding(horizontal = 14.dp, vertical = 9.dp)
                    .testTag("bubble-me"),
            )
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = if (startsGroup) 8.dp else 2.dp), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.width(28.dp)) { if (endsGroup) Avatar(m.author, 28.dp) }
        Spacer(Modifier.width(8.dp))
        Column {
            if (startsGroup) {
                Text(m.author.name, style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = c.secondary, modifier = Modifier.padding(start = 12.dp, bottom = 3.dp).testTag("sender-name"))
            }
            Text(
                remember(m.text, c) { linkify(m.text.orEmpty(), c.text, onMention) },
                style = HopTheme.type.body,
                color = c.text,
                modifier = Modifier
                    .widthIn(max = 260.dp)
                    .background(c.raised, shape)
                    .padding(horizontal = 14.dp, vertical = 9.dp)
                    .testTag("bubble-them"),
            )
        }
    }
}

// ---- Group info ----------------------------------------------------------------

class GroupInfoViewModel(private val container: AppContainer, private val id: String) : ViewModel() {
    val group = MutableStateFlow<Group?>(null)
    val me = MutableStateFlow<String?>(null)
    val left = MutableStateFlow(false)

    init {
        load()
        viewModelScope.launch { container.backend.events.filter { it is HopEvent.GroupsChanged && it.groupId == id }.collect { load() } }
    }

    fun load() = viewModelScope.launch {
        me.value = runCatching { container.backend.me().feed }.getOrNull()
        group.value = runCatching { container.backend.groups().firstOrNull { it.id == id } }.getOrNull()
    }

    private fun act(done: String? = null, block: suspend () -> Unit) = viewModelScope.launch {
        runCatching { block() }.onSuccess { done?.let(container::toast); load() }.onFailure { e -> container.toast(e.friendly()) }
    }

    fun rename(name: String) = act("Renamed") { container.backend.groupRename(id, name.trim().take(Limits.GROUP_NAME_MAX)) }
    fun remove(p: Profile) = act("${p.name.substringBefore(' ')} removed") { container.backend.groupRemove(id, listOf(p.feed)) }
    fun leave() = act { container.backend.leaveGroup(id); left.value = true }
}

@Composable
fun GroupInfoScreen(id: String) {
    val vm = hopViewModel(key = "groupInfo-$id") { GroupInfoViewModel(it, id) }
    val group by vm.group.collectAsStateWithLifecycle()
    val me by vm.me.collectAsStateWithLifecycle()
    val left by vm.left.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(left) {
        if (left) {
            nav.controller.popBackStack(Routes.MESSAGES, inclusive = false)
        }
    }
    var renaming by remember { mutableStateOf(false) }
    var name by remember(group?.name) { mutableStateOf(group?.name.orEmpty()) }
    var confirmLeave by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(c.background).imePadding().testTag("group-info-screen")) {
        HopTopBar("Group info", onBack = nav::back)
        val g = group ?: return@Column CenteredLoader()
        val isAdmin = me != null && g.admin == me
        LazyColumn(Modifier.weight(1f)) {
            item("head") {
                Column(Modifier.fillMaxWidth().padding(vertical = Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                    GroupFace(g, 80.dp)
                    Spacer(Modifier.height(Space.m))
                    if (renaming) {
                        Row(Modifier.padding(horizontal = Space.page), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
                                BasicTextField(name, { name = it.take(Limits.GROUP_NAME_MAX) }, singleLine = true, textStyle = HopTheme.type.headline.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth().testTag("rename-field"))
                            }
                            Spacer(Modifier.width(Space.s))
                            PillButton("Save", { vm.rename(name); renaming = false }, small = true, enabled = name.isNotBlank(), modifier = Modifier.testTag("rename-save"))
                        }
                    } else {
                        Text(g.name, style = HopTheme.type.title, color = c.text, modifier = Modifier.testTag("group-title"))
                        Text("${g.members.size} people · sealed for members", style = HopTheme.type.callout, color = c.secondary)
                        if (isAdmin && g.iAmMember) {
                            Text("Rename", style = HopTheme.type.label, color = c.accentText, modifier = Modifier.padding(top = Space.s).clickable { renaming = true }.padding(8.dp).testTag("rename-group"))
                        }
                    }
                }
                Hairline()
            }
            item("members-title") {
                Row(Modifier.fillMaxWidth().padding(start = Space.page, end = 4.dp, top = Space.l, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text("Members", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
                    if (isAdmin && g.iAmMember && g.members.size < Limits.GROUP_MAX_MEMBERS) {
                        PillButton("Add people", { nav.go(Routes.groupAdd(id)) }, small = true, style = ButtonStyle.Outline, modifier = Modifier.padding(end = Space.page - 4.dp).testTag("group-add"))
                    }
                }
            }
            items(g.members.sortedWith(compareBy({ it.feed != g.admin }, { !it.isMe }, { it.name })), key = { it.feed }) { p ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, ripple()) { if (!p.isMe) nav.profile(p.feed) }
                        .padding(horizontal = Space.page, vertical = 10.dp)
                        .testTag("member-${p.handle}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(p, 40.dp)
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(if (p.isMe) "You" else p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1)
                        Text("@${p.handle}" + if (p.feed == g.admin) " · Admin" else "", style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
                    }
                    if (isAdmin && !p.isMe && g.iAmMember) {
                        Text("Remove", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.clickable { vm.remove(p) }.padding(8.dp).testTag("remove-${p.handle}"))
                    }
                }
            }
            item("leave") {
                Spacer(Modifier.height(Space.l))
                Hairline()
                if (g.iAmMember) {
                    if (!confirmLeave) {
                        Row(
                            Modifier.fillMaxWidth().clickable { confirmLeave = true }.padding(Space.page).testTag("leave-group"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(HopIcons.Leave, null, Modifier.size(20.dp), tint = c.danger)
                            Spacer(Modifier.width(Space.m))
                            Text("Leave group", style = HopTheme.type.headline, color = c.danger)
                        }
                    } else {
                        Column(Modifier.padding(Space.page)) {
                            Text("You'll stop getting messages. Others in the group will see that you left.", style = HopTheme.type.callout, color = c.secondary)
                            Row(Modifier.padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                PillButton("Leave", vm::leave, small = true, style = ButtonStyle.Ink, modifier = Modifier.testTag("leave-confirm"))
                                PillButton("Stay", { confirmLeave = false }, small = true, style = ButtonStyle.Outline)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(Space.xxl))
            }
        }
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
