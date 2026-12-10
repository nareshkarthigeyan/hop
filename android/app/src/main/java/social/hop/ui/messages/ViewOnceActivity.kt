package social.hop.ui.messages

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.HopApp
import social.hop.service.ViewOnceCenter
import social.hop.ui.theme.HopTheme

/**
 * chat lane (#121): the one-time viewer. Its window is secure (no screenshots, no screen
 * recording or casting of its pixels, a blank Recents thumbnail), it refuses to open while the
 * screen goes to another display, and on Android 14+ a capture attempt is reported to the sender.
 * The photo is decoded straight from memory (no image loader, so no disk cache), shown once, and
 * the bitmap is cleared and recycled when the viewer closes or goes to the background.
 */
class ViewOnceActivity : ComponentActivity() {
    private var photo by mutableStateOf<Bitmap?>(null)
    private var note by mutableStateOf<String?>(null)
    private var from by mutableStateOf("")
    private var chat = ""
    private var id = ""
    private val captureCallback: Any? =
        if (Build.VERSION.SDK_INT >= 34) Activity.ScreenCaptureCallback { reportCapture() } else null

    override fun onCreate(savedInstanceState: Bundle?) {
        secure(window)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        super.onCreate(savedInstanceState)
        chat = intent.getStringExtra(EXTRA_CHAT).orEmpty()
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        setContent { HopTheme(darkTheme = true) { ViewOnceViewer(photo, from, note) { finish() } } }
        // A restored viewer (process death, rotation) never opens again: it was spent.
        if (savedInstanceState != null) { finish(); return }
        val container = (application as? HopApp)?.container ?: run { finish(); return }
        if (castingElsewhere(this)) {
            note = "Stop casting or screen sharing to open this."
            return
        }
        lifecycleScope.launch {
            val item = runCatching { container.backend.chatMessages(chat, 300).firstOrNull { it.id == id } }.getOrNull()
            val opened = item?.let { container.viewOnce.open(chat, it) }
            when (opened) {
                is ViewOnceCenter.Opened.Photo -> {
                    val bytes = opened.bytes
                    photo = withContext(Dispatchers.Default) {
                        try {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } finally {
                            bytes.fill(0)
                        }
                    }
                    if (photo == null) note = "This photo couldn't be shown."
                }
                ViewOnceCenter.Opened.NotYet -> note = "Still arriving. Try again in a moment."
                else -> note = "This was already opened."
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT >= 34) registerScreenCaptureCallback(mainExecutor, captureCallback as Activity.ScreenCaptureCallback)
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= 34) unregisterScreenCaptureCallback(captureCallback as Activity.ScreenCaptureCallback)
        super.onStop()
        // Leaving the viewer ends the viewing.
        if (photo != null) finish()
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        val p = photo ?: return
        photo = null
        runCatching { if (p.isMutable) p.eraseColor(0) }
        p.recycle()
    }

    private fun reportCapture() {
        val container = (application as? HopApp)?.container ?: return
        container.scope.launch { container.viewOnce.captured(chat, id) }
    }

    companion object {
        const val EXTRA_CHAT = "chat"
        const val EXTRA_ID = "id"
        const val EXTRA_FROM = "from"

        /** No screenshots, recordings or casts of this window, and a blank Recents thumbnail. */
        fun secure(window: Window) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }

        /** The screen is also going to a presentation display (casting, a wired screen). */
        fun castingElsewhere(context: Context): Boolean =
            (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.isNotEmpty() == true

        fun intent(context: Context, chat: String, id: String, from: String): Intent =
            Intent(context, ViewOnceActivity::class.java)
                .putExtra(EXTRA_CHAT, chat).putExtra(EXTRA_ID, id).putExtra(EXTRA_FROM, from)
                .addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
