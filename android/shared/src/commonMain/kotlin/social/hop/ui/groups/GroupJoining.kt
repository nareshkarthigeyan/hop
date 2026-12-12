package social.hop.ui.groups

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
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
import social.hop.data.GroupInviteLink
import social.hop.data.GroupJoinRequest
import social.hop.data.GroupJoinState
import social.hop.data.GroupLinkPreview
import social.hop.data.GroupLinks
import social.hop.data.model.HopEvent
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.copyText
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.shareText
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.invite.QrCode
import social.hop.ui.settings.SettingsNavRow
import social.hop.ui.settings.SettingsSwitchRow
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** profile (#68, #97): the words for group links and joining, kept apart so they can be tested. */
object GroupJoinCopy {
    /** The join screen's main button, or null when there's nothing to press (expired). */
    fun joinButton(state: GroupJoinState, approval: Boolean, expired: Boolean): String? = when {
        state == GroupJoinState.Member -> "Open group"
        state == GroupJoinState.Requested -> "Requested"
        expired -> null
        approval -> "Ask to join"
        else -> "Join"
    }

    /** What happens after joining, under the button. */
    fun joinNote(state: GroupJoinState, approval: Boolean, expired: Boolean, admin: String): String = when {
        state == GroupJoinState.Member -> "You're in this group."
        state == GroupJoinState.Requested && approval -> "$admin or another admin will let you in. The group shows up in Messages when they do."
        state == GroupJoinState.Requested -> "You'll be in as soon as an admin's phone sees your request."
        expired -> "This link has expired. Ask $admin for a new one."
        approval -> "An admin lets people in. Joining doesn't make you anyone's friend."
        else -> "Anyone with this link can join. Joining doesn't make you anyone's friend."
    }

    fun members(n: Int): String = if (n == 1) "1 member" else "$n members"

    /** The invite-link row in Group info. */
    fun linkRow(link: GroupInviteLink?, waiting: Int): String = when {
        waiting == 1 -> "1 person waiting"
        waiting > 1 -> "$waiting people waiting"
        link == null || !link.open -> "Off"
        link.approval -> "On, admins approve"
        else -> "On, anyone can join"
    }

    /** How many came in through the current link. */
    fun uses(link: GroupInviteLink): String = when (link.uses) {
        0 -> "Nobody has joined with this link yet."
        1 -> "1 person joined with this link."
        else -> "${link.uses} people joined with this link."
    }

    /** The public-group switch's subtitle. */
    const val PUBLIC_NOTE = "Admins' friends and their friends can find it in Discover and ask to join. Messages stay sealed to members."
    const val PUBLIC_CONFIRM = "Your friends and their friends will see the group's name, how many are in it and that you run it. They can ask to join; nothing anyone said in the group is shared."
}

// ---- Group info: one row for admins ------------------------------------------------------------

/**
 * In Group info, for admins: the invite-link row (how it's set and who's waiting), which opens [GroupInviteScreen].
 * For members, a line when the group is public.
 */
@Composable
fun GroupJoiningRow(groupId: String, isAdmin: Boolean) {
    val vm = hopViewModel(key = "groupInvite-$groupId") { GroupInviteViewModel(it, groupId) }
    val s by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    if (isAdmin) {
        Spacer(Modifier.height(Space.l))
        Hairline()
        SettingsNavRow(
            "Invite link",
            subtitle = if (s.public) "Public: shown in Discover" else null,
            tag = "group-invite-row",
            value = GroupJoinCopy.linkRow(s.link, s.requests.size),
            dot = s.requests.isNotEmpty(),
        ) { nav.go(Routes.groupInvite(groupId)) }
    } else if (s.public) {
        Text(
            "Public group: people around its admins can find it in Discover.",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s).testTag("group-public-note"),
        )
    }
}

// ---- The invite-link page (admins) -------------------------------------------------------------

data class GroupInviteState(
    val loaded: Boolean = false,
    val name: String = "",
    val isAdmin: Boolean = false,
    val link: GroupInviteLink? = null,
    val requests: List<GroupJoinRequest> = emptyList(),
    val public: Boolean = false,
    val busy: Boolean = false,
)

