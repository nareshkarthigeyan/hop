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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.data.Money
import social.hop.data.model.FeedId
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * money lane (#95): picking people for a payment or a bill, as people (avatar and name), not a
 * row of chips. "[Ana] → [Maya]" reads as the sentence it is.
 */

/** A person's avatar, or their initial for someone who has left the chat. */
@Composable
internal fun MoneyAvatar(feed: FeedId, people: MoneyPeople, size: Dp) {
    val p = people.profile(feed)
    if (p != null) {
        Avatar(p, size)
    } else {
        val c = HopTheme.colors
        Box(Modifier.size(size).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) {
            Text(people.name(feed).take(1).uppercase(), style = HopTheme.type.label, color = c.secondary)
        }
    }
}

/** A big tappable person: avatar over name. [role] ("pays", "gets") sits quietly underneath. */
@Composable
private fun PersonCard(feed: FeedId?, people: MoneyPeople, role: String, tag: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(c.raised)
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 8.dp)
            .semantics { contentDescription = "$role: ${feed?.let { people.name(it) } ?: "choose"}" }
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (feed != null) {
            MoneyAvatar(feed, people, 48.dp)
        } else {
            Box(Modifier.size(48.dp).clip(CircleShape).border(1.5.dp, c.hairline, CircleShape), contentAlignment = Alignment.Center) {
                Icon(HopIcons.Plus, null, tint = c.tertiary, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            feed?.let { people.name(it) } ?: "Choose",
            style = HopTheme.type.label,
            color = if (feed != null) c.text else c.tertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(role, style = HopTheme.type.caption, color = c.tertiary)
    }
}

/**
 * "[payer] → [payee]": two person cards with an arrow between that swaps them. Tapping a card
 * picks someone else for that side.
 */
@Composable
internal fun PayerPayeeRow(from: FeedId?, to: FeedId?, people: MoneyPeople, onPickFrom: () -> Unit, onPickTo: () -> Unit, onSwap: () -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PersonCard(from, people, if (from == people.me) "pay" else "pays", "settle-from", onPickFrom, Modifier.weight(1f))
        Column(Modifier.padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("→", style = HopTheme.type.title.copy(fontWeight = FontWeight.SemiBold), color = c.text)
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(c.background)
                    .border(1.dp, c.hairline, CircleShape)
                    .clickable(enabled = from != null && to != null, onClick = onSwap)
                    .semantics { contentDescription = "Swap who pays" }
                    .testTag("settle-swap"),
                contentAlignment = Alignment.Center,
            ) { Icon(HopIcons.Repost, null, tint = c.secondary, modifier = Modifier.size(16.dp)) }
        }
        PersonCard(to, people, if (to == people.me) "get" else "gets", "settle-to", onPickTo, Modifier.weight(1f))
    }
}

/** "Paid by [avatar You] ▾": one compact person row for a bill. */
@Composable
internal fun PaidByRow(payer: FeedId?, people: MoneyPeople, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .clip(CircleShape)
            .background(c.raised)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)
            .testTag("expense-payer"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Paid by", style = HopTheme.type.body, color = c.secondary)
        Spacer(Modifier.width(10.dp))
        if (payer != null) MoneyAvatar(payer, people, 28.dp)
        Spacer(Modifier.width(8.dp))
        Text(payer?.let { people.name(it) } ?: "Choose", style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(4.dp))
        Icon(HopIcons.Chevron, null, tint = c.tertiary, modifier = Modifier.size(16.dp).rotate(90f))
    }
}

/** "owes ₹1,313", "gets back ₹500" or "even", from someone's net in [currency]. */
internal fun balanceWords(net: Long?, currency: String, you: Boolean): String = when {
    net == null || net == 0L -> if (you) "you're even" else "even"
    net > 0 -> (if (you) "get back " else "gets back ") + Money.format(net, currency)
    else -> (if (you) "owe " else "owes ") + Money.format(-net, currency)
}

/** The member list a person card opens: avatar, name and where they stand. */
@Composable
internal fun MemberPicker(
    title: String,
    candidates: List<FeedId>,
    people: MoneyPeople,
    balances: Map<FeedId, Long>,
    currency: String,
    selected: FeedId?,
    disabled: FeedId?,
    onPick: (FeedId) -> Unit,
    onDismiss: () -> Unit,
) {
    HopSheet(onDismiss = onDismiss, tag = "money-member-picker") {
        MemberPickerBody(title, candidates, people, balances, currency, selected, disabled, onPick)
    }
}

@Composable
internal fun MemberPickerBody(
    title: String,
    candidates: List<FeedId>,
    people: MoneyPeople,
    balances: Map<FeedId, Long>,
    currency: String,
    selected: FeedId?,
    disabled: FeedId?,
    onPick: (FeedId) -> Unit,
) {
    val c = HopTheme.colors
    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
        Text(title, style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.m))
        candidates.forEach { f ->
            val off = f == disabled
            val net = balances[f]
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (f == selected) c.raised else c.surface)
                    .clickable(enabled = !off) { onPick(f) }
                    .padding(horizontal = 10.dp, vertical = 10.dp)
                    .testTag("money-member"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MoneyAvatar(f, people, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(people.name(f), style = HopTheme.type.body, color = if (off) c.tertiary else c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (off) "Already on the other side" else balanceWords(net, currency, f == people.me),
                        style = HopTheme.type.caption,
                        color = if (!off && net != null && net < 0) c.accentText else c.tertiary,
                    )
                }
                if (f == selected) Icon(HopIcons.Check, null, tint = c.text, modifier = Modifier.size(20.dp))
            }
        }
    }
}
