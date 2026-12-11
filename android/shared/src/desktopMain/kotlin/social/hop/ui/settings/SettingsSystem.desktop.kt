package social.hop.ui.settings

import social.hop.platform.DesktopExit
import social.hop.platform.PlatformContext

actual fun restartApp(context: PlatformContext) = DesktopExit.restart()

internal actual fun fullScreenCallsAllowed(context: PlatformContext): Boolean = true

internal actual fun openFullScreenIntentSettings(context: PlatformContext) {}

/** The desktop shows notifications without asking (phase 2 adds them). */
internal actual fun notificationsAllowed(context: PlatformContext): Boolean = true

internal actual fun requestBatteryExemption(context: PlatformContext) {}
