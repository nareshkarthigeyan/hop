package social.hop.ui.jam

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamLimits
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile
import social.hop.jam.JamClock
import social.hop.jam.JamImport
import social.hop.jam.JamLinks
import social.hop.jam.JamManager
import social.hop.jam.JamMode
import social.hop.jam.JamPip
import social.hop.jam.JamPlayback
import social.hop.jam.JamProgress
import social.hop.jam.JamResolveException
import social.hop.jam.JamResolved
import social.hop.jam.JamResolver
import social.hop.jam.JamSource
import social.hop.jam.JamSwipe
import social.hop.jam.JamUndo
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTabs
import social.hop.ui.components.Hairline
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * Everything Jam over the app's screens: the player (for as long as I'm in a Jam), the Jam
 * screen when open, the "someone started a Jam" banner, and the leave and save-chat sheets.
 * Placed once, at the root.
 */
@Composable
fun JamOverlay() {
    val container = LocalAppContainer.current
    val m = container.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val expanded by m.expanded.collectAsStateWithLifecycle()
    val ended by m.ended.collectAsStateWithLifecycle()
    val leaving by m.leaveAsk.collectAsStateWithLifecycle()
    val zen by m.zen.collectAsStateWithLifecycle()
    val pip by JamPip.active.collectAsStateWithLifecycle()
    val view = LocalView.current
    val inJam = jam != null
    // The player outlives this screen and the activity (JamPlayback owns it): it is only laid
    // into this activity's window while the activity is here.
    val player = JamPlayback.player.collectAsStateWithLifecycle().value
    DisposableEffect(player, view) {
        val p = player
        p?.attachTo(view)
        onDispose { p?.detachFrom(view) }
    }
    LaunchedEffect(expanded) { if (!expanded) m.zen.value = false }
    // Zen is full screen: the system bars step aside until it ends.
    ZenSystemBars(inJam && expanded && zen && !pip)
    LaunchedEffect(m) { m.messages.collect { container.toast(it) } }
    // On screen: in step with the room at once when the player is ready (JamPlayback also does it twice a second).
    LaunchedEffect(player?.state?.ready) { JamPlayback.sync() }

    Box(Modifier.fillMaxSize()) {
        JamRingBanner(Modifier.align(Alignment.TopCenter).statusBarsPadding())
        AnimatedVisibility(
            visible = inJam && expanded,
            enter = if (HopTheme.reducedMotion) fadeIn(tween(0)) else slideInVertically(tween(320)) { it / 3 } + fadeIn(tween(220)),
            exit = if (HopTheme.reducedMotion) fadeOut(tween(0)) else slideOutVertically(tween(260)) { it / 3 } + fadeOut(tween(200)),
        ) {
            val last = remember { mutableStateOf(jam) }
            if (jam != null) last.value = jam
            last.value?.let { JamScreen(m, it, player) }
        }
        // Picture-in-picture: the window shows the player and nothing else.
        if (pip && jam != null && player != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .onGloballyPositioned { player.claim(JamSlot.Pip, it) }
                    .testTag("jam-pip"),
            )
            DisposableEffect(player) { onDispose { player.release(JamSlot.Pip) } }
        }
    }
    BackHandler(inJam && expanded) { if (m.zen.value) m.zen.value = false else m.expanded.value = false }

    if (leaving && jam != null) JamLeaveSheet(m, jam!!) { m.leaveAsk.value = false }
    ended?.let { s ->
        HopSheet({ m.discardChat() }, tag = "jam-save") {
            Text("Save chat?", style = HopTheme.type.title, color = HopTheme.colors.text)
            Spacer(Modifier.height(6.dp))
            Text(
                "Keep this Jam's ${s.lines.size} ${if (s.lines.size == 1) "message" else "messages"} in the chat, as one entry. Only on this phone; nobody else gets a copy.",
                style = HopTheme.type.body,
                color = HopTheme.colors.secondary,
            )
            Spacer(Modifier.height(18.dp))
            PillButton("Save chat", { m.saveChat() }, Modifier.fillMaxWidth().testTag("jam-save-yes"), style = ButtonStyle.Accent)
            Spacer(Modifier.height(8.dp))
            PillButton("Don't save", { m.discardChat() }, Modifier.fillMaxWidth().testTag("jam-save-no"), style = ButtonStyle.Outline)
        }
    }
}

/** "Leave Jam?": a host can hand it over or end it for everyone. */
@Composable
private fun JamLeaveSheet(m: JamManager, j: Jam, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val next = j.members.firstOrNull { it.feed != j.host.feed }
    HopSheet(onDismiss, tag = "jam-leave") {
        Text("Leave Jam?", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                !j.amHost -> "The music keeps going for everyone else. You can join again from the chat."
                next != null -> "${next.name} will host from here, or you can end it for everyone."
                else -> "You're the only one here, so the Jam ends."
            },
            style = HopTheme.type.body,
            color = c.secondary,
        )
        Spacer(Modifier.height(18.dp))
        PillButton(
            if (j.amHost && next == null) "End Jam" else "Leave",
            { onDismiss(); m.leave(false) },
            Modifier.fillMaxWidth().testTag("jam-leave-yes"),
            style = ButtonStyle.Ink,
        )
        if (j.amHost && next != null) {
            Spacer(Modifier.height(8.dp))
            PillButton("End for everyone", { onDismiss(); m.leave(true) }, Modifier.fillMaxWidth().testTag("jam-end-all"), style = ButtonStyle.Outline)
        }
        Spacer(Modifier.height(8.dp))
        PillButton("Stay", onDismiss, Modifier.fillMaxWidth(), style = ButtonStyle.Quiet)
    }
}

