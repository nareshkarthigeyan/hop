package social.hop.ui.money

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.Ledger
import social.hop.data.Money
import social.hop.data.MoneyKind
import social.hop.data.MoneyPrefs
import social.hop.data.Splits
import social.hop.data.model.ChatIds
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.messages.SerialReload
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** One friend's or group's standing with me, per currency (positive: they owe me). */
data class MoneyLine(val chat: String, val title: String, val profile: Profile?, val net: Map<String, Long>)

/** The private Money page: my balance with every friend and in every group. */
data class MoneyState(
    val loaded: Boolean = false,
    val friends: List<MoneyLine> = emptyList(),
    val groups: List<MoneyLine> = emptyList(),
    /** My net across everything, per currency. */
    val overall: Map<String, Long> = emptyMap(),
    /** Chats with any money in them (newest first). */
    val chats: List<String> = emptyList(),
)

/** How many recent messages the Money page reads per chat (as the info page does). */
private const val MONEY_SCAN = 2_000

/**
 * Builds the Money page from every chat's own records on this phone: nothing is stored apart,
 * so it can never disagree with the chats' Splits tabs.
 */
class MoneyViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(MoneyState())
    val state = _state.asStateFlow()
    private var ledgers: Map<String, Ledger> = emptyMap()
    private val reloads = SerialReload(viewModelScope) { load() }

    init {
        reloads.request()
        viewModelScope.launch {
            container.backend.events.collect { e -> if (e is HopEvent.ChatApp && e.kind in 60..79 || e is HopEvent.GroupsChanged) reloads.request() }
        }
        viewModelScope.launch { social.hop.ui.messages.ChatApps.changed.collect { reloads.request() } }
    }

    fun reload() = reloads.request()

    private suspend fun load() {
        val b = container.backend
        val me = runCatching { b.me() }.getOrNull() ?: return
        val previews = runCatching { b.chatPreviews() }.getOrDefault(emptyList())
        val groups = runCatching { b.groups() }.getOrDefault(emptyList()).associateBy { it.id }
        val found = LinkedHashMap<String, Ledger>()
        for (p in previews.sortedByDescending { it.lastTs ?: 0 }) {
            val items = runCatching { b.chatMessages(p.chat, MONEY_SCAN) }.getOrNull() ?: continue
            if (items.none { Splits.isMoneyCard(it) }) continue
            val l = Splits.ledger(items)
            if (!l.isEmpty) found[p.chat] = l
        }
        ledgers = found
        val profiles = HashMap<FeedId, Profile>()
        groups.values.forEach { g -> g.members.forEach { profiles[it.feed] = it } }
        val totals = MoneyTotals.of(me.feed, found)
        for (f in totals.perFriend.keys) if (f !in profiles) runCatching { b.profile(f) }.getOrNull()?.let { profiles[f] = it }
        _state.update {
            MoneyState(
                loaded = true,
                friends = totals.perFriend.map { (f, net) -> MoneyLine(f, profiles[f]?.name ?: "Someone", profiles[f], net) }
                    .sortedWith(compareByDescending<MoneyLine> { l -> l.net.values.maxOfOrNull { kotlin.math.abs(it) } ?: 0L }.thenBy { it.title }),
                groups = totals.perGroup.map { (g, net) -> MoneyLine(g, groups[g]?.name ?: "Group", null, net) },
                overall = totals.overall,
                chats = found.keys.toList(),
            )
        }
    }

    /** Shares my UPI ID in every chat where I have an expense or payment card (on my newest one). */
    fun shareUpi(upi: String?) {
        viewModelScope.launch {
            for ((chat, l) in ledgers) {
                val me = runCatching { container.backend.me().feed }.getOrNull() ?: return@launch
                val mine = (l.expenses.filter { it.adder == me }.map { it.ts to it.id } + l.payments.filter { it.adder == me }.map { it.ts to it.id }).maxByOrNull { it.first }?.second ?: continue
                runCatching { container.backend.chatAppSend(chat, mine, MoneyKind.UPI, Splits.upiRecord(upi.orEmpty())) }
                    .onFailure { container.toast(it.friendly()) }
            }
        }
    }
}

/** The Money page's sums, pure and unit tested. */
data class MoneyTotals(val perFriend: Map<FeedId, Map<String, Long>>, val perGroup: Map<String, Map<String, Long>>, val overall: Map<String, Long>) {
    companion object {
        fun of(me: FeedId, ledgers: Map<String, Ledger>): MoneyTotals {
            val friends = LinkedHashMap<FeedId, java.util.TreeMap<String, Long>>()
            val groups = LinkedHashMap<String, Map<String, Long>>()
            val overall = java.util.TreeMap<String, Long>()
            for ((chat, l) in ledgers) {
                for (p in l.people) {
                    if (p == me) continue
                    for ((cur, x) in l.between(me, p)) friends.getOrPut(p) { java.util.TreeMap() }.merge(cur, x, Long::plus)
                }
                val mine = l.balances.mapNotNull { (cur, m) -> m[me]?.let { cur to it } }.toMap()
                if (ChatIds.isGroup(chat)) groups[chat] = mine
                for ((cur, x) in mine) overall.merge(cur, x, Long::plus)
            }
            return MoneyTotals(
                friends.mapValues { (_, m) -> m.filterValues { it != 0L } as Map<String, Long> },
                groups,
                overall.filterValues { it != 0L },
            )
        }
    }
}

