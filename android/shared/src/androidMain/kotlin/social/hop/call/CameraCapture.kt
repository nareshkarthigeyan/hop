package social.hop.call

import android.content.Context
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.util.concurrent.Executors

/**
 * The phone's camera during a video call: a local preview plus upright I420
 * frames at [VideoSpec.FPS] for the encoder. Owns its own lifecycle so it runs
 * whether or not an activity is showing.
 */
class CameraCapture(private val context: Context, private val onFrame: (y: ByteArray, u: ByteArray, v: ByteArray, tsUs: Long) -> Unit) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "hop-camera") }
    private var provider: ProcessCameraProvider? = null
    // 16:9 like the video we send (upright it is 9:16), so the corner picture matches what they see.
    private val preview = Preview.Builder()
        .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build())
        .build()
    private val w = VideoSpec.WIDTH
    private val h = VideoSpec.HEIGHT
    private val yBuf = ByteArray(w * h)
    private val uBuf = ByteArray(w * h / 4)
    private val vBuf = ByteArray(w * h / 4)
    private var lastUs = 0L

    var front: Boolean = true
        private set

    init {
        ContextCompat.getMainExecutor(context).execute { registry.currentState = Lifecycle.State.CREATED }
    }

    /** Where the local preview draws; set by the call screen. */
    fun setPreview(surfaceProvider: Preview.SurfaceProvider?) {
        ContextCompat.getMainExecutor(context).execute { preview.surfaceProvider = surfaceProvider }
    }

    fun start(front: Boolean = this.front) {
        this.front = front
        // Binding without permission fails quietly and leaves a black picture; callers ask first.
        if (!CallPermissions.camera(context)) return
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val p = runCatching { future.get() }.getOrNull() ?: return@addListener
            provider = p
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val chosen = if (runCatching { p.hasCamera(selector) }.getOrDefault(false)) selector else CameraSelector.DEFAULT_BACK_CAMERA
            // Mirror only what really comes from the front camera: a phone without one falls back
            // to the back camera, whose picture must not be flipped.
            val mirror = chosen == CameraSelector.DEFAULT_FRONT_CAMERA
            analysis.setAnalyzer(executor) { image ->
                image.use {
                    val tsUs = it.imageInfo.timestamp / 1000
                    if (tsUs - lastUs < 1_000_000L / VideoSpec.FPS - 4_000) return@use
                    lastUs = tsUs
                    val planes = it.planes
                    Yuv.toUprightI420(
                        PlaneIn(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride),
                        PlaneIn(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride),
                        PlaneIn(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride),
                        it.width, it.height, it.imageInfo.rotationDegrees,
                        w, h, yBuf, uBuf, vBuf,
                        // The front camera's own preview is mirrored; send it mirrored too, so
                        // moving left looks the same on their screen as on yours.
                        mirror = mirror,
                    )
                    onFrame(yBuf, uBuf, vBuf, tsUs)
                }
            }
            runCatching {
                p.unbindAll()
                registry.currentState = Lifecycle.State.RESUMED
                p.bindToLifecycle(this, chosen, preview, analysis)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun flip() = start(!front)

    fun stop() {
        ContextCompat.getMainExecutor(context).execute {
            runCatching { provider?.unbindAll() }
            if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.CREATED
        }
    }

    fun release() {
        stop()
        ContextCompat.getMainExecutor(context).execute { registry.currentState = Lifecycle.State.DESTROYED }
        executor.shutdown()
    }
}
