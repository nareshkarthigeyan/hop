package social.hop.ui.money

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import social.hop.data.Expense
import social.hop.data.ExpenseData
import social.hop.data.Ledger
import social.hop.data.Money
import social.hop.data.rateWords
import social.hop.data.Fx
import social.hop.data.FxRates
import social.hop.data.RateTable
import social.hop.data.amountWords
import social.hop.data.MoneyKind
import social.hop.data.MoneyPrefs
import social.hop.data.Payment
import social.hop.data.Split
import social.hop.data.SplitType
import social.hop.data.Splits
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Celebrate
import social.hop.ui.components.HopSheet
import social.hop.ui.components.Moment
import social.hop.ui.components.PillButton
import social.hop.ui.components.PopCheck
import social.hop.ui.messages.ChatApps
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/**
 * The money sheets for one chat (add or edit an expense, an expense's details, settle up), opened
 * through [MoneyOpen]. Placed once wherever the chat or its info page is showing.
 */
@Composable
fun MoneySheets(chat: String, items: List<ChatItem>) {
    val ask by MoneyOpen.pending.collectAsState()
    val a = ask?.takeIf { it.chat == chat } ?: return
    val people = rememberMoneyPeople(chat, items)
    val ledger = remember(items) { Splits.ledger(items) }
    var celebrate by remember { mutableStateOf<String?>(null) }
    val close = { MoneyOpen.clear() }
    when (a) {
        is MoneyOpen.Add -> ExpenseEditor(chat, null, people, ledger, onDismiss = close)
        is MoneyOpen.Edit -> ledger.expenses.firstOrNull { it.id == a.id }?.let { ExpenseEditor(chat, it, people, ledger, onDismiss = close) } ?: close()
        is MoneyOpen.Details -> {
            val e = ledger.expenses.firstOrNull { it.id == a.id }
            val p = ledger.payments.firstOrNull { it.id == a.id }
            when {
                e != null -> ExpenseDetails(chat, e, people, onEdit = { MoneyOpen.request(MoneyOpen.Edit(chat, e.id)) }, onDismiss = close)
                p != null -> PaymentDetails(chat, p, people, onDismiss = close)
                else -> close()
            }
        }
        is MoneyOpen.Settle -> SettleUpSheet(chat, items, ledger, people, a, onDone = { evenWith -> close(); celebrate = evenWith }, onDismiss = close)
        // money lane (#94): files
        is MoneyOpen.SendFile -> social.hop.ui.files.SendFilesLauncher(chat, onDone = close)
        is MoneyOpen.FileOffer -> items.firstOrNull { it.id == a.card }?.let { social.hop.ui.files.FileAcceptSheet(chat, a.card, it, people, onDismiss = close) } ?: close()
        is MoneyOpen.Files -> social.hop.ui.files.FilesScreen(chat, items, people, onBack = close)
    }
    celebrate?.let { who -> SettledCelebration(who) { celebrate = null } }
}

/** The celebratory moment when two people come out even. */
@Composable
fun SettledCelebration(name: String, onDone: () -> Unit) {
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize()) {
            Celebrate(Moment.Win, onDone = onDone, title = "Settled up!", subtitle = "You and $name are even")
        }
    }
}

// ---- add / edit ----

/** Percent text ("33.33") as basis points, or null. */
internal fun parseBasisPoints(text: String): Long? {
    val t = text.trim().removeSuffix("%").trim()
    if (!t.matches(Regex("""\d{1,3}(\.\d{0,2})?|\.\d{1,2}"""))) return null
    val whole = t.substringBefore('.').ifEmpty { "0" }.toLong()
    val frac = if ('.' in t) t.substringAfter('.').padEnd(2, '0').toLong() else 0
    return (whole * 100 + frac).takeIf { it in 0..10_000 }
}

/** What the editor's inputs add up to: the split, or a line saying what's left to do. */
internal data class SplitCheck(val split: Split?, val status: String, val ok: Boolean)

