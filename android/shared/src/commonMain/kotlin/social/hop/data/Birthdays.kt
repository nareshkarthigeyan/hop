package social.hop.data

import social.hop.platform.PlatformContext
import social.hop.platform.keyValues
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.MonthDay
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/** A birthday (#101): day and month. The year never leaves the phone. */
data class Birthday(val day: Int, val month: Int) {
    init {
        require(valid(day, month)) { "not a day of the year: $day/$month" }
    }

    /** "14 March". */
    fun label(locale: Locale = Locale.getDefault()): String =
        "$day ${Month.of(month).getDisplayName(TextStyle.FULL, locale)}"

    companion object {
        fun valid(day: Int, month: Int): Boolean =
            month in 1..12 && day >= 1 && day <= Month.of(month).maxLength() // 29 February included

        fun orNull(day: Int, month: Int): Birthday? = if (valid(day, month)) Birthday(day, month) else null
    }
}

/** My own birthday as kept on this phone: the date, an optional year (never shared) and whether friends see it. */
data class MyBirthday(val date: Birthday, val year: Int? = null, val shown: Boolean = true)

/** A friend's birthday, with the name to say it with. */
data class FriendBirthday(val feed: String, val name: String, val date: Birthday)

enum class ReminderKind { Tomorrow, Today }

data class BirthdayReminder(val feed: String, val name: String, val kind: ReminderKind, val key: String) {
    val title: String
        get() = when (kind) {
            ReminderKind.Today -> "It's $name's birthday today 🎂"
            ReminderKind.Tomorrow -> "$name's birthday is tomorrow 🎂"
        }
    val text: String
        get() = when (kind) {
            ReminderKind.Today -> "Send them a message."
            ReminderKind.Tomorrow -> "A heads-up, so you can plan something."
        }
}

/**
 * When birthdays happen and when to remind. All in the phone's own time zone: a birthday is a calendar day where
 * you are. 29 February falls on 28 February in other years.
 */
object BirthdayRules {
    /** Reminders go out from this time of day (the day before, and on the day). */
    val REMIND_AT: LocalTime = LocalTime.of(9, 0)

    /** The date [b] falls on in [year]. */
    fun dateIn(b: Birthday, year: Int): LocalDate {
        val md = MonthDay.of(b.month, b.day)
        return if (md.isValidYear(year)) md.atYear(year) else LocalDate.of(year, 2, 28)
    }

    fun isOn(b: Birthday, date: LocalDate): Boolean = dateIn(b, date.year) == date

    /**
     * Reminders due at [now] that weren't [sent] yet: "tomorrow" from [REMIND_AT] the day before, "today" from
     * [REMIND_AT] on the day. A missed one isn't sent late: once its day is over it's dropped. On the day itself
     * only "today" goes out (never both at once).
     */
    fun due(friends: List<FriendBirthday>, now: ZonedDateTime, sent: Set<String>): List<BirthdayReminder> {
        if (now.toLocalTime() < REMIND_AT) return emptyList()
        val today = now.toLocalDate()
        val tomorrow = today.plusDays(1)
        return friends.mapNotNull { f ->
            val kind = when {
                isOn(f.date, today) -> ReminderKind.Today
                isOn(f.date, tomorrow) -> ReminderKind.Tomorrow
                else -> return@mapNotNull null
            }
            // Keyed by the birthday's own date, so a year later it reminds again.
            val day = if (kind == ReminderKind.Today) today else tomorrow
            val key = "${f.feed}:$day:${kind.name}"
            if (key in sent) null else BirthdayReminder(f.feed, f.name, kind, key)
        }.sortedBy { it.name.lowercase() }
    }

    /** Friends whose birthday is [today] (the Home banner). */
    fun today(friends: List<FriendBirthday>, today: LocalDate): List<FriendBirthday> =
        friends.filter { isOn(it.date, today) }.sortedBy { it.name.lowercase() }

    /** Sent keys worth keeping: anything older than a few days can't be due again before next year. */
    fun prune(sent: Set<String>, today: LocalDate): Set<String> = sent.filterTo(mutableSetOf()) { key ->
        val day = key.split(':').getOrNull(1)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@filterTo false
        !day.isBefore(today.minusDays(3))
    }

    /** "Maya", "Maya and Arjun", "Maya, Arjun and 2 others". */
    fun names(people: List<FriendBirthday>): String = when (people.size) {
        0 -> ""
        1 -> people[0].name
        2 -> "${people[0].name} and ${people[1].name}"
        3 -> "${people[0].name}, ${people[1].name} and ${people[2].name}"
        else -> "${people[0].name}, ${people[1].name} and ${people.size - 2} others"
    }

    /** The years since [year] on [today] (for "Turning 30" on my own birthday), if the year makes sense. */
    fun age(year: Int?, today: LocalDate): Int? = year?.let { today.year - it }?.takeIf { it in 1..130 }
}

/** What birthdays keep on the phone: my date and year, friends' birthdays for reminders, what was sent. */
interface BirthdayStore {
    var mine: MyBirthday?
    var friends: List<FriendBirthday>
    var sent: Set<String>
    /** The year confetti last played on my birthday. */
    var confettiYear: Int
    var remindersOn: Boolean
}

class MemoryBirthdayStore : BirthdayStore {
    override var mine: MyBirthday? = null
    override var friends: List<FriendBirthday> = emptyList()
    override var sent: Set<String> = emptySet()
    override var confettiYear: Int = 0
    override var remindersOn: Boolean = true
}

/** [BirthdayStore] in SharedPreferences (small, and readable by the reminder job without opening the node). */
class PrefsBirthdayStore(context: PlatformContext) : BirthdayStore {
    private val p = context.keyValues("birthdays")

