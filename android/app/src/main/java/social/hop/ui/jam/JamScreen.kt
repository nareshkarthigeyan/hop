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
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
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
import social.hop.data.model.JamTrackInput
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
    val fullscreen by m.fullscreen.collectAsStateWithLifecycle()
    val mode by m.mode.collectAsStateWithLifecycle()
    // Full screen is for a video that's there to watch: it ends with video mode, the song, the player.
    val watchable = inJam && expanded && mode == JamMode.Video && jam?.currentTrack != null
    JamFullscreenRotation(m, eligible = watchable, pip = pip)
    val full = watchable && fullscreen
    // Zen and full screen hide the system bars until they end.
    ZenSystemBars(inJam && expanded && (zen || full) && !pip)
    LaunchedEffect(m) { m.messages.collect { container.toast(it) } }
    // On screen: in step with the room at once when the player is ready (JamPlayback also does it twice a second).
    LaunchedEffect(player?.state?.ready) { JamPlayback.sync() }

    // Back: out of Zen, else down to the mini-player (a drawer's own Back comes first).
    BackHandler(inJam && expanded) { if (m.zen.value) m.zen.value = false else m.expanded.value = false }
    // The full player slides up from the mini-player and back down on BitChord's spring
    // (JamSheetMotion); it stays composed until it is all the way down.
    val motion = rememberJamPlayerMotion()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(inJam && expanded) {
        if (inJam && expanded) {
            shown = true
            motion.open()
        } else if (shown) {
            if (motion.close()) shown = false
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { motion.travel = it.height.toFloat() }) {
        JamRingBanner(Modifier.align(Alignment.TopCenter).statusBarsPadding())
        if (shown) {
            val last = remember { mutableStateOf(jam) }
            if (jam != null) last.value = jam
            last.value?.let { j ->
                Box(Modifier.fillMaxSize().offset { IntOffset(0, motion.held.roundToInt()) }) { JamScreen(m, j, player, motion) }
                // Over everything, the same player (it only moves, so playback never restarts).
                if (full) JamFullscreenHost(m, j, player)
            }
        }
        // Picture-in-picture: the window shows the player and nothing else.
        if (pip && jam != null && player != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(HopTheme.colors.stage)
                    .onGloballyPositioned { player.claim(JamSlot.Pip, it) }
                    .testTag("jam-pip"),
            )
            DisposableEffect(player) { onDispose { player.release(JamSlot.Pip) } }
        }
    }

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

/**
 * Leaving from the player: a host with others listening is asked first (it goes on for them,
 * or ends for everyone); anyone else just goes.
 */
internal fun askToLeave(m: JamManager, j: Jam) {
    if (JamLeave.asks(j)) m.leaveAsk.value = true else m.leave(false)
}

/** When leaving needs a word first. */
internal object JamLeave {
    fun asks(j: Jam): Boolean = j.amHost && j.members.any { it.feed != j.host.feed }
}

/** "Leave the Jam?": a host can hand it over or end it for everyone. */
@Composable
private fun JamLeaveSheet(m: JamManager, j: Jam, onDismiss: () -> Unit) {
    HopSheet(onDismiss, tag = "jam-leave") {
        JamLeaveContent(
            j,
            onLeave = { onDismiss(); m.leave(false) },
            onEndAll = { onDismiss(); m.leave(true) },
            onStay = onDismiss,
        )
    }
}

/** The leave sheet's body (its own function so screenshots can draw it without a sheet window). */
@Composable
internal fun ColumnScope.JamLeaveContent(j: Jam, onLeave: () -> Unit, onEndAll: () -> Unit, onStay: () -> Unit) {
    val c = HopTheme.colors
    val next = j.members.firstOrNull { it.feed != j.host.feed }
    Text("Leave the Jam?", style = HopTheme.type.title, color = c.text)
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            !j.amHost -> "It keeps going for the others. You can join again from the chat."
            next != null -> "It keeps going for the others. ${next.name} will host from here."
            else -> "You're the only one here, so the Jam ends."
        },
        style = HopTheme.type.body,
        color = c.secondary,
    )
    Spacer(Modifier.height(18.dp))
    PillButton(
        if (j.amHost && next == null) "End Jam" else "Leave",
        onLeave,
        Modifier.fillMaxWidth().testTag("jam-leave-yes"),
        style = ButtonStyle.Ink,
    )
    if (j.amHost && next != null) {
        Spacer(Modifier.height(8.dp))
        PillButton("End for everyone", onEndAll, Modifier.fillMaxWidth().testTag("jam-end-all"), style = ButtonStyle.Outline)
    }
    Spacer(Modifier.height(8.dp))
    PillButton("Stay", onStay, Modifier.fillMaxWidth().testTag("jam-leave-stay"), style = ButtonStyle.Quiet)
}

