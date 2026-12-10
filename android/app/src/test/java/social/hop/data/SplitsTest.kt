package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import social.hop.ui.TestData
import java.util.Random

/**
 * money lane (#95): bill splitting. Every phone must compute the same balances from the same
 * records in any order; balances must sum to zero; simplifying must keep everyone's net. The
 * property tests use fixed seeds, so they're deterministic.
 */
class SplitsTest {
    private val people = listOf("ana", "ben", "cy", "dee", "eli", "fay", "gus").map { "@$it.ed25519" }
    private var seq = 0L

    private fun card(id: String, author: String, kind: Int, data: String, ts: Long, extra: List<ChatApp> = emptyList()): ChatItem {
        val p = TestData.person(author.removePrefix("@").removeSuffix(".ed25519"))
        return ChatItem(
            id = id, author = p, fromMe = false, ts = ts, text = "fallback", appCard = kind,
            apps = listOf(ChatApp(author, false, ts, ++seq, kind, data)) + extra,
        )
    }

    private fun rec(author: String, kind: Int, data: String, ts: Long) = ChatApp(author, false, ts, ++seq, kind, data)

    private fun expense(amount: Long, payer: String, split: Split, note: String = "Dinner", cur: String = "INR") =
        ExpenseData(amount, cur, note, payer, 0, split)

    private fun equal(vararg who: String) = Split(SplitType.EQUAL, who.associateWith { 1L })

    // ---- money ----

    @Test
    fun amountsAreIntegerMinorUnits() {
        assertEquals(120_000L, Money.parse("1,200", "INR"))
        assertEquals(120_050L, Money.parse("1200.5", "INR"))
        assertEquals(9_990L, Money.parse("₹ 99.90", "INR"))
        assertEquals(5L, Money.parse(".05", "INR"))
        assertNull(Money.parse("1.005", "INR"))
        assertNull(Money.parse("0", "INR"))
        assertNull(Money.parse("-5", "INR"))
        assertNull(Money.parse("abc", "INR"))
        assertNull(Money.parse("1e5", "INR"))
        assertEquals(500L, Money.parse("500", "JPY"))
        assertNull(Money.parse("500.5", "JPY"))
        assertEquals("₹1,20,000", Money.format(12_000_000, "INR"))
        assertEquals("₹1,200.50", Money.format(120_050, "INR"))
        assertEquals("₹0.07", Money.format(7, "INR"))
        assertEquals("−₹300", Money.format(-30_000, "INR"))
        assertEquals("$1,234,567.89", Money.format(123_456_789, "USD"))
        assertEquals("¥500", Money.format(500, "JPY"))
        assertEquals("1200.50", Money.plain(120_050, "INR"))
        assertEquals("1200.00", Money.plain(120_000, "INR"))
    }

    // ---- splits ----

    @Test
    fun everySplitTypeAddsUpExactly() {
        val (a, b, c) = people
        assertEquals(mapOf(a to 34L, b to 33L, c to 33L), equal(a, b, c).owed(100))
        assertEquals(mapOf(a to 700L, b to 300L), Split(SplitType.EXACT, mapOf(a to 700L, b to 300L)).owed(1000))
        assertNull(Split(SplitType.EXACT, mapOf(a to 700L, b to 299L)).owed(1000))
        assertEquals(mapOf(a to 501L, b to 499L), Split(SplitType.PERCENT, mapOf(a to 5_010L, b to 4_990L)).owed(1000))
        assertNull(Split(SplitType.PERCENT, mapOf(a to 5_000L, b to 4_000L)).owed(1000))
        assertEquals(mapOf(a to 667L, b to 333L), Split(SplitType.SHARES, mapOf(a to 2L, b to 1L)).owed(1000))
        assertNull(Split(SplitType.SHARES, mapOf(a to 0L, b to 1L)).owed(1000))
        assertNull(equal().owed(1000))
        assertNull(equal(a).owed(0))
    }

