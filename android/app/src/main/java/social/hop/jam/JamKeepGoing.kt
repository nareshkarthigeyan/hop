package social.hop.jam

import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamControl
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput

/**
 * "Keep it going" (#125): when the queue is down to its last song, the room's acting phone adds
 * [ADD] songs from YouTube's radio for that song, marked "Suggested".
 *
 * Nothing about it is new on the wire, so 0.9 phones in the room keep working:
 * - A suggested track carries [MARK], an invisible separator (U+2063), at the end of its artist.
 *   Older apps show the artist as it is; this one draws a small spark and leaves the mark out.
 * - The switch is a line in the room's chat that starts with [MARK]: "Turned on Keep it going".
 *   Older apps show it as said by whoever switched it; this one folds it into the switch (from
 *   someone who may control the player, as the room's rules say) and shows it as an activity line.
 *   Late joiners get it with the chat's history.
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

    /** How the room's chat shows a switch line. */
    fun activity(on: Boolean): String = if (on) "turned on Keep it going" else "turned off Keep it going"

    /** Was [line] (a switch) said by someone who may control [j]'s player? */
    fun allowed(j: Jam, line: JamChatLine): Boolean =
        line.author.isMe && j.canControl || JamControl.canControl(j.control, j.controllers, line.author.feed, j.host.feed)

    /** The switch as the room's chat leaves it: its latest allowed switch line, else off. */
    fun state(j: Jam, lines: List<JamChatLine>): Boolean =
        lines.lastOrNull { switchOf(it.text) != null && allowed(j, it) }?.let { switchOf(it.text) } ?: false

    /** [t] marked as a suggestion (its artist ends with [MARK]). */
    fun mark(t: JamTrackInput): JamTrackInput = t.copy(artist = clean(t.artist).take(59) + MARK)

    fun isSuggested(t: JamTrack): Boolean = t.artist.endsWith(MARK)

    /** An artist without the suggestion mark (for the library, sharing and search). */
    fun clean(artist: String): String = artist.removeSuffix(MARK.toString())

    /**
     * Should this phone add suggestions now? Only with the switch [on], on the room's acting phone
     * ([Jam.amHost]), connected, while it plays (never while paused or stopped), down to its last
     * song ([removing]: tracks swiped away here), and only if someone listens: this phone
     * ([listeningHere]) or anyone else in the room.
     */
    fun shouldAdd(j: Jam, on: Boolean, removing: Set<Int>, listeningHere: Boolean): Boolean {
        if (!on || !j.amHost || !j.connected || !j.playing || j.finished) return false
        val current = j.currentTrack ?: return false
        if (current.id in removing) return false
        if (!listeningHere && j.members.size <= 1) return false
        return j.upNext.none { it.id != current.id && it.id !in removing }
    }

    /** What's been in the queue (video ids): never suggested again. */
    fun known(j: Jam): Set<String> = j.queue.mapTo(HashSet()) { it.videoId }
}
