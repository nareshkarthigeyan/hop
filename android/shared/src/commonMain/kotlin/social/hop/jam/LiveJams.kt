package social.hop.jam

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import social.hop.data.HopBackend
import social.hop.data.model.FriendJam
import social.hop.data.model.HopEvent
import social.hop.data.model.JamInvite
import social.hop.data.model.LiveJam
import social.hop.data.model.LiveJamKind

/**
 * #92: every Jam I can join now, for Discover: friends' personal Jams that let friends join
 * (from their sealed announcements), and live Jams in my groups and in my private chats (their
 * newest invite, not ended). My own are in it too (0.9.1), marked [LiveJam.mine]: one I left
 * while others are still in it is one I can go back into. A personal Jam joins with `JamManager.join("", host feed)`; a
 * chat's with `join(chat, invite)`.
 */
object LiveJams {
    /** Groups and chats quiet for longer than this aren't looked into. */
    const val GROUP_HORIZON_MS = 12 * 60 * 60 * 1000L
    /** Messages read per group to find its invite. */
    const val GROUP_READ = 60
    /** Re-read this often even without events: a quiet Jam drops off. */
    const val REFRESH_MS = 60_000L

    fun of(f: FriendJam): LiveJam = LiveJam(
        id = f.room,
        title = f.title,
        nowPlaying = nowPlaying(f.track?.title, f.track?.artist),
        listeners = f.listeners,
        host = f.host,
        kind = LiveJamKind.Personal,
        chatId = "",
        inviteId = f.host.feed,
        mine = f.mine,
        joined = f.joined,
    )

    fun of(group: social.hop.data.model.Group, inviteId: String, invite: JamInvite): LiveJam = LiveJam(
        id = invite.room,
        title = invite.title,
        nowPlaying = null,
        listeners = listOf(invite.host),
        host = invite.host,
        kind = LiveJamKind.Group,
        chatId = group.id,
        groupName = group.name,
        inviteId = inviteId,
        mine = invite.host.isMe,
        joined = invite.joined,
    )

    /** A Jam in my private chat with [peer] (#124: these were missing from Discover). */
    fun of(peer: social.hop.data.model.Profile, inviteId: String, invite: JamInvite): LiveJam = LiveJam(
        id = invite.room,
        title = invite.title,
        nowPlaying = null,
        listeners = listOf(invite.host),
        host = invite.host,
        kind = LiveJamKind.Chat,
        chatId = peer.feed,
        inviteId = inviteId,
        mine = invite.host.isMe,
        joined = invite.joined,
    )

    fun nowPlaying(title: String?, artist: String?): String? = when {
        title.isNullOrBlank() -> null
        artist.isNullOrBlank() -> title
        else -> "$title · $artist"
    }

    /** Reads them once. */
    suspend fun read(b: HopBackend, now: Long = System.currentTimeMillis()): List<LiveJam> {
        // My own personal Jam too (0.9.1), even one friends can't join: I can go back in.
        val personal = runCatching { b.friendsJams() }.getOrDefault(emptyList()).filter { it.canJoin || it.mine }.map(::of)
        val groups = runCatching { b.groups() }.getOrDefault(emptyList())
            .filter { (it.lastTs ?: 0) > now - GROUP_HORIZON_MS }
            .mapNotNull { g ->
                val item = runCatching { b.chatMessages(g.id, GROUP_READ) }.getOrNull()?.let(JamChats::active) ?: return@mapNotNull null
                of(g, item.id, item.jam ?: return@mapNotNull null)
            }
        val chats = runCatching { b.conversations() }.getOrDefault(emptyList())
            .filter { it.lastTs > now - GROUP_HORIZON_MS }
            .mapNotNull { c ->
                val item = runCatching { b.chatMessages(c.peer.feed, GROUP_READ) }.getOrNull()?.let(JamChats::active) ?: return@mapNotNull null
                of(c.peer, item.id, item.jam ?: return@mapNotNull null)
            }
        // A personal Jam I was also invited to from our chat shows once, as the personal one.
        return (personal + groups + chats).distinctBy { it.id }
    }

    /**
     * Kept fresh: re-read on Jam, group and private chat events (a private chat's Jam starting or
     * ending is only a chat event), and every [REFRESH_MS] when [tick] is on.
     * The fake backend turns the timer off: on a test clock a timer that never stops means the
     * clock never goes idle.
     */
    fun flow(b: HopBackend, clock: () -> Long = System::currentTimeMillis, tick: Boolean = true): Flow<List<LiveJam>> = channelFlow {
        val poke = Channel<Unit>(Channel.CONFLATED)
        launch {
            b.events.collect { e ->
                when (e) {
                    is HopEvent.FriendsJamsChanged, is HopEvent.GroupsChanged, is HopEvent.MessagesChanged, is HopEvent.JamChanged,
                    is HopEvent.JamEnded, is HopEvent.JamInvited -> poke.trySend(Unit)
                    else -> Unit
                }
            }
        }
        if (tick) launch {
            while (true) {
                delay(REFRESH_MS)
                poke.trySend(Unit)
            }
        }
        var last: List<LiveJam>? = null
        poke.trySend(Unit)
        for (u in poke) {
            val now = read(b, clock())
            if (now != last) {
                last = now
                send(now)
            }
        }
    }
}
