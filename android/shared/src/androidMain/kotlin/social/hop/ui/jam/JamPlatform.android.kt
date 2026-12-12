package social.hop.ui.jam

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.OrientationEventListener
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.jam.JamManager

/** The player is laid into this activity's window while the activity is here (it outlives both). */
@Composable
internal actual fun JamPlayerHost(player: JamPlayer?) {
    val view = LocalView.current
    DisposableEffect(player, view) {
        val p = player
        p?.attachTo(view)
        onDispose { p?.detachFrom(view) }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal actual fun imeVisible(): Boolean = androidx.compose.foundation.layout.WindowInsets.isImeVisible

@Composable
internal actual fun windowWidthDp(): Int = LocalConfiguration.current.screenWidthDp

@Composable
internal actual fun JamEngineNotice(videoId: String?, modifier: androidx.compose.ui.Modifier) {}

/** Hides the status and navigation bars while [on] (swipe from an edge shows them for a moment). */
@Composable
internal actual fun ZenSystemBars(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on, view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        if (on && controller != null) {
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if (on) controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}

internal tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Full screen and the phone's turn. Turning the phone sideways while the video can be watched
 * ([eligible]) goes full screen; full screen holds the screen sideways (either way round), and
 * turning the phone upright again leaves it. Leaving with the button or Back while the phone is
 * still sideways keeps the screen upright until the phone is, so it doesn't spring straight
 * back. Tablets and other big screens don't go full screen on their own.
 */
@Composable
internal actual fun JamFullscreenRotation(m: JamManager, eligible: Boolean, pip: Boolean) {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() } ?: return
    val fullscreen by m.fullscreen.collectAsStateWithLifecycle()
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val phone = config.smallestScreenWidthDp < 600
    val st = remember { RotationState(activity.requestedOrientation) }

    LaunchedEffect(eligible) { if (!eligible && m.fullscreen.value) m.fullscreen.value = false }
    // Turned sideways (a change, not a screen that is wide anyway) while watching: full screen.
    LaunchedEffect(landscape) {
        val was = st.wasLandscape
        st.wasLandscape = landscape
        if (landscape && was == false && phone && eligible && !pip && !st.holdUpright) m.fullscreen.value = true
    }
    DisposableEffect(fullscreen) {
        // This effect's own value (the delegate would read the newest one in onDispose).
        val on = fullscreen
        if (on) {
            st.holdUpright = false
            if (activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE &&
                activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ) st.saved = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            if (on) {
                if (st.sideways && autoRotate(activity)) {
                    // Still held sideways: upright until the phone is.
                    st.holdUpright = true
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    activity.requestedOrientation = st.saved
                }
            }
        }
    }
    val hold = st.holdUpright
    DisposableEffect(fullscreen, hold) {
        if (!fullscreen && !hold) return@DisposableEffect onDispose {}
        st.seenSideways = landscape && !hold
        val listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN) return
                val upright = deg <= 25 || deg >= 335
                st.sideways = deg in 60..120 || deg in 240..300
                if (st.sideways) st.seenSideways = true
                if (!upright) return
                if (m.fullscreen.value && st.seenSideways) {
                    // Turned back upright: out of full screen (the screen follows the phone again).
                    st.sideways = false
                    m.fullscreen.value = false
                } else if (st.holdUpright && !m.fullscreen.value) {
                    st.holdUpright = false
                    activity.requestedOrientation = st.saved
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    // Gone (the Jam ended, the activity went): the screen turns freely again.
    DisposableEffect(Unit) {
        onDispose {
            if (m.fullscreen.value || st.holdUpright) activity.requestedOrientation = st.saved
        }
    }
}

private class RotationState(var saved: Int) {
    var wasLandscape: Boolean? = null
    var sideways = false
    var seenSideways = false
    /** Upright until the phone is (after leaving full screen with it still sideways). */
    var holdUpright by mutableStateOf(false)
}

/** Auto-rotate is on in the system settings. */
private fun autoRotate(activity: android.app.Activity): Boolean =
    android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
