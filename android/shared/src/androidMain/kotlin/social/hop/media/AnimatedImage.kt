package social.hop.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import social.hop.data.model.ImageInput
import social.hop.data.model.Limits

/**
 * GIFs and other moving pictures, sent so they keep moving.
 *
 * The wire only knows WebP, JPEG and PNG (a GIF would fail older phones' checks), so a GIF is
 * re-encoded as an *animated WebP*: still `image/webp`, the same size limits as a photo, and
 * a phone that can't animate it (Hop 0.6, or Android below 9) shows its first frame. Android
 * has no animated WebP encoder, so each frame is encoded as a still WebP and the frames are
 * put together here ([WebpMux]). Nothing leaves the phone to make it: no GIF service is used.
 */
object AnimatedImage {
    /** Longest edges tried, then frame rates, until the result fits [Limits.IMAGE_MAX_BYTES]. */
    private val EDGES = listOf(480, 360, 280, 200)
    private val QUALITIES = listOf(70, 55, 40)
    private val FPS = listOf(15, 10, 6)
    const val MAX_FRAMES = 150

    fun isGif(b: ByteArray): Boolean = b.size >= 6 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte()

    fun isWebp(b: ByteArray): Boolean = b.size >= 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP"

    /** An animated WebP: the VP8X chunk's animation flag. */
    fun isAnimatedWebp(b: ByteArray): Boolean =
        isWebp(b) && b.size >= 21 && String(b, 12, 4, Charsets.ISO_8859_1) == "VP8X" && (b[20].toInt() and 0x02) != 0

    /** Worth keeping as a moving picture: a GIF with more than one frame, or an animated WebP. */
    fun isAnimated(b: ByteArray): Boolean = isAnimatedWebp(b) || (isGif(b) && GifInfo.parse(b)?.let { it.frames.size > 1 } == true)

    /**
     * [bytes] (a GIF or an animated WebP) ready to send: an animated WebP within the photo limits,
     * with a still preview. An animated WebP that already fits is sent as it is. Null when it can't
     * be read or made small enough; the caller then sends it as a still photo.
     */
    fun prepare(bytes: ByteArray, limit: Int = Limits.IMAGE_MAX_BYTES): ImageInput? {
        if (isAnimatedWebp(bytes)) {
            val first = ImageCodec.decodeBytes(bytes, Limits.IMAGE_LONG_EDGE) ?: return null
            val (w, h) = webpCanvas(bytes) ?: (first.width to first.height)
            if (bytes.size <= limit && max(w, h) <= 4096) return ImageInput(bytes, preview(first), w, h, "image/webp")
            return null // too big, and Android can't step through its frames: a still instead
        }
        if (!isGif(bytes)) return null
        val info = GifInfo.parse(bytes) ?: return null
        @Suppress("DEPRECATION")
        val movie = android.graphics.Movie.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val mw = movie.width().takeIf { it > 0 } ?: info.width
        val mh = movie.height().takeIf { it > 0 } ?: info.height
        if (mw <= 0 || mh <= 0) return null
        for (edge in EDGES) {
            val (w, h) = ImageBudget.fitWithin(mw, mh, edge)
            for (fps in FPS) {
                val plan = GifInfo.plan(info.frames, fps, MAX_FRAMES)
                val frames = render(movie, plan, mw, mh, w, h)
                for (q in QUALITIES) {
                    val stills = frames.map { (bmp, ms) -> ImageCodec.webp(bmp, q) to ms }
                    val out = WebpMux.mux(stills, w, h) ?: continue
                    if (out.size <= limit) return ImageInput(out, preview(frames.first().first), w, h, "image/webp")
                    // Far too big at this size: skip the lower qualities and frame rates.
                    if (out.size > limit * 4) break
                }
            }
        }
        return null
    }