internal fun checkSplit(type: SplitType, amount: Long?, currency: String, included: List<FeedId>, values: Map<FeedId, String>): SplitCheck {
    if (included.isEmpty()) return SplitCheck(null, "Pick at least one person", false)
    val weights = LinkedHashMap<FeedId, Long>()
    when (type) {
        SplitType.EQUAL -> included.forEach { weights[it] = 1 }
        SplitType.EXACT -> for (f in included) {
            val t = values[f].orEmpty()
            weights[f] = if (t.isBlank()) 0 else Money.parse(t, currency) ?: return SplitCheck(null, "Check the amounts", false)
        }
        SplitType.PERCENT -> for (f in included) {
            val t = values[f].orEmpty()
            weights[f] = if (t.isBlank()) 0 else parseBasisPoints(t) ?: return SplitCheck(null, "Check the percentages", false)
        }
        SplitType.SHARES -> for (f in included) {
            val n = values[f].orEmpty().ifBlank { "1" }.toLongOrNull()?.takeIf { it in 1..Splits.SHARES_MAX } ?: return SplitCheck(null, "Shares are whole numbers from 1", false)
            weights[f] = n
        }
    }
    val split = Split(type, weights)
    if (amount == null) return SplitCheck(split, "", false)
    return when (type) {
        SplitType.EXACT -> {
            val left = amount - weights.values.sum()
            when {
                left > 0 -> SplitCheck(split, "${Money.format(left, currency)} left to assign", false)
                left < 0 -> SplitCheck(split, "${Money.format(-left, currency)} too much", false)
                else -> SplitCheck(split, "Adds up", true)
            }
        }
        SplitType.PERCENT -> {
            val left = 10_000 - weights.values.sum()
            when {
                left > 0 -> SplitCheck(split, "${pct(left)} left", false)
                left < 0 -> SplitCheck(split, "${pct(-left)} too much", false)
                else -> SplitCheck(split, "Adds up to 100%", true)
            }
        }
        else -> if (split.owed(amount) != null) SplitCheck(split, "", true) else SplitCheck(split, "Check the split", false)
    }
}

internal fun pct(bp: Long): String = if (bp % 100 == 0L) "${bp / 100}%" else "${bp / 100}.${(bp % 100).toString().padStart(2, '0').trimEnd('0')}%"

/** Adds an expense, or edits one I added. */
@Composable
fun ExpenseEditor(chat: String, existing: Expense?, people: MoneyPeople, ledger: Ledger?, onDismiss: () -> Unit) {
    HopSheet(onDismiss = onDismiss, tag = "expense-editor") { ExpenseEditorBody(chat, existing, people, ledger, onDismiss = onDismiss) }
}

