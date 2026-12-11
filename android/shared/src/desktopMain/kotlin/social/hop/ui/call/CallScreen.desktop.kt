package social.hop.ui.call

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import social.hop.call.CallManager
import social.hop.call.CallNote
import social.hop.call.CallQuality
import social.hop.call.CallUi
import social.hop.call.Leg
import social.hop.call.quality
import social.hop.data.model.CallState
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

// The phone's call screen (CallScreen.kt, GroupCallScreen.kt on Android) for the computer:
// the same layout, type and controls, voice only. Keep the two in step.

/** The note for a video call taken here: the computer has no video yet. */
private fun noteText(note: CallNote): String =
    if (note == CallManager.VIDEO_NOTE) "Video isn't on the computer yet, so calls here are voice only." else note.text

fun callStatus(call: CallUi, now: Long): String = when (val s = call.state) {
    CallState.Incoming -> if (call.isGroup) (if (call.video) "Incoming group video call" else "Incoming group call") else if (call.video) "Incoming video call" else "Incoming call"
    CallState.Outgoing, CallState.Ringing -> if (call.joined) "Joining…" else if (s == CallState.Outgoing) "Calling…" else "Ringing…"
    CallState.Connecting -> if (call.joined) "Joining…" else "Connecting…"
    CallState.Active -> duration(now - (call.activeSince ?: now))
    is CallState.Ended -> when (s.reason) {
        "declined" -> if (call.outgoing) "Declined" else "Call ended"
        "missed", "timeout", "no answer", "no_answer" -> if (call.outgoing) "No answer" else "Missed call"
        "busy" -> "Busy"
        "unreachable" -> if (call.isGroup) "Couldn't reach anyone" else "Couldn't reach ${call.peer.name.substringBefore(' ')}"
        "refused" -> "Calls are only for people within two hops"
        social.hop.call.CallGate.NOT_FOLLOWING -> social.hop.call.CallGate.refusedStatus(call.peer)
        "connection lost" -> "Connection lost"
        else -> "Call ended"
    }
}

fun duration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

@Composable
internal fun rememberNow(running: Boolean): Long {
    val container = LocalAppContainer.current
    val now by produceState(container.clock(), running) {
        while (running) {
            value = container.clock()
            delay(1000 - value % 1000)
        }
    }
    return now
}

@Composable
actual fun CallScreen(calls: CallManager, call: CallUi) {
    androidx.compose.ui.backhandler.BackHandler(enabled = !call.ended) { calls.minimized.value = true }
    val shown by calls.note.collectAsStateWithLifecycle()
    // A video call rings here too: say up front that it will be voice.
    val note = shown ?: if (call.video && call.state == CallState.Incoming) CallManager.VIDEO_NOTE else null
    val accept: (Boolean) -> Unit = { video -> calls.accept(video) }
    Box(Modifier.fillMaxSize().background(HopTheme.colors.background).clickable(remember { MutableInteractionSource() }, null) {}.testTag("call-screen"), contentAlignment = Alignment.TopCenter) {
        // The phone's screen, phone-wide, in the middle of the window.
        Box(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            if (call.isGroup) GroupCall(calls, call, accept, note) else VoiceCall(calls, call, accept, note)
        }
    }
}

@Composable
private fun VoiceCall(calls: CallManager, call: CallUi, accept: (Boolean) -> Unit, note: CallNote?) {
    val c = HopTheme.colors
    val now = rememberNow(call.state == CallState.Active)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopRow(onMinimize = { calls.minimized.value = true }, tint = c.text, hidden = call.ended)
        Spacer(Modifier.weight(0.7f))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(220.dp)) {
            val waiting = call.state == CallState.Outgoing || call.state == CallState.Ringing || call.state == CallState.Incoming || call.state == CallState.Connecting
            if (waiting && !HopTheme.reducedMotion) Ripples(c.text.copy(alpha = 0.08f))
            Avatar(call.peer, 132.dp, modifier = Modifier.testTag("call-avatar"))
        }
        Spacer(Modifier.height(Space.l))
        Text(call.peer.name, style = HopTheme.type.display, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = Space.xl))
        Spacer(Modifier.height(6.dp))
        Text(callStatus(call, now), style = HopTheme.type.bodyLarge.copy(fontFeatureSettings = "tnum"), color = c.secondary, modifier = Modifier.testTag("call-status"))
        Spacer(Modifier.height(Space.m))
        Box(Modifier.height(24.dp)) {
            if (call.state == CallState.Active) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    call.stats?.let { QualityBars(it.quality(), c.text, c.hairline) }
                    Text(
                        listOfNotNull(
                            call.stats?.let { if (it.direct) "Direct" else "Relayed" },
                            if (call.remoteMuted) "${call.peer.name.substringBefore(' ')} is muted" else null,
                        ).joinToString(" · ").ifEmpty { "Connected" },
                        style = HopTheme.type.caption,
                        color = c.secondary,
                        modifier = Modifier.testTag("call-quality"),
                    )
                }
            } else if (call.state != CallState.Incoming && !call.ended) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(HopIcons.Lock, null, Modifier.size(12.dp), tint = c.secondary)
                    Spacer(Modifier.width(5.dp))
                    Text("End-to-end encrypted, device to device", style = HopTheme.type.caption, color = c.secondary)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (note != null && !call.ended) {
            NoteLine(note, dark = false)
            Spacer(Modifier.height(Space.l))
        }
        if (call.state == CallState.Incoming) {
            IncomingControls(call, onDecline = calls::decline, onAccept = accept, dark = false)
        } else if (!call.ended) {
            ActiveControls(calls, call, dark = false)
        } else {
            val nav = LocalNavigator.current
            val startCall = rememberCallStarter()
            CallEndedFigure(
                call,
                onTryAgain = { calls.dismissEnded(); startCall(call.peer, false) },
                onMessage = { calls.dismissEnded(); nav.chat(call.peer.feed) },
                onClose = calls::dismissEnded,
            )
        }
        Spacer(Modifier.height(Space.xxl))
    }
}

