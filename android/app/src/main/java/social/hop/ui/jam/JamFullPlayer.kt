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
 * The full player. The picture (the video, or in music mode the video's thumbnail as artwork)
 * large at the top; the title and artist large under it, bottom-left, with Add and "…" beside
 * them; a thin progress bar (elapsed, and what's left); one transport row (shuffle, previous,
 * play/pause, next, the queue); this phone's media volume. Up next, Chat and People sit
 * collapsed in a peek bar at the foot (three tabs and a preview line); a tab, or a swipe up,
 * pulls that one up as a drawer ([JamDrawer]) to about 60% of the screen, and up again to full.
 *
 * Swiped down a drawer goes back a step (full, half, the peek bar); swiped down, the player goes
 * to the mini-player ([JamPlayerMotion], BitChord's release rules). Back does the same. The
 * drawers' state is kept for the session ([JamManager.openPanel]); a new Jam starts collapsed.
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
) {
    val c = HopTheme.colors
    val density = LocalDensity.current
    val sheet by m.openPanel.collectAsStateWithLifecycle()
    val full by m.panelFull.collectAsStateWithLifecycle()
    val tab by m.peekTab.collectAsStateWithLifecycle()
    fun open(p: JamSheet?) {
        if (p != null) m.peekTab.value = p
        if (p == null) m.panelFull.value = false
        m.openPanel.value = p
    }
    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val bpm = rememberJamBpm()
    val lines by m.lines.collectAsStateWithLifecycle()
    DisposableEffect(sheet) {
        m.chatOpen.value = sheet == JamSheet.Chat
        onDispose { m.chatOpen.value = false }
    }
    // A dot on the Chat tab for what others said since it was last open (it never opens itself).
    val seenLines by m.chatSeen.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(sheet, lines.size) { if (sheet == JamSheet.Chat) m.chatSeen.value = lines.size }
    val unread = lines.drop(seenLines.coerceAtMost(lines.size)).count { !it.system && !it.fromMe }
    // How high the drawers may reach: under the video (a picture laid over the app can't be
    // covered), else under the header. Measured within the player, so its slide doesn't count.
    var rootCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var rootHeight by remember { mutableFloatStateOf(0f) }
    var headerBottom by remember { mutableFloatStateOf(0f) }
    var videoBottom by remember { mutableFloatStateOf(0f) }
    val track = j.currentTrack
    val showsVideo = mode == JamMode.Video && track != null
    val sheetTop = with(density) {
        val want = if (showsVideo && videoBottom > 0f) videoBottom else headerBottom
        // Never so low that the drawer has no room.
        (if (rootHeight > 0f) want.coerceIn(0f, rootHeight * 0.6f) else 0f).toDp()
    }
    // Half open: about 60% of the screen, or all the room there is under the video.
    val halfHeight = with(density) { (rootHeight * 0.6f).toDp() }
    val fling = with(density) { JamSheetMotion.FLING_VELOCITY.toPx() }
    val pullUp = with(density) { 56.dp.toPx() }

    Box(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .pointerInput(Unit) { detectTapGestures { } } // nothing under the player takes a touch
            .onGloballyPositioned { rootCoords = it; rootHeight = it.size.height.toFloat() }
            .testTag("jam-screen"),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                // Down: towards the mini-player; up: Up next.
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
                                open(m.peekTab.value)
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
            Header(m, j, bpm, onPeople = { open(JamSheet.People) }, modifier = Modifier.onGloballyPositioned { c ->
                rootCoords?.takeIf { it.isAttached }?.let { headerBottom = it.localBoundingBoxOf(c).bottom }
            })
            // The stage: the video in video mode, else the listeners nodding along.
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                contentAlignment = if (showsVideo) Alignment.TopCenter else Alignment.Center,
            ) {
                if (showsVideo) {
                    JamVideoArea(
                        player,
                        JamSlot.Screen,
                        active,
                        Modifier
                            .widthIn(max = 720.dp)
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(14.dp))
                            .onGloballyPositioned { c -> rootCoords?.takeIf { it.isAttached }?.let { videoBottom = it.localBoundingBoxOf(c).bottom } }
                            .testTag("jam-video"),
                    )
                } else {
                    ListenersStage(j, bpm)
                }
            }
            Column(Modifier.widthIn(max = 640.dp).align(Alignment.CenterHorizontally).padding(horizontal = 24.dp)) {
                TitleRow(m, j, onAdd = { adding = true }, menu = menu, onMenu = { menu = it }, onSheet = { open(it) })
                Spacer(Modifier.height(14.dp))
                Progress(m, j, player, now)
                Spacer(Modifier.height(6.dp))
                TransportRow(m, j, onQueue = { open(JamSheet.Queue) })
                if (!j.canControl) {
                    Text(
                        JamControl.hint(j),
                        style = HopTheme.type.caption,
                        color = c.tertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp).testTag("jam-no-control"),
                    )
                }
                Spacer(Modifier.height(10.dp))
                VolumeRow()
            }
            PeekBar(m, j, tab, unread, onSelect = { m.peekTab.value = it }, onOpen = { open(it) })
        }

        val drawer: @Composable (String, String, @Composable androidx.compose.foundation.layout.RowScope.() -> Unit, @Composable () -> Unit) -> Unit =
            { title, tag, actions, body ->
                JamDrawer(
                    title,
                    onDismiss = { open(null) },
                    top = sheetTop,
                    halfHeight = halfHeight,
                    full = full,
                    onFullChange = { m.panelFull.value = it },
                    tag = tag,
                    actions = actions,
                ) { body() }
            }
        when (sheet) {
            JamSheet.Queue -> drawer("Up next", "jam-queue-sheet", { QueueActions(m, j) }) {
                Box(Modifier.fillMaxSize()) { QueuePane(m, j, onAdd = { adding = true }) }
            }
            JamSheet.Chat -> drawer("Chat", "jam-chat-sheet", {}) { JamChatPane(m) }
            JamSheet.People -> drawer("People listening · ${j.members.size}", "jam-people", {}) {
                Box(Modifier.navigationBarsPadding()) { JamPeoplePane(m, j) { open(null) } }
            }
            null -> Unit
        }
    }
    // Back: a full drawer to half, a drawer away; then the player goes down (JamOverlay).
    BackHandler(sheet != null) { if (full) m.panelFull.value = false else open(null) }
    if (adding) AddSheet(m, j.canControl) { adding = false }
}

