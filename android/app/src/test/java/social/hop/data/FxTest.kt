package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import social.hop.ui.TestData
import java.math.BigDecimal
import java.util.Locale
import java.util.Random

/** money lane (#95): picking currencies, rates, and paying a debt in another currency. */
class FxTest {
    private val ana = "@ana.ed25519"
    private val ben = "@ben.ed25519"
    private val cy = "@cy.ed25519"
    private var seq = 0L

    private fun card(id: String, author: String, kind: Int, data: String, ts: Long): ChatItem = ChatItem(
        id = id, author = TestData.person(author.removePrefix("@").removeSuffix(".ed25519")), fromMe = false, ts = ts, text = "fallback", appCard = kind,
        apps = listOf(ChatApp(author, false, ts, ++seq, kind, data)),
    )

    private val frankfurter = """{"amount":1.0,"base":"INR","date":"2026-12-10","rates":{"USD":0.01198,"EUR":0.01105,"JPY":1.8613,"GBP":0.00941}}"""

    @Test
    fun ratesAreReadExactly() {
        assertEquals(BigDecimal("83.48"), Fx.parseRate("83.48"))
        assertEquals(BigDecimal("83.48"), Fx.parseRate(" 83,48 "))
        assertNull(Fx.parseRate("0"))
        assertNull(Fx.parseRate("-2"))
        assertNull(Fx.parseRate("1e3"))
        assertNull(Fx.parseRate("1.1234567"))
        assertEquals("83.48", Fx.showRate(BigDecimal("83.480000")))
        assertEquals("0.01198", Fx.showRate(BigDecimal("0.0119800")))
        assertEquals("83.4725", Fx.wireRate(BigDecimal("83.47245")).let { Fx.showRate(BigDecimal(it)) })
    }

    @Test
    fun convertingRoundsToTheTargetsMinorUnit() {
        val r = BigDecimal("83.48")
        // $21.40 at 83.48 = ₹1,786.472 → ₹1,786.47.
        assertEquals(178_647L, Fx.convert(2_140, "USD", "INR", r))
        // And back: ₹1,786.50 costs $21.40 (21.4004…).
        assertEquals(2_140L, Fx.cost(178_650, "INR", "USD", r))
        // Yen has no minor unit: ¥1,000 at 0.5373 rupees → ₹537.30.
        assertEquals(53_730L, Fx.convert(1_000, "JPY", "INR", BigDecimal("0.5373")))
        assertEquals(1_861L, Fx.convert(100_000, "INR", "JPY", BigDecimal("1.8613")))
        assertNull(Fx.convert(1, "INR", "USD", BigDecimal("0.0001")))
    }

    @Test
    fun frankfurterRatesAndCrossRates() {
        val t = RateTable.decode(frankfurter, 5L)!!
        assertEquals("INR", t.base)
        assertEquals("10 Dec", t.shortDate())
        assertEquals(BigDecimal.ONE, t.rate("USD", "USD"))
        // ₹ per $1 = 1 / 0.01198.
        assertEquals("83.47", Fx.showRate(t.rate("USD", "INR")!!).take(5))
        // $ per €1, through the base.
        assertEquals("1.0842", Fx.showRate(t.rate("EUR", "USD")!!))
        assertNull(t.rate("AED", "INR"))
        // The cache round-trips.
        assertEquals(t, RateTable.decode(t.encode()))
        assertNull(RateTable.decode("""{"base":"INR","date":"x","rates":{}}"""))
        assertNull(RateTable.decode("<html>"))
    }

    @Test
    fun convertedTotalsAreDisplayOnlyAndSayWhatTheyLeftOut() {
        val t = RateTable.decode(frankfurter)!!
        val c = t.total(mapOf("INR" to 100_000L, "USD" to -1_000L, "AED" to 5_000L), "INR")
        assertEquals("INR", c.currency)
        assertEquals(100_000L - 83_472L, c.total)
        assertEquals(setOf("AED"), c.missing)
    }

