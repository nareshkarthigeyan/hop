package social.hop.ui.profile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.NudgeRules
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * "Nudge" beside a friend's friend count (0.6). After a nudge it reads "Nudged · try again in
 * 42 min" and is disabled until the hour is up. A tap gives a small wiggle and a haptic tick;
 * with reduced motion there is only the haptic.
 */
/** Milliseconds until [lastSent]'s cool-down ends, counting down while the screen is up. */
@Composable
fun rememberNudgeWait(lastSent: Long?): Long {
    val clock = LocalAppContainer.current.clock
    var now by remember { mutableLongStateOf(clock()) }
    val wait = NudgeRules.waitMs(lastSent, now)
    // Count the minutes down while waiting.
    LaunchedEffect(lastSent) {
        while (true) {
            now = clock()
            if (NudgeRules.waitMs(lastSent, now) <= 0) break
            delay(15_000)
        }
    }
    return wait
}

@Composable
fun NudgeButton(name: String, wait: Long, onNudge: () -> Unit, modifier: Modifier = Modifier, feed: String? = null) {
    val haptics = rememberHaptics()
    // chat lane (#99): a long press picks a kind (wave, hug, high five…); it works during a
    // cool-down too, since a reply in a nudge war is always allowed.
    var kinds by remember { mutableStateOf(false) }
    val container = LocalAppContainer.current
    val send = social.hop.ui.messages.rememberNudgeSender()
    if (kinds && feed != null) {
        social.hop.ui.messages.NudgeKindSheet(
            name,
            container.nudges.wakeUsed(feed),
            onPick = { k -> kinds = false; send(feed, name, k) },
            onDismiss = { kinds = false },
        )
    }
    val longPress = if (feed == null) {
        Modifier
    } else {
        Modifier.pointerInput(feed) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        if (awaitPointerEvent(PointerEventPass.Initial).changes.all { !it.pressed }) break
                    }
                    true
                }
                if (released == null) {
                    haptics.longPress()
                    kinds = true
                    // Swallow the rest so the tap doesn't also send a poke.
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        e.changes.forEach { it.consume() }
                        if (e.changes.all { !it.pressed }) break
                    }
                }
            }
        }
    }
    val reduced = HopTheme.reducedMotion
    val angle = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    LaunchedEffect(wait > 0) { sending = false }
    PillButton(
        text = NudgeRules.label(wait),
        onClick = {
            if (sending) return@PillButton
            sending = true
            haptics.tick()
            if (!reduced) {
                scope.launch {
                    angle.snapTo(0f)
                    angle.animateTo(
                        0f,
                        keyframes {
                            durationMillis = 420
                            -9f at 60
                            8f at 140
                            -6f at 220
                            4f at 300
                            -2f at 360
                        },
                    )
                }
            }
            onNudge()
            scope.launch {
                // If the nudge failed, let the person try again.
                delay(4_000)
                sending = false
            }
        },
        enabled = wait <= 0 && !sending,
        style = ButtonStyle.Outline,
        small = true,
        modifier = modifier
            .then(longPress)
            .graphicsLayer { rotationZ = angle.value }
            .semantics { contentDescription = (if (wait <= 0) "Nudge $name" else NudgeRules.waitText(wait).orEmpty()) + if (feed != null) ". Long press for more kinds" else "" }
            .testTag("nudge-button"),
    )
}

