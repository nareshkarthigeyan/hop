package social.hop.jam

import social.hop.data.model.JamCommand
import social.hop.data.model.JamLimits

/**
 * The shared player as the host keeps it: the same rules as the core's `JamState::apply`
 * (hop-proto `jam.rs`), in Kotlin, for demo mode and tests.
 *
 * Tracks are named by id, so a command means the same thing after a reorder. `Ended`
 * only counts while its track is current. Adding to an idle or finished room starts it, when
 * whoever adds controls the player (anyone else just queues); Prev within [PREV_RESTART_MS] of
 * a track's start goes back a track, later it restarts the track. The end of the last track
 * leaves it current, stopped at its end: [finished].
 */
data class JamQueue(
    val tracks: List<Track> = emptyList(),
    val current: Int? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val atMs: Long = 0,
    val rev: Long = 0,
    val nextId: Int = 0,
    /** The room's modes, as the core's `Modes`: shuffle, the order before it, Keep it going. */
    val shuffle: Boolean = false,
    val unshuffled: List<Int> = emptyList(),
    val keepGoing: Boolean = false,
) {
    data class Track(val id: Int, val videoId: String, val title: String, val artist: String, val durationMs: Long, val addedBy: String)

    fun positionAt(nowMs: Long): Long {
        if (!playing) return positionMs
        val pos = positionMs + (nowMs - atMs).coerceAtLeast(0)
        val dur = currentTrack?.durationMs ?: 0
        return if (dur > 0) pos.coerceAtMost(dur) else pos
    }

    val currentIndex: Int get() = tracks.indexOfFirst { it.id == current }
    val currentTrack: Track? get() = tracks.firstOrNull { it.id == current }

    private fun start(item: Int?, play: Boolean, now: Long) =
        copy(current = item, playing = play && item != null, positionMs = 0, atMs = now)

    private fun advance(now: Long): JamQueue {
        val next = tracks.getOrNull(currentIndex + 1)?.id
        return if (next != null) start(next, true, now)
        else start(current, false, now).let { it.copy(positionMs = it.currentTrack?.durationMs ?: 0) }
    }

    /** Played to the end: stopped at the end of the last track (of known length). */
    val finished: Boolean
        get() = !playing && currentIndex >= 0 && currentIndex == tracks.lastIndex &&
            (currentTrack?.durationMs ?: 0) > 0 && positionMs >= (currentTrack?.durationMs ?: 0)

    /** The state after [cmd] from [by] (who controls the player when [controls]) at [now]; the same object when nothing changes. */
    fun apply(cmd: JamCommand, by: String, now: Long, controls: Boolean = true): JamQueue {
        val pos = positionAt(now)
        val next: JamQueue = when (cmd) {
            is JamCommand.Add -> {
                val room = (JamLimits.QUEUE_MAX - tracks.size).coerceAtLeast(0)
                val valid = cmd.tracks.filter { JamLinks.isVideoId(it.videoId) }.take(room)
                if (valid.isEmpty()) return this
                val at = if (cmd.playNext && currentIndex >= 0) currentIndex + 1 else tracks.size
                val added = valid.mapIndexed { i, t -> Track(nextId + i, t.videoId, t.title, t.artist, t.durationMs, by) }
                val list = tracks.toMutableList().apply { addAll(at, added) }
                val q = copy(tracks = list, nextId = nextId + added.size)
                if (controls && (currentIndex < 0 || finished)) q.start(added.first().id, true, now) else q
            }
            is JamCommand.Remove -> {
                val i = tracks.indexOfFirst { it.id == cmd.item }
                if (i < 0) return this
                val list = tracks.toMutableList().apply { removeAt(i) }
                if (current == cmd.item) {
                    val after = tracks.getOrNull(i + 1)?.id
                    copy(tracks = list).start(after, if (after != null) playing else false, now)
                } else {
                    copy(tracks = list)
                }
            }
            is JamCommand.Move -> {
                val i = tracks.indexOfFirst { it.id == cmd.item }
                if (i < 0) return this
                val list = tracks.toMutableList()
                val t = list.removeAt(i)
                list.add(cmd.to.coerceIn(0, list.size), t)
                copy(tracks = list)
            }
            is JamCommand.Select -> if (tracks.any { it.id == cmd.item }) start(cmd.item, true, now) else this
            JamCommand.Play -> when {
                finished -> start(current, true, now)
                currentIndex < 0 -> start(tracks.firstOrNull()?.id, true, now)
                !playing -> copy(playing = true, positionMs = pos, atMs = now)
                else -> this
            }
            JamCommand.Pause -> if (playing) copy(playing = false, positionMs = pos, atMs = now) else this
            is JamCommand.Seek -> currentTrack?.let { t ->
                val p = if (t.durationMs > 0) cmd.positionMs.coerceIn(0, t.durationMs) else cmd.positionMs.coerceAtLeast(0)
                copy(positionMs = p, atMs = now)
            } ?: this
            JamCommand.Next -> if (currentIndex >= 0) advance(now) else this
            JamCommand.Prev -> {
                val i = currentIndex
                when {
                    i < 0 -> this
                    pos > PREV_RESTART_MS || i == 0 -> copy(positionMs = 0, atMs = now)
                    else -> start(tracks[i - 1].id, true, now)
                }
            }
            is JamCommand.Ended -> when {
                current != cmd.item || finished -> this
                // The end of a last track of unknown length tells its length (see `finished`).
                currentIndex == tracks.lastIndex && tracks[currentIndex].durationMs <= 0 && pos > 0 ->
                    copy(tracks = tracks.toMutableList().also { it[currentIndex] = it[currentIndex].copy(durationMs = pos) }).advance(now)
                else -> advance(now)
            }
            JamCommand.Clear -> copy(tracks = tracks.filter { it.id == current })
            is JamCommand.Shuffle -> {
                // Same as the core: the named ones first in that order, the rest after as they were.
                val start = currentIndex + 1
                val rest = tracks.drop(start).toMutableList()
                val placed = cmd.order.mapNotNull { id -> rest.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { rest.removeAt(it) } }
                copy(tracks = tracks.take(start) + placed + rest)
            }
            is JamCommand.SetShuffle -> {
                // Same as the core's `Modes::take`: turning it on keeps the order Up next was in.
                val moded = when {
                    cmd.on && !shuffle -> copy(shuffle = true, unshuffled = tracks.drop(currentIndex + 1).map { it.id })
                    !cmd.on && shuffle -> copy(shuffle = false, unshuffled = emptyList())
                    else -> this
                }
                moded.apply(JamCommand.Shuffle(cmd.order), by, now, controls)
            }
            is JamCommand.SetKeepGoing -> copy(keepGoing = cmd.on)
            // #130: the room's, not the queue's (FakeBackend keeps it with the room).
            is JamCommand.SetPrivate -> this
        }
        // Same rule as the core: any change bumps the revision.
        val same = next.copy(rev = rev) == this
        return if (same) this else next.copy(rev = rev + 1)
    }

    companion object {
        const val PREV_RESTART_MS = 3_000L
    }
}

