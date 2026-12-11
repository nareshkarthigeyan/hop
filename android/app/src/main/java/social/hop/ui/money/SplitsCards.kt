package social.hop.ui.money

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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import social.hop.data.Expense
import social.hop.data.Money
import social.hop.data.amountWords
import social.hop.data.Payment
import social.hop.data.Splits
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.data.model.Profile
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme

/** The people of a chat for splitting: everyone in it now, me first. */
data class MoneyPeople(
    val me: FeedId?,
    val members: List<Profile>,
    private val known: Map<FeedId, String> = emptyMap(),
    /** #94: files sent together, by their first card (drawn as one grouped card). */
    val fileBursts: Map<String, List<ChatItem>> = emptyMap(),
) {
    private val followers: Set<String> = fileBursts.values.flatMap { it.drop(1).map { i -> i.id } }.toSet()

    /** A file offer drawn inside an earlier offer's grouped card (so the chat skips it). */
    fun inFileBurst(id: String): Boolean = id in followers

    /** "You", their name, or a name from the chat for someone who has left. */
    fun name(feed: FeedId): String = when {
        feed == me -> "You"
        else -> members.firstOrNull { it.feed == feed }?.name ?: known[feed] ?: "Someone"
    }

    /** Lower-case "you" in the middle of a sentence. */
    fun inline(feed: FeedId): String = if (feed == me) "you" else name(feed)

    fun profile(feed: FeedId): Profile? = members.firstOrNull { it.feed == feed }

    companion object {
        /** Names for everyone who wrote in the chat (covers people who have left). */
        fun known(items: List<ChatItem>): Map<FeedId, String> = items.associate { it.author.feed to it.author.name }
    }
}

/** Loads the people of [chat]: a group's members, or the two of us in a private chat. */
@Composable
fun rememberMoneyPeople(chat: String, items: List<ChatItem>): MoneyPeople {
    val container = LocalAppContainer.current
    val known = remember(items) { MoneyPeople.known(items) }
    val bursts = remember(items) { social.hop.data.FileWords.bursts(items) }
    val loaded by produceState<Pair<FeedId?, List<Profile>>>(null to emptyList(), chat) {
        val me = runCatching { container.backend.me() }.getOrNull()
        val members = if (ChatIds.isGroup(chat)) {
            runCatching { container.backend.groups().firstOrNull { it.id == chat }?.members }.getOrNull().orEmpty()
        } else {
            listOfNotNull(me, runCatching { container.backend.profile(chat) }.getOrNull())
        }
        val ordered = members.distinctBy { it.feed }.sortedWith(compareBy<Profile>({ it.feed != me?.feed }, { it.name.lowercase() }))
        value = me?.feed to (if (me != null && ordered.none { it.feed == me.feed }) listOf(me) + ordered else ordered)
    }
    return remember(loaded, known, bursts) { MoneyPeople(loaded.first, loaded.second, known, bursts) }
}

/** What the sheets are asked to show, from a card, the info page or the "+" sheet. */
object MoneyOpen {
    sealed interface Ask { val chat: String }
    data class Add(override val chat: String) : Ask
    data class Edit(override val chat: String, val id: String) : Ask
    data class Details(override val chat: String, val id: String) : Ask
    data class Settle(override val chat: String, val from: FeedId? = null, val to: FeedId? = null, val amount: Long? = null, val currency: String? = null) : Ask
    /** #94: pick files to send to this friend. */
    data class SendFile(override val chat: String) : Ask
    /** #94: review the file offered on [card] (accept or decline). */
    data class FileOffer(override val chat: String, val card: String) : Ask
    /** #94: this chat's files (from a card that's already answered). */
    data class Files(override val chat: String) : Ask

    private val _pending = MutableStateFlow<Ask?>(null)
    val pending: StateFlow<Ask?> = _pending.asStateFlow()

    fun request(ask: Ask) { _pending.value = ask }
    fun clear() { _pending.value = null }
}

/** My part in one expense, for its card and rows: "You owe ₹300", "You lent ₹900", "Not involved". */
internal data class MyPart(val text: String, val tone: Tone) {
    enum class Tone { Owe, Lent, None }
}

internal fun myPart(e: Expense, me: FeedId?): MyPart {
    val d = e.current
    val owed = d.owed ?: return MyPart("", MyPart.Tone.None)
    if (me == null) return MyPart("", MyPart.Tone.None)
    val net = Splits.myShare(d, me)
    return when {
        net < 0 -> MyPart("You owe ${Money.format(-net, d.currency)}", MyPart.Tone.Owe)
        net > 0 -> MyPart("You lent ${Money.format(net, d.currency)}", MyPart.Tone.Lent)
        me in owed || d.payer == me -> MyPart("Your share's paid", MyPart.Tone.None)
        else -> MyPart("Not involved", MyPart.Tone.None)
    }
}