/**
 * The docked mini-player above the bottom bar: the live picture (or the mark), what's playing,
 * play/pause, close. Off the tabs it sits above the keyboard ([aboveKeyboard]), slimmer while
 * the keyboard is up, so a chat's composer never leaves an empty gap where it was. The
 * picture shows only while nothing covers the bar ([showVideo]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JamMiniBar(aboveKeyboard: Boolean = false, showVideo: Boolean = true) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val expanded by m.expanded.collectAsStateWithLifecycle()
    val pip by JamPip.active.collectAsStateWithLifecycle()
    val player by JamPlayback.player.collectAsStateWithLifecycle()
    val compact = aboveKeyboard && WindowInsets.isImeVisible
    AnimatedVisibility(jam != null && !expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val last = remember { mutableStateOf(jam) }
        if (jam != null) last.value = jam
        val j = last.value ?: return@AnimatedVisibility
        Column(
            Modifier
                .fillMaxWidth()
                .background(c.surface)
                .then(if (aboveKeyboard) Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)) else Modifier),
        ) {
            Hairline()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { m.expanded.value = true }
                    .padding(start = 14.dp, end = 4.dp, top = if (compact) 2.dp else 6.dp, bottom = if (compact) 2.dp else 6.dp)
                    .testTag(if (compact) "jam-mini-compact" else "jam-mini"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val p = player
                val mode by m.mode.collectAsStateWithLifecycle()
                val art = j.currentTrack?.takeIf { mode == JamMode.Music }?.videoId?.let { rememberJamArt(it) }
                if (p != null && showVideo && !pip && jam != null && j.currentTrack != null && mode == JamMode.Video) {
                    Box(
                        Modifier
                            .size(if (compact) 48.dp else 64.dp, if (compact) 27.dp else 36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black)
                            .onGloballyPositioned { p.claim(JamSlot.Mini, it) }
                            .testTag("jam-mini-video"),
                    )
                    DisposableEffect(p) { onDispose { p.release(JamSlot.Mini) } }
                } else if (art != null) {
                    // Audio mode: the artwork; the player plays on unseen.
                    LaunchedEffect(p) { p?.release(JamSlot.Mini) }
                    androidx.compose.foundation.Image(
                        art,
                        null,
                        Modifier
                            .size(if (compact) 27.dp else 36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .testTag("jam-mini-art"),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                } else {
                    LaunchedEffect(p) { p?.release(JamSlot.Mini) }
                    JamLogo(if (compact) 24.dp else 34.dp, bobbing = j.playing)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        j.currentTrack?.title ?: j.title,
                        style = HopTheme.type.label,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!compact) {
                        Text(
                            if (!j.connected) "Reconnecting…" else "${j.title} · ${j.members.size} in",
                            style = HopTheme.type.caption,
                            color = if (j.connected) c.secondary else c.accentText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val held by JamPlayback.held.collectAsStateWithLifecycle()
                // Held back here (a call took the sound): Play plays it again on this phone.
                val playsHere = j.playing && !held
                HopIconButton(
                    if (playsHere) HopIcons.Pause else HopIcons.Play,
                    if (playsHere) "Pause" else "Play",
                    { if (j.playing && held) JamPlayback.playHere() else m.command(if (j.playing) JamCommand.Pause else JamCommand.Play) },
                    enabled = j.queue.isNotEmpty() && (j.canControl || (j.playing && held)),
                    modifier = Modifier.testTag("jam-mini-play"),
                )
                if (!compact) {
                    HopIconButton(HopIcons.Close, "Leave the Jam", { m.leaveAsk.value = true }, size = 18.dp, modifier = Modifier.testTag("jam-mini-close"))
                }
            }
        }
    }
}

/** The video's thumbnail as artwork: null until it arrives (or if it can't). */
@Composable
private fun rememberJamArt(videoId: String): androidx.compose.ui.graphics.ImageBitmap? {
    val art by androidx.compose.runtime.produceState(social.hop.jam.JamArt.cached(videoId)?.asImageBitmap(), videoId) {
        if (value == null) value = social.hop.jam.JamArt.load(videoId)?.asImageBitmap()
    }
    return art
}

// ---- The Jam screen -------------------------------------------------------------------------

@Composable
private fun JamScreen(m: JamManager, j: Jam, player: JamPlayer?) {
    val zen by m.zen.collectAsStateWithLifecycle()
    val mode by m.mode.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(j.playing) {
        while (true) {
            now = System.currentTimeMillis()
            delay(if (j.playing) 250 else 1_000)
        }
    }
    // Kept here so leaving Zen comes back to the same tab.
    val tab = rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val reduced = HopTheme.reducedMotion
    AnimatedContent(
        zen,
        transitionSpec = {
            if (reduced) EnterTransition.None togetherWith ExitTransition.None else fadeIn(tween(240)) togetherWith fadeOut(tween(180))
        },
        label = "zen",
    ) { z ->
        // Only the layout being shown places the player (both exist while they cross-fade).
        val active = z == zen
        if (z) ZenScreen(m, j, player, mode, now, active) else MainScreen(m, j, player, mode, now, active, tab)
    }
}

