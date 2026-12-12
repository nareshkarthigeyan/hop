package social.hop.data.model

/*
 * jam: listen and watch together. Mirrors the core's Jam records (docs/ARCHITECTURE.md "Jam").
 * A Jam is fleeting: nothing here is stored by the core; the room lives on the phones in it.
 */

/** A YouTube video in the shared queue. */
data class JamTrack(
    val id: Int,
    /** 11-character YouTube video id. */
    val videoId: String,
    val title: String,
    val artist: String,
    /** 0 when unknown. */
    val durationMs: Long,
    val addedBy: Profile,
)

/**
 * A friend's personal Jam (#92), as my phone sees it: who's in it and what's playing. Only
 * their friends can see it (it's sealed to them), and join it when [canJoin].
 */
data class FriendJam(
    val room: String,
    val host: Profile,
    val title: String,
    /** What's playing; null before the first song. */
    val track: JamTrack?,
    val playing: Boolean,
    /** Who's in, the host first. */
    val listeners: List<Profile>,
    /** The host lets friends join ("Friends can join"). */
    val canJoin: Boolean,
    /** I'm in it. */
    val joined: Boolean,
    val startedMs: Long,
    val activeMs: Long,
) {
    /** My own personal Jam (0.9.1): listed while it goes on, also after I left it, so I can go back in. */
    val mine: Boolean get() = host.isMe
}

/** The room I am in. */
data class Jam(
    val room: String,
    /** The chat it belongs to ([ChatIds]). */
    val chat: String,
    val title: String,
    val host: Profile,
    val amHost: Boolean,
    /** In join order, the host first. */
    val members: List<Profile>,
    val queue: List<JamTrack>,
    /** Id of the current track. */
    val current: Int?,
    val playing: Boolean,
    /** Position at [atMs] (this phone's clock); it advances in real time while [playing]. */
    val positionMs: Long,
    val atMs: Long,
    val rev: Long,
    /** False while the room finds a new host. */
    val connected: Boolean,
    /** Who may play, pause, seek, skip and reorder. A 0.6 host lets everyone. */
    val control: JamControlMode = JamControlMode.Everyone,
    /** Feeds the host chose (they count while [control] is [JamControlMode.Chosen]). */
    val controllers: List<FeedId> = emptyList(),
    /** I may control the player now (the core works it out). */
    val canControl: Boolean = true,
    /** A personal Jam (#92): not tied to a chat ([chat] is empty); friends of its host can join. */
    val personal: Boolean = false,
    /** #129: shuffle is on for the room (every phone in it shows the same). */
    val shuffle: Boolean = false,
    /** While [shuffle] is on: Up next (ids) as it was before, the order to put back. */
    val unshuffled: List<Int> = emptyList(),
    /** #125, #129: Keep it going is on for the room. */
    val keepGoing: Boolean = false,
    /** #130: private: off every list, and only people already in it or invited while it's private can join. */
    val isPrivate: Boolean = false,
    /** #130: I may share a link to it (it's public, and I can control it or it's a personal Jam friends can join). */
    val canShare: Boolean = false,
) {
    val currentIndex: Int get() = queue.indexOfFirst { it.id == current }
    val currentTrack: JamTrack? get() = queue.firstOrNull { it.id == current }

    /** Played to the end: stopped at the end of the last track (the core's `JamState::finished`). */
    val finished: Boolean
        get() = !playing && currentIndex >= 0 && currentIndex == queue.lastIndex &&
            (currentTrack?.durationMs ?: 0) > 0 && positionMs >= (currentTrack?.durationMs ?: 0)

    /** Nothing to play on from: an addition starts playing (for someone with control). */
    val idle: Boolean get() = currentIndex < 0 || finished

    /** Tracks already played, most recent first: before the current one, and it too once [finished]. */
    val played: List<JamTrack>
        get() = (if (finished) queue else queue.take(currentIndex.coerceAtLeast(0))).asReversed()

    /** The current track (unless [finished]) and what comes after it. */
    val upNext: List<JamTrack>
        get() = if (finished) emptyList() else queue.drop(currentIndex.coerceAtLeast(0))

    /** May [member] control the player (what the member list shows)? */
    fun canControl(member: FeedId): Boolean = JamControl.canControl(control, controllers, member, host.feed)

    /** Would the host apply [cmd] from me? Commands it would ignore are not sent. */
    fun allows(cmd: JamCommand): Boolean = canControl || JamControl.allowedWithoutControl(cmd, this)
}

/** Who may control a Jam's player besides the host. */
enum class JamControlMode { Everyone, HostOnly, Chosen }

/**
 * The host's control rules: the same as the core's `Control::permits` (hop-proto `jam.rs`).
 * Without control a member may still add to the end of the queue, take out a track they added
 * that isn't playing, and report the end of a track.
 */
