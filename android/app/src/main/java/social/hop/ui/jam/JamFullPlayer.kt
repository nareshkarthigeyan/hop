package social.hop.ui.jam

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.min
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl
import social.hop.jam.JamClock
import social.hop.jam.JamManager
import social.hop.jam.JamMode
import social.hop.jam.JamPlayback
import social.hop.jam.JamShuffle
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * The Jam player, in two states that one gesture moves between ([JamSplitMotion]):
 *
 * - Split (the default when it opens, as in 0.8.0): the player in about the top 40%, compact:
 *   the stage or the video, the title with "Add songs" and "…", the progress bar and one
 *   transport row; under it Up next, Chat and People fill the rest, under labelled tabs.
 * - Full: the same pieces grown into place: a big stage or video, a big title, the big
 *   transport row and this phone's volume; Up next, Chat and People shrink to a peek bar (the
 *   tabs and one preview line) at the foot.
 *
 * Swiping the lower area down (or tapping its handle) goes to full; swiping the peek bar up, or
 * tapping a tab, comes back to the split with that tab; swiping the player down from either goes
 * to the mini-player ([JamPlayerMotion], BitChord's release rules). Back steps the same way.
 * Everything is laid out from one fraction, so the transition is one shared move, not a cut.
 * The state is kept for the session ([JamManager.playerFull]); a new Jam opens split.
 *
 * Without control the transport is visibly disabled and does nothing here (a line says why);
 * the volume, the queue and adding still work.
 */
@Composable
internal fun JamFullPlayer(
    m: JamManager,
    j: Jam,
    player: JamPlayer?,
    mode: JamMode,
    now: Long,
    active: Boolean,
    motion: JamPlayerMotion,
    /** Screenshots only: hold the layout at this fraction (0 split, 1 full) instead of the session's. */
    fraction: Float? = null,
) {
    val c = HopTheme.colors
    val density = LocalDensity.current
    val tab by m.peekTab.collectAsStateWithLifecycle()
    val wasFull by m.playerFull.collectAsStateWithLifecycle()
    val split = rememberJamSplitMotion(fraction ?: if (wasFull) 1f else 0f) { m.playerFull.value = it }
    val t = split.t
    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val bpm = rememberJamBpm()
    val lines by m.lines.collectAsStateWithLifecycle()
    // The lower area shows the chat while it is open past the peek bar.
    val chatShown = tab == JamSheet.Chat && t < 0.9f
    DisposableEffect(chatShown) {
        m.chatOpen.value = chatShown
        onDispose { m.chatOpen.value = false }
    }
    // A count on the Chat tab for what others said since it was last shown (it never opens itself).
    val seenLines by m.chatSeen.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(chatShown, lines.size) { if (chatShown) m.chatSeen.value = lines.size }
    val unread = if (chatShown) 0 else lines.drop(seenLines.coerceAtMost(lines.size)).count { !it.system && !it.fromMe }
    val track = j.currentTrack
    val showsVideo = mode == JamMode.Video && track != null
    val fling = with(density) { JamSheetMotion.FLING_VELOCITY.toPx() }
    val pullUp = with(density) { 56.dp.toPx() }
    var columnHeight by remember { mutableFloatStateOf(0f) }
    var columnWidth by remember { mutableFloatStateOf(0f) }
    var headerPx by remember { mutableFloatStateOf(0f) }
    var titlePx by remember { mutableFloatStateOf(0f) }
    var progressPx by remember { mutableFloatStateOf(0f) }
    var transportPx by remember { mutableFloatStateOf(0f) }
    // The block under the stage at this fraction (volume and fixed gaps added) …
    val blockPx = titlePx + progressPx + transportPx + with(density) { (lerp(0.dp, 46.dp, t) + lerp(8.dp, 20.dp, t)).toPx() }
    // … and as it was in the split (it grows with the full player).
    var splitControlsPx by remember { mutableFloatStateOf(0f) }
    if (t < 0.01f && titlePx > 0f) splitControlsPx = blockPx
    val peekPx = with(density) { PEEK_HEIGHT.toPx() }
    // Split: the lower area takes about 60% (less the header's share); full: just the peek bar.
    // The split: a full-width 16:9 picture (the stage gets the same height, so switching modes
    // doesn't move anything), the title, progress and transport; the lower area takes the rest,
    // but never less than [SPLIT_LOWER_MIN] of the screen.
    val splitTop = headerPx + columnWidth * 9f / 16f + (if (splitControlsPx > 0f) splitControlsPx else blockPx)
    val splitPx = maxOf(columnHeight - splitTop, columnHeight * SPLIT_LOWER_MIN, peekPx)
    split.span = (splitPx - peekPx).coerceAtLeast(1f)
    val lowerPx = splitPx + (peekPx - splitPx) * t
    fun selectTab(p: JamSheet) {
        m.peekTab.value = p
        split.to(full = false)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .pointerInput(Unit) { detectTapGestures { } } // nothing under the player takes a touch
            .testTag("jam-screen"),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .onSizeChanged { columnHeight = it.height.toFloat(); columnWidth = it.width.toFloat() },
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // Down: towards the mini-player; up (from full): back to the split.
                    .pointerInput(motion) {
                        val tracker = VelocityTracker()
                        var total = 0f
                        detectVerticalDragGestures(
                            onDragStart = {
                                tracker.resetTracking()
                                total = 0f
                                motion.dragStart()
                            },
                            onDragEnd = {
                                val v = tracker.calculateVelocity().y
                                if (total < -pullUp || (total < 0f && v < -fling)) {
                                    motion.release(0f) {}
                                    split.to(full = false)
                                } else {
                                    motion.release(v) { m.expanded.value = false }
                                }
                            },
                            onDragCancel = { motion.release(0f) {} },
                        ) { change, dy ->
                            change.consume()
                            total += dy
                            tracker.addPosition(change.uptimeMillis, Offset(0f, total))
                            motion.drag(dy)
                        }
                    }
                    .testTag("jam-player"),
            ) {
                Header(m, j, bpm, onPeople = { selectTab(JamSheet.People) }, modifier = Modifier.onSizeChanged { headerPx = it.height.toFloat() })
                // Split (t = 0): compact, the block fills the space above the lower area exactly.
                // Full (t = 1): spacious, the stage grows to about half the room and the groups
                // spread over the whole height with weighted gaps. Every size and gap moves with the
                // same fraction, so the fold is one continuous move both ways.
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val room = maxHeight
                    // The stage slot: 16:9 of the width in the split; in the full player about 48% of
                    // the room there (never less than the video). Video and audio share it, so the
                    // title and controls never move when the mode changes.
                    val fullRoom = with(density) { (columnHeight - headerPx - peekPx).coerceAtLeast(0f).toDp() }
                    val splitSlot = maxWidth * (9f / 16f)
                    val fullSlot = maxOf(splitSlot, minOf(fullRoom * 0.48f, maxWidth * 1.1f))
                    // What the title, progress, controls and volume take, and the least gaps: the
                    // stage gives way first when the room is short (small phones).
                    val restDp = with(density) { blockPx.toDp() }
                    val minGaps = lerp(0.dp, 24.dp, t)
                    val slot = lerp(splitSlot, fullSlot, t).coerceAtMost((room - restDp - minGaps).coerceAtLeast(splitSlot * 0.5f))
                    Column(Modifier.fillMaxSize()) {
                        // Gaps that share the free room in the full player (none is left in the split).
                        val gap = { w: Float -> Modifier.weight(w * t + 0.0001f) }
                        val side = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .align(Alignment.CenterHorizontally)
                            .padding(horizontal = lerp(16.dp, 24.dp, t))
                        Spacer(Modifier.height(lerp(0.dp, 4.dp, t)).then(gap(0.6f)))
                        // The stage: the video in video mode, else the listeners nodding along.
                        BoxWithConstraints(Modifier.fillMaxWidth().height(slot), contentAlignment = Alignment.Center) {
                            // Edge to edge and 16:9 (narrower only if the slot is ever too short).
                            val w = min(min(maxWidth, maxHeight * (16f / 9f)), 720.dp)
                            if (showsVideo) {
                                JamVideoArea(
                                    player,
                                    JamSlot.Screen,
                                    active,
                                    Modifier
                                        // Edge to edge: square corners, in the split, the full player and between.
                                        .size(w, w * (9f / 16f))
                                        .testTag("jam-video"),
                                    videoId = track?.videoId,
                                    playing = j.playing,
                                    overlay = { FullscreenButton { m.fullscreen.value = true } },
                                )
                            } else {
                                JamCrowd(
                                    j.members,
                                    Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = lerp(16.dp, 24.dp, t))
                                        .widthIn(max = 560.dp)
                                        .semantics(mergeDescendants = true) {}
                                        .testTag("jam-stage"),
                                    bobbing = j.playing,
                                    bpm = bpm,
                                )
                            }
                        }
                        Spacer(gap(1f))
                        run {
                            Box(side.onSizeChanged { titlePx = it.height.toFloat() }.padding(top = lerp(4.dp, 0.dp, t))) {
                                TitleRow(m, j, t, onAdd = { adding = true }, menu = menu, onMenu = { menu = it })
                            }
                            Spacer(Modifier.height(lerp(4.dp, 8.dp, t)).then(gap(0.7f)))
                            Box(side.onSizeChanged { progressPx = it.height.toFloat() }) { Progress(m, j, player, now) }
                            Spacer(Modifier.height(lerp(0.dp, 4.dp, t)).then(gap(0.7f)))
                            Column(side.onSizeChanged { transportPx = it.height.toFloat() }) {
                                TransportRow(m, j, t, onQueue = { selectTab(JamSheet.Queue) })
                                if (!j.canControl) {
                                    Text(
                                        JamControl.hint(j),
                                        style = HopTheme.type.caption,
                                        color = c.tertiary,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp).testTag("jam-no-control"),
                                    )
                                }
                            }
                            Spacer(gap(0.7f))
                            // The volume grows in with the full player.
                            Box(
                                side
                                    .height(lerp(0.dp, 46.dp, t))
                                    .clipToBounds()
                                    .graphicsLayer { alpha = ((t - 0.4f) / 0.6f).coerceIn(0f, 1f) },
                                contentAlignment = Alignment.BottomCenter,
                            ) { if (t > 0.01f) VolumeRow() }
                            Spacer(Modifier.height(lerp(4.dp, 8.dp, t)))
                        }
                        Spacer(gap(0.8f))
                    }
                }
            }
            LowerArea(
                m, j, tab, unread, t, split,
                height = with(density) { lowerPx.toDp() },
                onTab = { selectTab(it) },
                onAdd = { adding = true },
            )
        }
    }
    // Back: the split first goes to the full player; then the player goes down (JamOverlay).
    BackHandler(t < 0.5f) { split.to(full = true) }
    if (adding) AddSheet(m, j.canControl) { adding = false }
}

