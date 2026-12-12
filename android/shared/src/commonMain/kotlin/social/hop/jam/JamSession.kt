package social.hop.jam

import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl

/**
 * What the Jam's media session shows and does, without Android: [JamPlaybackService] turns it
 * into a PlaybackState, the media notification and its buttons. The buttons send the same
 * commands as the Jam screen, so the host's control rules hold.
 */
object JamSession {
    enum class State { Stopped, Playing, Buffering, Paused }

    /** A control of the notification, the lock screen, or a headset or Bluetooth button. */
    enum class Control { Play, Pause, Next, Prev, Seek }

    /** What pressing a control does. */
    sealed interface Effect {
        /** Send [cmd] to the room, as the Jam screen would. */
        data class Send(val cmd: JamCommand) : Effect

        /** Play again on this phone only (the player held itself back: a call, another app); the room already plays. */
        data object PlayHere : Effect

        /** Play again here, and ask the room to play. */
        data class PlayHereAndSend(val cmd: JamCommand) : Effect

        /** Not mine to do (no control), or nothing to do. */
        data object Ignore : Effect
    }

    /**
     * Is this phone's player suspended (paused here only) for not being seen? Only without
     * background play, while the app is hidden. With it, only the player holds itself back
     * ([heldByPlayer]).
     */
    fun hold(background: Boolean, visible: Boolean): Boolean = !background && !visible

    /**
     * Does this phone end a track its player can't play ([code], YouTube's error)? The host does.
     * Anyone else only for a video that can't play anywhere (gone or private: 100; not allowed
     * outside YouTube: 101, 150) whose length is unknown ([lengthKnown]): nothing else would ever
     * end it while the host's player is held back (its app hidden), and the core lets the host say
     * it first. A track of known length ends on the room's timeline; an error that may be this
     * phone's alone (its network, its country) leaves it to the host.
     */
    fun endsUnplayable(code: Int, amHost: Boolean, lengthKnown: Boolean): Boolean =
        amHost || !lengthKnown && code in setOf(100, 101, 150)

    /** The page pauses the video as the web view moves between windows: its report lands within this long. */
    const val MOVE_GRACE_MS = 2_000L

    /**
     * Has the player held itself back? The web view does its own audio focus (Chromium's
     * AudioFocusDelegate): a call or another app taking the sound pauses the video, and it plays
     * again when the focus comes back. A pause from playing ([before] 1 or buffering 3) to paused
     * (2) while the room plays is that, unless Hop asked for it: [asked], the page was told to
     * pause or to load another video (YouTube pauses the old one as it switches) since the video
     * last played, however late the report lands; or the web view moved between windows
     * [sinceMoveMs] ago. The sync then leaves it paused instead of forcing it back. It ends when
     * the player plays again by itself ([after] 1), or with [playHere][JamSession.Effect.PlayHere].
     */
    fun heldByPlayer(held: Boolean, before: Int, after: Int, roomPlaying: Boolean, asked: Boolean, sinceMoveMs: Long): Boolean = when {
        after == 1 -> false
        held -> true
        else -> roomPlaying && (before == 1 || before == 3) && after == 2 && !asked && sinceMoveMs > MOVE_GRACE_MS
    }

    /** [heldHere]: this phone is held back; [buffering]: the player is loading. */
    fun state(j: Jam, heldHere: Boolean, buffering: Boolean): State = when {
        j.currentTrack == null -> State.Stopped
        j.playing && heldHere -> State.Paused
        j.playing && buffering -> State.Buffering
        j.playing -> State.Playing
        else -> State.Paused
    }

    /**
     * The controls offered: all of them with control and something to play; without control
     * none, except playing again here when this phone was held back (that is mine to do).
     */
    fun controls(j: Jam, heldHere: Boolean): Set<Control> = when {
        j.canControl && j.currentTrack != null -> Control.entries.toSet()
        j.playing && heldHere -> setOf(Control.Play)
        else -> emptySet()
    }

    /** What [c] does now ([seekMs] for [Control.Seek]). */
    fun effect(c: Control, j: Jam?, heldHere: Boolean, seekMs: Long = 0): Effect {
        if (j == null) return Effect.Ignore
        fun send(cmd: JamCommand) = if (j.allows(cmd)) Effect.Send(cmd) else Effect.Ignore
        return when (c) {
            Control.Play -> when {
                j.playing && heldHere -> Effect.PlayHere
                j.playing -> Effect.Ignore
                j.allows(JamCommand.Play) && j.currentTrack != null -> Effect.PlayHereAndSend(JamCommand.Play)
                else -> Effect.Ignore
            }
            Control.Pause -> if (j.playing) send(JamCommand.Pause) else Effect.Ignore
            Control.Next -> send(JamCommand.Next)
            Control.Prev -> send(JamCommand.Prev)
            Control.Seek -> send(JamCommand.Seek(seekMs.coerceAtLeast(0)))
        }
    }

    /** The notification's line under the title. */
    fun line(j: Jam): String {
        val t = j.currentTrack
        return when {
            !j.connected -> "Reconnecting…"
            t == null -> "Nothing playing · ${j.members.size} in"
            !j.canControl -> JamControl.hint(j)
            else -> artist(j)
        }
    }

    /** The artist or channel, or the Jam when the track has none. */
    fun artist(j: Jam): String = j.currentTrack?.artist?.takeIf { it.isNotBlank() } ?: "Jam · ${j.title}"
}
