package social.hop.service

import social.hop.platform.sync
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
import social.hop.shared.R
import social.hop.data.model.HopEvent
import social.hop.data.model.NotificationKind

/** System notifications for DMs, replies and mentions while Hop is in the background. */
class HopNotifier(private val context: Context, private val container: AppContainer) {

    /**
     * Kept on disk, so a restart or an app update never re-alerts what was already shown,
     * and notifications still up can be cleared later.
     */
    private val saved = context.getSharedPreferences("notifier", Context.MODE_PRIVATE)
    private val shown = LinkedHashSet<String>(saved.getStringSet("shown", emptySet()).orEmpty())
    /** Reply/mention/quote notifications still up: post id → notification id. */
    private val activityUp = HashMap<String, Int>().apply {
        saved.getStringSet("up", emptySet()).orEmpty().forEach { e ->
            val cut = e.lastIndexOf('=')
            if (cut > 0) e.substring(cut + 1).toIntOrNull()?.let { put(e.substring(0, cut), it) }
        }
    }

    private fun persist() {
        while (shown.size > 400) shown.remove(shown.first())
        saved.edit()
            .putStringSet("shown", HashSet(shown))
            .putStringSet("up", activityUp.map { (k, v) -> "$k=$v" }.toSet())
            .apply()
    }
    private val shownMessages = HashMap<String, Long>()
    private val shownGroups = HashMap<String, Long>() // growth

    fun start() {
        createChannels(context)
        container.scope.launch { runCatching { container.viewOnce.sweep() } } // chat lane (#121): 14-day expiry
        // chat lane (#99): nudge kinds, on their own collector so a nudge can wait for its kind (#124).
        container.nudges.listen(container.scope, container.backend.events)
        container.scope.launch {
            container.backend.events.collect { event ->
                // Clearing runs in the foreground too: replying in the app takes the notification away.
                runCatching { clearAnswered(event) }
                runCatching { container.viewOnce.onEvent(event) } // chat lane (#121): view-once keys and receipts
                runCatching { countdownArrived(event) } // chat lane (#103)
                if (event is HopEvent.ChatApp && event.kind == social.hop.data.model.ChatAppKind.GAME_MOVE && container.sync?.appInForeground != true) {
                    runCatching { yourMove(event) } // chat lane (#104)
                }
                if (event is HopEvent.Nudged) {
                    // Off this loop: it waits briefly for the nudge's kind, which comes as the next event.
                    container.scope.launch { runCatching { onNudged(event) } }
                    return@collect
                }
                if (event is HopEvent.GroupJoinRequested) { // profile (#68)
                    runCatching { onJoinRequested(event) }
                    return@collect
                }
                if (container.sync?.appInForeground == true) return@collect
                runCatching {
                    when (event) {
                        is HopEvent.NotificationsChanged, HopEvent.TimelineChanged -> notifyActivity()
                        is HopEvent.MessagesChanged -> notifyMessages(event.withFeed)
                        is HopEvent.GroupsChanged -> notifyGroup(event.groupId) // growth
                        is HopEvent.JamInvited -> notifyJam(event) // jam
                        else -> Unit
                    }
                }
            }
        }
    }

