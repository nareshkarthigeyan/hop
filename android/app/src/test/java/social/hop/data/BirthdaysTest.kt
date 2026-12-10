package social.hop.data

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.data.fake.FakeBackend

/** #101: birthdays. When they fall, when reminders go out (in the phone's own time zone), and what's shared. */
@OptIn(ExperimentalCoroutinesApi::class)
class BirthdaysTest {
    private val maya = FriendBirthday("maya", "Maya", Birthday(14, 3))
    private val leap = FriendBirthday("leo", "Leo", Birthday(29, 2))
    private fun at(iso: String, zone: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(iso), ZoneId.of(zone))

    @Test
    fun onlyRealDaysAreBirthdays() {
        assertTrue(Birthday.valid(29, 2))
        assertTrue(Birthday.valid(31, 12))
        assertFalse(Birthday.valid(30, 2))
        assertFalse(Birthday.valid(31, 4))
        assertFalse(Birthday.valid(0, 1))
        assertFalse(Birthday.valid(1, 13))
        assertNull(Birthday.orNull(31, 6))
        assertEquals("14 March", Birthday(14, 3).label(java.util.Locale.UK))
    }

    @Test
    fun theTwentyNinthOfFebruaryFallsOnTheTwentyEighthInOtherYears() {
        assertEquals(LocalDate.of(2027, 2, 28), BirthdayRules.dateIn(leap.date, 2027))
        assertEquals(LocalDate.of(2028, 2, 29), BirthdayRules.dateIn(leap.date, 2028))
        assertTrue(BirthdayRules.isOn(leap.date, LocalDate.of(2027, 2, 28)))
        assertFalse(BirthdayRules.isOn(leap.date, LocalDate.of(2028, 2, 28)))
        // In a leap year, the 28th is the day before.
        val due = BirthdayRules.due(listOf(leap), at("2028-02-28T10:00", "UTC"), emptySet())
        assertEquals(listOf(ReminderKind.Tomorrow), due.map { it.kind })
        val due2 = BirthdayRules.due(listOf(leap), at("2027-02-28T10:00", "UTC"), emptySet())
        assertEquals(listOf(ReminderKind.Today), due2.map { it.kind })
    }

    @Test
    fun remindersGoOutTheDayBeforeAndOnTheDayFromNine() {
        val list = listOf(maya)
        assertTrue(BirthdayRules.due(list, at("2026-03-13T08:59", "Europe/London"), emptySet()).isEmpty())
        val before = BirthdayRules.due(list, at("2026-03-13T09:00", "Europe/London"), emptySet())
        assertEquals("Maya's birthday is tomorrow 🎂", before.single().title)
        val on = BirthdayRules.due(list, at("2026-03-14T21:30", "Europe/London"), emptySet())
        assertEquals("It's Maya's birthday today 🎂", on.single().title)
        assertTrue(BirthdayRules.due(list, at("2026-03-15T09:00", "Europe/London"), emptySet()).isEmpty())
        assertTrue(BirthdayRules.due(list, at("2026-03-12T12:00", "Europe/London"), emptySet()).isEmpty())
    }

    @Test
    fun eachReminderGoesOutOnceAndAgainNextYear() {
        val t = at("2026-03-14T10:00", "Asia/Kolkata")
        val first = BirthdayRules.due(listOf(maya), t, emptySet())
        val sent = first.map { it.key }.toSet()
        assertTrue(BirthdayRules.due(listOf(maya), t.plusHours(5), sent).isEmpty())
        // Sent keys from last year are pruned and don't block this year.
        val nextYear = t.plusYears(1)
        val pruned = BirthdayRules.prune(sent, nextYear.toLocalDate())
        assertTrue(pruned.isEmpty())
        assertEquals(1, BirthdayRules.due(listOf(maya), nextYear, pruned).size)
        // Recent keys are kept; junk is dropped.
        assertEquals(sent, BirthdayRules.prune(sent + "junk", t.toLocalDate().plusDays(2)))
    }

