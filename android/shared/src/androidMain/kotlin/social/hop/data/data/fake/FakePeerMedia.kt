package social.hop.data.fake

import social.hop.data.model.CallMediaListener

/**
 * Media for the simulated person on the other end of a demo call. The phone
 * supplies one that encodes synthetic video; without one, FakeBackend loops
 * your own audio and video back to you.
 */
interface FakePeerMedia {
    val providesAudio: Boolean get() = false
    val providesVideo: Boolean get() = true
    fun start(callId: String, video: Boolean, sink: CallMediaListener)
    fun localCamera(on: Boolean) {}
    fun requestKeyframe() {}
    fun stop()
}
