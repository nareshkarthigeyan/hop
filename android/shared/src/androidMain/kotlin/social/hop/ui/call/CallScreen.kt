package social.hop.ui.call

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.call.Access
import social.hop.call.AudioRoute
import social.hop.call.CallMedia
import social.hop.call.CallNote
import social.hop.call.CallPermissions
import social.hop.call.decideCallMedia
import social.hop.call.CallManager
import social.hop.call.CallQuality
import social.hop.call.CallUi
import social.hop.call.quality
import social.hop.data.model.CallState
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import kotlin.math.roundToInt

// ---- Placing calls -------------------------------------------------------------------

/**
 * Starts a one-to-one call after asking for the microphone (and camera for video). Every 1:1
 * call button goes through here (profile, chat header, call history), so this is where the
 * mutual-follow rule ([social.hop.call.CallGate]) is checked: when we don't follow each other
 * the call isn't placed and [CallGateSheet] explains instead.
 */
@Composable
actual fun rememberCallStarter(): (Profile, Boolean) -> Unit {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<Profile, Boolean>?>(null) }
    var gated by remember { mutableStateOf<Pair<Profile, Boolean>?>(null) }
    fun place(p: Profile, video: Boolean, note: CallNote? = null) {
        scope.launch { container.calls.place(p, video, note).onFailure { e -> container.toast(e.message ?: "Couldn't start the call") } }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val (p, video) = pending ?: return@rememberLauncherForActivityResult
        pending = null
        val media = decideAfterPrompt(context, video, result)
        if (!media.canCall) {
            container.toast(media.note?.text ?: "Hop needs the microphone for calls.")
        } else {
            place(p, media.video, media.note)
        }
    }
    fun withPermissions(p: Profile, video: Boolean) {
        val needed = callPermissions(video).filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) place(p, video) else {
            pending = p to video
            launcher.launch(needed.toTypedArray())
        }
    }
    gated?.let { (p, video) ->
        CallGateSheet(p, video, onDismiss = { gated = null }, onCall = { fresh -> gated = null; withPermissions(fresh, video) })
    }
    return remember(launcher) {
        { p: Profile, video: Boolean ->
            scope.launch {
                val (fresh, decision) = container.calls.outgoingGate(p)
                if (decision is social.hop.call.CallGate.Outgoing.Explain) gated = fresh to video else withPermissions(fresh, video)
            }
        }
    }
}

/** What the call can use once the system prompt has answered. */
internal fun decideAfterPrompt(context: android.content.Context, wantVideo: Boolean, result: Map<String, Boolean>): CallMedia = decideCallMedia(
    wantVideo = wantVideo,
    mic = CallPermissions.access(context, Manifest.permission.RECORD_AUDIO, result),
    camera = if (wantVideo) CallPermissions.access(context, Manifest.permission.CAMERA, result) else Access.Granted,
)

internal fun callPermissions(video: Boolean): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (video) add(Manifest.permission.CAMERA)
    if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}

// ---- Status text ---------------------------------------------------------------------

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

/** Clears focus and hides the soft keyboard once, when this composable enters the composition. */
@Composable
internal fun DismissKeyboardOnShow() {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
}

// ---- The screen ----------------------------------------------------------------------

