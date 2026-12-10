package social.hop.ui

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.media.AnimatedImage
import social.hop.media.GifInfo
import social.hop.media.WebpMux

class AnimatedImageTest {
    /** A GIF's block structure with [delays] (hundredths of a second) and junk image data (never decoded here). */
    private fun gif(vararg delays: Int, w: Int = 40, h: Int = 30): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("GIF89a".toByteArray())
        o.write(byteArrayOf(w.toByte(), (w shr 8).toByte(), h.toByte(), (h shr 8).toByte(), 0x80.toByte(), 0, 0))
        o.write(ByteArray(6)) // global colour table, 2 colours
        // An application extension (looping), skipped.
        o.write(byteArrayOf(0x21, 0xFF.toByte(), 11)); o.write("NETSCAPE2.0".toByteArray()); o.write(byteArrayOf(3, 1, 0, 0, 0))
        for (d in delays) {
            o.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0, d.toByte(), (d shr 8).toByte(), 0, 0))
            o.write(byteArrayOf(0x2C, 0, 0, 0, 0, w.toByte(), 0, h.toByte(), 0, 0))
            o.write(byteArrayOf(2, 3, 1, 2, 3, 0))
        }
        o.write(0x3B)
        return o.toByteArray()
    }

    private fun chunk(id: String, data: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(id.toByteArray(Charsets.ISO_8859_1))
        o.write(byteArrayOf(data.size.toByte(), (data.size shr 8).toByte(), 0, 0))
        o.write(data)
        if (data.size % 2 == 1) o.write(0)
        return o.toByteArray()
    }

    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(ByteArray(0)) { a, b -> a + b }
        val n = body.size + 4
        return "RIFF".toByteArray() + byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), 0) + "WEBP".toByteArray() + body
    }

    @Test
    fun readsGifFrameDelays() {
        val info = GifInfo.parse(gif(5, 10, 0, 1))!!
        assertEquals(40, info.width)
        assertEquals(30, info.height)
        // 0 and 1 hundredths play as 100 ms, like browsers.
        assertEquals(listOf(50, 100, 100, 100), info.frames)
        assertTrue(AnimatedImage.isGif(gif(5)))
        assertTrue(AnimatedImage.isAnimated(gif(5, 5)))
        assertFalse(AnimatedImage.isAnimated(gif(5)))
        assertNull(GifInfo.parse("not a gif at all".toByteArray()))
        // Cut short: the frames read so far.
        val whole = gif(5, 5, 5)
        assertEquals(2, GifInfo.parse(whole.copyOf(whole.size - 12))?.frames?.size)
    }

    @Test
    fun planKeepsTheTimingAndCapsTheFrameRate() {
        // 20 frames of 20 ms at 10 fps: every 5 are folded into one 100 ms frame.
        val plan = GifInfo.plan(List(20) { 20 }, fps = 10, maxFrames = 150)
        assertEquals(4, plan.size)
        assertEquals(listOf(0, 100, 200, 300), plan.map { it.at })
        assertEquals(400, plan.sumOf { it.durationMs })
        // Slow frames are kept one for one.
        assertEquals(List(3) { 500 }, GifInfo.plan(List(3) { 500 }, 15, 150).map { it.durationMs })
        // A long GIF is spread over the frame budget and keeps its length.
        val long = GifInfo.plan(List(1000) { 70 }, 15, 150)
        assertTrue(long.size <= 150)
        assertEquals(70_000, long.sumOf { it.durationMs })
    }

    @Test
    fun muxesStillWebpsIntoAnAnimatedOne() {
        val lossy = riff(chunk("VP8 ", byteArrayOf(1, 2, 3)))
        val withAlpha = riff(chunk("VP8X", ByteArray(10)), chunk("ALPH", byteArrayOf(9, 9)), chunk("VP8 ", byteArrayOf(4, 5, 6, 7)), chunk("EXIF", byteArrayOf(1)))
        assertEquals(listOf("ALPH", "VP8 "), WebpMux.imageChunks(withAlpha)!!.map { it.first })
        assertNull(WebpMux.imageChunks("RIFF0000WEBPjunk".toByteArray()))

        val out = WebpMux.mux(listOf(lossy to 100, withAlpha to 250), 320, 200)!!
        assertTrue(AnimatedImage.isWebp(out))
        assertTrue(AnimatedImage.isAnimatedWebp(out))
        assertFalse(AnimatedImage.isAnimatedWebp(lossy))
        assertEquals(320 to 200, AnimatedImage.webpCanvas(out))
        // The RIFF size covers the rest of the file.
        val riffSize = (out[4].toInt() and 0xff) or ((out[5].toInt() and 0xff) shl 8) or ((out[6].toInt() and 0xff) shl 16)
        assertEquals(out.size - 8, riffSize)
        // Alpha flag set because a frame has an ALPH chunk; animation flag set.
        assertEquals(0x12, out[20].toInt() and 0xff)
        // Chunks in order: VP8X, ANIM, ANMF, ANMF; frame durations as given.
        val ids = ArrayList<String>()
        val durations = ArrayList<Int>()
        var i = 12
        while (i + 8 <= out.size) {
            val id = String(out, i, 4, Charsets.ISO_8859_1)
            val size = (out[i + 4].toInt() and 0xff) or ((out[i + 5].toInt() and 0xff) shl 8) or ((out[i + 6].toInt() and 0xff) shl 16)
            ids += id
            if (id == "ANMF") durations += (out[i + 20].toInt() and 0xff) or ((out[i + 21].toInt() and 0xff) shl 8)
            i += 8 + size + (size and 1)
        }
        assertEquals(out.size, i)
        assertEquals(listOf("VP8X", "ANIM", "ANMF", "ANMF"), ids)
        assertEquals(listOf(100, 250), durations)
        // The first frame's image data is carried unchanged.
        val first = out.copyOfRange(out.indexOf("ANMF") + 24, out.indexOf("ANMF") + 24 + 12)
        assertArrayEquals(chunk("VP8 ", byteArrayOf(1, 2, 3)), first)
        assertNotNull(WebpMux.mux(listOf(lossy to 0), 1, 1))
        assertNull(WebpMux.mux(listOf("nope".toByteArray() to 100), 10, 10))
    }

    private fun ByteArray.indexOf(s: String): Int {
        val p = s.toByteArray(Charsets.ISO_8859_1)
        return (0..size - p.size).first { i -> p.indices.all { this[i + it] == p[it] } }
    }
}