@Composable
private fun Header(m: JamManager, j: Jam, bpm: Int, onPeople: () -> Unit, modifier: Modifier) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        HopIconButton(HopIcons.Chevron, "Minimize", { m.expanded.value = false }, modifier = Modifier.graphicsLayer { rotationZ = 90f }.testTag("jam-minimize"))
        JamLogo(30.dp, bobbing = j.playing, bpm = bpm, modifier = Modifier.testTag("jam-logo"))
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
            24.dp,
            max = 3,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClickLabel = "People listening") { onPeople() }
                .padding(6.dp)
                .testTag("jam-members"),
        )
        Spacer(Modifier.width(8.dp))
    }
}

/**
 * Music mode's hero: the Jam mark's bobbing heads, made big, nodding at the song's tempo. With
 * company, the heads are the listeners: up to [STAGE_MAX] of their avatars, each wearing
 * headphones whose cords meet at Hop's persimmon dot, then "+N". Alone, it is the mark itself.
 * Still while paused and with reduced motion. No thumbnails here.
 */
@Composable
private fun ListenersStage(j: Jam, bpm: Int) {
    val c = HopTheme.colors
    if (j.members.size < 2) {
        BoxWithConstraints(Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f).testTag("jam-stage"), contentAlignment = Alignment.Center) {
            JamLogo(min(maxWidth, maxHeight) * 0.86f, bobbing = j.playing, bpm = bpm)
        }
        return
    }
    val shown = j.members.take(STAGE_MAX)
    val extra = j.members.size - shown.size
    val n = shown.size + if (extra > 0) 1 else 0
    val moving = j.playing && !HopTheme.reducedMotion
    val phase = if (moving) {
        rememberInfiniteTransition(label = "stage-bob").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(120_000 / bpm.coerceIn(40, 200), easing = LinearEasing)),
            label = "stage-beat",
        )
    } else {
        null
    }
    BoxWithConstraints(
        Modifier.widthIn(max = 520.dp).fillMaxWidth().aspectRatio(1.15f).semantics(mergeDescendants = true) {
            contentDescription = "${j.members.size} listening"
        }.testTag("jam-stage"),
    ) {
        val density = LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        // Avatars as big as fit, a quarter of one apart.
        val size = (w / (n + (n - 1) * 0.25f + 0.6f)).coerceAtMost(h * 0.42f).coerceAtMost(with(density) { 112.dp.toPx() })
        val gap = size * 0.25f
        val start = (w - (n * size + (n - 1) * gap)) / 2f
        val cy = h * 0.64f
        val bob = size * 0.07f
        fun nod(i: Int): Float {
            val p = phase?.value ?: return 0f
            // One after the other, like the mark's two friends.
            return -abs(sin(((p + i * 0.25f / 1f) * 2 * PI).toFloat())) * bob
        }
        fun cx(i: Int) = start + size / 2f + i * (size + gap)
        val ink = c.text
        val dot = c.accent
        // The cords: from each listener's headphones up to the dot.
        Canvas(Modifier.fillMaxSize()) {
            val junction = Offset(w / 2f, h * 0.14f)
            val stroke = Stroke(size * 0.045f, cap = StrokeCap.Round)
            for (i in 0 until n) {
                val top = Offset(cx(i), cy - size / 2f - size * 0.08f + nod(i))
                val path = Path().apply {
                    moveTo(top.x, top.y)
                    quadraticTo(top.x, junction.y + (top.y - junction.y) * 0.25f, junction.x, junction.y)
                }
                drawPath(path, ink.copy(alpha = 0.55f), style = stroke)
            }
            drawCircle(dot, size * 0.16f, junction)
        }
        for (i in 0 until n) {
            val sizeDp = with(density) { size.toDp() }
            Box(
                Modifier
                    .offset { IntOffset((cx(i) - size / 2f).roundToInt(), (cy - size / 2f).roundToInt()) }
                    .graphicsLayer { translationY = nod(i) }
                    .size(sizeDp),
                contentAlignment = Alignment.Center,
            ) {
                if (i < shown.size) {
                    social.hop.ui.avatar.Avatar(shown[i], sizeDp)
                } else {
                    Box(Modifier.fillMaxSize().background(c.raised, CircleShape), contentAlignment = Alignment.Center) {
                        Text("+$extra", style = HopTheme.type.title, color = c.secondary)
                    }
                }
                // Headphones: a band over the head and a cup on each ear.
                Canvas(Modifier.fillMaxSize()) {
                    val s = this.size.minDimension
                    val band = s * 0.07f
                    drawArc(
                        ink, 200f, 140f, false,
                        topLeft = Offset(-s * 0.06f, -s * 0.1f),
                        size = Size(s * 1.12f, s * 1.0f),
                        style = Stroke(band, cap = StrokeCap.Round),
                    )
                    val cupW = s * 0.16f
                    val cupH = s * 0.3f
                    for (x in listOf(-s * 0.07f, s * 1.07f - cupW)) {
                        drawRoundRect(ink, Offset(x, s * 0.36f), Size(cupW, cupH), CornerRadius(cupW / 2f, cupW / 2f))
                    }
                }
            }
        }
    }
}

