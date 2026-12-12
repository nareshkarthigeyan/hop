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
import social.hop.data.model.ChatIds
import social.hop.ui.Routes

/**
 * chat lane (#104): "Maya played. Your move", one per game, opening the chat at the game.
 * #124: pings fold into the same notification, counting up ("Maya pinged you 3 times").
 */
object GameNotifications {
    fun id(cardId: String): Int = "game:$cardId".hashCode()

    /** Pings shown per game (card id, or "chat:<id>" for 0.9 text pings) since its notification was last replaced. */
    private val pings = HashMap<String, Int>()

    /** "Maya pinged you", "Maya pinged you 3 times", "Maya asked for a player 2 times". */
    fun pingTitle(name: String, count: Int, anyone: Boolean): String =
        (if (anyone) "$name asked for a player" else "$name pinged you") + if (count > 1) " $count times" else ""

    /** Counts a ping on [key] and returns how many are folded into its notification now. */
    fun countPing(key: String): Int = synchronized(pings) { (pings[key] ?: 0).plus(1).also { pings[key] = it } }

    /** A ping on a game: the game's one notification, updated. [cardId] null: a 0.9 text ping in [chat]. */
    fun showPing(context: Context, chat: String, cardId: String?, name: String, game: String?, ts: Long, anyone: Boolean) {
        val key = cardId ?: "chat:$chat"
        val n = countPing(key)
        post(context, chat, key, cardId, pingTitle(name, n, anyone), game ?: "Your move", ts)
    }

    fun show(context: Context, chat: String, cardId: String, name: String, game: String, ts: Long) {
        synchronized(pings) { pings.remove(cardId) }
        post(context, chat, cardId, cardId, "$name played. Your move", game, ts)
    }

    private fun post(context: Context, chat: String, key: String, cardId: String?, title: String, text: String, ts: Long) {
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
            .apply { if (cardId != null) putExtra(Reminders.EXTRA_JUMP_MESSAGE, cardId) }
        val pending = PendingIntent.getActivity(context, id(key), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, HopNotifier.messagesChannel(context))
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
            .setContentTitle(title)
            .setContentText(text)
            .setWhen(ts)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id(key), n) }
    }

    fun cancel(context: Context, cardId: String) {
        synchronized(pings) { pings.remove(cardId) }
        runCatching { NotificationManagerCompat.from(context).cancel(id(cardId)) }
    }
}
