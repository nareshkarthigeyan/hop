package social.hop.ui.messages

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import social.hop.data.FriendRules
import social.hop.data.FriendState
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopSheet
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** chat lane: what the composer's "+" can start in a chat. */
internal enum class PlusAction { ViewOnce, Nudge, List, Countdown, Game, Doodle, Canvas, Split, File }

/** One tile of the "+" sheet. */
private data class PlusTile(val action: PlusAction, val title: String, val icon: ImageVector?, val emoji: String?)

/**
 * chat lane: the composer's "+": the things a chat can start besides a message. Each feature adds
 * its tile here; [onPick] opens it. Nudge only shows in a private chat with a friend.
 */
@Composable
internal fun ChatPlusSheet(chat: String, isGroup: Boolean, available: Set<PlusAction>, onPick: (PlusAction) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val friend by produceState(false, chat, isGroup) {
        value = !isGroup && runCatching { FriendRules.state(container.backend.profile(chat)) == FriendState.Friends }.getOrDefault(false)
    }
    val tiles = listOfNotNull(
        PlusTile(PlusAction.ViewOnce, "View once", null, "①"),
        PlusTile(PlusAction.Nudge, "Nudge", null, "👉").takeIf { friend },
        PlusTile(PlusAction.List, "List", ChatIcons.List, null),
        PlusTile(PlusAction.Countdown, "Countdown", ChatIcons.Hourglass, null),
        PlusTile(PlusAction.Game, "Games", ChatIcons.Game, null),
        PlusTile(PlusAction.Doodle, "Doodle", ChatIcons.Brush, null),
        PlusTile(PlusAction.Canvas, "Live canvas", null, "🎨"),
        PlusTile(PlusAction.Split, "Split a bill", null, "🧾"), // money lane (#95)
        PlusTile(PlusAction.File, "Send files", null, "📎").takeIf { friend }, // money lane (#94): friends only
    ).filter { it.action in available }
    HopSheet(onDismiss = onDismiss, tag = "chat-plus-sheet") {
        Text("Start something", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.m))
        if (tiles.isEmpty()) {
            Text("Nudges are for friends. Add each other as friends to nudge.", style = HopTheme.type.body, color = c.secondary, modifier = Modifier.padding(bottom = Space.l))
        }
        tiles.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                row.forEach { t ->
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.raised)
                            .clickable { onPick(t.action) }
                            .padding(vertical = 16.dp)
                            .testTag("plus-${t.action.name.lowercase()}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(c.surface), contentAlignment = Alignment.Center) {
                            if (t.icon != null) Icon(t.icon, null, Modifier.size(20.dp), tint = c.text) else Text(t.emoji.orEmpty(), style = HopTheme.type.title)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(t.title, style = HopTheme.type.label, color = c.text, textAlign = TextAlign.Center)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Spacer(Modifier.height(Space.s))
    }
}
