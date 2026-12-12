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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.Expense
import social.hop.data.Ledger
import social.hop.data.Money
import social.hop.data.amountWords
import social.hop.data.MoneyPrefs
import social.hop.data.Payment
import social.hop.data.Splits
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.PillButton
import social.hop.ui.settings.settingsSwitchColors
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** The Splits tab on a chat's info page (#95, #108): balances, settle up, and every expense. */
object SplitsInfo {
    /** Expenses and payments in the chat (the tab's count). */
    fun count(items: List<ChatItem>): Int = items.count { moneyCardReads(it) }
}

/** "You're owed ₹900" / "You owe ₹300" / "You're all square", per currency. */
internal fun myStanding(net: Long, currency: String): String = when {
    net > 0 -> "You're owed ${Money.format(net, currency)}"
    net < 0 -> "You owe ${Money.format(-net, currency)}"
    else -> "You're all square"
}

/** The Splits tab's content, in one piece (its sheets live with it). */
@Composable
fun SplitsPanel(chat: String, items: List<ChatItem>) {
    val people = rememberMoneyPeople(chat, items)
    val ledger = remember(items) { Splits.ledger(items) }
    val context = LocalPlatformContext.current
    val prefs = remember { MoneyPrefs.get(context) }
    val noSimplify by prefs.noSimplify.collectAsState()
    val fx = remember { social.hop.data.FxRates.get(context) }
    val convertOn by fx.converted.collectAsState()
    val home by fx.home.collectAsState()
    val table by fx.table.collectAsState()
    val ratesOn by fx.on.collectAsState()
    val recent by fx.recent.collectAsState()
    var pickHome by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(convertOn, home, ratesOn) { if (convertOn) fx.refresh() }
    if (pickHome) CurrencySheet(home, recent, onPick = { fx.setHome(it); pickHome = false }, onDismiss = { pickHome = false })
    MoneySheets(chat, items)
    SplitsContent(
        chat = chat,
        ledger = ledger,
        people = people,
        simplify = chat !in noSimplify,
        onSimplify = { prefs.setSimplify(chat, it) },
        onAdd = { MoneyOpen.request(MoneyOpen.Add(chat)) },
        onSettle = { from, to, amount, cur -> MoneyOpen.request(MoneyOpen.Settle(chat, from, to, amount, cur)) },
        onOpen = { MoneyOpen.request(MoneyOpen.Details(chat, it)) },
        convert = ConvertView(convertOn, home, table?.takeIf { it.has(home) }, ratesOn),
        onConvert = fx::setConverted,
        onHome = { pickHome = true },
    )
}

/** Pure content for [SplitsPanel] (screenshots pass fake data). */
@Composable
fun SplitsContent(
    chat: String,
    ledger: Ledger,
    people: MoneyPeople,
    simplify: Boolean,
    onSimplify: (Boolean) -> Unit,
    onAdd: () -> Unit,
    onSettle: (from: FeedId?, to: FeedId?, amount: Long?, currency: String?) -> Unit,
    onOpen: (id: String) -> Unit,
    convert: ConvertView = ConvertView(),
    onConvert: (Boolean) -> Unit = {},
    onHome: () -> Unit = {},
) {
    val c = HopTheme.colors
    val me = people.me
    val group = ChatIds.isGroup(chat)
    Column(Modifier.fillMaxWidth().testTag("splits-panel")) {
        if (ledger.isEmpty) {
            // TODO(lane/mascot): swap in the mascot empty state once lane/mascot merges.
            EmptyState(
                "Split a bill",
                "Add dinner, rent or a trip and Hop works out who owes whom. Only people in this chat see it, and nobody's balance is ever on a profile.",
                Modifier.testTag("splits-empty"),
                action = "Add an expense",
                onAction = onAdd,
            )
            return@Column
        }
        // Where I stand, per currency.
        Column(
            Modifier
                .padding(horizontal = Space.page, vertical = Space.m)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
                .padding(Space.l)
                .testTag("splits-summary"),
        ) {
            val mine = ledger.currencies.map { cur -> cur to (me?.let { ledger.balances[cur]?.get(it) } ?: 0L) }
            val shown = mine.filter { it.second != 0L }.ifEmpty { listOf((ledger.currencies.firstOrNull() ?: Money.DEFAULT_CURRENCY) to 0L) }
            shown.forEachIndexed { i, (cur, net) ->
                Text(
                    myStanding(net, cur),
                    style = (if (i == 0) HopTheme.type.title else HopTheme.type.body).copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold),
                    color = c.text,
                )
            }
            val conv = convert.total(mine.toMap())?.takeIf { mine.size > 1 || mine.any { it.first != convert.home } }
            if (conv != null) {
                Text(
                    "≈ " + myStanding(conv.total, conv.currency).replaceFirstChar { it.lowercase() }.let { if (conv.total == 0L) "all square" else it } + " in all",
                    style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                    color = c.secondary,
                    modifier = Modifier.testTag("splits-converted"),
                )
            }
            Text(
                "${ledger.live.size} expense${if (ledger.live.size == 1) "" else "s"}" + (ledger.livePayments.size.takeIf { it > 0 }?.let { " · $it payment${if (it == 1) "" else "s"}" } ?: ""),
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.height(Space.m))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Add expense", onAdd, style = ButtonStyle.Accent, small = true, modifier = Modifier.weight(1f).testTag("splits-add"))
                PillButton("Settle up", { onSettle(null, null, null, null) }, style = ButtonStyle.Outline, small = true, modifier = Modifier.weight(1f).testTag("splits-settle"))
            }
            if (convert.offered(ledger.currencies) || (convert.on && ledger.currencies.size > 1)) {
                Spacer(Modifier.height(Space.m))
                ConvertRow(convert, onConvert, onHome)
            }
        }

        // Balances.
        if (group) {
            val nets = ledger.balances
            val everyone = (ledger.people + people.members.map { it.feed }).distinct().sortedWith(compareBy({ it != me }, { people.name(it).lowercase() }))
            SectionHeader("Balances")
            everyone.forEach { f ->
                val parts = nets.mapNotNull { (cur, m) -> m[f]?.let { cur to it } }
                PersonBalanceRow(f, people, parts)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Simplify debts", style = HopTheme.type.body, color = c.text)
                    Text("Settle with the fewest payments, even between people who didn't share a bill", style = HopTheme.type.caption, color = c.secondary)
                }
                Spacer(Modifier.width(Space.m))
                Switch(simplify, onSimplify, colors = settingsSwitchColors(), modifier = Modifier.testTag("splits-simplify"))
            }
        }
        val suggestions = remember(ledger, simplify) { ledger.suggestions(simplify || !group) }
        if (suggestions.isNotEmpty()) {
            SectionHeader("To settle up")
            suggestions.forEach { t ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = me != null && (t.from == me || t.to == me)) { onSettle(t.from, t.to, t.amount, t.currency) }
                        .padding(horizontal = Space.page, vertical = 10.dp)
                        .testTag("splits-transfer"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${people.name(t.from)} ${if (t.from == me) "pay" else "pays"} ${people.inline(t.to)}",
                        style = HopTheme.type.body,
                        color = c.text,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(Money.format(t.amount, t.currency), style = HopTheme.type.body.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium), color = if (t.from == me) c.accentText else c.text)
                    if (me != null && (t.from == me || t.to == me)) {
                        Spacer(Modifier.width(Space.s))
                        Text("Settle", style = HopTheme.type.label, color = c.secondary)
                    }
                }
            }
        } else {
            Text("Everyone's settled up.", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s).testTag("splits-even"))
        }

        // Every expense and payment, newest first.
        SectionHeader("Activity")
        val rows: List<Pair<Long, Any>> = (ledger.expenses.map { it.ts to it } + ledger.payments.map { it.ts to it }).sortedByDescending { it.first }
        rows.forEach { (_, x) ->
            when (x) {
                is Expense -> ExpenseRow(x, people) { onOpen(x.id) }
                is Payment -> PaymentRow(x, people) { onOpen(x.id) }
            }
        }
        Text(
            "Only people in this chat see these. Balances never show on anyone's profile.",
            style = HopTheme.type.caption,
            color = c.tertiary,
            modifier = Modifier.padding(horizontal = Space.page, vertical = Space.l),
        )
    }
}

