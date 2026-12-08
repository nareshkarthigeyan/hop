package social.hop.ui.call

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.call.OngoingGroupCall
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** "Ines is in the call", "Ines and Priya are in the call", "Ines, Priya and Sofia are in the call". */
fun ongoingCallPeople(call: OngoingGroupCall): String {
    val names = call.participants.map { it.name.substringBefore(' ') }
    return when (names.size) {
        0 -> "A call is running"
        1 -> "${names[0]} is in the call"
        else -> names.dropLast(1).joinToString(", ") + " and ${names.last()} are in the call"
    }
}

/**
 * A slim bar for the top of a group chat while the group has a call running that I'm not in
 * (I declined it, missed it, or came online after it started), with Join. It finds out by
 * itself: it asks the group's members every [POLL_MS] while it's on screen, and also knows
 * about rings this phone turned down. Hidden when there's nothing to join or I'm in a call.
 *
 * [onJoin] defaults to [rememberGroupCallJoiner], which asks for the microphone (and camera for
 * a video call) and dials into the call.
 */
@Composable
fun OngoingGroupCallBanner(
    groupId: String,
    onJoin: (OngoingGroupCall) -> Unit = rememberGroupCallJoiner(),
    modifier: Modifier = Modifier,
) {
    val calls = LocalAppContainer.current.calls
    val live by remember(groupId) { calls.ongoingGroupCall(groupId) }.collectAsStateWithLifecycle(null)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(groupId, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                calls.refreshOngoing(groupId)
                delay(POLL_MS)
            }
        }
    }
    val last = remember { mutableStateOf<OngoingGroupCall?>(null) }
    live?.let { last.value = it }
    AnimatedVisibility(live != null, modifier = modifier, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        last.value?.let { BannerContent(it, onJoin) }
    }
}

@Composable
private fun BannerContent(call: OngoingGroupCall, onJoin: (OngoingGroupCall) -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    Column(Modifier.fillMaxWidth().background(c.surface).testTag("ongoing-group-call")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            LiveDot()
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (call.video) "Video call in progress" else "Call in progress",
                    style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold),
                    color = c.text,
                )
                Text(ongoingCallPeople(call), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(Space.m))
            PillButton("Join", { haptics.tick(); onJoin(call) }, small = true, style = ButtonStyle.Accent, modifier = Modifier.testTag("join-group-call"))
        }
        Hairline()
    }
}

/** The accent dot, breathing slowly (still when motion is reduced). */
@Composable
private fun LiveDot() {
    val c = HopTheme.colors
    val alpha = if (HopTheme.reducedMotion) 1f else {
        val t = rememberInfiniteTransition(label = "live")
        t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "live-dot").value
    }
    Box(Modifier.size(8.dp).alpha(alpha).background(c.accent, CircleShape))
}

/** Joins a running group call after asking for the microphone (and camera for a video call). */
@Composable
fun rememberGroupCallJoiner(): (OngoingGroupCall) -> Unit {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<OngoingGroupCall?>(null) }
    fun join(call: OngoingGroupCall, video: Boolean) {
        scope.launch { container.calls.joinGroup(call.groupId, video).onFailure { e -> container.toast(e.message ?: "Couldn't join the call") } }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val call = pending ?: return@rememberLauncherForActivityResult
        pending = null
        val media = decideAfterPrompt(context, call.video, result)
        if (!media.canCall) container.toast(media.note?.text ?: "Hop needs the microphone for calls.") else join(call, media.video)
    }
    return remember(launcher) {
        { call: OngoingGroupCall ->
            val needed = callPermissions(call.video).filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isEmpty()) join(call, call.video) else {
                pending = call
                launcher.launch(needed.toTypedArray())
            }
        }
    }
}

/** How often the banner asks the group's members whether the call is still running. */
private const val POLL_MS = 20_000L
