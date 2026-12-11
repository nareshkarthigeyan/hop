package social.hop.data.fake

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural photographs for the demo network, encoded as PNG in plain Kotlin so
 * FakeBackend runs on the JVM (unit tests) as well as on the phone. Soft scenes,
 * no noise: they compress well and look like quiet photos once scaled.
 */
internal object FakeImages {

    enum class Scene { Fog, Rain, Kiln, Path, Sky, Bread, Harbour, Bowls }

    fun png(scene: Scene, width: Int, height: Int, variant: Int = 0): ByteArray {
        val rgb = ByteArray(width * height * 3)
        for (y in 0 until height) {
            val v = y / (height - 1f).coerceAtLeast(1f)
            for (x in 0 until width) {
                val u = x / (width - 1f).coerceAtLeast(1f)
                val c = pixel(scene, u, v, width.toFloat() / height, variant)
                val i = (y * width + x) * 3
                rgb[i] = c.r.toByte()
                rgb[i + 1] = c.g.toByte()
                rgb[i + 2] = c.b.toByte()
            }
        }
        return encodePng(width, height, rgb)
    }

    private class C(val r: Int, val g: Int, val b: Int)

    private fun mix(a: Int, b: Int, t: Float): Int = (a + (b - a) * t.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
    private fun mix(a: C, b: C, t: Float) = C(mix(a.r, b.r, t), mix(a.g, b.g, t), mix(a.b, b.b, t))
    private fun hex(h: Int) = C((h shr 16) and 0xFF, (h shr 8) and 0xFF, h and 0xFF)
    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    /** Soft disc: 1 inside radius [r] around (cx, cy), fading over [soft]. Aspect-corrected. */
    private fun disc(u: Float, v: Float, cx: Float, cy: Float, r: Float, aspect: Float, soft: Float = 0.01f): Float {
        val dx = (u - cx) * aspect
        val dy = v - cy
        val d = sqrt(dx * dx + dy * dy)
        return 1f - smooth(r - soft, r + soft, d)
    }

    private fun pixel(scene: Scene, u: Float, v: Float, aspect: Float, variant: Int): C = when (scene) {
        Scene.Fog, Scene.Harbour -> {
            val sky = mix(hex(0xC9CCCB), hex(0x9EA4A6), v)
            var c = sky
            // Distant hills, barely there.
            val hill = 0.55f + 0.05f * sin(u * 7f + variant) + 0.03f * sin(u * 17f)
            c = mix(c, hex(0x8E9597), smooth(hill - 0.01f, hill + 0.03f, v) * 0.6f)
            // Water.
            c = mix(c, mix(hex(0x8B9295), hex(0x6F777B), (v - 0.68f) * 3f), smooth(0.67f, 0.69f, v))
            // Ripples.
            if (v > 0.7f) c = mix(c, hex(0xA3A9AB), (0.5f + 0.5f * sin(v * 220f + u * 9f)) * 0.12f)
            // The one red buoy.
            val buoy = disc(u, v, 0.64f, 0.76f, 0.018f, aspect)
            c = mix(c, hex(0xD8432A), buoy)
            if (scene == Scene.Harbour) {
                val mast = if (abs(u - 0.3f) < 0.004f && v in 0.42f..0.72f) 1f else 0f
                c = mix(c, hex(0x4A5154), mast * 0.8f)
            }
            c
        }
        Scene.Rain -> {
            var c = mix(hex(0x5D6B73), hex(0x323B41), v)
            val roof = smooth(0.62f, 0.64f, v + 0.08f * sin(u * 40f))
            c = mix(c, hex(0x8A8F8C), roof * 0.7f)
            val streak = 0.5f + 0.5f * sin(u * 310f + v * 40f + variant)
            c = mix(c, hex(0xB7C3C9), max(0f, streak - 0.8f) * 1.6f * (1 - roof))
            c
        }
        Scene.Kiln, Scene.Bowls -> {
            var c = mix(hex(0x3A2A22), hex(0x6B4634), v)
            val glow = disc(u, v, 0.5f, 0.35f, 0.5f, aspect, soft = 0.35f)
            c = mix(c, hex(0xE08A4E), glow * 0.55f)
            val n = if (scene == Scene.Bowls) 3 else 2
            for (i in 0 until n) {
                val cx = (i + 1f) / (n + 1f)
                val body = disc(u, v, cx, 0.68f, 0.13f, aspect, soft = 0.008f) * (if (v > 0.6f) 1f else 0f)
                val glaze = listOf(hex(0x5E8C8A), hex(0xC9B79C), hex(0x8C3B2E))[(i + variant) % 3]
                c = mix(c, mix(glaze, hex(0x2B2220), (v - 0.6f) * 2.5f), body)
            }
            c
        }
        Scene.Path -> {
            var c = mix(hex(0xDCE3D2), hex(0xA8BC8F), v)
            val path = abs(u - 0.5f - (v - 1f) * 0.15f) < 0.04f + (v - 0.45f) * 0.22f
            c = mix(c, hex(0x5E7B4C), smooth(0.45f, 0.6f, v) * 0.8f)
            if (path && v > 0.45f) c = mix(c, hex(0xC9B994), 0.85f)
            for (k in 0 until 5) {
                val tx = 0.1f + k * 0.2f
                c = mix(c, hex(0x3F5A38), disc(u, v, tx, 0.42f, 0.06f, aspect, soft = 0.03f) * 0.8f)
            }
            c
        }
        Scene.Sky -> {
            var c = mix(hex(0x0D1424), hex(0x2B3550), v * v)
            c = mix(c, hex(0xF4E9C8), disc(u, v, 0.72f, 0.24f, 0.05f, aspect, soft = 0.004f))
            // A few stars from a fixed pattern.
            for (k in 0 until 24) {
                val sx = ((k * 37 + variant * 11) % 97) / 97f
                val sy = ((k * 53 + 7) % 61) / 100f
                c = mix(c, hex(0xE6ECF5), disc(u, v, sx, sy, 0.004f, aspect, soft = 0.003f))
            }
            c = mix(c, hex(0x05080E), smooth(0.8f, 0.82f, v + 0.03f * sin(u * 12f)))
            c
        }
        Scene.Bread -> {
            var c = mix(hex(0xEFE6D8), hex(0xD9CBB4), v)
            val loaf = disc(u, v, 0.5f, 0.58f, 0.3f, aspect, soft = 0.02f) * (if (v > 0.4f) 1f else 0.0f)
            c = mix(c, mix(hex(0xB9772F), hex(0x7A4A1D), (v - 0.4f) * 2f), loaf)
            val score = exp(-(((u - 0.5f) * 20f) * ((u - 0.5f) * 20f))) * loaf
            c = mix(c, hex(0xE9C891), score * 0.7f)
            c
        }
    }.let { c -> C(min(255, c.r), min(255, c.g), min(255, c.b)) }

    // ---- PNG ------------------------------------------------------------------------

    private fun encodePng(w: Int, h: Int, rgb: ByteArray): ByteArray {
        // Filter 2 (Up) on every row: smooth vertical gradients become runs of small numbers.
        val raw = ByteArray(h * (w * 3 + 1))
        val stride = w * 3
        for (y in 0 until h) {
            val o = y * (stride + 1)
            raw[o] = 2
            for (x in 0 until stride) {
                val cur = rgb[y * stride + x].toInt() and 0xFF
                val up = if (y == 0) 0 else rgb[(y - 1) * stride + x].toInt() and 0xFF
                raw[o + 1 + x] = (cur - up).toByte()
            }
        }
        val deflater = Deflater(9)
        deflater.setInput(raw)
        deflater.finish()
        val z = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (!deflater.finished()) z.write(buf, 0, deflater.deflate(buf))
        deflater.end()

        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream().apply {
            writeInt(w); writeInt(h)
            write(8) // bit depth
            write(2) // colour type: RGB
            write(0); write(0); write(0)
        }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", z.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeInt(v: Int) {
        write((v ushr 24) and 0xFF); write((v ushr 16) and 0xFF); write((v ushr 8) and 0xFF); write(v and 0xFF)
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        out.writeInt(data.size)
        val t = type.toByteArray(Charsets.US_ASCII)
        out.write(t)
        out.write(data)
        val crc = CRC32()
        crc.update(t)
        crc.update(data)
        out.writeInt(crc.value.toInt())
    }
}