@Composable
private fun MainScreen(m: JamManager, j: Jam, player: JamPlayer?, mode: JamMode, now: Long, active: Boolean, tabState: androidx.compose.runtime.MutableIntState) {
    val c = HopTheme.colors
    var tab by tabState
    DisposableEffect(tab) {
        m.chatOpen.value = tab == 1
        onDispose { m.chatOpen.value = false }
    }
    var adding by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf(false) }
    var inputHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    // No imePadding on the screen: the keyboard only lifts the chat's input row (ChatInput),
    // so the player, the controls and the queue stay where they are.
    Box(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .pointerInput(Unit) { detectTapGestures { } } // nothing under the screen takes a touch
            .testTag("jam-screen"),
    ) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // Header
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(HopIcons.Back, "Minimize", { m.expanded.value = false }, modifier = Modifier.graphicsLayer { rotationZ = -90f }.testTag("jam-minimize"))
            JamLogo(34.dp, bobbing = j.playing)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(j.title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (!j.connected) "Finding the new host…" else if (j.amHost) "You're hosting" else "Hosted by ${j.host.name}",
                    style = HopTheme.type.caption,
                    color = if (j.connected) c.secondary else c.accentText,
                    maxLines = 1,
                )
            }
            AvatarStack(
                j.members,
                26.dp,
                max = 4,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClickLabel = "People and control") { people = true }
                    .padding(4.dp)
                    .testTag("jam-members"),
            )
            HopIconButton(HopIcons.Fullscreen, "Zen mode", { m.zen.value = true }, modifier = Modifier.testTag("jam-zen"))
            HopIconButton(HopIcons.Close, "Leave the Jam", { m.leaveAsk.value = true }, modifier = Modifier.testTag("jam-leave"))
        }
        // Video or Music
        val track = j.currentTrack
        if (mode == JamMode.Video && track != null) {
            JamVideoArea(player, JamSlot.Screen, active, Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("jam-video"))
        } else {
            Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(168.dp).background(c.accentSoft, RoundedCornerShape(36.dp)),
                    contentAlignment = Alignment.Center,
                ) { JamLogo(112.dp, bobbing = j.playing) }
            }
        }
        // Now playing
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(track?.title ?: "Nothing playing", style = HopTheme.type.title, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("jam-now-title"))
                    Text(
                        track?.let { listOf(it.artist, "added by ${if (it.addedBy.isMe) "you" else it.addedBy.name}").filter(String::isNotBlank).joinToString(" · ") }
                            ?: "Add something to start",
                        style = HopTheme.type.caption,
                        color = c.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ModeSwitch(mode) { m.mode.value = it }
            }
            Spacer(Modifier.height(10.dp))
            Transport(m, j, player, now, onDark = false)
        }
        val removing by m.removing.collectAsStateWithLifecycle()
        HopTabs(listOf("Up next · ${j.upNext.count { it.id !in removing }}", "Chat"), tab, { tab = it }, tags = listOf("jam-tab-queue", "jam-tab-chat"))
        Box(Modifier.weight(1f)) {
            // The input row's height counts the navigation bar, which this column already clears.
            val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            if (tab == 0) QueuePane(m, j, onAdd = { adding = true }) else ChatList(m, (inputHeight - nav).coerceAtLeast(0.dp))
        }
    }
    if (tab == 1) {
        ChatInput(
            m,
            Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { with(density) { inputHeight = it.height.toDp() } },
        )
    }
    }
    if (adding) AddSheet(m, j.canControl) { adding = false }
    if (people) JamPeopleSheet(m, j) { people = false }
}

/**
 * Where the player's picture shows: a black box the player is laid over while [active]
 * (see [JamPlayer.claim]).
 */
@Composable
private fun JamVideoArea(player: JamPlayer?, slot: JamSlot, active: Boolean, modifier: Modifier) {
    Box(
        modifier
            .background(Color.Black)
            .onGloballyPositioned { if (active) player?.claim(slot, it) },
    )
    LaunchedEffect(player, active) { if (!active) player?.release(slot) }
    DisposableEffect(player, slot) { onDispose { player?.release(slot) } }
}

/**
 * Zen: the player alone, big and centred, with what's playing and the transport. No queue,
 * chat or tabs; the system bars step aside. Tapping around the player, the close button or
 * back brings everything back. Music mode shows the record sleeve instead of the picture.
 */
@Composable
private fun ZenScreen(m: JamManager, j: Jam, player: JamPlayer?, mode: JamMode, now: Long, active: Boolean) {
    val track = j.currentTrack
    var hint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(3_000)
        hint = false
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { m.zen.value = false } }
            .testTag("jam-zen-screen"),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
            // Room for the title and the transport under the player.
            val below = 200.dp
            val boxW = maxWidth
            val boxH = maxHeight
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (mode == JamMode.Video && track != null) {
                    val w = min(boxW, (boxH - below) * (16f / 9f)).coerceAtLeast(160.dp)
                    JamVideoArea(player, JamSlot.Zen, active, Modifier.width(w).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).testTag("jam-zen-video"))
                } else {
                    val side = min(boxW * 0.75f, boxH - below).coerceAtLeast(120.dp)
                    Box(
                        Modifier.size(side).background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(side / 5)),
                        contentAlignment = Alignment.Center,
                    ) { JamLogo(side * 0.66f, bobbing = j.playing) }
                }
                Spacer(Modifier.height(20.dp))
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        track?.title ?: "Nothing playing",
                        style = HopTheme.type.title,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.testTag("jam-zen-title"),
                    )
                    val sub = track?.artist?.takeIf { it.isNotBlank() } ?: j.title
                    Text(sub, style = HopTheme.type.caption, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                    Transport(m, j, player, now, onDark = true)
                }
            }
        }
        HopIconButton(
            HopIcons.Close,
            "Leave Zen mode",
            { m.zen.value = false },
            tint = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(8.dp).testTag("jam-zen-exit"),
        )
        AnimatedVisibility(
            hint,
            Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 12.dp),
            enter = fadeIn(tween(if (HopTheme.reducedMotion) 0 else 200)),
            exit = fadeOut(tween(if (HopTheme.reducedMotion) 0 else 400)),
        ) {
            Text("Tap around the player to bring everything back", style = HopTheme.type.caption, color = Color.White.copy(alpha = 0.5f))
        }
    }
}

