package social.hop.ui.jam

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import social.hop.data.model.JamLimits
import social.hop.data.model.JamTrack
import social.hop.jam.JamClock
import social.hop.jam.JamLinks
import social.hop.jam.JamManager
import social.hop.jam.JamMode
import social.hop.jam.JamProgress
import social.hop.jam.JamResolveException
import social.hop.jam.JamResolved
import social.hop.jam.JamResolver
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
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
    val view = LocalView.current
    val inJam = jam != null
    val player = remember(inJam, view) { if (inJam) JamPlayer(view) else null }
    DisposableEffect(player) {
        player?.attach()
        onDispose { player?.detach() }
    }
    LaunchedEffect(m) { m.messages.collect { container.toast(it) } }
    // Keep the player on the shared timeline: on every change, and twice a second.
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        while (true) {
            p.sync(m.jam.value, System.currentTimeMillis(), m::command) { container.toast(it) }
            delay(500)
        }
    }
    LaunchedEffect(player, jam?.rev, jam?.current, jam?.playing) {
        player?.sync(m.jam.value, System.currentTimeMillis(), m::command) { container.toast(it) }
    }
    LaunchedEffect(player?.state?.ready) {
        player?.sync(m.jam.value, System.currentTimeMillis(), m::command) { container.toast(it) }
    }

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
    }
    if (!(inJam && expanded)) LaunchedEffect(Unit) { player?.park() }
    BackHandler(inJam && expanded) { m.expanded.value = false }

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

/** The docked mini-player above the bottom bar: the mark, what's playing, play/pause, close. */
@Composable
fun JamMiniBar(padNavigationBar: Boolean = false) {
    val c = HopTheme.colors
    val m = LocalAppContainer.current.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val expanded by m.expanded.collectAsStateWithLifecycle()
    AnimatedVisibility(jam != null && !expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val last = remember { mutableStateOf(jam) }
        if (jam != null) last.value = jam
        val j = last.value ?: return@AnimatedVisibility
        Column(Modifier.fillMaxWidth().background(c.surface).then(if (padNavigationBar) Modifier.navigationBarsPadding() else Modifier)) {
            Hairline()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { m.expanded.value = true }
                    .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                    .testTag("jam-mini"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JamLogo(34.dp, bobbing = j.playing)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        j.currentTrack?.title ?: j.title,
                        style = HopTheme.type.label,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (!j.connected) "Reconnecting…" else "${j.title} · ${j.members.size} in",
                        style = HopTheme.type.caption,
                        color = if (j.connected) c.secondary else c.accentText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HopIconButton(
                    if (j.playing) HopIcons.Pause else HopIcons.Play,
                    if (j.playing) "Pause" else "Play",
                    { m.command(if (j.playing) JamCommand.Pause else JamCommand.Play) },
                    enabled = j.queue.isNotEmpty(),
                    modifier = Modifier.testTag("jam-mini-play"),
                )
                HopIconButton(HopIcons.Close, "Leave the Jam", { m.leaveAsk.value = true }, size = 18.dp, modifier = Modifier.testTag("jam-mini-close"))
            }
        }
    }
}

// ---- The Jam screen -------------------------------------------------------------------------

