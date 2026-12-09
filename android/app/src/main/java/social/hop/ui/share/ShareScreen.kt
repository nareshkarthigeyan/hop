package social.hop.ui.share

import android.graphics.Bitmap
import androidx.core.net.toUri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.hopLength
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.media.ImageCodec
import social.hop.share.SharePayload
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** Somewhere a shared message can go: a one-to-one chat or a group. */
sealed interface ChatTarget {
    val key: String
    val title: String
    val ts: Long

    data class Direct(val person: Profile, override val ts: Long) : ChatTarget {
        override val key get() = "dm-" + person.feed
        override val title get() = person.name
    }

    data class InGroup(val id: String, val name: String, val members: List<Profile>, override val ts: Long, val group: social.hop.data.model.Group? = null) : ChatTarget {
        override val key get() = "group-$id"
        override val title get() = name
    }
}

data class ShareState(
    val payload: SharePayload? = null,
    /** Small previews of the shared pictures. */
    val thumbs: List<Bitmap> = emptyList(),
    /** False: choosing between a post and a chat. True: picking the chat. */
    val pickingChat: Boolean = false,
    /** The message to send, editable before picking a chat. */
    val message: String = "",
    val recent: List<ChatTarget> = emptyList(),
    val people: List<ChatTarget> = emptyList(),
    val loadingChats: Boolean = false,
    /** Key of the target being sent to. */
    val sendingTo: String? = null,
    /** Set once sent: the route of the chat to open. */
    val sentRoute: String? = null,
) {
    val canSendText: Boolean get() =
        (message.isNotBlank() || payload?.hasImages == true) && message.trim().hopLength() <= Limits.DM_MAX_CHARS
}

class ShareViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ShareState(payload = container.shareInbox.value))
    val state = _state.asStateFlow()

    init {
        _state.update { it.copy(message = it.payload?.text.orEmpty()) }
        // A second share while this screen is open replaces the first.
        viewModelScope.launch {
            container.shareInbox.collect { p ->
                if (p == null) return@collect
                if (p != _state.value.payload) _state.value = ShareState(payload = p, message = p.text)
                loadThumbs(p)
            }
        }
    }

    private suspend fun loadThumbs(payload: SharePayload) {
        val context = container.context ?: return
        if (!payload.hasImages) return
        val thumbs = withContext(Dispatchers.IO) {
            payload.images.mapNotNull { runCatching { ImageCodec.decode(context, it.toUri(), 240) }.getOrNull() }
        }
        _state.update { if (it.payload == payload) it.copy(thumbs = thumbs) else it }
    }

    /** "New post": hand the share to the composer. */
    fun toPost(): Boolean {
        val payload = _state.value.payload ?: return false
        container.shareDraft.value = payload
        container.shareInbox.value = null
        return true
    }

    fun pickChat() {
        _state.update { it.copy(pickingChat = true, loadingChats = true) }
        viewModelScope.launch {
            val backend = container.backend
            val convos = runCatching { backend.conversations() }.getOrDefault(emptyList())
            val groups = runCatching { backend.groups() }.getOrDefault(emptyList())
            val recent = (
                convos.filter { !it.peer.blocked }.map { ChatTarget.Direct(it.peer, it.lastTs) } +
                    groups.filter { it.iAmMember }.map { ChatTarget.InGroup(it.id, it.name, it.members, it.lastTs ?: 0L, it) }
                ).sortedByDescending { it.ts }
            val talkedTo = convos.map { it.peer.feed }.toSet()
            val following = runCatching { backend.following(backend.me().feed) }.getOrDefault(emptyList())
            val people = following
                .filter { it.feed !in talkedTo && !it.blocked && !it.isMe }
                .sortedBy { it.name.lowercase() }
                .map { ChatTarget.Direct(it, 0L) }
            _state.update { it.copy(recent = recent, people = people, loadingChats = false) }
        }
    }

    fun backToChoice() = _state.update { it.copy(pickingChat = false) }

    fun onMessage(text: String) = _state.update { it.copy(message = text) }

    fun send(target: ChatTarget) {
        val s = _state.value
        if (!s.canSendText || s.sendingTo != null) return
        _state.update { it.copy(sendingTo = target.key) }
        viewModelScope.launch {
            val text = s.message.trim()
            runCatching {
                val images = s.payload?.images.orEmpty()
                if (images.isNotEmpty()) {
                    // Pictures go as one encrypted chat message, encoded like photos picked in a chat.
                    val context = container.context ?: error("Hop isn't ready yet.")
                    val media = withContext(Dispatchers.Default) {
                        images.take(social.hop.data.model.ChatLimits.MEDIA_PER_MESSAGE).map {
                            val img = ImageCodec.postImage(ImageCodec.decode(context, it.toUri(), SHARE_IMAGE_EDGE))
                            social.hop.data.model.ChatMediaInput(social.hop.data.model.ChatMediaKind.IMAGE, img.data, img.mime, img.width, img.height, preview = img.preview)
                        }
                    }
                    val chat = when (target) {
                        is ChatTarget.Direct -> target.person.feed
                        is ChatTarget.InGroup -> target.id
                    }
                    container.backend.chatSend(chat, social.hop.data.model.ChatSend(text, media = media))
                } else {
                    when (target) {
                        is ChatTarget.Direct -> container.backend.sendMessage(target.person.feed, text)
                        is ChatTarget.InGroup -> container.backend.sendGroupMessage(target.id, text)
                    }
                }
            }.onSuccess {
                container.shareInbox.value = null
                container.toast("Sent to ${target.title}")
                val route = when (target) {
                    is ChatTarget.Direct -> Routes.chat(target.person.feed)
                    is ChatTarget.InGroup -> Routes.group(target.id)
                }
                _state.update { it.copy(sendingTo = null, sentRoute = route) }
            }.onFailure { e ->
                _state.update { it.copy(sendingTo = null) }
                container.toast(e.friendly())
            }
        }
    }

    fun discard() {
        container.shareInbox.value = null
    }
}

