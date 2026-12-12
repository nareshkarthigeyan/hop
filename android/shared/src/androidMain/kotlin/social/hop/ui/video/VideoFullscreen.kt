package social.hop.ui.video

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Real fullscreen for an embedded video. A web page's fullscreen button hands the WebView a view
 * to show ([show]); this puts it over everything in the activity, turns the phone to landscape,
 * and hides the system bars. [hide] undoes all of it and tells the page.
 */
class VideoFullscreen(private val activity: Activity) {
    private var view: View? = null
    private var callback: WebChromeClient.CustomViewCallback? = null
    private var savedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** Told when fullscreen starts (true) and ends (false). */
    var onChange: (Boolean) -> Unit = {}

    val active: Boolean get() = view != null

    fun show(video: View, done: WebChromeClient.CustomViewCallback) {
        if (view != null) {
            done.onCustomViewHidden()
            return
        }
        val decor = activity.window.decorView as? FrameLayout ?: run { done.onCustomViewHidden(); return }
        view = video
        callback = done
        savedOrientation = activity.requestedOrientation
        decor.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        Bars.hide(activity)
        onChange(true)
    }

    fun hide() {
        val v = view ?: return
        view = null
        (v.parent as? ViewGroup)?.removeView(v)
        callback?.onCustomViewHidden()
        callback = null
        activity.requestedOrientation = savedOrientation
        Bars.show(activity)
        onChange(false)
    }
}

/** Hides and restores the status and navigation bars. A swipe from the edge shows them briefly. */
object Bars {
    fun hide(activity: Activity) {
        val window = activity.window
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun show(activity: Activity) {
        val window = activity.window
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }
}
