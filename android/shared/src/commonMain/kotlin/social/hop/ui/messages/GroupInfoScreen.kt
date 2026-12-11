package social.hop.ui.messages

import social.hop.platform.DeviceWords
import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.hopLength
import social.hop.data.model.ChatMediaInput
import social.hop.data.model.ChatMediaKind
import social.hop.data.model.Group
import social.hop.data.model.GroupRole
import social.hop.data.model.GroupSettings
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.media.ImageCodec
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.messages.info.chatInfoTabs
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.settings.AvatarCrop
import social.hop.ui.settings.SettingsSwitchRow
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

// ---- Group info (0.6: roles, photo, description, settings) --------------------------

data class GroupInfoState(
    val group: Group? = null,
    val loaded: Boolean = false,
    /** The chat was deleted from this phone: the screen goes back to Messages. */
    val deleted: Boolean = false,
    /** A picked photo waiting to be cropped. */
    val cropping: Bitmap? = null,
    val savingPhoto: Boolean = false,
)

class GroupInfoViewModel(private val container: AppContainer, private val id: String) : ViewModel() {
    private val _state = MutableStateFlow(GroupInfoState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events.filter { (it is HopEvent.GroupsChanged && (it.groupId == id || it.groupId.isEmpty())) || it is HopEvent.ProfilesChanged }.collect { load() }
        }
    }

    fun load() = viewModelScope.launch {
        val g = runCatching { container.backend.groups().firstOrNull { it.id == id } }.getOrNull()
        _state.update { it.copy(group = g, loaded = true) }
    }

    private fun act(done: String? = null, block: suspend () -> Unit) = viewModelScope.launch {
        runCatching { block() }.onSuccess { done?.let(container::toast); load() }.onFailure { e -> container.toast(e.friendly()) }
    }

    private fun first(p: Profile) = p.name.substringBefore(' ')

    fun rename(name: String) = act("Renamed") { container.backend.groupRename(id, name.trim().take(Limits.GROUP_NAME_MAX)) }
    fun describe(text: String) = act { container.backend.groupSetDescription(id, text.trim()) }
    fun remove(p: Profile) = act("${first(p)} removed") { container.backend.groupRemove(id, listOf(p.feed)) }
    fun promote(p: Profile) = act("${first(p)} is an admin") { container.backend.groupPromote(id, listOf(p.feed)) }
    fun demote(p: Profile) = act(if (p.isMe) "You're no longer an admin" else "${first(p)} is no longer an admin") { container.backend.groupDemote(id, listOf(p.feed)) }
    fun makeOwner(p: Profile) = act("${first(p)} owns the group now") { container.backend.groupTransferOwnership(id, p.feed) }
    fun setSettings(s: GroupSettings) = act { container.backend.groupSetSettings(id, s) }
    fun removePhoto() = act("Photo removed") { container.backend.groupSetPhoto(id, null) }

    /** Leaves; an owner may first hand the group to [heir]. The chat and its history stay, read-only. */
    fun leave(heir: Profile? = null) = act("You left the group") {
        if (heir != null) container.backend.groupTransferOwnership(id, heir.feed)
        container.backend.leaveGroup(id)
    }

    /** Deletes the chat from this phone (only once I'm out of the group). */
    fun delete() = viewModelScope.launch {
        runCatching { container.backend.deleteGroupChat(id) }
            .onSuccess {
                container.chatPrefs.setPinned(id, false)
                container.chatPrefs.setMuted(id, false)
                container.toast("Chat deleted")
                _state.update { it.copy(deleted = true) }
            }
            .onFailure { e -> container.toast(e.friendly()) }
    }

    fun cropPhoto(bitmap: Bitmap) = _state.update { it.copy(cropping = bitmap) }
    fun cancelCrop() = _state.update { it.copy(cropping = null) }

    fun usePhoto(rect: FloatArray) {
        val source = _state.value.cropping ?: return
        _state.update { it.copy(savingPhoto = true) }
        viewModelScope.launch {
            runCatching {
                val img = withContext(Dispatchers.Default) { ImageCodec.groupPhoto(source, androidx.compose.ui.geometry.Rect(rect[0], rect[1], rect[2], rect[3])) }
                container.backend.groupSetPhoto(id, ChatMediaInput(ChatMediaKind.IMAGE, img.data, img.mime, img.width, img.height, preview = img.preview))
            }.onSuccess {
                _state.update { it.copy(cropping = null, savingPhoto = false) }
                load()
            }.onFailure { e ->
                _state.update { it.copy(savingPhoto = false) }
                container.toast(e.friendly())
            }
        }
    }

    fun toast(text: String) = container.toast(text)
}

