package social.hop.ui.messages

import social.hop.ui.components.PlayfulButton
import social.hop.ui.components.PlayfulTone
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.NudgeKind
import social.hop.data.NudgeMark
import social.hop.data.NudgeWar
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.HopSheet
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Motion
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.ui.components.LocalNow
import social.hop.util.rememberHaptics

/** chat lane (#99): the kind a nudge row carries (its record from its own author), or a poke. */
internal fun ChatItem.nudgeKind(): NudgeKind =
    NudgeKind.decode(apps.firstOrNull { it.kind == ChatAppKind.NUDGE_KIND && it.author == author.feed }?.data)

/** The nudges of a private chat, for war counts and high-five combos. */
internal fun nudgeMarks(items: List<ChatItem>): List<NudgeMark> =
    items.filter { it.nudge && !it.removed }.sortedBy { it.ts }.map { NudgeMark(it.fromMe, it.ts, it.nudgeKind()) }

/** Per nudge row id: (war count at it, high-five combo). */
internal fun nudgeStates(items: List<ChatItem>): Map<String, Pair<Int, Boolean>> {
    val rows = items.filter { it.nudge && !it.removed }.sortedBy { it.ts }
    val marks = rows.map { NudgeMark(it.fromMe, it.ts, it.nudgeKind()) }
    val counts = NudgeWar.counts(marks)
    return rows.mapIndexed { i, r -> r.id to (counts[i] to NudgeWar.highFiveCombo(marks, i)) }.toMap()
}

/**
 * The emoji's motion for a kind: a jab for a poke, a wave, a slow soft pulse for a hug, a pop for
 * a high five, a swing for the fish, a rattle for "Wake up". [run] counts replays.
 */
@Composable
private fun KindEmoji(kind: NudgeKind, run: Int, size: Int, modifier: Modifier = Modifier) {
    val reduced = HopTheme.reducedMotion
    val x = remember { Animatable(0f) }
    val rot = remember { Animatable(0f) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(run) {
        if (run == 0 || reduced) return@LaunchedEffect
        when (kind) {
            NudgeKind.POKE -> x.animateTo(0f, keyframes { durationMillis = 520; 14f at 90; -2f at 200; 12f at 300; 0f at 420 })
            NudgeKind.WAVE -> rot.animateTo(0f, keyframes { durationMillis = 900; 22f at 120; -12f at 260; 20f at 400; -10f at 540; 14f at 680 })
            NudgeKind.HUG -> repeat(2) {
                scale.animateTo(1.18f, tween(420))
                scale.animateTo(1f, tween(480))
            }
            NudgeKind.HIGH_FIVE -> {
                scale.snapTo(0.6f)
                scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessMedium))
            }
            NudgeKind.FISH -> rot.animateTo(0f, keyframes { durationMillis = 700; -35f at 120; 28f at 260; -14f at 420; 6f at 560 })
            NudgeKind.WAKE -> x.animateTo(0f, keyframes { durationMillis = 700; -5f at 50; 5f at 100; -5f at 150; 5f at 200; -5f at 250; 5f at 300; -4f at 400; 3f at 500 })
        }
    }
    val density = LocalDensity.current
    Text(
        kind.emoji,
        fontSize = size.sp,
        modifier = modifier.graphicsLayer {
            translationX = with(density) { x.value.dp.toPx() }
            rotationZ = rot.value
            scaleX = scale.value
            scaleY = scale.value
            transformOrigin = if (kind == NudgeKind.WAVE) TransformOrigin(0.7f, 0.9f) else TransformOrigin.Center
        },
    )
}

/**
 * A nudge in the chat: an animated sticker ("Aria waved at you · 9:41") that plays once when it
 * arrives and again on tap; the war count and a high-five combo under it. A long press opens the
 * message overlay (reply, react); [lifted] hides it while the overlay shows its copy.
 */
