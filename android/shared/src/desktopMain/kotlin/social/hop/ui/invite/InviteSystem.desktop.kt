package social.hop.ui.invite

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import social.hop.platform.DesktopToasts
import social.hop.platform.PlatformContext

/** A computer has no camera step: paste the invite link or code instead. */
@Composable
actual fun rememberInviteScanner(onScanned: (String) -> Unit, onCameraDenied: (Boolean) -> Unit): () -> Unit =
    remember { { DesktopToasts.show("Paste the invite link here, or scan it with your phone.") } }

internal actual fun openAppSettings(context: PlatformContext) {}
