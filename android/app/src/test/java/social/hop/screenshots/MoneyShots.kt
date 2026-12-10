package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.data.ExpenseData
import social.hop.data.MoneyKind
import social.hop.data.Split
import social.hop.data.SplitType
import social.hop.data.Splits
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import social.hop.data.model.Profile
import social.hop.ui.TestData
import social.hop.ui.components.HopTopBar
import social.hop.ui.money.ExpenseCard
import social.hop.ui.money.ExpenseEditorBody
import social.hop.ui.money.MoneyContent
import social.hop.ui.money.MoneyLine
import social.hop.ui.money.MoneyOpen
import social.hop.ui.money.MoneyPeople
import social.hop.ui.money.MoneyState
import social.hop.ui.money.PaymentCard
import social.hop.ui.money.SettleUpBody
import social.hop.ui.money.SplitsContent
import social.hop.ui.theme.HopTheme

/** money lane (#95): bill splitting, rendered without an emulator. */
class MoneyShots : ScreenshotTest() {
    private val me = TestData.person("naresh", "Naresh", hop = 0)
    private val maya = TestData.person("maya", "Maya")
    private val kenji = TestData.person("kenji", "Kenji")
    private val ana = TestData.person("ana", "Ana")
    private val group = "%group-goa"
    private var seq = 0L

    private fun card(id: String, author: Profile, kind: Int, data: String, ts: Long, extra: List<ChatApp> = emptyList()) = ChatItem(
        id = id, author = author, fromMe = author == me, ts = ts, text = "x", appCard = kind,
        apps = listOf(ChatApp(author.feed, author == me, ts, ++seq, kind, data)) + extra,
    )

    private val day = 86_400_000L
    private val t0 = 1_765_400_000_000L
    private fun all(vararg p: Profile) = Split(SplitType.EQUAL, p.associate { it.feed to 1L })

    private val dinner = ExpenseData(240_000, "INR", "Dinner at Thalassa", maya.feed, t0, all(me, maya, kenji, ana))
    private val items = listOf(
        card("e1", maya, MoneyKind.EXPENSE, Splits.encode(dinner), t0,
            listOf(ChatApp(maya.feed, false, t0 + 60_000, ++seq, MoneyKind.MONEY_EDIT, Splits.edit(dinner.copy(amount = 252_000))))),
        card("e2", me, MoneyKind.EXPENSE, Splits.encode(ExpenseData(360_000, "INR", "Scooter rental", me.feed, t0 + day, Split(SplitType.SHARES, mapOf(me.feed to 1L, kenji.feed to 2L, ana.feed to 1L)))), t0 + day),
        card("e3", kenji, MoneyKind.EXPENSE, Splits.encode(ExpenseData(85_050, "INR", "Groceries", kenji.feed, t0 + 2 * day, all(me, kenji, ana))), t0 + 2 * day),
        card("p1", ana, MoneyKind.PAYMENT, Splits.payment(ana.feed, maya.feed, 50_000, "INR"), t0 + 3 * day),
    )
    private val people = MoneyPeople(me.feed, listOf(me, maya, kenji, ana))
    private val ledger = Splits.ledger(items)

