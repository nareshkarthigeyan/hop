package social.hop.platform

import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat

@Composable
actual fun rememberPermissionRequest(onResult: (Boolean) -> Unit): PermissionRequest {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onResult)
    return remember(launcher) { PermissionRequest { launcher.launch(it) } }
}

actual fun hasPermission(context: PlatformContext, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

actual fun shouldShowRationale(context: PlatformContext, permission: String): Boolean =
    (context as? Activity)?.shouldShowRequestPermissionRationale(permission) == true

actual fun isActivity(context: PlatformContext): Boolean = context is Activity

actual fun ignoringBatteryOptimizations(context: PlatformContext): Boolean =
    social.hop.service.SyncController.isIgnoringBatteryOptimizations(context)
