package social.hop.ui.jam

import androidx.compose.runtime.Composable
import social.hop.jam.JamManager

/** This device's volume for the Jam (the full player's slider). Only this device hears a change. */
expect class JamVolume {
    val max: Int
    /** False where the volume can't be set: no slider then. */
    val adjustable: Boolean
    val level: Int
    /** 0..1. */
    val fraction: Float
    fun refresh()
    /** Sets the volume to [fraction] (0..1) of the maximum. */
    fun set(fraction: Float)
}

/** The volume, kept in step with the system while composed. */
@Composable
expect fun rememberJamVolume(): JamVolume

/** Zen: the system bars hidden while [on] (Android); nothing on the desktop. */
@Composable
internal expect fun ZenSystemBars(on: Boolean)

/** Full screen and the phone's turn (Android); nothing on the desktop, where full screen fills the window. */
@Composable
internal expect fun JamFullscreenRotation(m: JamManager, eligible: Boolean, pip: Boolean)

/**
 * The desktop's video player is still being set up (downloaded on first use): its progress,
 * with "Open in browser". Nothing on Android.
 */
@Composable
internal expect fun JamEngineNotice(videoId: String?, modifier: androidx.compose.ui.Modifier)

/** Lays [player]'s picture into this window while composed (the player outlives the screens). */
@Composable
internal expect fun JamPlayerHost(player: JamPlayer?)

/** The window's width in dp (the phone's screen width on Android). */
@Composable
internal expect fun windowWidthDp(): Int

/** The on-screen keyboard is up (never on the desktop). */
@Composable
internal expect fun imeVisible(): Boolean

/** A clock for double-tap windows (ms, never jumps). */
internal fun uptimeMs(): Long = System.nanoTime() / 1_000_000
