package social.hop.call

import android.content.Context
import android.os.PowerManager
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    /** Where finished calls are written (a file in the app's storage; in memory in tests). */
    historyStore: CallLogStore? = null,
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
    /** One video decoder (and the view surface it draws on) per person. */
    private val decoders = HashMap<String, H264Decoder>()
    private val surfaces = HashMap<String, Surface>()
    private val bitrateHints = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Group calls this phone declined or let ring out: later offers of the mesh are turned away silently. */
    private val rejectedSessions = HashSet<String>()
    private var statsJob: Job? = null
    private var clearJob: Job? = null
    private var proximity: PowerManager.WakeLock? = null
    private val proximityLock = Any()
    private val sounds = context?.let { CallSounds(it) }
    private val notifications = context?.let { CallNotifications(it) }
    private val lock = Any()

    /** Every call this phone took part in, kept on the phone. See [CallHistory]. */
    val history = CallHistory(
        historyStore ?: context?.let { FileCallLogStore(java.io.File(it.filesDir, "call_history.txt")) } ?: MemoryCallLogStore(),
        scope,
    )

    /** Group calls running without me, by group id (see [ongoingGroupCall]). */
    private val ongoing = MutableStateFlow<Map<String, OngoingGroupCall>>(emptyMap())

    private val speakers = ActiveSpeaker()
    /** The leg (call id) of whoever is talking in a group call, for the picture-in-picture window. */
    val activeSpeaker = MutableStateFlow<String?>(null)

    private val media = object : CallMediaListener {
        override fun onAudio(callId: String, pcm: ShortArray) {
            val s = _state.value ?: return
            if (s.callId == callId || s.legs.any { it.callId == callId }) audio?.play(callId, pcm)
            if (s.isGroup) {
                val who = speakers.push(callId, pcm, clock())
                if (activeSpeaker.value != who) activeSpeaker.value = who
            }
        }

        override fun onVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) {
            synchronized(lock) { decoders[callId] }?.push(frame, keyframe, tsUs)
        }

        override fun onBitrateHint(callId: String, kbps: Int) {
            bitrateHints[callId] = kbps
            // One encoder feeds everyone: follow the weakest link.
            encoder?.setBitrate(bitrateHints.values.min())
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
        // Ringtone, ringback and tones follow the state, so they stop however a call moves on.
        sounds?.let { snd -> scope.launch { _state.collect { snd.update(it) } } }
        // Whatever path a call ends by, the last state it leaves (ended, or none) drops the lock.
        scope.launch { _state.collect { updateProximity() } }
    }

    private suspend fun profileOf(feed: String): Profile =
        profiles[feed] ?: backend.profile(feed).also { profiles[feed] = it }

    private suspend fun onUpdate(u: CallUpdate) {
        if (social.hop.data.feed.BlockList.refuses(u.peer) && _state.value?.callId != u.callId) { if (u.state == CallState.Incoming) runCatching { backend.callDecline(u.callId) }; return } // feed: blocked callers never ring
        if (refusesOneToOne(u)) return
        if (u.session != null) return onGroupUpdate(u)
        val current = _state.value
        // A call we already closed locally (hang up, decline) may still echo its end.
        if (current != null && current.callId == u.callId && current.ended) return
        if (current != null && current.callId != u.callId && !current.ended) {
            // One call at a time: a second caller gets a busy decline (and shows as missed).
            if (u.state == CallState.Incoming) {
                runCatching { backend.callDecline(u.callId) }
                history.record(CallLogEntry(u.callId, u.peer, null, CallDirection.Incoming, u.video, clock(), 0, CallOutcome.Missed))
            }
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
            startedAt = clock(),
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
                notifications?.incoming(next)
            }
            CallState.Outgoing, CallState.Ringing, CallState.Connecting -> {
                notifications?.cancelIncoming()
            }
            CallState.Active -> {
                notifications?.cancelIncoming()
                if (base.state != CallState.Active) startMedia(next)
                if (becameVideo && next.cameraOn) startCamera()
                startStats()
                CallService.update(context, next)
            }
            is CallState.Ended -> finish(next, missed = base.state == CallState.Incoming && u.state.reason != "declined")
        }
    }

    /** When the last "tried to call you" note went up, by caller: one per [REFUSED_NOTE_GAP_MS]. */
    private val refusedNotes = HashMap<String, Long>()
    /** Calls the app turned away itself (see [refusesOneToOne]), so their end isn't shown. */
    private val refusedCalls = HashSet<String>()

    /**
     * One-to-one calls need mutual follows ([CallGate]). The core already refuses such an offer
     * before it rings and tells us with an Ended [CallGate.NOT_FOLLOWING] event for a call we
     * never saw; an Incoming call that slipped through (the app's view of follows and the
     * core's differ for a moment, or an older core) is declined here, quietly. Either way it is
     * logged as Missed (it rang nowhere; the person can follow back and call) and a quiet
     * notification says who tried. Group-call legs are not checked: members chose to be in
     * the group, and membership is checked in [onGroupUpdate] and in the core.
     */
    private suspend fun refusesOneToOne(u: CallUpdate): Boolean {
        // Our own decline of a call we turned away echoes back as Ended("declined"): drop it.
        if (u.callId in refusedCalls) return true
        if (u.session != null || _state.value?.callId == u.callId) return false
        val refusedByCore = (u.state as? CallState.Ended)?.reason == CallGate.NOT_FOLLOWING
        if (!refusedByCore && u.state != CallState.Incoming) return false
        // Fresh, not the cache: follows may have changed since we last looked.
        val caller = runCatching { backend.profile(u.peer) }.getOrNull()?.also { profiles[it.feed] = it }
        if (!refusedByCore && CallGate.mayRing(caller, null)) return false
        if (u.state == CallState.Incoming) {
            if (refusedCalls.size >= 64) refusedCalls.clear()
            refusedCalls += u.callId
            runCatching { backend.callDecline(u.callId) }
        }
        history.record(CallLogEntry(u.callId, u.peer, null, CallDirection.Incoming, u.video, clock(), 0, CallOutcome.Missed))
        val now = clock()
        if (caller != null && now - (refusedNotes[u.peer] ?: Long.MIN_VALUE / 2) >= REFUSED_NOTE_GAP_MS) {
            refusedNotes[u.peer] = now
            notifications?.triedToCall(caller)
        }
        return true
    }

    // ---- Actions ---------------------------------------------------------------------------

    /** What a call button does for [peer] ([CallGate.outgoing]), from a fresh read of follows. */
    suspend fun outgoingGate(peer: Profile): Pair<Profile, CallGate.Outgoing> {
        val fresh = runCatching { backend.profile(peer.feed) }.getOrDefault(peer)
        return fresh to CallGate.outgoing(fresh)
    }

    /** Follow [peer] from the "follow back to call" sheet; returns their fresh profile. */
    suspend fun followForCalls(peer: Profile): Result<Profile> = runCatching {
        backend.follow(peer.feed)
        backend.profile(peer.feed)
    }

    /**
     * "Ask to call": a plain DM ([CallGate.askText]) on the ordinary message path, so every
     * version of Hop can read it.
     */
    suspend fun askToCall(peer: Profile): Result<Unit> = runCatching {
        backend.sendMessage(peer.feed, CallGate.askText(backend.me()))
        Unit
    }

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
            if (cur?.callId == id) cur else CallUi(id, peer, outgoing = true, state = CallState.Outgoing, video = video, cameraOn = video, startedAt = clock())
        }
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
    }

    fun accept(video: Boolean, note: CallNote? = null) {
        val s = _state.value ?: return
        if (s.isGroup) return acceptGroup(s, video)
        answerRequested.value = false
        this.note.value = note
        _state.value = s.copy(cameraOn = video, video = s.video || video, state = CallState.Connecting)
        sounds?.stopRinging()
        notifications?.cancelIncoming()
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
        scope.launch { runCatching { backend.callAccept(s.callId, video) } }
    }

    fun decline() {
        val s = _state.value ?: return
        if (s.isGroup) return declineGroup(s)
        sounds?.stopRinging()
        scope.launch {
            runCatching { backend.callDecline(s.callId) }
            if (_state.value?.callId == s.callId && _state.value?.ended == false) finish(s.copy(state = CallState.Ended("declined")), missed = false)
        }
    }

    /** Closes an ended call's screen now (the no-answer screen's Close, Try again, Send a message). */
    fun dismissEnded() {
        val s = _state.value ?: return
        if (!s.ended) return
        clearJob?.cancel()
        _state.value = null
        minimized.value = false
    }

    fun end() {
        val s = _state.value ?: return
        if (s.isGroup) return endGroup(s)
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
        scope.launch { ids(s).forEach { id -> runCatching { backend.callSetMuted(id, muted) } } }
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
        audio?.video = on
        if (on) {
            if (s.state == CallState.Active) startCamera() else startCamera(previewOnly = true)
            // Turning the camera on in a voice call moves sound to the speaker, as people expect.
            if (!s.video && s.route == AudioRoute.Earpiece) setRoute(AudioRoute.Speaker)
        } else {
            stopCamera()
        }
        updateProximity()
        scope.launch { ids(s).forEach { id -> runCatching { backend.callSetCamera(id, on) } } }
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

    /** A preview view is going away; clears only if it is still the active one (it may have been replaced when the pictures swapped). */
    fun clearLocalPreview(provider: androidx.camera.core.Preview.SurfaceProvider) {
        if (pendingPreview === provider) setLocalPreview(null)
    }

    private var pendingPreview: androidx.camera.core.Preview.SurfaceProvider? = null

    /** The remote video view's surface is gone; ignored if a newer view has already taken over. */
    fun clearRemoteSurface(surface: Surface) {
        _state.value?.callId?.let { clearRemoteSurface(it, surface) }
    }

    fun clearRemoteSurface(callId: String, surface: Surface) {
        synchronized(lock) {
            if (surfaces[callId] !== surface) return
            decoders.remove(callId)?.release()
            surfaces.remove(callId)
        }
    }

    /** The remote video view's surface is ready (or gone, with null). */
    fun setRemoteSurface(surface: Surface?) {
        _state.value?.callId?.let { setRemoteSurface(it, surface) }
    }

    /** The surface where [callId]'s picture is drawn (one per person in a group call). */
    fun setRemoteSurface(callId: String, surface: Surface?) {
        synchronized(lock) {
            decoders.remove(callId)?.release()
            if (surface != null) {
                surfaces[callId] = surface
                decoders[callId] = newDecoder(callId, surface)
            } else {
                surfaces.remove(callId)
            }
        }
        if (surface != null) scope.launch { runCatching { backend.callRequestKeyframe(callId) } }
    }

    private fun newDecoder(callId: String, surface: Surface): H264Decoder = H264Decoder(
        surface,
        onSize = { w, h -> _state.update { cur -> cur?.withRemoteSize(callId, w to h) } },
        needKeyframe = { runCatching { backend.callRequestKeyframe(callId) } },
    )

    private fun CallUi.withRemoteSize(callId: String, size: Pair<Int, Int>): CallUi =
        if (isGroup) copy(legs = legs.map { if (it.callId == callId) it.copy(remoteSize = size) else it }) else copy(remoteSize = size)

    private fun releaseDecoder(callId: String) {
        synchronized(lock) {
            decoders.remove(callId)?.release()
            surfaces.remove(callId)
        }
        bitrateHints.remove(callId)
    }

    /** The calls behind the screen: one for a one-to-one call, one per person in a group call. */
    private fun ids(s: CallUi): List<String> = if (s.isGroup) s.liveLegs.map { it.callId } else listOf(s.callId)

    /** Where microphone and camera go: every connection that is up or coming up. */
    private fun sendIds(): List<String> {
        val s = _state.value ?: return emptyList()
        return if (s.isGroup) s.legs.filter { it.state == CallState.Active || it.state == CallState.Connecting }.map { it.callId } else listOf(s.callId)
    }

    // ---- Media -----------------------------------------------------------------------------

    private fun startMedia(s: CallUi) {
        val ctx = context ?: return
        if (audio == null) {
            audio = AudioEngine(ctx) { pcm -> sendIds().forEach { id -> backend.callSendAudio(id, pcm) } }.also {
                it.muted = s.muted
                it.onRoutesChanged = { route, routes ->
                    _state.update { cur -> cur?.copy(route = route, routes = routes) }
                    updateProximity()
                }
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
                H264Encoder(surfaceInput = false, kbps = VideoSpec.START_KBPS) { frame, key, ts -> sendIds().forEach { id -> backend.callSendVideo(id, frame, key, ts) } }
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
                val statsId = if (s.isGroup) s.legs.firstOrNull { it.state == CallState.Active }?.callId else s.callId
                if (statsId != null) runCatching { backend.callStats(statsId) }.onSuccess { st -> _state.update { it?.copy(stats = st) } }
                delay(2_000)
            }
        }
    }

    /**
     * Holds the screen-off-near-the-ear lock exactly while a voice call is active on the earpiece.
     * Called from the main thread (audio route changes) and from [scope]'s worker threads (call
     * updates, hang up), so check-and-acquire is one step: two callers that both saw no lock used
     * to take one each, and the one left over blanked the screen near the earpiece after the call.
     */
    private fun updateProximity(forceOff: Boolean = false) = synchronized(proximityLock) {
        val ctx = context ?: return@synchronized
        val s = _state.value
        val want = !forceOff && s != null && s.state == CallState.Active && !s.cameraOn && s.route == AudioRoute.Earpiece
        if (want && proximity == null) {
            val pm = ctx.getSystemService(PowerManager::class.java)
            if (pm?.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) == true) {
                proximity = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "hop:call-proximity").apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60_000L)
                }
            }
        } else if (!want && proximity != null) {
            runCatching { proximity?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
            proximity = null
        }
    }

    private fun finish(ended: CallUi, missed: Boolean) {
        sounds?.stopRinging()
        CallLog.entryFor(ended, clock())?.let(history::record)
        rememberOngoing(ended)
        speakers.clear()
        activeSpeaker.value = null
        statsJob?.cancel()
        statsJob = null
        audio?.stop()
        audio = null
        camera?.release()
        camera = null
        encoder?.release()
        encoder = null
        synchronized(lock) {
            decoders.values.forEach { it.release() }
            decoders.clear()
            surfaces.clear()
        }
        bitrateHints.clear()
        // The call is over even though _state still shows it until below.
        updateProximity(forceOff = true)
        notifications?.cancelIncoming()
        if (missed) notifications?.missed(ended)
        CallService.stop(context)
        answerRequested.value = false
        _state.value = ended
        clearJob?.cancel()
        clearJob = scope.launch {
            // An unanswered call of mine waits for Try again, Send a message or Close.
            delay(if (waitsForChoice(ended)) NO_ANSWER_LINGER_MS else ENDED_LINGER_MS)
            if (_state.value?.callId == ended.callId && _state.value?.ended == true) {
                _state.value = null
                minimized.value = false
            }
        }
    }

    // ---- Group calls ------------------------------------------------------------------------

    /**
     * Starts a group call: rings every other member of [group] in one session. The session is the
     * group's id, so everyone who gets a ring can find the group (and who else to connect to).
     */
    suspend fun placeGroup(group: social.hop.data.model.Group, video: Boolean): Result<Unit> = runCatching {
        if (_state.value?.let { !it.ended } == true) error("You're already in a call")
        val me = backend.me()
        val others = group.members.filter { it.feed != me.feed }
        if (others.isEmpty()) error("There is nobody else in this group")
        if (others.size + 1 > MAX_GROUP_CALL) error("Group calls are for up to $MAX_GROUP_CALL people")
        // A session of its own for every call: declining this one must not decline the next.
        val session = newSession(group.id)
        clearJob?.cancel()
        minimized.value = false
        val legs = ArrayList<Leg>()
        for (m in others) {
            profiles[m.feed] = m
            runCatching { backend.callStart(m.feed, video, session) }.onSuccess { legs += Leg(it, m, CallState.Outgoing) }
        }
        if (legs.isEmpty()) error("Couldn't reach anyone in the group")
        _state.value = CallUi(
            callId = session, peer = legs.first().peer, outgoing = true, state = CallState.Outgoing,
            video = video, cameraOn = video, session = session, groupName = group.name, legs = legs,
            groupId = group.id, startedAt = clock(),
        )
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
    }

    private fun aggregate(legs: List<Leg>, cur: CallUi): CallState {
        val live = legs.filter { it.state !is CallState.Ended }
        return when {
            live.isEmpty() -> CallState.Ended((legs.lastOrNull()?.state as? CallState.Ended)?.reason ?: "ended")
            live.any { it.state == CallState.Active } -> CallState.Active
            cur.state == CallState.Incoming && live.any { it.state == CallState.Incoming } -> CallState.Incoming
            live.any { it.state == CallState.Connecting } -> CallState.Connecting
            live.any { it.state == CallState.Ringing } -> CallState.Ringing
            else -> CallState.Outgoing
        }
    }

    /** The group a session belongs to, if this phone knows exactly one. */
    private suspend fun groupOf(session: String): social.hop.data.model.Group? {
        val prefix = session.take(SESSION_GROUP_HEX)
        return runCatching { backend.groups() }.getOrNull()?.filter { it.id.startsWith(prefix) }?.singleOrNull()
    }

    /**
     * Whether [feed] may ring us for, or join, the group call [session]: both of us must be current
     * members of a group small enough for a call. A session is easy to learn or guess; membership is
     * not, so an unknown group allows nothing.
     */
    private suspend fun mayJoin(session: String, feed: String): Pair<Boolean, social.hop.data.model.Group?> {
        val group = groupOf(session) ?: return false to null
        val me = runCatching { backend.me().feed }.getOrNull() ?: return false to group
        val members = group.members.map { it.feed }
        return (members.size <= MAX_GROUP_CALL && me in members && feed in members && feed != me) to group
    }

    private suspend fun onGroupUpdate(u: CallUpdate) {
        val session = u.session ?: return
        val cur0 = _state.value
        var group: social.hop.data.model.Group? = null
        if (u.state == CallState.Incoming && cur0?.legs?.none { it.callId == u.callId } != false) {
            // A new leg rings us (or would be picked up at once): only from a member of the group.
            val (ok, g) = mayJoin(session, u.peer)
            if (!ok) {
                runCatching { backend.callDecline(u.callId) }
                return
            }
            group = g
        }
        val cur = _state.value
        if (cur == null || cur.ended) {
            // Only a new invitation starts anything; echoes of calls we closed are ignored.
            if (u.state != CallState.Incoming) return
            if (session in rejectedSessions) {
                runCatching { backend.callDecline(u.callId) }
                // Someone is still dialling into the call we turned down: it's still on.
                group?.let { g -> runCatching { profileOf(u.peer) }.getOrNull()?.let { p -> noteOngoing(g.id, session, u.video, listOf(p), confirmed = false) } }
                return
            }
            val peer = runCatching { profileOf(u.peer) }.getOrNull() ?: return
            clearJob?.cancel()
            minimized.value = false
            val ui = CallUi(
                callId = session, peer = peer, outgoing = false, state = CallState.Incoming, video = u.video, cameraOn = false,
                session = session, groupName = group?.name,
                legs = listOf(Leg(u.callId, peer, CallState.Incoming, u.remoteMuted, u.remoteCameraOn)),
                groupId = group?.id, startedAt = clock(),
            )
            _state.value = ui
            notifications?.incoming(ui)
            return
        }
        if (cur.session != session) {
            // Busy with another call.
            if (u.state == CallState.Incoming) runCatching { backend.callDecline(u.callId) }
            return
        }
        val known = cur.legs.firstOrNull { it.callId == u.callId }
        if (known?.state is CallState.Ended) return
        val joined = cur.state != CallState.Incoming
        val dialedUs = known == null && u.state == CallState.Incoming
        // Someone in the call connects to us as the group forms: we are in, so pick up.
        if (dialedUs && joined) scope.launch { runCatching { backend.callAccept(u.callId, cur.cameraOn) } }
        val peer = known?.peer ?: runCatching { profileOf(u.peer) }.getOrNull() ?: return
        val legState = if (dialedUs && joined) CallState.Connecting else u.state
        val leg = Leg(u.callId, peer, legState, u.remoteMuted, u.remoteCameraOn, known?.remoteSize)
        val legs = if (known == null) cur.legs + leg else cur.legs.map { if (it.callId == u.callId) leg else it }
        val state = aggregate(legs, cur)
        val next = cur.copy(
            legs = legs,
            state = state,
            video = cur.video || u.video,
            remoteCameraOn = legs.any { it.remoteCameraOn },
            remoteMuted = legs.filter { it.state !is CallState.Ended }.let { l -> l.isNotEmpty() && l.all { it.remoteMuted } },
            activeSince = if (state == CallState.Active) cur.activeSince ?: clock() else cur.activeSince,
        )
        _state.value = next
        if (legState is CallState.Ended) {
            audio?.removeLeg(u.callId)
            releaseDecoder(u.callId)
            speakers.remove(u.callId)
        }
        when {
            state is CallState.Ended -> {
                if (cur.state == CallState.Incoming) rejectedSessions += session
                finish(next, missed = cur.state == CallState.Incoming && state.reason != "declined")
            }
            state == CallState.Active && cur.state != CallState.Active -> {
                notifications?.cancelIncoming()
                startMedia(next)
                if (next.cameraOn && next.video) startCamera()
                startStats()
                CallService.update(context, next)
                connectMesh()
            }
            legState == CallState.Active && known?.state != CallState.Active -> {
                // A newcomer needs a picture to start from, and to know if we are muted or have
                // the camera off (set before their connection existed).
                encoder?.requestKeyframe()
                if (next.muted || (next.video && !next.cameraOn)) scope.launch {
                    if (next.muted) runCatching { backend.callSetMuted(u.callId, true) }
                    if (next.video && !next.cameraOn) runCatching { backend.callSetCamera(u.callId, false) }
                }
                startStats()
            }
        }
    }

    /**
     * Connects to the other members we have no connection with yet. Of any two people in a group
     * call the one with the smaller feed id dials, so each pair is connected exactly once; the
     * other picks up. Members who turned the call down turn this down silently.
     */
    private fun connectMesh() {
        scope.launch {
            val s = _state.value ?: return@launch
            val session = s.session ?: return@launch
            if (s.ended || s.state == CallState.Incoming) return@launch
            val me = runCatching { backend.me() }.getOrNull() ?: return@launch
            val group = groupOf(session) ?: return@launch
            if (group.members.size > MAX_GROUP_CALL || group.members.none { it.feed == me.feed }) return@launch
            for (m in group.members) {
                if (m.feed <= me.feed) continue
                val cur = _state.value ?: return@launch
                if (cur.session != session || cur.ended) return@launch
                if (cur.legs.any { it.peer.feed == m.feed && it.state !is CallState.Ended }) continue
                profiles[m.feed] = m
                val id = runCatching { backend.callStart(m.feed, cur.video, session) }.getOrNull() ?: continue
                _state.update { c ->
                    if (c?.session == session && c.legs.none { it.callId == id }) c.copy(legs = c.legs + Leg(id, m, CallState.Outgoing)) else c
                }
            }
        }
    }

    private fun acceptGroup(s: CallUi, video: Boolean) {
        answerRequested.value = false
        val incoming = s.legs.filter { it.state == CallState.Incoming }
        _state.value = s.copy(
            cameraOn = video, video = s.video || video, state = CallState.Connecting,
            legs = s.legs.map { if (it.state == CallState.Incoming) it.copy(state = CallState.Connecting) else it },
        )
        sounds?.stopRinging()
        notifications?.cancelIncoming()
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
        scope.launch {
            incoming.forEach { runCatching { backend.callAccept(it.callId, video) } }
            connectMesh()
        }
    }

    private fun declineGroup(s: CallUi) {
        sounds?.stopRinging()
        rejectedSessions += s.session!!
        scope.launch {
            s.liveLegs.forEach { runCatching { backend.callDecline(it.callId) } }
            if (_state.value?.callId == s.callId && _state.value?.ended == false) finish(s.copy(state = CallState.Ended("declined")), missed = false)
        }
    }

    private fun endGroup(s: CallUi) {
        scope.launch {
            s.liveLegs.forEach { leg ->
                runCatching { if (leg.state == CallState.Incoming) backend.callDecline(leg.callId) else backend.callEnd(leg.callId) }
            }
            if (_state.value?.callId == s.callId && _state.value?.ended == false) finish(s.copy(state = CallState.Ended("hangup")), missed = false)
        }
    }

    // ---- Joining a group call already in progress --------------------------------------------

    /**
     * The group call running in [groupId] that I'm not in, or null. Combines what this phone saw
     * (rings it declined or missed, a call it left) with what members report ([refreshOngoing]);
     * null while I'm in that call (or any call). For the group chat's join banner.
     */
    /** profile (#97): every group call running that I'm not in, newest first (Discover's "Live now"). */
    val ongoingCalls: Flow<List<OngoingGroupCall>>
        get() = combine(ongoing, _state) { map, cur ->
            if (cur != null && !cur.ended) emptyList() else map.values.sortedByDescending { it.seenAt }
        }.distinctUntilChanged()

    fun ongoingGroupCall(groupId: String): Flow<OngoingGroupCall?> =
        combine(ongoing, _state) { map, cur ->
            val live = map[groupId] ?: return@combine null
            if (cur != null && !cur.ended) null else live
        }.distinctUntilChanged()

    /**
     * Asks the group's members whether its call is still running (takes a few seconds; the
     * banner polls this while the group chat is open). Forgets a call nobody reports any more:
     * at once if a member had confirmed it, after [HINT_TTL_MS] if only this phone had seen it
     * (members on 0.3 can't answer, so their calls are only known from rings).
     */
    suspend fun refreshOngoing(groupId: String) {
        val live = runCatching { backend.callProbeGroup(groupId) }.getOrNull()
        val now = clock()
        if (live != null && live.participants.isNotEmpty()) {
            val people = live.participants.mapNotNull { f -> runCatching { profileOf(f) }.getOrNull() }
            noteOngoing(groupId, live.session, live.video, people, confirmed = true, replace = true)
        } else {
            ongoing.update { m ->
                val h = m[groupId] ?: return@update m
                if (h.confirmed || now - h.seenAt > HINT_TTL_MS) m - groupId else m
            }
        }
    }

    private fun noteOngoing(groupId: String, session: String, video: Boolean, people: List<Profile>, confirmed: Boolean, replace: Boolean = false) {
        if (people.isEmpty()) return
        val now = clock()
        ongoing.update { m ->
            val old = m[groupId]?.takeIf { it.session == session && !replace }
            val merged = ((old?.participants ?: emptyList()) + people).distinctBy { it.feed }
            m + (groupId to OngoingGroupCall(groupId, session, video || old?.video == true, merged, now, confirmed || old?.confirmed == true))
        }
    }

    /** After a group call ends here: remember it if it's likely still going without me. */
    private fun rememberOngoing(ended: CallUi) {
        val groupId = ended.groupId ?: return
        val session = ended.session ?: return
        val wasIn = ended.activeSince != null
        val reason = (ended.state as? CallState.Ended)?.reason
        // Rang and I didn't pick up: the people ringing me are in it. Left it: the ones still talking are.
        val others = if (!wasIn) ended.legs.map { it.peer } else ended.legs.filter { it.state == CallState.Active }.map { it.peer }
        val stillOn = if (!wasIn) !ended.outgoing else reason == "hangup" && others.size >= 2
        if (stillOn) noteOngoing(groupId, session, ended.video, others, confirmed = false, replace = true) else ongoing.update { it - groupId }
    }

    /**
     * Joins the group call running in [groupId]: dials everyone in it with the call's session,
     * as a member arriving late. Members already in the call pick up such a leg automatically
     * (0.3 builds too), and the core checks the session on both ends. Microphone (and camera
     * for [video]) permission must already be granted.
     */
    suspend fun joinGroup(groupId: String, video: Boolean): Result<Unit> = runCatching {
        if (_state.value?.let { !it.ended } == true) error("You're already in a call")
        val group = runCatching { backend.groups() }.getOrNull()?.firstOrNull { it.id == groupId } ?: error("This group isn't on this phone")
        val me = backend.me()
        if (group.members.none { it.feed == me.feed }) error("You're not in this group")
        val live = ongoing.value[groupId] ?: run { refreshOngoing(groupId); ongoing.value[groupId] } ?: error("That call has ended")
        val members = group.members.associateBy { it.feed }
        val targets = live.participants.mapNotNull { members[it.feed] }.filter { it.feed != me.feed }
        if (targets.isEmpty()) error("That call has ended")
        if (targets.size + 1 > MAX_GROUP_CALL) error("Group calls are for up to $MAX_GROUP_CALL people")
        rejectedSessions -= live.session
        clearJob?.cancel()
        minimized.value = false
        note.value = null
        val legs = ArrayList<Leg>()
        for (m in targets) {
            profiles[m.feed] = m
            runCatching { backend.callStart(m.feed, video, live.session) }.onSuccess { legs += Leg(it, m, CallState.Outgoing) }
        }
        if (legs.isEmpty()) error("Couldn't reach anyone in the call")
        ongoing.update { it - groupId }
        _state.value = CallUi(
            callId = live.session, peer = legs.first().peer, outgoing = true, state = CallState.Outgoing,
            video = video, cameraOn = video, session = live.session, groupName = group.name, legs = legs,
            groupId = group.id, startedAt = clock(), joined = true,
        )
        CallService.start(context, _state.value!!)
        if (video) startCamera(previewOnly = true)
    }

    companion object {
        /** How long a group call this phone only saw ringing is offered for joining, unless a member confirms it. */
        const val HINT_TTL_MS = 3 * 60_000L

        /** Most people in one group call, counting yourself. */
        const val MAX_GROUP_CALL = 4
        /** Hex characters of the group id a session starts with (the rest is random, per call). */
        private const val SESSION_GROUP_HEX = 16
        private val random = java.security.SecureRandom()

        /** A session for a new call in group [groupId]: 16 hex of the group id, 8 random hex (24 in all). */
        internal fun newSession(groupId: String): String {
            val nonce = ByteArray(4).also { random.nextBytes(it) }
            return groupId.take(SESSION_GROUP_HEX) + nonce.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        /** How long "Call ended" stays on screen. */
        const val ENDED_LINGER_MS = 1_600L

        /** How long the no-answer screen waits for a choice before closing on its own. */
        const val NO_ANSWER_LINGER_MS = 30_000L

        /** End reasons that mean the other side never picked up. */
        val NO_ANSWER_REASONS = setOf("missed", "timeout", "no answer", "no_answer", "declined", "busy", "unreachable")

        /**
         * A one-to-one call I placed that never connected: its ended screen stays (with Try
         * again and Send a message) until I choose, or [NO_ANSWER_LINGER_MS]. Every other end
         * clears after [ENDED_LINGER_MS].
         */
        fun waitsForChoice(call: CallUi): Boolean {
            val reason = (call.state as? CallState.Ended)?.reason ?: return false
            return call.outgoing && !call.isGroup && call.activeSince == null && reason in NO_ANSWER_REASONS
        }

        /** At most one "tried to call you" notification per caller in this long. */
        const val REFUSED_NOTE_GAP_MS = 10 * 60_000L
    }
}
