package social.hop.karma

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.fake.FakeKarma
import social.hop.data.model.KarmaChanged
import social.hop.data.model.KarmaKind
import social.hop.data.model.KarmaMath
import social.hop.data.model.KarmaTier
import social.hop.data.model.Limits
import java.util.Locale

class KarmaTest {
    @Test
    fun compactNumbers() {
        val cases = mapOf(
            0L to "0", 7L to "7", 842L to "842", 999L to "999",
            1_000L to "1k", 1_049L to "1k", 1_200L to "1.2k", 1_250L to "1.2k", 1_999L to "1.9k",
            9_999L to "9.9k", 10_000L to "10k", 12_345L to "12k", 999_999L to "999k",
            1_000_000L to "1M", 1_234_567L to "1.2M", 12_000_000L to "12M", -5L to "0",
        )
        for ((n, s) in cases) assertEquals("$n", s, KarmaMath.compact(n))
    }

    @Test
    fun exactNumbersUseThousandsSeparators() {
        assertEquals("0", KarmaMath.exact(0, Locale.US))
        assertEquals("842", KarmaMath.exact(842, Locale.US))
        assertEquals("12,345", KarmaMath.exact(12_345, Locale.US))
        assertEquals("1,234,567", KarmaMath.exact(1_234_567, Locale.US))
        assertEquals("12.345", KarmaMath.exact(12_345, Locale.GERMANY))
    }

    @Test
    fun deltaLabels() {
        assertEquals("+3", KarmaMath.delta(3))
        assertEquals("+1.2k", KarmaMath.delta(1_200))
        assertEquals("", KarmaMath.delta(0))
        assertEquals("−2", KarmaMath.delta(-2))
    }

    @Test
    fun tierMapping() {
        val cases = mapOf(
            0L to KarmaTier.Bronze, 99L to KarmaTier.Bronze, 100L to KarmaTier.Silver, 499L to KarmaTier.Silver,
            500L to KarmaTier.Gold, 1_999L to KarmaTier.Gold, 2_000L to KarmaTier.Platinum,
            9_999L to KarmaTier.Platinum, 10_000L to KarmaTier.Diamond, Long.MAX_VALUE to KarmaTier.Diamond,
        )
        for ((n, t) in cases) assertEquals("$n", t, KarmaTier.forTotal(n))
        assertEquals(KarmaTier.Silver, KarmaTier.Bronze.next)
        assertEquals(null, KarmaTier.Diamond.next)
    }

    @Test
    fun progressMath() {
        assertEquals(0f, KarmaMath.progress(0), 1e-6f)
        assertEquals(0.5f, KarmaMath.progress(50), 1e-6f)
        assertEquals(0f, KarmaMath.progress(100), 1e-6f)
        assertEquals(242f / 400f, KarmaMath.progress(342), 1e-6f)
        assertEquals(1f, KarmaMath.progress(10_000), 1e-6f)
        assertEquals(1f, KarmaMath.progress(50_000), 1e-6f)
        assertEquals(158L, KarmaMath.toNext(342))
        assertEquals(0L, KarmaMath.toNext(12_000))
        assertEquals("158 to Gold", KarmaMath.toNextLabel(342, Locale.US))
        assertEquals("1,500 to Platinum", KarmaMath.toNextLabel(500, Locale.US))
        assertEquals("Top tier", KarmaMath.toNextLabel(10_000, Locale.US))
    }

    @Test
    fun tierUpEvent() {
        assertTrue(KarmaChanged(510, 498).tierUp)
        assertFalse(KarmaChanged(498, 496).tierUp)
        assertFalse(KarmaChanged(480, 510).tierUp)
    }

    @Test
    fun fakeScorerAppliesCapsAndReceivedCap() {
        val day = FakeKarma.DAY_MS * 20_000
        val acts = (0 until 7).map { FakeKarma.Act(KarmaKind.TextPost, day + it, "p$it") }
        val received = (0 until 40).map { FakeKarma.Received(KarmaKind.LikeReceived, day + it, "%post", "@liker$it") } +
            FakeKarma.Received(KarmaKind.LikeReceived, day, "%post", "@liker0")
        val k = FakeKarma.score("@me", acts, received, now = day + 1_000)
        // 5 × 3 + active day 2 + 60 (capped) = 77.
        assertEquals(77, k.total)
        assertEquals(60, k.receivedTotal)
        assertEquals(77, k.todayPoints)
        assertEquals(KarmaTier.Bronze, k.tier)
        assertEquals(23, k.pointsToNext)
    }

