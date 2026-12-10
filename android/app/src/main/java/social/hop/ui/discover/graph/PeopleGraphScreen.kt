package social.hop.ui.discover.graph

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.FriendRules
import social.hop.data.FriendState
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.avatar.MascotAvatarSpec
import social.hop.ui.avatar.drawMascotAvatar
import social.hop.ui.mascot.MascotHead
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.toggleFollow
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.ErrorState
import social.hop.ui.components.FriendButton
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Motion
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import kotlin.math.sqrt

/** The full-screen people graph, opened from Discover. Registered in HopRoot. */
object GraphRoutes {
    const val PEOPLE_GRAPH = "peopleGraph"
}

// ---- data ---------------------------------------------------------------------

class GraphData(
    val graph: PeopleGraph,
    val controller: GraphController,
    /** Profiles by feed, for every node. */
    val profiles: Map<String, Profile>,
    /** #96: the route to the person the graph was opened for (none for the whole network). */
    val route: GraphRoute = GraphRoute.NONE,
)

data class PeopleGraphState(
    val loading: Boolean = true,
    val error: String? = null,
    val data: GraphData? = null,
    /** Follow state changes since loading, by feed (Add friend from the card). */
    val updated: Map<String, Profile> = emptyMap(),
)

/** [focus]: someone to show the way to (#96); their route lights up and stays lit until something is tapped. */
class PeopleGraphViewModel(private val container: AppContainer, private val focus: String? = null) : ViewModel() {
    private val backend = container.backend
    private val _state = MutableStateFlow(PeopleGraphState())
    val state = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        _state.update { it.copy(loading = it.data == null, error = null) }
        viewModelScope.launch {
            runCatching { fetch() }
                .onSuccess { d -> _state.update { it.copy(loading = false, data = d, error = null) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }

    private suspend fun fetch(): GraphData = coroutineScope {
        val me = backend.me()
        val friends = backend.friends(me.feed).filter { !it.blocked }
        val shown = friends.take(PeopleGraph.MAX_FRIENDS)
        val friendSet = shown.map { it.feed }.toHashSet()
        val profiles = HashMap<String, Profile>()
        fun keep(p: Profile) {
            if (!p.blocked) profiles.putIfAbsent(p.feed, p)
        }
        keep(me)
        friends.forEach(::keep)

        // Each friend's own friends: the second ring, and the links between friends.
        val friendsOf = shown.map { f -> async { f.feed to runCatching { backend.friends(f.feed) }.getOrDefault(emptyList()) } }.awaitAll()
        friendsOf.forEach { (_, list) -> list.forEach(::keep) }
        val known = friendsOf.flatMap { (_, list) -> list.map { it.feed } }.toHashSet()

        // People you may know that the friend lists don't explain: ask who connects us, as Discover does.
        val suggestions = runCatching { backend.suggestions(SUGGESTIONS) }.getOrDefault(emptyList()).filter { !it.blocked }.toMutableList()
        // The person the graph was opened for is always in it if a friend of mine connects us.
        if (focus != null && focus != me.feed && focus !in friendSet && focus !in known && suggestions.none { it.feed == focus }) {
            runCatching { backend.profile(focus) }.getOrNull()?.takeIf { !it.blocked }?.let { suggestions.add(0, it) }
        }
        suggestions.forEach(::keep)
        val candidates = suggestions.map { p ->
            async {
                val via = if (p.feed in known) emptyList() else {
                    runCatching { backend.followers(p.feed) }.getOrDefault(emptyList()).map { it.feed }.filter { it in friendSet }
                }
                p.feed to via
            }
        }.awaitAll()

        val graph = PeopleGraph.build(
            me = me.feed,
            friends = shown.map { it.feed },
            friendsOf = friendsOf.associate { (f, list) -> f to list.filter { !it.blocked }.map { it.feed } },
            candidates = candidates,
        )
        val layout = ForceLayout(graph, seed = me.feed.hashCode().toLong())
        val route = focus?.let { GraphRoute.to(graph, it) } ?: GraphRoute.NONE
        GraphData(graph, GraphController(layout).also { it.showRoute(route) }, profiles, route)
    }

    fun follow(p: Profile) = viewModelScope.toggleFollow(container, p) { f ->
        _state.update { s -> s.copy(updated = s.updated + (p.feed to f(s.updated[p.feed] ?: p))) }
    }

    private companion object {
        const val SUGGESTIONS = 60
    }
}

// ---- screen -------------------------------------------------------------------

@Composable
fun PeopleGraphScreen() {
    val vm = hopViewModel { PeopleGraphViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val data = state.data

    Column(Modifier.fillMaxSize().background(c.background).testTag("people-graph")) {
        HopTopBar(
            title = "Your network",
            onBack = nav::back,
            actions = {
                if (data != null && data.graph.size > 1) {
                    PillButton(
                        "Reset",
                        onClick = { data.controller.reset() },
                        style = ButtonStyle.Quiet,
                        small = true,
                        modifier = Modifier.testTag("graph-reset"),
                    )
                }
            },
        )
        Box(Modifier.fillMaxSize()) {
            when {
                data != null -> GraphContent(data, state.updated, vm::follow)
                state.loading -> CenteredLoader()
                else -> ErrorState(state.error ?: "Something went wrong", onRetry = vm::load)
            }
        }
    }
}

@Composable
internal fun GraphContent(data: GraphData, updated: Map<String, Profile>, onFollow: (Profile) -> Unit, showHint: Boolean = true) {
    val ctrl = data.controller
    val graph = data.graph
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val reduced = HopTheme.reducedMotion
    val density = LocalDensity.current
    val cardSpace = with(density) { 150.dp.toPx() }

    fun profile(i: Int): Profile? = graph.nodes.getOrNull(i)?.id?.let { updated[it] ?: data.profiles[it] }

    LaunchedEffect(ctrl, reduced) { ctrl.reducedMotion = reduced }
    // The physics and the intro run here, outside composition, and stop once settled.
    LaunchedEffect(ctrl) {
        while (true) {
            snapshotFlow { ctrl.running }.first { it }
            while (ctrl.running) androidx.compose.runtime.withFrameNanos { ctrl.onFrame(it) }
        }
    }
    BackHandler(enabled = ctrl.selected >= 0) { ctrl.select(-1) }

    Box(Modifier.fillMaxSize()) {
        GraphCanvas(data, Modifier.fillMaxSize().onSizeChanged {
            ctrl.setViewport(it.width.toFloat(), it.height.toFloat(), density.density, if (graph.friendCount == 0) cardSpace else 0f)
        }) { tapped ->
            when (ctrl.tap(tapped)) {
                GraphController.TapResult.Selected -> haptics.select()
                GraphController.TapResult.Open -> profile(tapped)?.let { nav.profile(it.feed) }
                GraphController.TapResult.Cleared -> Unit
            }
        }

        val counts = remember(graph) {
            listOfNotNull(
                FriendRules.count(graph.friendCount).takeIf { graph.friendCount > 0 },
                when (graph.outerCount) {
                    0 -> null
                    1 -> "1 friend of a friend"
                    else -> "${graph.outerCount} friends of friends"
                },
            ).joinToString(" · ")
        }
        if (counts.isNotEmpty()) {
            Text(
                counts,
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.align(Alignment.TopStart).padding(horizontal = Space.page, vertical = Space.m),
            )
        }

        val selected = ctrl.selected
        val hint = showHint && graph.friendCount > 0 && !ctrl.touched && selected < 0
        AnimatedVisibility(
            hint,
            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = Space.xl),
            enter = if (reduced) EnterTransition.None else fadeIn(),
            exit = if (reduced) ExitTransition.None else fadeOut(),
        ) {
            Text("Drag to move · pinch to zoom · tap someone", style = HopTheme.type.caption, color = c.tertiary)
        }

        if (graph.friendCount == 0) EmptyHint(Modifier.align(Alignment.BottomCenter))

        // The card for the tapped person. Keeps showing the last one while it slides away.
        val shownIndex = if (selected >= 0) selected else ctrl.highlighted
        AnimatedVisibility(
            selected >= 0,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (reduced) EnterTransition.None else slideInVertically { it / 2 } + fadeIn(tween(Motion.MEDIUM)),
            exit = if (reduced) ExitTransition.None else slideOutVertically { it / 2 } + fadeOut(tween(Motion.FAST)),
        ) {
            val p = profile(shownIndex)
            if (p != null) {
                PersonCard(
                    p,
                    context = contextLine(graph, shownIndex, ::profile),
                    onOpen = { nav.profile(p.feed) },
                    onFollow = { onFollow(p) },
                    onMessage = { nav.chat(p.feed) },
                )
            }
        }
    }
}

@Composable
private fun EmptyHint(modifier: Modifier) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    Column(
        modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("It's just you for now", style = HopTheme.type.title, color = c.text)
        Text(
            "Add friends and they'll appear around you, with their friends further out.",
            style = HopTheme.type.callout,
            color = c.secondary,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.l),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        PillButton("Invite a friend", onClick = { nav.go(Routes.INVITE) }, style = ButtonStyle.Accent)
    }
}

@Composable
private fun PersonCard(p: Profile, context: String?, onOpen: () -> Unit, onFollow: () -> Unit, onMessage: () -> Unit) {
    val c = HopTheme.colors
    val state = FriendRules.state(p)
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(Space.m)
            .background(c.surface, RoundedCornerShape(20.dp))
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .padding(Space.l)
            .testTag("graph-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(p, 44.dp)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    context ?: p.atHandle,
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton(
                if (p.isMe) "View your profile" else "View profile",
                onClick = onOpen,
                style = ButtonStyle.Ink,
                small = true,
                modifier = Modifier.weight(1f).testTag("graph-view-profile"),
            )
            when {
                p.isMe -> Unit
                state == FriendState.Friends -> PillButton("Message", onClick = onMessage, style = ButtonStyle.Outline, small = true, modifier = Modifier.weight(1f))
                else -> FriendButton(state, p.name, onFollow, Modifier.weight(1f).testTag("graph-add-friend"))
            }
        }
    }
}