/** The editor's content (the sheet, or a screenshot). */
@Composable
fun ExpenseEditorBody(chat: String, existing: Expense?, people: MoneyPeople, ledger: Ledger? = null, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val upi by MoneyPrefs.get(context).upi.collectAsState()
    val fx = remember { FxRates.get(context) }
    val recent by fx.recent.collectAsState()
    val d0 = existing?.current
    var currency by rememberSaveable { mutableStateOf(d0?.currency ?: Fx.defaultCurrency(ledger, recent)) }
    var amountText by rememberSaveable { mutableStateOf(d0?.let { Money.plain(it.amount, it.currency).removeSuffix(".00") } ?: "") }
    var note by rememberSaveable { mutableStateOf(d0?.note ?: "") }
    var payer by rememberSaveable { mutableStateOf(d0?.payer) }
    var type by rememberSaveable { mutableStateOf(d0?.split?.type ?: SplitType.EQUAL) }
    val excluded = remember { mutableStateMapOf<FeedId, Boolean>() }
    val values = remember { mutableStateMapOf<FeedId, String>() }
    var sending by remember { mutableStateOf(false) }
    var currencyOpen by remember { mutableStateOf(false) }
    var pickingPayer by remember { mutableStateOf(false) }
    // Everyone who can be in it: the chat's people, plus anyone already on this expense.
    val everyone = remember(people, d0) {
        (people.members.map { it.feed } + (d0?.split?.weights?.keys ?: emptySet()) + listOfNotNull(d0?.payer)).distinct()
    }
    LaunchedEffect(d0) {
        if (d0 != null) {
            everyone.forEach { if (it !in d0.split.weights) excluded[it] = true }
            for ((f, w) in d0.split.weights) {
                values[f] = when (d0.split.type) {
                    SplitType.EXACT -> Money.plain(w, d0.currency).removeSuffix(".00")
                    SplitType.PERCENT -> pct(w).removeSuffix("%")
                    SplitType.SHARES -> w.toString()
                    SplitType.EQUAL -> ""
                }
            }
        }
    }
    val payerNow = payer ?: people.me
    val amount = Money.parse(amountText, currency)
    val included = everyone.filter { excluded[it] != true }
    val check = checkSplit(type, amount, currency, included, values)
    val valid = amount != null && payerNow != null && check.ok && check.split != null && note.isNotBlank()

    run {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            Text(if (existing == null) "Split a bill" else "Edit expense", style = HopTheme.type.headline, color = c.text)
            Spacer(Modifier.height(Space.l))
            // The amount, big, with its currency.
            Row(verticalAlignment = Alignment.CenterVertically) {
                CurrencyChip(currency, "expense-currency") { currencyOpen = true }
                Spacer(Modifier.width(Space.m))
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { if (existing == null) runCatching { focus.requestFocus() } }
                AmountField(amountText, { amountText = it }, currency, "expense-amount", focus, showSymbol = false, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(Space.m))
            MoneyTextField(note, { note = it.take(Splits.NOTE_MAX) }, "What was it for?", "expense-note")
            Spacer(Modifier.height(Space.l))

            PaidByRow(payerNow, people) { pickingPayer = true }
            Spacer(Modifier.height(Space.l))

            SectionLabel("Split")
            Segmented(
                SplitType.entries.map { it.short },
                SplitType.entries.indexOf(type),
                { type = SplitType.entries[it] },
                tags = SplitType.entries.map { "split-type-${it.code}" },
            )
            Spacer(Modifier.height(Space.s))
            val owed = if (amount != null && check.ok) check.split?.owed(amount) else null
            everyone.forEach { f ->
                val on = excluded[f] != true
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    PopCheck(on, size = 22.dp, onToggle = { haptics.tick(); excluded[f] = on }, contentDescription = "Include ${people.name(f)}")
                    Spacer(Modifier.width(Space.m))
                    people.profile(f)?.let { Avatar(it, 28.dp) }
                    Spacer(Modifier.width(Space.s))
                    Text(people.name(f), style = HopTheme.type.body, color = if (on) c.text else c.tertiary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (on && type != SplitType.EQUAL) {
                        val hint = when (type) { SplitType.EXACT -> "0"; SplitType.PERCENT -> "0 %"; else -> "1" }
                        SmallNumberField(values[f].orEmpty(), { values[f] = it }, hint, type == SplitType.SHARES, Modifier.width(84.dp).testTag("split-value"))
                        Spacer(Modifier.width(Space.s))
                    }
                    Text(
                        if (!on) "Not in it" else owed?.get(f)?.let { Money.format(it, currency) } ?: "",
                        style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                        color = if (on) c.secondary else c.tertiary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.widthIn(min = 64.dp),
                    )
                }
            }
            if (check.status.isNotEmpty()) {
                Text(check.status, style = HopTheme.type.callout, color = if (check.ok) c.secondary else c.accentText, modifier = Modifier.padding(top = Space.s).testTag("split-status"))
            }
            Spacer(Modifier.height(Space.l))
            PillButton(
                if (existing == null) "Add expense" else "Save changes",
                onClick = {
                    val split = check.split ?: return@PillButton
                    val p = payerNow ?: return@PillButton
                    val a = amount ?: return@PillButton
                    val d = ExpenseData(a, currency, note.trim(), p, d0?.date ?: System.currentTimeMillis(), split, upi)
                    val json = if (existing == null) Splits.encode(d) else Splits.edit(d)
                    if (!Splits.fits(json)) { container.toast("That's too many people for one expense"); return@PillButton }
                    sending = true
                    fx.used(currency)
                    scope.launch {
                        runCatching {
                            if (existing == null) {
                                ChatApps.start(container, chat, MoneyKind.EXPENSE, Splits.fallback(ChatApps.myName(container), d), json)
                            } else {
                                ChatApps.send(container, chat, existing.id, MoneyKind.MONEY_EDIT, json)
                            }
                        }.onSuccess { haptics.tick(); onDismiss() }.onFailure { sending = false; container.toast(it.friendly()) }
                    }
                },
                style = ButtonStyle.Accent,
                enabled = valid && !sending,
                modifier = Modifier.fillMaxWidth().testTag("expense-save"),
            )
            if (!valid && note.isBlank() && amount != null) {
                Text("Add what it was for", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = Space.s).align(Alignment.CenterHorizontally))
            }
        }
    }
    if (pickingPayer) {
        MemberPicker(
            title = "Who paid?",
            candidates = everyone,
            people = people,
            balances = emptyMap(),
            currency = currency,
            selected = payerNow,
            disabled = null,
            onPick = { payer = it; pickingPayer = false },
            onDismiss = { pickingPayer = false },
        )
    }
    if (currencyOpen) {
        CurrencySheet(currency, recent, onPick = { currency = it; currencyOpen = false }, onDismiss = { currencyOpen = false })
    }
}

@Composable
private fun amountStyle() = HopTheme.type.display.copy(fontSize = 40.sp, fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold)

