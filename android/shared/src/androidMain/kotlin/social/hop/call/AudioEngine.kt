package social.hop.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Process
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import social.hop.data.model.Limits

/** Where call audio plays. */
enum class AudioRoute(val label: String) { Earpiece("Phone"), Speaker("Speaker"), Wired("Headphones"), Bluetooth("Bluetooth") }

/**
 * Two-way call audio: 48 kHz mono, 20 ms frames. The microphone runs with the
 * platform's echo cancellation; incoming
 * frames go through a small jitter queue to a voice-communication AudioTrack.
 */
class AudioEngine(private val context: Context, private val send: (ShortArray) -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val rate = Limits.CALL_SAMPLE_RATE
    private val frame = Limits.CALL_FRAME_SAMPLES

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var effects: List<android.media.audiofx.AudioEffect> = emptyList()
    private var recordThread: Thread? = null
    private var playThread: Thread? = null
    private var focus: AudioFocusRequest? = null
    private var previousMode = AudioManager.MODE_NORMAL
    private val incoming = ArrayBlockingQueue<ShortArray>(JITTER_FRAMES)

    // Field diagnostics, logged every 5 s under the tag HopCall.
    private val micFrames = java.util.concurrent.atomic.AtomicLong()
    private val rxFrames = java.util.concurrent.atomic.AtomicLong()
    private val underruns = java.util.concurrent.atomic.AtomicLong()
    private val dropped = java.util.concurrent.atomic.AtomicLong()
    private val trimmed = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var trackUnderruns = 0
    @Volatile private var cushionFrames = START_CUSHION_FRAMES

    @Volatile private var running = false
    @Volatile var muted = false
    /** Audio focus is with another call for now (see [start]). */
    @Volatile private var interrupted = false
    private val limiter = PeakLimiter()

    /** Called (on the main thread) when a headset is plugged in or removed and the route changed with it. */
    var onRoutesChanged: ((route: AudioRoute, routes: List<AudioRoute>) -> Unit)? = null
    /** The camera is on: when a headset is unplugged, fall back to the speaker rather than the earpiece. */
    @Volatile var video = false

    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            if (!running) return
            // Something was plugged in: use it, as every phone app does.
            val routes = availableRoutes()
            val next = when {
                AudioRoute.Bluetooth in routes && added.any { it.isBluetooth() } -> AudioRoute.Bluetooth
                AudioRoute.Wired in routes && added.any { it.isWired() } -> AudioRoute.Wired
                else -> route.takeIf { it in routes }
            }
            changed(next ?: defaultRoute(video), routes)
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (!running) return
            val routes = availableRoutes()
            // Unplugged while in use: fall back to the phone (or the speaker for a video call).
            changed(if (route in routes) route else defaultRoute(video), routes)
        }
    }

    private fun AudioDeviceInfo.isWired() = type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_USB_HEADSET
    private fun AudioDeviceInfo.isBluetooth() = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun changed(next: AudioRoute, routes: List<AudioRoute>) {
        if (next != route) setRoute(next) else routeMicTo(next)
        onRoutesChanged?.invoke(route, routes)
    }

    /** Points the microphone at the headset's mic (or back to the phone's) so the other side hears the right one. */
    private fun routeMicTo(r: AudioRoute) {
        val rec = record ?: return
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val device = when (r) {
            AudioRoute.Wired -> inputs.firstOrNull { it.isWired() }
            AudioRoute.Bluetooth -> inputs.firstOrNull { it.isBluetooth() }
            else -> inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }
        runCatching { rec.preferredDevice = device }
    }

    var route: AudioRoute = AudioRoute.Earpiece
        private set

    @SuppressLint("MissingPermission")
    fun start(video: Boolean) {
        if (running) return
        running = true
        this.video = video
        previousMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            // Another call (a phone call, another app) took the audio: stop sending our microphone
            // until it's back, so the other side never hears that call.
            .setOnAudioFocusChangeListener { change ->
                interrupted = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            }
            .build().also { am.requestAudioFocus(it) }
        setRoute(defaultRoute(video))

        val minRec = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minRec, frame * 2 * 4))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        record = rec
        if (rec != null) {
            val session = rec.audioSessionId
            effects = listOfNotNull(
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session) else null,
                // No explicit NoiseSuppressor or AutomaticGainControl: the VOICE_COMMUNICATION source
                // already runs the phone's own, and stacking a second one gates on quiet background
                // noise (ticks when nobody speaks) and pumps and clips on budget phones.
            ).onEach { runCatching { it.enabled = true } }
        }

        val minPlay = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minPlay, frame * 2 * (MAX_CUSHION_FRAMES + 3)))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()

        routeMicTo(route)
        am.registerAudioDeviceCallback(deviceCallback, android.os.Handler(android.os.Looper.getMainLooper()))

        recordThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val r = record ?: return@Thread
            runCatching { r.startRecording() }
            val buf = ShortArray(frame)
            val silence = ShortArray(frame)
            while (running) {
                var read = 0
                while (read < frame && running) {
                    val n = r.read(buf, read, frame - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < frame) continue
                micFrames.incrementAndGet()
                val out = if (muted || interrupted) silence.copyOf() else buf.copyOf().also { limiter.process(it) }
                runCatching { send(out) }
            }
        }, "hop-call-mic").apply { start() }

        playThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val t = track ?: return@Thread
            // Keep a cushion of audio queued inside the track. We only write when a frame
            // arrives, so without this the hardware buffer holds ~one frame and any
            // scheduling hiccup or GC pause underruns it, which is heard as a tick.
            val silence = ShortArray(frame).also { keepAmpAwake(it) }
            var written = 0 // samples handed to the track; wraps like playbackHeadPosition
            repeat(cushionFrames) { t.write(silence, 0, frame); written += frame }
            t.play()
            var lastLog = System.nanoTime()
            var gc0 = gcStats()
            var lastTail = 0
            var filling = false
            var sinceTrim = 0
            while (running) {
                // First, so the waiting and skipping paths below cannot starve it.
                val now = System.nanoTime()
                if (now - lastLog >= 5_000_000_000L) {
                    lastLog = now
                    val gc = gcStats()
                    android.util.Log.i(
                        "HopCall",
                        "audio mic=${micFrames.get()} rx=${rxFrames.get()} underruns=${underruns.get()} dropped=${dropped.get()} trimmed=${trimmed.get()} " +
                            "trackUnderruns=$trackUnderruns cushion=${cushionFrames * FRAME_MS}ms queued=${(written - t.playbackHeadPosition) / (frame / FRAME_MS)}ms " +
                            "recorder=${record != null} gc5s=${gc.first - gc0.first} gcMs5s=${gc.second - gc0.second}",
                    )
                    gc0 = gc
                }
                val got = incoming.poll(FRAME_WAIT_MS, TimeUnit.MILLISECONDS)
                sinceTrim++
                if (got != null && sinceTrim >= TRIM_EVERY_FRAMES &&
                    written - t.playbackHeadPosition > (cushionFrames + TRIM_SLACK_FRAMES) * frame && isQuiet(got)
                ) {
                    // More is queued in the track than the cushion calls for: every gap padded above
                    // and any drift between the core's clock and the speaker's stays as latency for
                    // good. Skip a quiet frame (a pause between words) to bring it back down, at
                    // most one in TRIM_EVERY_FRAMES so a track whose reported position lags (some
                    // sinks advance it in large steps) never loses more than a sliver of the pauses.
                    sinceTrim = 0
                    trimmed.incrementAndGet()
                    continue
                }
                val pcm = if (got != null) {
                    if (filling) fadeIn(got)
                    filling = false
                    keepAmpAwake(got)
                    got
                } else {
                    // Late, but the track still holds a frame or more: keep waiting. Padding now would
                    // only add latency for good.
                    if (written - t.playbackHeadPosition >= frame) continue
                    // Nearly dry: ramp the last sample to zero instead of cutting to it.
                    underruns.incrementAndGet()
                    filling = true
                    fadeOutFrom(lastTail, frame).also { keepAmpAwake(it) }
                }
                lastTail = if (pcm.isNotEmpty()) pcm[pcm.size - 1].toInt() else 0
                t.write(pcm, 0, pcm.size)
                written += pcm.size
                // The hardware buffer ran dry despite the cushion: widen it by one frame.
                val hw = t.underrunCount
                if (hw > trackUnderruns) {
                    trackUnderruns = hw
                    if (cushionFrames < MAX_CUSHION_FRAMES) {
                        cushionFrames++
                        t.write(silence, 0, frame)
                        written += frame
                    }
                }
            }
        }, "hop-call-speaker").apply { start() }
    }

    /** The legs of a group call, mixed into the one playback stream. */
    private val mixer = LegMixer { enqueue(it) }

    /** Audio from one leg of the call. With a single leg this is a straight pass-through. */
    fun play(leg: String, pcm: ShortArray) {
        if (!running) return
        mixer.push(leg, pcm)
    }

    /** A leg left the call. */
    fun removeLeg(leg: String) = mixer.remove(leg)

    /** From the core thread: never blocks. Drops the oldest frame when the queue is full. */
    private fun enqueue(pcm: ShortArray) {
        if (!running) return
        rxFrames.incrementAndGet()
        if (!incoming.offer(pcm)) {
            dropped.incrementAndGet()
            incoming.poll()
            incoming.offer(pcm)
        }
    }

    fun availableRoutes(): List<AudioRoute> {
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        return buildList {
            if (devices.any { it == AudioDeviceInfo.TYPE_WIRED_HEADSET || it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it == AudioDeviceInfo.TYPE_USB_HEADSET }) add(AudioRoute.Wired) else add(AudioRoute.Earpiece)
            add(AudioRoute.Speaker)
            if (devices.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && it == AudioDeviceInfo.TYPE_BLE_HEADSET) }) add(AudioRoute.Bluetooth)
        }
    }

    private fun defaultRoute(video: Boolean): AudioRoute {
        val routes = availableRoutes()
        return when {
            AudioRoute.Bluetooth in routes -> AudioRoute.Bluetooth
            AudioRoute.Wired in routes -> AudioRoute.Wired
            video -> AudioRoute.Speaker
            else -> AudioRoute.Earpiece
        }
    }

    @Suppress("DEPRECATION")
    fun setRoute(r: AudioRoute) {
        route = r
        routeMicTo(r)
        if (Build.VERSION.SDK_INT >= 31) {
            val wanted = when (r) {
                AudioRoute.Earpiece -> listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
                AudioRoute.Speaker -> listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
                AudioRoute.Wired -> listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
                AudioRoute.Bluetooth -> listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            val device = am.availableCommunicationDevices.firstOrNull { it.type in wanted }
            if (device != null) am.setCommunicationDevice(device) else am.clearCommunicationDevice()
        } else {
            am.isSpeakerphoneOn = r == AudioRoute.Speaker
            if (r == AudioRoute.Bluetooth) {
                am.startBluetoothSco(); am.isBluetoothScoOn = true
            } else if (am.isBluetoothScoOn) {
                am.isBluetoothScoOn = false; am.stopBluetoothSco()
            }
        }
    }

    @Suppress("DEPRECATION")
    fun stop() {
        if (!running) return
        running = false
        runCatching { am.unregisterAudioDeviceCallback(deviceCallback) }
        onRoutesChanged = null
        recordThread?.join(300)
        playThread?.join(300)
        recordThread = null
        playThread = null
        runCatching { record?.stop() }
        record?.release()
        record = null
        effects.forEach { runCatching { it.release() } }
        effects = emptyList()
        runCatching { track?.stop() }
        track?.release()
        track = null
        incoming.clear()
        mixer.clear()
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice() else {
            am.isSpeakerphoneOn = false
            if (am.isBluetoothScoOn) { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
        }
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
        am.mode = previousMode
    }

    /** ART's (gc count, gc time ms) so far. */
    private fun gcStats(): Pair<Long, Long> = Pair(
        android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0,
        android.os.Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: 0,
    )

    private companion object {
        /** About 160 ms of audio. */
        const val JITTER_FRAMES = 8

        const val FRAME_MS = 20
        /** Audio held inside the AudioTrack at the start (40 ms), grown on real underruns. */
        const val START_CUSHION_FRAMES = 2
        const val MAX_CUSHION_FRAMES = 6
        /** How long to wait for the next frame: one frame period plus a little slack. */
        const val FRAME_WAIT_MS = 25L
        /**
         * Frames queued in the track beyond the cushion before quiet frames are skipped. Kept
         * inside the track's buffer (cushion + 3 frames): a bigger buffer can land the track on a
         * deep-buffer output that never plays in communication mode (seen on the emulator).
         */
        const val TRIM_SLACK_FRAMES = 2
        /** At most one frame in this many is skipped (200 ms): drift needs far less, a burst clears in about a second. */
        const val TRIM_EVERY_FRAMES = 10
    }
}

/** Samples (1 ms at 48 kHz) over which a frame is faded in after a gap. */
internal const val FADE_SAMPLES = 48

/** A frame that starts at [from] and ramps linearly to zero. */
internal fun fadeOutFrom(from: Int, size: Int): ShortArray {
    val out = ShortArray(size)
    if (from == 0) return out
    val n = minOf(size, 4 * FADE_SAMPLES)
    for (i in 0 until n) out[i] = (from * (n - i) / n).toShort()
    return out
}

/** Peak below about -36 dBFS: a pause, or dithered silence, that can be skipped unheard. */
internal fun isQuiet(pcm: ShortArray): Boolean {
    for (x in pcm) if (x > QUIET_PEAK || x < -QUIET_PEAK) return false
    return true
}

private const val QUIET_PEAK = 500

/** Ramps the start of [pcm] up from zero so audio resuming after a gap doesn't click. */
internal fun fadeIn(pcm: ShortArray) {
    val n = minOf(pcm.size, FADE_SAMPLES)
    for (i in 0 until n) pcm[i] = (pcm[i] * i / n).toShort()
}

private var ditherState = 0x2F6E2B1

/**
 * Gives an all-zero frame a floor of ±1 LSB noise (about -90 dBFS, inaudible). Many phones
 * power the speaker amplifier down on digital silence and click when it wakes for the next
 * sound, which is heard as ticking while nobody is talking. Frames with any signal are untouched.
 */
internal fun keepAmpAwake(pcm: ShortArray) {
    for (x in pcm) if (x.toInt() != 0) return
    var s = ditherState
    for (i in pcm.indices) {
        s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5)
        pcm[i] = ((s and 3) - 1).coerceIn(-1, 1).toShort()
    }
    ditherState = s
}

