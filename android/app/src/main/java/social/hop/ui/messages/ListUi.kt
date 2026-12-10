package social.hop.ui.messages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.data.ListItem
import social.hop.data.SharedList
import social.hop.data.SharedLists
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import kotlin.math.roundToInt

/** chat lane (#103): the list on a list card, if it reads. */
internal fun ChatItem.sharedList(): SharedList? =
    if (appCard == ChatAppKind.LIST && !removed) SharedLists.resolve(author.feed, apps) else null

/** Names for "Ticked by …": everyone who wrote in the chat, and "you". */
internal fun chatNames(items: List<ChatItem>): Map<FeedId, String> =
    items.associate { it.author.feed to if (it.fromMe) "you" else it.author.name }

/** Sends a list change in the background, telling the person if it fails. */
@Composable
internal fun rememberListOps(chat: String, cardId: String): (String) -> Unit {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    return remember(chat, cardId) {
        { data ->
            scope.launch {
                runCatching { ChatApps.send(container, chat, cardId, ChatAppKind.LIST_OP, data) }
                    .onFailure { container.toast(it.friendly()) }
            }
        }
    }
}

/** A round tick: fills with the accent and pops a little when ticked. */
@Composable
private fun TickCircle(done: Boolean, size: Int = 22) {
    val c = HopTheme.colors
    val bg by animateColorAsState(if (done) c.accent else c.surface, label = "tick")
    val pop by animateFloatAsState(if (done) 1f else 0.6f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium), label = "pop")
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(bg).border(1.5.dp, if (done) c.accent else c.tertiary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (done) Icon(HopIcons.Check, null, Modifier.size((size - 8).dp).scale(pop), tint = c.onAccent)
    }
}

@Composable
private fun ProgressLine(list: SharedList, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val f by animateFloatAsState(if (list.items.isEmpty()) 0f else list.done.toFloat() / list.items.size, spring(stiffness = Spring.StiffnessLow), label = "progress")
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.raised)) {
        Box(Modifier.fillMaxWidth(f).height(4.dp).clip(CircleShape).background(c.accent))
    }
}