/** A big amount, its placeholder ("₹0.00") on the same baseline as what's typed. */
@Composable
private fun AmountField(
    text: String,
    onText: (String) -> Unit,
    currency: String,
    tag: String,
    focus: FocusRequester,
    showSymbol: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val c = HopTheme.colors
    val symbol = Money.symbol(currency).trim()
    val zero = if (Money.digits(currency) == 0) "0" else "0." + "0".repeat(Money.digits(currency))
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (showSymbol) {
            Text(symbol, style = amountStyle(), color = if (text.isEmpty()) c.tertiary else c.secondary)
            Spacer(Modifier.width(6.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text(if (showSymbol) zero else "$symbol$zero", style = amountStyle(), color = c.tertiary, maxLines = 1)
            BasicTextField(
                value = text,
                onValueChange = { v -> onText(v.filter { it.isDigit() || it == '.' || it == ',' }.take(16)) },
                singleLine = true,
                textStyle = amountStyle().copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag(tag),
            )
        }
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = HopTheme.colors.secondary, modifier = Modifier.padding(bottom = Space.s))
}

@Composable
internal fun Chip(text: String, selected: Boolean, tag: String? = null, onClick: () -> Unit) {
    val c = HopTheme.colors
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (selected) c.text else c.background)
            .border(1.dp, if (selected) c.text else c.hairline, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    ) { Text(text, style = HopTheme.type.label, color = if (selected) c.background else c.text, maxLines = 1) }
}

@Composable
internal fun MoneyTextField(value: String, onValue: (String) -> Unit, hint: String, tag: String, keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done)) {
    val c = HopTheme.colors
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.raised).padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (value.isEmpty()) Text(hint, style = HopTheme.type.body, color = c.tertiary)
        BasicTextField(
            value = value,
            onValueChange = { onValue(it.replace("\n", " ")) },
            singleLine = true,
            textStyle = HopTheme.type.body.copy(color = c.text),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = keyboard,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

@Composable
private fun SmallNumberField(value: String, onValue: (String) -> Unit, hint: String, whole: Boolean, modifier: Modifier) {
    val c = HopTheme.colors
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(c.raised).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterEnd) {
        if (value.isEmpty()) Text(hint, style = HopTheme.type.callout, color = c.tertiary)
        BasicTextField(
            value = value,
            onValueChange = { v -> onValue(v.filter { it.isDigit() || (!whole && (it == '.' || it == ',')) }.take(12)) },
            singleLine = true,
            textStyle = HopTheme.type.callout.copy(color = c.text, textAlign = TextAlign.End, fontFeatureSettings = "tnum"),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ---- details ----

/** An expense: the amount, who paid, each share, and its history. Edit and delete are the adder's. */
@Composable
fun ExpenseDetails(chat: String, e: Expense, people: MoneyPeople, onEdit: () -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val d = e.current
    val mine = e.adder == people.me
    var confirmDelete by remember { mutableStateOf(false) }
    HopSheet(onDismiss = onDismiss, tag = "expense-details") {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ReceiptBadge(40, currency = d.currency)
                Spacer(Modifier.width(Space.m))
                Column(Modifier.weight(1f)) {
                    Text(d.note.ifBlank { "Expense" }, style = HopTheme.type.headline, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${people.name(d.payer)} paid · ${moneyDay(d.date.takeIf { it > 0 } ?: e.ts)}", style = HopTheme.type.callout, color = c.secondary)
                }
            }
            Spacer(Modifier.height(Space.m))
            Text(Money.format(d.amount, d.currency, decimals = d.amount % 100 != 0L), style = amountStyle(), color = if (e.deleted) c.tertiary else c.text, modifier = Modifier.testTag("expense-total"))
            if (e.deleted) Text("Deleted", style = HopTheme.type.callout, color = c.accentText)
            Spacer(Modifier.height(Space.l))
            SectionLabel(SplitType.entries.first { it == d.split.type }.label.let { "Split ${it.lowercase()}" })
            val owed = d.owed.orEmpty()
            owed.entries.sortedWith(compareBy({ it.key != people.me }, { people.name(it.key) })).forEach { (f, x) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    people.profile(f)?.let { Avatar(it, 28.dp) } ?: Spacer(Modifier.size(28.dp))
                    Spacer(Modifier.width(Space.m))
                    Text(people.name(f), style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
                    val extra = when (d.split.type) {
                        SplitType.PERCENT -> pct(d.split.weights[f] ?: 0) + " · "
                        SplitType.SHARES -> "${d.split.weights[f]} × · "
                        else -> ""
                    }
                    Text(extra + Money.format(x, d.currency), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary)
                }
            }
            Spacer(Modifier.height(Space.l))
            SectionLabel("History")
            var prev: ExpenseData? = null
            e.history.forEach { v ->
                val line = when {
                    v.deleted -> "${people.name(v.by)} deleted it"
                    prev == null -> "${people.name(v.by)} added it"
                    else -> v.data?.let { Splits.describeChange(prev!!, it, people::inline) }?.let { "${people.name(v.by)} changed $it" } ?: "${people.name(v.by)} edited it"
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Box(Modifier.padding(top = 7.dp).size(6.dp).clip(CircleShape).background(c.hairline))
                    Spacer(Modifier.width(Space.m))
                    Column {
                        Text(line, style = HopTheme.type.callout, color = c.text)
                        Text(moneyDay(v.ts) + " · " + moneyClock(v.ts), style = HopTheme.type.caption, color = c.tertiary)
                    }
                }
                if (v.data != null) prev = v.data
            }
            Spacer(Modifier.height(Space.l))
            if (mine && !e.deleted) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton("Edit", onEdit, style = ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("expense-edit"))
                    PillButton(if (confirmDelete) "Tap again to delete" else "Delete", {
                        if (!confirmDelete) { confirmDelete = true; return@PillButton }
                        scope.launch {
                            runCatching { ChatApps.send(container, chat, e.id, MoneyKind.MONEY_EDIT, Splits.delete()) }
                                .onSuccess { onDismiss() }.onFailure { container.toast(it.friendly()) }
                        }
                    }, style = ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("expense-delete"))
                }
            } else if (!e.deleted) {
                Text("Only ${people.inline(e.adder)} can change this, since they added it.", style = HopTheme.type.caption, color = c.tertiary)
            }
        }
    }
}