/** The least of the screen the lower area keeps in the split, and its height as a peek bar. */
private const val SPLIT_LOWER_MIN = 0.35f
private val PEEK_HEIGHT = 108.dp

/** Linear between two sizes. */
private fun lerp(a: Dp, b: Dp, t: Float): Dp = a + (b - a) * t

@Composable
private fun Header(m: JamManager, j: Jam, bpm: Int, onPeople: () -> Unit, modifier: Modifier) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        HopIconButton(HopIcons.Chevron, "Minimize", { m.expanded.value = false }, modifier = Modifier.graphicsLayer { rotationZ = 90f }.testTag("jam-minimize"))
        JamLogo(30.dp, bobbing = j.playing, bpm = bpm, modifier = Modifier.testTag("jam-logo"))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(j.title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (j.isPrivate) JamPrivateLock(Modifier.padding(start = 4.dp)) // #130
            }
            Text(
                if (!j.connected) "Finding the new host…" else if (j.amHost) "You're hosting" else "Hosted by ${j.host.name}",
                style = HopTheme.type.caption,
                color = if (j.connected) c.secondary else c.accentText,
                maxLines = 1,
                // The whole name, cut short only at the very end (a clipped line broke at the
                // first space: "Hosted by Round").
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("jam-host-line"),
            )
        }
        // Video or audio, always in reach.
        // On narrow phones the pill keeps to its icons so the Jam's name stays readable.
        // On narrow phones (or with large text) the pill keeps to its icons so the Jam's name
        // stays readable, and the faces give way to Leave (People is a tab below anyway).
        val widthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
        val fontScale = LocalDensity.current.fontScale
        val narrow = widthDp < 400 || widthDp / fontScale < 340
        JamModeSwitch(m, iconsOnly = widthDp < 480 || fontScale > 1.15f)
        Spacer(Modifier.width(2.dp))
        if (!narrow) {
            AvatarStack(
                j.members,
                24.dp,
                max = 3,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClickLabel = "People listening") { onPeople() }
                    .padding(6.dp)
                    .testTag("jam-members"),
            )
        }
        // Leaving, apart from minimizing (the chevron): asks first only when it would leave others.
        HopIconButton(HopIcons.Leave, "Leave the Jam", { askToLeave(m, j) }, modifier = Modifier.testTag("jam-leave-button"))
        Spacer(Modifier.width(4.dp))
    }
}

