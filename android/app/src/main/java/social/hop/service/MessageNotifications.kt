package social.hop.service

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import social.hop.MainActivity
import social.hop.R
import social.hop.ui.Routes

/** A chat a message notification belongs to: a one-to-one conversation or a group. */
data class ChatThread(val group: Boolean, val target: String, val title: String) {
    /** Stable per chat, so new messages update the same notification. */
    val notificationId: Int get() = (if (group) "group:$target" else target).hashCode()
    val route: String get() = if (group) Routes.group(target) else Routes.chat(target)

    fun put(intent: Intent): Intent = intent
        .putExtra(EXTRA_GROUP, group)
        .putExtra(EXTRA_TARGET, target)
        .putExtra(EXTRA_TITLE, title)

    companion object {
        private const val EXTRA_GROUP = "social.hop.thread.group"
        private const val EXTRA_TARGET = "social.hop.thread.target"
        private const val EXTRA_TITLE = "social.hop.thread.title"

        fun from(intent: Intent): ChatThread? {
            val target = intent.getStringExtra(EXTRA_TARGET) ?: return null
            return ChatThread(intent.getBooleanExtra(EXTRA_GROUP, false), target, intent.getStringExtra(EXTRA_TITLE) ?: "Hop")
        }
    }
}

/**
 * Message notifications (DMs and groups) in MessagingStyle, with a "Reply"
 * action (RemoteInput, handled by [MessageActionReceiver] even when the app
 * process was killed) and "Mark read". Each update re-reads the conversation
 * already on screen, so a reply shows under the messages it answers.
 */
object MessageNotifications {
    const val ACTION_REPLY = "social.hop.message.REPLY"
    const val ACTION_MARK_READ = "social.hop.message.MARK_READ"
    const val KEY_REPLY = "social.hop.message.reply_text"

    /** Messages kept in one notification. */
    private const val MAX_MESSAGES = 8

    /** A new message from someone else. */
    fun showIncoming(context: Context, thread: ChatThread, text: String, ts: Long) {
        val sender = Person.Builder().setName(thread.title).setKey(thread.target).build()
        post(context, thread, NotificationCompat.MessagingStyle.Message(text, ts, sender), alert = true)
    }

    /** The reply just sent from the notification. */
    fun showReply(context: Context, thread: ChatThread, text: String, ts: Long) {
        post(context, thread, NotificationCompat.MessagingStyle.Message(text, ts, null as Person?), alert = false)
    }

    /** A reply that couldn't be sent: say so in the conversation, keep the actions to retry. */
    fun showReplyFailed(context: Context, thread: ChatThread, text: String, reason: String, ts: Long) {
        post(context, thread, NotificationCompat.MessagingStyle.Message("Not sent: $text ($reason)", ts, null as Person?), alert = false)
    }

    fun cancel(context: Context, thread: ChatThread) {
        runCatching { NotificationManagerCompat.from(context).cancel(thread.notificationId) }
    }

    private fun me(): Person = Person.Builder().setName("You").setKey("me").build()

    /** The conversation currently shown for [thread], if its notification is still up. */
    private fun existingStyle(context: Context, thread: ChatThread): NotificationCompat.MessagingStyle? {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return null
        val active = runCatching { nm.activeNotifications.firstOrNull { it.id == thread.notificationId } }.getOrNull() ?: return null
        return NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(active.notification)
    }

    private fun post(context: Context, thread: ChatThread, message: NotificationCompat.MessagingStyle.Message, alert: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val previous = existingStyle(context, thread)?.messages.orEmpty()
        val style = NotificationCompat.MessagingStyle(me()).setConversationTitle(if (thread.group) thread.title else null)
        (previous + message).takeLast(MAX_MESSAGES).forEach { style.addMessage(it) }

        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, thread.route)
        val contentIntent = PendingIntent.getActivity(
            context,
            thread.notificationId,
            open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, HopNotifier.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(0xFFFF5B2E.toInt())
            .setStyle(style)
            .setContentTitle(thread.title)
            .setContentText(message.text)
            .setWhen(message.timestamp)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addAction(replyAction(context, thread))
            .addAction(markReadAction(context, thread))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(thread.notificationId, notification) }
    }

    private fun actionIntent(context: Context, thread: ChatThread, action: String): Intent =
        thread.put(Intent(context, MessageActionReceiver::class.java).setAction(action))

    private fun replyAction(context: Context, thread: ChatThread): NotificationCompat.Action {
        val input = RemoteInput.Builder(KEY_REPLY).setLabel(if (thread.group) "Message ${thread.title}" else "Reply to ${thread.title}").build()
        // RemoteInput fills the intent in, so this one must be mutable (API 31+ requires saying so).
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(
            context,
            thread.notificationId * 31 + 1,
            actionIntent(context, thread, ACTION_REPLY),
            mutable or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Action.Builder(R.drawable.ic_stat_hop, "Reply", pending)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(true)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    private fun markReadAction(context: Context, thread: ChatThread): NotificationCompat.Action {
        val pending = PendingIntent.getBroadcast(
            context,
            thread.notificationId * 31 + 2,
            actionIntent(context, thread, ACTION_MARK_READ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Action.Builder(R.drawable.ic_stat_hop, "Mark read", pending)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }
}
