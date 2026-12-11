package social.hop.call

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import social.hop.shared.R
import social.hop.data.model.CallState

/**
 * Picture-in-picture for video calls: leaving the app (home, recents) during a video call
 * shrinks it into a small window showing the other person (or whoever is talking in a group
 * call), with mute and hang-up buttons. Android 12+ enters it on its own (auto-enter); older
 * versions enter from `onUserLeaveHint`. MainActivity calls [sync], [onUserLeaveHint] and
 * [onModeChanged]; the call screen swaps to its compact layout while [active].
 */
object CallPip {
    /** True while the app is shown as a picture-in-picture window. */
    val active = MutableStateFlow(false)

    /** A video call that is up or coming up: leaving the app should shrink it, not hide it. */
    fun wanted(call: CallUi?): Boolean =
        call != null && !call.ended && call.video &&
            (call.state == CallState.Active || call.state == CallState.Connecting) &&
            (call.cameraOn || call.remoteCameraOn || call.isGroup)

    /** The window's shape: the remote picture's, within what the system allows (1:2.39 to 2.39:1). */
    fun aspect(call: CallUi?): Pair<Int, Int> {
        val (w, h) = call?.takeIf { !it.isGroup }?.remoteSize?.takeIf { it.first > 0 && it.second > 0 } ?: (9 to 16)
        val r = w.toFloat() / h
        return when {
            r < 1f / 2.39f -> 100 to 239
            r > 2.39f -> 239 to 100
            else -> w to h
        }
    }

    /** What [sync] last applied, so it only talks to the system when something changed. */
    private var applied: Triple<Boolean, Pair<Int, Int>, Boolean>? = null

    /** Keeps the activity's picture-in-picture settings in step with the call. */
    fun sync(activity: Activity, call: CallUi?) {
        if (Build.VERSION.SDK_INT < 26 || !supported(activity)) return
        val key = Triple(wanted(call), aspect(call), call?.muted == true)
        if (key == applied) return
        applied = key
        runCatching { activity.setPictureInPictureParams(params(activity, call)) }
    }

    /** Someone else (a Jam) set the activity's settings: apply mine again next time. */
    fun invalidate() {
        applied = null
    }

    /** Android 8–11: the user is leaving the app; shrink a video call into a window. */
    fun onUserLeaveHint(activity: Activity, call: CallUi?) {
        if (Build.VERSION.SDK_INT < 26 || Build.VERSION.SDK_INT >= 31 || !supported(activity) || !wanted(call)) return
        runCatching { activity.enterPictureInPictureMode(params(activity, call)) }
    }

    fun onModeChanged(inPip: Boolean, calls: CallManager) {
        active.value = inPip
        // The window shows the call screen, never whatever was behind its "Return to call" bar.
        if (inPip) calls.minimized.value = false
    }

    private fun supported(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    @RequiresApi(26)
    private fun params(context: Context, call: CallUi?): PictureInPictureParams {
        val (w, h) = aspect(call)
        val muted = call?.muted == true
        val b = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(w, h))
            .setActions(
                listOf(
                    action(context, if (muted) R.drawable.ic_call_mic_off else R.drawable.ic_call_mic, if (muted) "Unmute" else "Mute", CallActionReceiver.ACTION_TOGGLE_MUTE),
                    action(context, R.drawable.ic_call_end, "Hang up", CallActionReceiver.ACTION_HANG_UP),
                ),
            )
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(wanted(call)).setSeamlessResizeEnabled(true)
        return b.build()
    }

    @RequiresApi(26)
    private fun action(context: Context, icon: Int, title: String, what: String): RemoteAction {
        val intent = PendingIntent.getBroadcast(
            context,
            what.hashCode(),
            Intent(context, CallActionReceiver::class.java).setAction(what),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return RemoteAction(Icon.createWithResource(context, icon), title, title, intent)
    }
}
