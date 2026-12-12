package social.hop.service

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import social.hop.MainActivity
import social.hop.shared.R
import social.hop.data.BirthdayReminder
import social.hop.data.BirthdayRules
import social.hop.data.PrefsBirthdayStore
import social.hop.ui.Routes

/**
 * profile: birthday reminders (#101) while Hop isn't open. Hourly, from the birthdays the app last read (no node,
 * no network): "Maya's birthday is tomorrow 🎂" from 9:00 the day before, "It's Maya's birthday today 🎂" from 9:00
 * on the day. Each goes out once.
 */
class BirthdayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = PrefsBirthdayStore(applicationContext)
        if (!store.remindersOn) return Result.success()
        val now = java.time.ZonedDateTime.now()
        val due = BirthdayRules.due(store.friends, now, store.sent)
        if (due.isNotEmpty()) {
            BirthdayNotifications.show(applicationContext, due)
            store.sent = BirthdayRules.prune(store.sent + due.map { it.key }, now.toLocalDate())
        }
        return Result.success()
    }

    companion object {
        const val NAME = "hop-birthdays"

        fun schedule(context: Context) {
            runCatching {
                val work = PeriodicWorkRequestBuilder<BirthdayWorker>(1, TimeUnit.HOURS).build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, work)
            }
        }
    }
}

object BirthdayNotifications {
    fun id(feed: String): Int = "birthday:$feed".hashCode()

    /** One notification per friend; tapping it opens a chat with them. */
    fun show(context: Context, reminders: List<BirthdayReminder>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        for (r in reminders) {
            val id = id(r.feed)
            val open = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, Routes.chat(r.feed))
            val content = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, HopNotifier.messagesChannel(context))
                .setSmallIcon(R.drawable.ic_stat_hop)
                .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
                .setContentTitle(r.title)
                .setContentText(r.text)
                .setAutoCancel(true)
                .setContentIntent(content)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(id, n) }
        }
    }
}
