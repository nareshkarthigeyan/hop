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
import social.hop.MainActivity
import social.hop.R
import social.hop.data.NudgeRules
import social.hop.ui.Routes

/**
 * 0.6: "Aria nudged you 👋", with a "Nudge back" action that [MessageActionReceiver] handles
 * without opening the app. One notification per friend; a newer nudge replaces it.
 */
object NudgeNotifications {
    const val ACTION_NUDGE_BACK = "social.hop.nudge.BACK"
    private const val EXTRA_FEED = "social.hop.nudge.feed"
    private const val EXTRA_NAME = "social.hop.nudge.name"

    fun id(feed: String): Int = "nudge:$feed".hashCode()

    fun feedOf(intent: Intent): String? = intent.getStringExtra(EXTRA_FEED)
    fun nameOf(intent: Intent): String = intent.getStringExtra(EXTRA_NAME) ?: "them"

    fun show(context: Context, feed: String, name: String, ts: Long) =
        post(context, feed, name, NudgeRules.notificationTitle(name), "Tap to say hi, or nudge back.", ts, withAction = true)

    /** After "Nudge back": a quiet line saying how it went, replacing the alert. */
    fun showResult(context: Context, feed: String, name: String, text: String, ts: Long) =
        post(context, feed, name, NudgeRules.notificationTitle(name), text, ts, withAction = false, alert = false)

    fun cancel(context: Context, feed: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(id(feed)) }
    }

    private fun post(context: Context, feed: String, name: String, title: String, text: String, ts: Long, withAction: Boolean, alert: Boolean = true) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val id = id(feed)
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, Routes.chat(feed))
        val content = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(context, HopNotifier.messagesChannel(context))
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(0xFFFF5B2E.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setWhen(ts)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            .setContentIntent(content)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
        if (withAction) {
            val back = Intent(context, MessageActionReceiver::class.java)
                .setAction(ACTION_NUDGE_BACK)
                .putExtra(EXTRA_FEED, feed)
                .putExtra(EXTRA_NAME, name)
            val pending = PendingIntent.getBroadcast(context, id * 31 + 3, back, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(NotificationCompat.Action.Builder(R.drawable.ic_stat_hop, "Nudge back", pending).setShowsUserInterface(false).build())
        }
        runCatching { NotificationManagerCompat.from(context).notify(id, b.build()) }
    }
}