/**
 * The docked mini-player above the bottom bar: the live picture (or the mark), what's playing,
 * play/pause, close. Off the tabs it sits above the keyboard ([aboveKeyboard]), slimmer while
 * the keyboard is up, so a chat's composer never leaves an empty gap where it was. The
 * picture shows only while nothing covers the bar ([showVideo]).
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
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
            val pull = with(LocalDensity.current) { 24.dp.toPx() }
            val miniMode by m.mode.collectAsStateWithLifecycle()
            var miniMenu by remember { mutableStateOf(false) }
            val haptics = rememberHaptics()
            // Long press: video or audio, without opening the player.
            HopMenu(miniMenu, { miniMenu = false }) {
                if (miniMode == JamMode.Video) {
                    HopMenuItem("Switch to audio", HopIcons.Note) { miniMenu = false; haptics.tick(); m.mode.value = JamMode.Music }
                } else {
                    HopMenuItem("Switch to video", HopIcons.Video) { miniMenu = false; haptics.tick(); m.mode.value = JamMode.Video }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onLongClickLabel = if (miniMode == JamMode.Video) "Switch to audio" else "Switch to video",
                        onLongClick = { miniMenu = true },
                    ) { m.expanded.value = true }
                    // Pulled up, it opens the full player (as a tap does).
                    .pointerInput(Unit) {
                        var total = 0f
                        detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total < -pull) m.expanded.value = true }) { change, dy ->
                            change.consume()
                            total += dy
                        }
                    }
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
                            .background(HopTheme.colors.stage)
                            .onGloballyPositioned { p.claim(JamSlot.Mini, it) }
                            .testTag("jam-mini-video"),
                    ) {
                        // Under the picture until its first frame.
                        j.currentTrack?.videoId?.let { rememberJamArt(it) }?.let { art ->
                            androidx.compose.foundation.Image(art, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                        }
                    }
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
                    JamLogo(if (compact) 24.dp else 34.dp, bobbing = j.playing, bpm = rememberJamBpm())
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
internal fun rememberJamArt(videoId: String): androidx.compose.ui.graphics.ImageBitmap? {
    val art by androidx.compose.runtime.produceState(social.hop.jam.JamArt.cached(videoId)?.asImageBitmap(), videoId) {
        if (value == null) value = social.hop.jam.JamArt.load(videoId)?.asImageBitmap()
    }
    return art
}

// ---- The Jam screen -------------------------------------------------------------------------

@Composable
private fun JamScreen(m: JamManager, j: Jam, player: JamPlayer?, motion: JamPlayerMotion) {
    val zen by m.zen.collectAsStateWithLifecycle()
    val mode by m.mode.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(j.playing) {
        while (true) {
            now = System.currentTimeMillis()
            delay(if (j.playing) 250 else 1_000)
        }
    }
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
        if (z) ZenScreen(m, j, player, mode, now, active) else JamFullPlayer(m, j, player, mode, now, active, motion)
    }
}

/**
 * Where the player's picture shows: a black box the player is laid over while [active]
 * (see [JamPlayer.claim]). Under it, [videoId]'s thumbnail, with a small loader while the room
 * plays and the picture hasn't come yet (YouTube takes a few seconds to load; the player stays
 * see-through until its first frame, then fades in over the thumbnail). [overlay]: controls over
 * the picture, carried by the player above its web view ([JamPlayer.overlay]); drawn here
 * when there is no player (before the first song, and in screenshots).
 */