@Composable
internal fun SectionHeader(text: String) {
    Column(Modifier.fillMaxWidth().padding(top = Space.l)) {
        Text(text, style = HopTheme.type.section, color = HopTheme.colors.secondary, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s))
        Hairline()
    }
}

@Composable
private fun PersonBalanceRow(f: FeedId, people: MoneyPeople, parts: List<Pair<String, Long>>) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 8.dp).testTag("splits-balance"), verticalAlignment = Alignment.CenterVertically) {
        people.profile(f)?.let { Avatar(it, 32.dp) } ?: Box(Modifier.size(32.dp))
        Spacer(Modifier.width(Space.m))
        Text(people.name(f), style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (parts.isEmpty()) {
            Text("settled up", style = HopTheme.type.callout, color = c.tertiary)
        } else {
            Column(horizontalAlignment = Alignment.End) {
                parts.forEach { (cur, net) ->
                    val you = f == people.me
                    Text(
                        if (net > 0) "${if (you) "get" else "gets"} back ${Money.format(net, cur)}" else "${if (you) "owe" else "owes"} ${Money.format(-net, cur)}",
                        style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                        color = if (net < 0) c.accentText else c.text,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpenseRow(e: Expense, people: MoneyPeople, onClick: () -> Unit) {
    val c = HopTheme.colors
    val d = e.current
    val part = myPart(e, people.me)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.page, vertical = 10.dp).testTag("splits-expense"), verticalAlignment = Alignment.CenterVertically) {
        DateTile(d.date.takeIf { it > 0 } ?: e.ts)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(
                d.note.ifBlank { "Expense" },
                style = HopTheme.type.body.copy(textDecoration = if (e.deleted) androidx.compose.ui.text.style.TextDecoration.LineThrough else null),
                color = if (e.deleted) c.tertiary else c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${people.name(d.payer)} paid ${Money.format(d.amount, d.currency)}" + (if (e.deleted) " · deleted" else if (e.edited) " · edited" else ""),
                style = HopTheme.type.caption,
                color = c.secondary,
            )
        }
        if (!e.deleted) Text(part.text.replace("You ", ""), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = toneColor(part.tone))
    }
}

@Composable
private fun PaymentRow(p: Payment, people: MoneyPeople, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.page, vertical = 10.dp).testTag("splits-payment"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { ReceiptBadge(30, done = true) }
        Spacer(Modifier.width(Space.m))
        Text(
            "${people.name(p.from)} paid ${people.inline(p.to)}" + if (p.deleted) " · deleted" else "",
            style = HopTheme.type.body,
            color = if (p.deleted) c.tertiary else c.text,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(p.amountWords(), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary, maxLines = 1)
    }
}

/** "DEC / 12". */
@Composable
private fun DateTile(ts: Long) {
    val c = HopTheme.colors
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val month = java.text.SimpleDateFormat("MMM", java.util.Locale.getDefault()).format(java.util.Date(ts)).uppercase()
    Column(Modifier.width(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(month, style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold), color = c.secondary)
        Text(cal.get(java.util.Calendar.DAY_OF_MONTH).toString(), style = HopTheme.type.headline.copy(fontFeatureSettings = "tnum"), color = c.text)
    }
}