@Composable
internal fun NudgeSticker(item: ChatItem, peerName: String?, war: Int, combo: Boolean, lifted: Boolean, onLongPress: (Rect) -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val now = LocalNow.current
    val kind = item.nudgeKind()
    val name = if (item.fromMe) peerName ?: "them" else item.author.name
    // Fresh ones play as they arrive; older ones wait for a tap.
    var run by remember(item.id) { mutableStateOf(if (now - item.ts < 15_000L) 1 else 0) }
    val line = if (item.fromMe) kind.myLine(name) else kind.theirLine(name)
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val longPress by rememberUpdatedState(onLongPress)
    Column(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { bounds = Rect(it.positionOnScreen(), it.size.toSize()) }
            .graphicsLayer { alpha = if (lifted) 0f else 1f }
            .bubbleGestures(item.id, onLongPress = { longPress(bounds) }, onDoubleTap = null)
            .padding(vertical = 8.dp)
            .testTag("nudge-sticker"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(if (war >= 2) c.accentSoft else c.raised)
                .clickable { haptics.tick(); run++ }
                .semantics { contentDescription = "$line. Tap to replay" }
                .testTag("nudge-replay"),
            contentAlignment = Alignment.Center,
        ) { KindEmoji(kind, run, 30) }
        Spacer(Modifier.height(6.dp))
        Text(
            "$line · " + Format.chat(item.ts, now),
            style = HopTheme.type.caption,
            color = c.secondary,
            textAlign = TextAlign.Center,
        )
        if (combo) {
            Text("High five 🙌", style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold), color = c.accentText, modifier = Modifier.padding(top = 2.dp).testTag("nudge-combo"))
        }
        if (war >= 2) WarChip(war, Modifier.padding(top = 4.dp))
        if (item.reactions.isNotEmpty()) {
            Text(
                item.reactions.groupingBy { it.emoji }.eachCount().entries.joinToString("  ") { (e, n) -> if (n > 1) "$e $n" else e },
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp).testTag("nudge-reactions"),
            )
        }
    }
}

@Composable
private fun WarChip(war: Int, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Text(
        NudgeWar.label(war),
        style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold),
        color = c.accentText,
        modifier = modifier
            .background(c.accentSoft, CircleShape)
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag("nudge-war"),
    )
}

/** Pick a kind: a poke is the plain one. "Wake up" goes once a day. */
@Composable
internal fun NudgeKindSheet(name: String, wakeUsed: Boolean, onPick: (NudgeKind) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss = onDismiss, tag = "nudge-kinds") {
        Text("Nudge $name", style = HopTheme.type.headline, color = c.text)
        Text("They'll feel it, wherever they are in Hop.", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 2.dp, bottom = Space.m))
        NudgeKind.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                row.forEach { k ->
                    val off = k == NudgeKind.WAKE && wakeUsed
                    var run by remember { mutableStateOf(0) }
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.raised)
                            .clickable(enabled = !off) { run++; onPick(k) }
                            .padding(vertical = 14.dp)
                            .graphicsLayer { alpha = if (off) 0.4f else 1f }
                            .semantics { contentDescription = if (off) "${k.label}, again tomorrow" else k.label }
                            .testTag("nudge-kind-${k.id}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        KindEmoji(k, run, 28)
                        Spacer(Modifier.height(4.dp))
                        Text(k.label, style = HopTheme.type.label, color = c.text)
                        if (off) Text("Tomorrow", style = HopTheme.type.caption, color = c.tertiary)
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.s))
    }
}

/** Sends a nudge of [kind] with the usual feedback. */
@Composable
internal fun rememberNudgeSender(): (feed: String, name: String, kind: NudgeKind) -> Unit {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    return remember(container) {
        { feed, name, kind ->
            haptics.send()
            scope.launch {
                runCatching { container.nudges.send(feed, kind) }
                    .onSuccess { war -> container.toast(if (war >= 2) NudgeWar.label(war) else kind.myLine(name)) }
                    .onFailure { e -> container.toast(e.friendly()) }
            }
        }
    }
}

/**
 * The screen shake for an incoming nudge: about 0.6 s, harder as a war grows, a slow sway for a
 * hug. Nothing with reduced motion. Apply to the app's content.
 */