/** The list card in the chat: its title, progress and first items (tick them right here). */
@Composable
internal fun ListCard(chat: String, item: ChatItem, list: SharedList, names: Map<FeedId, String>, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val send = rememberListOps(chat, item.id)
    Column(
        Modifier
            .widthIn(max = 300.dp)
            .fillMaxWidth(0.82f)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(14.dp)
            .testTag("list-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(CircleShape).background(c.accentSoft), contentAlignment = Alignment.Center) {
                Icon(ChatIcons.List, null, Modifier.size(18.dp), tint = c.accentText)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(list.title, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(list.progress, style = HopTheme.type.caption, color = c.secondary)
            }
        }
        Spacer(Modifier.height(10.dp))
        ProgressLine(list)
        if (list.items.isNotEmpty()) Spacer(Modifier.height(6.dp))
        list.items.take(CARD_ITEMS).forEach { li ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { haptics.tick(); send(SharedLists.tick(li.id, !li.done)) }
                    .padding(vertical = 6.dp)
                    .testTag("list-card-item"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TickCircle(li.done, 18)
                Spacer(Modifier.width(10.dp))
                ItemText(li, compact = true, modifier = Modifier.weight(1f))
            }
        }
        if (list.items.size > CARD_ITEMS) {
            Text("+${list.items.size - CARD_ITEMS} more", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.height(8.dp))
        Hairline()
        Text(
            "Open list",
            style = HopTheme.type.label,
            color = c.accentText,
            modifier = Modifier.padding(top = 10.dp).testTag("list-open"),
        )
    }
}

private const val CARD_ITEMS = 4

@Composable
private fun ItemText(li: ListItem, compact: Boolean, modifier: Modifier = Modifier, names: Map<FeedId, String> = emptyMap()) {
    val c = HopTheme.colors
    Column(modifier) {
        Text(
            li.text,
            style = (if (compact) HopTheme.type.callout else HopTheme.type.body).copy(textDecoration = if (li.done) TextDecoration.LineThrough else null),
            color = if (li.done) c.secondary else c.text,
            maxLines = if (compact) 1 else 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (!compact && li.done) {
            val who = li.doneBy?.let { names[it] ?: "someone" } ?: "someone"
            Text("Ticked by $who", style = HopTheme.type.caption, color = c.tertiary)
        }
    }
}

/**
 * The whole list: tick, tap to edit (or remove), drag the grip to reorder, add at the bottom.
 * Everyone in the chat sees each change as it lands.
 */
@Composable
internal fun ListSheet(chat: String, item: ChatItem, names: Map<FeedId, String>, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val send = rememberListOps(chat, item.id)
    val list = item.sharedList()
    if (list == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    var editing by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf(false) }
    // A move shows at once; the list from the records takes over when it catches up.
    var localOrder by remember { mutableStateOf<List<String>?>(null) }
    val liveOrder = list.items.map { it.id }
    LaunchedEffect(liveOrder) { if (localOrder != null && liveOrder == localOrder) localOrder = null }
    val byId = list.items.associateBy { it.id }
    val shown = localOrder?.mapNotNull { byId[it] }?.takeIf { it.size == list.items.size } ?: list.items

    HopSheet(onDismiss = onDismiss, tag = "list-sheet") {
        if (renaming) {
            InlineField(list.title, "List name", SharedLists.TITLE_MAX, HopTheme.type.headline, "list-rename") { t ->
                renaming = false
                if (t.isNotBlank() && t.trim() != list.title) send(SharedLists.rename(t))
            }
        } else {
            Text(
                list.title,
                style = HopTheme.type.headline,
                color = c.text,
                modifier = Modifier.clickable { renaming = true }.semantics { contentDescription = "${list.title}. Tap to rename" }.testTag("list-title"),
            )
        }
        Text(list.progress, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
        ProgressLine(list)
        Spacer(Modifier.height(Space.s))
        if (shown.isEmpty()) {
            Text("Nothing on it yet. Add the first thing below.", style = HopTheme.type.body, color = c.secondary, modifier = Modifier.padding(vertical = Space.l))
        }
        // Reordering: the dragged row follows the finger; the others make room with a spring.
        var rowHeight by remember { mutableFloatStateOf(0f) }
        var dragId by remember { mutableStateOf<String?>(null) }
        var dragY by remember { mutableFloatStateOf(0f) }
        var lastSlot by remember { mutableIntStateOf(-1) }
        val from = shown.indexOfFirst { it.id == dragId }
        val slot = if (from < 0 || rowHeight <= 0f) -1 else (from + (dragY / rowHeight).roundToInt()).coerceIn(0, shown.lastIndex)
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            shown.forEachIndexed { i, li ->
                val shift = when {
                    from < 0 || i == from -> 0f
                    slot > from && i in (from + 1)..slot -> -rowHeight
                    slot < from && i in slot until from -> rowHeight
                    else -> 0f
                }
                val animated by animateFloatAsState(shift, spring(stiffness = Spring.StiffnessMediumLow), label = "make-room")
                val dragging = li.id == dragId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { if (rowHeight == 0f) rowHeight = it.height.toFloat() }
                        .graphicsLayer {
                            translationY = if (dragging) dragY else animated
                            shadowElevation = if (dragging) 8f else 0f
                            scaleX = if (dragging) 1.02f else 1f
                            scaleY = if (dragging) 1.02f else 1f
                        }
                        .background(if (dragging) c.raised else c.surface, RoundedCornerShape(12.dp))
                        .padding(vertical = 4.dp)
                        .testTag("list-item"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).clickable { haptics.tick(); send(SharedLists.tick(li.id, !li.done)) }
                            .semantics { contentDescription = if (li.done) "Untick ${li.text}" else "Tick ${li.text}" }
                            .testTag("list-tick"),
                        contentAlignment = Alignment.Center,
                    ) { TickCircle(li.done) }
                    if (editing == li.id) {
                        Box(Modifier.weight(1f)) {
                            InlineField(li.text, "Item", SharedLists.ITEM_MAX, HopTheme.type.body, "list-edit") { t ->
                                editing = null
                                if (t.isNotBlank() && t.trim() != li.text) send(SharedLists.edit(li.id, t))
                            }
                        }
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).clickable { haptics.select(); editing = null; send(SharedLists.remove(li.id)) }
                                .semantics { contentDescription = "Remove ${li.text}" }.testTag("list-remove"),
                            contentAlignment = Alignment.Center,
                        ) { Icon(HopIcons.Trash, null, Modifier.size(20.dp), tint = c.danger) }
                    } else {
                        ItemText(li, compact = false, names = names, modifier = Modifier.weight(1f).clickable { editing = li.id }.padding(vertical = 6.dp))
                        Box(
                            Modifier
                                .size(44.dp)
                                .pointerInput(li.id, shown) {
                                    detectDragGestures(
                                        onDragStart = { dragId = li.id; dragY = 0f; lastSlot = i; haptics.longPress() },
                                        onDragEnd = {
                                            val f = shown.indexOfFirst { it.id == dragId }
                                            val to = if (f < 0 || rowHeight <= 0f) f else (f + (dragY / rowHeight).roundToInt()).coerceIn(0, shown.lastIndex)
                                            if (f >= 0 && to != f) {
                                                val moved = shown[f]
                                                send(SharedLists.move(moved.id, SharedLists.posForMove(shown, f, to)))
                                                localOrder = shown.map { it.id }.toMutableList().apply { removeAt(f); add(to, moved.id) }
                                            }
                                            dragId = null
                                            dragY = 0f
                                        },
                                        onDragCancel = { dragId = null; dragY = 0f },
                                    ) { change, d ->
                                        change.consume()
                                        dragY += d.y
                                        val f = shown.indexOfFirst { it.id == dragId }
                                        val s = if (f < 0 || rowHeight <= 0f) -1 else (f + (dragY / rowHeight).roundToInt()).coerceIn(0, shown.lastIndex)
                                        if (s != lastSlot) { lastSlot = s; haptics.tick() }
                                    }
                                }
                                .semantics { contentDescription = "Drag to reorder ${li.text}" }
                                .testTag("list-grip"),
                            contentAlignment = Alignment.Center,
                        ) { Icon(HopIcons.Grip, null, Modifier.size(20.dp), tint = c.tertiary) }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.s))
        AddItemField(enabled = list.items.size < SharedLists.ITEMS_MAX) { text ->
            val last = (localOrder?.mapNotNull { byId[it] } ?: list.items).lastOrNull()?.pos
            haptics.tick()
            send(SharedLists.add(SharedLists.newId(), text, SharedLists.between(last, null)))
        }
        if (item.fromMe) {
            Text(
                "Delete list",
                style = HopTheme.type.label,
                color = c.danger,
                modifier = Modifier
                    .padding(top = Space.m)
                    .clip(CircleShape)
                    .clickable {
                        scope.launch {
                            runCatching { container.backend.chatUnsend(chat, item.id) }
                                .onSuccess { ChatApps.touched(chat); onDismiss() }
                                .onFailure { container.toast(it.friendly()) }
                        }
                    }
                    .padding(vertical = 6.dp)
                    .testTag("list-delete"),
            )
        }
        Spacer(Modifier.height(Space.s))
    }
}

