package social.hop.call

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import social.hop.data.HopBackend
import social.hop.data.model.Profile
import social.hop.platform.PlatformContext
import social.hop.platform.filesDir

/**
 * Calls on the desktop come in phase 2 (docs/DESKTOP.md): until then this keeps the call
 * history the phone's screens show and says so when a call is placed.
 */
actual class CallManager actual constructor(
    context: PlatformContext?,
    private val backend: HopBackend,
    scope: CoroutineScope,
    clock: () -> Long,
    historyStore: CallLogStore?,
) {
    actual val state: StateFlow<CallUi?> = MutableStateFlow(null)
    actual val minimized: MutableStateFlow<Boolean> = MutableStateFlow(false)
    actual val history: CallHistory = CallHistory(
        historyStore ?: context?.let { FileCallLogStore(java.io.File(it.filesDir, "call_history.txt")) } ?: MemoryCallLogStore(),
        scope,
    )
    actual val activeSpeaker: MutableStateFlow<String?> = MutableStateFlow(null)

    actual fun start() {}

    actual suspend fun followForCalls(peer: Profile): Result<Profile> = runCatching {
        backend.follow(peer.feed)
        backend.profile(peer.feed)
    }

    actual suspend fun askToCall(peer: Profile): Result<Unit> = Result.failure(IllegalStateException(NOT_YET))

    actual val ongoingCalls: Flow<List<OngoingGroupCall>> = flowOf(emptyList())

    actual fun ongoingGroupCall(groupId: String): Flow<OngoingGroupCall?> = flowOf(null)

    actual suspend fun refreshOngoing(groupId: String) {}

    actual suspend fun joinGroup(groupId: String, video: Boolean): Result<Unit> = Result.failure(IllegalStateException(NOT_YET))

    companion object {
        const val NOT_YET = "Calls aren't on the computer yet. Call from your phone."
    }
}
