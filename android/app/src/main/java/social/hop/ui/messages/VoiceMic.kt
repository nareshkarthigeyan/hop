package social.hop.ui.messages

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.model.ChatLimits
import social.hop.media.VoiceRecorder
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * The physics of the hold-to-record mic, in dp (pure, so it is unit tested).
 *
 * The finger drives the mic: sliding left cancels, sliding up locks. The mic follows at about half
 * the finger's speed and stiffens as it nears the cancel point (a tanh rubber band), so cancelling
 * takes a deliberate slide and never happens by a wobble.
 */
internal object MicPhysics {
    /** Finger travel to the left that cancels. */
    const val CANCEL = 128f
    /** Finger travel up that locks. */
    const val LOCK = 96f
    /** Most the mic itself moves left (it never quite reaches the finger). */
    const val MAX_X = 84f
    const val MAX_Y = 72f
    /** A press shorter than this, without moving, is a tap: show the hint, send nothing. */
    const val TAP_MS = 350L
    /** Movement that still counts as a tap. */
    const val TAP_SLOP = 10f

    private fun rubber(x: Float, limit: Float) = limit * tanh(x / limit)

    /** Mic offset for finger travel [dx] (negative = left): half speed, resisting near the end. */
    fun micX(dx: Float): Float = if (dx >= 0f) rubber(dx * 0.25f, 8f) else -rubber(-dx * 0.5f, MAX_X)

    /** Mic offset for finger travel [dy] (negative = up). Up is easier than left, down barely moves. */
    fun micY(dy: Float): Float = if (dy >= 0f) rubber(dy * 0.25f, 8f) else -rubber(-dy * 0.6f, MAX_Y)

    /** 0..1 towards cancelling. Moving up towards the lock takes over and relaxes it. */
    fun cancelProgress(dx: Float, dy: Float): Float {
        val left = (-dx / CANCEL).coerceIn(0f, 1f)
        val up = lockProgress(dx, dy)
        return if (up > left) 0f else left
    }

    /** 0..1 towards the lock; sliding left takes over and relaxes it. */
    fun lockProgress(dx: Float, dy: Float): Float {
        val up = (-dy / LOCK).coerceIn(0f, 1f)
        val left = (-dx / CANCEL).coerceIn(0f, 1f)
        return if (left > up) 0f else up
    }

    /** The "Slide to cancel" hint fades as the finger approaches the cancel point. */
    fun hintAlpha(progress: Float): Float = (1f - progress * 0.85f).coerceIn(0.15f, 1f)

    /** The mic's size while held, growing a little more as it nears cancel. */
    fun heldSize(progress: Float): Float = 84f - 12f * progress
}

/** What the hold gesture turned into. */
internal enum class MicOutcome { Send, Cancel, Tap, Locked }

/**
 * Tracks one press of the mic: arms/disarms cancel and lock as the finger moves (each crossing is
 * reported once, for a haptic tick) and decides what a release means.
 */
internal class MicGesture {
    var dx = 0f; private set
    var dy = 0f; private set
    var cancelArmed = false; private set
    var locked = false; private set
    private var moved = false

    enum class Event { CancelArmed, CancelDisarmed, Locked }

    /** The finger is now at ([dx], [dy]) dp from where it went down. */
    fun move(dx: Float, dy: Float): Event? {
        if (locked) return null
        this.dx = dx
        this.dy = dy
        if (abs(dx) > MicPhysics.TAP_SLOP || abs(dy) > MicPhysics.TAP_SLOP) moved = true
        if (MicPhysics.lockProgress(dx, dy) >= 1f) {
            locked = true
            cancelArmed = false
            return Event.Locked
        }
        val armed = MicPhysics.cancelProgress(dx, dy) >= 1f
        if (armed != cancelArmed) {
            cancelArmed = armed
            return if (armed) Event.CancelArmed else Event.CancelDisarmed
        }
        return null
    }

    /** The finger lifted after [heldMs]. */
    fun release(heldMs: Long): MicOutcome = when {
        locked -> MicOutcome.Locked
        cancelArmed -> MicOutcome.Cancel
        !moved && heldMs < MicPhysics.TAP_MS -> MicOutcome.Tap
        else -> MicOutcome.Send
    }
}

/** Recording state the composer shows (timer, live waveform, lock). */
@Stable
internal class VoiceMicState {
    var recording by mutableStateOf(false)
    var locked by mutableStateOf(false)
    var elapsed by mutableLongStateOf(0L)
    var cancelProgress by mutableFloatStateOf(0f)
    var lockProgress by mutableFloatStateOf(0f)
    /** Recent input levels (0..1), oldest first, for the live waveform. */
    val levels = mutableStateListOf<Float>()
    /** Set by [VoiceMicButton]: what the locked strip's Delete does. */
    var onDelete: () -> Unit = {}

    fun reset() {
        recording = false
        locked = false
        cancelProgress = 0f
        lockProgress = 0f
        elapsed = 0L
        levels.clear()
    }

    companion object { const val LEVELS = 48 }
}

/**
 * The recording strip that replaces the text field: a pulsing dot, the timer, a live waveform and
 * either "Slide to cancel" (fading as the finger nears the cancel point) or, once locked, Delete.
 */
