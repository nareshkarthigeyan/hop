package social.hop.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Keeps a window secure while anything needs it, however many photos are on screen:
 * the first [acquire] turns it on, the last [release] turns it off.
 */
class ScreenshotGuard<W>(private val setSecure: (W, Boolean) -> Unit) {
    private var holders = 0

    fun acquire(window: W) {
        if (holders++ == 0) setSecure(window, true)
    }

    fun release(window: W) {
        if (holders > 0 && --holders == 0) setSecure(window, false)
    }
}

/** The app's guard: `FLAG_SECURE` blocks screenshots and screen recording, and blanks the app switcher preview. */
val PhotoShield = ScreenshotGuard<Window> { window, on ->
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

/**
 * While this is in the composition, screenshots of the window are blocked, if
 * Settings → Privacy → "Block screenshots of photos" is on (it is by default).
 * Put it wherever a photo is drawn.
 */
@Composable
fun ScreenshotProtected() {
    val on by LocalAppContainer.current.blockPhotoScreenshots.collectAsStateWithLifecycle()
    val window = LocalContext.current.findWindow()
    DisposableEffect(on, window) {
        if (on && window != null) {
            PhotoShield.acquire(window)
            onDispose { PhotoShield.release(window) }
        } else {
            onDispose { }
        }
    }
}

private tailrec fun Context.findWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.findWindow()
    else -> null
}
