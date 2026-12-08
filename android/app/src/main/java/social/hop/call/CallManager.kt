package social.hop.call

import android.content.Context
import android.os.PowerManager
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import social.hop.data.HopBackend
import social.hop.data.model.CallMediaListener
import social.hop.data.model.CallState
import social.hop.data.model.CallStats
import social.hop.data.model.CallUpdate
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile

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
) {
    val ended: Boolean get() = state is CallState.Ended
    val ringing: Boolean get() = state == CallState.Incoming
}

/** How the connection is doing, from the core's stats. */
enum class CallQuality { Good, Fair, Poor }

fun CallStats.quality(): CallQuality = when {
    lossPct >= 8f || rttMs >= 600 -> CallQuality.Poor
    lossPct >= 3f || rttMs >= 300 || jitterMs >= 60 -> CallQuality.Fair
    else -> CallQuality.Good
}

/**
 * Owns the one call at a time: follows the core's call events, runs audio and
 * video while active, rings for incoming calls and keeps the foreground service
 * and notifications in step. [context] is null in unit tests: media is skipped.
 */
class CallManager(
    private val context: Context?,
    private val backend: HopBackend,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<CallUi?>(null)
    val state: StateFlow<CallUi?> = _state.asStateFlow()

    /** The call screen is tucked away behind a "Return to call" bar. */
    val minimized = MutableStateFlow(false)

    /** Set when the user tapped Answer in the notification; the call screen accepts. */
    val answerRequested = MutableStateFlow(false)

    /** Shown quietly on the call screen when the camera or microphone was refused. */
    val note = MutableStateFlow<CallNote?>(null)

    private val profiles = HashMap<String, Profile>()
    private var audio: AudioEngine? = null
    private var camera: CameraCapture? = null
    private var encoder: H264Encoder? = null
    private var decoder: H264Decoder? = null
    private var remoteSurface: Surface? = null
    private var statsJob: Job? = null
    private var clearJob: Job? = null
    private var proximity: PowerManager.WakeLock? = null
    private val ringer = context?.let { Ringer(it) }
    private val notifications = context?.let { CallNotifications(it) }
    private val lock = Any()

    private val media = object : CallMediaListener {
        override fun onAudio(callId: String, pcm: ShortArray) {
            if (callId == _state.value?.callId) audio?.play(pcm)
        }

        override fun onVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) {
            if (callId == _state.value?.callId) synchronized(lock) { decoder }?.push(frame, keyframe, tsUs)
        }

        override fun onBitrateHint(callId: String, kbps: Int) {
            encoder?.setBitrate(kbps)
        }

        override fun onKeyframeRequest(callId: String) {
            encoder?.requestKeyframe()
        }
    }

    fun start() {
        backend.setCallMediaListener(media)
        scope.launch {
            backend.events.collect { e -> if (e is HopEvent.CallChanged) onUpdate(e.update) }
        }
    }

    private suspend fun profileOf(feed: String): Profile =
        profiles[feed] ?: backend.profile(feed).also { profiles[feed] = it }

    private suspend fun onUpdate(u: CallUpdate) {
        val current = _state.value
        // A call we already closed locally (hang up, decline) may still echo its end.
        if (current != null && current.callId == u.callId && current.ended) return
        if (current != null && current.callId != u.callId && !current.ended) {
            // One call at a time: a second caller gets a busy decline.
            if (u.state == CallState.Incoming) runCatching { backend.callDecline(u.callId) }
            return
        }
        val peer = runCatching { profileOf(u.peer) }.getOrNull() ?: current?.peer ?: return
        val base = current?.takeIf { it.callId == u.callId } ?: CallUi(
            callId = u.callId,
            peer = peer,
            outgoing = u.state == CallState.Outgoing,
            state = u.state,
            video = u.video,
            cameraOn = u.video && u.state != CallState.Incoming,
        )
        val becameVideo = u.video && !base.video
        val next = base.copy(
            state = u.state,
            video = base.video || u.video,
            remoteMuted = u.remoteMuted,
            remoteCameraOn = u.remoteCameraOn,
            activeSince = if (u.state == CallState.Active) base.activeSince ?: clock() else base.activeSince,
        )
        _state.value = next
        when (u.state) {
            CallState.Incoming -> {
                if (base !== current) note.value = null
                clearJob?.cancel()
                minimized.value = false
                ringer?.start()
                notifications?.incoming(next)
            }
            CallState.Outgoing, CallState.Ringing, CallState.Connecting -> {
                ringer?.stop()
                notifications?.cancelIncoming()
            }
            CallState.Active -> {
                ringer?.stop()
                notifications?.cancelIncoming()
                if (base.state != CallState.Active) startMedia(next)
                if (becameVideo && next.cameraOn) startCamera()
                startStats()
                CallService.update(context, next)
            }
            is CallState.Ended -> finish(next, missed = base.state == CallState.Incoming && u.state.reason != "declined")
        }
    }

    // ---- Actions ---------------------------------------------------------------------------

    /**
     * Places a call. Microphone (and camera for video) permission must already be granted;
     * [note] says why a video call became audio only.
     */
    suspend fun place(peer: Profile, video: Boolean, note: CallNote? = null): Result<Unit> = runCatching {
        if (_state.value?.let { !it.ended } == true) error("You're already in a call")
        clearJob?.cancel()
        this.note.value = note
        profiles[peer.feed] = peer
        minimized.value = false
        val id = backend.callStart(peer.feed, video)
        _state.update { cur ->
            if (cur?.callId == id) cur else CallUi(id, peer, outgoing = true, state = CallState.Outgoing, video = video, cameraOn = video)
        }
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
    }

    fun accept(video: Boolean, note: CallNote? = null) {
        val s = _state.value ?: return
        answerRequested.value = false
        this.note.value = note
        _state.value = s.copy(cameraOn = video, video = s.video || video, state = CallState.Connecting)
        ringer?.stop()
        notifications?.cancelIncoming()
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
        scope.launch { runCatching { backend.callAccept(s.callId, video) } }
    }

    fun decline() {
        val s = _state.value ?: return
        ringer?.stop()
        scope.launch {
            runCatching { backend.callDecline(s.callId) }
            if (_state.value?.callId == s.callId && _state.value?.ended == false) finish(s.copy(state = CallState.Ended("declined")), missed = false)
        }
    }

    fun end() {
        val s = _state.value ?: return
        scope.launch {
            runCatching { backend.callEnd(s.callId) }
            if (_state.value?.callId == s.callId && _state.value?.ended == false) finish(s.copy(state = CallState.Ended("hangup")), missed = false)
        }
    }

    fun toggleMute() {
        val s = _state.value ?: return
        val muted = !s.muted
        audio?.muted = muted
        _state.value = s.copy(muted = muted)
        scope.launch { runCatching { backend.callSetMuted(s.callId, muted) } }
    }

    fun setRoute(route: AudioRoute) {
        val s = _state.value ?: return
        audio?.setRoute(route)
        _state.value = s.copy(route = route)
        updateProximity()
    }

    /** Speaker button: toggles between the speaker and the best private route. */
    fun toggleSpeaker() {
        val s = _state.value ?: return
        val private = s.routes.firstOrNull { it != AudioRoute.Speaker } ?: AudioRoute.Earpiece
        setRoute(if (s.route == AudioRoute.Speaker) private else AudioRoute.Speaker)
    }

    /** Turns the camera on or off. The call screen asks for camera permission before turning it on. */
    fun toggleCamera() {
        val s = _state.value ?: return
        val on = !s.cameraOn
        // Never claim the camera is on without permission: the other side would see black.
        if (on && !cameraGranted()) return
        if (on) note.value = null
        _state.value = s.copy(cameraOn = on, video = s.video || on)
        if (on) {
            if (s.state == CallState.Active) startCamera() else startCamera(previewOnly = true)
            // Turning the camera on in a voice call moves sound to the speaker, as people expect.
            if (!s.video && s.route == AudioRoute.Earpiece) setRoute(AudioRoute.Speaker)
        } else {
            stopCamera()
        }
        updateProximity()
        scope.launch { runCatching { backend.callSetCamera(s.callId, on) } }
        CallService.update(context, _state.value!!)
    }

    fun flipCamera() {
        val s = _state.value ?: return
        camera?.flip()
        _state.value = s.copy(frontCamera = camera?.front ?: !s.frontCamera)
    }

    fun setLocalPreview(provider: androidx.camera.core.Preview.SurfaceProvider?) {
        camera?.setPreview(provider)
        pendingPreview = provider
    }

    private var pendingPreview: androidx.camera.core.Preview.SurfaceProvider? = null

    /** The remote video view's surface is ready (or gone, with null). */
    fun setRemoteSurface(surface: Surface?) {
        synchronized(lock) {
            decoder?.release()
            decoder = null
            remoteSurface = surface
            if (surface != null) decoder = newDecoder(surface)
        }
        _state.value?.let { if (surface != null) runCatching { backend.callRequestKeyframe(it.callId) } }
    }

    private fun newDecoder(surface: Surface): H264Decoder = H264Decoder(
        surface,
        onSize = { w, h -> _state.update { it?.copy(remoteSize = w to h) } },
        needKeyframe = { _state.value?.let { runCatching { backend.callRequestKeyframe(it.callId) } } },
    )

    // ---- Media -----------------------------------------------------------------------------

    private fun startMedia(s: CallUi) {
        val ctx = context ?: return
        if (audio == null) {
            audio = AudioEngine(ctx) { pcm -> backend.callSendAudio(s.callId, pcm) }.also {
                it.muted = s.muted
                runCatching { it.start(video = s.video && s.cameraOn) }
                _state.update { cur -> cur?.copy(route = it.route, routes = it.availableRoutes()) }
            }
        }
        if (s.cameraOn) startCamera()
        updateProximity()
    }

    /** Shows the note for a refused camera when the user tried to turn it on mid-call. */
    fun cameraRefused(note: CallNote) {
        this.note.value = note
    }

    private fun cameraGranted(): Boolean = context?.let { CallPermissions.camera(it) } ?: true

    private fun startCamera(previewOnly: Boolean = false) {
        val ctx = context ?: return
        if (!CallPermissions.camera(ctx)) {
            _state.update { it?.copy(cameraOn = false) }
            return
        }
        val s = _state.value ?: return
        if (!previewOnly && encoder == null) {
            encoder = runCatching {
                H264Encoder(surfaceInput = false, kbps = VideoSpec.START_KBPS) { frame, key, ts -> backend.callSendVideo(s.callId, frame, key, ts) }
            }.getOrNull()
        }
        val cam = camera ?: CameraCapture(ctx) { y, u, v, ts -> encoder?.input(y, u, v, ts) }.also { camera = it }
        pendingPreview?.let { cam.setPreview(it) }
        cam.start(s.frontCamera)
    }

    private fun stopCamera() {
        camera?.stop()
        encoder?.release()
        encoder = null
    }

    private fun startStats() {
        if (statsJob?.isActive == true) return
        statsJob = scope.launch {
            while (isActive) {
                val s = _state.value ?: break
                if (s.state != CallState.Active) break
                runCatching { backend.callStats(s.callId) }.onSuccess { st -> _state.update { it?.copy(stats = st) } }
                delay(2_000)
            }
        }
    }

    private fun updateProximity() {
        val ctx = context ?: return
        val s = _state.value
        val want = s != null && s.state == CallState.Active && !s.cameraOn && s.route == AudioRoute.Earpiece
        if (want && proximity == null) {
            val pm = ctx.getSystemService(PowerManager::class.java)
            if (pm?.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) == true) {
                proximity = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "hop:call-proximity").also { it.acquire(4 * 60 * 60_000L) }
            }
        } else if (!want && proximity != null) {
            runCatching { proximity?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
            proximity = null
        }
    }

    private fun finish(ended: CallUi, missed: Boolean) {
        ringer?.stop()
        statsJob?.cancel()
        statsJob = null
        audio?.stop()
        audio = null
        camera?.release()
        camera = null
        encoder?.release()
        encoder = null
        synchronized(lock) {
            decoder?.release()
            decoder = null
        }
        updateProximity()
        proximity?.let { runCatching { it.release() } }
        proximity = null
        notifications?.cancelIncoming()
        if (missed) notifications?.missed(ended)
        CallService.stop(context)
        answerRequested.value = false
        _state.value = ended
        clearJob?.cancel()
        clearJob = scope.launch {
            delay(ENDED_LINGER_MS)
            if (_state.value?.callId == ended.callId && _state.value?.ended == true) {
                _state.value = null
                minimized.value = false
            }
        }
    }

    companion object {
        /** How long "Call ended" stays on screen. */
        const val ENDED_LINGER_MS = 1_600L
    }
}
