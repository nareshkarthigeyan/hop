package social.hop.ui.messages

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import social.hop.links.LinkText
import social.hop.links.TextToken

/*
 * chat: taps in a bubble. One gesture handler per bubble decides between a long press
 * (the reaction overlay), a double tap (heart) and nothing. Links and @mentions in the
 * text handle their own taps first and open at once: a single tap on a bubble does
 * nothing, so double-tap needs no delay anywhere.
 *
 * 0.5 drew links with LinkAnnotation inside a bubble that also had combinedClickable;
 * links now hit-test the laid-out text themselves (string annotations), so nothing
 * else in the bubble can swallow the tap.
 */

/** Two taps closer together than this (ms) are a double tap. */
internal const val DOUBLE_TAP_MS = 200L

internal const val TAG_LINK = "link"
internal const val TAG_MENTION = "mention"

/** Remembers the last tap so a second one inside [DOUBLE_TAP_MS] and nearby makes a double tap. */
internal class DoubleTapTracker(private val windowMs: Long = DOUBLE_TAP_MS, private val slopPx: Float = 48f) {
    private var lastAt = Long.MIN_VALUE
    private var lastPos = Offset.Zero

    /** Records a tap at [at]; true if it completes a double tap (which then resets). */
    fun tap(at: Long, pos: Offset): Boolean {
        val double = lastAt != Long.MIN_VALUE && at - lastAt in 0..windowMs && (pos - lastPos).getDistance() <= slopPx
        if (double) {
            lastAt = Long.MIN_VALUE
        } else {
            lastAt = at
            lastPos = pos
        }
        return double
    }
}

/**
 * Long press → [onLongPress] (the rest of that touch is swallowed, so neither the swipe
 * to reply nor a link fires); double tap → [onDoubleTap]. A tap a child consumed (a link,
 * a photo, a play button) never counts. A drag (swipe to reply, scrolling) cancels both.
 */
internal fun Modifier.bubbleGestures(key: Any, onLongPress: () -> Unit, onDoubleTap: ((Offset) -> Unit)?): Modifier =
    pointerInput(key, onDoubleTap != null) {
        val taps = DoubleTapTracker(slopPx = viewConfiguration.touchSlop * 4)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var up: PointerInputChange? = null
            val longPress = try {
                withTimeout(viewConfiguration.longPressTimeoutMillis) { up = waitForUpOrCancellation() }
                false
            } catch (_: PointerEventTimeoutCancellationException) {
                true
            }
            if (longPress) {
                onLongPress()
                // Swallow the rest of this touch.
                while (true) {
                    val e = awaitPointerEvent()
                    e.changes.forEach { it.consume() }
                    if (e.changes.none { it.pressed }) break
                }
                return@awaitEachGesture
            }
            val u = up ?: return@awaitEachGesture
            if (onDoubleTap != null && taps.tap(u.uptimeMillis, u.position)) {
                u.consume()
                onDoubleTap(down.position)
            }
        }
    }

/** Chat text with links and mentions as string annotations (see [ChatText]). */
internal fun chatLinkify(text: String, linkColor: Color, names: Map<String, String>): AnnotatedString = buildAnnotatedString {
    for (t in LinkText.tokens(text, names)) {
        when (t) {
            is TextToken.Plain -> append(t.shown)
            is TextToken.Mention -> {
                pushStringAnnotation(TAG_MENTION, t.handle)
                withStyle(SpanStyle(color = linkColor, fontWeight = FontWeight.SemiBold)) { append(t.shown) }
                pop()
            }
            is TextToken.Link -> {
                pushStringAnnotation(TAG_LINK, t.url)
                withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) { append(t.shown) }
                pop()
            }
        }
    }
}

/** The link or mention at character [offset] of [text], as (tag, value). */
internal fun annotationAt(text: AnnotatedString, offset: Int): Pair<String, String>? {
    if (offset < 0 || offset > text.length) return null
    val hits = text.getStringAnnotations(offset, offset + 1).filter { it.tag == TAG_LINK || it.tag == TAG_MENTION }
    return hits.firstOrNull()?.let { it.tag to it.item }
}

/**
 * Text whose links and mentions open on tap ([onLink], [onMention]) immediately, with
 * screen-reader actions for each. Long presses fall through to the bubble.
 */
@Composable
internal fun ChatText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    onLink: (String) -> Unit,
    onMention: (String) -> Unit,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val open by rememberUpdatedState { tag: String, value: String -> if (tag == TAG_LINK) onLink(value) else onMention(value) }
    val actions = remember(text) {
        text.getStringAnnotations(0, text.length).filter { it.tag == TAG_LINK || it.tag == TAG_MENTION }.map { a ->
            val label = if (a.tag == TAG_LINK) "Open ${LinkText.domain(a.item)}" else "Open @${a.item}"
            CustomAccessibilityAction(label) { open(a.tag, a.item); true }
        }
    }
    Text(
        text,
        style = style,
        color = color,
        onTextLayout = { layout = it },
        modifier = modifier
            .then(if (actions.isEmpty()) Modifier else Modifier.semantics { customActions = actions })
            .pointerInput(text) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val l = layout ?: return@awaitEachGesture
                    val hit = annotationAt(text, l.getOffsetForPosition(down.position)) ?: return@awaitEachGesture
                    // Only a tap right on the link's glyphs, not the blank end of its line.
                    val line = l.getLineForOffset(l.getOffsetForPosition(down.position))
                    if (down.position.x > l.getLineRight(line) || down.position.x < l.getLineLeft(line)) return@awaitEachGesture
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    // A long press opened the overlay instead.
                    if (up.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                    up.consume()
                    open(hit.first, hit.second)
                }
            },
    )
}
