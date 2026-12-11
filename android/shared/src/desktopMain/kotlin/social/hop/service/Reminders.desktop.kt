package social.hop.service

import java.util.Timer
import java.util.TimerTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import social.hop.data.Reminder
import social.hop.data.ReminderBook
import social.hop.platform.DesktopToasts
import social.hop.platform.PlatformContext
import social.hop.platform.keyValues

/** Reminders kept in this computer's settings; they ring (as a note in the window) while Hop is open. */
actual class Reminders private constructor(context: PlatformContext) {
    private val prefs = context.keyValues("hop_reminders")
    private val _book = MutableStateFlow(ReminderBook.fromJson(prefs.getString(KEY, null)))
    actual val book: StateFlow<ReminderBook> = _book.asStateFlow()
    private val timer = Timer("hop-reminders", true)
    private val tasks = HashMap<String, TimerTask>()

    init {
        _book.value.all.forEach(::schedule)
    }

    @Synchronized
    private fun save(next: ReminderBook) {
        _book.value = next
        prefs.edit().putString(KEY, next.toJson()).apply()
    }

    @Synchronized
    actual fun add(r: Reminder) {
        _book.value.forMessage(r.chat, r.messageId)?.let { tasks.remove(it.id)?.cancel() }
        save(_book.value.add(r))
        schedule(r)
    }

    @Synchronized
    actual fun cancel(id: String) {
        tasks.remove(id)?.cancel()
        save(_book.value.cancel(id))
    }

    actual fun exactAllowed(): Boolean = true

    private fun schedule(r: Reminder) {
        val task = object : TimerTask() {
            override fun run() {
                DesktopToasts.show((if (r.countdown) "Today 🎉 " else "Reminder: ") + r.line)
                cancel(r.id)
            }
        }
        tasks[r.id] = task
        timer.schedule(task, (r.at - System.currentTimeMillis()).coerceAtLeast(0))
    }

    actual companion object {
        private const val KEY = "reminders"

        @Volatile private var instance: Reminders? = null

        actual fun get(context: PlatformContext): Reminders =
            instance ?: synchronized(this) { instance ?: Reminders(context).also { instance = it } }
    }
}
