package social.hop.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat

/** Renders compose content offscreen (no window) and writes PNGs: the desktop's screenshot harness. */
object Headless {
    val outDir: File = File(System.getProperty("hop.shots") ?: "build/shots").also { it.mkdirs() }

    private class Owner : LifecycleOwner, ViewModelStoreOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
        override val viewModelStore = ViewModelStore()
    }

    /**
     * Renders [content] at [width] x [height] dp (scale [scale]), letting background work land
     * for [settleMs], then calls [then] (a step, e.g. a navigation) and settles again.
     */
    fun shot(
        name: String,
        width: Int,
        height: Int,
        scale: Float = 2f,
        settleMs: Long = 2400,
        then: (() -> Unit)? = null,
        content: @Composable () -> Unit,
    ): File = runBlocking(Dispatchers.Main) {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.RESUMED
        val scene = ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale), coroutineContext = Dispatchers.Main) {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalViewModelStoreOwner provides owner) { content() }
        }
        try {
            var t = 0L
            suspend fun settle(ms: Long) {
                val end = t + ms
                while (t < end) {
                    t += 50
                    scene.render(t * 1_000_000)
                    withContext(Dispatchers.IO) { Thread.sleep(25) }
                }
            }
            settle(settleMs)
            if (then != null) {
                then()
                settle(settleMs)
            }
            val image = scene.render(t * 1_000_000)
            val file = File(outDir, "$name.png")
            file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            file
        } finally {
            runCatching { scene.close() } // a known detach-order quirk when tearing down mid-animation
            owner.viewModelStore.clear()
        }
    }
}