/** "You · 12 friends", "Your friend · knows 3 of your friends", "Friends with Ana and Bo". */
private fun contextLine(graph: PeopleGraph, i: Int, profile: (Int) -> Profile?): String? {
    val node = graph.nodes.getOrNull(i) ?: return null
    val friendNeighbours = graph.neighbours[i].filter { graph.nodes[it].ring == Ring.Friend }.mapNotNull(profile)
    return when (node.ring) {
        Ring.Me -> "You · " + FriendRules.count(graph.friendCount)
        Ring.Friend -> when (friendNeighbours.size) {
            0 -> "Your friend"
            1 -> "Your friend · friends with ${friendNeighbours[0].name}"
            else -> "Your friend · knows ${friendNeighbours.size} of your friends"
        }
        Ring.Outer -> when (friendNeighbours.size) {
            0 -> null
            1 -> "Friends with ${friendNeighbours[0].name}"
            2 -> "Friends with ${friendNeighbours[0].name} and ${friendNeighbours[1].name}"
            else -> "Friends with ${friendNeighbours[0].name} and ${friendNeighbours.size - 1} others you know"
        }
    }
}

// ---- canvas -------------------------------------------------------------------

/** What each node draws: its generated avatar, and its photo when it has one. */
private class NodeLook(val spec: MascotAvatarSpec, val head: MascotHead, val photo: ImageBitmap?, val label: String)

