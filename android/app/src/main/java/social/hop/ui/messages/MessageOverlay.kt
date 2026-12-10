package social.hop.ui.messages

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatLimits
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import kotlin.math.roundToInt

/** chat: a long-pressed bubble and where it is on screen (px, screen coordinates). */
internal data class OverlayTarget(val item: ChatItem, val bounds: Rect)

/** What the overlay can do with the message. Null actions are not offered. */
internal class OverlayActions(
    val onReact: (String) -> Unit,
    val onMoreEmoji: () -> Unit,
    val onReply: (() -> Unit)?,
    val onCopy: (() -> Unit)?,
    val onInfo: (() -> Unit)?,
    val onEdit: (() -> Unit)?,
    val onUnsend: (() -> Unit)?,
    /** chat: forward to other chats (messages only). */
    val onForward: (() -> Unit)? = null,
    /** chat: remind me about this message later (#113). */
    val onRemind: (() -> Unit)? = null,
    /** chat lane (#109): draw on this photo. */
    val onDraw: (() -> Unit)? = null,
)

private val BAR_HEIGHT = 52.dp
private val BAR_WIDTH = 316.dp
private val MENU_WIDTH = 220.dp
private val MENU_ROW = 46.dp
private val GAP = 8.dp

/**
 * The long-press overlay: the screen dims (and blurs where Android allows it), the
 * bubble lifts in place, a pill of quick reactions springs in above it (each emoji pops
 * in turn) and the actions open below it. Tap outside or Back to close.
 */
@Composable
internal fun MessageOverlay(
    target: OverlayTarget,
    actions: OverlayActions,
    onDismiss: () -> Unit,
    bubble: @Composable () -> Unit,
) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val item = target.item
    val mine = item.reactions.firstOrNull { it.author.isMe }?.emoji
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    var confirmUnsend by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (reduced) progress.snapTo(1f) else progress.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 500f))
    }
    /** Animates out, then runs [then]. */
    fun close(then: () -> Unit = {}) {
        if (closing) return
        closing = true
        scope.launch {
            if (reduced) progress.snapTo(0f) else progress.animateTo(0f, tween(150))
            onDismiss()
            then()
        }
    }
    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BlurBehind()
        val density = LocalDensity.current
        val topInset = WindowInsets.statusBars.getTop(density).toFloat()
        val bottomInset = WindowInsets.navigationBars.getBottom(density).toFloat()
        // Where this window sits on screen (the bubble's bounds are in screen coordinates).
        var origin by remember { mutableStateOf<Offset?>(null) }
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { origin = it.positionOnScreen() }
                .testTag("message-overlay"),
        ) {
            val o = origin ?: return@BoxWithConstraints
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            val px = { d: androidx.compose.ui.unit.Dp -> with(density) { d.toPx() } }
            val b = target.bounds.translate(-o.x, -o.y)
            val menuRows = listOfNotNull(actions.onReply, actions.onForward, actions.onCopy, actions.onRemind, actions.onDraw, actions.onInfo, actions.onEdit, actions.onUnsend).size
            val menuH = px(MENU_ROW) * menuRows + px(12.dp)
            val margin = px(12.dp)
            val room = h - topInset - bottomInset - 2 * margin - px(BAR_HEIGHT) - menuH - 2 * px(GAP)
            val bubbleH = b.height.coerceAtMost(room.coerceAtLeast(px(80.dp)))
            val minTop = topInset + margin + px(BAR_HEIGHT) + px(GAP)
            val maxTop = h - bottomInset - margin - menuH - px(GAP) - bubbleH
            val top = if (maxTop < minTop) minTop else b.top.coerceIn(minTop, maxTop)
            val p = progress.value
            val shownTop = b.top + (top - b.top) * p

            // Backdrop.
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p.coerceIn(0f, 1f) }
                    .background(c.scrim)
                    .clickable(remember { MutableInteractionSource() }, null) { close() }
                    .semantics { contentDescription = "Close" },
            )
            // The lifted bubble.
            Box(
                Modifier
                    .offset { IntOffset(b.left.roundToInt(), shownTop.roundToInt()) }
                    .width(with(density) { b.width.toDp() })
                    .heightIn(max = with(density) { bubbleH.toDp() })
                    .graphicsLayer {
                        val s = 1f + 0.04f * p
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(if (item.fromMe) 1f else 0f, 0.5f)
                    }
                    .clip(RoundedCornerShape(20.dp)),
                contentAlignment = if (item.fromMe) Alignment.TopEnd else Alignment.TopStart,
            ) { bubble() }

            // Quick reactions, above.
            val barW = px(BAR_WIDTH)
            val barLeft = if (item.fromMe) (b.right - barW).coerceIn(margin, w - barW - margin) else b.left.coerceIn(margin, (w - barW - margin).coerceAtLeast(margin))
            Row(
                Modifier
                    .offset { IntOffset(barLeft.roundToInt(), (shownTop - px(GAP) - px(BAR_HEIGHT)).roundToInt()) }
                    .graphicsLayer {
                        alpha = p.coerceIn(0f, 1f)
                        val s = 0.6f + 0.4f * p
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(if (item.fromMe) 1f else 0f, 1f)
                    }
                    .clip(CircleShape)
                    .background(c.surface)
                    .border(1.dp, c.hairline, CircleShape)
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .testTag("reaction-bar"),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChatLimits.QUICK_REACTIONS.forEachIndexed { i, e ->
                    QuickEmoji(e, i, selected = mine == e) { close { actions.onReact(e) } }
                }
                QuickMore(ChatLimits.QUICK_REACTIONS.size) { close { actions.onMoreEmoji() } }
            }

            // Actions, below.
            val menuW = px(MENU_WIDTH)
            val menuLeft = if (item.fromMe) (b.right - menuW).coerceIn(margin, w - menuW - margin) else b.left.coerceIn(margin, w - menuW - margin)
            Column(
                Modifier
                    .offset { IntOffset(menuLeft.roundToInt(), (shownTop + bubbleH + px(GAP)).roundToInt()) }
                    .width(MENU_WIDTH)
                    .graphicsLayer {
                        alpha = p.coerceIn(0f, 1f)
                        val s = 0.85f + 0.15f * p
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(if (item.fromMe) 1f else 0f, 0f)
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface)
                    .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
                    .padding(vertical = 6.dp)
                    .testTag("message-actions"),
            ) {
                if (confirmUnsend) {
                    Text("Unsend this message?", style = HopTheme.type.label, color = c.text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    Text(
                        "It's removed for everyone whose Hop is up to date. People may already have seen it, and older versions keep showing it.",
                        style = HopTheme.type.caption,
                        color = c.secondary,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                        Text("Cancel", style = HopTheme.type.label, color = c.text, modifier = Modifier.clip(CircleShape).clickable { confirmUnsend = false }.padding(10.dp))
                        Text("Unsend", style = HopTheme.type.label, color = c.danger, modifier = Modifier.clip(CircleShape).clickable { close { actions.onUnsend?.invoke() } }.padding(10.dp).testTag("confirm-unsend"))
                    }
                } else {
                    actions.onReply?.let { a -> MenuRow("Reply", HopIcons.Reply) { close(a) } }
                    actions.onForward?.let { a -> MenuRow("Forward", HopIcons.Forward) { close(a) } }
                    actions.onCopy?.let { a -> MenuRow("Copy", HopIcons.Copy) { close(a) } }
                    actions.onRemind?.let { a -> MenuRow("Remind me", ChatIcons.Alarm) { close(a) } }
                    actions.onDraw?.let { a -> MenuRow("Draw on it", ChatIcons.Brush) { close(a) } }
                    actions.onInfo?.let { a -> MenuRow("Info", HopIcons.Info) { close(a) } }
                    actions.onEdit?.let { a -> MenuRow("Edit", HopIcons.Pen) { close(a) } }
                    actions.onUnsend?.let { MenuRow("Unsend", HopIcons.Trash, destructive = true) { confirmUnsend = true } }
                }
            }
        }
    }
}

