package social.hop.ui.messages

import social.hop.ui.components.PlayfulButton
import social.hop.ui.components.PlayfulTone
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import social.hop.data.Countdown
import social.hop.data.Countdowns
import social.hop.data.Reminder
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.service.Reminders
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopSheet
import social.hop.ui.components.LocalNow
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** chat lane (#103): the countdown on a countdown card, if it reads. */
internal fun ChatItem.countdown(admins: Set<FeedId>): Countdown? =
    if (appCard == ChatAppKind.COUNTDOWN && !removed) Countdowns.resolve(author.feed, apps, admins) else null

/** A chat's countdowns (card id, countdown). */
internal fun chatCountdowns(items: List<ChatItem>, admins: Set<FeedId>): List<Pair<String, Countdown>> =
    items.mapNotNull { i -> i.countdown(admins)?.let { i.id to it } }

/** The group's owner and admins (they may change anyone's countdown); empty in a private chat. */
@Composable
internal fun rememberChatAdmins(chat: String): Set<FeedId> {
    val container = LocalAppContainer.current
    val admins by produceState(emptySet<FeedId>(), chat) {
        if (ChatIds.isGroup(chat)) {
            value = runCatching { container.backend.groups().firstOrNull { it.id == chat }?.let { setOf(it.owner) + it.admins } }.getOrNull().orEmpty()
        }
    }
    return admins
}

/** Keeps each countdown's "Today! 🎉" alert (a local reminder at 9 am on the day) in step. */
internal fun syncCountdownAlerts(context: social.hop.platform.PlatformContext, chat: String, all: List<Pair<String, Countdown>>, now: Long) {
    val reminders = Reminders.get(context)
    val book = reminders.book.value
    for ((id, c) in all) {
        val current = book.countdownAlert(chat, id)
        val at = Countdowns.alertAt(c.at)
        val want = !c.removed && at > now
        if (!want) {
            current?.let { reminders.cancel(it.id) }
        } else if (current == null || current.at != at || current.snippet != "${c.title} ${c.emoji}") {
            reminders.add(Reminder("cd:$id", chat, id, "", "${c.title} ${c.emoji}", at, now, countdown = true))
        }
    }
}

/** My feed id, once known. */
@Composable
internal fun rememberMyFeed(): FeedId? {
    val container = LocalAppContainer.current
    val me by produceState<FeedId?>(null) { value = runCatching { container.backend.me().feed }.getOrNull() }
    return me
}

/** Can I change [c]? Its creator or a group admin. */
private fun canEdit(c: Countdown, me: FeedId?, admins: Set<FeedId>) = me != null && (c.creator == me || me in admins)

/**
 * Pinned under the Jam bar: the soonest countdown ("Goa trip in 12 days ✈️") and how many more.
 * Tap for the dates, and to change or remove them.
 */
@Composable
internal fun CountdownBar(chat: String, items: List<ChatItem>, me: FeedId?) {
    val c = HopTheme.colors
    val context = LocalPlatformContext.current
    val now = LocalNow.current
    val admins = rememberChatAdmins(chat)
    val all = remember(items, admins) { chatCountdowns(items, admins) }
    val pinned = Countdowns.pinned(all, now)
    LaunchedEffect(all) { syncCountdownAlerts(context, chat, all, System.currentTimeMillis()) }
    var open by remember { mutableStateOf(false) }
    AnimatedVisibility(pinned.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val first = pinned.firstOrNull() ?: return@AnimatedVisibility
        val today = Countdowns.days(first.second.at, now) == 0L
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (today) c.accentSoft else c.background)
                    .clickable { open = true }
                    .padding(horizontal = Space.page, vertical = 10.dp)
                    .testTag("countdown-bar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(ChatIcons.Hourglass, null, Modifier.size(16.dp), tint = if (today) c.accentText else c.secondary)
                Spacer(Modifier.width(10.dp))
                Text(
                    Countdowns.headline(first.second, now),
                    style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = if (today) c.accentText else c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (pinned.size > 1) {
                    Text(
                        "+${pinned.size - 1}",
                        style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = c.secondary,
                        modifier = Modifier.background(c.raised, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Hairline()
        }
    }
    if (open) CountdownsSheet(chat, pinned, me, admins, onDismiss = { open = false })
}

/** Every live countdown in the chat with its date and time. */
@Composable
private fun CountdownsSheet(chat: String, list: List<Pair<String, Countdown>>, me: FeedId?, admins: Set<FeedId>, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val now = LocalNow.current
    var editing by remember { mutableStateOf<Pair<String, Countdown>?>(null) }
    editing?.let { e ->
        CountdownEditor(chat, e, onDismiss = { editing = null; onDismiss() })
        return
    }
    HopSheet(onDismiss = onDismiss, tag = "countdowns-sheet") {
        Text(if (list.size == 1) "Countdown" else "Countdowns", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.s))
        list.forEach { (id, cd) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("countdown-row"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) { Text(cd.emoji, fontSize = 22.sp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(Countdowns.headline(cd, now), style = HopTheme.type.body.copy(fontWeight = FontWeight.Medium), color = c.text)
                    Text(Countdowns.date(cd.at), style = HopTheme.type.caption, color = c.secondary)
                }
                if (canEdit(cd, me, admins)) {
                    Text(
                        "Edit",
                        style = HopTheme.type.label,
                        color = c.accentText,
                        modifier = Modifier.clip(CircleShape).clickable { editing = id to cd }.padding(8.dp).testTag("countdown-edit"),
                    )
                }
            }
        }
        Spacer(Modifier.height(Space.s))
    }
}

/** The card in the chat: the emoji, the days to go in big type, the title and the date. */
@Composable
internal fun CountdownCard(chat: String, item: ChatItem, cd: Countdown, me: FeedId?, admins: Set<FeedId>) {
    val c = HopTheme.colors
    val now = LocalNow.current
    var open by remember { mutableStateOf(false) }
    val (big, unit) = Countdowns.big(cd, now)
    val gone = cd.removed || Countdowns.days(cd.at, now) < 0
    Column(
        Modifier
            .widthIn(max = 260.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (!cd.removed && Countdowns.days(cd.at, now) == 0L) c.accentSoft else c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .clickable(enabled = !cd.removed) { open = true }
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .semantics { contentDescription = Countdowns.headline(cd, now) + ", " + Countdowns.date(cd.at) }
            .testTag("countdown-card"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(cd.emoji, fontSize = 30.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            if (!cd.removed) Text(big, style = HopTheme.type.display.copy(fontWeight = FontWeight.Bold), color = if (gone) c.secondary else c.text)
            if (unit.isNotEmpty() && !cd.removed) {
                Spacer(Modifier.width(6.dp))
                Text(unit, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(bottom = 6.dp))
            }
        }
        Text(cd.title, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(if (cd.removed) "Countdown removed" else Countdowns.date(cd.at), style = HopTheme.type.caption, color = c.secondary)
    }
    if (open) CountdownsSheet(chat, listOf(item.id to cd), me, admins, onDismiss = { open = false })
}

/** Start a countdown, or change or remove one ([existing]). */
@Composable
internal fun CountdownEditor(chat: String, existing: Pair<String, Countdown>?, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val old = existing?.second
    var title by remember { mutableStateOf(old?.title.orEmpty()) }
    var emoji by remember { mutableStateOf(old?.emoji ?: Countdowns.EMOJIS[1]) }
    var at by remember { mutableStateOf(old?.at) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    if (picking) {
        PickTime(onCancel = { picking = false }, onPick = { at = it; picking = false }, years = 5, initial = at, confirm = "Set")
        return
    }
    fun done(block: suspend () -> Unit) {
        busy = true
        haptics.send()
        scope.launch { runCatching { block() }.onSuccess { onDismiss() }.onFailure { busy = false; container.toast(it.friendly()) } }
    }
    HopSheet(onDismiss = onDismiss, tag = "countdown-editor") {
        Text(if (old == null) "New countdown" else "Edit countdown", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.m))
        Field(title, { title = it.replace("\n", " ").take(Countdowns.TITLE_MAX) }, "Goa trip, Maya's birthday…", single = true, modifier = Modifier.testTag("countdown-title"))
        Spacer(Modifier.height(Space.m))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Countdowns.EMOJIS.forEach { e ->
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (e == emoji) c.accentSoft else c.raised)
                        .border(1.5.dp, if (e == emoji) c.accent else c.raised, CircleShape)
                        .clickable { haptics.select(); emoji = e }
                        .testTag("countdown-emoji"),
                    contentAlignment = Alignment.Center,
                ) { Text(e, fontSize = 20.sp) }
            }
        }
        Spacer(Modifier.height(Space.m))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.raised).clickable { picking = true }.padding(horizontal = 14.dp, vertical = 14.dp).testTag("countdown-when"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ChatIcons.Calendar, null, Modifier.size(18.dp), tint = c.text)
            Spacer(Modifier.width(12.dp))
            Text(at?.let { Countdowns.date(it) } ?: "Pick a date and time", style = HopTheme.type.body, color = if (at == null) c.tertiary else c.text)
        }
        Spacer(Modifier.height(Space.m))
        val ok = title.isNotBlank() && at?.let { Countdowns.valid(it, System.currentTimeMillis()) } == true
        PlayfulButton(
            if (busy) "Saving…" else if (old == null) "Start countdown" else "Save",
            {
                val t = title.trim()
                val when0 = at ?: return@PlayfulButton
                if (existing == null) {
                    done { ChatApps.start(container, chat, ChatAppKind.COUNTDOWN, Countdowns.fallback(ChatApps.myName(container), t, emoji, when0), Countdowns.card(t, emoji, when0)) }
                } else {
                    done { ChatApps.send(container, chat, existing.first, ChatAppKind.COUNTDOWN_EDIT, Countdowns.edit(t, emoji, when0)) }
                }
            },
            Modifier.fillMaxWidth().testTag("countdown-save"),
            tone = PlayfulTone.Accent,
            enabled = ok && !busy,
        )
        if (at != null && !Countdowns.valid(at!!, System.currentTimeMillis())) {
            Text("Pick a time that hasn't passed yet", style = HopTheme.type.caption, color = c.danger, modifier = Modifier.padding(top = 6.dp))
        }
        if (existing != null) {
            PlayfulButton(
                "Remove countdown",
                { done { ChatApps.send(container, chat, existing.first, ChatAppKind.COUNTDOWN_EDIT, Countdowns.remove()) } },
                Modifier.fillMaxWidth().padding(top = Space.s).testTag("countdown-remove"),
                tone = PlayfulTone.Soft,
                enabled = !busy,
            )
        }
        Spacer(Modifier.height(Space.s))
    }
}