@Composable
internal fun JamVideoArea(
    player: JamPlayer?,
    slot: JamSlot,
    active: Boolean,
    modifier: Modifier,
    videoId: String? = null,
    playing: Boolean = false,
    overlay: (@Composable () -> Unit)? = null,
    /** Where the loader sits (out of the way of [overlay]'s controls). */
    loaderAt: Alignment = Alignment.Center,
    /** Overrides [JamVideoLoader.shows] (screenshots, which have no player). */
    loading: Boolean? = null,
) {
    BoxWithConstraints(
        modifier
            .background(HopTheme.colors.stage)
            .onGloballyPositioned { if (active) player?.claim(slot, it) },
        contentAlignment = Alignment.Center,
    ) {
        if (videoId != null) {
            // The thumbnail as the picture would be: 16:9, letterboxed in a wider or taller slot.
            val w = min(maxWidth, maxHeight * (16f / 9f))
            rememberJamArt(videoId)?.let { art ->
                androidx.compose.foundation.Image(
                    art,
                    null,
                    Modifier.size(w, w * (9f / 16f)).testTag("jam-video-thumb"),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
            }
            if (loading ?: JamVideoLoader.shows(playing, player?.state, videoId)) {
                Box(
                    Modifier
                        .align(loaderAt)
                        .padding(if (loaderAt == Alignment.Center) 0.dp else 20.dp)
                        .size(36.dp)
                        .background(HopTheme.colors.stage.copy(alpha = 0.55f), CircleShape)
                        .testTag("jam-video-loading"),
                    contentAlignment = Alignment.Center,
                ) { ThinSpinner(18.dp, HopTheme.colors.onStage) }
            }
        }
        if (player == null && overlay != null) overlay()
    }
    LaunchedEffect(player, active) { if (!active) player?.release(slot) }
    DisposableEffect(player, slot) { onDispose { player?.release(slot) } }
    if (player != null) {
        val parent = androidx.compose.runtime.rememberCompositionContext()
        val latest = androidx.compose.runtime.rememberUpdatedState(overlay)
        val has = overlay != null
        DisposableEffect(player, slot, has) {
            if (has) {
                player.overlay(slot, parent) {
                    // Its own view: export its test tags too (HopRoot does it for the app's).
                    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
                    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { latest.value?.invoke() }
                }
            }
            onDispose { player.overlay(slot, parent, null) }
        }
    }
}

/** The small loader on a video's thumbnail. */
internal object JamVideoLoader {
    /**
     * While the room plays and a live player hasn't shown [videoId]'s first frame yet. Never
     * once the picture is up, nor without a player (nothing is loading: screenshots, no song yet).
     */
    fun shows(playing: Boolean, state: JamPlayerState?, videoId: String?): Boolean =
        playing && state != null && !videoId.isNullOrEmpty() && !state.showsPicture(videoId)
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
            .background(HopTheme.colors.stage)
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
                    JamVideoArea(
                        player,
                        JamSlot.Zen,
                        active,
                        Modifier.width(w).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).testTag("jam-zen-video"),
                        videoId = track.videoId,
                        playing = j.playing,
                    )
                } else {
                    val side = min(boxW * 0.75f, boxH - below).coerceAtLeast(120.dp)
                    Box(
                        Modifier.size(side).background(HopTheme.colors.onStage.copy(alpha = 0.08f), RoundedCornerShape(side / 5)),
                        contentAlignment = Alignment.Center,
                    ) { JamLogo(side * 0.66f, bobbing = j.playing, bpm = rememberJamBpm()) }
                }
                Spacer(Modifier.height(20.dp))
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        track?.title ?: "Nothing playing",
                        style = HopTheme.type.title,
                        color = HopTheme.colors.onStage,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.testTag("jam-zen-title"),
                    )
                    val sub = track?.artist?.takeIf { it.isNotBlank() } ?: j.title
                    Text(sub, style = HopTheme.type.caption, color = HopTheme.colors.onStage.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                    Transport(m, j, player, now, onDark = true)
                }
            }
        }
        JamModeSwitch(m, Modifier.align(Alignment.TopStart).systemBarsPadding().padding(12.dp), onDark = true)
        HopIconButton(
            HopIcons.Close,
            "Leave Zen mode",
            { m.zen.value = false },
            tint = HopTheme.colors.onStage,
            modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(8.dp).testTag("jam-zen-exit"),
        )
        AnimatedVisibility(
            hint,
            Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 12.dp),
            enter = fadeIn(tween(if (HopTheme.reducedMotion) 0 else 200)),
            exit = fadeOut(tween(if (HopTheme.reducedMotion) 0 else 400)),
        ) {
            Text("Tap around the player to bring everything back", style = HopTheme.type.caption, color = HopTheme.colors.onStage.copy(alpha = 0.5f))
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

internal tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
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
    val ink = if (onDark) HopTheme.colors.onStage else c.text
    val faint = if (onDark) HopTheme.colors.onStage.copy(alpha = 0.55f) else c.tertiary
    val track = j.currentTrack
    val may = j.canControl
    val dur = track?.durationMs?.takeIf { it > 0 } ?: ((player?.state?.duration ?: 0f) * 1000).toLong()
    val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, dur)
    Column {
        SeekBar(pos, dur, enabled = track != null && may, ink = ink, track = if (onDark) HopTheme.colors.onStage.copy(alpha = 0.2f) else c.hairline) { m.command(JamCommand.Seek(it)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(jamClock(pos), style = HopTheme.type.caption, color = faint)
            Text(if (dur > 0) "-" + jamClock((dur - pos).coerceAtLeast(0)) else "", style = HopTheme.type.caption, color = faint)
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
                Icon(if (playsHere) HopIcons.Pause else HopIcons.Play, if (playsHere) "Pause" else "Play", Modifier.size(28.dp), tint = if (onDark) HopTheme.colors.stage else c.background)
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
internal fun SeekBar(positionMs: Long, durationMs: Long, enabled: Boolean, ink: Color, track: Color, onSeek: (Long) -> Unit) {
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
            Box(Modifier.fillMaxWidth().height(3.dp).background(track, CircleShape))
            Box(Modifier.fillMaxWidth(frac).height(3.dp).background(if (enabled) ink else ink.copy(alpha = 0.5f), CircleShape))
        }
    }
}

// ---- People and control ---------------------------------------------------------------------

/**
 * Who's in the Jam and who controls it (the People drawer). The host picks everyone, only the
 * host, or chosen people (a switch per member), and can make someone else host. Everyone else
 * sees the rule.
 */
@Composable
internal fun JamPeoplePane(m: JamManager, j: Jam, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    var makeHost by remember { mutableStateOf<Profile?>(null) }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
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
            return@Column
        }
        JamPeopleTop(m, j) // #130: Invite, and who can join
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
internal fun QueuePane(m: JamManager, j: Jam, onAdd: () -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val rowPx = with(LocalDensity.current) { ROW.toPx() }
    val removing by m.removing.collectAsStateWithLifecycle()
    val import by m.import.collectAsStateWithLifecycle()
    val undo by m.undo.collectAsStateWithLifecycle()
    val container = social.hop.ui.common.LocalAppContainer.current
    val library by container.music.state.collectAsStateWithLifecycle()
    var toPlaylist by remember { mutableStateOf<List<social.hop.jam.Song>?>(null) }
    toPlaylist?.let { songs -> AddToPlaylistSheet(songs) { toPlaylist = null } }
    // Swiped-away tracks hide at once; the host hears after the undo time.
    val queue = remember(j.queue, removing) { j.queue.filter { it.id !in removing } }
    // Up next: the current track (unless the queue finished) and what follows; Played: the rest.
    val current = j.currentTrack?.takeIf { !j.finished && it.id !in removing }
    val upcoming = remember(j.upNext, removing) { j.upNext.filter { it.id !in removing && it.id != j.current } }
    val played = remember(j.played, removing) { j.played.filter { it.id !in removing } }
    var showPlayed by rememberSaveable { mutableStateOf(false) }
    var dragId by remember { mutableStateOf<Int?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    val from = upcoming.indexOfFirst { it.id == dragId }
    val target = if (from < 0) -1 else (from + Math.round(dragDy / rowPx)).coerceIn(0, upcoming.size - 1)
    // One row of either section: swipe or long-press to remove, tap to play (or add back).
    @Composable
    fun Track(t: JamTrack, onTap: (() -> Unit)?, tapLabel: String?, handle: Modifier?, shiftY: Float = 0f, reserveHandle: Boolean = false) {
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
                reserveHandle = reserveHandle && j.canControl,
                onRemove = if (removable) ({ haptics.tick(); m.removeWithUndo(t) }) else null,
                suggested = social.hop.jam.JamKeepGoing.isSuggested(t),
                saved = t.videoId in library.savedIds,
                onSave = { if (container.music.toggleSave(social.hop.jam.Song.of(t))) container.toast("Saved") },
                onAddToPlaylist = { toPlaylist = listOf(social.hop.jam.Song.of(t)) },
            )
        }
    }
    Box(Modifier.fillMaxSize()) {
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(Modifier.fillMaxSize().testTag("jam-queue"), contentPadding = PaddingValues(bottom = 12.dp + nav + if (undo != null) 64.dp else 0.dp)) {
        item(key = "add") {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onAdd).padding(start = 20.dp, end = 4.dp, top = 12.dp, bottom = 12.dp).testTag("jam-add"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp).background(c.accentSoft, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(HopIcons.Plus, null, Modifier.size(20.dp), tint = c.accentText)
                }
                Spacer(Modifier.width(12.dp))
                // Just the title here; what can be added is said in the add sheet.
                Text("Add songs", style = HopTheme.type.label, color = c.text, modifier = Modifier.weight(1f))
            }
        }
        import?.let { im -> item(key = "import") { ImportCard(m, im) } }
        if (queue.isEmpty()) {
            item(key = "empty") {
                Text("The queue is empty. Paste a link to start.", style = HopTheme.type.body, color = c.secondary, modifier = Modifier.padding(20.dp))
            }
        }
        current?.let { t ->
            item(key = t.id) { Track(t, if (j.canControl) ({ m.command(JamCommand.Select(t.id)) }) else null, "Play from the start", handle = null, reserveHandle = true) }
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
                if (j.canControl) ({ m.playNow(t) }) else null,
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
        // #125: what YouTube would play on with, and Keep it going.
        item(key = "suggested") { SuggestedBlock(m, j, queue) }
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
    undo?.let { u -> UndoBar(m, u, Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) }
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
                Icon(HopIcons.Trash, "Remove", tint = HopTheme.colors.onStage)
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
            u.text,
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
    /** No handle, but the room for one, so the row lines up with the ones under it. */
    reserveHandle: Boolean = false,
    /** #125: added by Keep it going: a small spark and "Suggested". */
    suggested: Boolean = false,
    saved: Boolean = false,
    onSave: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    val hasMenu = onPlay != null || onRemove != null || onSave != null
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
            if (current) NowPlayingBars(playing, Modifier.size(16.dp).testTag("jam-now-playing"))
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (suggested) {
                    Icon(HopIcons.Spark, null, Modifier.size(12.dp).testTag("jam-suggested-spark"), tint = c.accent)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    listOfNotNull("Suggested".takeIf { suggested }, social.hop.jam.JamKeepGoing.clean(t.artist), if (t.durationMs > 0) jamClock(t.durationMs) else "")
                        .filter(String::isNotBlank).joinToString(" · "),
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Avatar(t.addedBy, 20.dp)
        if (showHandle) {
            Box(modifier.size(44.dp).testTag("jam-drag"), contentAlignment = Alignment.Center) {
                Icon(HopIcons.Grip, "Drag to reorder", Modifier.size(20.dp), tint = c.tertiary)
            }
        } else {
            Spacer(Modifier.width(if (reserveHandle) 44.dp else 16.dp))
        }
    }
    HopMenu(menu, { menu = false }) {
        onPlay?.let { play -> HopMenuItem(playLabel ?: if (current) "Play from the start" else "Play now", HopIcons.Play) { menu = false; play() } }
        onSave?.let { save -> HopMenuItem(if (saved) "Remove from Saved" else "Save", if (saved) HopIcons.BookmarkFilled else HopIcons.Bookmark) { menu = false; save() } }
        onAddToPlaylist?.let { add -> HopMenuItem("Add to playlist", HopIcons.Plus) { menu = false; add() } }
        onRemove?.let { rm -> HopMenuItem("Remove", HopIcons.Trash, destructive = true) { menu = false; rm() } }
    }
    }
}

