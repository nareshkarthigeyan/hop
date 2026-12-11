package social.hop.ui.call

import androidx.compose.runtime.Composable
import social.hop.call.CallManager
import social.hop.call.CallUi

/** No calls on the desktop yet (phase 2): the call state never becomes non-null here. */
@Composable
actual fun CallScreen(calls: CallManager, call: CallUi) {}

@Composable
actual fun ReturnToCallBar(call: CallUi, onClick: () -> Unit) {}
