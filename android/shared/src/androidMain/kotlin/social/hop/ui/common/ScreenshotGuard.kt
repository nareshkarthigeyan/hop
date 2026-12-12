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
 * Keeps a window secure while anything needs it (photos on screen, the backup words), counted per
 * window: the first [acquire] on a window turns it on, the last [release] on it turns it off. Everything
 * that sets the secure flag goes through this, so one screen leaving never unblocks another's.
 */
class ScreenshotGuard<W>(private val setSecure: (W, Boolean) -> Unit) {
    private val holders = HashMap<W, Int>()

    fun acquire(window: W) {
        val n = holders[window] ?: 0
        holders[window] = n + 1
        if (n == 0) setSecure(window, true)
    }

    fun release(window: W) {
        val n = holders[window] ?: return
        if (n <= 1) {
            holders.remove(window)
            setSecure(window, false)
        } else {
            holders[window] = n - 1
        }
    }
}

/** The app's guard: `FLAG_SECURE` blocks screenshots and screen recording, and blanks the app switcher preview. */
val PhotoShield = ScreenshotGuard<Window> { window, on ->
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

/**
 * While this is in the composition, screenshots of the window are blocked, if
 * Settings → Privacy → "Block screenshots of media" is on (it is off by default).
 * Put it wherever a photo is drawn.
 */
@Composable
actual fun ScreenshotProtected() {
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

@Composable
actual fun KeepOffScreenshots(active: Boolean) {
    val context = LocalContext.current
    DisposableEffect(active) {
        val window = (context as? Activity)?.window
        if (active && window != null) {
            PhotoShield.acquire(window)
            onDispose { PhotoShield.release(window) }
        } else {
            onDispose { }
        }
    }
}

internal tailrec fun Context.findWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.findWindow()
    else -> null
}