class GroupInviteViewModel(private val container: AppContainer, private val id: String) : ViewModel() {
    private val _state = MutableStateFlow(GroupInviteState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events
                .filter { (it is HopEvent.GroupsChanged && (it.groupId == id || it.groupId.isEmpty())) || (it is HopEvent.GroupJoinRequested && it.groupId == id) }
                .collect { load() }
        }
    }

    fun load() = viewModelScope.launch {
        val b = container.backend
        val g = runCatching { b.groups().firstOrNull { it.id == id } }.getOrNull()
        val admin = g != null && g.iAmMember && g.isAdmin
        _state.update {
            it.copy(
                loaded = true,
                name = g?.name.orEmpty(),
                isAdmin = admin,
                link = if (admin) runCatching { b.groupInviteLink(id) }.getOrNull() else null,
                requests = if (admin) runCatching { b.groupJoinRequests(id) }.getOrDefault(emptyList()) else emptyList(),
                public = g != null && runCatching { b.groupPublic(id) }.getOrDefault(false),
            )
        }
    }

    private fun act(done: String? = null, block: suspend () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(busy = true) }
        runCatching { block() }
            .onSuccess { done?.let(container::toast) }
            .onFailure { e -> container.toast(e.friendly()) }
        _state.update { it.copy(busy = false) }
        load()
    }

    fun makeLink(approval: Boolean) = act { container.backend.createGroupInviteLink(id, approval) }

    /** A new link with [approval]: the current one stops working. */
    fun resetLink(approval: Boolean, done: String) = act(done) { container.backend.createGroupInviteLink(id, approval) }

    fun turnOff() = act("Link turned off") { container.backend.revokeGroupInviteLink(id) }
    fun approve(r: GroupJoinRequest) = act("${r.from.name.substringBefore(' ')} is in") { container.backend.approveGroupJoin(id, r.from.feed) }
    fun decline(r: GroupJoinRequest) = act { container.backend.declineGroupJoin(id, r.from.feed) }
    fun setPublic(on: Boolean) = act(if (on) "Shown in Discover" else "Hidden from Discover") { container.backend.setGroupPublic(id, on) }
    fun toast(text: String) = container.toast(text)
}

