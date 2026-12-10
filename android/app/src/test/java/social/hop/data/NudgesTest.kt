package social.hop.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** chat lane (#99): nudge kinds and nudge wars. */
class NudgesTest {
    private val s = 1_000L
    private val min = 60 * s

    private fun m(fromMe: Boolean, ts: Long, kind: NudgeKind = NudgeKind.POKE) = NudgeMark(fromMe, ts, kind)

    @Test
    fun kindsRoundTripAndAnythingElseIsAPoke() {
        for (k in NudgeKind.entries) assertEquals(k, NudgeKind.decode(k.encode()))
        assertEquals(NudgeKind.POKE, NudgeKind.decode(null))
        assertEquals(NudgeKind.POKE, NudgeKind.decode(""))
        assertEquals(NudgeKind.POKE, NudgeKind.decode("not json"))
        assertEquals(NudgeKind.POKE, NudgeKind.decode("""{"k":"dance"}"""))
        assertEquals(NudgeKind.HUG, NudgeKind.decode("""{"k":"hug","extra":1}"""))
        assertEquals(6, NudgeKind.entries.map { it.id }.toSet().size)
        assertEquals("Aria waved at you", NudgeKind.WAVE.theirLine("Aria"))
        assertEquals("You slapped Aria with a fish", NudgeKind.FISH.myLine("Aria"))
        // Every pattern is off/on pairs starting with a delay.
        for (k in NudgeKind.entries) assertEquals(0, k.pattern.size % 2)
    }

    @Test
    fun aWarStartsWithAReplyWithinAMinute() {
        val t = 1_000_000L
        assertArrayEquals(intArrayOf(1, 2), NudgeWar.counts(listOf(m(true, t), m(false, t + 59 * s))))
        // Too slow to start one.
        assertArrayEquals(intArrayOf(1, 1), NudgeWar.counts(listOf(m(true, t), m(false, t + 61 * s))))
        // The same side twice is not a reply.
        assertArrayEquals(intArrayOf(1, 1), NudgeWar.counts(listOf(m(true, t), m(true, t + 5 * s))))
    }

    @Test
    fun aWarGrowsWithRepliesAndEndsAfterTenQuietMinutes() {
        val t = 1_000_000L
        val war = listOf(
            m(true, t), m(false, t + 30 * s), m(true, t + 5 * min), m(false, t + 14 * min), m(true, t + 24 * min + 1),
        )
        // Once started, replies have ten minutes each; the fifth came too late.
        assertArrayEquals(intArrayOf(1, 2, 3, 4, 1), NudgeWar.counts(war))
        val four = war.take(4)
        assertEquals(4, NudgeWar.current(four, t + 14 * min))
        assertEquals(4, NudgeWar.current(four, t + 24 * min))
        assertEquals(0, NudgeWar.current(four, t + 24 * min + 1))
        assertEquals(0, NudgeWar.current(listOf(m(true, t)), t))
        assertEquals(0, NudgeWar.current(emptyList(), t))
    }

    @Test
    fun longWarsGetBiggerEffects() {
        val t = 0L
        val marks = (0 until 30).map { m(it % 2 == 0, t + it * 5 * s) }
        val counts = NudgeWar.counts(marks)
        assertEquals((1..30).toList(), counts.toList())
        assertEquals(listOf(0, 0, 0, 1, 1, 2, 2, 3), listOf(1, 2, 4, 5, 9, 10, 24, 25).map(NudgeWar::tier))
        assertEquals("Nudge war: 5 🔥", NudgeWar.label(5))
        assertEquals("Nudge war: 25 🔥🔥🔥", NudgeWar.label(25))
    }

    @Test
    fun highFivesComboWithinThreeSeconds() {
        val hf = NudgeKind.HIGH_FIVE
        val marks = listOf(m(true, 0, hf), m(false, 3 * s, hf), m(true, 60 * s, hf), m(false, 63 * s + 1, hf), m(true, 70 * s, NudgeKind.WAVE))
        assertEquals(listOf(true, true, false, false, false), marks.indices.map { NudgeWar.highFiveCombo(marks, it) })
        // A high five answered by a poke is no combo.
        val poke = listOf(m(true, 0, hf), m(false, s))
        assertFalse(NudgeWar.highFiveCombo(poke, 0))
    }

    @Test
    fun wakeUpGoesOnceADay() {
        val zone = ZoneId.of("Asia/Kolkata")
        fun at(h: Int, day: Int = 11) = LocalDateTime.of(2026, 12, day, h, 0).atZone(zone).toInstant().toEpochMilli()
        assertFalse(NudgeWar.wakeUsed(null, at(9), zone))
        assertTrue(NudgeWar.wakeUsed(at(0), at(23), zone))
        assertFalse(NudgeWar.wakeUsed(at(23, 10), at(0), zone))
        assertEquals(NudgeKind.POKE, NudgeWar.backKind(NudgeKind.WAKE, wakeUsed = true))
        assertEquals(NudgeKind.WAKE, NudgeWar.backKind(NudgeKind.WAKE, wakeUsed = false))
        assertEquals(NudgeKind.HUG, NudgeWar.backKind(NudgeKind.HUG, wakeUsed = true))
    }
}