/**
 * The queue's now-playing mark: three bars that move while the room plays and rest, low and
 * still, while it's paused. One shape for both, centred in the same box, in the accent colour,
 * so it never jumps sideways or fades when playback starts (the old note glyph swapped in for
 * the pause glyph did both: it was thin, outlined, and drawn left of centre). Still with reduced
 * motion.
 */
@Composable
internal fun NowPlayingBars(playing: Boolean, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val moving = playing && !HopTheme.reducedMotion
    val t = if (moving) {
        val inf = androidx.compose.animation.core.rememberInfiniteTransition(label = "now-playing")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            androidx.compose.animation.core.infiniteRepeatable(tween(1_200, easing = androidx.compose.animation.core.LinearEasing)),
            label = "bars",
        ).value
    } else {
        0f
    }
    androidx.compose.foundation.Canvas(modifier.semantics { contentDescription = if (playing) "Playing" else "Paused" }) {
        val w = size.width
        val h = size.height
        val bar = w * 0.2f
        val gap = (w - bar * 3) / 2
        for (i in 0..2) {
            val f = if (moving) {
                // Each bar on its own phase, between a third and all of the height.
                val s = kotlin.math.sin((t + i * 0.27f) * 2 * Math.PI * (1 + i * 0.5)).toFloat()
                0.35f + 0.65f * (0.5f + 0.5f * s)
            } else {
                floatArrayOf(0.45f, 0.75f, 0.55f)[i]
            }
            val bh = h * f
            drawRoundRect(
                c.accent,
                topLeft = androidx.compose.ui.geometry.Offset(i * (bar + gap), h - bh),
                size = androidx.compose.ui.geometry.Size(bar, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(bar / 2, bar / 2),
            )
        }
    }
}