    @Test
    fun splitsTab() = shots("money-splits-tab") {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            HopTopBar("Goa trip", onBack = {})
            SplitsContent(group, ledger, people, simplify = true, onSimplify = {}, onAdd = {}, onSettle = { _, _, _, _ -> }, onOpen = {})
        }
    }

    @Test
    fun splitsEmpty() = shots("money-splits-empty") {
        Column {
            HopTopBar("Maya", onBack = {})
            SplitsContent(maya.feed, Splits.ledger(emptyList()), MoneyPeople(me.feed, listOf(me, maya)), true, {}, {}, { _, _, _, _ -> }, {})
        }
    }

    @Test
    fun cardsInAChat() = shots("money-cards") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ledger.expenses.forEach { e ->
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (e.adder == me.feed) Alignment.End else Alignment.Start) { ExpenseCard(e, people) {} }
            }
            PaymentCard(ledger.payments.first(), people) {}
        }
    }

    private val container by lazy {
        social.hop.AppContainer(null, social.hop.data.fake.FakeBackend({ t0 }, startOnboarded = true), social.hop.data.MemoryPrefs(social.hop.data.AppSettings(onboardingDone = true)), isDemo = true, clock = { t0 })
    }

    @androidx.compose.runtime.Composable
    private fun WithContainer(content: @androidx.compose.runtime.Composable () -> Unit) =
        androidx.compose.runtime.CompositionLocalProvider(social.hop.ui.common.LocalAppContainer provides container, content = content)

    /** The group chat a sheet opens over (dimmed behind it). */
    @androidx.compose.runtime.Composable
    private fun ChatBehind() = Column {
        social.hop.ui.components.HopTopBar("Goa trip", onBack = {})
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ledger.expenses.take(3).forEach { e ->
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (e.adder == me.feed) Alignment.End else Alignment.Start) { ExpenseCard(e, people) {} }
            }
        }
    }

    @Test
    fun addExpense() = shots("money-add-expense") { WithContainer {
        SheetShot({ ChatBehind() }) { ExpenseEditorBody(group, null, people) {} }
    } }

    @Test
    fun editExpense() = shots("money-edit-expense") { WithContainer {
        SheetShot({ ChatBehind() }) { ExpenseEditorBody(group, ledger.expenses[1], people) {} }
    } }

    /** Opened from "Settle up": the top suggestion fills both people and the amount. */
    @Test
    fun settleUp() = shots("money-settle-up") { WithContainer {
        SheetShot({ ChatBehind() }) { SettleUpBody(group, items, ledger, people, MoneyOpen.Settle(group)) {} }
    } }

    /** Paying someone who added a UPI ID: the Pay with UPI button. */
    @Test
    fun settleUpWithUpi() = shots("money-settle-up-upi") { WithContainer {
        val withUpi = items + card("e9", maya, MoneyKind.UPI, Splits.upiRecord("maya@okaxis"), t0)
        SheetShot({ ChatBehind() }) { SettleUpBody(group, withUpi, ledger, people, MoneyOpen.Settle(group, me.feed, maya.feed, 50_000L, "INR")) {} }
    } }

    /** Tapping a person card: the chat's members and where each stands. */
    @Test
    fun memberPicker() = shots("money-member-picker") {
        SheetShot({ ChatBehind() }) {
            social.hop.ui.money.MemberPickerBody(
                "Who paid?", people.members.map { it.feed }, people, ledger.balances["INR"].orEmpty(), "INR",
                selected = me.feed, disabled = maya.feed, onPick = {},
            )
        }
    }

    @Test
    fun moneyPage() = shots("money-page") {
        Column {
            HopTopBar("Money", onBack = {})
            MoneyContent(
                MoneyState(
                    loaded = true,
                    friends = listOf(
                        MoneyLine(kenji.feed, "Kenji", kenji, mapOf("INR" to 211_650L)),
                        MoneyLine(maya.feed, "Maya", maya, mapOf("INR" to -63_000L)),
                        MoneyLine(ana.feed, "Ana", ana, mapOf("INR" to 61_650L, "USD" to -1_250L)),
                    ),
                    groups = listOf(MoneyLine(group, "Goa trip", null, mapOf("INR" to 210_300L))),
                    overall = mapOf("INR" to 210_300L, "USD" to -1_250L),
                ),
                upi = "naresh@okhdfc",
                onUpi = {}, onFriend = {}, onGroup = {},
            )
        }
    }

    /** Today's rates, as fetched (fixed numbers; dated today so the sheet says "today"). */
    private val rates = social.hop.data.RateTable(
        "INR", java.time.LocalDate.now().toString(),
        mapOf("USD" to java.math.BigDecimal("0.011979"), "EUR" to java.math.BigDecimal("0.01105"), "GBP" to java.math.BigDecimal("0.00941")),
    )

    /** Kenji pays his ₹ share in dollars, at today's rate. */
    @Test
    fun settleUpCrossCurrency() = shots("money-settle-up-cross") { WithContainer {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        androidx.compose.runtime.remember { social.hop.data.FxRates.get(ctx).apply { setOn(true); cache(rates) } }
        SheetShot({ ChatBehind() }) {
            SettleUpBody(group, items, ledger, people, MoneyOpen.Settle(group, kenji.feed, me.feed, null, "INR"), initialPayCurrency = "USD") {}
        }
    } }

    /** Rates off (or none for this currency): it asks for the rate. */
    @Test
    fun settleUpCrossCurrencyNoRates() = shots("money-settle-up-cross-manual") { WithContainer {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        androidx.compose.runtime.remember { social.hop.data.FxRates.get(ctx).apply { setOn(false) } }
        SheetShot({ ChatBehind() }) {
            SettleUpBody(group, items, ledger, people, MoneyOpen.Settle(group, kenji.feed, me.feed, null, "INR"), initialPayCurrency = "USD") {}
        }
    } }

    /** Add expense → the currency chip: recent and common first, then every currency. */
    @Test
    fun currencyList() = shots("money-add-expense-currencies") {
        SheetShot({ ChatBehind() }) { social.hop.ui.money.CurrencyPickerBody("INR", listOf("USD", "THB"), {}) }
    }

    @Test
    fun currencySearch() = shots("money-currency-search") {
        SheetShot({ ChatBehind() }) { social.hop.ui.money.CurrencyPickerBody("INR", listOf("USD"), {}, initialQuery = "dollar") }
    }

    /** "Show everything in ₹": approximate totals; the real figures stay per currency. */
    @Test
    fun moneyPageConverted() = shots("money-page-converted") {
        Column {
            HopTopBar("Money", onBack = {})
            MoneyContent(
                MoneyState(
                    loaded = true,
                    friends = listOf(
                        MoneyLine(kenji.feed, "Kenji", kenji, mapOf("INR" to 211_650L)),
                        MoneyLine(maya.feed, "Maya", maya, mapOf("INR" to -63_000L, "EUR" to 4_000L)),
                        MoneyLine(ana.feed, "Ana", ana, mapOf("INR" to 61_650L, "USD" to -1_250L)),
                    ),
                    groups = listOf(MoneyLine(group, "Goa trip", null, mapOf("INR" to 210_300L))),
                    overall = mapOf("INR" to 210_300L, "USD" to -1_250L, "EUR" to 4_000L),
                ),
                upi = "naresh@okhdfc",
                onUpi = {}, onFriend = {}, onGroup = {},
                convert = social.hop.ui.money.ConvertView(true, "INR", rates.copy(date = "2026-12-10"), true),
            )
        }
    }

    @Test
    fun moneyEmpty() = shots("money-page-empty") {
        Column {
            HopTopBar("Money", onBack = {})
            MoneyContent(MoneyState(loaded = true), upi = null, onUpi = {}, onFriend = {}, onGroup = {})
        }
    }
}