    @Test
    fun fakeBackendComputesKarmaAndAnnouncesChanges() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val b = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
            val me = b.me().feed
            val before = b.karma(me)
            assertEquals(before.total, before.breakdown.sumOf { it.points })
            assertEquals(listOf(before.total), b.karmaMany(listOf(me)).map { it.total })
            b.post("karma test")
            val after = b.karma(me)
            assertTrue("${before.total} -> ${after.total}", after.total > before.total)
        }
    }

    // account: invited a friend.
    @Test
    fun invitedFriendsAreCappedAndAreNotAnActiveDay() {
        val day = FakeKarma.DAY_MS * 20_000
        val acts = (0 until 5).map { FakeKarma.Act(KarmaKind.InvitedFriend, day + it, "i$it") }
        val k = FakeKarma.score("@me", acts, emptyList(), now = day + 1_000)
        // First 3 a day, 15 each, and no active day from inviting.
        assertEquals(45, k.total)
        assertEquals(listOf(KarmaKind.InvitedFriend), k.breakdown.map { it.kind })
        assertEquals(3, k.breakdown.single().count)
        assertFalse(KarmaKind.InvitedFriend.activity)
        assertTrue(KarmaKind.Like.activity)
    }

    @Test
    fun fakeBackendCreditsTheInviterWhenSomeoneJoinsByInvite() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val b = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
            val inviter = b.acceptInvite("hop1." + "a".repeat(40)).feed
            fun invited(k: social.hop.data.model.Karma) = k.breakdown.firstOrNull { it.kind == KarmaKind.InvitedFriend }?.points ?: 0
            assertEquals(15L, invited(b.karma(inviter)))
            // Only the first invite counts: accepting another credits nobody else.
            val second = b.acceptInvite("hop1." + "b".repeat(40)).feed
            if (second != inviter) assertEquals(0L, invited(b.karma(second)))
            assertEquals(0L, invited(b.karma(b.me().feed)))
        }
    }

    // ---- karma: how much room each tier gives a post ----

    @Test
    fun eachTierWritesLongerPosts() {
        assertEquals(Limits.POST_MAX_CHARS, KarmaTier.Bronze.postLimit)
        assertEquals(750, KarmaTier.Silver.postLimit)
        assertEquals(1_000, KarmaTier.Gold.postLimit)
        assertEquals(1_500, KarmaTier.Platinum.postLimit)
        assertEquals(Limits.POST_MAX_CHARS_TOP, KarmaTier.Diamond.postLimit)
        // It only grows, and never past the one limit every node enforces.
        val limits = KarmaTier.entries.map { it.postLimit }
        assertEquals(limits.sorted(), limits)
        assertEquals(limits.distinct(), limits)
        assertTrue(limits.all { it <= Limits.POST_MAX_CHARS_TOP })
        // The tier a total lands in decides the room.
        assertEquals(Limits.POST_MAX_CHARS, KarmaTier.forTotal(99).postLimit)
        assertEquals(1_000, KarmaTier.forTotal(500).postLimit)
    }

    @Test
    fun theComposerSaysWhatWouldEarnMoreRoom() {
        val us = Locale.US
        assertEquals("Reach Silver to write up to 750 characters", KarmaMath.roomHint(KarmaTier.Bronze, us))
        assertEquals("Reach Gold to write up to 1,000 characters", KarmaMath.roomHint(KarmaTier.Silver, us))
        assertEquals("Reach Platinum to write up to 1,500 characters", KarmaMath.roomHint(KarmaTier.Gold, us))
        assertEquals("Reach Diamond to write up to 2,000 characters", KarmaMath.roomHint(KarmaTier.Platinum, us))
        // Nothing left to earn at the top.
        assertEquals(null, KarmaMath.roomHint(KarmaTier.Diamond, us))
    }

    @Test
    fun theLimitFollowsMyTierAndIsEnforcedOnPosting() = runTest(StandardTestDispatcher()) {
        val b = FakeBackend(startOnboarded = true)
        val me = b.me().feed
        val tier = b.karma(me).tier
        assertEquals(tier.postLimit, b.myPostLimit())

        // One character over my own limit is refused, and the limit itself goes through.
        val over = "x".repeat(b.myPostLimit() + 1)
        val failed = runCatching { b.post(over, null, null) }.exceptionOrNull()
        assertTrue("posting over the limit should fail, got $failed", failed != null)
        val atLimit = "y".repeat(b.myPostLimit())
        assertEquals(atLimit, b.post(atLimit, null, null).text)
    }
}
