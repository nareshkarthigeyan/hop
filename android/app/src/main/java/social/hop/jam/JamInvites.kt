package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.HopBackend
import social.hop.data.model.Conversation
import social.hop.data.model.Group
import social.hop.data.model.Jam
import social.hop.data.model.Profile
import social.hop.ui.common.friendly
import social.hop.ui.messages.ChatTarget

/** #130: where someone (or a group) stands in a Jam's Invite sheet. */
enum class JamInviteStatus { InJam, Invited, Open }

/** A row of the Invite sheet: a person (their private chat) or a group, where they stand, and if it's picked. */
data class JamInviteRow(val target: ChatTarget, val status: JamInviteStatus, val picked: Boolean) {
    val chat: String get() = target.chat
}

/**
 * #130: the Invite sheet's state. [targets]: friends and people I have private chats with (each once),
 * then my groups; null while they load. [picked]: chat ids, in the order picked. Pure, so tested.
 */
data class JamInviteModel(
    val targets: List<ChatTarget>? = null,
    val query: String = "",
    val picked: List<String> = emptyList(),
) {
    /** The rows matching [query], with where each stands in [j] given who was [invited]. */
    fun rows(j: Jam, invited: Set<String>): List<JamInviteRow> =
        targets.orEmpty().filter { matches(it, query) }.map { JamInviteRow(it, status(it, j, invited), it.chat in picked) }

    /** Picks or unpicks [row]; someone in the Jam or invited already can't be picked. */
    fun toggle(row: JamInviteRow): JamInviteModel = when {
        row.status != JamInviteStatus.Open -> this
        row.chat in picked -> copy(picked = picked - row.chat)
        else -> copy(picked = picked + row.chat)
    }

    /** The picks to send now: anyone who joined or was invited meanwhile drops out. */
    fun toSend(j: Jam, invited: Set<String>): List<String> =
        picked.filter { c -> targets.orEmpty().any { it.chat == c && status(it, j, invited) == JamInviteStatus.Open } }

    companion object {
        /**
         * People and groups to invite: people I have private chats with (most recent first), then
         * other friends by name, each once; then groups I can write in.
         */
        fun targets(friends: List<Profile>, chats: List<Conversation>, groups: List<Group>): List<ChatTarget> {
            val recent = chats.filter { it.peer.reachable && !it.peer.isMe }.sortedByDescending { it.lastTs }.map { it.peer }
            val others = friends.filter { !it.isMe && !it.blocked }.sortedBy { it.name.lowercase() }
            val people = (recent + others).distinctBy { it.feed }.map { ChatTarget.Person(it) }
            val inGroups = groups.filter { it.iAmMember && it.canSend }.sortedByDescending { it.lastTs ?: 0L }.map { ChatTarget.InGroup(it) }
            return people + inGroups
        }

        fun status(t: ChatTarget, j: Jam, invited: Set<String>): JamInviteStatus = when {
            t is ChatTarget.Person && j.members.any { it.feed == t.profile.feed } -> JamInviteStatus.InJam
            t.chat in invited -> JamInviteStatus.Invited
            else -> JamInviteStatus.Open
        }

        fun matches(t: ChatTarget, query: String): Boolean {
            val q = query.trim().removePrefix("@").lowercase()
            if (q.isEmpty()) return true
            return when (t) {
                is ChatTarget.Person -> q in t.profile.name.lowercase() || q in t.profile.handle.lowercase()
                is ChatTarget.InGroup -> q in t.group.name.lowercase()
            }
        }
    }
}

/** Chats invited to [room] from this phone. */
data class JamSent(val room: String = "", val chats: Set<String> = emptySet()) {
    /** Who counts as invited to [j]: its own chat, and what was sent while in this room (a new room starts with none). */
    fun of(j: Jam): Set<String> = (if (room == j.room) chats else emptySet()) + listOfNotNull(j.chat.takeIf { it.isNotEmpty() })
}

/**
 * #130: the Invite sheet's sends (the Jam's card, to each chat picked) and the Jam's link.
 * [say] puts a line in the snackbar. [JamManager] owns one.
 */
class JamInviter(
    private val backend: HopBackend,
    private val scope: CoroutineScope,
    private val jam: StateFlow<Jam?>,
    private val say: (String) -> Unit,
) {
    private val _sent = MutableStateFlow(JamSent())
    val sent: StateFlow<JamSent> = _sent.asStateFlow()

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    /** Friends, people I have private chats with, and my groups ([JamInviteModel.targets]). */
    suspend fun targets(): List<ChatTarget> {
        val friends = runCatching { backend.friends(backend.me().feed) }.getOrDefault(emptyList())
        val chats = runCatching { backend.conversations() }.getOrDefault(emptyList())
        val groups = runCatching { backend.groups() }.getOrDefault(emptyList())
        return JamInviteModel.targets(friends, chats, groups)
    }

    /**
     * Sends the Jam's invite card to each of [chats] (a person's feed, or a group id), once each.
     * [done] gets the line the snackbar gets too.
     */
    fun send(chats: List<String>, done: (String) -> Unit = {}) {
        val j = jam.value ?: return
        if (chats.isEmpty() || _sending.value) return
        _sending.value = true
        scope.launch {
            var sent = 0
            var failed: Throwable? = null
            for (chat in chats.distinct()) {
                runCatching { backend.jamInvite(chat) }
                    .onSuccess {
                        sent++
                        _sent.update { s -> JamSent(j.room, (if (s.room == j.room) s.chats else emptySet()) + chat) }
                    }
                    .onFailure { failed = failed ?: it }
            }
            _sending.value = false
            val error = failed
            val line = when {
                error == null -> if (sent == 1) "Invite sent" else "$sent invites sent"
                sent == 0 -> error.friendly()
                else -> "$sent sent. ${error.friendly()}"
            }
            say(line)
            done(line)
        }
    }

    /**
     * The code of the Jam's link ([social.hop.data.JamInviteLinks.link] wraps it): the same each time, until [fresh]
     * makes a new one and the old one stops working.
     */
    suspend fun linkCode(fresh: Boolean): String = backend.jamShareLink(fresh)
}
