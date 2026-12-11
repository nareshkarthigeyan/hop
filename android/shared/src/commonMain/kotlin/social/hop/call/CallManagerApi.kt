package social.hop.call

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import social.hop.data.model.Profile
import social.hop.data.HopBackend
import social.hop.platform.PlatformContext

/**
 * Owns the one call at a time (Android: CallManager.kt, with audio, camera, ringing and the
 * call service; desktop: calls come in phase 2 of docs/DESKTOP.md). The members here are what
 * shared screens use.
 */
expect class CallManager(
    context: PlatformContext?,
    backend: HopBackend,
    scope: CoroutineScope,
    clock: () -> Long = System::currentTimeMillis,
    historyStore: CallLogStore? = null,
) {
    /** The call, if any (null when there is none). */
    val state: StateFlow<CallUi?>

    /** The call screen is tucked away behind a "Return to call" bar. */
    val minimized: MutableStateFlow<Boolean>

    /** Finished calls (Messages' Calls tab, chat rows). */
    val history: CallHistory

    /** The feed id of whoever is talking in a group call. */
    val activeSpeaker: MutableStateFlow<String?>

    fun start()

    suspend fun followForCalls(peer: Profile): Result<Profile>

    suspend fun askToCall(peer: Profile): Result<Unit>

    /** Every group call running that I'm not in, newest first. */
    val ongoingCalls: Flow<List<OngoingGroupCall>>

    fun ongoingGroupCall(groupId: String): Flow<OngoingGroupCall?>

    suspend fun refreshOngoing(groupId: String)

    suspend fun joinGroup(groupId: String, video: Boolean): Result<Unit>
}
