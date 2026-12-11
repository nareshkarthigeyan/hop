package social.hop.media

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.abs
import social.hop.data.model.ChatLimits

/** A finished recording: AAC in MP4 (as the phone sends), its length and a waveform (0..255). */
class DesktopVoiceClip(val bytes: ByteArray, val durationMs: Long, val waveform: ByteArray)

/**
 * Voice notes on the computer: the microphone through javax.sound (22.05 kHz mono, as the
 * phone), encoded to the phone's format (AAC in MP4, 24 kbit/s) by the system's encoder:
 * `afconvert` on macOS, `ffmpeg` where installed elsewhere.
 */
class DesktopVoiceRecorder(private val cacheDir: File) {
    private val format = AudioFormat(RATE.toFloat(), 16, 1, true, false)
    private var line: TargetDataLine? = null
    private var reader: Thread? = null
    private val pcm = ByteArrayOutputStream()
    private val levels = ArrayList<Int>()
    @Volatile private var lastLevel = 0
    private var startedAt = 0L

    val recording: Boolean get() = line != null
    val elapsedMs: Long get() = if (line == null) 0 else System.currentTimeMillis() - startedAt

    fun start(): Boolean {
        cancel()
        if (encoder(File("in.wav"), File("out.m4a")) == null) return false
        val l = runCatching {
            (AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine).apply { open(format, RATE / 5 * 2); start() }
        }.getOrNull() ?: return false
        synchronized(pcm) { pcm.reset() }
        levels.clear()
        lastLevel = 0
        line = l
        startedAt = System.currentTimeMillis()
        reader = Thread({
            val buf = ByteArray(RATE / 10 * 2)
            while (line === l) {
                val n = runCatching { l.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n <= 0) break
                var peak = 0
                var i = 0
                while (i + 1 < n) {
                    val s = (buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)
                    peak = maxOf(peak, abs(s.toShort().toInt()))
                    i += 2
                }
                lastLevel = peak
                synchronized(pcm) { pcm.write(buf, 0, n) }
            }
        }, "hop-voice-rec").apply { isDaemon = true; start() }
        return true
    }

    /** Current input level, 0..1; also recorded for the waveform. Call every ~100 ms. */
    fun sample(): Float {
        if (line == null) return 0f
        levels += lastLevel
        return (lastLevel / 32767f * 1.6f).coerceIn(0f, 1f)
    }

    /** Stops and returns the clip, or null if it was too short or couldn't be encoded. Slow: off the main thread. */
    fun finish(minMs: Long = 600): DesktopVoiceClip? {
        val duration = elapsedMs.coerceAtMost(ChatLimits.VOICE_MAX_MS)
        stopLine()
        val raw = synchronized(pcm) { pcm.toByteArray() }
        if (duration < minMs || raw.isEmpty()) return null
        val bytes = encode(raw, cacheDir) ?: return null
        return DesktopVoiceClip(bytes, Mp4.durationMs(bytes) ?: duration, waveform(levels))
    }

    fun cancel() {
        stopLine()
        synchronized(pcm) { pcm.reset() }
    }

    private fun stopLine() {
        val l = line ?: return
        line = null
        runCatching { l.stop() }
        runCatching { l.close() }
        reader?.join(500)
        reader = null
    }

    companion object {
        const val RATE = 22_050

        /** Whether this computer can record voice notes (a microphone and an encoder). */
        fun available(): Boolean = encoder(File("in.wav"), File("out.m4a")) != null &&
            runCatching { AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, AudioFormat(RATE.toFloat(), 16, 1, true, false))) }.getOrDefault(false)

        /** The system command that turns [wav] into the phone's AAC/MP4, or null if there is none. */
        fun encoder(wav: File, m4a: File): List<String>? {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            return when {
                os.contains("mac") && File("/usr/bin/afconvert").canExecute() ->
                    listOf("/usr/bin/afconvert", "-f", "m4af", "-d", "aac", "-b", "24000", "-c", "1", wav.path, m4a.path)
                onPath("ffmpeg") -> listOf("ffmpeg", "-y", "-loglevel", "quiet", "-i", wav.path, "-c:a", "aac", "-b:a", "24k", "-ac", "1", "-f", "mp4", m4a.path)
                else -> null
            }
        }

        private fun onPath(name: String): Boolean =
            System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, name).canExecute() || File(it, "$name.exe").canExecute() }

        /** 16-bit mono PCM at [RATE] to the phone's AAC/MP4, or null. Slow. */
        fun encode(raw: ByteArray, cacheDir: File): ByteArray? {
            val wav = File(cacheDir, "voice-rec-${System.nanoTime()}.wav")
            val out = File(cacheDir, wav.nameWithoutExtension + ".m4a")
            return try {
                val format = AudioFormat(RATE.toFloat(), 16, 1, true, false)
                AudioSystem.write(AudioInputStream(raw.inputStream(), format, raw.size / 2L), AudioFileFormat.Type.WAVE, wav)
                val cmd = encoder(wav, out) ?: return null
                val p = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
                if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) { p.destroyForcibly(); return null }
                out.readBytes().takeIf { it.isNotEmpty() && it.size <= ChatLimits.MEDIA_MAX_BYTES }
            } catch (_: Exception) {
                null
            } finally {
                wav.delete()
                out.delete()
            }
        }

        /** Down-samples level readings to at most 64 bars, scaled to 0..255 (as the phone). */
        fun waveform(levels: List<Int>, bars: Int = 64): ByteArray {
            if (levels.isEmpty()) return ByteArray(0)
            val n = minOf(bars, levels.size)
            val peak = (levels.maxOrNull() ?: 1).coerceAtLeast(1)
            return ByteArray(n) { i ->
                val from = i * levels.size / n
                val to = ((i + 1) * levels.size / n).coerceAtLeast(from + 1)
                (levels.subList(from, to).max() * 255 / peak).coerceIn(0, 255).toByte()
            }
        }
    }
}