@Composable
internal fun CallEndedFigure(call: CallUi, onTryAgain: () -> Unit = {}, onMessage: () -> Unit = {}, onClose: () -> Unit = {}) {
    if (!CallManager.waitsForChoice(call)) {
        Spacer(Modifier.height(132.dp).fillMaxWidth())
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        social.hop.ui.mascot.Mascot(social.hop.ui.mascot.MascotPose.Lonely, width = 200.dp, height = 120.dp, modifier = Modifier.testTag("call-ended-mascot"))
        Spacer(Modifier.height(Space.l))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            social.hop.ui.components.PillButton("Try again", onTryAgain, style = social.hop.ui.components.ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("call-try-again"))
            social.hop.ui.components.PillButton("Send a message", onMessage, style = social.hop.ui.components.ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("call-send-message"))
        }
        Spacer(Modifier.height(Space.s))
        social.hop.ui.components.PillButton("Close", onClose, style = social.hop.ui.components.ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("call-close"))
    }
}

@Composable
private fun TopRow(onMinimize: () -> Unit, tint: Color, hidden: Boolean) {
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!hidden) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onMinimize).semantics { contentDescription = "Minimize call" }.testTag("call-minimize"),
                contentAlignment = Alignment.Center,
            ) { Icon(HopIcons.Chevron, null, Modifier.size(22.dp).rotate(90f), tint = tint) }
        }
    }
}

@Composable
private fun Ripples(color: Color) {
    val t = rememberInfiniteTransition(label = "ripples")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "p")
    Canvas(Modifier.fillMaxSize()) {
        val base = 66.dp.toPx()
        val max = size.minDimension / 2
        for (i in 0 until 2) {
            val f = (p + i * 0.5f) % 1f
            val eased = FastOutSlowInEasing.transform(f)
            drawCircle(color.copy(alpha = color.alpha * (1f - f) * 1.6f), radius = base + (max - base) * eased, style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun QualityBars(q: CallQuality, on: Color, off: Color) {
    val lit = when (q) { CallQuality.Good -> 3; CallQuality.Fair -> 2; CallQuality.Poor -> 1 }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.height(12.dp).testTag("quality-$q")) {
        for (i in 0 until 3) Box(Modifier.width(3.dp).height((5 + i * 3.5f).dp).background(if (i < lit) on else off, RoundedCornerShape(1.dp)))
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit, tag: String, on: Boolean = false, dark: Boolean, fill: Color? = null, size: Dp = 60.dp) {
    val c = HopTheme.colors
    val bg = fill ?: when {
        dark && on -> Color.White
        dark -> Color.White.copy(alpha = 0.16f)
        on -> c.text
        else -> c.raised
    }
    val tint = when {
        fill != null -> Color.White
        dark && on -> Color.Black
        dark -> Color.White
        on -> c.background
        else -> c.text
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(size).clip(CircleShape).background(bg).clickable(onClick = onClick).semantics { contentDescription = label }.testTag(tag),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(26.dp), tint = tint) }
        Spacer(Modifier.height(8.dp))
        Text(label, style = HopTheme.type.caption, color = if (dark) Color.White.copy(alpha = 0.85f) else c.secondary)
    }
}

@Composable
private fun ActiveControls(calls: CallManager, call: CallUi, dark: Boolean) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xxl), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
        RoundButton(if (call.muted) HopIcons.MicOff else HopIcons.Mic, if (call.muted) "Unmute" else "Mute", calls::toggleMute, "call-mute", on = call.muted, dark = dark)
        RoundButton(HopIcons.PhoneDown, "End", calls::end, "call-end", dark = dark, fill = c.danger)
    }
}