/** Hides the status and navigation bars while [on] (swipe from an edge shows them for a moment). */
@Composable
private fun ZenSystemBars(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on, view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        if (on && controller != null) {
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if (on) controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * The seek bar, times, and previous / play-pause / next. Disabled (with a short hint) for
 * people the host hasn't given control. [onDark]: on Zen's black.
 */
@Composable
private fun Transport(m: JamManager, j: Jam, player: JamPlayer?, now: Long, onDark: Boolean) {
    val c = HopTheme.colors
    val ink = if (onDark) Color.White else c.text
    val faint = if (onDark) Color.White.copy(alpha = 0.55f) else c.tertiary
    val track = j.currentTrack
    val may = j.canControl
    val dur = track?.durationMs?.takeIf { it > 0 } ?: ((player?.state?.duration ?: 0f) * 1000).toLong()
    val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, dur)
    Column {
        SeekBar(pos, dur, enabled = track != null && may, ink = ink, track = if (onDark) Color.White.copy(alpha = 0.2f) else c.hairline) { m.command(JamCommand.Seek(it)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock(pos), style = HopTheme.type.caption, color = faint)
            Text(if (dur > 0) clock(dur) else "", style = HopTheme.type.caption, color = faint)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(HopIcons.SkipPrev, "Previous", { m.command(JamCommand.Prev) }, size = 26.dp, tint = ink, enabled = track != null && may, modifier = Modifier.testTag("jam-prev"))
            Spacer(Modifier.width(20.dp))
            val held by JamPlayback.held.collectAsStateWithLifecycle()
            // Held back here (a call took the sound): Play plays it again on this phone, control or not.
            val playHere = j.playing && held
            val playsHere = j.playing && !held
            val playable = j.queue.isNotEmpty() && (may || playHere)
            Box(
                Modifier
                    .size(60.dp)
                    .clip(CircleShape)
                    .background(if (playable) ink else ink.copy(alpha = 0.35f))
                    .clickable(enabled = playable) { if (playHere) JamPlayback.playHere() else m.command(if (j.playing) JamCommand.Pause else JamCommand.Play) }
                    .testTag("jam-play"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (playsHere) HopIcons.Pause else HopIcons.Play, if (playsHere) "Pause" else "Play", Modifier.size(28.dp), tint = if (onDark) Color.Black else c.background)
            }
            Spacer(Modifier.width(20.dp))
            HopIconButton(HopIcons.SkipNext, "Next", { m.command(JamCommand.Next) }, size = 26.dp, tint = ink, enabled = track != null && may, modifier = Modifier.testTag("jam-next"))
        }
        if (!may) {
            Text(
                JamControl.hint(j),
                style = HopTheme.type.caption,
                color = faint,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp).testTag("jam-no-control"),
            )
        }
    }
}

@Composable
private fun ModeSwitch(mode: JamMode, onChange: (JamMode) -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.background(c.raised, CircleShape).padding(3.dp)) {
        for ((value, icon, label) in listOf(Triple(JamMode.Video, HopIcons.Video, "Video"), Triple(JamMode.Music, HopIcons.Note, "Music"))) {
            val on = value == mode
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(if (on) c.background else Color.Transparent)
                    .clickable { onChange(value) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("jam-mode-${label.lowercase()}"),
            ) { Icon(icon, label, Modifier.size(18.dp), tint = if (on) c.text else c.secondary) }
        }
    }
}

@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, enabled: Boolean, ink: Color, track: Color, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val frac = dragging ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    BoxWithConstraints(Modifier.fillMaxWidth().height(28.dp).testTag("jam-seek")) {
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(enabled, durationMs) {
                    if (!enabled || durationMs <= 0) return@pointerInput
                    detectTapGestures { o -> onSeek(((o.x / w).coerceIn(0f, 1f) * durationMs).toLong()) }
                }
                .pointerInput(enabled, durationMs) {
                    if (!enabled || durationMs <= 0) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragging = (o.x / w).coerceIn(0f, 1f) },
                        onDragEnd = { dragging?.let { onSeek((it * durationMs).toLong()) }; dragging = null },
                        onDragCancel = { dragging = null },
                    ) { change, dx ->
                        change.consume()
                        dragging = ((dragging ?: frac) + dx / w).coerceIn(0f, 1f)
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(track, CircleShape))
            Box(Modifier.fillMaxWidth(frac).height(4.dp).background(if (enabled) ink else ink.copy(alpha = 0.5f), CircleShape))
        }
    }
}

// ---- People and control ---------------------------------------------------------------------

/**
 * Who's in the Jam and who controls it. The host picks everyone, only the host, or chosen
 * people (a switch per member), and can make someone else host. Everyone else sees the rule.
 */
@Composable
private fun JamPeopleSheet(m: JamManager, j: Jam, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    var makeHost by remember { mutableStateOf<Profile?>(null) }
    HopSheet(onDismiss, tag = "jam-people") {
        val who = makeHost
        if (who != null) {
            Text("Make ${who.name} host?", style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(6.dp))
            Text(
                "${who.name} will run the Jam and decide who controls playback. You stay in the Jam.",
                style = HopTheme.type.body,
                color = c.secondary,
            )
            Spacer(Modifier.height(18.dp))
            PillButton("Make host", { m.makeHost(who); onDismiss() }, Modifier.fillMaxWidth().testTag("jam-make-host-yes"), style = ButtonStyle.Accent)
            Spacer(Modifier.height(8.dp))
            PillButton("Cancel", { makeHost = null }, Modifier.fillMaxWidth(), style = ButtonStyle.Quiet)
            return@HopSheet
        }
        Text("People · ${j.members.size}", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(4.dp))
        Text(
            when (j.control) {
                JamControlMode.Everyone -> "Everyone can play, pause, skip and reorder."
                JamControlMode.HostOnly -> if (j.amHost) "Only you can play, pause, skip and reorder." else "Only ${j.host.name} can play, pause, skip and reorder."
                JamControlMode.Chosen -> if (j.amHost) "You and the people you pick can play, pause, skip and reorder." else "${j.host.name} picks who can play, pause, skip and reorder."
            } + " Anyone can add to the queue.",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.testTag("jam-control-rule"),
        )
        if (j.amHost) {
            Spacer(Modifier.height(14.dp))
            Text("Who can control", style = HopTheme.type.label, color = c.text)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().background(c.raised, CircleShape).padding(3.dp)) {
                for ((value, label) in listOf(JamControlMode.Everyone to "Everyone", JamControlMode.HostOnly to "Only me", JamControlMode.Chosen to "Chosen")) {
                    val on = value == j.control
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (on) c.background else Color.Transparent)
                            .clickable { if (!on) m.setControl(value) }
                            .padding(vertical = 8.dp)
                            .semantics { selected = on }
                            .testTag("jam-control-${value.name.lowercase()}"),
                        contentAlignment = Alignment.Center,
                    ) { Text(label, style = HopTheme.type.label, color = if (on) c.text else c.secondary) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(j.members, key = { it.feed }) { p -> PersonRow(m, j, p, onMakeHost = { makeHost = p }) }
        }
        if (!j.connected) {
            Text("Finding the new host…", style = HopTheme.type.caption, color = c.accentText)
        }
    }
}

