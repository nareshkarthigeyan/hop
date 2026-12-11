package social.hop.ui.messages

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.data.EmojiCatalog
import social.hop.data.model.ChatReaction
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.theme.HopTheme

/** chat: reactions grouped by emoji, most first (ties: the one that came first). */
internal fun groupReactions(reactions: List<ChatReaction>): List<Pair<String, List<ChatReaction>>> =
    reactions.groupBy { it.emoji }.entries
        .mapIndexed { i, e -> Triple(i, e.key, e.value) }
        .sortedWith(compareByDescending<Triple<Int, String, List<ChatReaction>>> { it.third.size }.thenBy { it.first })
        .map { it.second to it.third }

/**
 * The chips under a bubble. Tap one to add or take back my reaction with that emoji;
 * long-press to see who reacted. A chip that appears (or whose count changes) pops.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReactionChips(messageId: String, reactions: List<ChatReaction>, onToggle: (String) -> Unit, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val grouped = groupReactions(reactions)
    // What was on screen when this row first composed doesn't pop (scrolling back to it).
    val known = remember(messageId) { HashMap(grouped.associate { it.first to it.second.size }) }
    Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((emoji, who) in grouped) {
            key(emoji) {
                val mine = who.any { it.author.isMe }
                val scale = remember { Animatable(if (known[emoji] == null && !reduced) 0f else 1f) }
                LaunchedEffect(who.size) {
                    val before = known[emoji]
                    known[emoji] = who.size
                    if (reduced) return@LaunchedEffect
                    when {
                        before == null -> scale.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 500f))
                        before != who.size -> {
                            scale.snapTo(1.18f)
                            scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 600f))
                        }
                    }
                }
                Row(
                    Modifier
                        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                        .clip(CircleShape)
                        .background(if (mine) c.accentSoft else c.surface)
                        .border(1.dp, if (mine) c.accent.copy(alpha = 0.5f) else c.hairline, CircleShape)
                        .combinedClickable(onClick = { onToggle(emoji) }, onLongClick = onOpen)
                        .semantics {
                            contentDescription = "$emoji ${who.size}" + if (mine) ", yours. Tap to remove" else ". Tap to react"
                        }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                        .testTag("reaction-chip"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(emoji, style = HopTheme.type.callout)
                    if (who.size > 1) Text(" ${who.size}", style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.secondary)
                }
            }
        }
    }
}

/** A big heart that pops over a bubble when it's double-tapped. [trigger] > 0 plays it once per change. */
@Composable
internal fun HeartPop(trigger: Int, modifier: Modifier = Modifier) {
    if (trigger == 0) return
    val scale = remember { Animatable(0f) }
    val alpha = remember { Animatable(0f) }
    val reduced = HopTheme.reducedMotion
    LaunchedEffect(trigger) {
        if (reduced) {
            alpha.snapTo(1f); scale.snapTo(1f)
            kotlinx.coroutines.delay(350)
            alpha.snapTo(0f)
            return@LaunchedEffect
        }
        alpha.snapTo(1f)
        scale.snapTo(0.3f)
        scale.animateTo(1.15f, spring(dampingRatio = 0.4f, stiffness = 500f))
        scale.animateTo(1f, spring(stiffness = 700f))
        kotlinx.coroutines.delay(220)
        launch { scale.animateTo(1.25f, tween(200)) }
        alpha.animateTo(0f, tween(200))
    }
    Text(
        "❤️",
        fontSize = 44.sp,
        modifier = modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value; this.alpha = alpha.value }
            .testTag("heart-pop"),
    )
}

