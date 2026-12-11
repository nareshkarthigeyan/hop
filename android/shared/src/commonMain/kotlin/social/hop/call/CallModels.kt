package social.hop.call

import social.hop.data.model.CallState
import social.hop.data.model.CallStats
import social.hop.data.model.Profile

/** Where call audio plays. */
enum class AudioRoute(val label: String) { Earpiece("Phone"), Speaker("Speaker"), Wired("Headphones"), Bluetooth("Bluetooth") }

/** One person's connection in a group call. */
data class Leg(
    val callId: String,
    val peer: Profile,
    val state: CallState,
    val remoteMuted: Boolean = false,
    val remoteCameraOn: Boolean = false,
    /** Width and height of their picture once decoding starts. */
    val remoteSize: Pair<Int, Int>? = null,
)

/** Everything the call screen shows. */
data class CallUi(
    val callId: String,
    val peer: Profile,
    val outgoing: Boolean,
    val state: CallState,
    /** The call carries video (either side's camera may still be off). */
    val video: Boolean,
    val cameraOn: Boolean,
    val frontCamera: Boolean = true,
    val muted: Boolean = false,
    val route: AudioRoute = AudioRoute.Earpiece,
    val routes: List<AudioRoute> = listOf(AudioRoute.Earpiece, AudioRoute.Speaker),
    val remoteMuted: Boolean = false,
    val remoteCameraOn: Boolean = false,
    val activeSince: Long? = null,
    val stats: CallStats? = null,
    /** Width and height of the remote picture once decoding starts. */
    val remoteSize: Pair<Int, Int>? = null,
    /** Set for a group call: the session id (also this call's [callId]). */
    val session: String? = null,
    val groupName: String? = null,
    /** A group call's connections, one per other person. */
    val legs: List<Leg> = emptyList(),
    /** The group a group call belongs to, when this phone knows it. */
    val groupId: String? = null,
    /** When the call started ringing (for the call history). */
    val startedAt: Long = 0,
    /** A group call this phone joined after it had started (see [CallManager.joinGroup]). */
    val joined: Boolean = false,
) {
    val ended: Boolean get() = state is CallState.Ended
    val ringing: Boolean get() = state == CallState.Incoming
    val isGroup: Boolean get() = session != null
    /** Everyone still in (or joining) the group call. */
    val liveLegs: List<Leg> get() = legs.filter { it.state !is CallState.Ended }
}

/**
 * A group call running without me that I can join: what [OngoingGroupCallBanner][social.hop.ui.call.OngoingGroupCallBanner]
 * shows. [confirmed]: a member's phone said so just now (presence); otherwise it is what this
 * phone saw (a ring I declined or missed, a call I left), which goes stale after a few minutes.
 */
data class OngoingGroupCall(
    val groupId: String,
    val session: String,
    val video: Boolean,
    /** Who is in it, as far as we know (never me). */
    val participants: List<Profile>,
    val seenAt: Long,
    val confirmed: Boolean,
)

/** How the connection is doing, from the core's stats. */
enum class CallQuality { Good, Fair, Poor }

fun CallStats.quality(): CallQuality = when {
    lossPct >= 8f || rttMs >= 600 -> CallQuality.Poor
    lossPct >= 3f || rttMs >= 300 || jitterMs >= 60 -> CallQuality.Fair
    else -> CallQuality.Good
}

/** Why a call is audio only or cannot start (a refused permission). */
data class CallNote(val device: Device, val blocked: Boolean) {
    enum class Device { Camera, Microphone }

    val text: String
        get() = when (device) {
            Device.Camera -> if (blocked) "Camera access is off for Hop, so this call is audio only." else "No camera access, so this call is audio only."
            Device.Microphone -> if (blocked) "Microphone access is off for Hop. Calls need it." else "Hop needs the microphone for calls."
        }
}

/** What a call can use, given what was asked for and what the phone allows. */
data class CallMedia(val canCall: Boolean, val video: Boolean, val note: CallNote?)