    @Test
    fun theSameInstantIsADifferentDayInDifferentZones() {
        // 20:00 UTC on the 13th: in Kolkata it's 01:30 on the 14th (the day, but before nine);
        // in Los Angeles it's 13:00 on the 13th (the day before, after nine); in Auckland 09:00 on the 14th.
        val instant = java.time.Instant.parse("2026-03-13T20:00:00Z")
        fun dueIn(zone: String) = BirthdayRules.due(listOf(maya), instant.atZone(ZoneId.of(zone)), emptySet()).map { it.kind }
        assertEquals(emptyList<ReminderKind>(), dueIn("Asia/Kolkata"))
        assertEquals(listOf(ReminderKind.Tomorrow), dueIn("America/Los_Angeles"))
        assertEquals(listOf(ReminderKind.Today), dueIn("Pacific/Auckland"))
        // Banner: whose birthday it is, by the local date.
        assertEquals(listOf(maya), BirthdayRules.today(listOf(maya, leap), instant.atZone(ZoneId.of("Pacific/Auckland")).toLocalDate()))
        assertTrue(BirthdayRules.today(listOf(maya), instant.atZone(ZoneId.of("America/Los_Angeles")).toLocalDate()).isEmpty())
    }

    @Test
    fun namesAndAges() {
        val a = FriendBirthday("a", "Ana", Birthday(1, 1))
        val b = FriendBirthday("b", "Ben", Birthday(1, 1))
        val c = FriendBirthday("c", "Cy", Birthday(1, 1))
        val d = FriendBirthday("d", "Di", Birthday(1, 1))
        assertEquals("Ana", BirthdayRules.names(listOf(a)))
        assertEquals("Ana and Ben", BirthdayRules.names(listOf(a, b)))
        assertEquals("Ana, Ben and Cy", BirthdayRules.names(listOf(a, b, c)))
        assertEquals("Ana, Ben and 2 others", BirthdayRules.names(listOf(a, b, c, d)))
        assertEquals(30, BirthdayRules.age(1996, LocalDate.of(2026, 5, 1)))
        assertNull(BirthdayRules.age(2030, LocalDate.of(2026, 5, 1)))
        assertNull(BirthdayRules.age(null, LocalDate.of(2026, 5, 1)))
    }

    // ---- The repository, on the demo backend ----------------------------------------------------------------------

    private val dispatcher = StandardTestDispatcher()
    private val now = java.time.LocalDateTime.of(2026, 6, 10, 10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private lateinit var backend: FakeBackend

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.repo(store: BirthdayStore = MemoryBirthdayStore(), sent: MutableList<BirthdayReminder> = mutableListOf()) =
        BirthdayRepository(backend, store, backgroundScope, { now }, notify = { sent += it })

    @Test
    fun privateStaysOnThePhoneAndShownIsShared() = runTest(dispatcher) {
        val r = repo()
        val me = backend.me().feed
        r.setMine(MyBirthday(Birthday(2, 9), 1994, shown = false))
        assertNull(backend.birthday(me))
        assertEquals(MyBirthday(Birthday(2, 9), 1994, false), r.mine.value)
        r.setMine(MyBirthday(Birthday(2, 9), 1994, shown = true))
        assertEquals(Birthday(2, 9), backend.birthday(me))
        r.setMine(null)
        assertNull(backend.birthday(me))
        assertNull(r.mine.value)
    }

    @Test
    fun friendsBirthdaysRemindOnceAndShowOnHome() = runTest(dispatcher) {
        val store = MemoryBirthdayStore()
        val sent = mutableListOf<BirthdayReminder>()
        val r = repo(store, sent)
        r.refresh()
        advanceUntilIdle()
        // The demo has one friend's birthday today and one tomorrow.
        assertEquals(setOf(ReminderKind.Today, ReminderKind.Tomorrow), sent.map { it.kind }.toSet())
        assertEquals(1, r.today.value.size)
        assertTrue(store.friends.size >= 3)
        r.refresh()
        assertEquals(2, sent.size)
        // Off: nothing more is sent.
        store.sent = emptySet()
        store.remindersOn = false
        r.check()
        assertEquals(2, sent.size)
    }

    @Test
    fun afterARestoreThePublishedDateComesBackAndConfettiPlaysOnce() = runTest(dispatcher) {
        val today = java.time.Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        backend.setBirthday(Birthday(today.dayOfMonth, today.monthValue))
        val store = MemoryBirthdayStore()
        val r = repo(store)
        r.refresh()
        assertEquals(Birthday(today.dayOfMonth, today.monthValue), store.mine?.date)
        assertTrue(store.mine!!.shown)
        assertTrue(r.confettiDue())
        assertFalse(r.confettiDue())
    }
}