/** Who reacted: a tab for all and one per emoji, each a list of people. */
@Composable
internal fun ReactorsSheet(reactions: List<ChatReaction>, onDismiss: () -> Unit, onRemoveMine: () -> Unit) {
    val c = HopTheme.colors
    val grouped = groupReactions(reactions)
    var tab by remember { mutableStateOf<String?>(null) }
    if (tab != null && grouped.none { it.first == tab }) tab = null
    HopSheet(onDismiss, tag = "reactors") {
        Text("Reactions", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = 10.dp))
        if (reactions.isEmpty()) {
            Text("No reactions any more.", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(vertical = 8.dp))
            return@HopSheet
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ReactorTab("All ${reactions.size}", tab == null, "reactors-tab-all") { tab = null }
            for ((emoji, who) in grouped) ReactorTab("$emoji ${who.size}", tab == emoji, "reactors-tab-$emoji") { tab = emoji }
        }
        Spacer(Modifier.height(8.dp))
        val shown = if (tab == null) reactions.sortedByDescending { it.author.isMe } else grouped.first { it.first == tab }.second
        LazyColumn(Modifier.fillMaxWidth().height((shown.size.coerceIn(1, 6) * 56).dp)) {
            items(shown, key = { it.author.feed }) { r ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (r.author.isMe) Modifier.clickable { onRemoveMine() } else Modifier)
                        .padding(vertical = 8.dp)
                        .testTag("reactor-${r.author.handle}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(r.author, 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (r.author.isMe) "You" else r.author.name, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (r.author.isMe) "Tap to remove" else "@${r.author.handle}", style = HopTheme.meta(HopTheme.type.caption), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(r.emoji, style = HopTheme.type.title)
                }
            }
        }
    }
}

@Composable
private fun ReactorTab(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Text(
        label,
        style = HopTheme.type.label.copy(fontFeatureSettings = "tnum"),
        color = if (selected) c.background else c.text,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) c.text else c.raised)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag(tag),
    )
}

/**
 * The full emoji picker: search by name, Recent (kept on this phone), then every
 * category; the chips at the top jump to a category.
 */
@Composable
internal fun EmojiPickerSheet(current: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val recent by container.emojiRecents.recent.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val sections = remember(recent) {
        buildList {
            if (recent.isNotEmpty()) add(Triple("recent", "Recent", recent))
            for (cat in EmojiCatalog.categories) add(Triple(cat.key, cat.title, cat.emoji.map { it.glyph }))
        }
    }
    // Grid index of each section header.
    val headerIndex = remember(sections) {
        var i = 0
        sections.associate { (key, _, list) -> (key to i).also { i += 1 + list.size } }
    }
    val pick = { e: String -> container.emojiRecents.used(e); onPick(e) }
    HopSheet(onDismiss, tag = "emoji-picker") {
        Row(
            Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(HopIcons.Search, null, Modifier.size(16.dp), tint = c.tertiary)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("Search emoji", style = HopTheme.type.body, color = c.tertiary)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth().testTag("emoji-search"),
                )
            }
        }
        if (query.isBlank()) {
            Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((key, title, _) in sections) {
                    ReactorTab(title, false, "emoji-cat-$key") { scope.launch { grid.animateScrollToItem(headerIndex[key] ?: 0) } }
                }
            }
        }
        val results = remember(query) { if (query.isBlank()) emptyList() else EmojiCatalog.search(query).map { it.glyph } }
        LazyVerticalGrid(
            GridCells.Adaptive(44.dp),
            Modifier.fillMaxWidth().height(340.dp).padding(top = 8.dp).testTag("emoji-grid"),
            state = grid,
        ) {
            if (query.isNotBlank()) {
                if (results.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("No emoji match “${query.trim()}”", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(vertical = 16.dp))
                    }
                }
                items(results, key = { "q-$it" }) { e -> EmojiCell(e, e == current, pick) }
            } else {
                for ((key, title, list) in sections) {
                    item(key = "h-$key", span = { GridItemSpan(maxLineSpan) }) {
                        Text(title, style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = c.secondary, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                    }
                    items(list, key = { "$key-$it" }) { e -> EmojiCell(e, e == current, pick) }
                }
            }
        }
    }
}

@Composable
private fun EmojiCell(emoji: String, selected: Boolean, onPick: (String) -> Unit) {
    val c = HopTheme.colors
    val name = remember(emoji) { EmojiCatalog.named(emoji)?.name ?: emoji }
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (selected) c.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(remember { MutableInteractionSource() }, androidx.compose.material3.ripple(bounded = false, radius = 22.dp)) { onPick(emoji) }
            .semantics { contentDescription = name }
            .testTag("emoji-$emoji"),
        contentAlignment = Alignment.Center,
    ) { Text(emoji, fontSize = 26.sp) }
}

/** Picks the next reaction: tapping the emoji I already reacted with takes it back. */
internal fun nextReaction(mine: String?, tapped: String): String = if (mine == tapped) "" else tapped
