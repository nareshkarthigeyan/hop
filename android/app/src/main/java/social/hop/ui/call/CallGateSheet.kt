package social.hop.ui.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.call.CallGate
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/**
 * Shown instead of placing a one-to-one call when we don't follow each other ([CallGate]):
 * Follow (when I don't follow them) and Ask to call (when they don't follow me, a plain DM).
 * Once following makes it mutual, the sheet offers the call itself.
 */
@Composable
fun CallGateSheet(peer: Profile, video: Boolean, onDismiss: () -> Unit, onCall: (Profile) -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    var p by remember(peer.feed) { mutableStateOf(peer) }
    var busy by remember { mutableStateOf(false) }
    val first = p.name.substringBefore(' ')
    val decision = CallGate.outgoing(p)

    HopSheet(onDismiss, tag = "call-gate-sheet") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(p, 40.dp, contentDescription = null)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1)
                Text(p.atHandle, style = HopTheme.type.callout, color = c.secondary, maxLines = 1)
            }
        }
        Spacer(Modifier.height(Space.l))
        Text("You can call people who follow you back.", style = HopTheme.type.title, color = c.text, modifier = Modifier.testTag("call-gate-text"))
        Spacer(Modifier.height(Space.xs))
        Text(
            when {
                decision == CallGate.Outgoing.Call -> "You follow each other now."
                !p.iFollow && !p.followsMe -> "You and $first don't follow each other yet."
                !p.iFollow -> "$first follows you. Follow them back to call."
                else -> "$first doesn't follow you yet. Ask them to, and you can call each other."
            },
            style = HopTheme.type.callout,
            color = c.secondary,
        )
        Spacer(Modifier.height(Space.xl))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            when (decision) {
                CallGate.Outgoing.Call -> PillButton(
                    if (video) "Video call" else "Call",
                    { haptics.tick(); onCall(p) },
                    style = ButtonStyle.Ink,
                    leading = if (video) HopIcons.Video else HopIcons.Phone,
                    modifier = Modifier.weight(1f).testTag("call-gate-call"),
                )
                is CallGate.Outgoing.Explain -> {
                    if (decision.follow) {
                        PillButton(
                            if (p.followsMe) "Follow back" else "Follow",
                            {
                                haptics.tick()
                                busy = true
                                scope.launch {
                                    container.calls.followForCalls(p)
                                        .onSuccess { p = it }
                                        .onFailure { e -> container.toast(e.friendly()) }
                                    busy = false
                                }
                            },
                            style = ButtonStyle.Ink,
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("call-gate-follow"),
                        )
                    }
                    if (decision.ask) {
                        PillButton(
                            "Ask to call",
                            {
                                haptics.send()
                                busy = true
                                scope.launch {
                                    container.calls.askToCall(p)
                                        .onSuccess { container.toast("Asked $first to follow you back"); onDismiss() }
                                        .onFailure { e -> container.toast(e.friendly()) }
                                    busy = false
                                }
                            },
                            style = ButtonStyle.Outline,
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("call-gate-ask"),
                        )
                    }
                }
                CallGate.Outgoing.Unreachable -> PillButton("Close", onDismiss, style = ButtonStyle.Outline, modifier = Modifier.weight(1f))
            }
        }
    }
}
