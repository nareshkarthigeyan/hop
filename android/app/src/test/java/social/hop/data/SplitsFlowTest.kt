package social.hop.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopException

/** money lane (#95): an expense, an edit, a settle-up and a delete, through the demo backend. */
@OptIn(ExperimentalCoroutinesApi::class)
class SplitsFlowTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private fun backend() = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)

    @Test
    fun aDinnerSettledInAPrivateChat() = runTest(dispatcher) {
        val b = backend()
        val me = b.me().feed
        val maya = b.feedOf("maya")
        val d = ExpenseData(120_000, "INR", "Dinner", me, now, Split(SplitType.EQUAL, mapOf(me to 1L, maya to 1L)), "me@okbank")
        val card = b.chatCardSend(maya, MoneyKind.EXPENSE, Splits.fallback("Me", d), Splits.encode(d))
        assertEquals("Me added ₹1,200 · Dinner", card.text!!.lines().first())
        var l = Splits.ledger(b.chatMessages(maya, 100))
        assertEquals(mapOf(me to 60_000L, maya to -60_000L), l.balances["INR"])
        assertEquals("me@okbank", Splits.upiOf(b.chatMessages(maya, 100), me))

        // I change it; Maya's edit of my expense is ignored.
        now += 1_000
        b.chatAppSend(maya, card.id, MoneyKind.MONEY_EDIT, Splits.edit(d.copy(amount = 130_000)))
        b.simulateChatApp(maya, maya, card.id, MoneyKind.MONEY_EDIT, Splits.delete())
        l = Splits.ledger(b.chatMessages(maya, 100))
        assertEquals(65_000L, l.balances.getValue("INR").getValue(me))
        assertEquals(2, l.expenses.single().history.size)

        // Maya pays me back: everyone's even.
        now += 1_000
        b.simulateChatCard(maya, maya, MoneyKind.PAYMENT, Splits.paymentFallback("Maya", "Me", 65_000, "INR"), Splits.payment(maya, me, 65_000, "INR"))
        l = Splits.ledger(b.chatMessages(maya, 100))
        assertTrue(l.balances.isEmpty())
        assertTrue(l.suggestions(true).isEmpty())

        // Deleting the expense leaves Maya's payment: now I owe her.
        b.chatAppSend(maya, card.id, MoneyKind.MONEY_EDIT, Splits.delete())
        l = Splits.ledger(b.chatMessages(maya, 100))
        assertEquals(listOf(Transfer(me, maya, 65_000, "INR")), l.suggestions(true))

        // Money kinds outside 60-79 stay refused.
        for (bad in listOf(59, 80)) {
            try {
                b.chatAppSend(maya, card.id, bad, "{}"); fail("kind $bad")
            } catch (_: HopException.Invalid) { }
        }
    }
}