/**
 * Keeps loud speech from clipping on its way to the encoder. Without it a hot microphone (some
 * budget phones run theirs near full scale) drives peaks into the converter's ceiling, and the
 * distortion is heard as a buzz whenever the person speaks loudly. Quiet and normal speech
 * is untouched: only blocks whose peak is above [threshold] are eased down, instantly, and the
 * gain recovers slowly so it is not heard pumping.
 */
internal class PeakLimiter(private val threshold: Int = 12_000) {
    private var gain = 1f

    fun process(pcm: ShortArray) {
        var start = 0
        while (start < pcm.size) {
            val end = minOf(start + BLOCK, pcm.size)
            var peak = 0
            for (i in start until end) {
                val a = kotlin.math.abs(pcm[i].toInt())
                if (a > peak) peak = a
            }
            val wanted = if (peak > threshold) threshold.toFloat() / peak else 1f
            val from = gain
            // Attack at once; release slowly (about a quarter of a second).
            gain = minOf(wanted, gain + (1f - gain) * RELEASE + 0.0005f)
            if (gain > 0.9995f) gain = 1f
            val to = gain
            if (from != 1f || to != 1f) {
                val ramp = minOf(RAMP, end - start)
                for (i in start until end) {
                    val g = if (i - start < ramp) from + (to - from) * (i - start + 1) / ramp else to
                    pcm[i] = (pcm[i] * g).toInt().coerceIn(-32768, 32767).toShort()
                }
            }
            start = end
        }
    }

    private companion object {
        const val BLOCK = 240 // 5 ms
        const val RAMP = 48 // 1 ms
        const val RELEASE = 0.02f
    }
}
