package social.hop.ui.money

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.Fx
import social.hop.data.Money
import social.hop.data.total
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * Two to four choices of equal width in one track, the chosen one raised on a sliding thumb
 * (Full | Part, Equally | Exact | Percent | Shares).
 */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, tags: List<String>? = null) {
    val c = HopTheme.colors
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.raised)
            .padding(3.dp),
    ) {
        val w = maxWidth / options.size
        val x by animateDpAsState(w * selected.coerceIn(0, options.lastIndex), label = "segment")
        if (selected in options.indices) {
            Box(Modifier.offset(x = x).width(w).fillMaxHeight().clip(RoundedCornerShape(9.dp)).background(c.surface))
        }
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onSelect(i) }
                        .semantics { role = Role.Tab; this.selected = i == selected }
                        .then(tags?.getOrNull(i)?.let { Modifier.testTag(it) } ?: Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = HopTheme.type.label.copy(fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium, fontFeatureSettings = "tnum"),
                        color = if (i == selected) c.text else c.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * "Show everything in ₹": a display-only conversion of per-currency balances. [table] null
 * means rates are off or never fetched.
 */
data class ConvertView(val on: Boolean = false, val home: String = Money.DEFAULT_CURRENCY, val table: social.hop.data.RateTable? = null, val ratesOn: Boolean = true) {
    /** Converting now (and able to). */
    val active: Boolean get() = on && ratesOn && table != null

    /** The approximate total, rounded to whole units (an estimate shouldn't look exact). */
    fun total(amounts: Map<String, Long>): social.hop.data.Converted? = if (!active) null else table!!.total(amounts, home).let { c ->
        val unit = java.math.BigInteger.TEN.pow(Money.digits(c.currency)).toLong()
        c.copy(total = Math.floorDiv(c.total + unit / 2, unit) * unit)
    }

    /** Worth offering: some amount isn't already in [home]. */
    fun offered(currencies: Collection<String>): Boolean = ratesOn && currencies.any { it != home }
}

/** The switch row: "Show everything in ₹ INR ▾" and where the rates are from. */
@Composable
fun ConvertRow(v: ConvertView, onToggle: (Boolean) -> Unit, onHome: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().testTag("money-convert"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Show everything in ", style = HopTheme.type.callout, color = c.text)
                Text(
                    "${Money.symbol(v.home).trim()} ${v.home}",
                    style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = c.accentText,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onHome).padding(horizontal = 2.dp).testTag("money-home-currency"),
                )
            }
            Text(
                when {
                    v.on && v.table == null -> "Getting today's rates…"
                    v.on -> "≈ at rates from ${v.table!!.shortDate()}; balances stay as they are"
                    else -> "Each currency is kept separate"
                },
                style = HopTheme.type.caption,
                color = c.secondary,
            )
        }
        androidx.compose.material3.Switch(v.on, onToggle, colors = social.hop.ui.settings.settingsSwitchColors(), modifier = Modifier.testTag("money-convert-switch"))
    }
}

/** "₹ INR ▾": opens the currency list. */
@Composable
fun CurrencyChip(code: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.clip(CircleShape).background(c.raised).clickable(onClick = onClick).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${Money.symbol(code).trim()} $code", style = HopTheme.type.label, color = c.text)
        Spacer(Modifier.width(2.dp))
        Icon(HopIcons.Chevron, null, Modifier.size(14.dp).rotate(90f), tint = c.secondary)
    }
}

/** Searchable currencies, the ones I use first. */
@Composable
fun CurrencySheet(current: String, recent: List<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    HopSheet(onDismiss = onDismiss, tag = "currency-sheet") { CurrencyPickerBody(current, recent, onPick) }
}

@Composable
fun CurrencyPickerBody(current: String, recent: List<String>, onPick: (String) -> Unit, initialQuery: String = "") {
    val c = HopTheme.colors
    var query by remember { mutableStateOf(initialQuery) }
    val list = remember(query, recent) { Fx.pickList(query, recent) }
    val head = remember(recent) { (recent + Money.COMMON).distinct().toSet() }
    Text("Currency", style = HopTheme.type.headline, color = c.text)
    Spacer(Modifier.height(Space.m))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.raised).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Search, null, Modifier.size(18.dp), tint = c.tertiary)
        Spacer(Modifier.width(Space.s))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text("Search: dollar, EUR, yen", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                query, { query = it.take(24) },
                singleLine = true,
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().testTag("currency-search"),
            )
        }
    }
    Spacer(Modifier.height(Space.s))
    if (list.isEmpty()) {
        Text("No currency called \"$query\"", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(vertical = Space.l))
        return
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
        val split = list.indexOfFirst { it !in head }
        items(list.size, key = { list[it] }) { i ->
            val code = list[i]
            if (query.isEmpty() && (i == 0 || i == split)) {
                Text(
                    if (i == 0) "Recent and common" else "All currencies",
                    style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold),
                    color = c.secondary,
                    modifier = Modifier.padding(top = Space.m, bottom = Space.xs),
                )
            }
            CurrencyRow(code, code == current) { onPick(code) }
        }
    }
}

@Composable
private fun CurrencyRow(code: String, selected: Boolean, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (selected) c.raised else c.surface).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp).testTag("currency-$code"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) {
            Text(Money.symbol(code).trim().take(3), style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(Fx.name(code), style = HopTheme.type.body, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(code, style = HopTheme.type.caption, color = c.secondary)
        }
        if (selected) Icon(HopIcons.Check, null, Modifier.size(18.dp), tint = c.accentText)
    }
}

/**
 * Settings → Privacy & safety: "Exchange rates" (on by default). When on, the phone asks
 * frankfurter.app for daily rates, sending only a currency code.
 */
@Composable
fun ExchangeRatesSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val fx = remember { social.hop.data.FxRates.get(context) }
    val on by fx.on.collectAsState()
    social.hop.ui.settings.SettingsSwitchRow(
        "Exchange rates",
        "For splits in more than one currency. Hop asks frankfurter.app for daily rates; only currency codes are sent.",
        on,
        "exchange-rates",
    ) { fx.setOn(it) }
}