@Composable
fun GroupInviteScreen(id: String) {
    val vm = hopViewModel(key = "groupInvite-$id") { GroupInviteViewModel(it, id) }
    val s by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val context = LocalPlatformContext.current
    var confirmPublic by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.background).testTag("group-invite-screen")) {
        HopTopBar("Invite link", onBack = nav::back)
        if (!s.loaded) {
            CenteredLoader()
            return@Column
        }
        if (!s.isAdmin) {
            EmptyState("Only admins can do this", "Ask an admin of ${s.name.ifBlank { "the group" }} for its invite link.")
            return@Column
        }
        LazyColumn(Modifier.weight(1f)) {
            val link = s.link?.takeIf { it.open }
            item("link") {
                if (link == null) {
                    EmptyState(
                        "No invite link",
                        "Make a link anyone can open to join ${s.name}. You choose whether an admin lets each person in.",
                        action = "Make a link",
                        onAction = { vm.makeLink(approval = true) },
                        modifier = Modifier.testTag("invite-empty"),
                    )
                } else {
                    val url = GroupLinks.link(link.code)
                    Column(Modifier.fillMaxWidth().padding(top = Space.xl, bottom = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                        QrCode(url, "Group invite QR code", Modifier.size(208.dp).testTag("invite-qr"))
                        Spacer(Modifier.height(Space.m))
                        // The whole address, cut to one line on screen.
                        Text(
                            url.removePrefix("https://"),
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = Space.xxl).testTag("invite-url"),
                        )
                        Spacer(Modifier.height(Space.m))
                        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page).testTag("invite-actions"), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            PillButton("Share", { shareText(context, GroupLinks.shareMessage(s.name, link.code)) }, small = true, modifier = Modifier.weight(1f).testTag("invite-share"))
                            PillButton("Copy link", {
                                copyText(context, url)
                                vm.toast("Link copied")
                            }, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("invite-copy"))
                        }
                        Spacer(Modifier.height(Space.s))
                        Text(GroupJoinCopy.uses(link), style = HopTheme.type.caption, color = c.tertiary)
                    }
                }
            }
            if (link != null) {
                item("approval") {
                    Hairline()
                    SettingsSwitchRow(
                        "Admins let people in",
                        if (link.approval) "Each person waits for an admin. Changing this makes a new link." else "Anyone with the link joins straight away. Changing this makes a new link.",
                        link.approval,
                        "invite-approval",
                    ) { on -> vm.resetLink(on, "New link made. The old one no longer works.") }
                }
            }
            if (s.requests.isNotEmpty()) {
                item("requests-title") {
                    Hairline()
                    Text("Waiting to join", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.l, bottom = Space.xs))
                }
                items(s.requests, key = { it.from.feed }) { r ->
                    RequestRow(r, onProfile = { nav.profile(r.from.feed) }, onApprove = { vm.approve(r) }, onDecline = { vm.decline(r) })
                }
            }
            item("public") {
                Spacer(Modifier.height(Space.s))
                Hairline()
                SettingsSwitchRow("Show in Discover", GroupJoinCopy.PUBLIC_NOTE, s.public, "group-public") { on ->
                    if (on) confirmPublic = true else vm.setPublic(false)
                }
            }
            if (link != null) {
                item("manage") {
                    Hairline()
                    SettingsNavRow("Reset link", "Makes a new link. The old one stops working.", tag = "invite-reset") {
                        vm.resetLink(link.approval, "New link made. The old one no longer works.")
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { confirmOff = true }.padding(Space.page).testTag("invite-off"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Turn off link", style = HopTheme.type.headline, color = c.danger)
                    }
                    Spacer(Modifier.height(Space.xxl))
                }
            }
        }
    }
    if (confirmPublic) {
        HopSheet({ confirmPublic = false }, tag = "public-confirm") {
            Text("Show “${s.name}” in Discover?", style = HopTheme.type.headline, color = c.text)
            Text(
                GroupJoinCopy.PUBLIC_CONFIRM,
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Show it", { confirmPublic = false; vm.setPublic(true) }, small = true, style = ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("public-yes"))
                PillButton("Not now", { confirmPublic = false }, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f))
            }
        }
    }
    if (confirmOff) {
        HopSheet({ confirmOff = false }, tag = "invite-off-confirm") {
            Text("Turn off the link?", style = HopTheme.type.headline, color = c.text)
            Text(
                if (s.public) "Nobody new can join with it, and “${s.name}” leaves Discover. People already waiting stay on the list." else "Nobody new can join with it. People already waiting stay on the list.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Turn off", { confirmOff = false; vm.turnOff() }, small = true, style = ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("invite-off-yes"))
                PillButton("Keep it", { confirmOff = false }, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RequestRow(r: GroupJoinRequest, onProfile: () -> Unit, onApprove: () -> Unit, onDecline: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onProfile).padding(horizontal = Space.page, vertical = Space.s).testTag("join-request"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(r.from, 40.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(r.from.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("@${r.from.handle}", style = HopTheme.meta(HopTheme.type.caption), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PillButton("Decline", onDecline, small = true, style = ButtonStyle.Quiet, modifier = Modifier.widthIn(min = 88.dp).testTag("join-decline"))
        Spacer(Modifier.width(Space.xs))
        PillButton("Let in", onApprove, small = true, modifier = Modifier.widthIn(min = 88.dp).testTag("join-approve"))
    }
}

// ---- Joining by a link --------------------------------------------------------------------------

data class JoinGroupState(
    val loading: Boolean = true,
    val preview: GroupLinkPreview? = null,
    val error: String? = null,
    val busy: Boolean = false,
)

class JoinGroupViewModel(private val container: AppContainer, private val code: String) : ViewModel() {
    private val _state = MutableStateFlow(JoinGroupState())
    val state = _state.asStateFlow()

    init {
        load()
        // An admin (or an admin's phone) letting me in arrives as a group change.
        viewModelScope.launch { container.backend.events.filter { it is HopEvent.GroupsChanged }.collect { load() } }
    }

    fun load() = viewModelScope.launch {
        val parsed = GroupLinks.parse(code) ?: code.trim()
        runCatching { container.backend.groupLinkPreview(parsed) }
            .onSuccess { p -> _state.update { it.copy(loading = false, preview = p, error = null) } }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
    }

    fun join() = viewModelScope.launch {
        val parsed = GroupLinks.parse(code) ?: code.trim()
        _state.update { it.copy(busy = true) }
        runCatching { container.backend.joinGroupByLink(parsed) }
            .onSuccess { s ->
                _state.update { st -> st.copy(busy = false, preview = st.preview?.copy(state = s)) }
                if (s == GroupJoinState.Member) container.toast("You're in")
            }
            .onFailure { e ->
                _state.update { it.copy(busy = false) }
                container.toast(e.friendly())
            }
    }

    fun cancel() = viewModelScope.launch {
        val p = _state.value.preview ?: return@launch
        runCatching { container.backend.cancelGroupJoin(p.groupId) }
        _state.update { it.copy(preview = p.copy(state = GroupJoinState.None)) }
    }
}

@Composable
fun JoinGroupScreen(code: String) {
    val vm = hopViewModel(key = "joinGroup-$code") { JoinGroupViewModel(it, code) }
    val s by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).testTag("join-group-screen")) {
        HopTopBar("Join a group", onBack = nav::back)
        val p = s.preview
        when {
            code.isBlank() -> PasteGroupLink { nav.go(Routes.joinGroup(it)) } // profile (#97): from Discover's "Join a group"
            s.loading -> CenteredLoader()
            p == null -> EmptyState("This link doesn't work", s.error ?: "Copy the whole link and try again.", modifier = Modifier.testTag("join-error"))
            else -> Column(
                Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GroupMonogram(p.name)
                Spacer(Modifier.height(Space.m))
                Text(p.name, style = HopTheme.type.title, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.testTag("join-name"))
                Text(GroupJoinCopy.members(p.memberCount), style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(Space.l))
                Row(
                    Modifier.clickable { nav.profile(p.admin.feed) }.padding(Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(p.admin, 24.dp)
                    Spacer(Modifier.width(Space.s))
                    Text("Link from ${p.admin.name}", style = HopTheme.type.callout, color = c.text)
                }
                Spacer(Modifier.height(Space.xl))
                val first = p.admin.name.substringBefore(' ')
                GroupJoinCopy.joinButton(p.state, p.approval, p.expired)?.let { label ->
                    PillButton(
                        label,
                        {
                            when (p.state) {
                                GroupJoinState.Member -> nav.go(Routes.group(p.groupId))
                                GroupJoinState.None -> vm.join()
                                GroupJoinState.Requested -> Unit
                            }
                        },
                        enabled = !s.busy && p.state != GroupJoinState.Requested,
                        modifier = Modifier.fillMaxWidth().testTag("join-button"),
                    )
                }
                Spacer(Modifier.height(Space.m))
                Text(
                    GroupJoinCopy.joinNote(p.state, p.approval, p.expired, first),
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("join-note"),
                )
                AnimatedVisibility(p.state == GroupJoinState.Requested) {
                    PillButton("Cancel request", vm::cancel, style = ButtonStyle.Quiet, small = true, modifier = Modifier.padding(top = Space.m).testTag("join-cancel"))
                }
            }
        }
    }
    LaunchedEffect(Unit) { vm.load() }
}

/** A group's first letter in a soft circle: what I see of a group before I'm in it. */
@Composable
fun GroupMonogram(name: String, size: androidx.compose.ui.unit.Dp = 96.dp) {
    val c = HopTheme.colors
    Box(Modifier.size(size).background(c.raised, CircleShape), contentAlignment = Alignment.Center) {
        Text(
            name.trim().firstOrNull()?.uppercase() ?: "#",
            style = if (size >= 64.dp) HopTheme.type.display else HopTheme.type.headline,
            color = c.text,
        )
    }
}

/** profile (#97): paste a group link someone sent you. */
@Composable
private fun PasteGroupLink(onOpen: (String) -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf("") }
    val code = GroupLinks.parse(text)
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xl).testTag("paste-group-link")) {
        Text("Paste a group link", style = HopTheme.type.headline, color = c.text)
        Text(
            "Someone in the group can share it from the group's info. Public groups around you are in Discover.",
            style = HopTheme.type.callout,
            color = c.secondary,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
        )
        Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(12.dp)).padding(horizontal = Space.l, vertical = Space.m)) {
            if (text.isEmpty()) Text("hop.nareshkarthigeyan.com/g#…", style = HopTheme.type.callout, color = c.tertiary)
            androidx.compose.foundation.text.BasicTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = HopTheme.type.callout.copy(color = c.text),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().testTag("group-link-input"),
            )
        }
        if (text.isNotBlank() && code == null) {
            Text("That isn't a Hop group link.", style = HopTheme.type.caption, color = c.danger, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(Space.l))
        PillButton("Open", { code?.let(onOpen) }, enabled = code != null, modifier = Modifier.fillMaxWidth().testTag("group-link-open"))
    }
}