@Composable
private fun GraphCanvas(data: GraphData, modifier: Modifier, onTap: (Int) -> Unit) {
    val ctrl = data.controller
    val graph = data.graph
    val layout = ctrl.layout
    val c = HopTheme.colors
    val measurer = rememberTextMeasurer(cacheSize = 128)
    val labelStyle = HopTheme.type.caption.copy(color = c.text)
    val meLabelStyle = HopTheme.type.caption.copy(color = c.accentText, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val haptics = rememberHaptics()
    val tap by rememberUpdatedState(onTap)
    val focus = animateFloatAsState(if (ctrl.selected >= 0) 1f else 0f, if (HopTheme.reducedMotion) tween(0) else tween(220), label = "focus")

    val looks = remember(graph) {
        graph.nodes.map { n ->
            val p = data.profiles[n.id]
            val photo = p?.avatarImage?.let { bytes -> runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull() }
            val name = if (n.ring == Ring.Me) "You" else p?.name.orEmpty()
            MascotAvatarSpec.from(p?.avatarSeed ?: ByteArray(0)).let { spec -> NodeLook(spec, spec.toHead(), photo, if (name.length > 18) name.take(17) + "…" else name) }
        }
    }
    val scratch = remember(graph) { Scratch(graph.size) }
    val description = remember(graph) {
        "Your network: you, ${FriendRules.count(graph.friendCount)} and ${graph.outerCount} of their friends"
    }

    Canvas(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(ctrl) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val hit = ctrl.hit(down.position.x, down.position.y)
                    var mode = Gesture.Undecided
                    var travelled = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            if (mode == Gesture.Node) ctrl.endDrag()
                            mode = Gesture.Transform
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            if (zoom != 1f) ctrl.zoom(zoom, centroid.x, centroid.y)
                            if (pan != Offset.Zero) ctrl.pan(pan.x, pan.y)
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        val change = pressed[0]
                        val delta = change.positionChange()
                        when (mode) {
                            Gesture.Undecided -> {
                                travelled += delta.getDistance()
                                if (travelled > touchSlop) {
                                    mode = if (hit >= 0 && hit != PeopleGraph.ME) Gesture.Node else Gesture.Pan
                                    if (mode == Gesture.Node) {
                                        ctrl.startDrag(hit)
                                        haptics.select()
                                    }
                                }
                            }
                            Gesture.Node -> ctrl.dragTo(change.position.x, change.position.y)
                            Gesture.Pan -> ctrl.pan(delta.x, delta.y)
                            // Lifting one of two fingers carries on as a pan, never as a jump.
                            Gesture.Transform -> ctrl.pan(delta.x, delta.y)
                        }
                        change.consume()
                    }
                    when (mode) {
                        Gesture.Undecided -> tap(hit)
                        Gesture.Node -> ctrl.endDrag()
                        else -> Unit
                    }
                }
            },
    ) {
        @Suppress("UNUSED_EXPRESSION")
        ctrl.frame // redraw on every frame of the loop
        drawGraph(ctrl, looks, scratch, focus.value, measurer, labelStyle, meLabelStyle, Palette(c.hairline, c.accent, c.text, c.background, c.avatarRim, c.secondary))
    }
}