@Composable
private fun TitleRow(m: JamManager, j: Jam, t: Float, onAdd: () -> Unit, menu: Boolean, onMenu: (Boolean) -> Unit) {
    val c = HopTheme.colors
    val track = j.currentTrack
    val big = HopTheme.type.display.copy(fontSize = 28.sp, lineHeight = 34.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                track?.title ?: "Nothing playing",
                style = androidx.compose.ui.text.lerp(HopTheme.type.headline, big, t),
                color = c.text,
                maxLines = if (t > 0.5f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("jam-now-title"),
            )
            Text(
                track?.let { listOf(it.artist, "added by ${if (it.addedBy.isMe) "you" else it.addedBy.name}").filter(String::isNotBlank).joinToString(" · ") }
                    ?: "Add something to start",
                style = androidx.compose.ui.text.lerp(HopTheme.type.caption, HopTheme.type.body, t),
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        // #125: save the song playing to my library.
        if (track != null) {
            val container = social.hop.ui.common.LocalAppContainer.current
            val library by container.music.state.collectAsStateWithLifecycle()
            val saved = track.videoId in library.savedIds
            RoundButton(
                if (saved) HopIcons.BookmarkFilled else HopIcons.Bookmark,
                if (saved) "Remove from Saved" else "Save",
                { if (container.music.toggleSave(social.hop.jam.Song.of(track))) container.toast("Saved") },
                lerp(34.dp, 40.dp, t),
                Modifier.testTag("jam-save-now"),
            )
            Spacer(Modifier.width(6.dp))
        }
        // Short of room (a small phone, large text): the plus alone, so the title keeps its words.
        val roomDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale
        if (roomDp < 330) {
            AddRound(onAdd, lerp(34.dp, 40.dp, t), Modifier.testTag("jam-add-open"))
        } else {
            AddPill(onAdd, lerp(34.dp, 40.dp, t), Modifier.testTag("jam-add-open"))
        }
        Spacer(Modifier.width(6.dp))
        Box {
            RoundButton(HopIcons.More, "More", { onMenu(true) }, lerp(34.dp, 40.dp, t), Modifier.testTag("jam-more"))
            HopMenu(menu, { onMenu(false) }) {
                HopMenuItem("Zen mode", HopIcons.Fullscreen) { onMenu(false); m.zen.value = true }
                if (j.canControl && j.upNext.any { it.id != j.current }) {
                    HopMenuItem("Clear up next", HopIcons.Trash, destructive = true) { onMenu(false); m.clearQueue() }
                }
                HopMenuItem("Leave the Jam", HopIcons.Leave, destructive = true) { onMenu(false); askToLeave(m, j) }
            }
        }
    }
}

/** "+ Add songs": the one way in to adding, said in words rather than a bare plus. */
@Composable
private fun AddPill(onClick: () -> Unit, height: Dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier
            .height(height)
            .clip(CircleShape)
            .background(c.text)
            .clickable(onClickLabel = "Add songs to the queue", onClick = onClick)
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Plus, null, Modifier.size(18.dp), tint = c.background)
        Spacer(Modifier.width(6.dp))
        Text("Add songs", style = HopTheme.type.label, color = c.background, maxLines = 1)
    }
}

