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
import social.hop.data.model.ChatIds
import social.hop.ui.Routes

/** chat lane (#104): "Maya played. Your move", one per game, opening the chat at the game. */
object GameNotifications {
    fun id(cardId: String): Int = "game:$cardId".hashCode()

    fun show(context: Context, chat: String, cardId: String, name: String, game: String, ts: Long) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val route = if (ChatIds.isGroup(chat)) Routes.group(chat) else Routes.chat(chat)
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, route)
            .putExtra(Reminders.EXTRA_JUMP_CHAT, chat)
            .putExtra(Reminders.EXTRA_JUMP_MESSAGE, cardId)
        val pending = PendingIntent.getActivity(context, id(cardId), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, HopNotifier.messagesChannel(context))
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(0xFFFF5B2E.toInt())
            .setContentTitle("$name played. Your move")
            .setContentText(game)
            .setWhen(ts)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id(cardId), n) }
    }

    fun cancel(context: Context, cardId: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(id(cardId)) }
    }
}