    /** The canvas size of an animated WebP (VP8X). */
    fun webpCanvas(b: ByteArray): Pair<Int, Int>? {
        if (!isAnimatedWebp(b) || b.size < 30) return null
        fun u24(at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or ((b[at + 2].toInt() and 0xff) shl 16)
        return (u24(24) + 1) to (u24(27) + 1)
    }

    private fun preview(first: Bitmap): ByteArray =
        ImageBudget.encodePreview(first.width, first.height) { tw, th, q -> ImageCodec.webp(Bitmap.createScaledBitmap(first, tw, th, true), q) }.bytes

    @Suppress("DEPRECATION")
    private fun render(movie: android.graphics.Movie, plan: List<GifInfo.Shot>, mw: Int, mh: Int, w: Int, h: Int): List<Pair<Bitmap, Int>> =
        plan.map { shot ->
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.scale(w.toFloat() / mw, h.toFloat() / mh)
            // Just inside the frame, so a boundary never rounds to the frame before.
            val end = movie.duration()
            movie.setTime(if (end > 1) (shot.at + 1).coerceAtMost(end - 1) else 0)
            movie.draw(canvas, 0f, 0f)
            bmp to shot.durationMs
        }
}

/** What a GIF holds: its size and each frame's delay, read from its blocks (pure, unit-tested). */
class GifInfo(val width: Int, val height: Int, val frames: List<Int>) {
    /** A frame to render: the time to show ([at], ms from the start) and how long it lasts. */
    data class Shot(val at: Int, val durationMs: Int)

    companion object {
        /** Browsers show delays under 20 ms as 100 ms; so does this. */
        fun delayMs(centis: Int): Int = if (centis < 2) 100 else centis * 10

        /** Checks that the block at [start] is complete (throws if it runs past the end). */
        private fun blockEnd(b: ByteArray, start: Int): Int {
            fun u8(i: Int) = b[i].toInt() and 0xff
            var i = start
            fun subBlocks() {
                while (true) {
                    val n = u8(i); i++
                    if (n == 0) break
                    i += n
                    if (i > b.size) throw IndexOutOfBoundsException()
                }
            }
            when (u8(i)) {
                0x21 -> { u8(i + 1); i += 2; subBlocks() }
                0x2C -> {
                    val p = u8(i + 9)
                    i += 10
                    if (p and 0x80 != 0) i += 3 * (1 shl ((p and 7) + 1))
                    u8(i); i++
                    subBlocks()
                }
                else -> i++
            }
            return i
        }

        fun parse(b: ByteArray): GifInfo? = runCatching {
            if (b.size < 13 || String(b, 0, 3, Charsets.ISO_8859_1) != "GIF") return null
            fun u8(i: Int) = b[i].toInt() and 0xff
            fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
            val w = u16(6)
            val h = u16(8)
            val packed = u8(10)
            var i = 13
            if (packed and 0x80 != 0) i += 3 * (1 shl ((packed and 7) + 1))
            val frames = ArrayList<Int>()
            var delay = 0
            fun skipSubBlocks() {
                while (true) {
                    val n = u8(i); i++
                    if (n == 0) break
                    i += n
                }
            }
            loop@ while (i < b.size) {
                // Damaged or cut short: keep the frames read so far.
                if (runCatching { u8(i) }.isFailure) break
                runCatching { blockEnd(b, i) }.getOrNull() ?: break
                when (u8(i)) {
                    0x21 -> {
                        val label = u8(i + 1)
                        i += 2
                        if (label == 0xF9 && u8(i) >= 4) delay = u16(i + 2)
                        skipSubBlocks()
                    }
                    0x2C -> {
                        val p = u8(i + 9)
                        i += 10
                        if (p and 0x80 != 0) i += 3 * (1 shl ((p and 7) + 1))
                        i++ // LZW minimum code size
                        skipSubBlocks()
                        frames += delayMs(delay)
                        delay = 0
                    }
                    0x3B -> break@loop
                    else -> break@loop // damaged: keep the frames read so far
                }
            }
            if (frames.isEmpty() || w <= 0 || h <= 0) null else GifInfo(w, h, frames)
        }.getOrNull()

        /**
         * Which moments to render: one per frame, but frames shorter than 1/[fps] s are folded into
         * the one before (their time is kept, so the speed is right), and at most [maxFrames].
         */
        fun plan(delays: List<Int>, fps: Int, maxFrames: Int): List<Shot> {
            val minGap = 1000 / fps
            val total = delays.sum()
            // Too many frames even at this rate: spread the budget evenly over the whole loop.
            val gap = max(minGap, if (total / minGap > maxFrames) (total.toDouble() / maxFrames).roundToInt() else minGap)
            val out = ArrayList<Shot>()
            var t = 0
            var start = 0
            var acc = 0
            delays.forEachIndexed { idx, d ->
                if (acc == 0) start = t
                acc += d
                t += d
                if (acc >= gap || idx == delays.lastIndex) {
                    out += Shot(start, acc)
                    acc = 0
                }
            }
            return out
        }
    }
}

/**
 * Builds an animated WebP from still WebPs (RIFF container: VP8X, ANIM, then one ANMF per frame
 * carrying that frame's ALPH and VP8/VP8L chunks). Pure byte work, unit-tested.
 */
object WebpMux {
    /** [frames]: (a still WebP of exactly [w]×[h], duration in ms). Null if a frame isn't a WebP. */
    fun mux(frames: List<Pair<ByteArray, Int>>, w: Int, h: Int, loops: Int = 0): ByteArray? {
        if (frames.isEmpty() || w !in 1..16384 || h !in 1..16384) return null
        var alpha = false
        val bodies = frames.map { (webp, ms) ->
            val chunks = imageChunks(webp) ?: return null
            if (chunks.any { it.first == "ALPH" || it.first == "VP8L" }) alpha = true
            val body = ByteArrayOutputStream()
            body.write(u24(0)); body.write(u24(0)) // frame x/2, y/2
            body.write(u24(w - 1)); body.write(u24(h - 1))
            body.write(u24(ms.coerceIn(1, 0xFFFFFF)))
            body.write(0x02) // no blending (each frame is the full picture), no disposal
            chunks.forEach { (id, data) -> body.write(chunk(id, data)) }
            body.toByteArray()
        }
        val out = ByteArrayOutputStream()
        val vp8x = ByteArray(10)
        vp8x[0] = (0x02 or if (alpha) 0x10 else 0).toByte()
        u24(w - 1).copyInto(vp8x, 4)
        u24(h - 1).copyInto(vp8x, 7)
        out.write(chunk("VP8X", vp8x))
        out.write(chunk("ANIM", byteArrayOf(0, 0, 0, 0, (loops and 0xff).toByte(), ((loops shr 8) and 0xff).toByte())))
        bodies.forEach { out.write(chunk("ANMF", it)) }
        val payload = out.toByteArray()
        val file = ByteArrayOutputStream()
        file.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        file.write(u32(payload.size + 4))
        file.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        file.write(payload)
        return file.toByteArray()
    }