/** "Add songs" as a round plus, where the words don't fit. */
@Composable
private fun AddRound(onClick: () -> Unit, size: Dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(c.text)
            .clickable(onClickLabel = "Add songs to the queue", onClick = onClick)
            .semantics { contentDescription = "Add songs" },
        contentAlignment = Alignment.Center,
    ) { Icon(HopIcons.Plus, null, Modifier.size(20.dp), tint = c.background) }
}

/** A round icon button in Hop's raised grey. */
@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, size: Dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Box(
        modifier.size(size).clip(CircleShape).background(c.raised).clickable(onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(20.dp), tint = c.text) }
}


/** The thin progress bar: elapsed on the left, "-remaining" on the right. Seeking needs control. */
@Composable
private fun Progress(m: JamManager, j: Jam, player: JamPlayer?, now: Long) {
    val c = HopTheme.colors
    val track = j.currentTrack
    val dur = track?.durationMs?.takeIf { it > 0 } ?: ((player?.state?.duration ?: 0f) * 1000).toLong()
    val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, dur)
    val may = track != null && j.canControl && dur > 0
    var dragging by remember { mutableStateOf<Float?>(null) }
    val frac = dragging ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
    val shownPos = dragging?.let { (it * dur).toLong() } ?: pos
    Column {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(22.dp)
                .semantics {
                    contentDescription = "Position"
                    stateDescription = "${jamClock(shownPos)} of ${jamClock(dur)}"
                    if (!may) disabled()
                }
                .testTag("jam-seek"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(may, dur) {
                        if (!may) return@pointerInput
                        detectTapGestures { o -> m.command(JamCommand.Seek(((o.x / w).coerceIn(0f, 1f) * dur).toLong())) }
                    }
                    .pointerInput(may, dur) {
                        if (!may) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragStart = { o -> dragging = (o.x / w).coerceIn(0f, 1f) },
                            onDragEnd = { dragging?.let { m.command(JamCommand.Seek((it * dur).toLong())) }; dragging = null },
                            onDragCancel = { dragging = null },
                        ) { change, dx ->
                            change.consume()
                            dragging = ((dragging ?: frac) + dx / w).coerceIn(0f, 1f)
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                val thick = if (dragging != null) 6.dp else 3.dp
                Box(Modifier.fillMaxWidth().height(thick).background(c.hairline, CircleShape))
                Box(Modifier.fillMaxWidth(frac).height(thick).background(if (may) c.text else c.tertiary, CircleShape))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(jamClock(shownPos), style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.testTag("jam-elapsed"))
            Text(if (dur > 0) "-" + jamClock((dur - shownPos).coerceAtLeast(0)) else "", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.testTag("jam-remaining"))
        }
    }
}

