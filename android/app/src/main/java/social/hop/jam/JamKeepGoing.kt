package social.hop.jam

import social.hop.data.model.FeedId
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamControl
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput

/**
 * "Keep it going" (#125): when the queue is down to its last song, the room's acting phone adds
 * [ADD] songs from YouTube's radio for that song, marked "Suggested".
 *
 * - The switch is the room's ([Jam.keepGoing], #129), so every phone shows the same, and a phone
 *   that joins late or stands in as host has it too. Switching it needs control.
 * - 0.9.1 phones go by a line in the room's chat that starts with [MARK]: "Turned on Keep it
 *   going". This app says that line too when it switches, and doesn't show such lines; one from a
 *   0.9.1 phone is put into the room by the room's acting phone ([fold]).
 * - A suggested track carries [MARK], an invisible separator (U+2063), at the end of its artist.
 *   Older apps show the artist as it is; this one draws a small spark and leaves the mark out.
 * - Only one phone adds: the host, which every phone in the room agrees on (the designated host
 *   while present, else the earliest-joined member still there). The host may always control.
 */
object JamKeepGoing {
    const val MARK = '⁣'
    /** Songs added each time the queue runs low. */
    const val ADD = 3

    const val ON_TEXT = "Turned on Keep it going"
    const val OFF_TEXT = "Turned off Keep it going"

    fun line(on: Boolean): String = MARK + if (on) ON_TEXT else OFF_TEXT

    /** On or off, if [text] is a switch line; null for anything else said. */
    fun switchOf(text: String): Boolean? = when (text) {
        MARK + ON_TEXT -> true
        MARK + OFF_TEXT -> false
        else -> null
    }

    /** How the room's chat shows a switch. */
    fun activity(on: Boolean): String = if (on) "turned on Keep it going" else "turned off Keep it going"

    /**
     * Should this phone put a switch line ([on]) into [j]? Only the room's acting phone does, for
     * a line from someone else who may control the player that says otherwise than the room: a
     * 0.9.1 phone's switch. This app's line follows its switch through the room, but may arrive
     * after a newer one (on, then straight off): so never one from someone seen switching it
     * through the room ([viaRoom]), which a 0.9.1 phone can't.
     */
    fun fold(j: Jam, line: JamChatLine, on: Boolean, viaRoom: Set<FeedId> = emptySet()): Boolean =
        j.amHost && !line.author.isMe && on != j.keepGoing && line.author.feed !in viaRoom &&
            JamControl.canControl(j.control, j.controllers, line.author.feed, j.host.feed)

    /** [t] marked as a suggestion (its artist ends with [MARK]). */
    fun mark(t: JamTrackInput): JamTrackInput = t.copy(artist = clean(t.artist).take(59) + MARK)

    fun isSuggested(t: JamTrack): Boolean = t.artist.endsWith(MARK)

    /** An artist without the suggestion mark (for the library, sharing and search). */
    fun clean(artist: String): String = artist.removeSuffix(MARK.toString())

    /**
     * Should this phone add suggestions now? Only with the room's switch on, on the room's acting
     * phone ([Jam.amHost]), connected, and only if someone listens: this phone ([listeningHere])
     * or anyone else in the room. While it plays down to its last song ([removing]: tracks swiped
     * away here), or once it played to its end: the phone that would have added them was gone
     * when the last song played (#129), and the songs added start the room again. Never while
     * paused mid-song or with nothing played.
     */
    fun shouldAdd(j: Jam, removing: Set<Int>, listeningHere: Boolean): Boolean {
        if (!j.keepGoing || !j.amHost || !j.connected || !(j.playing || j.finished)) return false
        val current = j.currentTrack ?: return false
        if (current.id in removing) return false
        if (!listeningHere && j.members.size <= 1) return false
        return j.upNext.none { it.id != current.id && it.id !in removing }
    }

    /** What's been in the queue (video ids): never suggested again. */
    fun known(j: Jam): Set<String> = j.queue.mapTo(HashSet()) { it.videoId }
}
