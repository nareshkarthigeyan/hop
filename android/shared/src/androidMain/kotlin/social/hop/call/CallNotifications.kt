package social.hop.call

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import social.hop.MainActivity
import social.hop.shared.R
import social.hop.data.model.Profile

/** Incoming, ongoing and missed call notifications, in the platform's call style. */
class CallNotifications(private val context: Context) {

    fun incoming(call: CallUi) {
        if (!allowed()) return
        createChannels(context)
        val person = person(context, call.peer)
        val notification = NotificationCompat.Builder(context, CHANNEL_INCOMING)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(ACCENT)
            .setContentTitle(if (call.isGroup) call.groupName ?: "Group call" else call.peer.name)
            .setContentText(
                if (call.isGroup) "${call.peer.name.substringBefore(' ')} is calling the group" + if (call.video) " (video)" else ""
                else if (call.video) "Incoming video call" else "Incoming call",
            )
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            // Who is calling shows on the lock screen, as for any phone call.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            // No setSilent(true): NotificationCompat implements it with a "silent" group and
            // GROUP_ALERT_SUMMARY, and the system then suppresses the full-screen intent
            // ("FSI suppressed: suppressive group alert behavior"), so the call never rang
            // on a locked or sleeping phone. The channel itself has no sound or vibration;
            // the Ringer plays the ringtone.
            .setOnlyAlertOnce(true)
            .setFullScreenIntent(openCall(context, answer = false), true)
            .setContentIntent(openCall(context, answer = false))
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(person, action(context, CallActionReceiver.ACTION_DECLINE), openCall(context, answer = true)))
            .addPerson(person)
            .build()
        post(ID_INCOMING, notification)
    }

    fun cancelIncoming() {
        NotificationManagerCompat.from(context).cancel(ID_INCOMING)
    }

    fun missed(call: CallUi) {
        if (!allowed()) return
        createChannels(context)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, "chat/${android.net.Uri.encode(call.peer.feed)}")
        val n = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(ACCENT)
            .setContentTitle(if (call.isGroup) "Missed group call" else "Missed call")
            .setContentText(if (call.isGroup) call.groupName ?: call.peer.name else call.peer.name)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 31, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        post(call.callId.hashCode(), n)
    }

    /**
     * Someone who isn't a mutual follow tried to call: a quiet note (no sound, low priority) that
     * opens their profile, where Follow back is.
     */
    fun triedToCall(caller: Profile) {
        if (!allowed()) return
        createChannels(context)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, social.hop.ui.Routes.profile(caller.feed))
        val n = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(ACCENT)
            .setContentTitle(caller.name)
            .setContentText(CallGate.triedToCall(caller))
            .setStyle(NotificationCompat.BigTextStyle().bigText(CallGate.triedToCall(caller)))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 32, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        post(("tried-" + caller.feed).hashCode(), n)
    }

    /** Callers check [allowed] first; the permission can still be revoked in between. */
    private fun post(id: Int, notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS was revoked: nothing to show.
        }
    }

    private fun allowed(): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val CHANNEL_INCOMING = "calls"
        const val CHANNEL_ONGOING = "calls_ongoing"
        const val CHANNEL_MISSED = "calls_missed"
        const val ID_INCOMING = 41
        const val ID_ONGOING = 42
        private const val ACCENT = 0xFFFF5B2E.toInt()

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannels(
                listOf(
                    NotificationChannel(CHANNEL_INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Rings when a friend calls you"
                        setSound(null, null)
                        enableVibration(false)
                    },
                    NotificationChannel(CHANNEL_ONGOING, "Calls in progress", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Shown while you're on a call"
                        setShowBadge(false)
                    },
                    NotificationChannel(CHANNEL_MISSED, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Calls you didn't pick up"
                    },
                ),
            )
        }

        fun person(context: Context, p: Profile): Person {
            val icon = p.avatarImage?.let { bytes -> runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }?.let { IconCompat.createWithBitmap(it) }
            return Person.Builder().setName(p.name).setKey(p.feed).setImportant(true).apply { icon?.let(::setIcon) }.build()
        }

        fun openCall(context: Context, answer: Boolean): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_CALL, if (answer) MainActivity.CALL_ANSWER else MainActivity.CALL_SHOW)
            return PendingIntent.getActivity(context, if (answer) 21 else 20, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        fun action(context: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(context, action.hashCode(), Intent(context, CallActionReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
