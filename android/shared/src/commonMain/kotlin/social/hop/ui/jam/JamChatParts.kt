package social.hop.ui.jam

import social.hop.platform.DeviceWords
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.data.model.ChatItem
import social.hop.data.model.JamInvite
import social.hop.data.model.JamLimits
import social.hop.jam.JamLog
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/** The composer's Jam button: start a Jam in this chat (or open the one I'm in). */
@Composable
fun JamStartButton(chat: String, enabled: Boolean, modifier: Modifier = Modifier) {
    var sheet by remember { mutableStateOf(false) }
    HopIconButton(HopIcons.Jam, "Start a Jam", { sheet = true }, modifier = modifier, enabled = enabled)
    if (sheet) JamStartSheet(chat) { sheet = false }
}

/** The chat top bar's Jam button, beside the call buttons; persimmon while this chat's Jam is on. */
@Composable
fun JamHeaderButton(chat: String, modifier: Modifier = Modifier) {
    val m = LocalAppContainer.current.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf(false) }
    val here = jam?.chat == chat
    val active by m.activeInChat.collectAsStateWithLifecycle()
    HopIconButton(
        HopIcons.Jam,
        if (here) "Open the Jam" else "Start a Jam",
        { if (here) m.expanded.value = true else sheet = true },
        modifier = modifier,
        tint = if (here || active[chat] != null) HopTheme.colors.accent else HopTheme.colors.text,
    )
    if (sheet) JamStartSheet(chat) { sheet = false }
}

/** Name it and start; or, already in a Jam elsewhere, invite this chat to it. */
@Composable
fun JamStartSheet(chat: String, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    var title by rememberSaveable { mutableStateOf("") }
    val actives by m.activeInChat.collectAsStateWithLifecycle()
    val active = actives[chat]?.takeIf { jam == null }
    // #125: start with one of my playlists.
    val library by LocalAppContainer.current.music.state.collectAsStateWithLifecycle()
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val playlist = picked?.let { library.playlist(it) }
    val start = {
        haptics.tick()
        m.startOrJoin(chat, title.ifBlank { playlist?.name?.take(JamLimits.TITLE_MAX_CHARS) ?: "Jam" }, actives[chat], playlist?.songs?.inputs().orEmpty())
        onDismiss()
    }
    HopSheet(onDismiss, tag = "jam-start") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JamLogo(44.dp, bobbing = true)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Jam", style = HopTheme.type.title, color = c.text)
                Text("Listen and watch together, live", style = HopTheme.type.caption, color = c.secondary)
            }
        }
        Spacer(Modifier.height(18.dp))
        val current = jam
        when {
            current != null && current.chat == chat -> {
                PillButton("Open the Jam", { m.expanded.value = true; onDismiss() }, Modifier.fillMaxWidth(), style = ButtonStyle.Accent)
            }
            current != null -> {
                Text("You're in “${current.title}”. Invite this chat to it?", style = HopTheme.type.body, color = c.text)
                Spacer(Modifier.height(14.dp))
                PillButton("Invite to my Jam", { m.invite(chat); onDismiss() }, Modifier.fillMaxWidth().testTag("jam-invite-here"), style = ButtonStyle.Accent)
                Spacer(Modifier.height(8.dp))
                PillButton("Open my Jam", { m.expanded.value = true; onDismiss() }, Modifier.fillMaxWidth(), style = ButtonStyle.Outline)
            }
            active?.jam != null -> {
                // One Jam per chat: this one's on, so the button joins it.
                val a = active.jam!!
                Text(
                    "“${a.title}” is on here, ${if (active.fromMe) "started by you" else "hosted by ${a.host.name}"}. Join in?",
                    style = HopTheme.type.body,
                    color = c.text,
                )
                Spacer(Modifier.height(16.dp))
                PillButton(
                    if (busy == chat) "Joining…" else "Join the Jam",
                    { haptics.tick(); m.startOrJoin(chat, title.ifBlank { "Jam" }, active); onDismiss() },
                    Modifier.fillMaxWidth().testTag("jam-start-go"),
                    style = ButtonStyle.Accent,
                    enabled = busy == null,
                    leading = HopIcons.Jam,
                )
            }
            else -> {
                Box(
                    Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    if (title.isEmpty()) Text("Name it (optional)", style = HopTheme.type.body, color = c.tertiary)
                    BasicTextField(
                        title,
                        { if (it.length <= JamLimits.TITLE_MAX_CHARS) title = it.replace('\n', ' ') },
                        Modifier.fillMaxWidth().testTag("jam-title"),
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { start() }),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Everyone here gets an invite. Nothing is saved: the queue and the chat go away when it ends.",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                )
                StartWithPlaylist(library.playlists, picked, { picked = it }, Modifier.padding(top = 14.dp))
                Spacer(Modifier.height(16.dp))
                PillButton(
                    if (busy == chat) "Starting…" else if (playlist != null) "Start with ${songCountShort(playlist.songs.size)}" else "Start a Jam",
                    start,
                    Modifier.fillMaxWidth().testTag("jam-start-go"),
                    style = ButtonStyle.Accent,
                    enabled = busy == null,
                    leading = HopIcons.Jam,
                )
            }
        }
    }
}

