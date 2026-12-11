package social.hop.platform

import androidx.compose.runtime.Composable

/** Runtime permissions Hop asks for (Android's names; the desktop has none to ask). */
object Permissions {
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val CAMERA = "android.permission.CAMERA"
    const val RECORD_AUDIO = "android.permission.RECORD_AUDIO"
}

/** Asks for one permission at a time; [onResult] gets whether it was granted. */
class PermissionRequest(private val ask: (String) -> Unit) {
    fun launch(permission: String) = ask(permission)
}

/** Android: the system permission dialog. Elsewhere everything counts as granted. */
@Composable
expect fun rememberPermissionRequest(onResult: (Boolean) -> Unit): PermissionRequest

expect fun hasPermission(context: PlatformContext, permission: String): Boolean

/** The system would show its "why" explanation (asked before and refused once). */
expect fun shouldShowRationale(context: PlatformContext, permission: String): Boolean

/** [context] is a screen (an Activity), so a permission dialog can show. */
expect fun isActivity(context: PlatformContext): Boolean

/** Hop is exempt from battery optimisation (Android); always true elsewhere. */
expect fun ignoringBatteryOptimizations(context: PlatformContext): Boolean
