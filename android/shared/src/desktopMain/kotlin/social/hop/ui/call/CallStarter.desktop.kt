package social.hop.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import social.hop.data.model.Profile
import social.hop.ui.common.LocalAppContainer

/**
 * Calls on the computer, voice only for now: the friends rule ([social.hop.call.CallGate],
 * explained by [CallGateSheet]) as on the phone; the system asks for the microphone itself the
 * first time the call opens it (macOS shows the app's description).
 */
@Composable
actual fun rememberCallStarter(): (Profile, Boolean) -> Unit {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    var gated by remember { mutableStateOf<Pair<Profile, Boolean>?>(null) }
    fun place(p: Profile, video: Boolean) {
        if (!social.hop.call.DesktopAudio.hasMicrophone()) return container.toast("Hop can't find a microphone on this computer.")
        scope.launch { container.calls.place(p, video).onFailure { e -> container.toast(e.message ?: "Couldn't start the call") } }
    }
    gated?.let { (p, video) ->
        CallGateSheet(p, video, onDismiss = { gated = null }, onCall = { fresh -> gated = null; place(fresh, video) })
    }
    return remember(container) {
        { p: Profile, video: Boolean ->
            scope.launch {
                val (fresh, decision) = container.calls.outgoingGate(p)
                if (decision is social.hop.call.CallGate.Outgoing.Explain) gated = fresh to video else place(fresh, video)
            }
        }
    }
}

@Composable
actual fun rememberGroupCallStarter(): (social.hop.data.model.Group, Boolean) -> Unit {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    return remember(container) {
        { g, video ->
            if (!social.hop.call.DesktopAudio.hasMicrophone()) container.toast("Hop can't find a microphone on this computer.")
            else scope.launch { container.calls.placeGroup(g, video).onFailure { e -> container.toast(e.message ?: "Couldn't start the call") } }
        }
    }
}

@Composable
actual fun rememberGroupCallJoiner(): (social.hop.call.OngoingGroupCall) -> Unit {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    return remember(container) {
        { live -> scope.launch { container.calls.joinGroup(live.groupId, false).onFailure { e -> container.toast(e.message ?: "Couldn't join the call") } } }
    }
}