private fun roleLabel(role: GroupRole): String? = when (role) {
    GroupRole.Owner -> "Owner"
    GroupRole.Admin -> "Admin"
    else -> null
}

@Composable
fun GroupInfoScreen(id: String) {
    val vm = hopViewModel(key = "groupInfo-$id") { GroupInfoViewModel(it, id) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(state.deleted) {
        if (state.deleted) nav.controller.popBackStack(Routes.MESSAGES, inclusive = false)
    }
    val pickers = rememberImagePickers(maxEdge = 1600, onImages = { it.firstOrNull()?.let(vm::cropPhoto) }, onError = vm::toast)
    state.cropping?.let { bmp ->
        BackHandler(onBack = vm::cancelCrop)
        AvatarCrop(
            bmp,
            working = state.savingPhoto,
            onCancel = vm::cancelCrop,
            onUse = vm::usePhoto,
            caption = "Sealed like a chat photo: only people in the group can see it.",
        )
        return
    }

    var editing by remember { mutableStateOf<String?>(null) } // "name" or "description"
    var sheetFor by remember { mutableStateOf<Profile?>(null) }
    var photoSheet by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val shared = hopViewModel(key = "chat-shared-$id") { social.hop.ui.messages.info.ChatSharedViewModel(it, id) }
    val sharedState by shared.state.collectAsStateWithLifecycle()
    var infoTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val infoActions = social.hop.ui.messages.info.rememberChatInfoActions(id)

    Column(Modifier.fillMaxSize().background(c.background).imePadding().testTag("group-info-screen")) {
        HopTopBar("Group info", onBack = nav::back)
        val g = state.group
        if (g == null) {
            if (state.loaded) {
                Text("This group isn't on ${DeviceWords.thisDevice}.", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(Space.page))
            } else {
                CenteredLoader()
            }
            return@Column
        }
        val member = g.iAmMember
        val infoCtx = social.hop.ui.messages.info.ChatInfoContext(id, sharedState.items, sharedState.me, admins = g.admins.toSet() + g.owner, actions = infoActions)
        LazyColumn(Modifier.weight(1f)) {
            item("head") {
                Column(Modifier.fillMaxWidth().padding(top = Space.xl, bottom = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .clickable(remember { MutableInteractionSource() }, null, enabled = member && g.canEdit) { photoSheet = true }
                            .testTag("group-photo-edit"),
                    ) {
                        GroupFace(g, 112.dp)
                        if (member && g.canEdit) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(32.dp)
                                    .background(c.background, CircleShape)
                                    .padding(2.dp)
                                    .background(c.text, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { Icon(HopIcons.Camera, "Change group photo", Modifier.size(16.dp), tint = c.background) }
                        }
                    }
                    Spacer(Modifier.height(Space.m))
                    if (editing == "name") {
                        InlineEditor(g.name, Limits.GROUP_NAME_MAX, singleLine = true, tag = "rename-field", onCancel = { editing = null }) {
                            vm.rename(it); editing = null
                        }
                    } else {
                        Text(
                            g.name,
                            style = HopTheme.type.title,
                            color = c.text,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .padding(horizontal = Space.page)
                                .clickable(remember { MutableInteractionSource() }, null, enabled = member && g.canEdit) { editing = "name" }
                                .testTag("group-title"),
                        )
                        Text(
                            (if (g.members.size == 1) "1 member" else "${g.members.size} members") + " · sealed for members",
                            style = HopTheme.type.callout,
                            color = c.secondary,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(Space.m))
                    if (editing == "description") {
                        InlineEditor(g.description, Limits.GROUP_DESCRIPTION_MAX, singleLine = false, tag = "description-field", onCancel = { editing = null }) {
                            vm.describe(it); editing = null
                        }
                    } else if (g.description.isNotBlank()) {
                        Text(
                            g.description,
                            style = HopTheme.type.body,
                            color = c.text,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .padding(horizontal = Space.page)
                                .widthIn(max = 420.dp)
                                .clickable(remember { MutableInteractionSource() }, null, enabled = member && g.canEdit) { editing = "description" }
                                .testTag("group-description"),
                        )
                    } else if (member && g.canEdit) {
                        Text(
                            "Add a description",
                            style = HopTheme.type.label,
                            color = c.accentText,
                            modifier = Modifier.clickable { editing = "description" }.padding(8.dp).testTag("add-description"),
                        )
                    }
                    if (member && g.canEdit && editing == null) {
                        Text("Rename", style = HopTheme.type.label, color = c.accentText, modifier = Modifier.clickable { editing = "name" }.padding(8.dp).testTag("rename-group"))
                    }
                    if (g.uses06) {
                        Text(
                            "Members need Hop 0.6 to see admin changes",
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = Space.s, start = Space.page, end = Space.page).testTag("needs-06"),
                        )
                    }
                }
                Hairline()
            }
            item("members-title") {
                Row(Modifier.fillMaxWidth().padding(start = Space.page, end = 4.dp, top = Space.l, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (g.members.size == 1) "1 member" else "${g.members.size} members", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
                    if (member && g.canAdd && g.members.size < Limits.GROUP_MAX_MEMBERS) {
                        PillButton("Add members", { nav.go(Routes.groupAdd(id)) }, small = true, style = ButtonStyle.Outline, leading = HopIcons.PersonAdd, modifier = Modifier.padding(end = Space.page - 4.dp).testTag("group-add"))
                    }
                }
            }
            items(g.membersByRole(), key = { it.feed }) { p ->
                MemberRow(
                    p,
                    roleLabel(g.roleOf(p.feed)),
                    onProfile = { nav.profile(p.feed) },
                    onOptions = if (memberHasOptions(g, p)) ({ sheetFor = p }) else null,
                )
            }
            // profile (#68, #97): the invite link and Discover, on their own page.
            if (member) item("joining") { social.hop.ui.groups.GroupJoiningRow(id, g.isAdmin) }
            if (member && g.isAdmin) {
                item("settings") {
                    Spacer(Modifier.height(Space.l))
                    Hairline()
                    Text("Settings", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.l, bottom = Space.xs))
                    Text("Admins can always do these.", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(horizontal = Space.page))
                    val s = g.settings
                    SettingsSwitchRow("Everyone can add members", "Otherwise only admins add people.", s.membersCanAdd, "setting-members-add") {
                        vm.setSettings(s.copy(membersCanAdd = it))
                    }
                    SettingsSwitchRow("Everyone can edit the group", "Name, photo and description.", s.membersCanEdit, "setting-members-edit") {
                        vm.setSettings(s.copy(membersCanEdit = it))
                    }
                    SettingsSwitchRow("Only admins can send messages", "Everyone can still read and react.", s.adminsOnlySend, "setting-admins-only") {
                        vm.setSettings(s.copy(adminsOnlySend = it))
                    }
                }
            }
            item("leave") {
                Spacer(Modifier.height(Space.l))
                Hairline()
                if (member) {
                    Row(
                        Modifier.fillMaxWidth().clickable { leaving = true }.padding(Space.page).testTag("leave-group"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(HopIcons.Leave, null, Modifier.size(20.dp), tint = c.danger)
                        Spacer(Modifier.width(Space.m))
                        Text("Leave group", style = HopTheme.type.headline, color = c.danger)
                    }
                } else {
                    Text(exitNote(g), style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.m).testTag("group-exit-note"))
                    Row(
                        Modifier.fillMaxWidth().clickable { deleting = true }.padding(Space.page).testTag("delete-chat"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(HopIcons.Trash, null, Modifier.size(20.dp), tint = c.danger)
                        Spacer(Modifier.width(Space.m))
                        Text("Delete chat", style = HopTheme.type.headline, color = c.danger)
                    }
                }
                Spacer(Modifier.height(Space.l))
                Hairline()
            }
            // chat: everything shared in the group, in tabs (Media, Links, Lists…).
            chatInfoTabs(infoCtx, infoTab) { infoTab = it }
        }

        sheetFor?.let { p ->
            MemberSheet(
                g, p,
                onDismiss = { sheetFor = null },
                onProfile = { sheetFor = null; nav.profile(p.feed) },
                onMessage = { sheetFor = null; nav.chat(p.feed) },
                onPromote = { sheetFor = null; vm.promote(p) },
                onDemote = { sheetFor = null; vm.demote(p) },
                onMakeOwner = { sheetFor = null; vm.makeOwner(p) },
                onRemove = { sheetFor = null; vm.remove(p) },
            )
        }
        if (photoSheet) {
            HopSheet(onDismiss = { photoSheet = false }, tag = "group-photo-sheet") {
                Text("Group photo", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.s))
                SheetAction(HopIcons.Photo, "Choose photo", "photo-choose") { photoSheet = false; pickers.pick(1) }
                SheetAction(HopIcons.Camera, "Take photo", "photo-take") { photoSheet = false; pickers.takePhoto() }
                if (g.photo != null) SheetAction(HopIcons.Trash, "Remove photo", "photo-remove", danger = true) { photoSheet = false; vm.removePhoto() }
            }
        }
        if (leaving) {
            LeaveSheet(g, onDismiss = { leaving = false }) { heir -> leaving = false; vm.leave(heir) }
        }
        if (deleting) {
            DeleteChatSheet(g.name, onDismiss = { deleting = false }) { deleting = false; vm.delete() }
        }
    }
}

@Composable
private fun InlineEditor(initial: String, max: Int, singleLine: Boolean, tag: String, onCancel: () -> Unit, onSave: (String) -> Unit) {
    val c = HopTheme.colors
    var text by remember(initial) { mutableStateOf(initial) }
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
        Box(Modifier.fillMaxWidth().border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (text.isEmpty()) Text(if (singleLine) "Group name" else "What's this group for?", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                text,
                { if (it.hopLength() <= max) text = it },
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 3,
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().testTag(tag),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
            Text("${text.hopLength()}/$max", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.weight(1f))
            PillButton("Cancel", onCancel, small = true, style = ButtonStyle.Quiet, modifier = Modifier.widthIn(min = 88.dp))
            Spacer(Modifier.width(Space.s))
            PillButton("Save", { onSave(text) }, small = true, style = ButtonStyle.Ink, enabled = !singleLine || text.isNotBlank(), modifier = Modifier.widthIn(min = 88.dp).testTag("$tag-save"))
        }
    }
}

/**
 * A member: tap opens their profile. What I can do with them (message, make admin, remove)
 * is behind the ⋯ button and a long press, when there is anything.
 */
@Composable
private fun MemberRow(p: Profile, role: String?, onProfile: () -> Unit, onOptions: (() -> Unit)?) {
    val c = HopTheme.colors
    val label = social.hop.ui.components.ProfileTap.label(p)
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
                role = Role.Button,
                onClickLabel = label,
                onLongClickLabel = if (onOptions != null) "Member options" else null,
                onLongClick = onOptions,
                onClick = onProfile,
            )
            .semantics { contentDescription = label }
            .padding(start = Space.page, end = if (onOptions != null) 4.dp else Space.page, top = 10.dp, bottom = 10.dp)
            .testTag("member-${p.handle}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(p, 40.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(if (p.isMe) "You" else p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("@${p.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (role != null) {
            Text(
                role,
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier
                    .border(1.dp, c.hairline, RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .testTag("role-${p.handle}"),
            )
        }
        if (onOptions != null) {
            HopIconButton(
                HopIcons.More,
                if (p.isMe) "Your options" else "Options for ${p.name}",
                onOptions,
                tint = c.tertiary,
                size = 20.dp,
                modifier = Modifier.testTag("member-options-${p.handle}"),
            )
        }
    }
}

/** Whether [MemberSheet] has anything for [p] besides their profile: anyone else can be messaged; I may step down. */
internal fun memberHasOptions(g: Group, p: Profile): Boolean =
    !p.isMe || (g.iAmMember && g.myRole == GroupRole.Admin)

@Composable
private fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, tag: String, danger: Boolean = false, onClick: () -> Unit) {
    val c = HopTheme.colors
    val color = if (danger) c.danger else c.text
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        Spacer(Modifier.width(Space.m))
        Text(text, style = HopTheme.type.headline, color = color)
    }
}

