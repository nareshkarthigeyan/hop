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
) {
    val currentIndex: Int get() = queue.indexOfFirst { it.id == current }
    val currentTrack: JamTrack? get() = queue.firstOrNull { it.id == current }
}

data class JamChatLine(
    val id: Long,
    val author: Profile,
    val fromMe: Boolean,
    val text: String,
    val ts: Long,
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
}

object JamLimits {
    const val QUEUE_MAX = 200
    const val CHAT_MAX_CHARS = 300
    const val TITLE_MAX_CHARS = 64
    const val MEMBERS_MAX = 16
    /** Players seek back onto the shared timeline beyond this much drift. */
    const val DRIFT_MS = 1_500L
}