private enum class Gesture { Undecided, Node, Pan, Transform }

private class Palette(val edge: Color, val accent: Color, val ink: Color, val background: Color, val rim: Color, val muted: Color)

/** Per-frame buffers, so drawing allocates nothing. */
private class Scratch(n: Int) {
    val sx = FloatArray(n)
    val sy = FloatArray(n)
    val side = FloatArray(n)
    val lit = BooleanArray(n)
    val path = Path()
    val clip = Path()
}

private fun DrawScope.drawGraph(
    ctrl: GraphController,
    looks: List<NodeLook>,
    s: Scratch,
    focus: Float,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    meLabelStyle: TextStyle,
    p: Palette,
) {
    val layout = ctrl.layout
    val graph = layout.graph
    val cam = ctrl.camera
    val d = ctrl.density
    val k = d * cam.scale
    val ox = ctrl.centreX + cam.panX
    val oy = ctrl.centreY + cam.panY

    // Where everything is on screen this frame, with the open animation applied.
    for (i in 0 until graph.size) {
        val t = ctrl.intro(i)
        val e = GraphController.easeOutCubic(t)
        s.sx[i] = ox + layout.x[i] * k * e
        s.sy[i] = oy + layout.y[i] * k * e
        s.side[i] = layout.nodeSize[i] * k * GraphController.easeOutBack(t).coerceAtLeast(0f)
    }
    // A route (#96) is lit while nobody is selected; a selection takes over as it fades in.
    val route = ctrl.route
    val routeOn = !route.isEmpty && ctrl.selected < 0
    val hi = if (routeOn) -1 else ctrl.highlighted
    @Suppress("NAME_SHADOWING")
    val focus = if (routeOn) 1f else focus
    s.lit.fill(false)
    if (routeOn) {
        for (i in route.nodes) if (i in 0 until graph.size) s.lit[i] = true
    } else if (hi in 0 until graph.size) {
        s.lit[hi] = true
        for (j in graph.neighbours[hi]) s.lit[j] = true
    }
    val anyLit = routeOn || hi >= 0

    // Guide rings.
    val rings = ctrl.introRings()
    if (graph.size > 1) {
        val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx()))
        val ringColor = p.edge.copy(alpha = p.edge.alpha * 0.9f * rings)
        drawCircle(ringColor, layout.friendRadius * k * GraphController.easeOutCubic(rings), Offset(ox, oy), style = Stroke(1.dp.toPx(), pathEffect = dash))
        if (graph.outerCount > 0) {
            drawCircle(ringColor, layout.outerRadius * k * GraphController.easeOutCubic(rings), Offset(ox, oy), style = Stroke(1.dp.toPx(), pathEffect = dash))
        }
    }

    // Edges: hairlines, gently curved away from the centre. The selected person's links light up.
    val thin = 1.dp.toPx()
    val plain = Stroke(thin, cap = StrokeCap.Round)
    val bold = Stroke(thin * (1f + 0.6f * focus), cap = StrokeCap.Round)
    for ((ei, e) in graph.edges.withIndex()) {
        val a = e.a
        val b = e.b
        val reveal = minOf(ctrl.intro(a), ctrl.intro(b))
        if (reveal <= 0f) continue
        val lit = if (routeOn) ctrl.routeEdges.getOrElse(ei) { false } else hi >= 0 && (a == hi || b == hi)
        val color = if (lit) lerp(p.edge, p.accent, focus) else p.edge.copy(alpha = p.edge.alpha * (1f - 0.6f * focus))
        val stroke = if (lit) bold else plain
        val x1 = s.sx[a]
        val y1 = s.sy[a]
        val x2 = s.sx[b]
        val y2 = s.sy[b]
        val alpha = reveal
        if (a == PeopleGraph.ME || b == PeopleGraph.ME) {
            drawLine(color.copy(alpha = color.alpha * alpha), Offset(x1, y1), Offset(x2, y2), stroke.width, StrokeCap.Round)
            continue
        }
        val mx = (x1 + x2) / 2f
        val my = (y1 + y2) / 2f
        val dx = x2 - x1
        val dy = y2 - y1
        val len = sqrt(dx * dx + dy * dy)
        if (len < 1f) continue
        var nx = -dy / len
        var ny = dx / len
        if ((mx - ox) * nx + (my - oy) * ny < 0f) {
            nx = -nx
            ny = -ny
        }
        val bend = len * 0.12f
        s.path.reset()
        s.path.moveTo(x1, y1)
        s.path.quadraticTo(mx + nx * bend, my + ny * bend, x2, y2)
        drawPath(s.path, color.copy(alpha = color.alpha * alpha), style = stroke)
    }

    // Nodes: outer ring first, so friends and me sit on top.
    for (pass in 0..2) {
        for (i in 0 until graph.size) {
            val ring = graph.nodes[i].ring
            val order = when (ring) {
                Ring.Outer -> 0
                Ring.Friend -> 1
                Ring.Me -> 2
            }
            if (order != pass) continue
            val side = s.side[i]
            if (side <= 0.5f) continue
            val dim = if (anyLit && !s.lit[i]) focus else 0f
            val marked = i == hi || (routeOn && i == route.target)
            drawNode(looks[i], s, s.sx[i], s.sy[i], side, ring == Ring.Me, marked, focus, dim, p)
        }
    }

    // Labels: you always; your friends once there's room; everyone when zoomed in or lit.
    val friendsRoom = ((cam.scale - (if (graph.friendCount <= 12) 0.85f else 1.25f)) / 0.2f).coerceIn(0f, 1f)
    val outerRoom = ((cam.scale - 1.7f) / 0.25f).coerceIn(0f, 1f)
    for (i in 0 until graph.size) {
        val ring = graph.nodes[i].ring
        val base = when (ring) {
            Ring.Me -> 1f
            Ring.Friend -> friendsRoom
            Ring.Outer -> outerRoom
        }
        val litBoost = if (s.lit[i]) focus else 0f
        val dimmed = if (anyLit && !s.lit[i]) 1f - 0.7f * focus else 1f
        val a = maxOf(base * dimmed, litBoost) * ctrl.intro(i)
        if (a <= 0.02f || s.side[i] <= 0f) continue
        val text = looks[i].label
        if (text.isEmpty()) continue
        val style = if (ring == Ring.Me) meLabelStyle else labelStyle
        val result = measurer.measure(text, style, maxLines = 1)
        val w = result.size.width.toFloat()
        val h = result.size.height.toFloat()
        val top = s.sy[i] + s.side[i] / 2f + 4.dp.toPx()
        val left = s.sx[i] - w / 2f
        val padX = 5.dp.toPx()
        drawRoundRect(
            p.background.copy(alpha = 0.82f * a),
            topLeft = Offset(left - padX, top - 1.dp.toPx()),
            size = Size(w + 2 * padX, h + 2.dp.toPx()),
            cornerRadius = CornerRadius(h),
        )
        drawText(result, topLeft = Offset(left, top), alpha = a)
    }
}

