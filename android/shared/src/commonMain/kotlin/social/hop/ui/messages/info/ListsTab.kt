package social.hop.ui.messages.info

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import social.hop.data.Countdowns
import social.hop.data.model.ChatItem
import social.hop.ui.components.LocalNow
import social.hop.ui.messages.ChatIcons
import social.hop.ui.messages.ListSheet
import social.hop.ui.messages.chatNames
import social.hop.ui.messages.countdown
import social.hop.ui.messages.sharedList
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** Lists and countdowns made in the chat (#103), newest first. Tap a list to open it. */
object ListsTab : ChatInfoTab {
    override val id = "lists"
    override val title = "Lists"
    override val alwaysShown = true
    override fun count(ctx: ChatInfoContext) = entries(ctx).size

    private fun entries(ctx: ChatInfoContext): List<ChatItem> =
        ctx.items.filter { it.sharedList() != null || it.countdown(ctx.admins)?.removed == false }.sortedByDescending { it.ts }

    override fun LazyListScope.content(ctx: ChatInfoContext) {
        val all = entries(ctx)
        if (all.isEmpty()) {
            item("lists-empty") { InfoEmpty("No lists yet", "Start a shopping list, a packing list or a countdown with + in the chat. They show up here.") }
            return
        }
        items(all, key = { "list-" + it.id }) { item -> ListRow(ctx, item) }
    }

    @Composable
    private fun ListRow(ctx: ChatInfoContext, item: ChatItem) {
        val c = HopTheme.colors
        val now = LocalNow.current
        var open by remember { mutableStateOf(false) }
        val list = item.sharedList()
        val cd = if (list == null) item.countdown(ctx.admins) else null
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { if (list != null) open = true else ctx.actions.showInChat(item.id) }
                .padding(horizontal = Space.page, vertical = 12.dp)
                .testTag("info-list"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) {
                if (list != null) Icon(ChatIcons.List, null, Modifier.size(20.dp), tint = c.text) else Text(cd?.emoji.orEmpty(), fontSize = 20.sp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    list?.title ?: cd?.let { Countdowns.headline(it, now) }.orEmpty(),
                    style = HopTheme.type.body.copy(fontWeight = FontWeight.Medium),
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    list?.progress ?: cd?.let { Countdowns.date(it.at) }.orEmpty(),
                    style = HopTheme.type.caption,
                    color = c.secondary,
                )
            }
        }
        if (open) ListSheet(ctx.chat, item, chatNames(ctx.items), onDismiss = { open = false })
    }
}