/** What I can do with one member, as permitted by my role. */
@Composable
private fun MemberSheet(
    g: Group,
    p: Profile,
    onDismiss: () -> Unit,
    onProfile: () -> Unit,
    onMessage: () -> Unit,
    onPromote: () -> Unit,
    onDemote: () -> Unit,
    onMakeOwner: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = HopTheme.colors
    val role = g.roleOf(p.feed)
    val iOwn = g.iAmMember && g.myRole == GroupRole.Owner
    HopSheet(onDismiss = onDismiss, tag = "member-sheet") {
        Row(Modifier.padding(bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
            Avatar(p, 44.dp)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(if (p.isMe) "You" else p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("@${p.handle}" + (roleLabel(role)?.let { " · $it" } ?: ""), style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1)
            }
        }
        Hairline()
        if (!p.isMe) {
            SheetAction(HopIcons.People, "View profile", "member-profile", onClick = onProfile)
            SheetAction(HopIcons.Messages, "Message", "member-message", onClick = onMessage)
        }
        if (iOwn && !p.isMe && role == GroupRole.Member) SheetAction(HopIcons.Shield, "Make admin", "member-promote", onClick = onPromote)
        if (iOwn && !p.isMe && role == GroupRole.Admin) SheetAction(HopIcons.Shield, "Remove as admin", "member-demote", onClick = onDemote)
        if (iOwn && !p.isMe) SheetAction(HopIcons.Key, "Make owner", "member-owner", onClick = onMakeOwner)
        if (p.isMe && g.iAmMember && g.myRole == GroupRole.Admin) SheetAction(HopIcons.Shield, "Step down as admin", "member-step-down", onClick = onDemote)
        if (!p.isMe && g.canRemove(p.feed)) SheetAction(HopIcons.Minus, "Remove from group", "member-remove", danger = true, onClick = onRemove)
    }
}

/** chat: what a group I'm out of says instead of the composer, and in its info. */
internal fun exitNote(g: Group): String = when (g.exit) {
    social.hop.data.model.GroupExit.Removed -> g.removedBy?.let { "${it.name.substringBefore(' ')} removed you from this group." } ?: "You were removed from this group."
    social.hop.data.model.GroupExit.Out -> "You're not in this group."
    else -> "You left this group."
}

/** chat: confirms deleting a group's chat from this phone. */
@Composable
internal fun DeleteChatSheet(name: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss = onDismiss, tag = "delete-chat-sheet") {
        Text("Delete “$name”?", style = HopTheme.type.headline, color = c.text)
        Text(
            "Its messages, photos and voice messages are removed from ${DeviceWords.thisDevice}. This can't be undone. Others in the group keep theirs.",
            style = HopTheme.type.callout,
            color = c.secondary,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton("Delete", onDelete, small = true, style = ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("delete-chat-confirm"))
            PillButton("Cancel", onDismiss, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f))
        }
    }
}