// ---- Add ------------------------------------------------------------------------------------

/** What the Add sheet's search found: [choices] null while it looks, or [failed] if YouTube couldn't be reached. */
internal data class JamSearch(val query: String, val choices: List<JamTrackInput>? = null, val failed: Boolean = false)

@Composable
internal fun AddSheet(m: JamManager, canControl: Boolean, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val resolver = remember { JamResolver() }
    val container = social.hop.ui.common.LocalAppContainer.current
    val jamNow by m.jam.collectAsStateWithLifecycle()
    val library by container.music.state.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    // #125: what to offer while nothing is typed: YouTube's radio for the song playing, and my library.
    val seed = jamNow?.currentTrack ?: jamNow?.queue?.lastOrNull()
    val queued = remember(jamNow?.queue) { jamNow?.queue.orEmpty().mapTo(HashSet()) { it.videoId } }
    var suggestions by remember { mutableStateOf<List<JamTrackInput>?>(null) }
    LaunchedEffect(seed?.videoId) {
        suggestions = null
        val s = seed ?: return@LaunchedEffect
        suggestions = container.radio.suggest(s.videoId, s.durationMs, queued).orEmpty()
    }
    var page by remember { mutableStateOf<AddPage>(AddPage.Home) }
    var selection by remember { mutableStateOf<Set<String>?>(null) }
    var toPlaylist by remember { mutableStateOf<List<social.hop.jam.Song>?>(null) }
    var typeahead by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(text) {
        typeahead = emptyList()
        val q = text.trim()
        if (q.length < 2 || JamLinks.parse(q) !is JamSource.Search) return@LaunchedEffect
        delay(TYPEAHEAD_WAIT_MS)
        typeahead = container.radio.typeahead(q).filter { !it.equals(q, ignoreCase = true) }
    }
    toPlaylist?.let { songs -> AddToPlaylistSheet(songs) { toPlaylist = null } }
    var progress by remember { mutableStateOf<JamProgress?>(null) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<JamResolved?>(null) }
    var search by remember { mutableStateOf<JamSearch?>(null) }
    var searchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun go(next: Boolean) {
        val source = JamLinks.parse(text)
        if (source == null) {
            error = "That link isn't one Jam can play"
            return
        }
        // Words, not a link: show the top few videos to pick from (a pasted link still adds at once).
        if (source is JamSource.Search) {
            error = null
            searchJob?.cancel()
            search = JamSearch(source.query)
            searchJob = scope.launch {
                val found = runCatching { resolver.choices(source.query) }.getOrNull()
                search = JamSearch(source.query, found.orEmpty(), failed = found == null)
            }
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
        AddSheetContent(
            text = text,
            onText = {
                text = it.take(2_000)
                error = null
                // The results belong to the words they were found for.
                if (search != null && it.trim() != search?.query) {
                    searchJob?.cancel()
                    search = null
                }
            },
            canControl = canControl,
            working = working,
            progress = progress,
            error = error,
            result = result,
            search = search,
            onPaste = { clipboard.getText()?.text?.let { text = it.take(2_000) } },
            onGo = ::go,
            onPick = { track, next ->
                m.command(JamCommand.Add(listOf(track), next))
                onDismiss()
            },
            onDone = onDismiss,
            typeahead = if (search == null) typeahead else emptyList(),
            onTypeahead = { q -> text = q; go(false) },
            onSaveChoice = { t -> container.music.toggleSave(social.hop.jam.Song.of(t)) },
            savedIds = library.savedIds,
            home = {
                JamAddHome(
                    AddHomeData(seed?.title, if (seed == null) emptyList() else suggestions, library, queued, canControl),
                    AddHomeActions(
                        add = { tracks, next -> m.add(tracks, next) },
                        toggleSave = { song -> if (container.music.toggleSave(song)) container.toast("Saved") },
                        addToPlaylist = { songs -> toPlaylist = songs },
                    ),
                    page,
                    { page = it },
                    selection,
                    { selection = it },
                    importRow = { ImportFromLink { p -> page = AddPage.OpenPlaylist(p.id) } },
                )
            },
        )
    }
}

/** The search field waits this long after the last key before asking YouTube Music for completions. */
private const val TYPEAHEAD_WAIT_MS = 250L

/** The Add sheet's body (its own function so screenshots can draw it without a sheet window). */
@Composable
internal fun ColumnScope.AddSheetContent(
    text: String,
    onText: (String) -> Unit,
    canControl: Boolean,
    working: Boolean = false,
    progress: JamProgress? = null,
    error: String? = null,
    result: JamResolved? = null,
    search: JamSearch? = null,
    onPaste: () -> Unit = {},
    onGo: (next: Boolean) -> Unit = {},
    onPick: (JamTrackInput, next: Boolean) -> Unit = { _, _ -> },
    onDone: () -> Unit = {},
    /** #125: YouTube Music's completions for the words typed; a tap searches for one. */
    typeahead: List<String> = emptyList(),
    onTypeahead: (String) -> Unit = {},
    /** #125: the bookmark on a search result. */
    onSaveChoice: ((JamTrackInput) -> Unit)? = null,
    savedIds: Set<String> = emptySet(),
    /** #125: what shows while nothing is typed (suggestions and my library). */
    home: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val c = HopTheme.colors
    // Words rather than a link: the button searches, and the results are the choice.
    val searching = text.isNotBlank() && JamLinks.parse(text) is JamSource.Search
    val showHome = home != null && text.isEmpty() && search == null && result == null && !working
    Text("Add to the Jam", style = HopTheme.type.title, color = c.text)
    // While there are results to pick from (or suggestions), they get the room.
    if (search == null && !showHome) {
        Spacer(Modifier.height(4.dp))
        Text(
            "YouTube, YouTube Music, Spotify, Apple Music, or search. Spotify and Apple Music songs are matched to YouTube.",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.testTag("jam-add-description"),
        )
    }
    Spacer(Modifier.height(14.dp))
    Row(
        Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
            if (text.isEmpty()) Text("Paste a link or search", style = HopTheme.type.body, color = c.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                text,
                onText,
                Modifier.fillMaxWidth().testTag("jam-add-field"),
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                singleLine = true,
                enabled = !working,
                keyboardOptions = KeyboardOptions(imeAction = if (searching) ImeAction.Search else ImeAction.Go),
                keyboardActions = KeyboardActions(
                    onGo = { if (text.isNotBlank()) onGo(false) },
                    onSearch = { if (text.isNotBlank()) onGo(false) },
                ),
            )
        }
        if (text.isEmpty()) {
            PillButton("Paste", onPaste, small = true, style = ButtonStyle.Quiet)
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
        error != null -> Text(error, style = HopTheme.type.caption, color = c.danger, modifier = Modifier.testTag("jam-add-error"))
    }
    if (typeahead.isNotEmpty() && search == null) {
        androidx.compose.foundation.lazy.LazyRow(
            Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("jam-typeahead"),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        ) {
            items(typeahead) { q ->
                Row(
                    Modifier.clip(CircleShape).background(c.raised).clickable(onClickLabel = "Search for $q") { onTypeahead(q) }.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(HopIcons.Search, null, Modifier.size(14.dp), tint = c.secondary)
                    Spacer(Modifier.width(6.dp))
                    Text(q, style = HopTheme.type.label, color = c.text, maxLines = 1)
                }
            }
        }
    }
    if (search != null) SearchChoices(search, canControl, onPick, onSaveChoice, savedIds)
    if (showHome) {
        home!!.invoke(this)
        return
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
    when {
        result != null -> PillButton("Done", onDone, Modifier.fillMaxWidth(), style = ButtonStyle.Ink)
        searching -> PillButton(
            "Search",
            { onGo(false) },
            Modifier.fillMaxWidth().testTag("jam-add-search"),
            style = if (search?.choices?.isNotEmpty() == true) ButtonStyle.Outline else ButtonStyle.Accent,
            enabled = search == null || search.choices != null || search.failed,
            leading = HopIcons.Search,
        )
        else -> Row {
            PillButton("Play next", { onGo(true) }, Modifier.weight(1f).testTag("jam-add-next"), style = ButtonStyle.Outline, enabled = canControl && !working && text.isNotBlank())
            Spacer(Modifier.width(8.dp))
            PillButton("Add to queue", { onGo(false) }, Modifier.weight(1f).testTag("jam-add-go"), style = ButtonStyle.Accent, enabled = !working && text.isNotBlank())
        }
    }
}

/**
 * The top few videos for the words typed: thumbnail, title, channel and length. A tap adds one
 * to the queue; the small button plays it next (with control). Grey rows while it looks, and a
 * line when nothing came back.
 */
@Composable
private fun SearchChoices(
    search: JamSearch,
    canControl: Boolean,
    onPick: (JamTrackInput, next: Boolean) -> Unit,
    onSave: ((JamTrackInput) -> Unit)? = null,
    savedIds: Set<String> = emptySet(),
) {
    val c = HopTheme.colors
    val found = search.choices
    Column(Modifier.fillMaxWidth().testTag("jam-search-results")) {
        when {
            found == null -> repeat(3) { i ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("jam-search-loading"), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(SEARCH_THUMB_W, SEARCH_THUMB_W * 9f / 16f).clip(RoundedCornerShape(8.dp)).background(c.raised))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Box(Modifier.fillMaxWidth(if (i == 1) 0.6f else 0.8f).height(12.dp).clip(CircleShape).background(c.raised))
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.fillMaxWidth(0.4f).height(10.dp).clip(CircleShape).background(c.raised))
                    }
                }
            }
            search.failed -> Text(
                "Couldn't reach YouTube. Check the connection and try again.",
                style = HopTheme.type.caption,
                color = c.danger,
                modifier = Modifier.padding(vertical = 6.dp).testTag("jam-search-failed"),
            )
            found.isEmpty() -> Text(
                "Nothing found for “${search.query}”. Try other words, or paste a link.",
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(vertical = 6.dp).testTag("jam-search-empty"),
            )
            else -> {
                Text("Pick one", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(bottom = 2.dp))
                for ((i, t) in found.withIndex()) SearchChoice(t, canControl, Modifier.testTag("jam-search-result-$i"), onPick, onSave, t.videoId in savedIds)
            }
        }
    }
}