@Composable
fun PaymentDetails(chat: String, p: Payment, people: MoneyPeople, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    HopSheet(onDismiss = onDismiss, tag = "payment-details") {
        Text("${people.name(p.from)} paid ${people.inline(p.to)}", style = HopTheme.type.headline, color = c.text)
        Spacer(Modifier.height(Space.s))
        if (p.crossCurrency) {
            Text(Money.format(p.paid!!, p.paidCurrency!!, decimals = p.paid % 100 != 0L), style = amountStyle(), color = if (p.deleted) c.tertiary else c.text)
            Text(
                "Settles ${Money.format(p.amount, p.currency, decimals = true)} ${p.rateWords().orEmpty()}",
                style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                color = c.text,
                modifier = Modifier.testTag("payment-rate"),
            )
        } else {
            Text(Money.format(p.amount, p.currency, decimals = p.amount % 100 != 0L), style = amountStyle(), color = if (p.deleted) c.tertiary else c.text)
        }
        Text(
            "Recorded by ${people.inline(p.adder)} · ${moneyDay(p.ts)}" + if (p.deleted) " · deleted" else "",
            style = HopTheme.type.callout,
            color = c.secondary,
        )
        Spacer(Modifier.height(Space.s))
        Text("Hop only keeps note of payments. The money itself moved outside Hop.", style = HopTheme.type.caption, color = c.tertiary)
        if (p.adder == people.me && !p.deleted) {
            Spacer(Modifier.height(Space.l))
            PillButton("Delete payment", {
                scope.launch {
                    runCatching { ChatApps.send(container, chat, p.id, MoneyKind.MONEY_EDIT, Splits.delete()) }
                        .onSuccess { onDismiss() }.onFailure { container.toast(it.friendly()) }
                }
            }, style = ButtonStyle.Outline, modifier = Modifier.fillMaxWidth().testTag("payment-delete"))
        }
    }
}

// ---- settle up ----

/** A `upi://pay` link for paying [upi] [amount] (INR only). */
fun upiUri(upi: String, name: String, amount: Long, note: String): Uri = Uri.Builder()
    .scheme("upi").authority("pay")
    .appendQueryParameter("pa", upi)
    .appendQueryParameter("pn", name)
    .appendQueryParameter("am", Money.plain(amount, "INR"))
    .appendQueryParameter("cu", "INR")
    .appendQueryParameter("tn", note)
    .build()

/**
 * Settle up: pick a suggested payment (or set one up), then record it. When I'm paying, the
 * other person has shared a UPI ID and it's in rupees, "Pay with UPI" opens my own UPI app with
 * the amount filled in; Hop never touches the money, and I record the payment after.
 */
