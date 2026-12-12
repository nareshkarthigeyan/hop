package social.hop.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import social.hop.data.model.ChatLimits

/** A finished recording: AAC in MP4, its length and a waveform of up to 64 amplitudes (0..255). */
class VoiceClip(val bytes: ByteArray, val durationMs: Long, val waveform: ByteArray)

/**
 * Records voice notes: mono AAC at 24 kbit/s, so a full minute (~180 KB) fits one
 * attachment. Call [sample] every ~100 ms while recording to build the waveform.
 */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private val levels = ArrayList<Int>()

    val recording: Boolean get() = recorder != null
    val elapsedMs: Long get() = if (recorder == null) 0 else System.currentTimeMillis() - startedAt

    fun start(): Boolean {
        stopQuietly()
        val out = File(context.cacheDir, "voice-rec-${System.nanoTime()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(22_050)
            r.setAudioEncodingBitRate(24_000)
            r.setMaxDuration(ChatLimits.VOICE_MAX_MS.toInt())
            r.setOutputFile(out.path)
            r.prepare()
            r.start()
            recorder = r
            file = out
            startedAt = System.currentTimeMillis()
            levels.clear()
            true
        }.getOrElse {
            runCatching { r.release() }
            out.delete()
            false
        }
    }

    /** Current input level, 0..1; also recorded for the waveform. */
    fun sample(): Float {
        val r = recorder ?: return 0f
        val amp = runCatching { r.maxAmplitude }.getOrDefault(0)
        levels += amp
        return (amp / 32767f).coerceIn(0f, 1f)
    }

    /** Stops and returns the clip, or null if it was too short or failed. */
    fun finish(minMs: Long = 600): VoiceClip? {
        val r = recorder ?: return null
        val duration = elapsedMs.coerceAtMost(ChatLimits.VOICE_MAX_MS)
        recorder = null
        val ok = runCatching { r.stop() }.isSuccess
        runCatching { r.release() }
        val f = file ?: return null
        file = null
        val bytes = if (ok && duration >= minMs) runCatching { f.readBytes() }.getOrNull() else null
        f.delete()
        if (bytes == null || bytes.isEmpty() || bytes.size > ChatLimits.MEDIA_MAX_BYTES) return null
        return VoiceClip(bytes, duration, waveform(levels))
    }

    fun cancel() = stopQuietly()

    private fun stopQuietly() {
        recorder?.let { r ->
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        recorder = null
        file?.delete()
        file = null
    }

    companion object {
        /** Down-samples amplitude readings to at most 64 bars, scaled to 0..255. */
        fun waveform(levels: List<Int>, bars: Int = 64): ByteArray {
            if (levels.isEmpty()) return ByteArray(0)
            val n = minOf(bars, levels.size)
            val peak = (levels.maxOrNull() ?: 1).coerceAtLeast(1)
            return ByteArray(n) { i ->
                val from = i * levels.size / n
                val to = ((i + 1) * levels.size / n).coerceAtLeast(from + 1)
                val v = levels.subList(from, to).max()
                (v * 255 / peak).coerceIn(0, 255).toByte()
            }
        }
    }
}

/** Plays one voice note at a time. */
actual class VoicePlayer actual constructor(private val context: Context) {
    private var player: MediaPlayer? = null
    private val _playing = MutableStateFlow<String?>(null)
    /** Hash of the note playing, if any. */
    actual val playing: StateFlow<String?> = _playing.asStateFlow()

    actual fun play(hash: String, bytes: ByteArray, onDone: () -> Unit) {
        stop()
        val f = File(context.cacheDir, "voice-$hash.m4a")
        if (!f.exists() || f.length() != bytes.size.toLong()) f.writeBytes(bytes)
        val p = MediaPlayer()
        runCatching {
            p.setDataSource(f.path)
            p.setOnCompletionListener { stop(); onDone() }
            p.prepare()
            p.start()
            player = p
            _playing.value = hash
        }.onFailure {
            runCatching { p.release() }
            _playing.value = null
        }
    }

    /** 0..1 of the note playing. */
    actual fun progress(): Float {
        val p = player ?: return 0f
        return runCatching { if (p.duration > 0) p.currentPosition.toFloat() / p.duration else 0f }.getOrDefault(0f)
    }

    actual fun stop() {
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        _playing.value = null
    }
}