/** A one-line field that commits on Done (or when focus leaves). */
@Composable
private fun InlineField(initial: String, hint: String, max: Int, style: TextStyle, tag: String, onDone: (String) -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        if (text.isEmpty()) Text(hint, style = style, color = c.tertiary)
        BasicTextField(
            value = text,
            onValueChange = { text = it.replace("\n", " ").take(max) },
            singleLine = true,
            textStyle = style.copy(color = c.text),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone(text) }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag(tag),
        )
    }
}

@Composable
private fun AddItemField(enabled: Boolean, onAdd: (String) -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf("") }
    fun commit() {
        val t = text.trim()
        if (t.isNotEmpty()) onAdd(t)
        text = ""
    }
    Row(
        Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
            if (text.isEmpty()) Text(if (enabled) "Add an item" else "This list is full", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                value = text,
                onValueChange = { text = it.replace("\n", " ").take(SharedLists.ITEM_MAX) },
                enabled = enabled,
                singleLine = true,
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                // Done adds and keeps the keyboard up for the next one.
                keyboardActions = KeyboardActions(onDone = { commit() }),
                modifier = Modifier.fillMaxWidth().testTag("list-add-field"),
            )
        }
        Box(
            Modifier.size(40.dp).clip(CircleShape).clickable(enabled = text.isNotBlank()) { commit() }.semantics { contentDescription = "Add" }.testTag("list-add"),
            contentAlignment = Alignment.Center,
        ) { Icon(HopIcons.Plus, null, Modifier.size(20.dp), tint = if (text.isNotBlank()) c.accentText else c.tertiary) }
    }
}

/** Start a list: a name and, if you like, the first items (one per line). */
@Composable
internal fun NewListSheet(chat: String, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var title by remember { mutableStateOf("") }
    var items by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    HopSheet(onDismiss = onDismiss, tag = "new-list") {
        Text("New list", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.m))
        Field(title, { title = it.replace("\n", " ").take(SharedLists.TITLE_MAX) }, "Groceries, packing, films…", single = true, modifier = Modifier.focusRequester(focus).testTag("new-list-title"))
        Spacer(Modifier.height(Space.s))
        Field(items, { items = it }, "First items, one per line (optional)", single = false, modifier = Modifier.testTag("new-list-items"))
        Spacer(Modifier.height(Space.m))
        PillButton(
            if (busy) "Creating…" else "Create list",
            {
                busy = true
                haptics.send()
                scope.launch {
                    val t = title.trim()
                    val first = items.lines().map { it.trim().take(SharedLists.ITEM_MAX) }.filter { it.isNotEmpty() }.take(SharedLists.ITEMS_MAX)
                    runCatching {
                        ChatApps.start(container, chat, ChatAppKind.LIST, SharedLists.fallback(ChatApps.myName(container), t), SharedLists.card(t, first.map { SharedLists.newId() to it }))
                    }.onSuccess { onDismiss() }.onFailure { busy = false; container.toast(it.friendly()) }
                }
            },
            Modifier.fillMaxWidth().testTag("new-list-create"),
            style = ButtonStyle.Accent,
            enabled = title.isNotBlank() && !busy,
        )
        Spacer(Modifier.height(Space.s))
    }
}

@Composable
internal fun Field(value: String, onChange: (String) -> Unit, hint: String, single: Boolean, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (value.isEmpty()) Text(hint, style = HopTheme.type.body, color = c.tertiary)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = single,
            minLines = if (single) 1 else 3,
            maxLines = if (single) 1 else 8,
            textStyle = HopTheme.type.body.copy(color = c.text),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = if (single) ImeAction.Next else ImeAction.Default),
            modifier = modifier.fillMaxWidth(),
        )
    }
}
