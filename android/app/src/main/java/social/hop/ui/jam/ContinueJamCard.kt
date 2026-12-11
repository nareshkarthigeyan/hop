package social.hop.ui.jam

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.jam.ContinueCopy
import social.hop.jam.ContinueOffer
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.util.rememberHaptics
import social.hop.ui.theme.HopTheme

/**
 * #116 Continue in Jam, at the top of Home: the song another app is playing, already matched,
 * and what to do with it. Nothing at all until a match is ready.
 */
@Composable
fun ContinueJamHome(modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val cj = container.continueJam
    val offer by cj.offer.collectAsStateWithLifecycle()
    val mine by container.jam.jam.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    // Home in front: look at what's playing (and drop a card whose song moved on).
    androidx.lifecycle.compose.LifecycleResumeEffect(cj) {
        cj.check()
        onPauseOrDispose { }
    }
    var shown by remember { mutableStateOf(offer) }
    if (offer != null) shown = offer
    AnimatedVisibility(offer != null, modifier, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val o = shown ?: return@AnimatedVisibility
        // Joined or started a Jam since the card came: it goes there.
        val target = mine?.let { ContinueOffer.Target.Mine(it.canControl) } ?: o.target
        val tap = { f: () -> Unit -> { haptics.tick(); f() } }
        ContinueJamCard(
            o.copy(target = target),
            onDismiss = tap(cj::dismiss),
            onStartWithSong = tap(cj::startWithSong),
            onStartEmpty = tap(cj::startEmpty),
            onJoinAdd = tap(cj::joinAndAdd),
            onJoinPlay = tap(cj::joinAndPlay),
            onJustJoin = tap(cj::justJoin),
            onAdd = tap(cj::addToMine),
            onPlayNow = tap(cj::playInMine),
        )
    }
}

/** The card itself (screenshots draw it with fixed data). */
@Composable
fun ContinueJamCard(
    o: ContinueOffer,
    onDismiss: () -> Unit,
    onStartWithSong: () -> Unit = {},
    onStartEmpty: () -> Unit = {},
    onJoinAdd: () -> Unit = {},
    onJoinPlay: () -> Unit = {},
    onJustJoin: () -> Unit = {},
    onAdd: () -> Unit = {},
    onPlayNow: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = HopTheme.colors
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.hairline, shape)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 16.dp)
            .testTag("continue-card"),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            JamLogo(30.dp, Modifier.padding(top = 4.dp), bobbing = true)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(top = 2.dp).semantics(mergeDescendants = true) { contentDescription = ContinueCopy.spoken(o) }) {
                Text(ContinueCopy.lead(o), style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("continue-lead"))
                Text(
                    o.playing.title,
                    style = HopTheme.type.headline,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("continue-title"),
                )
                ContinueCopy.artist(o).takeIf { it.isNotBlank() }?.let {
                    Text(it, style = HopTheme.type.callout, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(2.dp))
                Text(ContinueCopy.source(o), style = HopTheme.type.caption, color = c.tertiary)
            }
            HopIconButton(HopIcons.Close, "Dismiss", onDismiss, Modifier.testTag("continue-dismiss"), tint = c.secondary, size = 18.dp)
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (val t = o.target) {
                ContinueOffer.Target.Start -> {
                    ContinueButton(ContinueCopy.START_WITH_SONG, onStartWithSong, primary = true, tag = "continue-start-song")
                    ContinueButton(ContinueCopy.START_EMPTY, onStartEmpty, tag = "continue-start-empty")
                }
                is ContinueOffer.Target.Join -> {
                    ContinueButton(ContinueCopy.JOIN_ADD, onJoinAdd, primary = true, tag = "continue-join-add")
                    ContinueButton(ContinueCopy.JOIN_PLAY, onJoinPlay, tag = "continue-join-play")
                    ContinueButton(ContinueCopy.JUST_JOIN, onJustJoin, tag = "continue-just-join")
                }
                is ContinueOffer.Target.Mine -> {
                    ContinueButton(ContinueCopy.ADD, onAdd, primary = true, tag = "continue-add")
                    if (t.canControl) ContinueButton(ContinueCopy.PLAY_NOW, onPlayNow, tag = "continue-play-now")
                }
            }
        }
    }
}

/** A full-width button whose words wrap instead of being cut off (long labels, large text). */
@Composable
private fun ContinueButton(text: String, onClick: () -> Unit, primary: Boolean = false, tag: String) {
    val c = HopTheme.colors
    val bg = if (primary) c.accent else Color.Transparent
    val fg = if (primary) c.onAccent else c.text
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .border(1.dp, if (primary) Color.Transparent else c.hairline, RoundedCornerShape(22.dp))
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
    val context = androidx.compose.ui.platform.LocalContext.current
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
                "Hop reads what's playing in other apps to offer a Jam with the same song. Nothing leaves your phone unless you start one. " +
                    "Android calls this notification access: turn on Hop on the next screen. Hop never reads your notifications.",
                style = HopTheme.type.body,
                color = c.secondary,
            )
            Spacer(Modifier.height(16.dp))
            ContinueButton("Turn on", {
                explain = false
                scope.launch { container.prefs.setJamContinue(true) }
                social.hop.jam.AndroidNowPlaying.openAccessSettings(context)
            }, primary = true, tag = "continue-turn-on")
            Spacer(Modifier.height(8.dp))
            ContinueButton("Not now", { explain = false }, tag = "continue-not-now")
        }
    }
}
