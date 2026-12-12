package social.hop.platform

import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.ChatIds
import social.hop.data.model.HopEvent
import social.hop.data.model.NotificationKind
import social.hop.ui.DesktopLayout

/**
 * The desktop's HopNotifier: the background work the phone does from its notifier (view-once
 * keys and receipts, nudge kinds) and system notifications for messages, replies, mentions,
 * quotes, nudges, join requests and Jam invites while the window isn't in front (or the chat
 * isn't the one open). Muted chats stay silent, as on the phone.
 */
class DesktopEvents private constructor(private val container: AppContainer) {
    private val prefs = container.context?.keyValues("notifier")
    private val shown = LinkedHashSet<String>(prefs?.getStringSet("shown", emptySet()).orEmpty())
    private val shownChats = HashMap<String, Long>()

    private fun start() {
        container.scope.launch { runCatching { container.viewOnce.sweep() } }
        container.nudges.listen(container.scope, container.backend.events)
        container.scope.launch {
            container.backend.events.collect { e ->
                runCatching { container.viewOnce.onEvent(e) }
                runCatching { handle(e) }
            }
        }
    }

    private fun inFront(chat: String?): Boolean =
        DesktopNotifier.windowFocused && (chat == null || DesktopLayout.openChat.value == chat)

    private suspend fun handle(e: HopEvent) {
        if (!container.session.opened) return
        when (e) {
            is HopEvent.MessagesChanged -> chat(e.withFeed)
            is HopEvent.GroupsChanged -> chat(e.groupId)
            is HopEvent.NotificationsChanged -> activity()
            is HopEvent.Nudged -> {
                if (container.chatPrefs.isMuted(e.fromFeed)) return
                if (container.clock() - e.ts > social.hop.data.NudgeRules.INTERVAL_MS) return
                val name = runCatching { container.backend.profile(e.fromFeed).name }.getOrDefault("A friend")
                val nudge = container.nudges.received(e.fromFeed, e.ts, name)
                if (DesktopNotifier.windowFocused) container.nudges.popUp(nudge)
                else DesktopNotifier.show(name, "Nudged you", DesktopNotifier.Kind.Message)
            }
            is HopEvent.GroupJoinRequested -> {
                if (container.chatPrefs.isMuted(e.groupId)) return
                val text = "${e.from.name} wants to join ${e.groupName}"
                if (DesktopNotifier.windowFocused) container.toast(text)
                else DesktopNotifier.show(e.groupName, text, DesktopNotifier.Kind.Info)
            }
            is HopEvent.JamInvited -> {
                if (container.chatPrefs.isMuted(e.chat) || inFront(e.chat)) return
                DesktopNotifier.show(e.from.name, "Started a Jam: ${e.title}", DesktopNotifier.Kind.Message)
            }
            else -> Unit
        }
    }

    private suspend fun chat(chat: String) {
        if (container.chatPrefs.isMuted(chat) || inFront(chat)) return
        val p = runCatching { container.backend.chatPreviews() }.getOrDefault(emptyList()).firstOrNull { it.chat == chat } ?: return
        val text = p.lastText?.substringBefore("\nUpdate Hop") ?: return
        val ts = p.lastTs ?: return
        if (p.unread == 0 || p.lastTick != null || shownChats[chat] == ts) return
        if (text.startsWith("Started a Jam")) return
        shownChats[chat] = ts
        val title = if (ChatIds.isGroup(chat)) {
            container.backend.groups().firstOrNull { it.id == chat }?.name ?: "Group"
        } else {
            runCatching { container.backend.profile(chat).name }.getOrDefault("Message")
        }
        val body = if (ChatIds.isGroup(chat) && p.lastAuthor != null) "${p.lastAuthor}: $text" else text
        DesktopNotifier.show(title, body, DesktopNotifier.Kind.Message)
    }

    private suspend fun activity() {
        if (prefs?.getStringSet("shown", null) == null) {
            container.backend.notifications(50).forEach { shown.add(it.id) }
            persist()
            return
        }
        val fresh = container.backend.notifications(20).filter {
            !it.read && it.kind in setOf(NotificationKind.Reply, NotificationKind.Mention, NotificationKind.Quote) && shown.add(it.id)
        }
        if (fresh.isEmpty()) return
        persist()
        if (DesktopNotifier.windowFocused) return
        for (n in fresh) {
            val verb = when (n.kind) {
                NotificationKind.Reply -> "replied"
                NotificationKind.Mention -> "mentioned you"
                else -> "quoted you"
            }
            DesktopNotifier.show("${n.actor.name} $verb", n.post?.text.orEmpty(), DesktopNotifier.Kind.Message)
        }
    }

    private fun persist() {
        while (shown.size > 400) shown.remove(shown.first())
        prefs?.edit()?.putStringSet("shown", HashSet(shown))?.apply()
    }

    companion object {
        fun start(container: AppContainer): DesktopEvents = DesktopEvents(container).also { it.start() }
    }
}