/** Shuffle, previous, play/pause, next, the queue. Without control all but the queue are disabled. */
@Composable
private fun TransportRow(m: JamManager, j: Jam, t: Float, onQueue: () -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val track = j.currentTrack
    val may = j.canControl
    val shuffled = j.shuffle
    var lastShuffle by remember { mutableLongStateOf(0L) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        // Shuffle: lit for everyone while the room is shuffled; tapped again (with control) it
        // puts the old order back.
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (shuffled) c.accentSoft else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            HopIconButton(
                HopIcons.Shuffle,
                if (shuffled) "Shuffle on, turn off" else "Shuffle",
                {
                    val t = android.os.SystemClock.uptimeMillis()
                    if (t - lastShuffle >= JamShuffle.TAP_WINDOW_MS) {
                        lastShuffle = t
                        haptics.tick()
                        m.toggleShuffle()
                    }
                },
                tint = if (shuffled) c.accentText else c.text,
                enabled = may && track != null,
                modifier = Modifier.testTag("jam-shuffle"),
            )
        }
        HopIconButton(HopIcons.SkipPrev, "Previous", { m.command(JamCommand.Prev) }, size = lerp(26.dp, 32.dp, t), enabled = track != null && may, modifier = Modifier.testTag("jam-prev"))
        PlayButton(m, j, lerp(52.dp, 84.dp, t))
        HopIconButton(HopIcons.SkipNext, "Next", { m.command(JamCommand.Next) }, size = lerp(26.dp, 32.dp, t), enabled = track != null && may, modifier = Modifier.testTag("jam-next"))
        HopIconButton(HopIcons.Queue, "Up next", onQueue, modifier = Modifier.testTag("jam-queue-open"))
    }
}