@Composable
actual fun CallScreen(calls: CallManager, call: CallUi) {
    // In a picture-in-picture window: just the picture (its own buttons mute and hang up).
    val inPip by social.hop.call.CallPip.active.collectAsStateWithLifecycle()
    if (inPip) return PipCallView(calls, call)
    val container = LocalAppContainer.current
    val context = LocalContext.current
    BackHandler(enabled = !call.ended) { calls.minimized.value = true }

    var acceptWithVideo by remember { mutableStateOf(false) }
    val acceptLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val media = decideAfterPrompt(context, acceptWithVideo, result)
        if (!media.canCall) {
            // Keep ringing: the note explains, and Accept asks again (or Settings, if blocked).
            calls.answerRequested.value = false
            calls.note.value = media.note
        } else {
            calls.accept(media.video, media.note)
        }
    }
    val accept: (Boolean) -> Unit = { video ->
        val needed = callPermissions(video).filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) calls.accept(video) else {
            acceptWithVideo = video
            acceptLauncher.launch(needed.toTypedArray())
        }
    }
    // Turning the camera on mid-call asks first; a refusal leaves the call as it was.
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) {
            if (calls.state.value?.cameraOn == false) calls.toggleCamera()
        } else {
            val blocked = CallPermissions.access(context, Manifest.permission.CAMERA, emptyMap()) == Access.Blocked
            calls.cameraRefused(CallNote(CallNote.Device.Camera, blocked))
        }
    }
    val onCamera: () -> Unit = {
        if (!call.cameraOn && !CallPermissions.camera(context)) cameraLauncher.launch(Manifest.permission.CAMERA) else calls.toggleCamera()
    }
    val note by calls.note.collectAsStateWithLifecycle()

    val answer by calls.answerRequested.collectAsStateWithLifecycle()
    LaunchedEffect(answer, call.state) {
        if (answer && call.state == CallState.Incoming) accept(call.video)
    }

    // A call can arrive while a text field underneath (a chat composer) has the keyboard up. Left
    // alone, the IME covers Accept/Decline and the ringing call can't be answered.
    DismissKeyboardOnShow()

    val showVideo = call.video && (call.cameraOn || call.remoteCameraOn) && call.state !is CallState.Ended
    Box(Modifier.fillMaxSize().testTag("call-screen")) {
        if (call.isGroup) GroupCall(calls, call, accept, onCamera, note) else if (showVideo) VideoCall(calls, call, accept, onCamera, note) else VoiceCall(calls, call, accept, onCamera, note)
    }
}

@Composable
private fun VoiceCall(calls: CallManager, call: CallUi, accept: (Boolean) -> Unit, onCamera: () -> Unit, note: CallNote?) {
    val c = HopTheme.colors
    val now = rememberNow(call.state == CallState.Active)
    Column(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .clickable(remember { MutableInteractionSource() }, null) {}
            .statusBarsPadding()
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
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
        Text(
            callStatus(call, now),
            style = HopTheme.type.bodyLarge.copy(fontFeatureSettings = "tnum"),
            color = c.secondary,
            modifier = Modifier.testTag("call-status"),
        )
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
                    Text("End-to-end encrypted, phone to phone", style = HopTheme.type.caption, color = c.secondary)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (note != null && !call.ended) {
            PermissionNote(note, dark = false)
            Spacer(Modifier.height(Space.l))
        }
        if (call.state == CallState.Incoming) {
            IncomingControls(call, onDecline = calls::decline, onAccept = accept, dark = false)
        } else if (!call.ended) {
            ActiveControls(calls, call, onCamera, dark = false)
        } else {
            val nav = social.hop.ui.LocalNavigator.current
            val startCall = rememberCallStarter()
            CallEndedFigure(
                call,
                onTryAgain = { calls.dismissEnded(); startCall(call.peer, call.video) },
                onMessage = { calls.dismissEnded(); nav.chat(call.peer.feed) },
                onClose = calls::dismissEnded,
            )
        }
        Spacer(Modifier.height(Space.xxl))
    }
}

/**
 * Where the controls were, once a call is over. A call of mine that was never answered
 * ([social.hop.call.CallManager.waitsForChoice]) shows one lonely friend beside an empty
 * place and stays until I choose Try again, Send a message or Close; other ends leave the
 * same space empty for the moment the screen lingers, so nothing jumps.
 */
@Composable
internal fun CallEndedFigure(call: CallUi, onTryAgain: () -> Unit = {}, onMessage: () -> Unit = {}, onClose: () -> Unit = {}) {
    if (!social.hop.call.CallManager.waitsForChoice(call)) {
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
internal fun TopRow(onMinimize: () -> Unit, tint: Color, hidden: Boolean) {
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!hidden) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onMinimize)
                    .semantics { contentDescription = "Minimize call" }
                    .testTag("call-minimize"),
                contentAlignment = Alignment.Center,
            ) { Icon(HopIcons.Chevron, null, Modifier.size(22.dp).rotate(90f), tint = tint) }
        }
    }
}

/** Calm expanding rings while the call connects. */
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
        for (i in 0 until 3) {
            Box(Modifier.width(3.dp).height((5 + i * 3.5f).dp).background(if (i < lit) on else off, RoundedCornerShape(1.dp)))
        }
    }
}