private fun DrawScope.drawNode(
    look: NodeLook,
    s: Scratch,
    cx: Float,
    cy: Float,
    side: Float,
    me: Boolean,
    selected: Boolean,
    focus: Float,
    dim: Float,
    p: Palette,
) {
    val half = side / 2f
    val left = cx - half
    val top = cy - half
    val corner = CornerRadius(side * 0.3f)

    if (me) {
        // A soft accent glow, then the accent ring.
        drawCircle(p.accent.copy(alpha = 0.10f), radius = side * 0.95f, center = Offset(cx, cy))
        val gap = side * 0.1f
        drawRoundRect(
            p.accent,
            topLeft = Offset(left - gap, top - gap),
            size = Size(side + 2 * gap, side + 2 * gap),
            cornerRadius = CornerRadius((side + 2 * gap) * 0.3f),
            style = Stroke(2.dp.toPx()),
        )
    } else if (selected && focus > 0f) {
        val gap = 3.dp.toPx()
        drawRoundRect(
            p.ink.copy(alpha = focus),
            topLeft = Offset(left - gap, top - gap),
            size = Size(side + 2 * gap, side + 2 * gap),
            cornerRadius = CornerRadius((side + 2 * gap) * 0.3f),
            style = Stroke(1.5.dp.toPx()),
        )
    }

    s.clip.reset()
    s.clip.addRoundRect(RoundRect(left, top, left + side, top + side, corner))
    clipPath(s.clip) {
        val photo = look.photo
        if (photo != null) {
            drawImage(
                photo,
                dstOffset = IntOffset(left.toInt(), top.toInt()),
                dstSize = IntSize(side.toInt().coerceAtLeast(1), side.toInt().coerceAtLeast(1)),
                filterQuality = FilterQuality.Medium,
            )
        } else {
            inset(left, top, size.width - left - side, size.height - top - side) {
                val small = side < 32.dp.toPx()
                drawMascotAvatar(look.spec, look.head, simple = small, accessories = !small)
            }
        }
        if (dim > 0f) drawRect(p.background.copy(alpha = 0.7f * dim), Offset(left, top), Size(side, side))
    }
    drawRoundRect(p.rim, Offset(left, top), Size(side, side), corner, style = Stroke(if (side < 32.dp.toPx()) 0.5.dp.toPx() else 1.dp.toPx()))
}