@Composable
fun MoneyScreen() {
    val vm = hopViewModel { MoneyViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalPlatformContext.current
    val prefs = remember { MoneyPrefs.get(context) }
    val upi by prefs.upi.collectAsState()
    var editUpi by remember { mutableStateOf(false) }
    val fx = remember { social.hop.data.FxRates.get(context) }
    val convertOn by fx.converted.collectAsState()
    val home by fx.home.collectAsState()
    val table by fx.table.collectAsState()
    val ratesOn by fx.on.collectAsState()
    val recent by fx.recent.collectAsState()
    var pickHome by remember { mutableStateOf(false) }
    LaunchedEffect(convertOn, home, ratesOn) { if (convertOn) fx.refresh() }
    androidx.lifecycle.compose.LifecycleResumeEffect(vm) {
        vm.reload()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).testTag("money")) {
        HopTopBar("Money", onBack = nav::back)
        if (!state.loaded) {
            CenteredLoader()
        } else {
            MoneyContent(
                state,
                upi,
                onUpi = { editUpi = true },
                onFriend = { nav.go(Routes.chatInfo(it)) },
                onGroup = { nav.go(Routes.groupInfo(it)) },
                convert = ConvertView(convertOn, home, table?.takeIf { it.has(home) }, ratesOn),
                onConvert = fx::setConverted,
                onHome = { pickHome = true },
            )
        }
    }
    if (pickHome) {
        CurrencySheet(home, recent, onPick = { fx.setHome(it); pickHome = false }, onDismiss = { pickHome = false })
    }
    if (editUpi) {
        UpiSheet(upi, onSave = { v ->
            prefs.setUpi(v)
            vm.shareUpi(v)
            editUpi = false
        }, onDismiss = { editUpi = false })
    }
}

/** Pure content of the Money page (screenshots pass fake data). */
@Composable
fun MoneyContent(
    state: MoneyState,
    upi: String?,
    onUpi: () -> Unit,
    onFriend: (FeedId) -> Unit,
    onGroup: (String) -> Unit,
    convert: ConvertView = ConvertView(),
    onConvert: (Boolean) -> Unit = {},
    onHome: () -> Unit = {},
) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        Column(
            Modifier
                .padding(horizontal = Space.page, vertical = Space.m)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
                .padding(Space.l)
                .testTag("money-overall"),
        ) {
            Text("Overall", style = HopTheme.type.caption, color = c.secondary)
            val conv = convert.total(state.overall)
            if (state.overall.isNotEmpty() && conv != null) {
                // Display only: one approximate figure, with the real per-currency ones under it.
                Text(
                    "≈ " + if (conv.total == 0L) "${Money.format(0, conv.currency)} overall" else currencyStanding(conv.total, conv.currency),
                    style = HopTheme.type.title.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    color = c.text,
                    modifier = Modifier.testTag("money-overall-converted"),
                )
                Text(
                    state.overall.entries.joinToString("  ·  ") { (cur, net) -> currencyStanding(net, cur) } +
                        (if (conv.missing.isNotEmpty()) "\nNo rate for ${conv.missing.joinToString()}, left out" else ""),
                    style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                    color = c.secondary,
                )
            } else if (state.overall.isEmpty()) {
                Text("You're all square", style = HopTheme.type.title.copy(fontWeight = FontWeight.SemiBold), color = c.text)
            } else {
                if (state.overall.size == 1) {
                    val (cur, net) = state.overall.entries.single()
                    Text(myStanding(net, cur), style = HopTheme.type.title.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = c.text)
                } else {
                    // Never added across currencies: one figure per currency, side by side.
                    Text(
                        state.overall.entries.joinToString("  ·  ") { (cur, net) -> currencyStanding(net, cur) },
                        style = HopTheme.type.title.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                        color = c.text,
                        modifier = Modifier.testTag("money-overall-currencies"),
                    )
                    if (!convert.ratesOn) Text("Each currency is kept separate, never converted or added.", style = HopTheme.type.caption, color = c.secondary)
                }
            }
            val currencies = (state.overall.keys + state.friends.flatMap { it.net.keys } + state.groups.flatMap { it.net.keys }).toSet()
            if (convert.offered(currencies) || convert.on) {
                Spacer(Modifier.height(Space.m))
                ConvertRow(convert, onConvert, onHome)
            }
            Spacer(Modifier.height(Space.xs))
            Text("Only you see this page. Balances never show on anyone's profile, yours included.", style = HopTheme.type.caption, color = c.tertiary)
        }
        // My UPI ID.
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onUpi).padding(horizontal = Space.page, vertical = Space.m).testTag("money-upi"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) {
                Text("UPI", style = HopTheme.type.caption.copy(fontWeight = FontWeight.Bold), color = c.text)
            }
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(if (upi == null) "Add your UPI ID" else "Your UPI ID", style = HopTheme.type.body, color = c.text)
                Text(upi ?: "So friends can pay you back from their UPI app", style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
        }
        if (state.friends.isEmpty() && state.groups.isEmpty()) {
            // TODO(lane/mascot): swap in the mascot empty state once lane/mascot merges.
            EmptyState(
                "No shared expenses yet",
                "Split a bill from + in any chat. Your balance with each friend and group shows up here.",
                Modifier.testTag("money-empty"),
            )
            return@Column
        }
        if (state.friends.isNotEmpty()) {
            SectionHeader("Friends")
            state.friends.forEach { l -> MoneyRow(l, convert, onClick = { onFriend(l.chat) }) }
        }
        if (state.groups.isNotEmpty()) {
            SectionHeader("Groups")
            state.groups.forEach { l -> MoneyRow(l, convert, onClick = { onGroup(l.chat) }) }
        }
        Spacer(Modifier.height(Space.xxl))
    }
}

