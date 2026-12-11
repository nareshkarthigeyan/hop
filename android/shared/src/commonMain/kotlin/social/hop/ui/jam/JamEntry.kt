package social.hop.ui.jam

import androidx.compose.runtime.Composable

/**
 * Everything Jam over the app's screens: the player (for as long as I'm in a Jam), the Jam
 * screen when open, the "someone started a Jam" banner, and the leave and save-chat sheets.
 * Placed once, at the root.
 */
@Composable
expect fun JamOverlay()

/**
 * The docked mini-player above the bottom bar: the live picture (or the mark), what's playing,
 * play/pause, close. Off the tabs it sits above the keyboard ([aboveKeyboard]), slimmer while
 * the keyboard is up, so a chat's composer never leaves an empty gap where it was. The
 * picture shows only while nothing covers the bar ([showVideo]).
 */
@Composable
expect fun JamMiniBar(aboveKeyboard: Boolean = false, showVideo: Boolean = true)
