package social.hop.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

@Composable
actual fun rememberPermissionRequest(onResult: (Boolean) -> Unit): PermissionRequest {
    val result = rememberUpdatedState(onResult)
    return remember { PermissionRequest { result.value(true) } }
}

actual fun hasPermission(context: PlatformContext, permission: String): Boolean = true

actual fun shouldShowRationale(context: PlatformContext, permission: String): Boolean = false

actual fun isActivity(context: PlatformContext): Boolean = false

actual fun ignoringBatteryOptimizations(context: PlatformContext): Boolean = true
