package social.hop.call

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/** Where a runtime permission stands after asking (or before, if it was already granted). */
enum class Access { Granted, Denied, Blocked }

/** A calm line on the call screen when the phone said no to the camera or microphone. */
data class CallNote(val device: Device, val blocked: Boolean) {
    enum class Device { Camera, Microphone }

    val text: String
        get() = when (device) {
            Device.Camera -> if (blocked) "Camera access is off for Hop, so this call is audio only." else "No camera access, so this call is audio only."
            Device.Microphone -> if (blocked) "Microphone access is off for Hop. Calls need it." else "Hop needs the microphone for calls."
        }
}

/** What a call can use, given what was asked for and what the phone allows. */
data class CallMedia(val canCall: Boolean, val video: Boolean, val note: CallNote?)

/**
 * Decides audio-only versus video from permission state. No microphone means no call;
 * no camera means the call goes ahead as audio only, with a note saying so.
 */
fun decideCallMedia(wantVideo: Boolean, mic: Access, camera: Access): CallMedia = when {
    mic != Access.Granted -> CallMedia(canCall = false, video = false, note = CallNote(CallNote.Device.Microphone, blocked = mic == Access.Blocked))
    wantVideo && camera != Access.Granted -> CallMedia(canCall = true, video = false, note = CallNote(CallNote.Device.Camera, blocked = camera == Access.Blocked))
    else -> CallMedia(canCall = true, video = wantVideo, note = null)
}

object CallPermissions {
    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun camera(context: Context) = granted(context, Manifest.permission.CAMERA)
    fun microphone(context: Context) = granted(context, Manifest.permission.RECORD_AUDIO)

    /**
     * Reads a permission after the system prompt answered. A refusal the system won't ask
     * about again (no rationale right after asking) is [Access.Blocked]: only Settings can undo it.
     */
    fun access(context: Context, permission: String, result: Map<String, Boolean>): Access = when {
        result[permission] ?: granted(context, permission) -> Access.Granted
        context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, permission) } == false -> Access.Blocked
        else -> Access.Denied
    }

    /**
     * Whether an incoming call may take over the screen of a locked phone. Android 14+ grants
     * this only to calling apps, and lets people turn it off; without it the call still rings
     * and shows as a heads-up notification with Answer and Decline.
     */
    fun canUseFullScreenIntent(context: Context): Boolean =
        android.os.Build.VERSION.SDK_INT < 34 ||
            context.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() != false

    /** Opens the system page where full-screen calls can be allowed for Hop. */
    fun openFullScreenIntentSettings(context: Context) {
        val intent = if (android.os.Build.VERSION.SDK_INT >= 34) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { openAppSettings(context) }
    }

    /** Opens Hop's page in the system settings, where permissions can be turned back on. */
    fun openAppSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
