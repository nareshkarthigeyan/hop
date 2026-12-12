package social.hop.ui.invite

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.zxing.client.android.Intents
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions


/**
 * The QR scanner with its camera permission: returns what to call to scan.
 * [prompt] is what the camera overlay tells the person to point at; [onScanned] gets the raw
 * text; [onCameraDenied] reports whether the camera was refused.
 */
@Composable
actual fun rememberInviteScanner(prompt: String, onScanned: (String) -> Unit, onCameraDenied: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val words by androidx.compose.runtime.rememberUpdatedState(prompt)
    val scanned by androidx.compose.runtime.rememberUpdatedState(onScanned)
    val denied by androidx.compose.runtime.rememberUpdatedState(onCameraDenied)
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents == null && result.originalIntent?.hasExtra(Intents.Scan.MISSING_CAMERA_PERMISSION) == true) {
            denied(true)
        }
        result.contents?.let { scanned(it) }
    }
    fun launchScan() = scan.launch(
        ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt(words)
            .setBeepEnabled(false)
            .setOrientationLocked(true),
    )
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied(!granted)
        if (granted) launchScan()
    }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchScan()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }
}

internal actual fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
