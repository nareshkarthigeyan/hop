package social.hop.ui.jam

import social.hop.platform.DeviceWords
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.jam.ContinueCopy
import social.hop.jam.ContinueOffer
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.util.rememberHaptics
import social.hop.ui.theme.HopTheme
import kotlin.math.abs

/**
 * #116 Continue in Jam, at the top of Home: a small nudge about the song another app is playing,
 * already matched. One button does the likely thing; the card body or the chevron opens the
 * other choices. A swipe or the × dismisses (and counts as a dismissal). Nothing until a match is ready.
 */
@Composable
fun ContinueJamHome(modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val cj = container.continueJam
    val offer by cj.offer.collectAsStateWithLifecycle()
    val mine by container.jam.jam.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val reduced = HopTheme.reducedMotion
    // Home in front: look at what's playing (and drop a card whose song moved on).
    androidx.lifecycle.compose.LifecycleResumeEffect(cj) {
        cj.check()
        onPauseOrDispose { }
    }
    var shown by remember { mutableStateOf(offer) }
    var sheet by remember { mutableStateOf(false) }
    if (offer != null) shown = offer
    val o = shown?.let { s -> s.copy(target = mine?.let { ContinueOffer.Target.Mine(it.canControl) } ?: s.target) }
    val tap = { f: () -> Unit -> { haptics.tick(); sheet = false; f() } }
    val actions = ContinueActions(
        dismiss = tap(cj::dismiss),
        startWithSong = tap(cj::startWithSong),
        startEmpty = tap(cj::startEmpty),
        joinAdd = tap(cj::joinAndAdd),
        joinPlay = tap(cj::joinAndPlay),
        justJoin = tap(cj::justJoin),
        add = tap(cj::addToMine),
        playNow = tap(cj::playInMine),
    )
    AnimatedVisibility(
        offer != null,
        modifier,
        enter = if (reduced) EnterTransition.None else slideInVertically(tween(320)) { -it / 2 } + expandVertically(tween(320)) + fadeIn(tween(320)),
        exit = if (reduced) ExitTransition.None else shrinkVertically() + fadeOut(),
    ) {
        if (o != null) ContinueJamCard(o, actions, onMore = { haptics.tick(); sheet = true })
    }
    if (sheet && offer != null && o != null) {
        social.hop.ui.components.HopSheet({ sheet = false }, tag = "continue-sheet") {
            ContinueJamSheetContent(o, actions)
        }
    }
}

/** What each choice does (the card and its sheet share them). */
class ContinueActions(
    val dismiss: () -> Unit = {},
    val startWithSong: () -> Unit = {},
    val startEmpty: () -> Unit = {},
    val joinAdd: () -> Unit = {},
    val joinPlay: () -> Unit = {},
    val justJoin: () -> Unit = {},
    val add: () -> Unit = {},
    val playNow: () -> Unit = {},
) {
    /** The card's one button. */
    fun primary(o: ContinueOffer): () -> Unit = when (o.target) {
        ContinueOffer.Target.Start -> startWithSong
        is ContinueOffer.Target.Join -> joinAdd
        is ContinueOffer.Target.Mine -> add
    }
}

/**
 * The card itself (screenshots draw it with fixed data): mascot, two short lines, a pill and a
 * chevron. The text gives way first (the song name is what gets cut short); the pill never does.
 */
