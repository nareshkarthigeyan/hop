package social.hop.jam

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import social.hop.data.model.Jam
import java.lang.ref.WeakReference

/**
 * Picture-in-picture for a Jam: leaving the app (home, recents, another app) while the Jam is
 * playing shrinks the app into a small window that shows only the Jam's player, so the video
 * and its sound go on where the user can see them. Android 12+ enters it on its own
 * (auto-enter); older versions enter from `onUserLeaveHint`. A call's picture-in-picture
 * ([social.hop.call.CallPip]) comes first: MainActivity decides which one owns the window.
 *
 * In the Play build (or with "Keep playing in the background" off) this is the only way a Jam
 * plays outside the app: YouTube's embedded player may not play while it can't be seen, so with
 * the window closed (or the screen off) the player pauses on this phone
 * ([social.hop.ui.jam.JamPlayer.suspend]); the room plays on. Elsewhere it plays on when the
 * window closes too, like a music app ([JamPlayback], [JamPlaybackService]).
 */
object JamPip {
    /** True while the app is a picture-in-picture window for the Jam. */
    val active = MutableStateFlow(false)

    /**
     * A Jam is playing something in video mode: leaving the app should shrink it, not hide it.
     * In audio mode there is nothing to watch: it plays on behind the media notification
     * (or, in the Play build, pauses on this phone like any hidden player).
     */
    fun wanted(j: Jam?, mode: JamMode): Boolean = mode == JamMode.Video && j != null && j.playing && j.currentTrack != null

    /** What was last given to which activity: a recreated activity starts with none of it. */
    private var applied: Pair<WeakReference<Activity>, Boolean>? = null

    /** Keeps the activity's picture-in-picture settings in step with the Jam. */
    fun sync(activity: Activity, j: Jam?, mode: JamMode) {
        if (Build.VERSION.SDK_INT < 26 || !supported(activity)) return
        val w = wanted(j, mode)
        if (applied?.let { (to, was) -> to.get() === activity && was == w } == true) return
        applied = WeakReference(activity) to w
        runCatching { activity.setPictureInPictureParams(params(w)) }
    }

    /** Someone else (a call) set the activity's settings: apply mine again next time. */
    fun invalidate() {
        applied = null
    }

    /** Android 8–11: the user is leaving the app; shrink a playing Jam into a window. */
    fun onUserLeaveHint(activity: Activity, j: Jam?, mode: JamMode) {
        if (Build.VERSION.SDK_INT < 26 || Build.VERSION.SDK_INT >= 31 || !supported(activity) || !wanted(j, mode)) return
        runCatching { activity.enterPictureInPictureMode(params(true)) }
    }

    fun onModeChanged(inPip: Boolean) {
        active.value = inPip
    }

    private fun supported(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    @RequiresApi(26)
    private fun params(wanted: Boolean): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(wanted).setSeamlessResizeEnabled(true)
        return b.build()
    }
}