    private suspend fun notifyActivity() {
        if (!container.session.opened) return
        if (!saved.contains("shown")) {
            // First run with a saved list: what's already there was seen before; don't re-alert it.
            container.backend.notifications(50).forEach { shown.add(it.id) }
            persist()
            return
        }
        val fresh = container.backend.notifications(20).filter {
            !it.read && it.kind in setOf(NotificationKind.Reply, NotificationKind.Mention, NotificationKind.Quote) && shown.add(it.id)
        }
        if (fresh.isNotEmpty()) persist()
        for (n in fresh) {
            val verb = when (n.kind) {
                NotificationKind.Reply -> "replied"
                NotificationKind.Mention -> "mentioned you"
                else -> "quoted you"
            }
            val postId = n.post?.id
            val id = (postId ?: n.id).hashCode()
            if (postId != null) activityUp[postId] = id
            post(
                id = id,
                channel = repliesChannel(context),
                title = "${n.actor.name} $verb",
                text = n.post?.text ?: "",
                route = n.post?.let { "thread/${android.net.Uri.encode(it.id)}" } ?: "notifications",
            )
            persist()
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
        if (social.hop.jam.JamNotifications.isInviteSummary(text)) return // jam: its own notification
        shownMessages[feed] = lastTs
        val title = convo?.peer?.name ?: container.backend.profile(feed).name
        // #124: a 0.9 friend's "Your move 🎮" folds into one counting alert, not a line each.
        if (cardLine(text) == social.hop.ui.messages.GameNotices.LEGACY_PING) {
            GameNotifications.showPing(context, feed, null, title, null, lastTs, anyone = false)
            return
        }
        MessageNotifications.showIncoming(context, ChatThread(group = false, target = feed, title = title), cardLine(text), lastTs)
    }

    /**
     * 0.6: a friend nudged me. At most one alert per friend per hour (the nudge still shows in
     * the chat); muted chats stay silent. In the foreground it's a toast, not a notification.
     */
    /** chat lane (#104): a move that makes it my turn (its sender says whose turn is next; the game checks). */
    private suspend fun yourMove(e: HopEvent.ChatApp) {
        if (!container.session.opened || container.chatPrefs.isMuted(e.chat)) return
        val m = runCatching { org.json.JSONObject(e.data) }.getOrNull() ?: return
        val me = container.backend.me().feed
        // #124: someone left; whatever this game's alert said is stale now.
        if (social.hop.data.GameRecords.isLeave(m) || m.optBoolean("resign")) {
            GameNotifications.cancel(context, e.target)
            return
        }
        val ping = social.hop.data.GameRecords.isPing(m)
        val anyone = ping && m.optString("next") == social.hop.data.GameRecords.ANYONE && e.fromFeed != me
        if (m.optString("next") != me && !anyone) return
        val game = social.hop.data.GameType.of(m.optString("g"))?.title ?: return
        val name = runCatching { container.backend.profile(e.fromFeed).name }.getOrDefault("Someone")
        if (ping) {
            GameNotifications.showPing(context, e.chat, e.target, name, game, container.clock(), anyone)
        } else {
            GameNotifications.show(context, e.chat, e.target, name, game, container.clock())
        }
    }

    /** chat lane: a card's text reads as its first line (the rest is for older apps). */
    private fun cardLine(text: String): String = text.substringBefore("\nUpdate Hop")

    /** chat lane (#103): someone started a countdown: set its "Today! 🎉" alert. */
    private fun countdownArrived(event: HopEvent) {
        if (event !is HopEvent.ChatApp || event.kind != social.hop.data.model.ChatAppKind.COUNTDOWN) return
        val rec = social.hop.data.model.ChatApp(event.fromFeed, false, 0, 0, event.kind, event.data)
        val cd = social.hop.data.Countdowns.resolve(event.fromFeed, listOf(rec)) ?: return
        social.hop.ui.messages.syncCountdownAlerts(context, event.chat, listOf(event.target to cd), container.clock())
    }

    private suspend fun onNudged(event: HopEvent.Nudged) {
        if (!container.session.opened) return
        if (container.chatPrefs.isMuted(event.fromFeed)) return
        val prefs = container.friendPrefs
        val now = container.clock()
        if (now - event.ts > social.hop.data.NudgeRules.INTERVAL_MS) return // an old one, only now arrived
        val name = runCatching { container.backend.profile(event.fromFeed).name }.getOrDefault("A friend")
        // chat lane (#99): its kind and the nudge war; in front, the pop-up (every nudge, so wars
        // flow); behind, one alert an hour, or every reply in a war.
        val nudge = container.nudges.received(event.fromFeed, event.ts, name)
        if (container.sync?.appInForeground == true) {
            container.nudges.popUp(nudge)
            return
        }
        if (nudge.war < 2 && !social.hop.data.NudgeRules.shouldNotify(prefs.lastNudgeNotified(event.fromFeed), event.ts, now)) return
        prefs.setNudgeNotified(event.fromFeed, event.ts)
        NudgeNotifications.show(context, event.fromFeed, name, event.ts, nudge.kind, nudge.war)
        container.nudges.buzz(nudge.kind, social.hop.data.NudgeWar.tier(nudge.war))
    }

    /** profile (#68): someone asked to join a group I'm an admin of. Muted groups stay silent. */
    private fun onJoinRequested(event: HopEvent.GroupJoinRequested) {
        if (!container.session.opened) return
        if (container.chatPrefs.isMuted(event.groupId)) return
        val text = GroupJoinNotifications.title(event.from.name, event.groupName)
        if (container.sync?.appInForeground == true) {
            container.toast(text)
        } else {
            GroupJoinNotifications.show(context, event.groupId, text)
        }
    }

    private suspend fun notifyGroup(groupId: String) { // growth
        if (!container.session.opened) return
        if (container.chatPrefs.isMuted(groupId)) return // chat: muted chats stay silent
        val group = container.backend.groups().firstOrNull { it.id == groupId } ?: return
        if (notifyAdded(group)) return
        val text = group.lastText ?: return
        val ts = group.lastTs ?: return
        if (!group.iAmMember || group.unread == 0 || shownGroups[groupId] == ts) return
        if (social.hop.jam.JamNotifications.isInviteSummary(text)) return // jam: its own notification
        shownGroups[groupId] = ts
        if (cardLine(text) == social.hop.ui.messages.GameNotices.LEGACY_PING) { // #124
            val who = runCatching { container.backend.chatPreviews().firstOrNull { it.chat == groupId }?.lastAuthor }.getOrNull() ?: group.name
            GameNotifications.showPing(context, groupId, null, who, group.name, ts, anyone = false)
            return
        }
        MessageNotifications.showIncoming(context, ChatThread(group = true, target = groupId, title = group.name), cardLine(text), ts)
    }

    // jam: "Aria started a Jam · Join", in place of the message notification.
    private suspend fun notifyJam(e: HopEvent.JamInvited) {
        if (!container.session.opened) return
        if (container.chatPrefs.isMuted(e.chat)) return
        val title = if (social.hop.data.model.ChatIds.isGroup(e.chat)) {
            container.backend.groups().firstOrNull { it.id == e.chat }?.name ?: "a group"
        } else {
            e.from.name
        }
        social.hop.jam.JamNotifications.show(context, e, title)
    }

    /**
     * "Maya added you to Allotment", once per group, the first time this phone sees itself in it.
     * Groups already here when this list started are never announced.
     */
    private suspend fun notifyAdded(group: social.hop.data.model.Group): Boolean {
        val known = saved.getStringSet("groups_known", null)
        if (known == null) {
            // First run with the list: everything so far was seen before.
            val all = runCatching { container.backend.groups() }.getOrDefault(emptyList())
            saved.edit().putStringSet("groups_known", all.map { it.id }.toSet()).apply()
            return false
        }
        if (!group.iAmMember || group.id in known) return false
        saved.edit().putStringSet("groups_known", known + group.id).apply()
        val by = group.addedBy ?: return false
        post(
            id = ("added:" + group.id).hashCode(),
            channel = messagesChannel(context),
            title = group.name,
            text = "${by.name} added you to ${group.name}",
            route = "group/${android.net.Uri.encode(group.id)}",
        )
        return true
    }

    /**
     * Takes down notifications you've already dealt with, wherever you did it (the
     * notification, the app, or Hop on another phone of yours):
     * a chat once it's read or your message is the last one, and a reply, mention or
     * quote once you've replied to that post or read it in Notifications.
     */
    private suspend fun clearAnswered(event: HopEvent) {
        if (!container.session.opened) return
        when (event) {
            is HopEvent.MessagesChanged -> {
                val p = runCatching { container.backend.chatPreviews() }.getOrDefault(emptyList()).firstOrNull { it.chat == event.withFeed }
                val convo = if (p == null) container.backend.conversations().firstOrNull { it.peer.feed == event.withFeed } else null
                val answered = if (p != null) p.unread == 0 || p.lastTick != null else convo != null && convo.unread == 0
                if (answered) MessageNotifications.cancel(context, ChatThread(false, event.withFeed, ""))
            }
            is HopEvent.GroupsChanged -> {
                val g = container.backend.groups().firstOrNull { it.id == event.groupId } ?: return
                if (g.unread == 0) MessageNotifications.cancel(context, ChatThread(true, event.groupId, ""))
            }
            is HopEvent.NotificationsChanged, HopEvent.TimelineChanged -> {
                if (activityUp.isEmpty()) return
                val me = container.backend.me().feed
                val read = container.backend.notifications(50).filter { it.read }.mapNotNull { it.post?.id }.toSet()
                for ((postId, id) in activityUp.toMap()) {
                    val replied = postId !in read && runCatching { container.backend.thread(postId).replies.any { it.author.feed == me } }.getOrDefault(false)
                    if (postId in read || replied) {
                        runCatching { NotificationManagerCompat.from(context).cancel(id) }
                        activityUp.remove(postId)
                        persist()
                    }
                }
            }
            else -> Unit
        }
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
            .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setCategory(if (channel == messagesChannel(context)) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_SOCIAL)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    companion object {
        private const val CHANNEL_MESSAGES = "messages"
        private const val CHANNEL_REPLIES = "replies"
        const val CHANNEL_SYNC = "sync"

        /**
         * A channel's sound is fixed once Android has it, so each notification sound gets its
         * own message and reply channels ("messages_chime_2", …); choosing another sound swaps them.
         * The "_2" ids (0.5.1) replace 0.5.0's, whose sound URIs held resource numbers.
         */
        private fun soundKey(context: Context): String =
            social.hop.sound.HopSounds.chosen(context, social.hop.sound.HopSounds.Kind.Notification).filter { it.isLetterOrDigit() }

        fun messagesChannel(context: Context) = "${CHANNEL_MESSAGES}_${soundKey(context)}_2"
        fun repliesChannel(context: Context) = "${CHANNEL_REPLIES}_${soundKey(context)}_2"

        fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val messages = messagesChannel(context)
            val replies = repliesChannel(context)
            // Drop the channels of earlier sounds (and the 0.4 ones without a sound in their id).
            nm.notificationChannels
                .filter { (it.id.startsWith(CHANNEL_MESSAGES) || it.id.startsWith(CHANNEL_REPLIES)) && it.id != messages && it.id != replies }
                .forEach { runCatching { nm.deleteNotificationChannel(it.id) } }
            val sound = social.hop.sound.HopSounds.sound(context, social.hop.sound.HopSounds.Kind.Notification)
            fun NotificationChannel.withSound(usage: Int) = apply {
                val uri = sound?.res?.let { social.hop.sound.HopSounds.uri(context, it) } ?: return@apply
                setSound(uri, android.media.AudioAttributes.Builder().setUsage(usage).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            }
            nm.createNotificationChannels(
                listOf(
                    NotificationChannel(messages, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH)
                        .apply { description = context.getString(R.string.channel_messages_desc) }
                        .withSound(android.media.AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT),
                    NotificationChannel(replies, context.getString(R.string.channel_replies), NotificationManager.IMPORTANCE_DEFAULT)
                        .apply { description = context.getString(R.string.channel_replies_desc) }
                        .withSound(android.media.AudioAttributes.USAGE_NOTIFICATION),
                    NotificationChannel(CHANNEL_SYNC, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN)
                        .apply { description = context.getString(R.string.channel_sync_desc); setShowBadge(false) },
                ),
            )
        }
    }
}
