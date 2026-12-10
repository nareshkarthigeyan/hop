package social.hop.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import social.hop.AppContainer
import social.hop.HopApp
import social.hop.ui.common.friendly

/**
 * "Reply" and "Mark read" on message notifications. Runs in a fresh process
 * too: it opens the node like the background sync does, writes the message to
 * this phone's feed, and hands delivery to a one-off sync run.
 */
class MessageActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as? HopApp)?.container ?: return
        val app = context.applicationContext
        if (intent.action == NudgeNotifications.ACTION_NUDGE_BACK) {
            val feed = NudgeNotifications.feedOf(intent) ?: return
            val pending = goAsync()
            container.scope.launch {
                try {
                    withTimeoutOrNull(BUDGET_MS) { nudgeBack(app, container, feed, NudgeNotifications.nameOf(intent), NudgeNotifications.kindOf(intent)) }
                        ?: NudgeNotifications.showResult(app, feed, NudgeNotifications.nameOf(intent), "Couldn't nudge back (timed out)", container.clock())
                } finally {
                    pending.finish()
                }
            }
            return
        }
        val thread = ChatThread.from(intent) ?: return
        val pending = goAsync()
        container.scope.launch {
            try {
                // goAsync allows about 10 s; leave room to finish.
                when (intent.action) {
                    MessageNotifications.ACTION_REPLY -> withTimeoutOrNull(BUDGET_MS) { reply(app, container, thread, intent) }
                        ?: MessageNotifications.showReplyFailed(app, thread, replyText(intent).orEmpty(), "timed out", container.clock())
                    MessageNotifications.ACTION_MARK_READ -> withTimeoutOrNull(BUDGET_MS) { markRead(app, container, thread) }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun replyText(intent: Intent): String? =
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(MessageNotifications.KEY_REPLY)?.toString()?.trim()

    private suspend fun reply(context: Context, container: AppContainer, thread: ChatThread, intent: Intent) {
        val text = replyText(intent)
        if (text.isNullOrEmpty()) return
        val now = container.clock()
        if (runCatching { container.session.ensureOpen() }.getOrNull() == null) {
            MessageNotifications.showReplyFailed(context, thread, text, "open Hop first", now)
            return
        }
        // Replying means it was read. Marking first also keeps the notifier from
        // showing our own reply as a new unread message.
        readChat(container, thread)
        runCatching {
            if (thread.group) container.backend.sendGroupMessage(thread.target, text)
            else container.backend.sendMessage(thread.target, text)
        }.onSuccess {
            // You've answered: the notification goes away and the chat counts as read.
            MessageNotifications.cancel(context, thread)
            readChat(container, thread)
            deliver(context, container)
        }.onFailure { e ->
            MessageNotifications.showReplyFailed(context, thread, text, e.friendly(), now)
        }
    }

    /** 0.6: "Nudge back" on a nudge notification. */
    private suspend fun nudgeBack(context: Context, container: AppContainer, feed: String, name: String, kind: social.hop.data.NudgeKind) {
        val now = container.clock()
        if (runCatching { container.session.ensureOpen() }.getOrNull() == null) {
            NudgeNotifications.showResult(context, feed, name, "Open Hop to nudge back", now)
            return
        }
        // chat lane (#99): back with the same kind (a second "Wake up" today is a poke).
        runCatching { container.nudges.send(feed, social.hop.data.NudgeWar.backKind(kind, container.nudges.wakeUsed(feed))) }
            .onSuccess {
                NudgeNotifications.cancel(context, feed)
                deliver(context, container)
            }
            .onFailure { e -> NudgeNotifications.showResult(context, feed, name, "Couldn't nudge back: ${e.friendly()}", now) }
    }

    private suspend fun markRead(context: Context, container: AppContainer, thread: ChatThread) {
        MessageNotifications.cancel(context, thread)
        if (runCatching { container.session.ensureOpen() }.getOrNull() == null) return
        readChat(container, thread)
    }

    /** The core marks a chat read when its messages are read (as opening the chat does). */
    private suspend fun readChat(container: AppContainer, thread: ChatThread) {
        runCatching {
            if (thread.group) container.backend.groupMessages(thread.target, 1)
            else container.backend.messages(thread.target, 1)
        }
    }

    /**
     * The reply is in this phone's feed; it goes out once the node is online.
     * Start it now, and let a one-off sync run keep it up long enough to deliver.
     */
    private fun deliver(context: Context, container: AppContainer) {
        if (HopService.running) return
        // Not awaited: the sync run below starts the node too if this process goes away first.
        container.scope.launch { runCatching { container.backend.start() } }
        val work = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(DELIVERY_WORK, ExistingWorkPolicy.REPLACE, work) }
    }

    private companion object {
        const val BUDGET_MS = 8_000L
        const val DELIVERY_WORK = "hop-reply-delivery"
    }
}