@Composable
fun Modifier.nudgeShake(): Modifier {
    val container = LocalAppContainer.current
    val reduced = HopTheme.reducedMotion
    val x = remember { Animatable(0f) }
    LaunchedEffect(container, reduced) {
        if (reduced) return@LaunchedEffect
        container.nudges.shakes.collect { s ->
            val a = 7f + s.tier * 4f
            x.snapTo(0f)
            if (s.kind == NudgeKind.HUG) {
                x.animateTo(0f, keyframes { durationMillis = 700; a * 0.5f at 175; -a * 0.5f at 450 })
            } else {
                x.animateTo(
                    0f,
                    keyframes {
                        durationMillis = 600
                        a at 50; -a at 110; a * 0.8f at 170; -a * 0.8f at 240; a * 0.55f at 310; -a * 0.55f at 380; a * 0.3f at 450; -a * 0.15f at 520
                    },
                )
            }
        }
    }
    val density = LocalDensity.current
    return this.graphicsLayer { translationX = with(density) { x.value.dp.toPx() } }
}

/**
 * The pop-up for an incoming nudge, on any screen: their avatar with the kind's emoji, "Aria
 * waved at you", the war count, and a big "Nudge back" (the same kind). Goes after 8 s.
 */
@Composable
fun NudgePopupHost(modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val incoming by container.nudges.incoming.collectAsStateWithLifecycle()
    val last = remember { mutableStateOf(incoming) }
    if (incoming != null) last.value = incoming
    val send = rememberNudgeSender()
    val reduced = HopTheme.reducedMotion
    LaunchedEffect(incoming) {
        if (incoming != null) {
            delay(8_000)
            container.nudges.dismiss()
        }
    }
    AnimatedVisibility(
        visible = incoming != null,
        modifier = modifier,
        enter = if (reduced) fadeIn(tween(Motion.FAST)) else slideInVertically(spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)) { -it } + fadeIn(),
        exit = if (reduced) fadeOut(tween(Motion.FAST)) else slideOutVertically(tween(Motion.MEDIUM)) { -it } + fadeOut(tween(Motion.MEDIUM)),
    ) {
        val i = last.value ?: return@AnimatedVisibility
        val c = HopTheme.colors
        val profile by produceState<social.hop.data.model.Profile?>(null, i.feed) {
            value = runCatching { container.backend.profile(i.feed) }.getOrNull()
        }
        Column(
            Modifier
                .statusBarsPadding()
                .padding(horizontal = Space.page, vertical = Space.s)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(24.dp))
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(Space.l)
                .testTag("nudge-popup"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(contentAlignment = Alignment.BottomEnd) {
                profile?.let { Avatar(it, 64.dp) } ?: Box(Modifier.size(64.dp).clip(CircleShape).background(c.raised))
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(c.surface).padding(2.dp).clip(CircleShape).background(c.raised),
                    contentAlignment = Alignment.Center,
                ) { KindEmoji(i.kind, 1 + (i.ts % 1000).toInt(), 18) }
            }
            Spacer(Modifier.height(Space.s))
            Text(i.kind.popupLine(i.name), style = HopTheme.type.headline, color = c.text, textAlign = TextAlign.Center)
            when {
                i.combo -> Text("High five 🙌", style = HopTheme.type.callout, color = c.accentText, modifier = Modifier.padding(top = 2.dp))
                i.war >= 2 -> WarChip(i.war, Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(Space.m))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PlayfulButton("Later", { container.nudges.dismiss() }, Modifier.weight(1f).testTag("nudge-later"), tone = PlayfulTone.Soft)
                PlayfulButton(
                    "Nudge back " + NudgeWar.backKind(i.kind, container.nudges.wakeUsed(i.feed)).emoji,
                    {
                        container.nudges.dismiss()
                        send(i.feed, i.name, NudgeWar.backKind(i.kind, container.nudges.wakeUsed(i.feed)))
                    },
                    Modifier.weight(2f).testTag("nudge-back"),
                    tone = PlayfulTone.Accent,
                )
            }
            Spacer(Modifier.width(1.dp))
        }
    }
}
