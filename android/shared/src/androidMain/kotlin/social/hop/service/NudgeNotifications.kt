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
import social.hop.shared.R
import social.hop.data.NudgeRules
import social.hop.ui.Routes

/**
 * 0.6: "Aria nudged you 👋", with a "Nudge back" action that [MessageActionReceiver] handles
 * without opening the app. One notification per friend; a newer nudge replaces it.
 * chat lane (#99): its own "Nudges" channel (no channel buzz: [NudgeCenter.buzz] plays the
 * kind's pattern), the kind's emoji and line, and the war count.
 */
object NudgeNotifications {
    const val ACTION_NUDGE_BACK = "social.hop.nudge.BACK"
    private const val EXTRA_FEED = "social.hop.nudge.feed"
    private const val EXTRA_NAME = "social.hop.nudge.name"
    private const val EXTRA_KIND = "social.hop.nudge.kind"
    const val CHANNEL = "nudges"

    fun kindOf(intent: Intent): social.hop.data.NudgeKind = social.hop.data.NudgeKind.of(intent.getStringExtra(EXTRA_KIND))

    /** The "Nudges" channel: high importance, the app's sound, no channel vibration. */
    fun channel(context: Context): String {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(CHANNEL, "Nudges", android.app.NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "When a friend nudges you"
                        enableVibration(false)
                    },
                )
            }
        }
        return CHANNEL
    }

    fun id(feed: String): Int = "nudge:$feed".hashCode()

    fun feedOf(intent: Intent): String? = intent.getStringExtra(EXTRA_FEED)
    fun nameOf(intent: Intent): String = intent.getStringExtra(EXTRA_NAME) ?: "them"

    fun show(context: Context, feed: String, name: String, ts: Long, kind: social.hop.data.NudgeKind = social.hop.data.NudgeKind.POKE, war: Int = 0) =
        post(
            context, feed, name,
            if (kind == social.hop.data.NudgeKind.POKE) NudgeRules.notificationTitle(name) else "${kind.theirLine(name)} ${kind.emoji}",
            if (war >= 2) social.hop.data.NudgeWar.label(war) + " · your move" else "Tap to say hi, or nudge back.",
            ts, withAction = true, kind = kind,
        )

    /** After "Nudge back": a quiet line saying how it went, replacing the alert. */
    fun showResult(context: Context, feed: String, name: String, text: String, ts: Long) =
        post(context, feed, name, NudgeRules.notificationTitle(name), text, ts, withAction = false, alert = false)

    fun cancel(context: Context, feed: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(id(feed)) }
    }

    private fun post(
        context: Context,
        feed: String,
        name: String,
        title: String,
        text: String,
        ts: Long,
        withAction: Boolean,
        alert: Boolean = true,
        kind: social.hop.data.NudgeKind = social.hop.data.NudgeKind.POKE,
    ) {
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
        val b = NotificationCompat.Builder(context, channel(context))
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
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
                .putExtra(EXTRA_KIND, kind.id)
            val pending = PendingIntent.getBroadcast(context, id * 31 + 3, back, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(NotificationCompat.Action.Builder(R.drawable.ic_stat_hop, "Nudge back", pending).setShowsUserInterface(false).build())
        }
        runCatching { NotificationManagerCompat.from(context).notify(id, b.build()) }
    }
}
