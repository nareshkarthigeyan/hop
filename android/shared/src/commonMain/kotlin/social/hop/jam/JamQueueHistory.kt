/*
 * Adapted from BitChord, app/src/main/java/com/music/bitchord/playback/QueueHistory.kt
 * (skippedByQueueJump: songs passed over by a jump never count as played).
 * Copyright BitChord contributors. Licensed under the GNU GPL v3 (GPL-3.0); Hop is
 * GPL-3.0-or-later. https://github.com/kushagrasinghx/BitChord
 */
package social.hop.jam

import social.hop.data.model.Jam
import social.hop.data.model.JamCommand

/**
 * The queue's history is everything before the current song (Played). Jumping straight to a
 * song further down used to push every song in between into Played, though none of them had
 * played. As in BitChord, a jump forward leaves them in Up next: the chosen song first moves to
 * right after the current one, then plays. A jump back (a played song again) plays it right after
 * the current one too, so Played keeps its order ([JamManager.replay]).
 */
object JamQueueHistory {
    /** Queue positions a jump from [currentIndex] to [targetIndex] would pass over, or null. */
    fun skippedByJump(currentIndex: Int, targetIndex: Int): IntRange? =
        if (currentIndex >= 0 && targetIndex > currentIndex + 1) (currentIndex + 1) until targetIndex else null

    /** The commands that play [item] now in [j], in order (none if it isn't in the queue). */
    fun playNow(j: Jam, item: Int): List<JamCommand> {
        val target = j.queue.indexOfFirst { it.id == item }
        if (target < 0) return emptyList()
        val at = j.currentIndex
        return when {
            // Further down: the songs in between stay up next.
            skippedByJump(at, target) != null -> listOf(JamCommand.Move(item, at + 1), JamCommand.Select(item))
            // Already played: back in right after the current song, so Played keeps its order.
            at >= 0 && target < at -> listOf(JamCommand.Move(item, at), JamCommand.Select(item))
            else -> listOf(JamCommand.Select(item))
        }
    }
}
