package social.hop.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import social.hop.HopApp

/** Decline and hang up from the call notifications. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val calls = (context.applicationContext as? HopApp)?.container?.calls ?: return
        when (intent.action) {
            ACTION_DECLINE -> calls.decline()
            ACTION_HANG_UP -> calls.end()
            ACTION_TOGGLE_MUTE -> calls.toggleMute()
        }
    }

    companion object {
        const val ACTION_DECLINE = "social.hop.call.DECLINE"
        const val ACTION_HANG_UP = "social.hop.call.HANG_UP"
        /** Mute or unmute (the picture-in-picture window's button). */
        const val ACTION_TOGGLE_MUTE = "social.hop.call.TOGGLE_MUTE"
    }
}