// ---- Controls ------------------------------------------------------------------------

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tag: String,
    on: Boolean = false,
    dark: Boolean,
    fill: Color? = null,
    size: androidx.compose.ui.unit.Dp = 60.dp,
) {
    val c = HopTheme.colors
    val bg = fill ?: when {
        dark && on -> HopTheme.colors.onStage
        dark -> HopTheme.colors.onStage.copy(alpha = 0.16f)
        on -> c.text
        else -> c.raised
    }
    val tint = when {
        fill != null -> if (fill == c.accent) c.onAccent else c.onStage
        dark && on -> c.stage
        dark -> HopTheme.colors.onStage
        on -> c.background
        else -> c.text
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(bg)
                .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
                .semantics { contentDescription = label }
                .testTag(tag),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(26.dp), tint = tint) }
        Spacer(Modifier.height(8.dp))
        Text(label, style = HopTheme.type.caption, color = if (dark) HopTheme.colors.onStage.copy(alpha = 0.85f) else c.secondary)
    }
}

@Composable
internal fun ActiveControls(calls: CallManager, call: CallUi, onCamera: () -> Unit, dark: Boolean) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
        RoundButton(if (call.muted) HopIcons.MicOff else HopIcons.Mic, if (call.muted) "Unmute" else "Mute", calls::toggleMute, "call-mute", on = call.muted, dark = dark)
        if (call.cameraOn && dark) {
            RoundButton(HopIcons.Flip, "Flip", calls::flipCamera, "call-flip", dark = dark)
        }
        RouteButton(calls, call, dark)
        RoundButton(if (call.cameraOn) HopIcons.Video else HopIcons.VideoOff, if (call.cameraOn) "Camera on" else "Camera", onCamera, "call-camera", on = call.cameraOn, dark = dark)
        RoundButton(HopIcons.PhoneDown, "End", calls::end, "call-end", dark = dark, fill = c.danger)
    }
}

internal fun routeIcon(r: AudioRoute): ImageVector = when (r) {
    AudioRoute.Bluetooth -> HopIcons.Bluetooth
    AudioRoute.Wired -> HopIcons.Headphones
    AudioRoute.Earpiece -> HopIcons.Earpiece
    AudioRoute.Speaker -> HopIcons.Speaker
}

/**
 * Where the sound goes. Phone and speaker only: one plainly named Speaker switch. Two routes
 * with headphones: a switch named after the one in use. Three or more (Bluetooth): a picker.
 */
@Composable
private fun RouteButton(calls: CallManager, call: CallUi, dark: Boolean) {
    val haptics = social.hop.util.rememberHaptics()
    var picking by remember { mutableStateOf(false) }
    val many = call.routes.size > 2
    val named = many || AudioRoute.Bluetooth in call.routes || AudioRoute.Wired in call.routes
    Box {
        RoundButton(
            if (named) routeIcon(call.route) else HopIcons.Speaker,
            if (named) call.route.label else "Speaker",
            {
                when {
                    many -> picking = true
                    named -> call.routes.firstOrNull { it != call.route }?.let { haptics.select(); calls.setRoute(it) }
                    else -> { haptics.select(); calls.toggleSpeaker() }
                }
            },
            "call-speaker",
            on = call.route == AudioRoute.Speaker,
            dark = dark,
        )
        social.hop.ui.components.HopMenu(expanded = picking, onDismiss = { picking = false }) {
            val c = HopTheme.colors
            call.routes.forEach { r ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(r.label, style = HopTheme.type.label, color = c.text) },
                    leadingIcon = { Icon(routeIcon(r), null, Modifier.size(18.dp), tint = c.text) },
                    trailingIcon = if (r == call.route) ({ Icon(HopIcons.Check, "In use", Modifier.size(16.dp), tint = c.text) }) else null,
                    onClick = {
                        picking = false
                        haptics.select()
                        calls.setRoute(r)
                    },
                    modifier = Modifier.testTag("route-${r.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
internal fun IncomingControls(call: CallUi, onDecline: () -> Unit, onAccept: (Boolean) -> Unit, dark: Boolean) {
    val c = HopTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.xxl), horizontalArrangement = Arrangement.SpaceBetween) {
            RoundButton(HopIcons.PhoneDown, "Decline", onDecline, "call-decline", dark = dark, fill = c.danger, size = 68.dp)
            RoundButton(if (call.video) HopIcons.Video else HopIcons.Phone, "Accept", { onAccept(call.video) }, "call-accept", dark = dark, fill = c.accent, size = 68.dp)
        }
        if (call.video) {
            Text(
                "Answer without video",
                style = HopTheme.type.label,
                color = if (dark) HopTheme.colors.onStage else c.text,
                modifier = Modifier.padding(top = Space.l).clip(RoundedCornerShape(8.dp)).clickable { onAccept(false) }.padding(10.dp).testTag("call-accept-voice"),
            )
        }
    }
}

/** One quiet line about a refused permission, with a way to Settings when the system won't ask again. */
@Composable
internal fun PermissionNote(note: CallNote, dark: Boolean) {
    val c = HopTheme.colors
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.xl).testTag("call-permission-note"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            note.text,
            style = HopTheme.type.callout,
            color = if (dark) HopTheme.colors.onStage.copy(alpha = 0.85f) else c.secondary,
            textAlign = TextAlign.Center,
        )
        if (note.blocked) {
            Text(
                "Open settings",
                style = HopTheme.type.label,
                color = if (dark) HopTheme.colors.onStage else c.accent,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { CallPermissions.openAppSettings(context) }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag("call-open-settings"),
            )
        }
    }
}

