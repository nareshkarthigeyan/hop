package social.hop.call

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.sin
import social.hop.data.fake.FakePeerMedia
import social.hop.data.model.CallMediaListener

/**
 * The demo network's friend on camera: a softly lit figure drawn into a real
 * H.264 encoder, so demo calls exercise the same decode path as real ones.
 */
class SyntheticPeerMedia : FakePeerMedia {
    override val providesVideo: Boolean get() = true
    @Volatile private var running = false
    private var encoder: H264Encoder? = null
    private var thread: Thread? = null

    override fun start(callId: String, video: Boolean, sink: CallMediaListener) {
        stop()
        running = true
        val enc = runCatching { H264Encoder(surfaceInput = true, kbps = VideoSpec.START_KBPS) { f, k, ts -> sink.onVideo(callId, f, k, ts) } }.getOrNull() ?: return
        encoder = enc
        thread = Thread({ drawLoop(enc) }, "hop-demo-peer").apply { start() }
    }

    override fun requestKeyframe() { encoder?.requestKeyframe() }

    private fun drawLoop(enc: H264Encoder) {
        val surface = enc.inputSurface ?: return
        val w = VideoSpec.WIDTH.toFloat()
        val h = VideoSpec.HEIGHT.toFloat()
        val bg = Paint().apply { shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(0xE9, 0xE2, 0xD6), Color.rgb(0xB9, 0xAE, 0x9C), Shader.TileMode.CLAMP) }
        val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(w * 0.75f, h * 0.18f, w * 0.7f, Color.argb(120, 255, 238, 214), Color.TRANSPARENT, Shader.TileMode.CLAMP) }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x3B, 0x4A, 0x5C) }
        val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xC8, 0x95, 0x72) }
        val hair = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x2B, 0x22, 0x1C) }
        val shelf = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x9C, 0x8D, 0x78) }
        val plant = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x5E, 0x7A, 0x55) }
        val start = System.nanoTime()
        val frameNs = 1_000_000_000L / VideoSpec.FPS
        var next = start
        while (running) {
            val t = (System.nanoTime() - start) / 1e9f
            val canvas: Canvas = runCatching { surface.lockCanvas(null) }.getOrNull() ?: break
            try {
                canvas.drawRect(0f, 0f, w, h, bg)
                canvas.drawRect(w * 0.06f, h * 0.30f, w * 0.38f, h * 0.315f, shelf)
                canvas.drawCircle(w * 0.16f, h * 0.27f, w * 0.06f, plant)
                canvas.drawCircle(w * 0.24f, h * 0.255f, w * 0.05f, plant)
                canvas.drawRect(0f, 0f, w, h, light)
                run {
                    val sway = sin(t * 0.9f) * w * 0.015f
                    val nod = sin(t * 1.7f) * h * 0.006f
                    val cx = w * 0.5f + sway
                    canvas.drawRoundRect(RectF(cx - w * 0.34f, h * 0.66f, cx + w * 0.34f, h * 1.1f), w * 0.2f, w * 0.2f, body)
                    canvas.drawRect(cx - w * 0.06f, h * 0.56f, cx + w * 0.06f, h * 0.68f, skin)
                    canvas.drawOval(RectF(cx - w * 0.15f, h * 0.36f + nod, cx + w * 0.15f, h * 0.62f + nod), skin)
                    canvas.drawArc(RectF(cx - w * 0.165f, h * 0.335f + nod, cx + w * 0.165f, h * 0.54f + nod), 180f, 180f, true, hair)
                }
            } finally {
                runCatching { surface.unlockCanvasAndPost(canvas) }
            }
            next += frameNs
            val sleepMs = (next - System.nanoTime()) / 1_000_000
            if (sleepMs > 0) Thread.sleep(sleepMs) else next = System.nanoTime()
        }
    }

    override fun stop() {
        running = false
        thread?.join(500)
        thread = null
        encoder?.release()
        encoder = null
    }
}
