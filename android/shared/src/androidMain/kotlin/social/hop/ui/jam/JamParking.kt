package social.hop.ui.jam

import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout

/**
 * A window for the Jam's player while no activity has one: a small private virtual display
 * of the app's own (no permission needed) showing a [Presentation]. A web view taken out of
 * every window stops its video, and the sound with it; in a window, even one nobody sees, it
 * plays on. Used only with background play, after the activity is gone (swiped from Recents).
 * Its frames are drawn into an [ImageReader] and dropped.
 */
internal class JamParking(private val app: Context) {
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var frame: FrameLayout? = null

    /** The parking window's content, made on first use; null if the phone refuses one. */
    fun frame(): FrameLayout? {
        frame?.let { return it }
        return runCatching {
            val dm = app.getSystemService(DisplayManager::class.java) ?: return null
            val r = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2)
            r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
            reader = r
            val d = dm.createVirtualDisplay("hop-jam", WIDTH, HEIGHT, DPI, r.surface, 0)
            display = d
            val f = FrameLayout(app)
            presentation = Presentation(app, d.display).apply {
                setContentView(f)
                show()
            }
            frame = f
            f
        }.onFailure {
            android.util.Log.w("HopJam", "No window to keep the Jam playing in: $it")
            release()
        }.getOrNull()
    }

    fun release() {
        runCatching { presentation?.dismiss() }
        display?.release()
        reader?.close()
        presentation = null
        display = null
        reader = null
        frame = null
    }

    companion object {
        const val WIDTH = 320
        const val HEIGHT = 180
        private const val DPI = 160
    }
}