object JamControl {
    fun canControl(mode: JamControlMode, controllers: Collection<FeedId>, who: FeedId, host: FeedId): Boolean =
        who == host || when (mode) {
            JamControlMode.Everyone -> true
            JamControlMode.HostOnly -> false
            JamControlMode.Chosen -> who in controllers
        }

    /** [cmd] from someone without control, in a room whose tracks were added as in [addedBy]. */
    fun allowedWithoutControl(cmd: JamCommand, current: Int?, addedByMe: (Int) -> Boolean): Boolean = when (cmd) {
        is JamCommand.Add -> !cmd.playNext
        is JamCommand.Ended -> true
        is JamCommand.Remove -> cmd.item != current && addedByMe(cmd.item)
        else -> false
    }

    fun allowedWithoutControl(cmd: JamCommand, j: Jam): Boolean =
        allowedWithoutControl(cmd, j.current) { id -> j.queue.any { it.id == id && it.addedBy.isMe } }

    /** The chosen list after granting (or taking back) [who]'s control, keeping only [members]. */
    fun grant(controllers: List<FeedId>, who: FeedId, on: Boolean, members: Collection<FeedId>): List<FeedId> {
        val kept = controllers.filter { it in members && it != who }
        return if (on && who in members) kept + who else kept
    }

    /** A short line for people without control. */
    fun hint(j: Jam): String = when (j.control) {
        JamControlMode.HostOnly -> "Only ${j.host.name} controls playback"
        else -> "${j.host.name} hasn't given you control"
    }
}

data class JamChatLine(
    val id: Long,
    val author: Profile,
    val fromMe: Boolean,
    val text: String,
    val ts: Long,
    /** "Maya skipped to …": who did what, kept on this phone only (not said in the room, not saved). */
    val system: Boolean = false,
)

/** Who did what in the Jam (the core's `JamAction`). [kind]: see [social.hop.jam.JamActivity]. */
data class JamAction(
    val by: Profile,
    val fromMe: Boolean,
    val kind: String,
    val title: String?,
    val count: Int,
    val positionMs: Long,
)

/** What a Jam invite in a chat shows. */
data class JamInvite(
    /** The chat the invite is in. */
    val chat: String,
    val room: String,
    val title: String,
    val host: Profile,
    /** Its last host posted the end, or this phone saw it end. */
    val ended: Boolean,
    /** I am in this room now. */
    val joined: Boolean,
    /** #130: the room was made private and I'm not in it: it can't be joined from here. */
    val isPrivate: Boolean = false,
)

/** #130: what a Jam link (`hopj1.…`) says, before joining. Read on this phone; nothing is asked. */
data class JamLinkPreview(
    val room: String,
    val title: String,
    /** Who shared the link: the one who lets me in, and becomes a friend if we aren't yet. */
    val from: Profile,
    /** [from] and I are friends already. */
    val friends: Boolean,
    /** I'm in this room now. */
    val joined: Boolean,
)

data class JamTrackInput(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationMs: Long = 0,
)

sealed interface JamCommand {
    data class Add(val tracks: List<JamTrackInput>, val playNext: Boolean = false) : JamCommand
    data class Remove(val item: Int) : JamCommand
    data class Move(val item: Int, val to: Int) : JamCommand
    data class Select(val item: Int) : JamCommand
    data object Play : JamCommand
    data object Pause : JamCommand
    data class Seek(val positionMs: Long) : JamCommand
    data object Next : JamCommand
    data object Prev : JamCommand
    /** [item] finished on my player. */
    data class Ended(val item: Int) : JamCommand
    /** Takes every track out of the queue except the one playing (needs control and a 0.7 host). */
    data object Clear : JamCommand
    /** Puts what's after the current track in this [order] (track ids): a shuffle, for everyone. Needs control. */
    data class Shuffle(val order: List<Int>) : JamCommand
    /** Turns shuffle [on] or off for the room, putting what's after the current track in [order]. Needs control. */
    data class SetShuffle(val on: Boolean, val order: List<Int>) : JamCommand
    /** Turns Keep it going [on] or off for the room. Needs control. */
    data class SetKeepGoing(val on: Boolean) : JamCommand
    /** #130: makes the room private ([on]) or public. Needs control. */
    data class SetPrivate(val on: Boolean) : JamCommand
}

object JamLimits {
    /**
     * Tracks in a room's queue on a 0.7 host (the core's `MAX_QUEUE_V2`). A 0.6 phone in the room
     * sees a window of [WINDOW] of them; a 0.6 host keeps at most [WINDOW].
     */
    const val QUEUE_MAX = 5_000
    /** The most tracks one Add carries, and a 0.6 phone's whole queue (the core's `MAX_QUEUE`). */
    const val WINDOW = 200
    const val CHAT_MAX_CHARS = 300
    const val TITLE_MAX_CHARS = 64
    const val MEMBERS_MAX = 16
    /** Players seek back onto the shared timeline beyond this much drift. */
    const val DRIFT_MS = 1_500L
}