private const val STAGE_MAX = 5

@Composable
private fun TitleRow(m: JamManager, j: Jam, onAdd: () -> Unit, menu: Boolean, onMenu: (Boolean) -> Unit, onSheet: (JamSheet) -> Unit) {
    val c = HopTheme.colors
    val track = j.currentTrack
    val mode by m.mode.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                track?.title ?: "Nothing playing",
                style = HopTheme.type.display.copy(fontSize = HopTheme.type.title.fontSize * 1.15f, lineHeight = HopTheme.type.title.lineHeight * 1.15f),
                color = c.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("jam-now-title"),
            )
            Text(
                track?.let { listOf(it.artist, "added by ${if (it.addedBy.isMe) "you" else it.addedBy.name}").filter(String::isNotBlank).joinToString(" · ") }
                    ?: "Add something to start",
                style = HopTheme.type.body,
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        AddPill(onAdd, Modifier.testTag("jam-add-open"))
        Spacer(Modifier.width(8.dp))
        Box {
            RoundButton(HopIcons.More, "More", { onMenu(true) }, Modifier.testTag("jam-more"))
            HopMenu(menu, { onMenu(false) }) {
                if (mode == JamMode.Video) {
                    HopMenuItem("Music only", HopIcons.Note) { onMenu(false); m.mode.value = JamMode.Music }
                } else {
                    HopMenuItem("Show the video", HopIcons.Video) { onMenu(false); m.mode.value = JamMode.Video }
                }
                HopMenuItem("Zen mode", HopIcons.Fullscreen) { onMenu(false); m.zen.value = true }
                HopMenuItem("Leave the Jam", HopIcons.Leave, destructive = true) { onMenu(false); m.leaveAsk.value = true }
            }
        }
    }
}

/** "+ Add songs": the one way in to adding, said in words rather than a bare plus. */
@Composable
private fun AddPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier
            .height(40.dp)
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

