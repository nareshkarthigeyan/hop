package social.hop.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.data.model.JamLimits
import social.hop.data.model.Profile
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.jam.JamLogo
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/*
 * profile (#97): "Start a Jam" from Discover. Just me (a personal Jam friends can see, #92) or in a chat;
 * a chat hands over to the Jam lane's own start sheet, so Jam logic lives in one place.
 */

/** A chat a Jam can start in: a group or a private chat. */
data class JamChatChoice(val id: String, val name: String, val group: Boolean, val peer: Profile?, val lastTs: Long)

object StartJam {
    /** Groups and private chats, most recent first; groups I've left are out. */
    fun choices(groups: List<social.hop.data.model.Group>, chats: List<social.hop.data.model.Conversation>, blocked: Set<String> = emptySet()): List<JamChatChoice> =
        (
            groups.filter { it.iAmMember }.map { JamChatChoice(it.id, it.name, true, null, it.lastTs ?: 0) } +
                chats.filter { it.peer.feed !in blocked }.map { JamChatChoice(it.peer.feed, it.peer.name, false, it.peer, it.lastTs) }
            )
            .distinctBy { it.id }
            .sortedWith(compareByDescending<JamChatChoice> { it.lastTs }.thenBy { it.name.lowercase() })
}

private enum class Step { Choose, Me, Chat }

/** The start sheet. [onChat] takes over with the Jam lane's sheet for that chat. */
@Composable
internal fun StartJamSheet(onDismiss: () -> Unit, onChat: (String) -> Unit) {
    val container = LocalAppContainer.current
    val m = container.jam
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val jam by m.jam.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    val personal = container.backend.personalJams
    var step by rememberSaveable { mutableStateOf(if (personal) Step.Choose else Step.Chat) }
    var title by rememberSaveable { mutableStateOf("") }
    HopSheet(onDismiss, tag = "discover-jam-sheet") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JamLogo(44.dp, bobbing = true)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Start a Jam", style = HopTheme.type.title, color = c.text)
                Text("Listen and watch together, live", style = HopTheme.type.caption, color = c.secondary)
            }
        }
        Spacer(Modifier.height(18.dp))
        val current = jam
        if (current != null) {
            Text("You're in “${current.title}”. One Jam at a time.", style = HopTheme.type.body, color = c.text)
            Spacer(Modifier.height(14.dp))
            PillButton("Open my Jam", { m.expanded.value = true; onDismiss() }, Modifier.fillMaxWidth().testTag("discover-jam-open"), style = ButtonStyle.Accent)
            return@HopSheet
        }
        when (step) {
            Step.Choose -> {
                Choice({ JamLogo(26.dp) }, "Just me", "A Jam of your own. Friends see it in Discover and can join.", "jam-just-me") { step = Step.Me }
                Spacer(Modifier.height(Space.s))
                Choice({ Icon(HopIcons.Messages, null, Modifier.size(22.dp), tint = HopTheme.colors.text) }, "In a chat…", "Pick a chat or group. Everyone in it gets an invite.", "jam-in-chat") { step = Step.Chat }
            }
            Step.Me -> {
                Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
                    if (title.isEmpty()) Text("Name it (optional)", style = HopTheme.type.body, color = c.tertiary)
                    BasicTextField(
                        title,
                        { if (it.length <= JamLimits.TITLE_MAX_CHARS) title = it.replace('\n', ' ') },
                        Modifier.fillMaxWidth().testTag("discover-jam-title"),
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { haptics.tick(); m.startJam("", title.ifBlank { "Jam" }); onDismiss() }),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Your friends can see it and join. Nothing is saved: the queue and the chat go away when it ends.",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                )
                Spacer(Modifier.height(16.dp))
                PillButton(
                    if (busy == "") "Starting…" else "Start",
                    { haptics.tick(); m.startJam("", title.ifBlank { "Jam" }); onDismiss() },
                    Modifier.fillMaxWidth().testTag("discover-jam-start"),
                    style = ButtonStyle.Accent,
                    enabled = busy == null,
                    leading = HopIcons.Jam,
                )
            }
            Step.Chat -> {
                val choices by produceState<List<JamChatChoice>?>(null) {
                    value = runCatching {
                        StartJam.choices(container.backend.groups(), container.backend.conversations())
                    }.getOrDefault(emptyList())
                }
                val list = choices
                when {
                    list == null -> Spacer(Modifier.height(120.dp))
                    list.isEmpty() -> Text(
                        "No chats yet. Message a friend or join a group, then start a Jam there.",
                        style = HopTheme.type.body,
                        color = c.secondary,
                        modifier = Modifier.padding(vertical = Space.m).testTag("jam-no-chats"),
                    )
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("jam-chat-list")) {
                        items(list, key = { it.id }) { ch -> ChatChoiceRow(ch) { onChat(ch.id) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun Choice(icon: @Composable () -> Unit, title: String, sub: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.raised)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.m, vertical = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            Text(sub, style = HopTheme.type.caption, color = c.secondary)
        }
        Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
    }
}

@Composable
private fun ChatChoiceRow(ch: JamChatChoice, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 10.dp).testTag("jam-chat-${ch.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ch.peer != null) Avatar(ch.peer, 40.dp) else GroupCluster(ch.id, 3, size = 40.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(ch.name, style = HopTheme.type.body, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (ch.group) "Group" else "Private chat", style = HopTheme.type.caption, color = c.secondary)
        }
    }
}
