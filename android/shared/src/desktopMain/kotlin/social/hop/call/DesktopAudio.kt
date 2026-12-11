package social.hop.call

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import social.hop.data.model.Limits

/**
 * Call audio on the computer through javax.sound: the microphone in 20 ms frames of 48 kHz mono
 * PCM (what the core's Opus encoder takes, as on the phone), and the other side's frames
 * (mixed, for a group call) out of the default speakers. The operating system does echo
 * handling where it can (macOS voice processing is per app; headphones are best).
 */
class DesktopAudio(private val onFrame: (ShortArray) -> Unit) {
    private val rate = Limits.CALL_SAMPLE_RATE.toFloat()
    private val frame = Limits.CALL_FRAME_SAMPLES
    private val format = AudioFormat(rate, 16, 1, true, false)
    private val incoming = ArrayBlockingQueue<ShortArray>(JITTER_FRAMES)
    private val mixer = LegMixer { pcm -> if (!incoming.offer(pcm)) { incoming.poll(); incoming.offer(pcm) } }
    @Volatile var muted = false
    @Volatile private var running = false
    private var mic: TargetDataLine? = null
    private var out: SourceDataLine? = null
    private val threads = ArrayList<Thread>()

    /** False when there is no microphone (or the system refused it). */
    var micAvailable = true
        private set

    fun start() {
        if (running) return
        running = true
        mic = runCatching {
            (AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine).apply { open(format, frame * 2 * 4); start() }
        }.getOrNull()
        micAvailable = mic != null
        out = runCatching {
            (AudioSystem.getLine(DataLine.Info(SourceDataLine::class.java, format)) as SourceDataLine).apply { open(format, frame * 2 * 6); start() }
        }.getOrNull()
        mic?.let { line ->
            threads += Thread({
                val bytes = ByteArray(frame * 2)
                while (running) {
                    var got = 0
                    while (got < bytes.size && running) got += line.read(bytes, got, bytes.size - got).coerceAtLeast(0)
                    if (!running) break
                    val pcm = if (muted) ShortArray(frame) else ShortArray(frame) { i -> ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }
                    runCatching { onFrame(pcm) }
                }
            }, "hop-call-mic").apply { isDaemon = true; start() }
        }
        out?.let { line ->
            threads += Thread({
                val silence = ByteArray(frame * 2)
                // A small cushion before the first frame so a late packet doesn't click.
                repeat(START_CUSHION_FRAMES) { line.write(silence, 0, silence.size) }
                while (running) {
                    val pcm = incoming.poll(40, TimeUnit.MILLISECONDS)
                    if (pcm == null) { line.write(silence, 0, silence.size); continue }
                    val b = ByteArray(pcm.size * 2)
                    for (i in pcm.indices) { b[2 * i] = pcm[i].toByte(); b[2 * i + 1] = (pcm[i].toInt() shr 8).toByte() }
                    line.write(b, 0, b.size)
                }
            }, "hop-call-speaker").apply { isDaemon = true; start() }
        }
    }

    /** A frame from [leg] (the call id of one person). */
    fun play(leg: String, pcm: ShortArray) {
        if (running) mixer.push(leg, pcm)
    }

    fun removeLeg(leg: String) = mixer.remove(leg)

    fun stop() {
        running = false
        threads.forEach { runCatching { it.join(200) } }
        threads.clear()
        mic?.let { runCatching { it.stop(); it.close() } }
        out?.let { runCatching { it.stop(); it.close() } }
        mic = null
        out = null
        mixer.clear()
        incoming.clear()
    }

    companion object {
        const val JITTER_FRAMES = 12
        const val START_CUSHION_FRAMES = 3

        /** Whether this computer has a microphone line Java can open at the call format. */
        fun hasMicrophone(): Boolean = runCatching {
            AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, AudioFormat(Limits.CALL_SAMPLE_RATE.toFloat(), 16, 1, true, false)))
        }.getOrDefault(false)
    }
}

/** A ringtone and ringback made of plain tones, so nothing has to ship as a sound file. */
class DesktopRinger {
    @Volatile private var playing: Thread? = null

    /** [incoming]: the ringtone; otherwise the ringback the caller hears. */
    fun start(incoming: Boolean) {
        if (playing != null) return
        val t = Thread({
            val rate = 24_000f
            val fmt = AudioFormat(rate, 16, 1, true, false)
            val line = runCatching { AudioSystem.getSourceDataLine(fmt).apply { open(fmt); start() } }.getOrNull() ?: return@Thread
            try {
                while (playing === Thread.currentThread()) {
                    val pattern = if (incoming) listOf(660.0 to 400, 0.0 to 150, 880.0 to 400, 0.0 to 1600) else listOf(440.0 to 1000, 0.0 to 2000)
                    for ((hz, ms) in pattern) {
                        if (playing !== Thread.currentThread()) break
                        val n = (rate * ms / 1000).toInt()
                        val b = ByteArray(n * 2)
                        for (i in 0 until n) {
                            val env = minOf(1.0, i / 600.0, (n - i) / 600.0)
                            val v = if (hz == 0.0) 0 else (Math.sin(2 * Math.PI * hz * i / rate) * 5500 * env).toInt()
                            b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte()
                        }
                        line.write(b, 0, b.size)
                    }
                }
            } finally {
                runCatching { line.drain(); line.close() }
            }
        }, "hop-ringer").apply { isDaemon = true }
        playing = t
        t.start()
    }

    fun stop() {
        playing = null
    }
}