// ---- Video ---------------------------------------------------------------------------


@Composable
private fun VideoCall(calls: CallManager, call: CallUi, accept: (Boolean) -> Unit, onCamera: () -> Unit, note: CallNote?) {
    val now = rememberNow(call.state == CallState.Active)
    var controls by remember { mutableStateOf(true) }
    // Tap the small picture to swap: yours full screen and theirs small, and back again.
    var swapped by remember { mutableStateOf(false) }
    val remoteVisible = call.state == CallState.Active && call.remoteCameraOn
    val bothVisible = remoteVisible && call.cameraOn
    val localFull = swapped && bothVisible
    LaunchedEffect(bothVisible) { if (!bothVisible) swapped = false }
    Box(
        Modifier
            .fillMaxSize()
            .background(HopTheme.colors.stage)
            .pointerInput(Unit) { detectTapGestures { controls = !controls } },
    ) {
        if (remoteVisible && !localFull) {
            RemoteVideo(calls, call.remoteSize, Modifier.fillMaxSize().testTag("remote-video"))
        } else if (call.cameraOn) {
            // Before the other side's picture arrives, your own camera fills the screen.
            LocalPreview(calls, Modifier.fillMaxSize().testTag("local-full"))
        }
        if (!remoteVisible && !(call.cameraOn && call.state != CallState.Active)) {
            // Nothing to show yet (or their camera is off): their face, quietly.
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(call.peer, 112.dp)
                if (call.state == CallState.Active) {
                    Spacer(Modifier.height(Space.m))
                    Text("Camera off", style = HopTheme.type.callout, color = HopTheme.colors.onStage.copy(alpha = 0.8f))
                }
            }
        }
        // Top: name and status over a soft scrim.
        AnimatedVisibility(controls || call.state != CallState.Active, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(HopTheme.colors.stage.copy(alpha = 0.45f), Color.Transparent)))
                    .statusBarsPadding()
                    .padding(bottom = Space.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TopRow(onMinimize = { calls.minimized.value = true }, tint = HopTheme.colors.onStage, hidden = call.ended)
                Text(call.peer.name, style = HopTheme.type.title, color = HopTheme.colors.onStage)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    if (call.state == CallState.Active) call.stats?.let { QualityBars(it.quality(), HopTheme.colors.onStage, HopTheme.colors.onStage.copy(alpha = 0.3f)) }
                    Text(callStatus(call, now), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = HopTheme.colors.onStage.copy(alpha = 0.85f), modifier = Modifier.testTag("call-status"))
                }
            }
        }
        if (bothVisible) {
            VideoPip(onSwap = { swapped = !swapped }, tag = if (localFull) "remote-pip" else "local-pip") {
                if (localFull) RemoteVideo(calls, call.remoteSize, Modifier.fillMaxSize()) else LocalPreview(calls, Modifier.fillMaxSize())
            }
        }
        AnimatedVisibility(controls || call.state != CallState.Active, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, HopTheme.colors.stage.copy(alpha = 0.55f))))
                    .navigationBarsPadding()
                    .padding(top = Space.xxl, bottom = Space.xxl),
            ) {
                if (note != null && !call.ended) {
                    PermissionNote(note, dark = true)
                    Spacer(Modifier.height(Space.l))
                }
                if (call.state == CallState.Incoming) IncomingControls(call, calls::decline, accept, dark = true) else ActiveControls(calls, call, onCamera, dark = true)
            }
        }
    }
}