@Composable
private fun JamScreen(m: JamManager, j: Jam, player: JamPlayer?) {
    val c = HopTheme.colors
    val mode by m.mode.collectAsStateWithLifecycle()
    var tab by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(j.playing) {
        while (true) {
            now = System.currentTimeMillis()
            delay(if (j.playing) 250 else 1_000)
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .pointerInput(Unit) { detectTapGestures { } } // nothing under the screen takes a touch
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("jam-screen"),
    ) {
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
            AvatarStack(j.members, 26.dp, max = 4, modifier = Modifier.testTag("jam-members"))
            HopIconButton(HopIcons.Close, "Leave the Jam", { m.leaveAsk.value = true }, modifier = Modifier.testTag("jam-leave"))
        }
        // Video or Music
        val track = j.currentTrack
        if (mode == JamMode.Video && track != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black)
                    .onGloballyPositioned { player?.place(it) }
                    .testTag("jam-video"),
            )
            DisposableEffect(player) { onDispose { player?.park() } }
        } else {
            LaunchedEffect(player, mode, track?.id) { player?.park() }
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
            val dur = track?.durationMs?.takeIf { it > 0 } ?: ((player?.state?.duration ?: 0f) * 1000).toLong()
            val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, dur)
            SeekBar(pos, dur, enabled = track != null) { m.command(JamCommand.Seek(it)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(clock(pos), style = HopTheme.type.caption, color = c.tertiary)
                Text(if (dur > 0) clock(dur) else "", style = HopTheme.type.caption, color = c.tertiary)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                HopIconButton(HopIcons.SkipPrev, "Previous", { m.command(JamCommand.Prev) }, size = 26.dp, enabled = track != null, modifier = Modifier.testTag("jam-prev"))
                Spacer(Modifier.width(20.dp))
                Box(
                    Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(c.text)
                        .clickable(enabled = j.queue.isNotEmpty()) { m.command(if (j.playing) JamCommand.Pause else JamCommand.Play) }
                        .testTag("jam-play"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (j.playing) HopIcons.Pause else HopIcons.Play, if (j.playing) "Pause" else "Play", Modifier.size(28.dp), tint = c.background)
                }
                Spacer(Modifier.width(20.dp))
                HopIconButton(HopIcons.SkipNext, "Next", { m.command(JamCommand.Next) }, size = 26.dp, enabled = track != null, modifier = Modifier.testTag("jam-next"))
            }
        }
        HopTabs(listOf("Up next · ${j.queue.size}", "Chat"), tab, { tab = it }, tags = listOf("jam-tab-queue", "jam-tab-chat"))
        Box(Modifier.weight(1f)) {
            if (tab == 0) QueuePane(m, j, onAdd = { adding = true }) else ChatPane(m)
        }
    }
    if (adding) AddSheet(m) { adding = false }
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
private fun SeekBar(positionMs: Long, durationMs: Long, enabled: Boolean, onSeek: (Long) -> Unit) {
    val c = HopTheme.colors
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
            Box(Modifier.fillMaxWidth().height(4.dp).background(c.hairline, CircleShape))
            Box(Modifier.fillMaxWidth(frac).height(4.dp).background(c.text, CircleShape))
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
    var dragId by remember { mutableStateOf<Int?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    val from = j.queue.indexOfFirst { it.id == dragId }
    val target = if (from < 0) -1 else (from + Math.round(dragDy / rowPx)).coerceIn(0, j.queue.size - 1)
    LazyColumn(Modifier.fillMaxSize().testTag("jam-queue"), contentPadding = PaddingValues(bottom = 12.dp)) {
        item(key = "add") {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onAdd).padding(horizontal = 20.dp, vertical = 12.dp).testTag("jam-add"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp).background(c.accentSoft, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(HopIcons.Plus, null, Modifier.size(20.dp), tint = c.accentText)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Add songs or videos", style = HopTheme.type.label, color = c.text)
                    Text("YouTube, YouTube Music, Spotify, Apple Music, or search", style = HopTheme.type.caption, color = c.secondary)
                }
            }
        }
        if (j.queue.isEmpty()) {
            item(key = "empty") {
                Text("The queue is empty. Paste a link to start.", style = HopTheme.type.body, color = c.secondary, modifier = Modifier.padding(20.dp))
            }
        }
        itemsIndexed(j.queue, key = { _, t -> t.id }) { i, t ->
            val shift = when {
                from < 0 || t.id == dragId -> 0f
                i in (from + 1)..target -> -rowPx
                i in target until from -> rowPx
                else -> 0f
            }
            val animated by animateFloatAsState(shift, if (HopTheme.reducedMotion) tween(0) else tween(160), label = "shift")
            val dismiss = rememberSwipeToDismissBoxState(
                confirmValueChange = { v ->
                    if (v != SwipeToDismissBoxValue.Settled) {
                        haptics.tick()
                        m.command(JamCommand.Remove(t.id))
                        true
                    } else {
                        false
                    }
                },
            )
            SwipeToDismissBox(
                dismiss,
                modifier = Modifier
                    .zIndex(if (t.id == dragId) 1f else 0f)
                    .graphicsLayer { translationY = if (t.id == dragId) dragDy else animated },
                backgroundContent = {
                    Box(Modifier.fillMaxSize().background(c.danger).padding(horizontal = 20.dp), contentAlignment = Alignment.CenterEnd) {
                        Icon(HopIcons.Trash, "Remove", tint = Color.White)
                    }
                },
            ) {
                QueueRow(
                    t,
                    current = t.id == j.current,
                    playing = j.playing,
                    lifted = t.id == dragId,
                    onPlay = { m.command(JamCommand.Select(t.id)) },
                    modifier = Modifier.pointerInput(t.id) {
                        detectDragGestures(
                            onDragStart = { haptics.longPress(); dragId = t.id; dragDy = 0f },
                            onDragEnd = {
                                val f = m.jam.value?.queue?.indexOfFirst { it.id == t.id } ?: -1
                                val size = m.jam.value?.queue?.size ?: 0
                                if (f >= 0 && size > 0) {
                                    val to = (f + Math.round(dragDy / rowPx)).coerceIn(0, size - 1)
                                    if (to != f) m.command(JamCommand.Move(t.id, to))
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
                )
            }
        }
    }
}

/** [modifier] goes on the drag handle. */
@Composable
private fun QueueRow(t: JamTrack, current: Boolean, playing: Boolean, lifted: Boolean, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW)
            .background(if (lifted) c.raised else c.background)
            .clickable(onClick = onPlay)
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
        Box(modifier.size(44.dp).testTag("jam-drag"), contentAlignment = Alignment.Center) {
            Icon(HopIcons.Grip, "Drag to reorder", Modifier.size(20.dp), tint = c.tertiary)
        }
    }
}

// ---- Add ------------------------------------------------------------------------------------

@Composable
private fun AddSheet(m: JamManager, onDismiss: () -> Unit) {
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
        working = true
        error = null
        result = null
        progress = null
        scope.launch {
            try {
                val r = resolver.resolve(source) { p -> scope.launch { progress = p } }
                if (r.tracks.isNotEmpty()) m.command(JamCommand.Add(r.tracks.take(JamLimits.QUEUE_MAX), next))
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
                PillButton("Play next", { go(true) }, Modifier.weight(1f).testTag("jam-add-next"), style = ButtonStyle.Outline, enabled = !working && text.isNotBlank())
                Spacer(Modifier.width(8.dp))
                PillButton("Add to queue", { go(false) }, Modifier.weight(1f).testTag("jam-add-go"), style = ButtonStyle.Accent, enabled = !working && text.isNotBlank())
            }
        }
    }
}

// ---- Chat -----------------------------------------------------------------------------------

@Composable
private fun ChatPane(m: JamManager) {
    val c = HopTheme.colors
    val lines by m.lines.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    val haptics = rememberHaptics()
    fun send() {
        val t = draft.trim()
        if (t.isEmpty() || t.length > JamLimits.CHAT_MAX_CHARS) return
        haptics.send()
        m.say(t)
        draft = ""
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("jam-chat"), reverseLayout = true, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            if (lines.isEmpty()) {
                item { Text("Say hi. This chat disappears when the Jam ends, unless you save it.", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(vertical = 12.dp)) }
            }
            items(lines.asReversed(), key = { it.id }) { l -> ChatLine(l) }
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