/** Blurs what's behind the overlay on Android 12+ where the device allows it; the scrim does the rest. */
@Composable
private fun BlurBehind() {
    val view = LocalView.current
    LaunchedEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
        window.setDimAmount(0f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && window.windowManager.isCrossWindowBlurEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = (view.resources.displayMetrics.density * 16).toInt() }
        }
    }
}

@Composable
private fun QuickEmoji(emoji: String, index: Int, selected: Boolean, onClick: () -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val scale = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (reduced) return@LaunchedEffect
        delay(40L + 28L * index)
        scale.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 650f))
    }
    Box(
        Modifier
            .size(40.dp)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(CircleShape)
            .background(if (selected) c.accentSoft else Color.Transparent)
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 20.dp), onClick = onClick)
            .semantics { contentDescription = if (selected) "Remove $emoji" else "React $emoji" }
            .testTag("react-$emoji"),
        contentAlignment = Alignment.Center,
    ) { Text(emoji, fontSize = 24.sp) }
}

@Composable
private fun QuickMore(index: Int, onClick: () -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val scale = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (reduced) return@LaunchedEffect
        delay(40L + 28L * index)
        scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 650f))
    }
    Box(
        Modifier
            .size(40.dp)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(CircleShape)
            .background(c.raised)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "More reactions" }
            .testTag("react-more"),
        contentAlignment = Alignment.Center,
    ) { Icon(HopIcons.Plus, null, Modifier.size(18.dp), tint = c.text) }
}

@Composable
private fun MenuRow(text: String, icon: ImageVector, destructive: Boolean = false, onClick: () -> Unit) {
    val c = HopTheme.colors
    val color = if (destructive) c.danger else c.text
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("action-${text.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = HopTheme.type.label, color = color, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Icon(icon, null, Modifier.size(18.dp), tint = color)
    }
}