@Composable
internal fun RemoteVideo(calls: CallManager, size: Pair<Int, Int>?, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // The video is 9:16, close to a phone screen's shape, so filling the screen trims only a
        // sliver from the sides (the same framing as your own full-screen preview).
        val (vw, vh) = size ?: (social.hop.call.VideoSpec.WIDTH to social.hop.call.VideoSpec.HEIGHT)
        val scale = maxOf(constraints.maxWidth / vw.toFloat(), constraints.maxHeight / vh.toFloat())
        val density = LocalDensity.current
        val w = with(density) { (vw * scale).toDp() }
        val h = with(density) { (vh * scale).toDp() }
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        var surface: Surface? = null
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            surface = Surface(st).also { calls.setRemoteSurface(it) }
                        }
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            surface?.let { calls.clearRemoteSurface(it) }
                            surface?.release()
                            surface = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.size(w, h),
        )
    }
}

@Composable
internal fun LocalPreview(calls: CallManager, modifier: Modifier) {
    val view = remember { arrayOfNulls<PreviewView>(1) }
    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                calls.setLocalPreview(surfaceProvider)
                view[0] = this
            }
        },
        modifier = modifier,
    )
    DisposableEffect(Unit) { onDispose { view[0]?.let { calls.clearLocalPreview(it.surfaceProvider) } } }
}

/** The small picture in a corner (yours, or theirs once swapped). Drag it anywhere and it settles into the nearest corner; tap it to swap the two pictures. */
@Composable
private fun VideoPip(onSwap: () -> Unit, tag: String, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(Space.l)) {
        val density = LocalDensity.current
        // 9:16, the same shape as the video that is sent, so the corner shows exactly what they see.
        val pipW = 96.dp
        val pipH = 170.dp
        val maxX = with(density) { (maxWidth - pipW).toPx() }
        val maxY = with(density) { (maxHeight - pipH - 120.dp).toPx() }
        val minY = with(density) { 72.dp.toPx() }
        val pos = remember { Animatable(Offset(maxX, minY), Offset.VectorConverter) }
        val scope = rememberCoroutineScope()
        val reduced = HopTheme.reducedMotion
        Box(
            Modifier
                .offset { IntOffset(pos.value.x.roundToInt(), pos.value.y.roundToInt()) }
                .size(pipW, pipH)
                .clip(RoundedCornerShape(16.dp))
                .background(HopTheme.colors.stage)
                .pointerInput(onSwap) { detectTapGestures { onSwap() } }
                .pointerInput(maxX, maxY) {
                    detectDragGestures(
                        onDragEnd = {
                            val target = Offset(
                                if (pos.value.x + pipW.toPx() / 2 < (maxX + pipW.toPx()) / 2) 0f else maxX,
                                if (pos.value.y + pipH.toPx() / 2 < (maxY + minY + pipH.toPx()) / 2) minY else maxY,
                            )
                            scope.launch {
                                if (reduced) pos.snapTo(target) else pos.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 380f))
                            }
                        },
                    ) { change, drag ->
                        change.consume()
                        scope.launch { pos.snapTo(Offset((pos.value.x + drag.x).coerceIn(0f, maxX), (pos.value.y + drag.y).coerceIn(minY, maxY))) }
                    }
                }
                .testTag(tag),
        ) {
            content()
        }
    }
}

// ---- Minimized bar -------------------------------------------------------------------

/** A slim bar at the top of the app while a call runs behind it. */
@Composable
actual fun ReturnToCallBar(call: CallUi, onClick: () -> Unit) {
    val c = HopTheme.colors
    val now = rememberNow(call.state == CallState.Active)
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.text)
            .statusBarsPadding()
            .clickable(onClick = onClick)
            .padding(horizontal = Space.page, vertical = 9.dp)
            .testTag("return-to-call"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(7.dp).background(c.accent, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text("Return to call", style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.background)
        Text(" · ${call.peer.name.substringBefore(' ')} · ${callStatus(call, now)}", style = HopTheme.type.label.copy(fontFeatureSettings = "tnum"), color = c.background.copy(alpha = 0.75f))
    }
}
