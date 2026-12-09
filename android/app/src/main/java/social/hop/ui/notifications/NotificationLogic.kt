package social.hop.ui.notifications

import social.hop.data.model.NotificationGroup
import social.hop.data.model.NotificationKind
import social.hop.data.model.NotificationPriority

enum class NotificationFilter { All, Mentions }

/** How a notification is drawn: High as a card, Medium as a row, Low grouped and quiet. */
enum class NotificationStyle { Card, Row, Quiet }

data class NotificationSection(val title: String, val items: List<NotificationGroup>)

/** Pure presentation rules for the notifications screen (unit-tested). */
object NotificationLogic {

    fun style(g: NotificationGroup): NotificationStyle = when (g.priority) {
        NotificationPriority.High -> NotificationStyle.Card
        NotificationPriority.Medium -> NotificationStyle.Row
        NotificationPriority.Low -> NotificationStyle.Quiet
    }

    fun matches(g: NotificationGroup, filter: NotificationFilter): Boolean = when (filter) {
        NotificationFilter.All -> true
        NotificationFilter.Mentions -> g.kind == NotificationKind.Mention || g.kind == NotificationKind.Reply || g.kind == NotificationKind.Quote
    }

    /**
     * "New" holds what was unread when the screen opened ([fresh]), so marking as
     * read doesn't make things jump; "Earlier" holds the rest. Empty sections are dropped.
     */
    fun sections(groups: List<NotificationGroup>, filter: NotificationFilter, fresh: Set<String>): List<NotificationSection> {
        val shown = groups.filter { matches(it, filter) }.sortedByDescending { it.ts }
        val (new, earlier) = shown.partition { !it.read || it.id in fresh }
        return listOfNotNull(
            new.takeIf { it.isNotEmpty() }?.let { NotificationSection("New", it) },
            earlier.takeIf { it.isNotEmpty() }?.let { NotificationSection("Earlier", it) },
        )
    }

    fun verb(kind: NotificationKind): String = when (kind) {
        NotificationKind.Like -> "liked your post"
        NotificationKind.Reply -> "replied"
        NotificationKind.Repost -> "reposted your post"
        NotificationKind.Mention -> "mentioned you"
        NotificationKind.Follow -> "sent you a friend request"
        NotificationKind.FriendAccepted -> "accepted your friend request"
        NotificationKind.Quote -> "quoted your post"
        NotificationKind.InviteAccepted -> "joined through your invite"
        NotificationKind.GroupMessage -> "added you to a group"
    }

    /** "Kenji", "Kenji and Ines", "Kenji and 4 others". Single people keep their full name. */
    fun actors(g: NotificationGroup): String {
        val names = g.actors.map { it.name }
        val count = maxOf(g.actorCount, names.size)
        return when {
            names.isEmpty() -> "Someone"
            count == 1 -> names[0]
            count == 2 && names.size >= 2 -> "${first(names[0])} and ${first(names[1])}"
            else -> "${first(names[0])} and ${count - 1} others"
        }
    }

    /** "Friend requests · 3" at the top of Notifications; null hides the row. */
    fun requestsTitle(n: Int): String? = if (n <= 0) null else "Friend requests · $n"

    fun headline(g: NotificationGroup): String = "${actors(g)} ${verb(g.kind)}"

    private fun first(name: String) = name.substringBefore(' ')
}
