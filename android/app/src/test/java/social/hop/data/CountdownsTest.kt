package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** chat lane (#103): countdown timing, edits and the day's alert. */
class CountdownsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(day: Int, h: Int, m: Int = 0, month: Int = 12) = LocalDateTime.of(2026, month, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private var seq = 0L
    private fun rec(author: String, kind: Int, data: String) = ChatApp(author, false, ++seq, seq, kind, data)

    @Test
    fun daysCountByTheCalendar() {
        val now = at(11, 23, 30)
        assertEquals(0, Countdowns.days(at(11, 23, 59), now, zone))
        assertEquals(1, Countdowns.days(at(12, 0, 5), now, zone)) // 35 minutes away, but tomorrow
        assertEquals(13, Countdowns.days(at(24, 18), now, zone))
        assertEquals(-1, Countdowns.days(at(10, 18), now, zone))
        val goa = Countdown("Goa trip", "✈️", at(24, 18), "ana")
        assertEquals("Goa trip in 13 days ✈️", Countdowns.headline(goa, now, zone))
        assertEquals("Goa trip is tomorrow ✈️", Countdowns.headline(goa, at(23, 9), zone))
        assertEquals("Goa trip is today 🎉", Countdowns.headline(goa, at(24, 0, 1), zone))
        assertEquals("Today" to "🎉", Countdowns.big(goa, at(24, 20), zone)) // still today after the moment
        assertTrue(Countdowns.live(goa, at(24, 23, 59), zone))
        assertFalse(Countdowns.live(goa, at(25, 0, 0), zone))
        assertEquals("13" to "days", Countdowns.big(goa, now, zone))
    }

    @Test
    fun theAlertGoesAtNineOrEarlier() {
        assertEquals(at(24, 9), Countdowns.alertAt(at(24, 18), zone))
        assertEquals(at(24, 7, 30), Countdowns.alertAt(at(24, 7, 30), zone))
        assertEquals(at(24, 9), Countdowns.alertAt(at(24, 9), zone))
    }

    @Test
    fun onlyTheCreatorOrAnAdminEdits() {
        val card = rec("ana", ChatAppKind.COUNTDOWN, Countdowns.card("Goa", "✈️", at(24, 18)))
        val apps = listOf(
            card,
            rec("ben", ChatAppKind.COUNTDOWN_EDIT, Countdowns.edit("Hacked", "💀", at(1, 0))), // not allowed
            rec("ana", ChatAppKind.COUNTDOWN_EDIT, Countdowns.edit("Goa trip", "🏖️", at(26, 6))),
            rec("adm", ChatAppKind.COUNTDOWN_EDIT, "not json"),
        )
        val c = Countdowns.resolve("ana", apps, admins = setOf("adm"))!!
        assertEquals(Countdown("Goa trip", "🏖️", at(26, 6), "ana"), c)
        val removed = Countdowns.resolve("ana", apps + rec("adm", ChatAppKind.COUNTDOWN_EDIT, Countdowns.remove()), setOf("adm"))!!
        assertTrue(removed.removed)
        // Nobody brings it back.
        val again = Countdowns.resolve("ana", apps + rec("ana", ChatAppKind.COUNTDOWN_EDIT, Countdowns.remove()) + rec("ana", ChatAppKind.COUNTDOWN_EDIT, Countdowns.edit("Back", "🎉", at(30, 9))))!!
        assertTrue(again.removed)
        assertNull(Countdowns.resolve("ben", apps))
        assertNull(Countdowns.resolve("ana", listOf(rec("ana", ChatAppKind.COUNTDOWN, """{"t":"","at":5}"""))))
    }

    @Test
    fun pinnedSoonestFirstAndValidTimes() {
        val now = at(11, 12)
        val list = listOf(
            "a" to Countdown("Later", "🎉", at(30, 9), "x"),
            "b" to Countdown("Soon", "🎉", at(12, 9), "x"),
            "c" to Countdown("Gone", "🎉", at(10, 9), "x"),
            "d" to Countdown("Removed", "🎉", at(13, 9), "x", removed = true),
        )
        assertEquals(listOf("b", "a"), Countdowns.pinned(list, now, zone).map { it.first })
        assertTrue(Countdowns.valid(now + 60_000, now))
        assertFalse(Countdowns.valid(now - 1, now))
        assertFalse(Countdowns.valid(now + 6L * 366 * 86_400_000L, now))
        assertEquals("Thu 24 Dec 2026, 6:00 pm", Countdowns.date(at(24, 18), zone, Locale.UK))
        assertEquals("Ana started a countdown: Goa ✈️, Thu 24 Dec 2026, 6:00 pm\nUpdate Hop to see it", Countdowns.fallback("Ana", "Goa", "✈️", at(24, 18), zone, Locale.UK))
    }
}