/** Leaving; an owner hands the group to someone first (the longest-serving admin by default). */
@Composable
private fun LeaveSheet(g: Group, onDismiss: () -> Unit, onLeave: (heir: Profile?) -> Unit) {
    val c = HopTheme.colors
    val others = g.membersByRole().filterNot { it.isMe }
    val owner = g.myRole == GroupRole.Owner && others.isNotEmpty()
    var heir by remember { mutableStateOf(others.firstOrNull()) }
    HopSheet(onDismiss = onDismiss, tag = "leave-sheet") {
        Text("Leave “${g.name}”?", style = HopTheme.type.headline, color = c.text)
        Text(
            "You'll stop getting messages. Others in the group will see that you left. The chat stays here until you delete it.",
            style = HopTheme.type.callout,
            color = c.secondary,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
        )
        if (owner) {
            Text("You own this group. Who should own it next?", style = HopTheme.type.label, color = c.text, modifier = Modifier.padding(bottom = Space.s))
            Column(Modifier.fillMaxWidth()) {
                others.take(6).forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { heir = p }.padding(vertical = 8.dp).testTag("heir-${p.handle}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(p, 32.dp)
                        Spacer(Modifier.width(Space.m))
                        Text(p.name, style = HopTheme.type.body, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Box(
                            Modifier
                                .size(20.dp)
                                .then(if (heir?.feed == p.feed) Modifier.background(c.text, CircleShape) else Modifier.border(1.5.dp, c.tertiary, CircleShape)),
                            contentAlignment = Alignment.Center,
                        ) { if (heir?.feed == p.feed) Icon(HopIcons.Check, null, Modifier.size(12.dp), tint = c.background) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton(
                if (owner) "Hand over and leave" else "Leave",
                { onLeave(if (owner) heir else null) },
                small = true,
                style = ButtonStyle.Ink,
                modifier = Modifier.weight(1f).testTag("leave-confirm"),
            )
            PillButton("Stay", onDismiss, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f))
        }
    }
}
