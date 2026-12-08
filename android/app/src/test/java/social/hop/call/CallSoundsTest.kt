package social.hop.call

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.CallState
import social.hop.ui.TestData

class CallSoundsTest {
    private val maya = TestData.person("maya")

    private fun ui(state: CallState, outgoing: Boolean, activeSince: Long? = null, joined: Boolean = false) =
        CallUi("c", maya, outgoing = outgoing, state = state, video = false, cameraOn = false, activeSince = activeSince, joined = joined)

    /** Plays [calls] through the state machine and returns every cue, in order. */
    private fun cues(vararg calls: CallUi?): List<SoundCue> {
        var mode = SoundMode.Idle
        val out = ArrayList<SoundCue>()
        for (c in calls) {
            val next = soundMode(c)
            out += soundCues(mode, next, c)
            mode = next
        }
        return out
    }

    @Test
    fun anAnsweredIncomingCallRingsThenTonesOnConnectAndEnd() {
        assertEquals(
            listOf(SoundCue.StartRing, SoundCue.StopRing, SoundCue.Connected, SoundCue.Ended),
            cues(ui(CallState.Incoming, false), ui(CallState.Connecting, false), ui(CallState.Active, false, 5), ui(CallState.Ended("hangup"), false, 5), null),
        )
    }

    @Test
    fun ringingAlwaysStopsHoweverTheCallEnds() {
        for (reason in listOf("declined", "missed", "ended")) {
            val c = cues(ui(CallState.Incoming, false), ui(CallState.Ended(reason), false), null)
            assertEquals(reason, listOf(SoundCue.StartRing, SoundCue.StopRing), c)
        }
        // Even if the state jumps straight from ringing to nothing.
        assertEquals(listOf(SoundCue.StartRing, SoundCue.StopRing), cues(ui(CallState.Incoming, false), null))
    }

    @Test
    fun anOutgoingCallHasRingbackUntilAnsweredOrGivenUp() {
        assertEquals(
            listOf(SoundCue.StartRingback, SoundCue.StopRingback, SoundCue.Connected, SoundCue.Ended),
            cues(ui(CallState.Outgoing, true), ui(CallState.Ringing, true), ui(CallState.Active, true, 5), ui(CallState.Ended("ended"), true, 5)),
        )
        assertEquals(
            listOf(SoundCue.StartRingback, SoundCue.StopRingback, SoundCue.Ended),
            cues(ui(CallState.Outgoing, true), ui(CallState.Ringing, true), ui(CallState.Ended("no answer"), true)),
        )
    }

    @Test
    fun joiningAGroupCallDoesNotRingBack() {
        val c = cues(ui(CallState.Outgoing, true, joined = true), ui(CallState.Active, true, 5, joined = true))
        assertEquals(listOf(SoundCue.Connected), c)
    }

    @Test
    fun repeatedUpdatesInOneStateDoNothing() {
        assertTrue(cues(ui(CallState.Incoming, false), ui(CallState.Incoming, false), ui(CallState.Incoming, false)) == listOf(SoundCue.StartRing))
    }

    @Test
    fun ringerFollowsTheSoundModeAndDoNotDisturb() {
        assertEquals(RingPlan(sound = true, vibrate = true), ringPlan(AudioManager.RINGER_MODE_NORMAL, vibrateWhenRinging = true, dndAllowsCalls = true))
        assertEquals(RingPlan(sound = true, vibrate = false), ringPlan(AudioManager.RINGER_MODE_NORMAL, vibrateWhenRinging = false, dndAllowsCalls = true))
        assertEquals(RingPlan(sound = false, vibrate = true), ringPlan(AudioManager.RINGER_MODE_VIBRATE, vibrateWhenRinging = false, dndAllowsCalls = true))
        assertEquals(RingPlan(sound = false, vibrate = false), ringPlan(AudioManager.RINGER_MODE_SILENT, vibrateWhenRinging = true, dndAllowsCalls = true))
        assertEquals(RingPlan(sound = false, vibrate = false), ringPlan(AudioManager.RINGER_MODE_NORMAL, vibrateWhenRinging = true, dndAllowsCalls = false))
    }

    @Test
    fun theLoudestPersonBecomesTheSpeakerWithoutFlicker() {
        val s = ActiveSpeaker(holdMs = 1_000, floor = 100f)
        var t = 0L
        repeat(10) { s.level("a", 1_000f, t); s.level("b", 50f, t); t += 20 }
        assertEquals("a", s.current)
        // b gets louder, but not for long enough: a stays.
        repeat(5) { s.level("a", 200f, t); s.level("b", 2_000f, t); t += 20 }
        assertEquals("a", s.current)
        t += 1_000
        repeat(5) { s.level("a", 100f, t); s.level("b", 2_000f, t); t += 20 }
        assertEquals("b", s.current)
        s.remove("b")
        assertEquals(null, s.current)
        assertEquals(1000f, ActiveSpeaker.meanAbs(ShortArray(960) { if (it % 2 == 0) 1000 else -1000 }), 0.01f)
    }

    @Test
    fun pictureInPictureIsForVideoCallsThatAreUp() {
        val video = ui(CallState.Active, true, 5).copy(video = true, cameraOn = true)
        assertTrue(CallPip.wanted(video))
        assertTrue(!CallPip.wanted(video.copy(video = false, cameraOn = false)))
        assertTrue(!CallPip.wanted(video.copy(state = CallState.Incoming)))
        assertTrue(!CallPip.wanted(video.copy(state = CallState.Ended("hangup"))))
        assertEquals(9 to 16, CallPip.aspect(video))
        assertEquals(720 to 1280, CallPip.aspect(video.copy(remoteSize = 720 to 1280)))
        assertEquals(100 to 239, CallPip.aspect(video.copy(remoteSize = 100 to 1000)))
    }
}
