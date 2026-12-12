package social.hop.ui.call

import androidx.compose.runtime.Composable
import social.hop.call.CallManager
import social.hop.call.CallUi

@Composable
expect fun CallScreen(calls: CallManager, call: CallUi)

/** A slim bar at the top of the app while a call runs behind it. */
@Composable
expect fun ReturnToCallBar(call: CallUi, onClick: () -> Unit)