@Composable
fun ShareScreen() {
    val vm = hopViewModel { ShareViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val c = HopTheme.colors

    fun close() {
        vm.discard()
        nav.back()
    }

    /** Replaces this screen with [route], so Back from there returns to where the person was. */
    fun replaceWith(route: String) {
        nav.controller.navigate(route) {
            popUpTo(social.hop.ui.GrowthRoutes.SHARE) { inclusive = true }
            launchSingleTop = true
        }
    }

    LaunchedEffect(state.sentRoute) {
        state.sentRoute?.let {
            haptics.send()
            replaceWith(it)
        }
    }
    BackHandler { if (state.pickingChat) vm.backToChoice() else close() }

    Column(Modifier.fillMaxSize().background(c.background).imePadding()) {
        HopTopBar(
            if (state.pickingChat) "Send in a chat" else "Share to Hop",
            onBack = { if (state.pickingChat) vm.backToChoice() else close() },
        )
        val payload = state.payload
        if (payload == null) {
            Column(Modifier.fillMaxWidth().padding(Space.page)) {
                Text("Nothing to share", style = HopTheme.type.title, color = c.text)
                Spacer(Modifier.height(Space.s))
                Text("What you shared is no longer here. Share it again from the other app.", style = HopTheme.type.callout, color = c.secondary)
            }
            return@Column
        }
        if (!state.pickingChat) {
            Column(Modifier.weight(1f).navigationBarsPadding()) {
                SharePreview(payload, state.thumbs, Modifier.padding(Space.page))
                Hairline()
                ChoiceRow(
                    icon = HopIcons.Pen,
                    title = "New post",
                    detail = if (payload.hasImages) "Post it with the pictures to everyone who follows you" else "Post it to everyone who follows you",
                    tag = "share-post",
                ) {
                    haptics.tick()
                    if (vm.toPost()) replaceWith(Routes.compose())
                }
                Hairline(Modifier.padding(start = 64.dp))
                ChoiceRow(
                    icon = HopIcons.Messages,
                    title = "Send in a chat",
                    detail = if (payload.hasImages) "Send the pictures privately to a friend or a group" else "Send it privately to a friend or a group",
                    tag = "share-chat",
                ) {
                    haptics.tick()
                    vm.pickChat()
                }
                Hairline()
            }
        } else {
            ChatPicker(state, vm, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SharePreview(payload: SharePayload, thumbs: List<Bitmap>, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Column(
        modifier
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
            .padding(Space.l)
            .testTag("share-preview"),
    ) {
        if (payload.text.isNotEmpty()) {
            Text(payload.text, style = HopTheme.type.body, color = c.text, maxLines = 6, overflow = TextOverflow.Ellipsis)
        }
        if (payload.hasImages) {
            if (payload.text.isNotEmpty()) Spacer(Modifier.height(Space.m))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                payload.images.indices.forEach { i ->
                    val thumb = thumbs.getOrNull(i)
                    Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(c.raised)) {
                        if (thumb != null) {
                            Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                    }
                }
            }
            val n = payload.images.size
            val note = buildString {
                append(if (n == 1) "1 picture" else "$n pictures")
                if (payload.droppedImages > 0) append(" (a post holds ${Limits.IMAGES_PER_POST}, so ${payload.droppedImages} left out)")
            }
            Text(note, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = Space.s))
        }
    }
}

@Composable
private fun ChoiceRow(icon: ImageVector, title: String, detail: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.page, vertical = Space.l)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).background(c.raised, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (enabled) c.text else c.tertiary)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = if (enabled) c.text else c.tertiary)
            Text(detail, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        if (enabled) Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
    }
}