/**
 * The chat's live Jam, pinned under its top bar: its name, what's playing and who's in (once
 * I'm in it; until then who hosts it), and Join or Open. Gone when it ends.
 */
@Composable
fun JamChatBar(chat: String, items: List<ChatItem>) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    val active = remember(items) { social.hop.jam.JamChats.active(items) }
    androidx.compose.runtime.DisposableEffect(chat, active) {
        m.noteActive(chat, active)
        onDispose { m.noteActive(chat, null) }
    }
    // Keeps the last one while it slides away.
    var shown by remember { mutableStateOf(active) }
    if (active != null) shown = active
    AnimatedVisibility(active != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val item = shown ?: return@AnimatedVisibility
        val invite = item.jam ?: return@AnimatedVisibility
        val live = jam?.takeIf { it.room == invite.room }
        Column(Modifier.background(c.background)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { if (live != null) m.expanded.value = true else if (busy == null) m.join(chat, item.id) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("jam-chat-bar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JamLogo(32.dp, bobbing = live?.playing == true, bpm = rememberJamBpm())
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(invite.title, style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (live != null) {
                            val n = live.members.size
                            "${live.currentTrack?.title ?: "Nothing playing yet"} · $n listening"
                        } else {
                            "Live · ${if (item.fromMe) "started by you" else "${invite.host.name} is hosting"}"
                        },
                        style = HopTheme.type.caption,
                        color = c.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("jam-chat-bar-status"),
                    )
                }
                Spacer(Modifier.width(8.dp))
                when {
                    live != null -> PillButton("Open", { m.expanded.value = true }, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("jam-chat-bar-open"))
                    busy == chat -> ThinSpinner(18.dp, c.accent)
                    else -> PillButton(
                        "Join",
                        { m.join(chat, item.id) },
                        small = true,
                        style = ButtonStyle.Accent,
                        enabled = busy == null,
                        modifier = Modifier.testTag("jam-chat-bar-join"),
                    )
                }
            }
            social.hop.ui.components.Hairline()
        }
    }
}

/** A Jam invite in the chat: the mark, its name, who hosts, who's in, and Join, or "Ended". */
@Composable
fun JamInviteCard(item: ChatItem, invite: JamInvite, interactive: Boolean = true) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    val live = jam?.takeIf { it.room == invite.room }
    val joined = invite.joined || live != null
    Column(
        Modifier
            .widthIn(min = 240.dp, max = 280.dp)
            .background(c.raised, RoundedCornerShape(20.dp))
            .border(1.dp, if (joined) c.accent.copy(alpha = 0.6f) else c.hairline, RoundedCornerShape(20.dp))
            .padding(14.dp)
            .testTag(if (interactive) "jam-card" else "jam-card-lifted"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JamLogo(40.dp, bobbing = live?.playing == true, bpm = rememberJamBpm())
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(invite.title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (item.fromMe) "Your Jam" else "${invite.host.name}'s Jam",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val people = live?.members ?: listOf(invite.host)
            AvatarStack(people, 22.dp, max = 4)
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    invite.ended -> "Ended"
                    live != null -> "${live.members.size} in · ${live.currentTrack?.title ?: "nothing playing"}"
                    else -> "Live now"
                },
                style = HopTheme.type.caption,
                color = if (invite.ended) c.tertiary else c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("jam-card-status"),
            )
            when {
                invite.ended || !interactive -> Unit
                // Through join: the core may be in this room while the app shows none (it brings it up).
                joined -> PillButton("Open", { m.join(invite.chat, item.id) }, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("jam-open"))
                invite.isPrivate -> JamCardPrivate() // #130
                busy == invite.chat -> ThinSpinner(18.dp, c.accent)
                else -> PillButton(
                    if (busy != null) "Joining…" else "Join",
                    { m.join(invite.chat, item.id) },
                    small = true,
                    style = ButtonStyle.Accent,
                    enabled = busy == null,
                    modifier = Modifier.testTag("jam-join"),
                )
            }
        }
    }
}

