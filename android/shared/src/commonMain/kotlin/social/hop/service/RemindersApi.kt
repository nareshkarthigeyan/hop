package social.hop.service

import kotlinx.coroutines.flow.StateFlow
import social.hop.data.Reminder
import social.hop.data.ReminderBook
import social.hop.platform.PlatformContext

/**
 * chat (#113): message reminders on this device (Android: alarms and notifications; desktop:
 * while the app runs).
 */
expect class Reminders {
    val book: StateFlow<ReminderBook>

    fun add(r: Reminder)

    fun cancel(id: String)

    /** Reminders ring on the minute (Android 12+ asks the user for exact alarms). */
    fun exactAllowed(): Boolean

    companion object {
        fun get(context: PlatformContext): Reminders
    }
}
