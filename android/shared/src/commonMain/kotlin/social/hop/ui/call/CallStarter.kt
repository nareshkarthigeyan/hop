package social.hop.ui.call

import androidx.compose.runtime.Composable
import social.hop.data.model.Group
import social.hop.data.model.Profile

/**
 * Starts a one-to-one call (person, video) after asking for the microphone (and camera for
 * video), checking the friends rule first. Every 1:1 call button goes through here.
 */
@Composable
expect fun rememberCallStarter(): (Profile, Boolean) -> Unit

/** Starts a group call after asking for the microphone (and camera for video). */
@Composable
expect fun rememberGroupCallStarter() : (Group, Boolean) -> Unit