/**
 * Keeping a player on the shared timeline. The expected position is `positionMs + (now - atMs)`
 * while playing; a player more than [social.hop.data.model.JamLimits.DRIFT_MS] away seeks.
 */
object JamClock {
    /** Where the shared timeline is at [nowMs] (this phone's clock). */
    fun expected(positionMs: Long, atMs: Long, playing: Boolean, nowMs: Long, durationMs: Long = 0): Long {
        val p = if (playing) positionMs + (nowMs - atMs).coerceAtLeast(0) else positionMs
        return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
    }

    /** How far before the end the player found a seek stops, so the song plays out and ends. */
    const val END_LEAD_MS = 1_000L

    /**
     * The position to seek to, or null when [playerMs] is close enough to [expectedMs]. Never past
     * [endMs] (the video's length as the player found it, 0 when unknown) less [END_LEAD_MS]:
     * YouTube starts a video over when sent past its end, and the room's clock runs on past the
     * end of a song whose length it doesn't know.
     */
    fun correction(playerMs: Long, expectedMs: Long, thresholdMs: Long = JamLimits.DRIFT_MS, endMs: Long = 0): Long? {
        val target = if (endMs > END_LEAD_MS) expectedMs.coerceAtMost(endMs - END_LEAD_MS) else expectedMs
        return if (kotlin.math.abs(playerMs - target) > thresholdMs) target else null
    }
}
