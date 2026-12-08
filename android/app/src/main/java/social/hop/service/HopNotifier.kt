package social.hop.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.MainActivity
import social.hop.R
import social.hop.data.model.HopEvent
import social.hop.data.model.NotificationKind

/** System notifications for DMs, replies and mentions while Hop is in the background. */
class HopNotifier(private val context: Context, private val container: AppContainer) {

    private val shown = HashSet<String>()
    private val shownMessages = HashMap<String, Long>()
    private val shownGroups = HashMap<String, Long>() // growth

    fun start() {
        createChannels(context)
        container.scope.launch {
            container.backend.events.collect { event ->
                if (container.sync?.appInForeground == true) return@collect
                runCatching {
                    when (event) {
                        is HopEvent.NotificationsChanged, HopEvent.TimelineChanged -> notifyActivity()
                        is HopEvent.MessagesChanged -> notifyMessages(event.withFeed)
                        is HopEvent.GroupsChanged -> notifyGroup(event.groupId) // growth
                        else -> Unit
                    }
                }
            }
        }
    }

    private suspend fun notifyActivity() {
        if (!container.session.opened) return
        val fresh = container.backend.notifications(20).filter {
            !it.read && it.kind in setOf(NotificationKind.Reply, NotificationKind.Mention, NotificationKind.Quote) && shown.add(it.id)
        }
        for (n in fresh) {
            val verb = when (n.kind) {
                NotificationKind.Reply -> "replied"
                NotificationKind.Mention -> "mentioned you"
                else -> "quoted you"
            }
            post(
                id = n.id.hashCode(),
                channel = CHANNEL_REPLIES,
                title = "${n.actor.name} $verb",
                text = n.post?.text ?: "",
                route = n.post?.let { "thread/${android.net.Uri.encode(it.id)}" } ?: "notifications",
            )
        }
    }

    // growth: DMs and group messages are MessagingStyle notifications with Reply and Mark read.
    private suspend fun notifyMessages(feed: String) {
        if (!container.session.opened) return
        if (container.chatPrefs.isMuted(feed)) return // chat: muted chats stay silent
        // chat: 0.4 previews also cover photos, voice notes and shared posts.
        val preview = runCatching { container.backend.chatPreviews() }.getOrDefault(emptyList()).firstOrNull { it.chat == feed }
        val convo = container.backend.conversations().firstOrNull { it.peer.feed == feed }
        val unread = preview?.unread ?: convo?.unread ?: return
        val lastTs = preview?.lastTs ?: convo?.lastTs ?: return
        val text = preview?.lastText ?: convo?.lastText ?: return
        if (unread == 0 || shownMessages[feed] == lastTs) return
        shownMessages[feed] = lastTs
        val title = convo?.peer?.name ?: container.backend.profile(feed).name
        MessageNotifications.showIncoming(context, ChatThread(group = false, target = feed, title = title), text, lastTs)
    }

    private suspend fun notifyGroup(groupId: String) { // growth
        if (!container.session.opened) return
        if (container.chatPrefs.isMuted(groupId)) return // chat: muted chats stay silent
        val group = container.backend.groups().firstOrNull { it.id == groupId } ?: return
        val text = group.lastText ?: return
        val ts = group.lastTs ?: return
        if (!group.iAmMember || group.unread == 0 || shownGroups[groupId] == ts) return
        shownGroups[groupId] = ts
        MessageNotifications.showIncoming(context, ChatThread(group = true, target = groupId, title = group.name), text, ts)
    }

    private fun post(id: Int, channel: String, title: String, text: String, route: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_ROUTE, route)
        val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(0xFFFF5B2E.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(if (channel == CHANNEL_MESSAGES) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_SOCIAL)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_REPLIES = "replies"
        const val CHANNEL_SYNC = "sync"

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannels(
                listOf(
                    NotificationChannel(CHANNEL_MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH)
                        .apply { description = context.getString(R.string.channel_messages_desc) },
                    NotificationChannel(CHANNEL_REPLIES, context.getString(R.string.channel_replies), NotificationManager.IMPORTANCE_DEFAULT)
                        .apply { description = context.getString(R.string.channel_replies_desc) },
                    NotificationChannel(CHANNEL_SYNC, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN)
                        .apply { description = context.getString(R.string.channel_sync_desc); setShowBadge(false) },
                ),
            )
        }
    }
}
