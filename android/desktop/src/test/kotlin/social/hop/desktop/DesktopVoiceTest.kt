package social.hop.desktop

import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import social.hop.media.DesktopVoiceRecorder
import social.hop.media.Mp4

/** Voice notes recorded on the computer come out in the phone's format (AAC in MP4). */
class DesktopVoiceTest {
    @Test
    fun encodesLikeThePhone() {
        val dir = Files.createTempDirectory("hop-voice").toFile()
        assumeTrue("no AAC encoder here", DesktopVoiceRecorder.encoder(dir, dir) != null)
        val rate = DesktopVoiceRecorder.RATE
        val pcm = ByteArray(rate * 2 * 2) // two seconds of a 440 Hz tone
        for (i in 0 until rate * 2) {
            val v = (sin(2 * PI * 440 * i / rate) * 8000).toInt()
            pcm[2 * i] = v.toByte(); pcm[2 * i + 1] = (v shr 8).toByte()
        }
        val m4a = DesktopVoiceRecorder.encode(pcm, dir)
        assertNotNull(m4a)
        assertEquals("ftyp", String(m4a!!, 4, 4))
        val ms = Mp4.durationMs(m4a)!!
        assertTrue("duration $ms", ms in 1900..2200)
        assertTrue("size ${m4a.size}", m4a.size < 12_000) // ~24 kbit/s
        dir.deleteRecursively()
    }

    @Test
    fun waveformIsAtMost64Bars() {
        val w = DesktopVoiceRecorder.waveform((0 until 300).map { it * 10 })
        assertEquals(64, w.size)
        assertEquals(255, w.last().toInt() and 0xff)
    }
}