@Composable
fun ContinueJamCard(o: ContinueOffer, actions: ContinueActions, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val shape = RoundedCornerShape(18.dp)
    val scope = rememberCoroutineScope()
    val dx = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(0) }
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .onSizeChanged { width = it.width }
            .graphicsLayer {
                translationX = dx.value
                alpha = if (width > 0) 1f - (abs(dx.value) / width).coerceIn(0f, 1f) * 0.8f else 1f
            }
            // Swipe sideways to dismiss.
            .draggable(
                rememberDraggableState { d -> scope.launch { dx.snapTo(dx.value + d) } },
                Orientation.Horizontal,
                onDragStopped = {
                    if (width > 0 && abs(dx.value) > width * 0.3f) {
                        if (!reduced) dx.animateTo(if (dx.value > 0) width.toFloat() else -width.toFloat(), tween(160))
                        actions.dismiss()
                    } else if (reduced) dx.snapTo(0f) else dx.animateTo(0f)
                },
            )
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.hairline, shape)
            .clickable(onClickLabel = "More choices", onClick = onMore)
            .semantics(mergeDescendants = true) {
                contentDescription = ContinueCopy.spoken(o)
                customActions = listOf(CustomAccessibilityAction("Dismiss") { actions.dismiss(); true })
            }
            .testTag("continue-card"),
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Small screen or large text: the pill goes under the words so they keep their room.
            val narrow = maxWidth.value / androidx.compose.ui.platform.LocalDensity.current.fontScale < NARROW_DP
            val words = @Composable { m: Modifier -> Lines(o, m) }
            val buttons = @Composable {
                Pill(ContinueCopy.primary(o), actions.primary(o), "continue-primary")
                SmallIcon(HopIcons.Chevron, "More choices", onMore, "continue-more", c.secondary, 16.dp)
            }
            Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 12.dp, end = 28.dp, top = 10.dp, bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    JamLogo(30.dp, bobbing = true)
                    Spacer(Modifier.width(10.dp))
                    words(Modifier.weight(1f))
                    if (!narrow) {
                        Spacer(Modifier.width(8.dp))
                        buttons()
                    }
                }
                if (narrow) {
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { buttons() }
                }
            }
        }
        // The tiny × in the corner.
        SmallIcon(HopIcons.Close, "Dismiss", actions.dismiss, "continue-dismiss", c.tertiary, 12.dp, Modifier.align(Alignment.TopEnd))
    }
}

/**
 * The card's two lines. If "Noticed you're playing **Song**" doesn't fit on one line, it stacks:
 * the words small above, the song alone on its own line, cut short at the end; the song is never lost.
 */
@Composable
private fun Lines(o: ContinueOffer, modifier: Modifier) {
    val c = HopTheme.colors
    val (pre, bold, post) = ContinueCopy.headline(o)
    var stacked by remember(o.playing.key, o.target) { mutableStateOf(false) }
    Column(modifier) {
        if (stacked && pre.isNotEmpty()) {
            Text(pre.trim(), style = HopTheme.type.caption, color = c.secondary)
            Text(
                bold + post,
                style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold),
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("continue-title"),
            )
        } else {
            Text(
                buildAnnotatedString {
                    append(pre)
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.text)) { append(bold) }
                    append(post)
                },
                style = HopTheme.type.callout,
                color = c.text,
                maxLines = if (pre.isEmpty()) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (it.hasVisualOverflow) stacked = true },
                modifier = Modifier.testTag("continue-title"),
            )
        }
        Text(ContinueCopy.nudge(o), style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("continue-lead"))
    }
}

/** Below this width (in dp at normal text size) the card's pill moves under its words. */
private const val NARROW_DP = 330f

