package social.hop.jam

import kotlinx.coroutines.flow.StateFlow
import social.hop.ui.jam.JamPlayer

/**
 * The Jam's player for the whole app, outside any screen: made when I join a Jam and gone when
 * I leave it. Android's also keeps playing in the background; the desktop's runs while the app
 * does (window closed to the tray included).
 */
expect object JamPlayback {
    val player: StateFlow<JamPlayer?>

    /** Held back on this device right now (paused here, not for the room): the Jam screen offers Play. */
    val held: StateFlow<Boolean>

    val heldHere: Boolean

    /** Play while the room plays and this device is held back. */
    fun playHere()

    /** In step with the room now. */
    fun sync()
}

/** This device's Jam player is held back; Keep it going then waits. */
fun jamHeldHere(): Boolean = JamPlayback.heldHere

/** Picture-in-picture is showing the Jam (Android); never on the desktop. */
expect val jamPipActive: StateFlow<Boolean>