    /** The image chunks of a still WebP: VP8 or VP8L alone, or ALPH + VP8 inside an extended file. */
    fun imageChunks(webp: ByteArray): List<Pair<String, ByteArray>>? {
        if (webp.size < 20 || String(webp, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(webp, 8, 4, Charsets.ISO_8859_1) != "WEBP") return null
        val out = ArrayList<Pair<String, ByteArray>>()
        var i = 12
        while (i + 8 <= webp.size) {
            val id = String(webp, i, 4, Charsets.ISO_8859_1)
            val size = (webp[i + 4].toInt() and 0xff) or ((webp[i + 5].toInt() and 0xff) shl 8) or
                ((webp[i + 6].toInt() and 0xff) shl 16) or ((webp[i + 7].toInt() and 0xff) shl 24)
            if (size < 0 || i + 8 + size > webp.size) return null
            if (id == "ALPH" || id == "VP8 " || id == "VP8L") out += id to webp.copyOfRange(i + 8, i + 8 + size)
            i += 8 + size + (size and 1)
        }
        return if (out.any { it.first == "VP8 " || it.first == "VP8L" }) out else null
    }

    private fun chunk(id: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + data.size + 1)
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        out.write(u32(data.size))
        out.write(data)
        if (data.size and 1 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun u24(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(), ((v shr 16) and 0xff).toByte())
    private fun u32(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(), ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte())
}