/** The big play/pause: Hop's ink circle, a press that gives a little (BitChord's 0.9, springing back). */
@Composable
private fun PlayButton(m: JamManager, j: Jam, size: Dp) {
    val c = HopTheme.colors
    val held by JamPlayback.held.collectAsStateWithLifecycle()
    // Held back here (a call took the sound): Play plays it again on this phone, control or not.
    val playHere = j.playing && held
    val playsHere = j.playing && !held
    val playable = j.queue.isNotEmpty() && (j.canControl || playHere)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && !HopTheme.reducedMotion) 0.9f else 1f,
        if (HopTheme.reducedMotion) tween(0) else spring(dampingRatio = 0.68f, stiffness = 170f),
        label = "play-press",
    )
    Box(
        Modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(if (playable) c.text else c.text.copy(alpha = 0.3f))
            .clickable(interaction, indication = null, enabled = playable) {
                if (playHere) JamPlayback.playHere() else m.command(if (j.playing) JamCommand.Pause else JamCommand.Play)
            }
            .semantics { if (!playable) disabled() }
            .testTag("jam-play"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (playsHere) HopIcons.Pause else HopIcons.Play, if (playsHere) "Pause" else "Play", Modifier.size(size * 0.44f), tint = c.background)
    }
}

/** This phone's media volume, in step with its volume keys. */
@Composable
private fun VolumeRow() {
    val c = HopTheme.colors
    val v = rememberJamVolume()
    if (!v.adjustable) return
    var dragging by remember { mutableStateOf<Float?>(null) }
    val frac = dragging ?: v.fraction
    Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(HopIcons.SpeakerLow, null, Modifier.size(18.dp), tint = c.tertiary)
        Spacer(Modifier.width(10.dp))
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .height(28.dp)
                .semantics {
                    contentDescription = "Volume on this phone"
                    stateDescription = "${(v.fraction * 100).roundToInt()}%"
                }
                .testTag("jam-volume"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val thumb = with(LocalDensity.current) { 14.dp.toPx() }
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(v) { detectTapGestures { o -> v.set(o.x / w) } }
                    .pointerInput(v) {
                        detectHorizontalDragGestures(
                            onDragStart = { o -> dragging = (o.x / w).coerceIn(0f, 1f).also(v::set) },
                            onDragEnd = { dragging = null },
                            onDragCancel = { dragging = null },
                        ) { change, dx ->
                            change.consume()
                            dragging = ((dragging ?: frac) + dx / w).coerceIn(0f, 1f).also(v::set)
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(3.dp).background(c.hairline, CircleShape))
                Box(Modifier.fillMaxWidth(frac).height(3.dp).background(c.secondary, CircleShape))
                Box(
                    Modifier
                        .offset { IntOffset(((w - thumb) * frac).roundToInt(), 0) }
                        .size(14.dp)
                        .background(c.text, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Icon(HopIcons.Speaker, null, Modifier.size(18.dp), tint = c.tertiary)
    }
}

/**
 * Up next, Chat and People under the player: a surface with a clear top edge and a handle, three
 * labelled tabs (Up next, Chat with an unread count, People with how many), and below them the
 * selected tab itself (split) or one preview line of it (the peek bar, full player). [t] is how
 * far towards the peek bar it is. Dragging the handle or tabs moves it; so does pulling a list
 * down at its top. A tab tap opens it; the handle's tap toggles.
 */
@Composable
private fun LowerArea(
    m: JamManager,
    j: Jam,
    tab: JamSheet,
    unread: Int,
    t: Float,
    split: JamSplitMotion,
    height: Dp,
    onTab: (JamSheet) -> Unit,
    onAdd: () -> Unit,
) {
    val c = HopTheme.colors
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val drag = Modifier.pointerInput(split) {
        val tracker = VelocityTracker()
        var total = 0f
        detectVerticalDragGestures(
            onDragStart = { tracker.resetTracking(); total = 0f; split.dragStart() },
            onDragEnd = { split.release(tracker.calculateVelocity().y) },
            onDragCancel = { split.release(0f) },
        ) { change, dy ->
            change.consume()
            total += dy
            tracker.addPosition(change.uptimeMillis, Offset(0f, total))
            split.drag(dy)
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .height(height)
            .shadow(lerp(2.dp, 8.dp, t), shape, clip = false)
            .background(c.background, shape)
            .border(1.dp, c.hairline, shape)
            .clip(shape)
            .testTag("jam-lower"),
    ) {
        Column(drag.testTag("jam-peek")) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(18.dp)
                    .clickable(onClickLabel = if (t < 0.5f) "Show the full player" else "Show Up next and Chat") { split.to(full = t < 0.5f) }
                    .testTag("jam-lower-handle"),
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(width = 36.dp, height = 4.dp).background(c.tertiary.copy(alpha = 0.5f), CircleShape)) }
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val removing by m.removing.collectAsStateWithLifecycle()
                val upNext = j.upNext.count { it.id != j.current && it.id !in removing }
                // A small phone with large text: the tabs keep their words and counts, not their icons.
                val tabIcons = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale >= 330
                for ((p, label, icon) in listOf(
                    Triple(JamSheet.Queue, if (upNext > 0) "Up next $upNext" else "Up next", HopIcons.Queue),
                    Triple(JamSheet.Chat, "Chat", HopIcons.Messages),
                    Triple(JamSheet.People, "People ${j.members.size}", HopIcons.People),
                )) {
                    val on = p == tab
                    Row(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (on) c.raised else Color.Transparent)
                            .clickable(onClickLabel = "Open $label") { onTab(p) }
                            .semantics { selected = on }
                            .testTag("jam-peek-${p.name.lowercase()}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (tabIcons) {
                            Icon(icon, null, Modifier.size(19.dp), tint = if (on) c.text else c.secondary)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            label,
                            style = HopTheme.type.label,
                            color = if (on) c.text else c.secondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (p == JamSheet.Chat && unread > 0) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).background(c.accent, CircleShape).padding(horizontal = 5.dp).testTag("jam-chat-unread"),
                                contentAlignment = Alignment.Center,
                            ) { Text(if (unread > 9) "9+" else "$unread", style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold), color = c.onAccent) }
                        }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // The tab itself, fading out as it folds into the peek bar.
            if (t < 0.98f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = (1f - t * 1.6f).coerceIn(0f, 1f) }
                        .nestedScroll(split.nested),
                ) {
                    when (tab) {
                        JamSheet.Queue -> QueuePane(m, j, onAdd = onAdd)
                        JamSheet.Chat -> JamChatPane(m)
                        JamSheet.People -> JamPeoplePane(m, j) { split.to(full = true) }
                    }
                }
            }
            if (t > 0.02f) {
                Box(Modifier.fillMaxWidth().graphicsLayer { alpha = ((t - 0.5f) / 0.5f).coerceIn(0f, 1f) }) {
                    PeekPreview(m, j, tab) { onTab(tab) }
                }
            }
        }
    }
}

