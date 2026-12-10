package social.hop.ui.messages.info

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatMedia
import social.hop.data.model.ChatMediaKind
import social.hop.data.model.Profile
import social.hop.links.LinkText
import social.hop.ui.components.Hairline
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Motion
import social.hop.ui.theme.Space

/**
 * What a chat info tab gets: the chat's own messages on this phone, and who may manage shared
 * things (group admins, or anyone in a private chat).
 */
data class ChatInfoContext(
    val chat: String,
    val items: List<ChatItem>,
    val me: Profile? = null,
    /** Group admins' feeds (empty in private chats). */
    val admins: Set<String> = emptySet(),
    /** The info screen's actions: open a message in the chat, open a link. */
    val actions: ChatInfoActions = ChatInfoActions(),
) {
    val isGroup: Boolean get() = ChatIds.isGroup(chat)
    val shared: ChatShared by lazy { ChatShared.of(items) }
}

class ChatInfoActions(
    /** Opens the chat at message [id]. */
    val showInChat: (id: String) -> Unit = {},
    val openLink: (url: String) -> Unit = {},
)

/**
 * A tab on the chat info page (Media, Files, Links, Splits, Lists).
 *
 * **Extension point.** A feature that shares things in chats adds one object here and lists it in
 * [ChatInfoTabs.all] (in the order it should appear). Its [count] decides whether the tab shows:
 * tabs with [alwaysShown] false stay hidden until there's something in them, so a half-built
 * feature never shows an empty promise. The content is plain [LazyListScope] items, so it scrolls
 * with the rest of the info page.
 */
interface ChatInfoTab {
    /** Stable id (test tag `info-tab-<id>`, saved selection). */
    val id: String
    val title: String
    /** Shown even when empty (with its empty state). */
    val alwaysShown: Boolean
    /** How many things the tab holds in this chat. */
    fun count(ctx: ChatInfoContext): Int
    /** The tab's rows. Called only for the selected tab. */
    fun LazyListScope.content(ctx: ChatInfoContext)
}

object ChatInfoTabs {
    /** Every tab, in display order. Files (#94) and Splits (#95) fill in their own objects. */
    val all: List<ChatInfoTab> get() = listOf(MediaTab, FilesTab, LinksTab, SplitsTab, ListsTab)

    /** The tabs to show for [ctx]. */
    fun visible(ctx: ChatInfoContext, tabs: List<ChatInfoTab> = all): List<ChatInfoTab> =
        tabs.filter { it.alwaysShown || it.count(ctx) > 0 }

    /** The selected tab, falling back to the first visible one when [id] isn't shown. */
    fun selected(id: String?, visible: List<ChatInfoTab>): ChatInfoTab? = visible.firstOrNull { it.id == id } ?: visible.firstOrNull()
}

/** Things shared in a chat, derived from its messages (newest first). Pure, unit tested. */
class ChatShared private constructor(
    val photos: List<Photo>,
    val links: List<Link>,
) {
    data class Photo(val item: ChatItem, val media: ChatMedia)
    data class Link(val url: String, val domain: String, val item: ChatItem)

    companion object {
        fun of(items: List<ChatItem>): ChatShared {
            // chat lane (#121): view-once photos never appear here.
            val live = items.filter { !it.removed && it.event == null && !social.hop.data.ViewOnce.isViewOnce(it) }.sortedByDescending { it.ts }
            val photos = live.flatMap { i -> i.media.filter { it.kind == ChatMediaKind.IMAGE }.map { Photo(i, it) } }
            val seen = HashSet<String>()
            val links = ArrayList<Link>()
            for (i in live) {
                val text = i.text ?: continue
                for (m in LinkText.urls(text)) {
                    if (seen.add(m.url.trimEnd('/').lowercase())) links += Link(m.url, LinkText.domain(m.url), i)
                }
            }
            return ChatShared(photos, links)
        }
    }
}

/**
 * The tab strip, pinned under the top bar as the page scrolls. The indicator slides between tabs
 * on the crisp spring.
 */
@Composable
fun ChatInfoTabBar(tabs: List<ChatInfoTab>, selected: ChatInfoTab?, counts: Map<String, Int>, onSelect: (ChatInfoTab) -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val density = LocalDensity.current
    val bounds = remember { mutableStateMapOf<String, Pair<Dp, Dp>>() }
    val target = selected?.let { bounds[it.id] }
    val x by animateDpAsState(target?.first ?: 0.dp, if (reduced) Motion.none() else Motion.crisp(), label = "tab-x")
    val w by animateDpAsState(target?.second ?: 0.dp, if (reduced) Motion.none() else Motion.crisp(), label = "tab-w")
    Column(Modifier.fillMaxWidth().background(c.background).testTag("info-tabs")) {
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Row(Modifier.padding(horizontal = Space.page - 4.dp)) {
                tabs.forEach { tab ->
                    val on = tab.id == selected?.id
                    val n = counts[tab.id] ?: 0
                    Row(
                        Modifier
                            .onGloballyPositioned { lc ->
                                with(density) { bounds[tab.id] = lc.positionInParentX().toDp() to lc.size.width.toDp() }
                            }
                            .clickable { onSelect(tab) }
                            .semantics { role = Role.Tab; this.selected = on }
                            .padding(horizontal = 10.dp, vertical = 12.dp)
                            .testTag("info-tab-${tab.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tab.title, style = HopTheme.type.label, color = if (on) c.text else c.secondary)
                        if (n > 0) {
                            Spacer(Modifier.width(5.dp))
                            Text(n.toString(), style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.tertiary)
                        }
                    }
                }
            }
            if (target != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .offset(x = x + Space.page - 4.dp + 10.dp)
                        .width((w - 20.dp).coerceAtLeast(0.dp))
                        .height(2.dp)
                        .background(c.text, RoundedCornerShape(1.dp)),
                )
            }
        }
        Hairline()
    }
}

private fun androidx.compose.ui.layout.LayoutCoordinates.positionInParentX(): Float =
    parentLayoutCoordinates?.let { p -> p.localPositionOf(this, androidx.compose.ui.geometry.Offset.Zero).x } ?: 0f
