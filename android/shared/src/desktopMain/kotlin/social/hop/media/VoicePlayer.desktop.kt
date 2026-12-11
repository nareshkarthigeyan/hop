package social.hop.media

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import social.hop.platform.DesktopToasts
import social.hop.platform.PlatformContext
import social.hop.platform.cacheDir

/**
 * Voice notes through the system's own player: `afplay` on macOS, `ffplay` where installed
 * elsewhere (the JVM can't decode AAC by itself). Progress follows the clock against the
 * note's length read from the file.
 */
actual class VoicePlayer actual constructor(private val context: PlatformContext) {
    private var process: Process? = null
    private var startedAt = 0L
    private var durationMs = 0L
    private val _playing = MutableStateFlow<String?>(null)
    actual val playing: StateFlow<String?> = _playing.asStateFlow()

    actual fun play(hash: String, bytes: ByteArray, onDone: () -> Unit) {
        stop()
        val f = File(context.cacheDir, "voice-$hash.m4a")
        if (!f.exists() || f.length() != bytes.size.toLong()) f.writeBytes(bytes)
        val cmd = command(f) ?: run {
            DesktopToasts.show("Play voice messages on your phone for now.")
            return
        }
        val p = runCatching { ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }.getOrNull() ?: return
        process = p
        startedAt = System.currentTimeMillis()
        durationMs = Mp4.durationMs(bytes) ?: 0L
        _playing.value = hash
        p.onExit().thenRun {
            if (process === p) {
                process = null
                _playing.value = null
                onDone()
            }
        }
    }

    actual fun progress(): Float {
        if (process == null || durationMs <= 0) return 0f
        return ((System.currentTimeMillis() - startedAt).toFloat() / durationMs).coerceIn(0f, 1f)
    }

    actual fun stop() {
        process?.let { p -> process = null; runCatching { p.destroy() } }
        _playing.value = null
    }

    private fun command(f: File): List<String>? {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            os.contains("mac") -> listOf("/usr/bin/afplay", f.path)
            onPath("ffplay") -> listOf("ffplay", "-nodisp", "-autoexit", "-loglevel", "quiet", f.path)
            else -> null
        }
    }

    private fun onPath(name: String): Boolean =
        System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, name).canExecute() || File(it, "$name.exe").canExecute() }
}

/** Reads an MP4/M4A file's length from its `mvhd` box. */
internal object Mp4 {
    fun durationMs(b: ByteArray): Long? {
        val i = indexOf(b, "mvhd".toByteArray()) ?: return null
        val v = b.getOrNull(i + 4)?.toInt() ?: return null
        fun u32(o: Int) = ((b[o].toLong() and 0xff) shl 24) or ((b[o + 1].toLong() and 0xff) shl 16) or ((b[o + 2].toLong() and 0xff) shl 8) or (b[o + 3].toLong() and 0xff)
        fun u64(o: Int) = (u32(o) shl 32) or u32(o + 4)
        return runCatching {
            if (v == 1) {
                val scale = u32(i + 4 + 4 + 16)
                u64(i + 4 + 4 + 20) * 1000 / scale
            } else {
                val scale = u32(i + 4 + 4 + 8)
                u32(i + 4 + 4 + 12) * 1000 / scale
            }
        }.getOrNull()
    }

    private fun indexOf(b: ByteArray, p: ByteArray): Int? {
        outer@ for (i in 0..b.size - p.size) {
            for (j in p.indices) if (b[i + j] != p[j]) continue@outer
            return i
        }
        return null
    }
}