@Composable
private fun PersonRow(m: JamManager, j: Jam, p: Profile, onMakeHost: () -> Unit) {
    val c = HopTheme.colors
    val isHost = p.feed == j.host.feed
    val controls = j.canControl(p.feed)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp).testTag("jam-person"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(p, 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (p.isMe) "${p.name} (you)" else p.name, style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    isHost -> "Host"
                    controls -> "Can control"
                    else -> "Listening"
                },
                style = HopTheme.type.caption,
                color = if (isHost || controls) c.accentText else c.secondary,
            )
        }
        if (j.amHost && !isHost && j.connected) {
            if (j.control == JamControlMode.Chosen) {
                Switch(
                    checked = p.feed in j.controllers,
                    onCheckedChange = { m.grantControl(p, it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary),
                    modifier = Modifier.semantics { contentDescription = "${p.name} can control" }.testTag("jam-grant"),
                )
                Spacer(Modifier.width(6.dp))
            }
            PillButton("Make host", onMakeHost, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("jam-make-host"))
        }
    }
}

// ---- Queue ----------------------------------------------------------------------------------

private val ROW = 64.dp

@Composable
private fun QueuePane(m: JamManager, j: Jam, onAdd: () -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val rowPx = with(LocalDensity.current) { ROW.toPx() }
    val removing by m.removing.collectAsStateWithLifecycle()
    val import by m.import.collectAsStateWithLifecycle()
    val undo by m.undo.collectAsStateWithLifecycle()
    // Swiped-away tracks hide at once; the host hears after the undo time.
    val queue = remember(j.queue, removing) { j.queue.filter { it.id !in removing } }
    // Up next: the current track (unless the queue finished) and what follows; Played: the rest.
    val current = j.currentTrack?.takeIf { !j.finished && it.id !in removing }
    val upcoming = remember(j.upNext, removing) { j.upNext.filter { it.id !in removing && it.id != j.current } }
    val played = remember(j.played, removing) { j.played.filter { it.id !in removing } }
    var showPlayed by rememberSaveable { mutableStateOf(false) }
    var dragId by remember { mutableStateOf<Int?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val from = upcoming.indexOfFirst { it.id == dragId }
    val target = if (from < 0) -1 else (from + Math.round(dragDy / rowPx)).coerceIn(0, upcoming.size - 1)
    // What Clear takes out: everything but the song that plays.
    val clearable = queue.count { it.id != j.current }
    // One row of either section: swipe or long-press to remove, tap to play (or add back).
    @Composable
    fun Track(t: JamTrack, onTap: (() -> Unit)?, tapLabel: String?, handle: Modifier?, shiftY: Float = 0f) {
        // Without control a member may still take out a track they added (not the one playing).
        val removable = j.allows(JamCommand.Remove(t.id))
        SwipeToRemove(
            enabled = removable && dragId == null,
            onRemove = {
                haptics.tick()
                m.removeWithUndo(t)
            },
            modifier = Modifier
                .zIndex(if (t.id == dragId) 1f else 0f)
                .graphicsLayer { translationY = if (t.id == dragId) dragDy else shiftY },
        ) {
            QueueRow(
                t,
                current = t.id == j.current && !j.finished,
                playing = j.playing,
                lifted = t.id == dragId,
                onPlay = onTap,
                playLabel = tapLabel,
                modifier = handle ?: Modifier,
                showHandle = handle != null,
                onRemove = if (removable) ({ haptics.tick(); m.removeWithUndo(t) }) else null,
            )
        }
    }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize().testTag("jam-queue"), contentPadding = PaddingValues(bottom = 12.dp)) {
        item(key = "add") {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onAdd).padding(start = 20.dp, end = 4.dp, top = 12.dp, bottom = 12.dp).testTag("jam-add"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp).background(c.accentSoft, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(HopIcons.Plus, null, Modifier.size(20.dp), tint = c.accentText)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Add songs or videos", style = HopTheme.type.label, color = c.text)
                    Text("YouTube, YouTube Music, Spotify, Apple Music, or search", style = HopTheme.type.caption, color = c.secondary)
                }
                // Clearing needs control, like every other change to someone else's songs.
                if (j.canControl) {
                    Box {
                        HopIconButton(HopIcons.More, "Queue options", { menu = true }, modifier = Modifier.testTag("jam-queue-menu"))
                        HopMenu(menu, { menu = false }) {
                            HopMenuItem("Shuffle up next", HopIcons.Shuffle) {
                                menu = false
                                haptics.tick()
                                m.shuffle()
                            }
                            HopMenuItem("Clear queue", HopIcons.Trash, destructive = true) {
                                menu = false
                                if (clearable > 0) confirmClear = true else m.messages.tryEmit("Nothing to clear")
                            }
                        }
                    }
                }
            }
        }
        import?.let { im -> item(key = "import") { ImportCard(m, im) } }
        if (queue.isEmpty()) {
            item(key = "empty") {
                Text("The queue is empty. Paste a link to start.", style = HopTheme.type.body, color = c.secondary, modifier = Modifier.padding(20.dp))
            }
        }
        current?.let { t ->
            item(key = t.id) { Track(t, if (j.canControl) ({ m.command(JamCommand.Select(t.id)) }) else null, "Play from the start", handle = null) }
        }
        itemsIndexed(upcoming, key = { _, t -> t.id }) { i, t ->
            val shift = when {
                from < 0 || t.id == dragId -> 0f
                i in (from + 1)..target -> -rowPx
                i in target until from -> rowPx
                else -> 0f
            }
            val animated by animateFloatAsState(shift, if (HopTheme.reducedMotion) tween(0) else tween(160), label = "shift")
            Track(
                t,
                if (j.canControl) ({ m.command(JamCommand.Select(t.id)) }) else null,
                "Play now",
                handle = if (!j.canControl) null else Modifier.pointerInput(t.id, j.canControl) {
                    detectDragGestures(
                        onDragStart = { haptics.longPress(); dragId = t.id; dragDy = 0f },
                        onDragEnd = {
                            // Within Up next; indices as the host knows them (swiped-away tracks still count there).
                            val now = m.jam.value
                            val all = now?.queue.orEmpty()
                            val shown = now?.upNext.orEmpty().filter { it.id !in m.removing.value && it.id != now?.current }
                            val f = shown.indexOfFirst { it.id == t.id }
                            if (f >= 0) {
                                val to = (f + Math.round(dragDy / rowPx)).coerceIn(0, shown.size - 1)
                                val at = all.indexOfFirst { it.id == shown[to].id }
                                if (to != f && at >= 0) m.command(JamCommand.Move(t.id, at))
                            }
                            dragId = null
                            dragDy = 0f
                        },
                        onDragCancel = { dragId = null; dragDy = 0f },
                    ) { change, d ->
                        change.consume()
                        dragDy += d.y
                    }
                },
                shiftY = animated,
            )
        }
        if (played.isNotEmpty()) {
            item(key = "played") {
                val turn by animateFloatAsState(if (showPlayed) 90f else 0f, if (HopTheme.reducedMotion) tween(0) else tween(160), label = "chevron")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { showPlayed = !showPlayed }
                        .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                        .testTag("jam-played"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Played · ${played.size}", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.weight(1f))
                    Icon(HopIcons.Chevron, if (showPlayed) "Hide played" else "Show played", Modifier.size(18.dp).graphicsLayer { rotationZ = turn }, tint = c.tertiary)
                }
            }
            if (showPlayed) {
                items(played, key = { it.id }) { t ->
                    // With control: plays it again (right after the current song, so Played keeps its order).
                    // Without: puts it back at the end of the queue.
                    Track(t, { m.replay(t) }, if (j.canControl) "Play again" else "Add back to the queue", handle = null)
                }
            }
        }
    }
    undo?.let { u -> UndoBar(m, u, Modifier.align(Alignment.BottomCenter)) }
    }
    if (confirmClear) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = c.surface,
            title = { Text("Clear all $clearable ${if (clearable == 1) "song" else "songs"}?", style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    "This removes them for everyone in the Jam." + if (j.current != null) " The song that's playing keeps playing." else "",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { confirmClear = false; m.clearQueue() },
                    modifier = Modifier.testTag("jam-clear-confirm"),
                ) { Text("Clear", color = c.danger, style = HopTheme.type.label) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) }
            },
        )
    }
}