@Composable
internal fun RecordingStrip(mic: VoiceMicState, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier.heightIn(min = 40.dp).background(c.raised, RoundedCornerShape(20.dp)).padding(start = if (mic.locked) 4.dp else 14.dp, end = 14.dp).testTag("recording"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mic.locked) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onDelete).semantics { contentDescription = "Delete recording" }.testTag("voice-delete"),
                contentAlignment = Alignment.Center,
            ) { Icon(HopIcons.Trash, null, Modifier.size(20.dp), tint = c.danger) }
            Spacer(Modifier.width(4.dp))
        }
        val pulse = mic.levels.lastOrNull() ?: 0f
        Box(Modifier.size((8 + 5 * pulse).dp).background(c.danger, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(voiceClock(mic.elapsed), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.text, modifier = Modifier.testTag("recording-time"))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(24.dp)) {
            LiveWaveform(mic.levels, Modifier.matchParentSize())
            if (!mic.locked) {
                Text(
                    if (mic.cancelProgress >= 1f) "Release to cancel" else "‹  Slide to cancel",
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                    color = if (mic.cancelProgress >= 1f) c.danger else c.secondary,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .background(c.raised)
                        .padding(start = 8.dp)
                        .graphicsLayer {
                            alpha = MicPhysics.hintAlpha(mic.cancelProgress)
                            translationX = -mic.cancelProgress * 24.dp.toPx()
                        }
                        .testTag("slide-to-cancel"),
                )
            }
        }
    }
}

/** The last few seconds of input level, newest on the right, scrolling as it records. */
@Composable
private fun LiveWaveform(levels: List<Float>, modifier: Modifier) {
    val ink = HopTheme.colors.text
    Canvas(modifier) {
        val gap = 2.dp.toPx()
        val w = 2.5.dp.toPx()
        val fit = ((size.width + gap) / (w + gap)).toInt().coerceAtLeast(1)
        val shown = levels.takeLast(fit)
        val start = size.width - shown.size * (w + gap) + gap
        shown.forEachIndexed { i, v ->
            val h = (size.height * (0.12f + 0.88f * v.coerceIn(0f, 1f))).coerceAtLeast(2f)
            drawRoundRect(ink.copy(alpha = 0.55f), Offset(start + i * (w + gap), (size.height - h) / 2), Size(w, h), CornerRadius(w / 2, w / 2))
        }
    }
}

internal fun voiceClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * The mic: hold to record, release to send, slide left to cancel, slide up to lock. While held it
 * grows into a big circle lifted above the bar that follows the finger (with friction); a lock
 * appears above it. Locked, it turns into Send. A tap shows "Hold to record".
 *
 * The press area reaches well above the bar (the mic sits low at the edge of the screen), so a
 * thumb landing a little high still starts recording.
 */
