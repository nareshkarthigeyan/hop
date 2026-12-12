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
import social.hop.ui.Routes

/**
 * profile (#68): "Ama wants to join Sunday ride", for the group's admins. Tapping it opens the group's invite page,
 * where the request waits. One notification per group; a newer request replaces it.
 */
object GroupJoinNotifications {
    fun title(name: String, group: String): String = "$name wants to join $group"

    fun show(context: Context, groupId: String, title: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val id = "join:$groupId".hashCode()
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, Routes.groupInvite(groupId))
        val content = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, HopNotifier.messagesChannel(context))
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
            .setContentTitle(title)
            .setContentText("Tap to let them in or decline.")
            .setAutoCancel(true)
            .setContentIntent(content)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, n) }
    }
}