    @Test
    fun randomSplitsAlwaysSumToTheAmount() {
        val r = Random(95)
        repeat(2_000) {
            val n = 1 + r.nextInt(people.size)
            val who = people.shuffled(r).take(n)
            val amount = 1 + (r.nextLong() and Long.MAX_VALUE) % Money.MAX_MINOR
            val split = when (r.nextInt(3)) {
                0 -> equal(*who.toTypedArray())
                1 -> Split(SplitType.SHARES, who.associateWith { 1L + r.nextInt(9) })
                else -> {
                    val cuts = (List(n - 1) { r.nextInt(10_001).toLong() } + 0L + 10_000L).sorted()
                    Split(SplitType.PERCENT, who.mapIndexed { i, f -> f to cuts[i + 1] - cuts[i] }.toMap())
                }
            }
            val owed = split.owed(amount) ?: error("valid split $split")
            assertEquals(amount, owed.values.sum())
            assertTrue(owed.values.all { it >= 0 })
        }
    }

    // ---- the ledger ----

    /** A random chat: expenses, edits, deletes and payments by random people. */
    private fun randomChat(r: Random, size: Int): List<ChatItem> {
        val out = ArrayList<ChatItem>()
        var ts = 1_000L
        repeat(size) { i ->
            ts += 1 + r.nextInt(5_000)
            val adder = people[r.nextInt(people.size)]
            if (r.nextInt(5) == 0) {
                val from = people[r.nextInt(people.size)]
                val to = people.filter { it != from }[r.nextInt(people.size - 1)]
                val by = if (r.nextBoolean()) from else to
                out += card("p$i", by, MoneyKind.PAYMENT, Splits.payment(from, to, 1L + r.nextInt(50_000), "INR"), ts)
            } else {
                val who = people.shuffled(r).take(1 + r.nextInt(people.size))
                val d = expense(1L + r.nextInt(1_000_000), people[r.nextInt(people.size)], if (r.nextBoolean()) equal(*who.toTypedArray()) else Split(SplitType.SHARES, who.associateWith { 1L + r.nextInt(4) }), cur = if (r.nextInt(4) == 0) "USD" else "INR")
                val extra = buildList {
                    if (r.nextInt(3) == 0) add(rec(adder, MoneyKind.MONEY_EDIT, Splits.edit(d.copy(amount = d.amount + 1 + r.nextInt(999))), ts + 1))
                    if (r.nextInt(6) == 0) add(rec(adder, MoneyKind.MONEY_EDIT, Splits.delete(), ts + 2))
                    // Someone else's edits never count.
                    if (r.nextInt(4) == 0) add(rec(people.first { it != adder }, MoneyKind.MONEY_EDIT, Splits.delete(), ts + 3))
                }
                out += card("e$i", adder, MoneyKind.EXPENSE, Splits.encode(d), ts, extra)
            }
        }
        return out
    }

    /** The same chat as another phone might have it: items and their records in another order. */
    private fun reshuffled(items: List<ChatItem>, r: Random) = items.shuffled(r).map { it.copy(apps = it.apps.shuffled(r)) }

    @Test
    fun everyPhoneComputesTheSameBalancesInAnyOrder() {
        val r = Random(9_500)
        repeat(300) {
            val chat = randomChat(r, 1 + r.nextInt(30))
            val here = Splits.ledger(chat)
            repeat(4) {
                val there = Splits.ledger(reshuffled(chat, r))
                assertEquals(here.balances, there.balances)
                assertEquals(here.suggestions(true), there.suggestions(true))
                assertEquals(here.suggestions(false), there.suggestions(false))
                assertEquals(here.expenses.map { it.id to it.current }, there.expenses.map { it.id to it.current })
            }
        }
    }

    @Test
    fun balancesAlwaysSumToZero() {
        val r = Random(9_501)
        repeat(300) {
            val l = Splits.ledger(randomChat(r, 1 + r.nextInt(30)))
            for ((cur, net) in l.balances) assertEquals("currency $cur", 0L, net.values.sum())
            // Pairwise debts add up to each person's net too.
            for ((cur, net) in l.balances) for (p in people) {
                val viaPairs = people.filter { it != p }.sumOf { o -> l.between(p, o)[cur] ?: 0L }
                assertEquals(net[p] ?: 0L, viaPairs)
            }
        }
    }