@Composable
internal fun VoiceMicButton(
    mic: VoiceMicState,
    enabled: Boolean,
    onSend: (bytes: ByteArray, durationMs: Long, waveform: ByteArray) -> Unit,
) {
    val c = HopTheme.colors
    val context = LocalContext.current
    val container = LocalAppContainer.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val reduced = HopTheme.reducedMotion
    val density = LocalDensity.current
    val recorder = remember { VoiceRecorder(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { recorder.cancel(); mic.reset() } }
    // Animated in dp: the mic's position, size and lift.
    val x = remember { Animatable(0f) }
    val y = remember { Animatable(0f) }
    val grow = remember { Animatable(0f) }
    var hint by remember { mutableStateOf(false) }
    val springy = spring<Float>(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow)
    val settle = spring<Float>(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium)

    fun finish(send: Boolean) {
        if (send) {
            val clip = recorder.finish()
            if (clip == null) {
                container.toast("Too short. Hold to record a voice message")
                haptics.reject()
            } else {
                haptics.send()
                onSend(clip.bytes, clip.durationMs, clip.waveform)
            }
        } else {
            recorder.cancel()
            haptics.reject()
        }
        mic.reset()
        scope.launch { if (reduced) grow.snapTo(0f) else grow.animateTo(0f, settle) }
        scope.launch { if (reduced) x.snapTo(0f) else x.animateTo(0f, settle) }
        scope.launch { if (reduced) y.snapTo(0f) else y.animateTo(0f, settle) }
    }

    // Timer, level and the time limit.
    LaunchedEffect(mic.recording) {
        while (mic.recording) {
            val lv = recorder.sample()
            mic.levels.add(lv)
            if (mic.levels.size > VoiceMicState.LEVELS) mic.levels.removeAt(0)
            mic.elapsed = recorder.elapsedMs
            if (mic.elapsed >= ChatLimits.VOICE_MAX_MS) {
                finish(send = true)
                break
            }
            delay(90)
        }
    }
    LaunchedEffect(hint) { if (hint) { delay(1_800); hint = false } }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) container.toast("Hop needs the microphone to record a voice message")
    }
    // Locked recordings are sent here or deleted from the strip.
    mic.onDelete = { finish(send = false) }
    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    if (mic.locked) {
        // Locked: recording hands-free. The mic becomes Send.
        Box(
            Modifier
                .size(40.dp)
                .background(c.accent, CircleShape)
                .clickable { finish(send = true) }
                .semantics { contentDescription = "Send voice message" }
                .testTag("voice-send"),
            contentAlignment = Alignment.Center,
        ) { Icon(HopIcons.Send, null, Modifier.size(20.dp), tint = c.onAccent) }
        return
    }

    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        // The lock, above the lifted mic, only while holding.
        if (mic.recording) {
            val lp = mic.lockProgress
            Column(
                Modifier
                    .requiredSize(width = 40.dp, height = 64.dp)
                    .offset { IntOffset(0, with(density) { (-150 + 28 * lp).dp.roundToPx() }) }
                    .graphicsLayer { alpha = (grow.value * 1.2f).coerceIn(0f, 1f) }
                    .background(c.surface, RoundedCornerShape(20.dp))
                    .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
                    .testTag("voice-lock"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(HopIcons.Lock, "Slide up to lock", Modifier.size(18.dp), tint = if (lp > 0.6f) c.accentText else c.secondary)
                Spacer(Modifier.height(4.dp))
                Icon(HopIcons.Chevron, null, Modifier.size(14.dp).graphicsLayer { rotationZ = -90f; alpha = 1f - lp }, tint = c.tertiary)
            }
        }
        // The visible mic: 40dp at rest; held, it grows to ~84dp, lifts above the bar and follows the finger.
        val sizeDp = 40f + (MicPhysics.heldSize(mic.cancelProgress) - 40f) * grow.value
        Box(
            Modifier
                .requiredSize(sizeDp.dp)
                .offset { with(density) { IntOffset(x.value.dp.roundToPx(), (y.value - 30f * grow.value).dp.roundToPx()) } }
                .background(if (mic.cancelProgress >= 1f) c.danger else c.accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (mic.cancelProgress >= 1f) HopIcons.Trash else HopIcons.Mic, null, Modifier.size((20 + 8 * grow.value).dp), tint = c.onAccent)
        }
        if (hint) {
            Text(
                "Hold to record, release to send",
                style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                color = c.background,
                modifier = Modifier
                    .requiredSize(width = 236.dp, height = 32.dp)
                    .offset(x = (-98).dp, y = (-46).dp)
                    .background(c.text, RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
                    .testTag("voice-hint"),
                maxLines = 1,
            )
        }
        // The press area: wider than the mic and reaching well above the bar.
        Box(
            Modifier
                .requiredSize(width = 56.dp, height = 96.dp)
                .offset(y = (-20).dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        if (!hasMic()) {
                            micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            return@awaitEachGesture
                        }
                        if (!recorder.start()) {
                            container.toast("Couldn't start recording")
                            return@awaitEachGesture
                        }
                        val startedAt = System.currentTimeMillis()
                        haptics.threshold()
                        mic.reset()
                        mic.recording = true
                        val gesture = MicGesture()
                        scope.launch { if (reduced) grow.snapTo(1f) else grow.animateTo(1f, springy) }
                        var lifted = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!mic.recording) { ch.consume(); if (!ch.pressed) break else continue } // time limit hit, already sent
                            if (!ch.pressed) { lifted = true; break }
                            ch.consume()
                            val dx = (ch.position.x - down.position.x) / density.density
                            val dy = (ch.position.y - down.position.y) / density.density
                            when (gesture.move(dx, dy)) {
                                MicGesture.Event.CancelArmed -> haptics.threshold()
                                MicGesture.Event.CancelDisarmed -> haptics.select()
                                MicGesture.Event.Locked -> haptics.tick()
                                null -> {}
                            }
                            mic.cancelProgress = MicPhysics.cancelProgress(dx, dy)
                            mic.lockProgress = MicPhysics.lockProgress(dx, dy)
                            if (gesture.locked) {
                                mic.locked = true
                                scope.launch { x.animateTo(0f, settle) }
                                scope.launch { y.animateTo(0f, settle) }
                                scope.launch { grow.animateTo(0f, settle) }
                                // Keep the press to the end, but it no longer drives anything.
                                while (true) {
                                    val e = awaitPointerEvent()
                                    e.changes.forEach { it.consume() }
                                    if (e.changes.none { it.pressed }) break
                                }
                                return@awaitEachGesture
                            }
                            scope.launch { x.snapTo(MicPhysics.micX(dx)) }
                            scope.launch { y.snapTo(MicPhysics.micY(dy)) }
                        }
                        if (!mic.recording) return@awaitEachGesture
                        when (if (lifted) gesture.release(System.currentTimeMillis() - startedAt) else MicOutcome.Cancel) {
                            MicOutcome.Send -> finish(send = true)
                            MicOutcome.Cancel -> finish(send = false)
                            MicOutcome.Tap -> { recorder.cancel(); mic.reset(); scope.launch { grow.animateTo(0f, settle) }; hint = true; haptics.select() }
                            MicOutcome.Locked -> {}
                        }
                    }
                }
                .semantics { contentDescription = "Hold to record a voice message" }
                .testTag("chat-mic"),
        )
    }
}