/** A round icon button in Hop's raised grey. */
@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Box(
        modifier.size(40.dp).clip(CircleShape).background(c.raised).clickable(onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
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
private fun TransportRow(m: JamManager, j: Jam, onQueue: () -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val track = j.currentTrack
    val may = j.canControl
    val shuffled by m.shuffled.collectAsStateWithLifecycle()
    var lastShuffle by remember { mutableLongStateOf(0L) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        // Shuffle: on while I hold Up next shuffled; tapped again it puts the old order back.
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (shuffled && may) c.accentSoft else Color.Transparent),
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
        HopIconButton(HopIcons.SkipPrev, "Previous", { m.command(JamCommand.Prev) }, size = 30.dp, enabled = track != null && may, modifier = Modifier.testTag("jam-prev"))
        PlayButton(m, j)
        HopIconButton(HopIcons.SkipNext, "Next", { m.command(JamCommand.Next) }, size = 30.dp, enabled = track != null && may, modifier = Modifier.testTag("jam-next"))
        HopIconButton(HopIcons.Queue, "Up next", onQueue, modifier = Modifier.testTag("jam-queue-open"))
    }
}

/** The big play/pause: Hop's ink circle, a press that gives a little (BitChord's 0.9, springing back). */
@Composable
private fun PlayButton(m: JamManager, j: Jam) {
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
            .size(68.dp)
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
        Icon(if (playsHere) HopIcons.Pause else HopIcons.Play, if (playsHere) "Pause" else "Play", Modifier.size(30.dp), tint = c.background)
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
 * The collapsed drawers at the player's foot: three tabs (Up next, Chat, People with a count; a
 * dot on Chat for new messages) and one preview line for the selected tab: the next song, or
 * the latest message with its sender's avatar, or who's listening. A tab tapped again, the
 * preview, or a swipe up (on the player) opens it.
 */
@Composable
private fun PeekBar(m: JamManager, j: Jam, tab: JamSheet, unread: Int, onSelect: (JamSheet) -> Unit, onOpen: (JamSheet) -> Unit) {
    val c = HopTheme.colors
    val removing by m.removing.collectAsStateWithLifecycle()
    val lines by m.lines.collectAsStateWithLifecycle()
    Column(
        Modifier
            .fillMaxWidth()
            .shadow(6.dp, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), clip = false)
            .background(c.raised, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .border(1.dp, c.hairline, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .padding(horizontal = 12.dp)
            .padding(top = 8.dp, bottom = 6.dp)
            .testTag("jam-peek"),
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp).background(c.tertiary.copy(alpha = 0.5f), CircleShape))
        Row(Modifier.fillMaxWidth().height(56.dp).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((p, label, icon) in listOf(
                Triple(JamSheet.Queue, "Up next", HopIcons.Queue),
                Triple(JamSheet.Chat, "Chat", HopIcons.Messages),
                Triple(JamSheet.People, "People ${j.members.size}", HopIcons.People),
            )) {
                val on = p == tab
                Row(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (on) c.background else Color.Transparent)
                        .clickable(onClickLabel = "Open $label") { onSelect(p); onOpen(p) }
                        .semantics { selected = on }
                        .testTag("jam-peek-${p.name.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, Modifier.size(20.dp), tint = if (on) c.text else c.secondary)
                    Spacer(Modifier.width(6.dp))
                    Text(label, style = HopTheme.type.label, color = if (on) c.text else c.secondary, maxLines = 1)
                    if (p == JamSheet.Chat && unread > 0) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).background(c.accent, CircleShape).padding(horizontal = 5.dp).testTag("jam-chat-unread"),
                            contentAlignment = Alignment.Center,
                        ) { Text(if (unread > 9) "9+" else "$unread", style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold), color = Color.White) }
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = "Open") { onOpen(tab) }
                .padding(horizontal = 8.dp)
                .testTag("jam-peek-preview"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            when (tab) {
                JamSheet.Queue -> {
                    val next = j.upNext.firstOrNull { it.id != j.current && it.id !in removing }
                    PeekLine(if (next != null) "Next: ${next.title}" else "Nothing up next. Add something")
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
}

@Composable
private fun PeekLine(text: String) {
    Text(text, style = HopTheme.type.caption, color = HopTheme.colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Up next's title-row actions: Clear (with undo), for people with control. */
@Composable
private fun QueueActions(m: JamManager, j: Jam) {
    if (!j.canControl) return
    var menu by remember { mutableStateOf(false) }
    Box {
        HopIconButton(HopIcons.More, "Queue options", { menu = true }, modifier = Modifier.testTag("jam-queue-menu"))
        HopMenu(menu, { menu = false }) {
            HopMenuItem("Clear queue", HopIcons.Trash, destructive = true) {
                menu = false
                m.clearQueue()
            }
        }
    }
}

internal fun jamClock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600
    val mm = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, mm, s) else "%d:%02d".format(mm, s)
}