    @Test
    fun simplifyingKeepsEveryonesNetAndUsesTheFewestPayments() {
        val r = Random(9_502)
        repeat(1_500) {
            val n = 2 + r.nextInt(people.size - 1)
            val who = people.take(n)
            // Random balances summing to zero, often with groups that cancel out.
            val vals = LongArray(n) { (r.nextInt(21) - 10).toLong() * (if (r.nextBoolean()) 100 else 1) }
            vals[n - 1] = -vals.take(n - 1).sum()
            val net = who.mapIndexed { i, f -> f to vals[i] }.toMap()
            val t = Splits.simplify(net, "INR")
            val after = HashMap(net)
            for (x in t) {
                assertTrue(x.amount > 0)
                after[x.from] = after.getValue(x.from) + x.amount
                after[x.to] = after.getValue(x.to) - x.amount
            }
            assertTrue("everyone settles: $net -> $t", after.values.all { it == 0L })
            assertEquals("fewest payments for $net", minimumPayments(vals.filter { it != 0L }), t.size)
        }
    }

    /** Brute force: nonzero people minus the most groups that each cancel out. */
    private fun minimumPayments(v: List<Long>): Int {
        fun most(left: List<Long>): Int {
            if (left.isEmpty()) return 0
            val first = left[0]
            val rest = left.drop(1)
            var best = 0
            for (mask in 0 until (1 shl rest.size)) {
                val pick = rest.indices.filter { mask and (1 shl it) != 0 }
                if (first + pick.sumOf { rest[it] } != 0L) continue
                best = maxOf(best, 1 + most(rest.filterIndexed { i, _ -> i !in pick }))
            }
            return best
        }
        return v.size - most(v)
    }

    @Test
    fun largeGroupsStillSettle() {
        val r = Random(9_503)
        val who = (0 until 30).map { "@p$it.ed25519" }
        val vals = LongArray(30) { (r.nextInt(2_001) - 1_000).toLong() }
        vals[29] = -vals.take(29).sum()
        val net = who.mapIndexed { i, f -> f to vals[i] }.toMap()
        val t = Splits.simplify(net, "INR")
        assertTrue(t.size <= 29)
        val after = HashMap(net)
        for (x in t) { after[x.from] = after.getValue(x.from) + x.amount; after[x.to] = after.getValue(x.to) - x.amount }
        assertTrue(after.values.all { it == 0L })
    }

    // ---- edits, deletes, payments, UPI ----

    @Test
    fun onlyTheAdderEditsAndTheHistoryStays() {
        val (a, b, c) = people
        val d = expense(120_000, a, equal(a, b, c))
        val item = card(
            "e1", b, MoneyKind.EXPENSE, Splits.encode(d), 10,
            listOf(
                rec(c, MoneyKind.MONEY_EDIT, Splits.edit(d.copy(amount = 1)), 11), // not the adder
                rec(b, MoneyKind.MONEY_EDIT, Splits.edit(d.copy(amount = 135_000)), 12),
                rec(b, MoneyKind.MONEY_EDIT, "{broken", 13),
            ),
        )
        val e = Splits.expense(item)!!
        assertEquals(135_000L, e.current.amount)
        assertEquals(2, e.history.size)
        assertFalse(e.deleted)
        assertEquals("₹1,200 → ₹1,350", Splits.describeChange(e.history[0].data!!, e.history[1].data!!) { it })

        val gone = Splits.expense(item.copy(apps = item.apps + rec(b, MoneyKind.MONEY_EDIT, Splits.delete(), 14)))!!
        assertTrue(gone.deleted)
        assertTrue(gone.history.last().deleted)
        assertTrue(Splits.ledger(listOf(item.copy(apps = item.apps + rec(b, MoneyKind.MONEY_EDIT, Splits.delete(), 14)))).balances.isEmpty())
    }

    @Test
    fun aDealIsOnlyRecordedBySomeoneInIt() {
        val (a, b, c) = people
        assertNotNull(Splits.payment(card("p1", a, MoneyKind.PAYMENT, Splits.payment(a, b, 500, "INR"), 1)))
        assertNotNull(Splits.payment(card("p2", b, MoneyKind.PAYMENT, Splits.payment(a, b, 500, "INR"), 1)))
        assertNull(Splits.payment(card("p3", c, MoneyKind.PAYMENT, Splits.payment(a, b, 500, "INR"), 1)))
        assertNull(Splits.payment(card("p4", a, MoneyKind.PAYMENT, Splits.payment(a, a, 500, "INR"), 1)))
    }

