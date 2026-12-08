package social.hop.call

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import social.hop.data.model.CallState

/** What a call should sound like right now, from its state alone. */
enum class SoundMode { Idle, Ring, Ringback, Connecting, InCall, Ended }

/** One thing to start or stop as the call moves between [SoundMode]s. */
enum class SoundCue { StartRing, StopRing, StartRingback, StopRingback, Connected, Ended }

fun soundMode(call: CallUi?): SoundMode = when {
    call == null -> SoundMode.Idle
    call.ended -> SoundMode.Ended
    call.state == CallState.Incoming -> SoundMode.Ring
    // Calling someone: soft ringback until somebody picks up. Joining a running group call
    // doesn't ring anyone, so it stays quiet until it connects.
    call.outgoing && !call.joined && (call.state == CallState.Outgoing || call.state == CallState.Ringing) -> SoundMode.Ringback
    call.state == CallState.Active -> SoundMode.InCall
    else -> SoundMode.Connecting
}

/**
 * The cues for a move from [from] to [to]. Ringing and ringback always stop when their mode is
 * left, whatever comes next (answer, decline, timeout, the other side hanging up), so neither
 * can outlive its call. [call] is the call as it is now (for the end tone).
 */
fun soundCues(from: SoundMode, to: SoundMode, call: CallUi?): List<SoundCue> {
    if (from == to) return emptyList()
    val out = ArrayList<SoundCue>(3)
    if (from == SoundMode.Ring) out += SoundCue.StopRing
    if (from == SoundMode.Ringback) out += SoundCue.StopRingback
    when (to) {
        SoundMode.Ring -> out += SoundCue.StartRing
        SoundMode.Ringback -> out += SoundCue.StartRingback
        SoundMode.InCall -> out += SoundCue.Connected
        // A short tone when a call you were in (or were placing) ends; a call you only heard
        // ring (missed, declined) just goes quiet.
        SoundMode.Ended -> if (from != SoundMode.Idle && call != null && (call.activeSince != null || call.outgoing)) out += SoundCue.Ended
        SoundMode.Idle, SoundMode.Connecting -> {}
    }
    return out
}

/**
 * Every sound a call makes: the phone's ringtone for incoming calls (via [Ringer], which
 * respects silent, vibrate and Do Not Disturb), a soft ringback while calling, and short tones
 * on connect and on end. The tones are the platform's [ToneGenerator] patterns: generated on the
 * phone, no bundled audio. Driven only by [update] with each new call state.
 */
class CallSounds(context: Context) {
    private val ringer = Ringer(context)
    private val main = Handler(Looper.getMainLooper())
    private var mode = SoundMode.Idle
    private var ringback: ToneGenerator? = null

    @Synchronized
    fun update(call: CallUi?) {
        val next = soundMode(call)
        val cues = soundCues(mode, next, call)
        mode = next
        cues.forEach(::play)
    }

    /** Silences the ringtone at once (Answer or Decline tapped, before the state catches up). */
    @Synchronized
    fun stopRinging() {
        ringer.stop()
    }

    private fun play(cue: SoundCue) {
        when (cue) {
            SoundCue.StartRing -> ringer.start()
            SoundCue.StopRing -> ringer.stop()
            SoundCue.StartRingback -> {
                stopRingback()
                ringback = tone(RINGBACK_VOLUME)?.also { runCatching { it.startTone(ToneGenerator.TONE_SUP_RINGTONE) } }
            }
            SoundCue.StopRingback -> stopRingback()
            SoundCue.Connected -> blip(ToneGenerator.TONE_PROP_ACK, 220)
            SoundCue.Ended -> blip(ToneGenerator.TONE_CDMA_CALLDROP_LITE, 600)
        }
    }

    private fun stopRingback() {
        ringback?.let { runCatching { it.stopTone() }; runCatching { it.release() } }
        ringback = null
    }

    /** A short tone; the generator is released once it has played. */
    private fun blip(tone: Int, ms: Int) {
        val g = tone(BLIP_VOLUME) ?: return
        runCatching { g.startTone(tone, ms) }
        main.postDelayed({ runCatching { g.release() } }, ms + 200L)
    }

    /** Tones go out on the voice-call stream, so they follow the call's route and volume. */
    private fun tone(volume: Int): ToneGenerator? = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, volume) }.getOrNull()

    private companion object {
        /** Percent of the call volume: ringback stays in the background. */
        const val RINGBACK_VOLUME = 35
        const val BLIP_VOLUME = 50
    }
}