@Composable
internal fun toneColor(t: MyPart.Tone): Color = when (t) {
    MyPart.Tone.Owe -> HopTheme.colors.accentText
    MyPart.Tone.Lent -> HopTheme.colors.text
    MyPart.Tone.None -> HopTheme.colors.secondary
}

/** A round badge with the receipt glyph. */
@Composable
internal fun ReceiptBadge(size: Int = 34, done: Boolean = false, currency: String = "INR") {
    val c = HopTheme.colors
    Box(Modifier.size(size.dp).clip(CircleShape).background(if (done) c.raised else c.accentSoft), contentAlignment = Alignment.Center) {
        if (done) {
            Icon(HopIcons.Check, null, Modifier.size((size * 0.5).dp), tint = c.text)
        } else {
            Text(social.hop.data.Money.symbol(currency).trim(), style = HopTheme.type.label.copy(fontWeight = FontWeight.Bold), color = c.accentText, maxLines = 1)
        }
    }
}

/**
 * An expense in the chat: "Dinner / Maya paid ₹1,200 · split 4 ways", then my part. Tap for the
 * details (shares, history, edit).
 */
@Composable
fun ExpenseCard(e: Expense, people: MoneyPeople, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val d = e.current
    val part = myPart(e, people.me)
    Column(
        Modifier
            .widthIn(max = 300.dp)
            .fillMaxWidth(0.82f)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .testTag("expense-card"),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            ReceiptBadge(currency = d.currency)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    d.note.ifBlank { "Expense" },
                    style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold, textDecoration = if (e.deleted) TextDecoration.LineThrough else null),
                    color = if (e.deleted) c.secondary else c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val ways = d.split.weights.count { it.value > 0 }
                Text(
                    "${people.name(d.payer)} paid ${Money.format(d.amount, d.currency)} · " + if (ways == 1) "for ${people.inline(d.split.weights.keys.first())}" else "split $ways ways",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (e.deleted) {
                Text("Deleted", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(1f))
            } else {
                Text(part.text, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), color = toneColor(part.tone), modifier = Modifier.weight(1f).testTag("expense-card-part"))
            }
            if (e.edited && !e.deleted) Text("Edited", style = HopTheme.type.caption, color = c.tertiary)
        }
    }
}

/** A settle-up in the chat: "✓ Ben paid Maya ₹300". */
@Composable
fun PaymentCard(p: Payment, people: MoneyPeople, onOpen: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .widthIn(max = 300.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = social.hop.ui.theme.Space.l, vertical = social.hop.ui.theme.Space.m)
            .testTag("payment-card"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ReceiptBadge(28, done = true)
        Column {
            Text(
                "${people.name(p.from)} paid ${people.inline(p.to)}",
                style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold, textDecoration = if (p.deleted) TextDecoration.LineThrough else null),
                color = if (p.deleted) c.secondary else c.text,
            )
            Text(
                p.amountWords() + (if (p.note.isNotBlank()) " · ${p.note}" else "") + if (p.deleted) " · deleted" else " · settled up",
                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                color = c.secondary,
            )
        }
    }
}

/** The money card for a chat item, if it is one that reads. */
@Composable
fun MoneyCard(chat: String, item: ChatItem, people: MoneyPeople) {
    if (item.appCard == social.hop.data.MoneyKind.FILE_OFFER) {
        social.hop.ui.files.FileOfferCardView(chat, item, people, people.fileBursts[item.id]) // #94
        return
    }
    val e = remember(item) { Splits.expense(item) }
    val p = remember(item) { Splits.payment(item) }
    when {
        e != null -> ExpenseCard(e, people) { MoneyOpen.request(MoneyOpen.Details(chat, item.id)) }
        p != null -> PaymentCard(p, people) { MoneyOpen.request(MoneyOpen.Details(chat, item.id)) }
    }
}

/**
 * Does this item draw as one of this lane's cards (an expense, a payment, a file offer)?
 * Otherwise its fallback text shows as a message.
 */
fun moneyCardReads(item: ChatItem): Boolean = !item.removed && when (item.appCard) {
    social.hop.data.MoneyKind.FILE_OFFER -> social.hop.data.FileShare.offer(item) != null
    else -> Splits.isMoneyCard(item) && (Splits.expense(item) != null || Splits.payment(item) != null)
}

/** "12 Dec", or "12 Dec 2025" in another year. */
internal fun moneyDay(ts: Long, now: Long = System.currentTimeMillis()): String {
    val cal = { t: Long -> java.util.Calendar.getInstance().apply { timeInMillis = t }.get(java.util.Calendar.YEAR) }
    val p = if (cal(ts) == cal(now)) "d MMM" else "d MMM yyyy"
    return java.text.SimpleDateFormat(p, java.util.Locale.getDefault()).format(java.util.Date(ts))
}

/** "9:41 pm". */
internal fun moneyClock(ts: Long): String = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(ts))