@Composable
private fun IncomingControls(call: CallUi, onDecline: () -> Unit, onAccept: (Boolean) -> Unit, dark: Boolean) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xxl), horizontalArrangement = Arrangement.SpaceBetween) {
        RoundButton(HopIcons.PhoneDown, "Decline", onDecline, "call-decline", dark = dark, fill = c.danger, size = 68.dp)
        RoundButton(HopIcons.Phone, if (call.video) "Answer (voice)" else "Accept", { onAccept(false) }, "call-accept", dark = dark, fill = c.accent, size = 68.dp)
    }
}

@Composable
private fun NoteLine(note: CallNote, dark: Boolean) {
    Text(
        noteText(note),
        style = HopTheme.type.callout,
        color = if (dark) Color.White.copy(alpha = 0.85f) else HopTheme.colors.secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).testTag("call-permission-note"),
    )
}

// ---- Group calls ---------------------------------------------------------------------

private val VideoInk = Color(0xFF101112)
private val TileColor = Color(0xFF1C1E20)

@Composable
private fun GroupCall(calls: CallManager, call: CallUi, accept: (Boolean) -> Unit, note: CallNote?) {
    val now = rememberNow(call.state == CallState.Active)
    val ringing = call.state == CallState.Incoming
    val legs = if (call.ended) call.legs.take(3) else call.liveLegs.take(3)
    Box(Modifier.fillMaxSize().background(VideoInk).testTag("group-call")) {
        Column(Modifier.fillMaxSize()) {
            TopRow(onMinimize = { calls.minimized.value = true }, tint = Color.White, hidden = call.ended)
            Text(call.groupName ?: "Group call", style = HopTheme.type.title, color = Color.White, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl))
            Text(callStatus(call, now), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().testTag("call-status"))
            Spacer(Modifier.height(Space.m))
            val tiles = legs.size + if (ringing || call.ended) 0 else 1
            Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                val rows = (0 until tiles).chunked(2)
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { row ->
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { i -> Box(Modifier.weight(1f).fillMaxSize()) { if (i < legs.size) RemoteTile(legs[i]) else SelfTile(call) } }
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.m))
            if (note != null && !call.ended) NoteLine(note, dark = true)
            Spacer(Modifier.height(Space.m))
            if (ringing) IncomingControls(call, calls::decline, accept, dark = true)
            else if (!call.ended) ActiveControls(calls, call, dark = true)
            else Spacer(Modifier.height(132.dp))
            Spacer(Modifier.height(Space.xl))
        }
    }
}

@Composable
private fun RemoteTile(leg: Leg) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(TileColor).testTag("tile-${leg.peer.feed}")) {
        Avatar(leg.peer, 72.dp, modifier = Modifier.align(Alignment.Center))
        TileLabel(
            name = leg.peer.name.substringBefore(' '),
            status = when (leg.state) {
                CallState.Connecting -> "Connecting…"
                CallState.Ringing -> "Ringing…"
                CallState.Outgoing -> "Calling…"
                else -> null
            },
            muted = leg.remoteMuted,
            modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

@Composable
private fun SelfTile(call: CallUi) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(TileColor).testTag("tile-self")) {
        Icon(HopIcons.VideoOff, null, Modifier.align(Alignment.Center).size(34.dp), tint = Color.White.copy(alpha = 0.45f))
        TileLabel(name = "You", status = null, muted = call.muted, modifier = Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun TileLabel(name: String, status: String?, muted: Boolean, modifier: Modifier) {
    Row(modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.35f)).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (muted) {
            Icon(HopIcons.MicOff, null, Modifier.size(14.dp), tint = Color.White)
            Spacer(Modifier.size(5.dp))
        }
        Text(listOfNotNull(name.ifEmpty { null }, status).joinToString(" · "), style = HopTheme.type.caption, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A slim bar at the top of the app while a call runs behind it. */
@Composable
actual fun ReturnToCallBar(call: CallUi, onClick: () -> Unit) {
    val c = HopTheme.colors
    val now = rememberNow(call.state == CallState.Active)
    Row(
        Modifier.fillMaxWidth().background(c.text).clickable(onClick = onClick).padding(horizontal = Space.page, vertical = 9.dp).testTag("return-to-call"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(7.dp).background(c.accent, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text("Return to call", style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.background)
        Text(" · ${call.groupName ?: call.peer.name.substringBefore(' ')} · ${callStatus(call, now)}", style = HopTheme.type.label.copy(fontFeatureSettings = "tnum"), color = c.background.copy(alpha = 0.75f))
    }
}
