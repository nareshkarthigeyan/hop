package social.hop.ui.invite

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import social.hop.platform.DesktopToasts
import social.hop.platform.PlatformContext

/**
 * A computer has no camera step, so there is no overlay for [prompt] to label: paste the code
 * instead, or let the phone do the scanning.
 */
@Composable
actual fun rememberInviteScanner(prompt: String, onScanned: (String) -> Unit, onCameraDenied: (Boolean) -> Unit): () -> Unit =
    remember { { DesktopToasts.show("No camera on a computer: paste the code here, or scan it with your phone.") } }

internal actual fun openAppSettings(context: PlatformContext) {}
