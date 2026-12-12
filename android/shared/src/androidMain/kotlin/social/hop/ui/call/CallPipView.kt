package social.hop.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.call.CallManager
import social.hop.call.CallUi
import social.hop.call.Leg
import social.hop.data.model.CallState
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme

/** The person a group call's small window shows: whoever is talking, else someone with their camera on. */
internal fun pipLeg(call: CallUi, speaker: String?): Leg? {
    val live = call.liveLegs
    return live.firstOrNull { it.callId == speaker }
        ?: live.firstOrNull { it.state == CallState.Active && it.remoteCameraOn }
        ?: live.firstOrNull { it.state == CallState.Active }
        ?: live.firstOrNull()
}

/**
 * The call in a picture-in-picture window: the other person's picture filling it (the active
 * speaker in a group call), or their face when there's no picture, with a quiet line at the
 * bottom. No buttons: the window's own mute and hang-up actions do that.
 */
@Composable
fun PipCallView(calls: CallManager, call: CallUi) {
    val speaker by calls.activeSpeaker.collectAsStateWithLifecycle()
    val now = rememberNow(call.state == CallState.Active)
    Box(Modifier.fillMaxSize().background(HopTheme.colors.stage).testTag("call-pip")) {
        val name: String
        if (call.isGroup) {
            val leg = pipLeg(call, speaker)
            name = leg?.peer?.name?.substringBefore(' ') ?: (call.groupName ?: "Group call")
            if (leg != null && leg.state == CallState.Active && leg.remoteCameraOn) {
                androidx.compose.runtime.key(leg.callId) { RemoteSurface(calls, leg) }
            } else {
                Face { leg?.let { Avatar(it.peer, 56.dp) } }
            }
        } else {
            name = call.peer.name.substringBefore(' ')
            if (call.state == CallState.Active && call.remoteCameraOn) {
                RemoteVideo(calls, call.remoteSize, Modifier.fillMaxSize())
            } else {
                Face { Avatar(call.peer, 56.dp) }
            }
        }
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, HopTheme.colors.stage.copy(alpha = 0.55f))))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (call.muted) {
                Icon(HopIcons.MicOff, "You're muted", Modifier.size(12.dp), tint = HopTheme.colors.onStage)
                Spacer(Modifier.width(4.dp))
            }
            Text(
                "$name · ${callStatus(call, now)}",
                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                color = HopTheme.colors.onStage,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Face(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        content()
        Spacer(Modifier.height(18.dp))
    }
}
