package social.hop.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import social.hop.platform.LocalPlatformContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import social.hop.call.CallPermissions
import social.hop.ui.settings.NavRow

/**
 * Settings row shown only on Android 14+ when full-screen calls are off for Hop: incoming calls
 * then can't light up a locked phone, only show a notification. Opens the system switch, and
 * disappears once it's on (checked again whenever Settings comes back into view).
 */
@Composable
actual fun CallSettings() {
    val context = LocalPlatformContext.current
    var allowed by remember { mutableStateOf(CallPermissions.canUseFullScreenIntent(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = CallPermissions.canUseFullScreenIntent(context)
        onPauseOrDispose {}
    }
    if (!allowed) {
        NavRow(
            "Full-screen calls are off",
            "Allow them so a call can wake a locked phone, not just show a notification",
            tag = "settings-full-screen-calls",
        ) { CallPermissions.openFullScreenIntentSettings(context) }
    }
}
