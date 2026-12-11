package social.hop.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch

/**
 * How long after a tap a second one still counts as a double tap. Shorter than the system's 300 ms, so a single tap
 * (which has to wait this long to be sure) opens a post without a noticeable pause.
 */
const val QUICK_DOUBLE_TAP_MS = 200L

/**
 * Tap, double tap and long press on one element, with a short double-tap window ([QUICK_DOUBLE_TAP_MS]).
 *
 * Only presses that nothing inside has taken are handled: links, @mentions, the avatar, the ⋯ menu and the action
 * buttons consume their own taps and keep working at once. Without [onDoubleTap] a tap fires as soon as the finger
 * lifts. A ripple shows the press when [ripple] is set.
 */
@Composable
fun Modifier.quickTaps(
    onTap: (() -> Unit)?,
    onDoubleTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    ripple: Color? = null,
    tapLabel: String? = null,
): Modifier {
    val tap = rememberUpdatedState(onTap)
    val double = rememberUpdatedState(onDoubleTap)
    val long = rememberUpdatedState(onLongPress)
    val source = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val hasDouble = onDoubleTap != null
    val hasLong = onLongPress != null
    return this
        .then(if (ripple != null) Modifier.indication(source, ripple(color = ripple)) else Modifier)
        .pointerInput(hasDouble, hasLong) {
            awaitEachGesture {
                val down = awaitFirstDown()
                // Taken here, so an enclosing row doesn't also react to it.
                down.consume()
                val press = PressInteraction.Press(down.position)
                scope.launch { source.emit(press) }
                val up: PointerInputChange? = if (long.value != null) {
                    try {
                        withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        long.value?.invoke()
                        consumeUntilUp()
                        scope.launch { source.emit(PressInteraction.Release(press)) }
                        return@awaitEachGesture
                    }
                } else {
                    waitForUpOrCancellation()
                }
                if (up == null) {
                    scope.launch { source.emit(PressInteraction.Cancel(press)) }
                    return@awaitEachGesture
                }
                up.consume()
                scope.launch { source.emit(PressInteraction.Release(press)) }
                if (double.value == null) {
                    tap.value?.invoke()
                    return@awaitEachGesture
                }
                val second = awaitSecondDown(up)
                if (second == null) {
                    tap.value?.invoke()
                    return@awaitEachGesture
                }
                second.consume()
                val up2 = waitForUpOrCancellation()
                if (up2 != null) {
                    up2.consume()
                    double.value?.invoke()
                } else {
                    // The second touch turned into a scroll: it was one tap after all.
                    tap.value?.invoke()
                }
            }
        }
        .semantics {
            if (onTap != null) {
                role = Role.Button
                onClick(tapLabel) { tap.value?.invoke(); true }
            }
            if (onLongPress != null) onLongClick { long.value?.invoke(); true }
        }
}

private suspend fun AwaitPointerEventScope.awaitSecondDown(firstUp: PointerInputChange): PointerInputChange? =
    withTimeoutOrNull(QUICK_DOUBLE_TAP_MS) {
        val minUptime = firstUp.uptimeMillis + viewConfiguration.doubleTapMinTimeMillis
        var change: PointerInputChange
        // A second touch faster than a finger can really tap is a bounce, not a double tap.
        do {
            change = awaitFirstDown()
        } while (change.uptimeMillis < minUptime)
        change
    }

private suspend fun AwaitPointerEventScope.consumeUntilUp() {
    do {
        val event = awaitPointerEvent(PointerEventPass.Main)
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}