/**
 * A row that a clearly sideways swipe takes out ([JamSwipe]): it follows the finger at a damped
 * rate and only goes once the finger has travelled most of the row (or flung it very fast).
 * Vertical scrolls and slight drifts never move it.
 */
@Composable
private fun SwipeToRemove(enabled: Boolean, onRemove: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = HopTheme.colors
    val offset = remember { Animatable(0f) }
    var travel by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val slop = LocalViewConfiguration.current.touchSlop
    val reduced = HopTheme.reducedMotion
    val haptics = rememberHaptics()
    Box(
        modifier
            .onSizeChanged { width = it.width.toFloat() }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var dx = 0f
                    var dy = 0f
                    var claimed = false
                    travel = 0f
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        // The drag handle (reorder), a long press or the list's scroll took it.
                        if (!claimed && ch.isConsumed) return@awaitEachGesture
                        val d = ch.positionChange()
                        tracker.addPosition(ch.uptimeMillis, ch.position)
                        if (!claimed) {
                            dx += d.x
                            dy += d.y
                            when (JamSwipe.claims(dx, dy, slop)) {
                                true -> claimed = true
                                false -> return@awaitEachGesture
                                null -> continue
                            }
                            // Travel counts from here: the claim's own slop doesn't move the row.
                            ch.consume()
                            continue
                        }
                        ch.consume()
                        val was = JamSwipe.past(travel, width)
                        travel += d.x
                        if (JamSwipe.past(travel, width) != was) haptics.tick()
                        scope.launch { offset.snapTo(JamSwipe.shown(travel)) }
                    }
                    if (!claimed) return@awaitEachGesture
                    val v = tracker.calculateVelocity().x
                    val pulled = travel
                    travel = 0f
                    scope.launch {
                        if (JamSwipe.removes(pulled, width, v, density)) {
                            val out = if (pulled < 0) -width else width
                            offset.animateTo(out, if (reduced) tween(0) else tween(160))
                            onRemove()
                            offset.snapTo(0f)
                        } else {
                            offset.animateTo(0f, if (reduced) tween(0) else spring())
                        }
                    }
                }
            },
    ) {
        if (offset.value != 0f) {
            val past = JamSwipe.past(offset.value / JamSwipe.DAMPING, width)
            Box(
                Modifier.matchParentSize().background(if (past) c.danger else c.danger.copy(alpha = 0.35f)).padding(horizontal = 20.dp),
                contentAlignment = if (offset.value < 0) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Icon(HopIcons.Trash, "Remove", tint = Color.White)
            }
        }
        Box(Modifier.graphicsLayer { translationX = offset.value }) { content() }
    }
}