/** The sheet behind the chevron: the song in full and every choice. */
@Composable
fun ColumnScope.ContinueJamSheetContent(o: ContinueOffer, actions: ContinueActions) {
    val c = HopTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        JamLogo(36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(o.playing.title, style = HopTheme.type.headline, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("continue-sheet-title"))
            ContinueCopy.artist(o).takeIf { it.isNotBlank() }?.let {
                Text(it, style = HopTheme.type.callout, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(ContinueCopy.source(o), style = HopTheme.type.caption, color = c.tertiary)
        }
    }
    Spacer(Modifier.height(16.dp))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (val t = o.target) {
            ContinueOffer.Target.Start -> {
                ContinueButton(ContinueCopy.START_WITH_SONG, actions.startWithSong, primary = true, tag = "continue-start-song")
                ContinueButton(ContinueCopy.START_EMPTY, actions.startEmpty, tag = "continue-start-empty")
            }
            is ContinueOffer.Target.Join -> {
                ContinueButton(ContinueCopy.JOIN_ADD, actions.joinAdd, primary = true, tag = "continue-join-add")
                ContinueButton(ContinueCopy.JOIN_PLAY, actions.joinPlay, tag = "continue-join-play")
                ContinueButton(ContinueCopy.JUST_JOIN, actions.justJoin, tag = "continue-just-join")
            }
            is ContinueOffer.Target.Mine -> {
                ContinueButton(ContinueCopy.ADD, actions.add, primary = true, tag = "continue-add")
                if (t.canControl) ContinueButton(ContinueCopy.PLAY_NOW, actions.playNow, tag = "continue-play-now")
            }
        }
        ContinueButton(ContinueCopy.NOT_NOW, actions.dismiss, tag = "continue-not-now", plain = true)
    }
    Spacer(Modifier.height(8.dp))
}

/** The card's small accent pill; its words never wrap or shrink. */
@Composable
private fun Pill(text: String, onClick: () -> Unit, tag: String) {
    val c = HopTheme.colors
    Box(
        Modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(c.accent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.onAccent, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SmallIcon(icon: ImageVector, label: String, onClick: () -> Unit, tag: String, tint: Color, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size), tint = tint)
    }
}

/** A full-width button whose words wrap instead of being cut off (long labels, large text). */
@Composable
private fun ContinueButton(text: String, onClick: () -> Unit, primary: Boolean = false, tag: String, plain: Boolean = false) {
    val c = HopTheme.colors
    val bg = if (primary) c.accent else Color.Transparent
    val fg = if (primary) c.onAccent else if (plain) c.secondary else c.text
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .border(1.dp, if (primary || plain) Color.Transparent else c.hairline, RoundedCornerShape(22.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text,
            style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Settings, Jam: "Offer to Jam what I'm playing". Android shares other apps' now playing only
 * with Notification access, so turning it on explains that first and opens the system page; the
 * person grants it there. Never asked for on its own.
 */
@Composable
fun ContinueJamSetting() {
    val container = LocalAppContainer.current
    val context = social.hop.platform.LocalPlatformContext.current
    val settings by container.prefs.settings.collectAsStateWithLifecycle(social.hop.data.AppSettings())
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var access by remember { mutableStateOf(container.nowPlaying.hasAccess()) }
    var explain by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        access = container.nowPlaying.hasAccess()
        onPauseOrDispose { }
    }
    social.hop.ui.settings.SettingsSwitchRow(
        "Offer to Jam what I'm playing",
        if (access) {
            "When music or a video plays in another app and you open Hop, offer to carry on with it in a Jam. Only when Hop finds the same song."
        } else {
            "Needs notification access, so Hop can see what's playing in other apps. Hop never reads your notifications."
        },
        checked = settings.jamContinue && access,
        tag = "jam-continue",
    ) { on ->
        if (on && !access) explain = true
        else scope.launch { container.prefs.setJamContinue(on) }
    }
    if (explain) {
        social.hop.ui.components.HopSheet({ explain = false }, tag = "continue-explain") {
            val c = HopTheme.colors
            Text("Continue in a Jam", style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(8.dp))
            Text(
                "Hop reads what's playing in other apps to offer a Jam with the same song. Nothing leaves ${DeviceWords.yourDevice} unless you start one. " +
                    "Android calls this notification access: turn on Hop on the next screen. Hop never reads your notifications.",
                style = HopTheme.type.body,
                color = c.secondary,
            )
            Spacer(Modifier.height(16.dp))
            ContinueButton("Turn on", {
                explain = false
                scope.launch { container.prefs.setJamContinue(true) }
                social.hop.platform.openNowPlayingAccess(context)
            }, primary = true, tag = "continue-turn-on")
            Spacer(Modifier.height(8.dp))
            ContinueButton("Not now", { explain = false }, tag = "continue-explain-not-now")
        }
    }
}
