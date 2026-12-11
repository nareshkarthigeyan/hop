package social.hop.service

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import social.hop.MainActivity
import social.hop.shared.R
import social.hop.data.Reminder
import social.hop.data.ReminderBook
import social.hop.data.model.ChatIds
import social.hop.ui.Routes

/**
 * chat (#113): message reminders on this phone. Kept in shared preferences (read synchronously
 * by the alarm receiver), each scheduled with AlarmManager: exact when the user allows exact
 * alarms, otherwise an inexact alarm that Android may delay a little. Alarms don't survive a
 * restart, so [ReminderReceiver] schedules them again after boot and after an update.
 */
actual class Reminders private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("hop_reminders", Context.MODE_PRIVATE)
    private val _book = MutableStateFlow(ReminderBook.fromJson(prefs.getString(KEY, null)))
    actual val book: StateFlow<ReminderBook> = _book.asStateFlow()

    @Synchronized
    private fun save(next: ReminderBook) {
        _book.value = next
        prefs.edit().putString(KEY, next.toJson()).apply()
    }

    @Synchronized
    actual fun add(r: Reminder) {
        _book.value.forMessage(r.chat, r.messageId)?.let { unschedule(it.id) }
        save(_book.value.add(r))
        schedule(r)
    }

    @Synchronized
    actual fun cancel(id: String) {
        unschedule(id)
        save(_book.value.cancel(id))
    }

    /** Posts what's due (a missed alarm included) and schedules the rest again. */
    @Synchronized
    fun catchUp(now: Long = System.currentTimeMillis()) {
        val b = _book.value
        b.due(now).forEach(::notify)
        val left = ReminderBook(b.upcoming(now))
        if (left != b) save(left)
        left.all.forEach(::schedule)
    }

    /** The alarm for [id] went off. */
    @Synchronized
    fun fire(id: String, now: Long = System.currentTimeMillis()) {
        val r = _book.value.all.firstOrNull { it.id == id } ?: return
        if (r.at > now + 60_000L) { schedule(r); return } // early (a changed clock): wait
        notify(r)
        save(_book.value.cancel(id))
    }

    /** Exact alarms need the user's say on Android 12+. */
    actual fun exactAllowed(): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    private fun alarmIntent(id: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun schedule(r: Reminder) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(r.id)
        runCatching {
            if (exactAllowed()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
        }.onFailure { runCatching { am.set(AlarmManager.RTC_WAKEUP, r.at, pi) } }
    }

    private fun unschedule(id: String) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(alarmIntent(id)) }
    }

    private fun notify(r: Reminder) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        createChannel(context)
        val route = if (ChatIds.isGroup(r.chat)) Routes.group(r.chat) else Routes.chat(r.chat)
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, route)
            .putExtra(EXTRA_JUMP_CHAT, r.chat)
            .putExtra(EXTRA_JUMP_MESSAGE, r.messageId)
        val pending = PendingIntent.getActivity(context, r.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
            .setContentTitle(if (r.countdown) "Today 🎉" else "Reminder")
            .setContentText(r.line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(r.line))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setWhen(r.at)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_BASE + (r.id.hashCode() and 0xffff), n) }
    }

    actual companion object {
        private const val KEY = "reminders"
        const val CHANNEL = "reminders"
        const val ACTION_FIRE = "social.hop.REMINDER"
        const val EXTRA_ID = "reminder"
        /** On the notification's intent: the chat and message to bring into view. */
        const val EXTRA_JUMP_CHAT = "jump_chat"
        const val EXTRA_JUMP_MESSAGE = "jump_message"
        private const val NOTIFY_BASE = 0x5200000

        @Volatile private var instance: Reminders? = null

        actual fun get(context: Context): Reminders =
            instance ?: synchronized(this) { instance ?: Reminders(context.applicationContext).also { instance = it } }

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Messages you asked Hop to remind you about"
                },
            )
        }
    }
}

/** Rings a reminder, and puts the alarms back after a restart or an update. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val r = Reminders.get(context)
        when (intent.action) {
            Reminders.ACTION_FIRE -> intent.getStringExtra(Reminders.EXTRA_ID)?.let { r.fire(it) }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> r.catchUp()
        }
    }
}
