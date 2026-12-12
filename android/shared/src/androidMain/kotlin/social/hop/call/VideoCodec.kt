package social.hop.call

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Call video: tall 9:16 portrait (432×768, both multiples of 16) at 15 fps (lighter on a busy phone, which keeps the audio steady), a keyframe every two seconds. A phone screen is about this shape, so it fills the other person's screen without bars. */
object VideoSpec {
    const val WIDTH = 432
    const val HEIGHT = 768
    const val FPS = 15
    const val KEYFRAME_SECONDS = 2
    const val START_KBPS = 800
    const val MIN_KBPS = 150
    const val MAX_KBPS = 1500
    const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
}

/** An encoded access unit in Annex B, SPS/PPS prepended on keyframes. */
typealias FrameSink = (frame: ByteArray, keyframe: Boolean, tsUs: Long) -> Unit

/**
 * H.264 encoder. Feed it with [input] (I420 planes, ByteBuffer mode) or draw into
 * [inputSurface] (surface mode). Output drains on its own thread.
 */
class H264Encoder(private val surfaceInput: Boolean, kbps: Int, private val sink: FrameSink) {
    private val codec = MediaCodec.createEncoderByType(VideoSpec.MIME)
    val inputSurface: Surface?
    private var config: ByteArray? = null
    @Volatile private var running = true
    private val drain: Thread

    init {
        fun format(withProfile: Boolean) = MediaFormat.createVideoFormat(VideoSpec.MIME, VideoSpec.WIDTH, VideoSpec.HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, if (surfaceInput) MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            setInteger(MediaFormat.KEY_FRAME_RATE, VideoSpec.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, VideoSpec.KEYFRAME_SECONDS)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            if (withProfile) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            }
        }
        val ok = runCatching { codec.configure(format(withProfile = true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }.isSuccess
        if (!ok) {
            // Some encoders reject an explicit profile; fall back to their defaults.
            // (A fresh format rather than MediaFormat.removeKey, which needs API 29.)
            codec.configure(format(withProfile = false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = if (surfaceInput) codec.createInputSurface() else null
        codec.start()
        drain = Thread(::drainLoop, "hop-h264-enc").apply { start() }
    }

    /** Copies one I420 frame of WIDTH×HEIGHT into the encoder. Drops it if the encoder is busy. */
    fun input(y: ByteArray, u: ByteArray, v: ByteArray, tsUs: Long) {
        if (!running) return
        val index = runCatching { codec.dequeueInputBuffer(0) }.getOrDefault(-1)
        if (index < 0) return
        val image = codec.getInputImage(index)
        if (image == null) {
            val buf = codec.getInputBuffer(index) ?: return
            buf.clear()
            // Fallback layout: NV12.
            buf.put(y)
            for (i in u.indices) { buf.put(u[i]); buf.put(v[i]) }
            codec.queueInputBuffer(index, 0, buf.position(), tsUs, 0)
            return
        }
        val w = VideoSpec.WIDTH
        val h = VideoSpec.HEIGHT
        copyPlane(image.planes[0], y, w, h)
        copyPlane(image.planes[1], u, w / 2, h / 2)
        copyPlane(image.planes[2], v, w / 2, h / 2)
        codec.queueInputBuffer(index, 0, w * h * 3 / 2, tsUs, 0)
    }

    private fun copyPlane(plane: android.media.Image.Plane, src: ByteArray, w: Int, h: Int) {
        val buf = plane.buffer
        val row = plane.rowStride
        val px = plane.pixelStride
        if (px == 1) {
            for (r in 0 until h) {
                buf.position(r * row)
                buf.put(src, r * w, w)
            }
        } else {
            for (r in 0 until h) {
                val base = r * row
                val s = r * w
                for (c in 0 until w) buf.put(base + c * px, src[s + c])
            }
        }
    }

    fun setBitrate(kbps: Int) {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, kbps.coerceIn(VideoSpec.MIN_KBPS, VideoSpec.MAX_KBPS) * 1000) }) }
    }

    fun requestKeyframe() {
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = runCatching { codec.dequeueOutputBuffer(info, 20_000) }.getOrDefault(MediaCodec.INFO_TRY_AGAIN_LATER)
            if (index < 0) continue
            val buf = codec.getOutputBuffer(index)
            if (buf != null && info.size > 0) {
                val bytes = ByteArray(info.size)
                buf.position(info.offset)
                buf.get(bytes)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    config = bytes
                } else {
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val out = if (key) (config ?: ByteArray(0)) + bytes else bytes
                    runCatching { sink(out, key, info.presentationTimeUs) }
                }
            }
            runCatching { codec.releaseOutputBuffer(index, false) }
        }
    }

    fun release() {
        running = false
        drain.join(500)
        runCatching { codec.stop() }
        runCatching { codec.release() }
        inputSurface?.release()
    }
}

/**
 * H.264 decoder onto a Surface. Frames are queued from any thread; decoding
 * starts at the first keyframe. [onSize] reports the picture size as it changes.
 */
class H264Decoder(private val surface: Surface, private val onSize: (Int, Int) -> Unit, private val needKeyframe: () -> Unit) {
    private val queue = ArrayBlockingQueue<Triple<ByteArray, Boolean, Long>>(30)
    private var codec: MediaCodec? = null
    @Volatile private var running = true
    private val thread = Thread(::loop, "hop-h264-dec").apply { start() }

    fun push(frame: ByteArray, keyframe: Boolean, tsUs: Long) {
        if (!running) return
        if (!queue.offer(Triple(frame, keyframe, tsUs))) {
            // Fell behind: start clean from the next keyframe.
            queue.clear()
            needKeyframe()
        }
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        var started = false
        var lastSize = 0 to 0
        while (running) {
            val item = queue.poll(20, TimeUnit.MILLISECONDS)
            if (item != null) {
                val (frame, key, ts) = item
                if (!started) {
                    if (!key) { needKeyframe(); continue }
                    codec = runCatching {
                        MediaCodec.createDecoderByType(VideoSpec.MIME).apply {
                            configure(MediaFormat.createVideoFormat(VideoSpec.MIME, VideoSpec.WIDTH, VideoSpec.HEIGHT), surface, null, 0)
                            start()
                        }
                    }.getOrNull() ?: return
                    started = true
                }
                val c = codec ?: return
                val index = runCatching { c.dequeueInputBuffer(10_000) }.getOrDefault(-1)
                if (index >= 0) {
                    val buf = c.getInputBuffer(index)
                    if (buf != null) {
                        buf.clear()
                        buf.put(frame, 0, minOf(frame.size, buf.capacity()))
                        c.queueInputBuffer(index, 0, minOf(frame.size, buf.capacity()), ts, 0)
                    }
                }
            }
            val c = codec ?: continue
            while (true) {
                val out = runCatching { c.dequeueOutputBuffer(info, 0) }.getOrDefault(MediaCodec.INFO_TRY_AGAIN_LATER)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    val w = if (f.containsKey("crop-right")) f.getInteger("crop-right") - f.getInteger("crop-left") + 1 else f.getInteger(MediaFormat.KEY_WIDTH)
                    val h = if (f.containsKey("crop-bottom")) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 else f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (lastSize != w to h) { lastSize = w to h; onSize(w, h) }
                    continue
                }
                if (out < 0) break
                runCatching { c.releaseOutputBuffer(out, true) }
            }
        }
    }

    fun release() {
        running = false
        thread.join(500)
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        codec = null
    }
}
