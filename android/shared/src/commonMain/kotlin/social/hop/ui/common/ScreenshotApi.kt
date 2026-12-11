package social.hop.ui.common

import androidx.compose.runtime.Composable

/**
 * While this is in the composition, screenshots of the window are blocked, if
 * Settings → Privacy → "Block screenshots of media" is on (it is off by default).
 * Put it wherever a photo is drawn.
 */
@Composable
expect fun ScreenshotProtected()

/** Keeps the window out of screenshots and the app switcher while [active] (the backup words). */
@Composable
expect fun KeepOffScreenshots(active: Boolean)
