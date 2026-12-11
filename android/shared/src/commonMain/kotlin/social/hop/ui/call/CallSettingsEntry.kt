package social.hop.ui.call

import androidx.compose.runtime.Composable

/**
 * Settings row shown only on Android 14+ when full-screen calls are off for Hop: incoming calls
 * then can't light up a locked phone, only show a notification. Opens the system switch, and
 * disappears once it's on (checked again whenever Settings comes back into view).
 */
@Composable
expect fun CallSettings()
