package social.hop.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import social.hop.call.CallManager
import social.hop.data.model.Profile
import social.hop.ui.common.LocalAppContainer

@Composable
actual fun rememberCallStarter(): (Profile, Boolean) -> Unit {
    val container = LocalAppContainer.current
    return remember(container) { { _, _ -> container.toast(CallManager.NOT_YET) } }
}

@Composable
actual fun rememberGroupCallStarter(): (social.hop.data.model.Group, Boolean) -> Unit {
    val container = LocalAppContainer.current
    return remember(container) { { _, _ -> container.toast(CallManager.NOT_YET) } }
}

@Composable
actual fun rememberGroupCallJoiner(): (social.hop.call.OngoingGroupCall) -> Unit {
    val container = LocalAppContainer.current
    return remember(container) { { _ -> container.toast(CallManager.NOT_YET) } }
}
