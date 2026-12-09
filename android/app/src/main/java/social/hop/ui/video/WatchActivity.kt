package social.hop.ui.video

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import social.hop.MainActivity
import social.hop.links.LinkKind
import social.hop.links.YouTube
import social.hop.ui.Routes

/**
 * A YouTube video played in the app, full screen: the player with all of YouTube's own controls fills a
 * landscape screen with the system bars out of the way. Back (or leaving the app) does not stop it: it
 * shrinks to a picture-in-picture mini player that keeps playing, and the mini player's X closes it. Tap
 * the mini player to bring the full screen back.
 *
 * The player is a classic WebView in a classic view hierarchy: inside the app's Compose screens its video
 * frames did not show, only the sound played.
 */
class WatchActivity : ComponentActivity() {
    private lateinit var kind: LinkKind.YouTubeVideo
    private lateinit var fullscreen: VideoFullscreen
    private var web: WebView? = null

    /** The video is in the mini player, or was when the screen stopped. */
    private var wasMini = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = YouTube.cleanId(intent.getStringExtra(EXTRA_ID))
        if (id == null) {
            finish()
            return
        }
        val start = intent.getIntExtra(EXTRA_START, 0).coerceAtLeast(0)
        kind = LinkKind.YouTubeVideo(YouTube.watch(id, start), id, start)

        // Full screen: landscape, over the cutout, bars hidden, screen kept awake.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.also { it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        fullscreen = VideoFullscreen(this)

        val webView = YouTubeWebView.create(this, kind, fullscreen, onBrowse = ::openInBrowser)
        web = webView
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            },
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreen.active -> fullscreen.hide() // the player's own fullscreen: out of that first
                    !enterMiniPlayer() -> finish() // no mini player on this phone: Back just ends the video
                }
            }
        })
        syncPip()
        Bars.hide(this)
    }

    // ---- the mini player (picture-in-picture) ----

    private fun pipSupported() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        // Android 12+ shrinks on its own when the user leaves the app; older versions use onUserLeaveHint.
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(true)
        return b.build()
    }

    private fun syncPip() {
        if (pipSupported()) runCatching { setPictureInPictureParams(pipParams()) }
    }

    /** Shrinks the video into the mini player. False if the phone has none. */
    private fun enterMiniPlayer(): Boolean = pipSupported() && runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && !isFinishing) enterMiniPlayer()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            wasMini = true
        } else if (wasMini && lifecycle.currentState == Lifecycle.State.CREATED) {
            // Not brought back to full screen, so the mini player's X was tapped: the video is done.
            finish() // just this screen: Hop itself stays where it was
        } else {
            // Brought back to full screen: from here, locking the phone or leaving pauses as usual.
            wasMini = false
        }
    }

    // ---- playback follows the screen ----

    override fun onStart() {
        super.onStart()
        web?.onResume()
    }

    override fun onStop() {
        super.onStop()
        if (wasMini && !isInPictureInPictureMode) {
            // The mini player was closed (or the phone left it for good): end the video and the screen.
            finish() // just this screen: Hop itself stays where it was
        } else if (!isInPictureInPictureMode) {
            // In the background with no mini player, the video stops.
            web?.onPause()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The bars come back after a system dialog or a swipe from the edge; keep them out of the way.
        if (hasFocus && !isInPictureInPictureMode) Bars.hide(this)
    }

    override fun onDestroy() {
        if (::fullscreen.isInitialized) fullscreen.hide()
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            YouTubeWebView.release(it)
        }
        web = null
        super.onDestroy()
    }

    /** A link inside the player goes to the app's own browser. */
    private fun openInBrowser(url: String) {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_ROUTE, Routes.browser(url))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
        finish()
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_START = "start"

        fun intent(context: Context, id: String, start: Int = 0): Intent =
            Intent(context, WatchActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_START, start.coerceAtLeast(0))
    }
}