    override var mine: MyBirthday?
        get() {
            val d = p.getInt("mine_day", 0)
            val m = p.getInt("mine_month", 0)
            val date = Birthday.orNull(d, m) ?: return null
            val year = p.getInt("mine_year", 0).takeIf { it > 0 }
            return MyBirthday(date, year, p.getBoolean("mine_shown", true))
        }
        set(v) {
            p.edit().apply {
                if (v == null) {
                    remove("mine_day"); remove("mine_month"); remove("mine_year"); remove("mine_shown")
                } else {
                    putInt("mine_day", v.date.day)
                    putInt("mine_month", v.date.month)
                    putInt("mine_year", v.year ?: 0)
                    putBoolean("mine_shown", v.shown)
                }
            }.apply()
        }

    override var friends: List<FriendBirthday>
        get() = p.getStringSet("friends", emptySet()).orEmpty().mapNotNull(::decode)
        set(v) {
            p.edit().putStringSet("friends", v.map(::encode).toSet()).apply()
        }

    override var sent: Set<String>
        get() = p.getStringSet("sent", emptySet()).orEmpty().toSet()
        set(v) {
            p.edit().putStringSet("sent", v).apply()
        }

    override var confettiYear: Int
        get() = p.getInt("confetti_year", 0)
        set(v) {
            p.edit().putInt("confetti_year", v).apply()
        }

    override var remindersOn: Boolean
        get() = p.getBoolean("reminders_on", true)
        set(v) {
            p.edit().putBoolean("reminders_on", v).apply()
        }

    private fun encode(f: FriendBirthday) = "${f.feed}\t${f.date.day}\t${f.date.month}\t${f.name}"

    private fun decode(s: String): FriendBirthday? {
        val parts = s.split('\t', limit = 4)
        if (parts.size != 4) return null
        val date = Birthday.orNull(parts[1].toIntOrNull() ?: 0, parts[2].toIntOrNull() ?: 0) ?: return null
        return FriendBirthday(parts[0], parts[3], date)
    }
}

/**
 * Birthdays for the app (#101): mine (kept here, shared with friends unless private), friends' (for the Home banner
 * and reminders) and the reminders themselves. Friends' birthdays are cached in [store] so the hourly reminder job
 * can run without opening the node.
 */
class BirthdayRepository(
    private val backend: HopBackend,
    val store: BirthdayStore,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val clock: () -> Long,
    private val zone: () -> java.time.ZoneId = { java.time.ZoneId.systemDefault() },
    /** Posts reminders (notifications); null in tests and demo-less contexts. */
    private val notify: ((List<BirthdayReminder>) -> Unit)? = null,
) {
    private val _mine = kotlinx.coroutines.flow.MutableStateFlow(store.mine)
    val mine: kotlinx.coroutines.flow.StateFlow<MyBirthday?> = _mine

    private val _today = kotlinx.coroutines.flow.MutableStateFlow<List<FriendBirthday>>(emptyList())
    /** Friends whose birthday is today, for the Home banner. */
    val today: kotlinx.coroutines.flow.StateFlow<List<FriendBirthday>> = _today

    private val refreshLock = kotlinx.coroutines.sync.Mutex()

    fun now(): ZonedDateTime = java.time.Instant.ofEpochMilli(clock()).atZone(zone())

    fun start() {
        scope.launch {
            kotlinx.coroutines.delay(1_500) // let the node open
            refresh()
            backend.events
                .filter { it is social.hop.data.model.HopEvent.ProfilesChanged || it is social.hop.data.model.HopEvent.TimelineChanged }
                .debounce(2_000)
                .collect { refresh() }
        }
    }

    /** Reads friends' birthdays (and squares mine with what's published), then sends any reminder that's due. */
    suspend fun refresh() = refreshLock.withLock {
        runCatching { reconcileMine() }
        val list = runCatching {
            backend.friendBirthdays().mapNotNull { (feed, date) ->
                val name = runCatching { backend.profile(feed).name }.getOrNull() ?: return@mapNotNull null
                FriendBirthday(feed, name, date)
            }
        }.getOrNull()
        if (list != null) store.friends = list
        _today.value = BirthdayRules.today(store.friends, now().toLocalDate())
        check()
    }

    /** Sends the reminders due now (once each). */
    fun check() {
        if (!store.remindersOn) return
        val now = now()
        val due = BirthdayRules.due(store.friends, now, store.sent)
        if (due.isEmpty()) return
        notify?.invoke(due)
        store.sent = BirthdayRules.prune(store.sent + due.map { it.key }, now.toLocalDate())
    }

    /**
     * Saves my birthday. Shown: friends see the day and month (sealed to them). Private: kept on this phone only
     * (anything shared before is withdrawn).
     */
    suspend fun setMine(value: MyBirthday?) {
        backend.setBirthday(value?.takeIf { it.shown }?.date)
        store.mine = value
        _mine.value = value
    }

    /** True once a year, on my birthday, the first time it's asked. */
    fun confettiDue(): Boolean {
        val mine = store.mine ?: return false
        val today = now().toLocalDate()
        if (!BirthdayRules.isOn(mine.date, today) || store.confettiYear == today.year) return false
        store.confettiYear = today.year
        return true
    }

    /** After a restore the phone knows nothing: take the published date. A shown date that never got out: publish it. */
    private suspend fun reconcileMine() {
        val me = backend.me().feed
        val published = backend.birthday(me)
        val local = store.mine
        when {
            local == null && published != null -> {
                store.mine = MyBirthday(published, null, true)
                _mine.value = store.mine
            }
            local != null && local.shown && published != local.date -> backend.setBirthday(local.date)
        }
    }
}
