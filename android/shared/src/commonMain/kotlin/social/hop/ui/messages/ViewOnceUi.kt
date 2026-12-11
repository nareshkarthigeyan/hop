package social.hop.ui.messages

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import social.hop.platform.LocalPlatformContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import social.hop.data.ViewOnce
import social.hop.data.ViewOnceVault
import social.hop.data.model.FeedId
import social.hop.ui.common.LocalAppContainer
import social.hop.data.model.ChatItem
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PlayfulButton
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/** chat lane (#121): what a view-once card shows. */
internal enum class ViewOnceLook { Ready, Waiting, Opened, Sent, SentOpened }

/** The card with its live state: the vault on the recipient's phone, the receipts on the sender's. */
@Composable
internal fun ViewOnceCardFor(chat: String, item: ChatItem, card: ViewOnce.Card, myFeed: FeedId?, names: Map<FeedId, String>, others: Int) {
    val container = LocalAppContainer.current
    val context = LocalPlatformContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose {} }
    val openers = ViewOnce.openedBy(item.apps) - item.author.feed
    val total = others.coerceAtLeast(1)
    val look by produceState(if (item.fromMe) ViewOnceLook.Sent else ViewOnceLook.Waiting, item.apps.size, tick) {
        value = when {
            item.fromMe -> if (openers.size >= total) ViewOnceLook.SentOpened else ViewOnceLook.Sent
            else -> when (container.viewOnce.vault.state(card.hash)) {
                ViewOnceVault.State.Ready -> {
                    val backend = container.backend
                    if (!backend.viewOnceHeld(card.hash)) {
                        value = ViewOnceLook.Waiting
                        runCatching { backend.viewOnceFetch(card.hash, card.size, item.author.feed) }
                        // The ciphertext arrives in the background; keep checking while the card is on
                        // screen so it turns into "Tap to open" without leaving the chat.
                        while (!runCatching { backend.viewOnceHeld(card.hash) }.getOrDefault(false)) {
                            kotlinx.coroutines.delay(1_500)
                        }
                    }
                    ViewOnceLook.Ready
                }
                ViewOnceVault.State.Waiting -> if (myFeed != null && myFeed in ViewOnce.openedBy(item.apps)) ViewOnceLook.Opened else ViewOnceLook.Waiting
                else -> ViewOnceLook.Opened
            }
        }
    }
    ViewOnceBubble(
        item,
        look,
        openers.map { names[it] ?: "Someone" },
        total,
        ViewOnce.capturedBy(item.apps).map { names[it] ?: "Someone" }.takeIf { item.fromMe }.orEmpty(),
    ) {
        social.hop.platform.openViewOnce(context, chat, item.id, item.author.name)
    }
}

/** The "1" mark: filled while it can still be opened, a hollow ring once it's spent. */
@Composable
internal fun OnceMark(filled: Boolean, tint: Color, onTint: Color, size: Int = 30) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .then(if (filled) Modifier.background(tint) else Modifier.border(2.dp, tint, CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        Text("1", color = if (filled) onTint else tint, fontWeight = FontWeight.Black, fontSize = (size * 0.48f).sp)
    }
}

/**
 * The card in the thread. Nothing of the photo is ever drawn here: no preview, no blur, no size.
 * [openers] are the names of people who opened mine (groups), [captured] who captured the screen.
 */