private val SEARCH_THUMB_W = 88.dp

@Composable
private fun SearchChoice(
    t: JamTrackInput,
    canControl: Boolean,
    modifier: Modifier,
    onPick: (JamTrackInput, next: Boolean) -> Unit,
    onSave: ((JamTrackInput) -> Unit)? = null,
    saved: Boolean = false,
) {
    val c = HopTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "Add to the queue") { onPick(t, false) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(SEARCH_THUMB_W, SEARCH_THUMB_W * 9f / 16f).clip(RoundedCornerShape(8.dp)).background(c.raised)) {
            rememberJamArt(t.videoId)?.let { art ->
                androidx.compose.foundation.Image(art, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
            if (t.durationMs > 0) {
                Text(
                    jamClock(t.durationMs),
                    style = HopTheme.type.caption.copy(fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = HopTheme.colors.onStage,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(HopTheme.colors.stage.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = HopTheme.type.label, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (t.artist.isNotBlank()) {
                Text(t.artist, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onSave != null) {
            HopIconButton(
                if (saved) HopIcons.BookmarkFilled else HopIcons.Bookmark,
                if (saved) "Remove from Saved" else "Save",
                { onSave(t) },
                size = 20.dp,
                tint = if (saved) c.accentText else c.secondary,
                modifier = Modifier.testTag("jam-search-save"),
            )
        }
        if (canControl) {
            HopIconButton(HopIcons.SkipNext, "Play next", { onPick(t, true) }, size = 20.dp, tint = c.secondary)
        }
        Box(
            Modifier.padding(start = 2.dp).size(32.dp).clip(CircleShape).background(c.raised),
            contentAlignment = Alignment.Center,
        ) { Icon(HopIcons.Plus, null, Modifier.size(18.dp), tint = c.text) }
    }
}

// ---- Chat -----------------------------------------------------------------------------------

/** The Chat drawer: the lines, and the input under them (it rises with the keyboard). */
@Composable
internal fun JamChatPane(m: JamManager) {
    val density = LocalDensity.current
    var inputHeight by remember { mutableStateOf(0.dp) }
    Box(Modifier.fillMaxSize()) {
        ChatList(m, inputHeight)
        ChatInput(m, Modifier.align(Alignment.BottomCenter).onSizeChanged { with(density) { inputHeight = it.height.toDp() } })
    }
}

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