@Composable
private fun ChatPicker(state: ShareState, vm: ShareViewModel, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Column(modifier) {
        Box(
            Modifier
                .padding(horizontal = Space.page, vertical = Space.s)
                .fillMaxWidth()
                .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (state.message.isEmpty()) Text("Message", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                value = state.message,
                onValueChange = vm::onMessage,
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                maxLines = 5,
                modifier = Modifier.fillMaxWidth().heightIn(min = 22.dp).testTag("share-message"),
            )
        }
        if (state.message.trim().hopLength() > Limits.DM_MAX_CHARS) {
            Text(
                "Messages are limited to ${Limits.DM_MAX_CHARS} characters",
                style = HopTheme.type.caption,
                color = c.danger,
                modifier = Modifier.padding(horizontal = Space.page),
            )
        }
        when {
            state.loadingChats -> Box(Modifier.fillMaxWidth().padding(Space.xl), contentAlignment = Alignment.Center) { ThinSpinner(20.dp, c.secondary) }
            state.recent.isEmpty() && state.people.isEmpty() -> Text(
                "No chats yet. Follow someone or invite a friend, then you can send them things.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(Space.page),
            )
            else -> LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
                if (state.recent.isNotEmpty()) {
                    item { SectionLabel("Recent chats") }
                    items(state.recent, key = { it.key }) { TargetRow(it, state, vm) }
                }
                if (state.people.isNotEmpty()) {
                    item { SectionLabel("People you follow") }
                    items(state.people, key = { "p-" + it.key }) { TargetRow(it, state, vm) }
                }
                item { Spacer(Modifier.height(Space.xl)) }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = HopTheme.type.label,
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.l, bottom = Space.xs),
    )
}

@Composable
private fun TargetRow(target: ChatTarget, state: ShareState, vm: ShareViewModel) {
    val c = HopTheme.colors
    val sending = state.sendingTo == target.key
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.page, vertical = 10.dp)
            .testTag("share-target-${target.key}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (target) {
            is ChatTarget.Direct -> Avatar(target.person, 40.dp)
            is ChatTarget.InGroup -> Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                if (target.group?.photo != null) social.hop.ui.messages.GroupFace(target.group, 40.dp) else AvatarStack(target.members, 26.dp, max = 2)
            }
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(target.title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = when (target) {
                is ChatTarget.Direct -> "@" + target.person.handle
                is ChatTarget.InGroup -> "${target.members.size} people"
            }
            Text(detail, style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
        }
        Spacer(Modifier.width(Space.s))
        if (sending) {
            ThinSpinner(20.dp, c.secondary)
        } else {
            PillButton(
                "Send",
                { vm.send(target) },
                style = ButtonStyle.Ink,
                small = true,
                enabled = state.canSendText && state.sendingTo == null,
                leading = HopIcons.Send,
            )
        }
    }
}

/** Longest edge a shared picture is decoded at before chat encoding shrinks it further. */
private const val SHARE_IMAGE_EDGE = 2048