@Composable
internal fun ViewOnceBubble(item: ChatItem, look: ViewOnceLook, openers: List<String>, total: Int, captured: List<String>, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val mine = item.fromMe
    val ink = if (mine) c.onBubbleMine else c.onBubbleTheirs
    val fill = if (mine) c.bubbleMine else c.bubbleTheirs
    val live = look == ViewOnceLook.Ready
    val press = remember { MutableInteractionSource() }
    val (title, sub) = when (look) {
        ViewOnceLook.Ready -> "Photo · view once" to "Tap to open"
        ViewOnceLook.Waiting -> "Photo · view once" to "Getting it…"
        ViewOnceLook.Opened -> "Opened" to "Photo · view once"
        ViewOnceLook.Sent -> "Sent · view once" to (if (total > 1 && openers.isNotEmpty()) "Opened by ${openers.size} of $total" else "Not opened yet")
        ViewOnceLook.SentOpened -> "Opened" to (if (total > 1) "Everyone opened it" else "Photo · view once")
    }
    Column(
        Modifier
            .widthIn(min = 196.dp, max = 280.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(fill)
            .then(if (live) Modifier.clickable(press, null, onClick = onOpen) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics { contentDescription = "$title, $sub" }
            .testTag("view-once-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val spent = look == ViewOnceLook.Opened || look == ViewOnceLook.SentOpened
            OnceMark(filled = !spent, tint = if (spent) ink.copy(alpha = 0.45f) else if (mine) c.onBubbleMine else c.accent, onTint = if (mine) c.bubbleMine else c.onAccent)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, style = HopTheme.type.label, color = if (spent) ink.copy(alpha = 0.7f) else ink)
                Text(sub, style = HopTheme.type.caption, color = ink.copy(alpha = 0.6f))
            }
        }
        if (captured.isNotEmpty()) {
            Text(
                "📸 ${captured.joinToString()} tried to capture the screen",
                style = HopTheme.type.caption,
                color = ink.copy(alpha = 0.75f),
                modifier = Modifier.padding(top = 6.dp).testTag("view-once-captured"),
            )
        }
    }
}

/**
 * Before a view-once photo goes: the photo, the "1" toggle and Send. Toggling it off sends a
 * normal photo instead.
 */
@Composable
internal fun ViewOncePreviewSheet(photo: Bitmap, onSend: (viewOnce: Boolean) -> Unit, onDismiss: () -> Unit) {
    HopSheet(onDismiss = onDismiss, tag = "view-once-preview") { ViewOncePreview(photo, onSend) }
}

/** The sheet's content (also rendered on its own in screenshot tests). */
@Composable
internal fun ViewOncePreview(photo: Bitmap, onSend: (viewOnce: Boolean) -> Unit, startOnce: Boolean = true) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var once by remember { mutableStateOf(startOnce) }
    val bounce by animateFloatAsState(if (once) 1f else 0.9f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "once")
    Column {
        Box(
            Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(RoundedCornerShape(16.dp)).background(c.raised),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                photo.asImageBitmap(),
                "Your photo",
                Modifier.fillMaxWidth().aspectRatio(photo.width.toFloat() / photo.height.coerceAtLeast(1)),
                contentScale = ContentScale.Fit,
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable { once = !once; haptics.select() }
                .padding(vertical = 6.dp)
                .semantics { contentDescription = if (once) "View once, on" else "View once, off" }
                .testTag("view-once-toggle"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.scale(bounce)) { OnceMark(filled = once, tint = if (once) c.accent else c.secondary, onTint = c.onAccent, size = 36) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (once) "View once" else "Normal photo", style = HopTheme.type.label, color = c.text)
                Text(
                    if (once) "They can open it once, then it's gone from both phones." else "It stays in the chat like any photo.",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                )
            }
        }
        PlayfulButton(if (once) "Send once" else "Send photo", { haptics.send(); onSend(once) }, Modifier.fillMaxWidth().testTag("view-once-send"), leading = if (once) "①" else null)
    }
}

/** The opened photo, full screen on black. Tap anywhere to close; it's gone after that. */
@Composable
internal fun ViewOnceViewer(photo: Bitmap?, from: String, note: String?, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(HopTheme.colors.stage)
            .clickable(remember { MutableInteractionSource() }, null, onClick = onClose)
            .testTag("view-once-viewer"),
        contentAlignment = Alignment.Center,
    ) {
        if (photo != null) {
            Image(photo.asImageBitmap(), "Photo from $from", Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
        } else if (note != null) {
            Text(note, style = HopTheme.type.body, color = HopTheme.colors.onStage.copy(alpha = 0.85f), modifier = Modifier.padding(32.dp))
        }
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OnceMark(filled = false, tint = HopTheme.colors.onStage, onTint = HopTheme.colors.stage, size = 26)
            Column(Modifier.weight(1f)) {
                Text(from, style = HopTheme.type.label, color = HopTheme.colors.onStage)
                Text("View once · tap to close", style = HopTheme.type.caption, color = HopTheme.colors.onStage.copy(alpha = 0.7f))
            }
        }
    }
}
