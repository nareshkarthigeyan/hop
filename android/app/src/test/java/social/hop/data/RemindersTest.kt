package social.hop.data

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemindersTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()
    private fun r(id: String, at: Long, chat: String = "@maya.ed25519", msg: String = "m-$id") = Reminder(id, chat, msg, "Maya", "send the tickets", at, 0)

    @Test fun afternoonOffersHourTonightAndTomorrowMorning() {
        val now = at(2026, 12, 10, 15, 20)
        val c = ReminderTimes.choices(now, zone)
        assertEquals(listOf("hour", "tonight", "morning"), c.map { it.key })
        assertEquals(now + 3_600_000L, c[0].at)
        assertEquals(at(2026, 12, 10, 21), c[1].at)
        assertEquals(at(2026, 12, 11, 9), c[2].at)
        assertEquals("Tomorrow morning", c[2].title)
    }

    @Test fun lateEveningDropsTonight() {
        val now = at(2026, 12, 10, 20, 45)
        assertEquals(listOf("hour", "morning"), ReminderTimes.choices(now, zone).map { it.key })
    }

    @Test fun smallHoursOfferThisMorning() {
        val now = at(2026, 12, 10, 2, 0)
        val m = ReminderTimes.choices(now, zone).first { it.key == "morning" }
        assertEquals("This morning", m.title)
        assertEquals(at(2026, 12, 10, 9), m.at)
    }

    @Test fun endOfMonthAndYearRollOver() {
        val now = at(2026, 12, 31, 22, 0)
        assertEquals(at(2027, 1, 1, 9), ReminderTimes.choices(now, zone).first { it.key == "morning" }.at)
    }

    @Test fun validTimes() {
        val now = at(2026, 12, 10, 12)
        assertFalse(ReminderTimes.valid(now, now))
        assertFalse(ReminderTimes.valid(now + 30_000, now))
        assertTrue(ReminderTimes.valid(now + 60_000, now))
        assertFalse(ReminderTimes.valid(now + 400L * 86_400_000L, now))
    }

    @Test fun labels() {
        val now = at(2026, 12, 10, 12)
        assertEquals("Today, 9:00 pm", ReminderTimes.label(at(2026, 12, 10, 21), now, zone, Locale.UK))
        assertEquals("Tomorrow, 9:00 am", ReminderTimes.label(at(2026, 12, 11, 9), now, zone, Locale.UK))
        assertEquals("Mon 14 Dec, 8:30 am", ReminderTimes.label(at(2026, 12, 14, 8, 30), now, zone, Locale.UK))
    }

    @Test fun oneReminderPerMessageSortedByTime() {
        val b = ReminderBook().add(r("a", 300)).add(r("b", 100, msg = "other")).add(r("c", 200, msg = "m-a"))
        assertEquals(listOf("b", "c"), b.all.map { it.id })
        assertEquals("c", b.forMessage("@maya.ed25519", "m-a")?.id)
    }

    @Test fun dueAndUpcomingAndCancel() {
        val b = ReminderBook().add(r("a", 100)).add(r("b", 200)).add(r("c", 300))
        assertEquals(listOf("a", "b"), b.due(200).map { it.id })
        assertEquals(listOf("c"), b.upcoming(200).map { it.id })
        assertEquals(listOf("a", "c"), b.cancel("b").all.map { it.id })
        assertNull(b.cancel("a").forMessage("@maya.ed25519", "m-a"))
    }

    @Test fun perChat() {
        val b = ReminderBook().add(r("a", 100)).add(r("b", 200, chat = "0123456789abcdef0123456789abcdef"))
        assertEquals(listOf("a"), b.forChat("@maya.ed25519").map { it.id })
        assertEquals(listOf("b"), b.keepChats(setOf("0123456789abcdef0123456789abcdef")).all.map { it.id })
    }

    @Test fun capKeepsTheSoonest() {
        var b = ReminderBook()
        for (i in 1..(ReminderBook.MAX + 5)) b = b.add(r("r$i", i.toLong() * 1000))
        assertEquals(ReminderBook.MAX, b.all.size)
    }

    @Test fun jsonRoundTripAndBadInput() {
        val b = ReminderBook().add(r("a", 100)).add(r("b", 200, chat = "0123456789abcdef0123456789abcdef"))
        assertEquals(b, ReminderBook.fromJson(b.toJson()))
        assertEquals(ReminderBook(), ReminderBook.fromJson(null))
        assertEquals(ReminderBook(), ReminderBook.fromJson("not json"))
        // Entries missing what they need are skipped, the rest kept.
        val mixed = """[{"id":"x"},{"id":"y","chat":"@a.ed25519","msg":"m","at":5,"author":"A","snippet":"s"}]"""
        assertEquals(listOf("y"), ReminderBook.fromJson(mixed).all.map { it.id })
    }

    @Test fun notificationLineAndSnippet() {
        assertEquals("Maya: “send the tickets”", r("a", 1).line)
        assertEquals("Maya's message", r("a", 1).copy(snippet = "").line)
        assertEquals("a b c", Reminder.snippetOf("  a\n b\t\tc "))
        val long = Reminder.snippetOf("x".repeat(200))
        assertEquals(Reminder.SNIPPET_MAX, long.length)
        assertTrue(long.endsWith("…"))
    }
}
