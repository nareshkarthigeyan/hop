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

        /** Play again on this phone only (it was held back by a call or another app); the room already plays. */
        data object PlayHere : Effect

        /** Play again here, and ask the room to play. */
        data class PlayHereAndSend(val cmd: JamCommand) : Effect

        /** Not mine to do (no control), or nothing to do. */
        data object Ignore : Effect
    }

    /** Is this phone's player held back (paused here only)? */
    fun hold(background: Boolean, visible: Boolean, focusLost: Boolean): Boolean =
        if (background) focusLost else !visible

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