/** The peek bar's one line: the next song, or the latest message with its sender, or who's here. */
@Composable
private fun PeekPreview(m: JamManager, j: Jam, tab: JamSheet, onOpen: () -> Unit) {
    val removing by m.removing.collectAsStateWithLifecycle()
    val lines by m.lines.collectAsStateWithLifecycle()
    Row(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clickable(onClickLabel = "Open", onClick = onOpen)
            .padding(horizontal = 20.dp)
            .testTag("jam-peek-preview"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        when (tab) {
            JamSheet.Queue -> {
                val next = j.upNext.firstOrNull { it.id != j.current && it.id !in removing }
                PeekLine(if (next != null) "Next: ${next.title}" else "Nothing up next. Add songs")
            }
            JamSheet.Chat -> {
                val last = lines.lastOrNull { !it.system }
                if (last == null) {
                    PeekLine("No messages yet. Say hi")
                } else {
                    social.hop.ui.avatar.Avatar(last.author, 18.dp)
                    Spacer(Modifier.width(6.dp))
                    PeekLine("${if (last.fromMe) "You" else last.author.name}: ${last.text}")
                }
            }
            JamSheet.People -> {
                val names = j.members.map { if (it.isMe) "You" else it.name }
                PeekLine(
                    when (names.size) {
                        0, 1 -> "Just you so far"
                        2, 3 -> names.joinToString(", ")
                        else -> "${names.take(2).joinToString(", ")} and ${names.size - 2} more"
                    },
                )
            }
        }
    }
}

@Composable
private fun PeekLine(text: String) {
    Text(text, style = HopTheme.type.caption, color = HopTheme.colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

internal fun jamClock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600
    val mm = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, mm, s) else "%d:%02d".format(mm, s)
}