/** "₹2,103 owed to you" / "$12.50 you owe": one currency's standing, figure first. */
internal fun currencyStanding(net: Long, currency: String): String =
    if (net > 0) "${Money.format(net, currency)} owed to you" else "${Money.format(-net, currency)} you owe"

@Composable
private fun MoneyRow(l: MoneyLine, convert: ConvertView, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Space.page, vertical = 10.dp).testTag("money-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (l.profile != null) {
            Avatar(l.profile, 40.dp)
        } else {
            Box(Modifier.size(40.dp).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) {
                Icon(HopIcons.People, null, Modifier.size(20.dp), tint = c.secondary)
            }
        }
        Spacer(Modifier.width(Space.m))
        Text(l.title, style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(horizontalAlignment = Alignment.End) {
            if (l.net.isEmpty()) Text("settled up", style = HopTheme.type.callout, color = c.tertiary)
            val group = l.profile == null
            val conv = convert.total(l.net)?.takeIf { l.net.keys.any { it != convert.home } }
            if (conv != null && conv.total != 0L) {
                val x = conv.total
                Text(
                    "≈ " + when {
                        group && x > 0 -> "you're owed ${Money.format(x, conv.currency)}"
                        group -> "you owe ${Money.format(-x, conv.currency)}"
                        x > 0 -> "owes you ${Money.format(x, conv.currency)}"
                        else -> "you owe ${Money.format(-x, conv.currency)}"
                    },
                    style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                    color = if (x < 0) c.accentText else c.text,
                )
                Text(
                    l.net.entries.joinToString(" · ") { (cur, v) -> (if (v > 0) "+" else "") + Money.format(v, cur) },
                    style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                    color = c.tertiary,
                )
                return@Column
            }
            l.net.forEach { (cur, x) ->
                Text(
                    when {
                        group && x > 0 -> "you're owed ${Money.format(x, cur)}"
                        group -> "you owe ${Money.format(-x, cur)}"
                        x > 0 -> "owes you ${Money.format(x, cur)}"
                        else -> "you owe ${Money.format(-x, cur)}"
                    },
                    style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                    color = if (x < 0) c.accentText else c.text,
                )
            }
        }
    }
}

/** Set, change or remove my UPI ID. */
@Composable
fun UpiSheet(current: String?, onSave: (String?) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf(current.orEmpty()) }
    val ok = text.isBlank() || Splits.isUpi(text.trim())
    HopSheet(onDismiss = onDismiss, tag = "upi-sheet") {
        Text("Your UPI ID", style = HopTheme.type.headline, color = c.text)
        Spacer(Modifier.height(Space.xs))
        Text(
            "Friends you split bills with get a Pay with UPI button that opens their UPI app with the amount filled in. It goes only on your expenses and payments in chats, never on your profile. Hop never moves money.",
            style = HopTheme.type.callout,
            color = c.secondary,
        )
        Spacer(Modifier.height(Space.l))
        MoneyTextField(text, { text = it.trim().take(Splits.UPI_MAX) }, "name@bank", "upi-field", KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done))
        if (!ok) Text("That doesn't look like a UPI ID (like name@okbank)", style = HopTheme.type.caption, color = c.accentText, modifier = Modifier.padding(top = Space.s))
        Spacer(Modifier.height(Space.l))
        PillButton("Save", { onSave(text.trim().ifEmpty { null }) }, style = ButtonStyle.Accent, enabled = ok && text.trim() != current.orEmpty(), modifier = Modifier.fillMaxWidth().testTag("upi-save"))
        if (current != null) {
            Spacer(Modifier.height(Space.s))
            PillButton("Remove", { onSave(null) }, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("upi-remove"))
        }
    }
}
