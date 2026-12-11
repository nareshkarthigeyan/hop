package social.hop.jam

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import social.hop.AppContainer
import social.hop.MainActivity
import social.hop.shared.R
import social.hop.data.model.ChatIds
import social.hop.data.model.HopEvent
import social.hop.service.ChatThread
import social.hop.service.HopNotifier

/**
 * "Aria started a Jam · Join", like a call: it takes the place of that chat's message
 * notification, and Join opens the chat and joins the room.
 */
object JamNotifications {
    private const val EXTRA_CHAT = "social.hop.jam.chat"
    private const val EXTRA_MESSAGE = "social.hop.jam.message"

    /** The core's inbox summary of an invite ("Started a Jam: …"): the Jam notification covers it. */
    fun isInviteSummary(text: String?): Boolean = text?.startsWith("Started a Jam") == true

    fun show(context: Context, e: HopEvent.JamInvited, chatTitle: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val group = ChatIds.isGroup(e.chat)
        val thread = ChatThread(group, e.chat, chatTitle)
        fun intent(join: Boolean) = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, thread.route)
            .apply { if (join) putExtra(EXTRA_CHAT, e.chat).putExtra(EXTRA_MESSAGE, e.messageId) }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, thread.notificationId * 31 + 7, intent(false), flags)
        val join = PendingIntent.getActivity(context, thread.notificationId * 31 + 8, intent(true), flags)
        val who = e.from.name
        val title = if (group) "$who started a Jam in $chatTitle" else "$who started a Jam"
        val n = NotificationCompat.Builder(context, HopNotifier.messagesChannel(context))
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
            .setContentTitle(title)
            .setContentText("${e.title} · Join to listen together")
            .setAutoCancel(true)
            .setTimeoutAfter(JamManager.RING_MS * 10)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, "Join", join)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(thread.notificationId, n) }
    }

    /** From MainActivity: a tap on "Join". */
    fun handle(intent: Intent?, container: AppContainer) {
        val chat = intent?.getStringExtra(EXTRA_CHAT) ?: return
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: return
        intent.removeExtra(EXTRA_CHAT)
        intent.removeExtra(EXTRA_MESSAGE)
        container.context?.let { runCatching { NotificationManagerCompat.from(it).cancel(ChatThread(ChatIds.isGroup(chat), chat, "").notificationId) } }
        container.jam.join(chat, message)
    }
}