/**
 * Jams that are over in this chat, as one small centred line: "Jam ended · 11:32 PM · 4 songs"
 * (or "3 Jams ended · last 11:32 PM"). When a chat was saved from them, tapping opens it.
 */
@Composable
fun JamsEndedRow(count: Int, ts: Long, logs: List<JamLog>) {
    val c = HopTheme.colors
    var open by rememberSaveable(ts) { mutableStateOf(false) }
    val time = remember(ts) { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ts)) }
    val songs = logs.sumOf { it.songs }
    val text = buildString {
        append(if (count <= 1) "Jam ended · $time" else "$count Jams ended · last $time")
        if (songs > 0) append(" · $songs ${if (songs == 1) "song" else "songs"}")
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .clip(CircleShape)
                .then(if (logs.isNotEmpty()) Modifier.clickable(onClickLabel = if (open) "Hide the Jam's chat" else "Show the Jam's chat") { open = !open } else Modifier)
                .padding(horizontal = 10.dp, vertical = 4.dp)
                .testTag("jam-ended-line"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JamLogo(16.dp)
            Spacer(Modifier.width(6.dp))
            Text(text, style = HopTheme.type.caption, color = c.tertiary)
            if (logs.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                Icon(HopIcons.Chevron, null, Modifier.size(12.dp).graphicsLayer { rotationZ = if (open) 90f else 0f }, tint = c.tertiary)
            }
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column { logs.forEach { JamLogRow(it) } }
        }
    }
}

/** A saved Jam chat: "Jam · 42 min · 18 messages", tap to read it. */
@Composable
fun JamLogRow(log: JamLog) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    var open by rememberSaveable(log.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .background(c.raised, CircleShape)
                .clickable { open = !open }
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("jam-log"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JamLogo(18.dp)
            Spacer(Modifier.width(6.dp))
            Text(log.summary, style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = c.secondary)
            Spacer(Modifier.width(4.dp))
            Icon(HopIcons.Chevron, null, Modifier.size(12.dp), tint = c.tertiary)
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
                    .padding(12.dp)
                    .testTag("jam-log-lines"),
            ) {
                if (log.title.isNotBlank()) Text(log.title, style = HopTheme.type.label, color = c.text)
                Spacer(Modifier.height(6.dp))
                log.lines.forEach { l ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(
                            l.name,
                            style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = if (l.fromMe) c.accentText else c.text,
                            modifier = Modifier.widthIn(max = 96.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(l.text, style = HopTheme.type.caption, color = c.text)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Remove from ${DeviceWords.thisDevice}",
                    style = HopTheme.type.caption,
                    color = c.danger,
                    modifier = Modifier.clickable { m.logs.remove(log.id) }.padding(vertical = 4.dp),
                )
            }
        }
    }
}

/** "Aria started a Jam" while the app is open: Join or let it go. */
@Composable
fun JamRingBanner(modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    val ring by m.ringing.collectAsStateWithLifecycle()
    val jam by m.jam.collectAsStateWithLifecycle()
    val r = ring
    AnimatedVisibility(r != null && jam == null, modifier, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val last = remember { mutableStateOf(r) }
        if (r != null) last.value = r
        val shown = last.value ?: return@AnimatedVisibility
        Row(
            Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .fillMaxWidth()
                .background(c.text, RoundedCornerShape(18.dp))
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
                .testTag("jam-ring"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(shown.from, 36.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("${shown.from.name} started a Jam", style = HopTheme.type.label, color = c.background, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(shown.title, style = HopTheme.type.caption, color = c.background.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PillButton("Join", { m.join(shown.chat, shown.messageId) }, small = true, style = ButtonStyle.Accent, modifier = Modifier.testTag("jam-ring-join"))
            HopIconButton(HopIcons.Close, "Not now", { m.ringing.value = null }, tint = c.background, size = 18.dp)
        }
    }
}

/** Space between items in the Jam's lists. */
internal val JamRowGap = Arrangement.spacedBy(2.dp)