    @Test
    fun aSimpleDinner() {
        val (a, b, c) = people
        val items = listOf(
            card("e1", a, MoneyKind.EXPENSE, Splits.encode(expense(120_000, a, equal(a, b, c))), 1),
            card("p1", b, MoneyKind.PAYMENT, Splits.payment(b, a, 40_000, "INR"), 2),
        )
        val l = Splits.ledger(items)
        assertEquals(mapOf(a to 40_000L, c to -40_000L), l.balances["INR"])
        assertEquals(listOf(Transfer(c, a, 40_000, "INR")), l.suggestions(true))
        assertEquals(mapOf("INR" to 40_000L), l.between(a, c))
        assertEquals(emptyMap<String, Long>(), l.between(a, b))
    }

    @Test
    fun theNewestUpiIdWins() {
        val (a, b) = people
        val d = expense(1_000, a, equal(a, b)).copy(upi = "ana@okbank")
        val items = listOf(
            card("e1", a, MoneyKind.EXPENSE, Splits.encode(d), 1, listOf(rec(a, MoneyKind.UPI, Splits.upiRecord("ana.new@upi"), 5), rec(b, MoneyKind.UPI, Splits.upiRecord("ben@upi"), 6))),
        )
        assertEquals("ana.new@upi", Splits.upiOf(items, a))
        assertEquals("ben@upi", Splits.upiOf(items, b))
        assertTrue(Splits.isUpi("maya.k-1@okicici"))
        assertFalse(Splits.isUpi("not an id"))
        assertFalse(Splits.isUpi("x@"))
    }

    @Test
    fun aBigGroupFitsInOneRecord() {
        val who = (0 until Splits.PEOPLE_MAX).map { "@" + "k".repeat(43) + "$it=.ed25519" }
        val d = ExpenseData(123_456_789, "INR", "x".repeat(Splits.NOTE_MAX), who[0], 1_700_000_000_000, Split(SplitType.EXACT, who.associateWith { 1L }.let { m -> m + (who[0] to 123_456_789L - (who.size - 1)) }), "someone@okbank")
        assertTrue(Splits.fits(Splits.edit(d)))
        assertEquals(d, Splits.decode(Splits.encode(d)))
    }
}

/** money lane (#95): the private Money page's sums. */
class MoneyTotalsTest {
    @Test
    fun perFriendAcrossChatsAndPerGroup() {
        val (me, maya, ken) = listOf("@me.ed25519", "@maya.ed25519", "@ken.ed25519")
        fun l(vararg e: Pair<String, ExpenseData>) = Ledger(e.mapIndexed { i, (id, d) -> Expense(id + i, d.payer, i.toLong(), d, emptyList(), false) }, emptyList())
        val eq = { a: Long, payer: String, who: List<String> -> ExpenseData(a, "INR", "x", payer, 0, Split(SplitType.EQUAL, who.associateWith { 1L })) }
        val totals = social.hop.ui.money.MoneyTotals.of(
            me,
            mapOf(
                maya to l("d" to eq(1_000, me, listOf(me, maya))), // maya owes me 500
                "%g" to l("g" to eq(3_000, maya, listOf(me, maya, ken))), // I owe maya 1000, ken owes maya 1000
            ),
        )
        assertEquals(mapOf("INR" to -500L), totals.perFriend[maya])
        assertNull(totals.perFriend[ken])
        assertEquals(mapOf("INR" to -1_000L), totals.perGroup["%g"])
        assertEquals(mapOf("INR" to -500L), totals.overall)
    }

    @Test
    fun currenciesAreNeverAddedTogether() {
        val (me, ana) = listOf("@me.ed25519", "@ana.ed25519")
        val d = { a: Long, cur: String, payer: String -> ExpenseData(a, cur, "x", payer, 0, Split(SplitType.EQUAL, mapOf(me to 1L, ana to 1L))) }
        val l = Ledger(listOf(Expense("a", me, 1, d(4_000, "INR", me), emptyList(), false), Expense("b", ana, 2, d(2_500, "USD", ana), emptyList(), false)), emptyList())
        val totals = social.hop.ui.money.MoneyTotals.of(me, mapOf(ana to l))
        assertEquals(mapOf("INR" to 2_000L, "USD" to -1_250L), totals.perFriend[ana])
        assertEquals(mapOf("INR" to 2_000L, "USD" to -1_250L), totals.overall)
        assertEquals("₹20 owed to you", social.hop.ui.money.currencyStanding(2_000, "INR"))
        assertEquals("$12.50 you owe", social.hop.ui.money.currencyStanding(-1_250, "USD"))
    }
}