@Composable
fun SettleUpSheet(chat: String, items: List<ChatItem>, ledger: Ledger, people: MoneyPeople, ask: MoneyOpen.Settle, onDone: (evenWith: String?) -> Unit, onDismiss: () -> Unit) {
    HopSheet(onDismiss = onDismiss, tag = "settle-sheet") { SettleUpBody(chat, items, ledger, people, ask, onDone = onDone) }
}

/** Settle up's content (the sheet, or a screenshot). */
@Composable
fun SettleUpBody(
    chat: String,
    items: List<ChatItem>,
    ledger: Ledger,
    people: MoneyPeople,
    ask: MoneyOpen.Settle,
    initialPayCurrency: String? = null,
    onDone: (evenWith: String?) -> Unit,
) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val prefs = MoneyPrefs.get(context)
    val myUpi by prefs.upi.collectAsState()
    val noSimplify by prefs.noSimplify.collectAsState()
    val me = people.me
    val suggestions = remember(ledger, noSimplify) {
        ledger.suggestions(chat !in noSimplify).sortedWith(compareBy({ it.from != me && it.to != me }, { -it.amount }))
    }
    val first = suggestions.firstOrNull { (ask.from == null || it.from == ask.from) && (ask.to == null || it.to == ask.to) } ?: suggestions.firstOrNull()
    // With nothing suggested: me paying whoever I owe most here.
    val iOweMost = remember(ledger, me) {
        me?.let { m -> people.members.map { it.feed }.filter { it != m }.minByOrNull { o -> ledger.between(m, o)[Money.DEFAULT_CURRENCY] ?: 0L } }
    }
    var from by remember { mutableStateOf(ask.from ?: first?.from ?: me) }
    var to by remember { mutableStateOf(ask.to ?: first?.to ?: iOweMost) }
    var currency by remember { mutableStateOf(ask.currency ?: first?.currency ?: Money.DEFAULT_CURRENCY) }
    // What this pair owes in full: their suggestion, or what's directly between them.
    fun fullFor(f: FeedId?, t: FeedId?, cur: String): Long? {
        if (f == null || t == null || f == t) return null
        suggestions.firstOrNull { it.from == f && it.to == t && it.currency == cur }?.let { return it.amount }
        return ledger.between(t, f)[cur]?.takeIf { it > 0 }
    }
    val full = fullFor(from, to, currency)
    // Prefill only an amount that belongs to this pair (a suggestion for another pair would mislead).
    val prefill = ask.amount ?: full
    var amountText by remember { mutableStateOf(prefill?.let { Money.plain(it, currency).removeSuffix(".00") } ?: "") }
    // "Full": the field follows the whole debt (in whatever currency I pay in).
    var fullMode by remember { mutableStateOf(prefill != null && prefill == full) }
    var picking by remember { mutableStateOf<String?>(null) }
    val amountFocus = remember { FocusRequester() }
    var sending by remember { mutableStateOf(false) }
    var paidWithUpi by remember { mutableStateOf(false) }

    // Paying in another currency: at today's rate (editable), or one I type when rates are off.
    val fx = remember { FxRates.get(context) }
    val ratesOn by fx.on.collectAsState()
    val table by fx.table.collectAsState()
    val recent by fx.recent.collectAsState()
    var payCurrency by remember { mutableStateOf(initialPayCurrency ?: currency) }
    var choosingCurrency by remember { mutableStateOf(false) }
    val cross = payCurrency != currency
    val auto = if (cross && ratesOn) table?.rate(payCurrency, currency) else null
    var rateText by remember(payCurrency, currency, auto) { mutableStateOf(auto?.let { Fx.showRate(it) } ?: "") }
    LaunchedEffect(cross, ratesOn) { if (cross && ratesOn) fx.refresh() }
    val rate = if (cross) Fx.parseRate(rateText) else null
    val fullPaid = full?.let { if (!cross) it else rate?.let { r -> Fx.cost(it, currency, payCurrency, r) } }
    val shownText = when {
        !fullMode -> amountText
        fullPaid != null -> Money.plain(fullPaid, payCurrency).removeSuffix(".00")
        cross -> ""
        else -> amountText
    }
    val paid = Money.parse(shownText, payCurrency)
    // What it settles, in the debt's currency (what every phone's balances use).
    val amount = when {
        paid == null -> null
        !cross -> paid
        rate == null -> null
        full != null && paid == fullPaid -> full
        else -> Fx.convert(paid, payCurrency, currency, rate)
    }
    val payeeUpi = to?.let { Splits.upiOf(items, it) }
    val canUpi = from == me && to != null && to != me && payeeUpi != null && payCurrency == "INR" && paid != null
    val valid = from != null && to != null && from != to && amount != null && (from == me || to == me)
    val everyone = remember(people, ledger) { (people.members.map { it.feed } + ledger.people).distinct() }

    run {
        Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            Text("Settle up", style = HopTheme.type.headline, color = c.text)
            Spacer(Modifier.height(Space.xs))
            Text("Record a payment made in cash, by UPI or by bank. Hop never moves money.", style = HopTheme.type.callout, color = c.secondary)
            if (suggestions.isNotEmpty()) {
                Spacer(Modifier.height(Space.l))
                SectionLabel("Suggested")
                suggestions.take(6).forEach { t ->
                    val on = t.from == from && t.to == to && t.currency == currency && amount == t.amount
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (on) c.raised else c.background)
                            .clickable {
                                from = t.from; to = t.to; currency = t.currency; payCurrency = t.currency
                                amountText = Money.plain(t.amount, t.currency).removeSuffix(".00")
                                fullMode = true
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("settle-suggestion"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${people.name(t.from)} → ${people.inline(t.to)}", style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Money.format(t.amount, t.currency), style = HopTheme.type.body.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium), color = c.text)
                    }
                }
            } else if (ledger.live.isNotEmpty()) {
                Spacer(Modifier.height(Space.m))
                Text("Everyone's even here.", style = HopTheme.type.body, color = c.text)
            }
            Spacer(Modifier.height(Space.l))
            PayerPayeeRow(
                from, to, people,
                onPickFrom = { picking = "from" },
                onPickTo = { picking = "to" },
                onSwap = {
                    val f = from; from = to; to = f
                    fullFor(from, to, currency)?.let { amountText = Money.plain(it, currency).removeSuffix(".00"); fullMode = true }
                },
            )
            Spacer(Modifier.height(Space.m))
            Spacer(Modifier.height(Space.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CurrencyChip(payCurrency, "settle-currency") { choosingCurrency = true }
                Spacer(Modifier.width(Space.m))
                AmountField(shownText, { amountText = it; fullMode = false }, payCurrency, "settle-amount", amountFocus, showSymbol = false, modifier = Modifier.weight(1f))
            }
            if (full != null) {
                Spacer(Modifier.height(Space.s))
                Segmented(
                    listOf("Full ${Money.format(full, currency)}", "Part"),
                    if (fullMode || (paid != null && paid == fullPaid)) 0 else 1,
                    { i ->
                        if (i == 0) {
                            fullMode = true
                        } else {
                            fullMode = false
                            amountText = ""
                            runCatching { amountFocus.requestFocus() }
                        }
                    },
                    tags = listOf("settle-full", "settle-part"),
                )
            }
            if (cross) {
                Spacer(Modifier.height(Space.m))
                RateBox(
                    paid = paid, payCurrency = payCurrency, settles = amount, currency = currency,
                    rateText = rateText, onRate = { rateText = it },
                    source = when {
                        auto != null && rate != null && Fx.showRate(auto) == Fx.showRate(rate) -> table?.let { rateSource(it) }
                        rate != null -> "your rate"
                        else -> null
                    },
                    unavailable = auto == null,
                    ratesOn = ratesOn,
                )
            }
            if (from != null && to != null && from != me && to != me) {
                Text("You can record payments you made or got.", style = HopTheme.type.caption, color = c.accentText, modifier = Modifier.padding(top = Space.s))
            }
            Spacer(Modifier.height(Space.l))
            if (canUpi) {
                PillButton("Pay ${Money.format(paid!!, payCurrency)} with UPI", {
                    val name = people.name(to!!)
                    val uri = upiUri(payeeUpi!!, name, paid, "Hop: settle up")
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        paidWithUpi = true
                    } catch (_: ActivityNotFoundException) {
                        container.toast("No UPI app on this phone")
                    }
                }, style = if (paidWithUpi) ButtonStyle.Outline else ButtonStyle.Ink, modifier = Modifier.fillMaxWidth().testTag("settle-upi"))
                Text(
                    if (paidWithUpi) "Paid? Record it below so everyone's balances update." else "Opens your UPI app to pay ${people.name(to!!)} ($payeeUpi). You confirm there.",
                    style = HopTheme.type.caption,
                    color = c.tertiary,
                    modifier = Modifier.padding(top = 6.dp, bottom = Space.m),
                )
            }
            PillButton(
                "Record payment",
                onClick = {
                    val f = from ?: return@PillButton
                    val t = to ?: return@PillButton
                    val a = amount ?: return@PillButton
                    sending = true
                    val other = if (f == me) t else f
                    val even = ledger.between(me ?: return@PillButton, other)[currency]?.let { owed -> owed + (if (f == me) a else -a) } == 0L
                    scope.launch {
                        val names = ChatApps.myName(container)
                        val fromName = if (f == me) names else people.name(f)
                        val toName = if (t == me) names else people.name(t)
                        runCatching {
                            val p = if (cross) paid else null
                            val r = if (cross) rate?.let { Fx.wireRate(it) } else null
                            ChatApps.start(
                                container, chat, MoneyKind.PAYMENT,
                                Splits.paymentFallback(fromName, toName, a, currency, p, payCurrency),
                                Splits.payment(f, t, a, currency, upi = myUpi, paid = p, paidCurrency = if (cross) payCurrency else null, rate = r),
                            )
                            fx.used(payCurrency)
                        }.onSuccess { haptics.threshold(); onDone(if (even) people.name(other) else null) }
                            .onFailure { sending = false; container.toast(it.friendly()) }
                    }
                },
                style = ButtonStyle.Accent,
                enabled = valid && !sending,
                modifier = Modifier.fillMaxWidth().testTag("settle-record"),
            )
        }
    }
    picking?.let { side ->
        MemberPicker(
            title = if (side == "from") "Who paid?" else "Who got it?",
            candidates = everyone,
            people = people,
            balances = ledger.balances[currency].orEmpty(),
            currency = currency,
            selected = if (side == "from") from else to,
            disabled = if (side == "from") to else from,
            onPick = { f ->
                if (side == "from") from = f else to = f
                fullFor(from, to, currency)?.let { amountText = Money.plain(it, currency).removeSuffix(".00"); fullMode = true }
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
    if (choosingCurrency) {
        CurrencySheet(payCurrency, recent, onPick = { if (it != payCurrency && !fullMode) amountText = ""; payCurrency = it; choosingCurrency = false }, onDismiss = { choosingCurrency = false })
    }
}

/** "today" or "rates from 10 Dec". */
internal fun rateSource(t: RateTable, today: java.time.LocalDate = java.time.LocalDate.now()): String =
    if (t.date == today.toString()) "today" else "rates from ${t.shortDate()}"

/**
 * Paying a debt in another currency: "$21.40 ≈ ₹1,786.50 at 83.48 (today)", the rate editable.
 * Without rates it asks for one.
 */
@Composable
private fun RateBox(
    paid: Long?,
    payCurrency: String,
    settles: Long?,
    currency: String,
    rateText: String,
    onRate: (String) -> Unit,
    source: String?,
    unavailable: Boolean,
    ratesOn: Boolean,
) {
    val c = HopTheme.colors
    val debtSym = Money.symbol(currency).trim()
    val paySym = Money.symbol(payCurrency).trim()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.raised).padding(horizontal = 14.dp, vertical = 12.dp).testTag("settle-rate"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Rate", style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text)
            Spacer(Modifier.width(Space.s))
            Text("$debtSym per ${paySym}1", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.weight(1f))
            Box(Modifier.width(112.dp).clip(RoundedCornerShape(10.dp)).background(c.surface).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterEnd) {
                if (rateText.isEmpty()) Text("0.00", style = HopTheme.type.body, color = c.tertiary)
                BasicTextField(
                    value = rateText,
                    onValueChange = { v -> onRate(v.filter { it.isDigit() || it == '.' || it == ',' }.take(14)) },
                    singleLine = true,
                    textStyle = HopTheme.type.body.copy(color = c.text, textAlign = TextAlign.End, fontFeatureSettings = "tnum"),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().testTag("settle-rate-field"),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        val rate = Fx.parseRate(rateText)
        Text(
            when {
                paid != null && settles != null && rate != null ->
                    "${Money.format(paid, payCurrency, decimals = true)} ≈ ${Money.format(settles, currency, decimals = true)} at ${Fx.showRate(rate)}" + (source?.let { " ($it)" } ?: "")
                rate == null && !ratesOn -> "Exchange rates are off in Settings. Enter the rate you used."
                rate == null && unavailable -> "No rate for $payCurrency right now. Enter the rate you used."
                rate == null -> "Enter the rate you used."
                else -> "Enter the amount paid in $payCurrency."
            },
            style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
            color = if (rate == null) c.accentText else c.text,
            modifier = Modifier.testTag("settle-rate-line"),
        )
        Text("The rate goes on the payment, so everyone's balances use the same one.", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = 2.dp))
    }
}