    @Test
    fun aNewExpenseStartsInTheChatsCurrencyThenMineThenThePhones() {
        val l = Splits.ledger(
            listOf(
                card("e1", ana, MoneyKind.EXPENSE, Splits.encode(ExpenseData(100, "EUR", "a", ana, 0, Split(SplitType.EQUAL, mapOf(ana to 1L, ben to 1L)))), 1),
                card("e2", ana, MoneyKind.EXPENSE, Splits.encode(ExpenseData(100, "EUR", "b", ana, 0, Split(SplitType.EQUAL, mapOf(ana to 1L, ben to 1L)))), 2),
                card("e3", ana, MoneyKind.EXPENSE, Splits.encode(ExpenseData(100, "USD", "c", ana, 0, Split(SplitType.EQUAL, mapOf(ana to 1L, ben to 1L)))), 3),
            ),
        )
        assertEquals("EUR", Fx.defaultCurrency(l, listOf("GBP"), Locale.US))
        assertEquals("GBP", Fx.defaultCurrency(Splits.ledger(emptyList()), listOf("GBP"), Locale.US))
        assertEquals("USD", Fx.defaultCurrency(null, emptyList(), Locale.US))
        assertEquals("INR", Fx.defaultCurrency(null, emptyList(), Locale("en", "IN")))
        assertEquals("INR", Fx.defaultCurrency(null, emptyList(), Locale.ENGLISH))
    }

    @Test
    fun thePickerPutsMineFirstAndSearchesNames() {
        val all = Fx.pickList("", listOf("THB", "EUR"), Locale.UK)
        assertEquals(listOf("THB", "EUR", "INR", "USD"), all.take(4))
        assertEquals(all.size, all.distinct().size)
        assertTrue(all.size > 100)
        assertTrue("JPY" in Fx.pickList("yen", emptyList(), Locale.UK))
        assertTrue("CHF" in Fx.pickList("swiss", emptyList(), Locale.UK))
        assertTrue(Fx.pickList("zzzz", emptyList(), Locale.UK).isEmpty())
    }

    /** A ₹ debt paid in $: the rate travels in the record, so every phone lands on the same balances. */
    @Test
    fun aCrossCurrencyPaymentGivesEveryPhoneTheSameBalances() {
        val dinner = ExpenseData(357_300, "INR", "Dinner", ana, 0, Split(SplitType.EQUAL, mapOf(ana to 1L, ben to 1L)))
        // Ben owes ₹1,786.50; pays $21.40 at 83.48. That settles ₹1,786.47 by the rate; he pays it all, so ₹1,786.50.
        val pay = Splits.payment(ben, ana, 178_650, "INR", paid = 2_140, paidCurrency = "USD", rate = "83.48")
        val items = listOf(
            card("e1", ana, MoneyKind.EXPENSE, Splits.encode(dinner), 1),
            card("p1", ben, MoneyKind.PAYMENT, pay, 2),
            card("e2", cy, MoneyKind.EXPENSE, Splits.encode(ExpenseData(3_000, "USD", "Taxi", cy, 0, Split(SplitType.EQUAL, mapOf(ana to 1L, ben to 1L, cy to 1L)))), 3),
        )
        val p = Splits.payment(items[1])!!
        assertTrue(p.crossCurrency)
        assertEquals(2_140L, p.paid)
        assertEquals("USD", p.paidCurrency)
        assertEquals("$21.40 (₹1,786.50)", p.amountWords())
        assertEquals("at ₹83.48 per $1", p.rateWords())

        val expected = Splits.ledger(items).balances
        assertEquals(emptyMap<String, Long>(), expected["INR"].orEmpty().filterValues { it != 0L })
        // Never summed: the $ taxi stays in dollars, apart from the rupees.
        assertEquals(setOf("USD"), expected.keys)
        val r = Random(95)
        repeat(50) {
            val shuffled = items.shuffled(r)
            assertEquals(expected, Splits.ledger(shuffled).balances)
            for ((_, m) in Splits.ledger(shuffled).balances) assertEquals(0L, m.values.sum())
        }
        // An app that doesn't know about rates reads the same "a"/"c" and agrees.
        val legacy = card("p2", ben, MoneyKind.PAYMENT, org.json.JSONObject(pay).apply { remove("pa"); remove("pc"); remove("r") }.toString(), 2)
        assertEquals(expected, Splits.ledger(listOf(items[0], legacy, items[2])).balances)
    }

    @Test
    fun brokenCurrencyDetailsFallBackToAPlainPayment() {
        for (bad in listOf(
            Splits.payment(ben, ana, 500, "INR", paid = 6, paidCurrency = "INR", rate = "83"),
            org.json.JSONObject(Splits.payment(ben, ana, 500, "INR", paid = 6, paidCurrency = "USD", rate = "83")).put("r", "-1").toString(),
            org.json.JSONObject(Splits.payment(ben, ana, 500, "INR", paid = 6, paidCurrency = "USD", rate = "83")).put("pc", "XYZ").toString(),
        )) {
            val p = Splits.payment(card("p", ben, MoneyKind.PAYMENT, bad, 1))!!
            assertFalse(p.crossCurrency)
            assertEquals(500L, p.amount)
            assertNull(p.rateWords())
        }
    }
}