/** "Removed · Undo" over the queue's foot, for [JamManager.UNDO_MS]. */
@Composable
private fun UndoBar(m: JamManager, u: JamUndo, modifier: Modifier) {
    val c = HopTheme.colors
    LaunchedEffect(u) {
        delay(JamManager.UNDO_MS)
        m.undoExpired(u)
    }
    Row(
        modifier
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .fillMaxWidth()
            .background(c.text, RoundedCornerShape(14.dp))
            .padding(start = 16.dp, end = 4.dp)
            .heightIn(min = 48.dp)
            .testTag("jam-undo"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Removed “${u.track.title}”",
            style = HopTheme.type.callout,
            color = c.background,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        androidx.compose.material3.TextButton(onClick = { m.undoRemove() }, modifier = Modifier.testTag("jam-undo-button")) {
            Text("Undo", style = HopTheme.type.label, color = c.accent)
        }
    }
}

/** The playlist being added in the background: "Adding 140 of 320", then what didn't make it. */
@Composable
private fun ImportCard(m: JamManager, im: JamImport) {
    val c = HopTheme.colors
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .background(c.raised, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 10.dp)
            .testTag("jam-import"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!im.finished) {
                ThinSpinner(16.dp, c.accent)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    im.line,
                    style = HopTheme.type.label,
                    color = if (im.error != null) c.danger else c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("jam-import-line"),
                )
                if (!im.finished && im.title.isNotBlank()) {
                    Text("From “${im.title}” · you can keep listening", style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HopIconButton(
                HopIcons.Close,
                if (im.finished) "Dismiss" else "Stop adding",
                { if (im.finished) m.dismissImport() else m.cancelImport() },
                size = 18.dp,
                modifier = Modifier.testTag("jam-import-close"),
            )
        }
        if (!im.finished && im.total > 0) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { im.done.toFloat() / im.total },
                modifier = Modifier.fillMaxWidth().padding(end = 10.dp, top = 2.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = c.accent,
                trackColor = c.hairline,
            )
        }
        im.note?.let { Text(it, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(end = 10.dp, top = 2.dp)) }
        if (im.finished && im.unmatched.isNotEmpty()) {
            Text("Not found on YouTube (${im.unmatched.size}):", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 4.dp))
            Column(Modifier.heightIn(max = 110.dp).verticalScroll(rememberScrollState())) {
                im.unmatched.forEach { u ->
                    Text("${u.title} · ${u.artist}", style = HopTheme.type.caption, color = c.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** [modifier] goes on the drag handle. A long press opens a menu (Play, Remove) when either applies. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(
    t: JamTrack,
    current: Boolean,
    playing: Boolean,
    lifted: Boolean,
    onPlay: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
    playLabel: String? = null,
    showHandle: Boolean = onPlay != null,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    val hasMenu = onPlay != null || onRemove != null
    Box {
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW)
            .background(if (lifted || menu) c.raised else c.background)
            .combinedClickable(
                enabled = hasMenu,
                onClick = { onPlay?.invoke() },
                onLongClick = if (hasMenu) ({ haptics.longPress(); menu = true }) else null,
            )
            .padding(start = 20.dp, end = 4.dp)
            .testTag(if (current) "jam-track-current" else "jam-track"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
            if (current) Icon(if (playing) HopIcons.Note else HopIcons.Pause, null, Modifier.size(16.dp), tint = c.accent)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.title,
                style = HopTheme.type.label.copy(fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium),
                color = if (current) c.accentText else c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(t.artist, if (t.durationMs > 0) clock(t.durationMs) else "").filter(String::isNotBlank).joinToString(" · "),
                style = HopTheme.type.caption,
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Avatar(t.addedBy, 20.dp)
        if (showHandle) {
            Box(modifier.size(44.dp).testTag("jam-drag"), contentAlignment = Alignment.Center) {
                Icon(HopIcons.Grip, "Drag to reorder", Modifier.size(20.dp), tint = c.tertiary)
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
    }
    HopMenu(menu, { menu = false }) {
        onPlay?.let { play -> HopMenuItem(playLabel ?: if (current) "Play from the start" else "Play now", HopIcons.Play) { menu = false; play() } }
        onRemove?.let { rm -> HopMenuItem("Remove", HopIcons.Trash, destructive = true) { menu = false; rm() } }
    }
    }
}

// ---- Add ------------------------------------------------------------------------------------

@Composable
private fun AddSheet(m: JamManager, canControl: Boolean, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val resolver = remember { JamResolver() }
    var text by rememberSaveable { mutableStateOf("") }
    var progress by remember { mutableStateOf<JamProgress?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<JamResolved?>(null) }
    fun go(next: Boolean) {
        val source = JamLinks.parse(text)
        if (source == null) {
            error = "That link isn't one Jam can play"
            return
        }
        // Playlists and albums are added in the background, with progress in the queue.
        if (source is JamSource.YouTubePlaylist || source is JamSource.Spotify && source.kind != "track" || source is JamSource.AppleMusic && source.track == null && "/song/" !in source.url) {
            if (m.import(source, next)) onDismiss()
            return
        }
        working = true
        error = null
        result = null
        progress = null
        scope.launch {
            try {
                val r = resolver.resolve(source, JamLimits.WINDOW) { p -> scope.launch { progress = p } }
                if (r.tracks.isNotEmpty()) m.command(JamCommand.Add(r.tracks.take(JamLimits.WINDOW), next))
                if (r.unmatched.isEmpty() && r.tracks.isNotEmpty()) onDismiss() else result = r
                if (r.tracks.isEmpty()) error = "None of those could be found on YouTube"
            } catch (e: JamResolveException) {
                error = e.message
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                working = false
            }
        }
    }
    HopSheet(onDismiss, tag = "jam-add-sheet") {
        Text("Add to the Jam", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(4.dp))
        Text("Spotify and Apple Music songs are matched to YouTube.", style = HopTheme.type.caption, color = c.secondary)
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                if (text.isEmpty()) Text("Paste a link or search", style = HopTheme.type.body, color = c.tertiary)
                BasicTextField(
                    text,
                    { text = it.take(2_000); error = null },
                    Modifier.fillMaxWidth().testTag("jam-add-field"),
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    singleLine = true,
                    enabled = !working,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) go(false) }),
                )
            }
            if (text.isEmpty()) {
                PillButton("Paste", { clipboard.getText()?.text?.let { text = it.take(2_000) } }, small = true, style = ButtonStyle.Quiet)
            }
        }
        Spacer(Modifier.height(12.dp))
        val p = progress
        when {
            working -> Row(verticalAlignment = Alignment.CenterVertically) {
                ThinSpinner(16.dp, c.accent)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (p != null && p.total > 1) "Matched ${p.matched} of ${p.total}" else "Looking it up…",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    modifier = Modifier.testTag("jam-add-progress"),
                )
            }
            error != null -> Text(error!!, style = HopTheme.type.caption, color = c.danger, modifier = Modifier.testTag("jam-add-error"))
        }
        result?.let { r ->
            if (r.tracks.isNotEmpty()) {
                Text("Added ${r.tracks.size} from “${r.title}”", style = HopTheme.type.label, color = c.text, modifier = Modifier.testTag("jam-add-result"))
            }
            if (r.unmatched.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("Not found on YouTube (${r.unmatched.size}):", style = HopTheme.type.caption, color = c.secondary)
                LazyColumn(Modifier.fillMaxWidth().height((r.unmatched.size.coerceAtMost(5) * 22).dp)) {
                    items(r.unmatched) { u ->
                        Text("${u.title} · ${u.artist}", style = HopTheme.type.caption, color = c.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (result != null) {
            PillButton("Done", onDismiss, Modifier.fillMaxWidth(), style = ButtonStyle.Ink)
        } else {
            Row {
                PillButton("Play next", { go(true) }, Modifier.weight(1f).testTag("jam-add-next"), style = ButtonStyle.Outline, enabled = canControl && !working && text.isNotBlank())
                Spacer(Modifier.width(8.dp))
                PillButton("Add to queue", { go(false) }, Modifier.weight(1f).testTag("jam-add-go"), style = ButtonStyle.Accent, enabled = !working && text.isNotBlank())
            }
        }
    }
}

// ---- Chat -----------------------------------------------------------------------------------

/** The room's chat lines, newest at the bottom, clear of the input row ([inputHeight]). */
@Composable
private fun ChatList(m: JamManager, inputHeight: androidx.compose.ui.unit.Dp) {
    val c = HopTheme.colors
    val lines by m.lines.collectAsStateWithLifecycle()
    LazyColumn(
        Modifier.fillMaxSize().testTag("jam-chat"),
        reverseLayout = true,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp + inputHeight),
    ) {
        if (lines.isEmpty()) {
            item { Text("Say hi. This chat disappears when the Jam ends, unless you save it.", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(vertical = 12.dp)) }
        }
        items(lines.asReversed(), key = { it.id }) { l -> ChatLine(l) }
    }
}

/**
 * The chat's input row, laid over the bottom of the Jam screen. Only this rises with the
 * keyboard (with the newest lines above it while typing, so the talk stays in view); the
 * player, the controls and the queue stay where they are.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatInput(m: JamManager, modifier: Modifier) {
    val c = HopTheme.colors
    val lines by m.lines.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    val haptics = rememberHaptics()
    val typing = WindowInsets.isImeVisible
    fun send() {
        val t = draft.trim()
        if (t.isEmpty() || t.length > JamLimits.CHAT_MAX_CHARS) return
        haptics.send()
        m.say(t)
        draft = ""
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(c.background)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .testTag("jam-chat-input"),
    ) {
        if (typing && lines.isNotEmpty()) {
            Hairline()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("jam-chat-recent")) {
                for (l in lines.takeLast(3)) ChatLine(l)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).background(c.raised, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (draft.isEmpty()) Text("Message the Jam", style = HopTheme.type.body, color = c.tertiary)
                BasicTextField(
                    draft,
                    { draft = it.take(JamLimits.CHAT_MAX_CHARS) },
                    Modifier.fillMaxWidth().testTag("jam-chat-field"),
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
            }
            HopIconButton(HopIcons.Send, "Send", { send() }, enabled = draft.isNotBlank(), tint = c.accent, modifier = Modifier.testTag("jam-chat-send"))
        }
    }
}

@Composable
private fun ChatLine(l: JamChatLine) {
    val c = HopTheme.colors
    if (l.system) {
        // Who did what: a quiet centred line.
        Text(
            l.text,
            style = HopTheme.type.caption,
            color = c.tertiary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("jam-activity"),
        )
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Avatar(l.author, 24.dp)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(if (l.fromMe) "You" else l.author.name, style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold), color = if (l.fromMe) c.accentText else c.secondary)
            Text(l.text, style = HopTheme.type.body, color = c.text)
        }
    }
}

private fun clock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600
    val mm = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, mm, s) else "%d:%02d".format(mm, s)
}
