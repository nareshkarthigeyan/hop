package social.hop.ui.onboarding

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.flow.first
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMark
import social.hop.ui.components.PillButton
import social.hop.ui.mascot.Mascot
import social.hop.ui.mascot.MascotPose
import social.hop.ui.settings.ModeSwitch
import social.hop.ui.settings.SurpriseMe
import social.hop.ui.settings.ThemeGrid
import social.hop.ui.settings.modeNote
import social.hop.ui.theme.HopColors
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.LocalHopColors
import social.hop.ui.theme.Space
import social.hop.ui.theme.ThemeMode
import social.hop.util.rememberHaptics

/**
 * Every theme before choosing. It plays by itself: each theme wipes in over the last, left to
 * right, one after another ([TourPlay]), about ten seconds in all, then the pick slides up.
 * Under reduced motion or with a screen reader on it is the manual pager ([ManualTour]).
 * The app's chrome wears the theme on show ([OnboardingViewModel.onTourPage]); nothing is
 * saved until the pick.
 */
@Composable
internal fun ThemeTourStep(state: OnboardingState, vm: OnboardingViewModel) {
    val screenReader = rememberScreenReader()
    val start = vm.tourForTest ?: TourPlay.start(HopPalette.entries.size, HopTheme.reducedMotion, screenReader)
    if (start.auto) AutoTour(state, vm, start) else ManualTour(state, vm)
}

@Composable
private fun AutoTour(state: OnboardingState, vm: OnboardingViewModel, start: TourPlay) {
    val play = remember { mutableStateOf(start) }
    val frozen = vm.tourForTest != null
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(resumed) { play.value = play.value.away(!resumed) }
    // Still composed while the pick slides over it: it stops there.
    val onTour = state.step == OnboardingStep.ThemeTour
    val playing by remember { derivedStateOf { play.value.playing } }
    LaunchedEffect(playing && onTour && !frozen) {
        if (!playing || !onTour || frozen) return@LaunchedEffect
        // Whole milliseconds only; the rest carries to the next frame, so the cadence never drifts.
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val ms = (now - last) / 1_000_000
            if (ms > 0) {
                play.value = play.value.tick(ms)
                last += ms * 1_000_000
            }
        }
    }
    // The chrome changes when a wipe completes, never ahead of it.
    LaunchedEffect(play) { snapshotFlow { play.value.shown }.collect(vm::onTourPage) }
    LaunchedEffect(play) {
        snapshotFlow { play.value.ended }.first { it }
        vm.leaveTour()
    }
    WipeTour(
        play,
        tourMode = state.tourMode,
        onPause = { play.value = play.value.togglePause() },
        onNext = { play.value = play.value.next() },
        onPrevious = { play.value = play.value.previous() },
        onMode = vm::onTourMode,
        onChoose = vm::leaveTour,
    )
}

/**
 * The tour on screen: the theme on show, the next one wiping in over it, and over both the
 * Light/Dark toggle and Choose a theme. Only the wipe's edge moves each frame, and it moves in
 * the draw phase: the screens are composed once each.
 */
@Composable
private fun WipeTour(
    play: State<TourPlay>,
    tourMode: ThemeMode,
    onPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onMode: (ThemeMode) -> Unit,
    onChoose: () -> Unit,
) {
    val palettes = HopPalette.entries
    val shown by remember(play) { derivedStateOf { play.value.shown } }
    val paused by remember(play) { derivedStateOf { play.value.paused } }
    val systemDark = isSystemInDarkTheme()
    val density = LocalDensity.current
    var bottomRoom by remember { mutableStateOf(BUTTON_ROOM) }
    val current = palettes[shown]
    Box(Modifier.fillMaxSize().testTag("theme-tour")) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = if (paused) "Play" else "Pause", onClick = onPause)
                // One node for the whole stage, still while it plays: a tree that changed with every
                // wipe would keep accessibility services (and uiautomator) from ever seeing it idle.
                .clearAndSetSemantics {
                    contentDescription = if (paused) "Theme ${shown + 1} of ${palettes.size}: ${current.title}. ${current.feel}" else "Theme tour"
                    stateDescription = if (paused) "Paused" else "Playing"
                    onClick(if (paused) "Play" else "Pause") { onPause(); true }
                    customActions = listOf(
                        CustomAccessibilityAction("Next theme") { onNext(); true },
                        CustomAccessibilityAction("Previous theme") { onPrevious(); true },
                    )
                }
                .testTag("theme-tour-stage"),
        ) {
            // The one shown, the one wiping in, and the one after (laid out but not drawn, ready
            // for its turn). Keyed, so a screen keeps its composition as it moves down the stack.
            for (i in shown..minOf(shown + 2, palettes.lastIndex)) key(i) {
                val layer = when (i - shown) {
                    0 -> Modifier
                    1 -> Modifier.wipe { EaseInOutCubic.transform(play.value.wipe) }
                    else -> Modifier.drawWithContent { }
                }
                TourScreen(palettes[i], tourColors(palettes[i], tourMode, systemDark), bottomRoom, Modifier.fillMaxSize().then(layer))
            }
        }
        ModeToggle(tourMode.isDark(systemDark), onMode, Modifier.align(Alignment.TopEnd).padding(end = Space.page - Space.xs, top = Space.xs))
        AnimatedVisibility(paused, Modifier.align(Alignment.Center), enter = fadeIn() + scaleIn(initialScale = 0.8f), exit = fadeOut() + scaleOut(targetScale = 0.8f)) {
            PauseGlyph()
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { bottomRoom = with(density) { it.height.toDp() } }
                .padding(horizontal = Space.page, vertical = Space.l),
        ) {
            PillButton(
                "Choose a theme", onChoose, style = ButtonStyle.Accent,
                modifier = Modifier.heightIn(min = 48.dp).fillMaxWidth().testTag("theme-tour-choose"),
            )
        }
    }
}

/** Draws only the left [progress] of the content, with a soft shadow cast on what it covers. */
private fun Modifier.wipe(progress: () -> Float): Modifier = this
    // Its own layer: each frame re-records only this clip, not the screen under it.
    .graphicsLayer()
    .drawWithContent {
        val x = size.width * progress().coerceIn(0f, 1f)
        if (x <= 0f) return@drawWithContent
        clipRect(right = x) { this@drawWithContent.drawContent() }
        if (x < size.width) {
            val shade = WIPE_SHADE.toPx()
            drawRect(
                Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.16f), Color.Transparent), startX = x, endX = x + shade),
                topLeft = Offset(x, 0f),
                size = Size(shade, size.height),
            )
        }
    }
    // The screen itself, recorded once and redrawn as is.
    .graphicsLayer()

private val WIPE_SHADE = 16.dp

/** Room under the toggle at the top of each screen. */
private val TOGGLE_ROOM = 56.dp

/** Room above Choose a theme, until it is measured. */
private val BUTTON_ROOM = 80.dp

/**
 * One theme, full screen in its own colours: Hop in miniature, then its name, "Dark only" or
 * "Light only" when it has one mode, and what it looks like.
 */
@Composable
private fun TourScreen(palette: HopPalette, colors: HopColors, bottomRoom: Dp, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalHopColors provides colors, LocalContentColor provides colors.text) {
        Column(
            modifier
                .background(colors.background)
                .padding(start = Space.page, end = Space.page, top = TOGGLE_ROOM, bottom = bottomRoom),
        ) {
            FitMiniHop(Modifier.weight(1f).fillMaxWidth())
            Spacer(Modifier.height(Space.l))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    palette.title,
                    style = HopTheme.type.title,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (palette.fixedDark != null) {
                    Spacer(Modifier.width(Space.s))
                    Text(
                        palette.modes,
                        style = HopTheme.type.caption,
                        color = colors.secondary,
                        maxLines = 1,
                        modifier = Modifier.border(1.dp, colors.hairline, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(Space.xxs))
            Text(palette.feel, style = HopTheme.type.body, color = colors.secondary)
        }
    }
}

/**
 * [MiniHop] drawn at a fixed width and scaled to fit: a picture of the app, the same on every
 * phone and at every font size. Its height follows the room there is (the chat takes it up),
 * within limits; past them it scales down instead.
 */
@Composable
private fun FitMiniHop(modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    Box(modifier, contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
            MiniHop(
                animate = false,
                modifier = Modifier.layout { measurable, constraints ->
                    val w = MINI_WIDTH.toPx()
                    var scale = minOf(constraints.maxWidth / w, MINI_MAX_SCALE)
                    val h = (constraints.maxHeight / scale).coerceIn(MINI_MIN_HEIGHT.toPx(), MINI_MAX_HEIGHT.toPx())
                    scale = minOf(scale, constraints.maxHeight / h)
                    val placeable = measurable.measure(Constraints.fixed(w.toInt(), h.toInt()))
                    layout((w * scale).toInt(), (h * scale).toInt()) {
                        placeable.placeWithLayer(0, 0) {
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0f)
                        }
                    }
                },
            )
        }
    }
}

private val MINI_WIDTH = 360.dp
private val MINI_MIN_HEIGHT = 470.dp
private val MINI_MAX_HEIGHT = 580.dp
private const val MINI_MAX_SCALE = 1.1f

/**
 * Light and Dark, top right: the mode for every theme in the tour that has both. Each half is
 * a full 48 dp tall to tap; drawn in the chrome's colours, text on its own surface.
 */
@Composable
private fun ModeToggle(dark: Boolean, onMode: (ThemeMode) -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier
            .height(48.dp)
            .selectableGroup()
            .drawBehind {
                val inset = 6.dp.toPx()
                val track = Size(size.width, size.height - 2 * inset)
                val radius = CornerRadius(track.height / 2)
                drawRoundRect(c.surface, Offset(0f, inset), track, radius)
                drawRoundRect(c.hairline, Offset(0f, inset), track, radius, style = Stroke(1.dp.toPx()))
            }
            .padding(horizontal = 4.dp)
            .testTag("theme-tour-mode"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToggleHalf("Light", on = !dark, tag = "theme-tour-light") { onMode(ThemeMode.Light) }
        ToggleHalf("Dark", on = dark, tag = "theme-tour-dark") { onMode(ThemeMode.Dark) }
    }
}

@Composable
private fun ToggleHalf(label: String, on: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    val fill by animateColorAsState(if (on) c.text else c.text.copy(alpha = 0f), label = "toggle-fill")
    val ink by animateColorAsState(if (on) c.background else c.text, label = "toggle-ink")
    Box(
        Modifier
            .fillMaxHeight()
            .selectable(on, remember { MutableInteractionSource() }, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 10.dp)
            .clip(CircleShape)
            .background(fill)
            .padding(horizontal = 14.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = HopTheme.type.label.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = ink, maxLines = 1)
    }
}

/** Shown while the tour is paused. */
@Composable
private fun PauseGlyph() {
    val c = HopTheme.colors
    Box(
        Modifier.size(56.dp).background(c.text.copy(alpha = 0.78f), CircleShape).testTag("theme-tour-paused"),
        contentAlignment = Alignment.Center,
    ) { Icon(HopIcons.Pause, null, Modifier.size(24.dp), tint = c.background) }
}

/** TalkBack (or another touch-exploring reader) is on; it may change while the tour is up. */
@Composable
private fun rememberScreenReader(): Boolean {
    val context = LocalContext.current
    val am = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(am) { mutableStateOf(am?.isTouchExplorationEnabled == true) }
    DisposableEffect(am) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        am?.addTouchExplorationStateChangeListener(listener)
        onDispose { am?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** The tour by hand, one theme per page with arrows and dots: under reduced motion or a screen reader. */
@Composable
private fun ManualTour(state: OnboardingState, vm: OnboardingViewModel) {
    val palettes = HopPalette.entries
    val pager = rememberPagerState(initialPage = state.tourPage) { palettes.size }
    val scope = rememberCoroutineScope()
    val reduced = HopTheme.reducedMotion
    val systemDark = isSystemInDarkTheme()
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect(vm::onTourPage) }
    fun go(page: Int) {
        scope.launch { if (reduced) pager.scrollToPage(page) else pager.animateScrollToPage(page) }
    }

    Column(Modifier.fillMaxSize().testTag("theme-tour")) {
        Text(
            "${palettes.size} themes. Swipe through them, then pick one.",
            style = HopTheme.type.callout,
            color = HopTheme.colors.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl),
        )
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().testTag("theme-tour-pager")) { page ->
            TourPage(palettes[page], state.tourMode, systemDark, onMode = vm::onTourMode)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.s), verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(
                HopIcons.Back, "Previous theme", { go(pager.currentPage - 1) },
                enabled = pager.currentPage > 0,
                modifier = Modifier.testTag("theme-tour-prev"),
            )
            PageDots(palettes.size, pager.currentPage, Modifier.weight(1f))
            HopIconButton(
                HopIcons.Chevron, "Next theme", { go(pager.currentPage + 1) },
                enabled = pager.currentPage < palettes.lastIndex,
                modifier = Modifier.testTag("theme-tour-next"),
            )
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.l)) {
            PillButton("Choose a theme", vm::leaveTour, style = ButtonStyle.Accent, modifier = Modifier.heightIn(min = 48.dp).fillMaxWidth().testTag("theme-tour-choose"))
        }
    }
}

/** One theme: its name, what it looks like, light or dark, and the little Hop in its colours. */
@Composable
private fun TourPage(palette: HopPalette, mode: ThemeMode, systemDark: Boolean, onMode: (ThemeMode) -> Unit) {
    val c = HopTheme.colors
    val wantDark = mode.isDark(systemDark)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("theme-tour-${palette.name}")) {
        // The little Hop takes the room the name leaves, down to a size that still shows it all.
        val previewHeight = (maxHeight - TOUR_HEADER).coerceIn(PREVIEW_MIN, PREVIEW_MAX)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(palette.title, style = HopTheme.type.display, color = c.text, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(Space.xs))
            Text(palette.feel, style = HopTheme.type.bodyLarge, color = c.secondary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Space.m))
            TourModes(palette, palette.isDark(wantDark), onMode)
            Spacer(Modifier.height(Space.l))
            // Each page draws its own theme, so the next one slides in already in its colours.
            val colors = palette.colors(wantDark)
            CompositionLocalProvider(LocalHopColors provides colors, LocalContentColor provides colors.text) {
                MiniHop(Modifier.widthIn(max = 380.dp).fillMaxWidth().height(previewHeight))
            }
        }
    }
}

/** Room above the preview: the name, the feel line, the mode chips and their gaps. */
private val TOUR_HEADER = 170.dp
private val PREVIEW_MIN = 360.dp
private val PREVIEW_MAX = 500.dp

/**
 * Light and dark, each with a swatch of that version, for themes that have both; "Dark only"
 * or "Light only" for the rest. Choosing one here only changes the tour.
 */
@Composable
private fun TourModes(palette: HopPalette, dark: Boolean, onMode: (ThemeMode) -> Unit) {
    val c = HopTheme.colors
    if (palette.fixedDark != null) {
        Text(
            palette.modes,
            style = HopTheme.type.label,
            color = c.secondary,
            modifier = Modifier.border(1.dp, c.hairline, CircleShape).padding(horizontal = 14.dp, vertical = 7.dp).testTag("theme-tour-only"),
        )
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        ModeChip("Light", palette.light, on = !dark, tag = "theme-tour-light") { onMode(ThemeMode.Light) }
        ModeChip("Dark", palette.dark, on = dark, tag = "theme-tour-dark") { onMode(ThemeMode.Dark) }
    }
}

@Composable
private fun ModeChip(label: String, version: HopColors, on: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    val ring by animateColorAsState(if (on) c.text else c.hairline, label = "mode-ring")
    Row(
        Modifier
            .clip(CircleShape)
            .border(if (on) 1.5.dp else 1.dp, ring, CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = on }
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The version's page with its accent: what Light or Dark looks like before choosing it.
        Box(
            Modifier.size(20.dp).clip(CircleShape).background(version.background).border(1.dp, version.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(8.dp).background(version.accent, CircleShape)) }
        Spacer(Modifier.width(Space.s))
        Text(label, style = HopTheme.type.label.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = if (on) c.text else c.secondary)
    }
}

/** One dot per theme; the current one is a short bar. */
@Composable
private fun PageDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier.semantics { contentDescription = "Theme ${current + 1} of $count" }.testTag("theme-tour-dots"),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val on = i == current
            val width by animateDpAsState(if (on) 16.dp else 6.dp, label = "dot")
            Box(Modifier.size(width, 6.dp).background(if (on) c.text else c.hairline, CircleShape))
        }
    }
}

/**
 * Hop in miniature, in whatever theme surrounds it: the bar, a friend's post, a chat, the Jam
 * bar, and the mascot peeking over the top. Made-up people, drawn rather than live.
 */
@Composable
private fun MiniHop(modifier: Modifier = Modifier, animate: Boolean = true) {
    val c = HopTheme.colors
    val shape = RoundedCornerShape(24.dp)
    Box(modifier.clearAndSetSemantics { contentDescription = "A preview of Hop in this theme" }) {
        Column(
            Modifier
                .padding(top = 44.dp)
                .fillMaxSize()
                .clip(shape)
                .background(c.background)
                .border(1.dp, c.text.copy(alpha = 0.14f), shape),
        ) {
            // The bar.
            Row(Modifier.fillMaxWidth().background(c.bar).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                HopMark(size = 20.dp, ink = c.onBar, dot = c.barAccent)
                Spacer(Modifier.width(Space.s))
                Text("Home", style = HopTheme.type.title, color = c.onBar)
                Spacer(Modifier.weight(1f))
                Box {
                    Icon(HopIcons.Bell, null, Modifier.size(20.dp), tint = c.onBar)
                    Box(Modifier.align(Alignment.TopEnd).size(7.dp).background(c.barAccent, CircleShape))
                }
            }
            // Two friends' posts.
            Post(MAYA, "Maya", "@maya · 2m", "Rooftop at 8? Bring the speaker.", replies = "4", likes = "12", liked = true)
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Post(LEO, "Leo", "@leo · 1h", "Watching the final in a Jam at 9. Come late, it catches you up.", replies = "7", likes = "31", liked = false)
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            // A chat, newest at the bottom, taking whatever room is left.
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
            ) {
                Bubble("Who's coming tonight?", c.bubbleTheirs, c.onBubbleTheirs, mine = false)
                Bubble("Me! On my way", c.bubbleMine, c.onBubbleMine, mine = true, modifier = Modifier.align(Alignment.End))
                Bubble("Saved you a seat", c.bubbleTheirs, c.onBubbleTheirs, mine = false)
            }
            // The Jam bar.
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            Row(Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp, 27.dp).clip(RoundedCornerShape(5.dp)).background(c.stage), contentAlignment = Alignment.Center) {
                    Icon(HopIcons.Play, null, Modifier.size(14.dp), tint = c.onStage)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Night drive", style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Jam with Maya · 3 in", style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(HopIcons.Pause, null, Modifier.size(20.dp), tint = c.text)
            }
        }
        // The mascot leans over the top edge, waving.
        Mascot(MascotPose.Waving, width = 112.dp, height = 64.dp, animate = animate, modifier = Modifier.align(Alignment.TopEnd).offset(x = (-18).dp, y = 3.dp))
    }
}

@Composable
private fun Post(seed: ByteArray, name: String, meta: String, text: String, replies: String, likes: String, liked: Boolean) {
    val c = HopTheme.colors
    Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp)) {
        Avatar(seed, null, 36.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text)
                Spacer(Modifier.width(Space.xs))
                Text(meta, style = HopTheme.meta(HopTheme.type.caption), color = c.secondary, maxLines = 1)
            }
            Text(text, style = HopTheme.type.body, color = c.text)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Count(HopIcons.Reply, replies, c.secondary)
                Count(HopIcons.Repost, "2", c.secondary)
                Count(if (liked) HopIcons.HeartFilled else HopIcons.Heart, likes, if (liked) c.accent else c.secondary)
            }
        }
    }
}

@Composable
private fun Count(icon: ImageVector, n: String, tint: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(15.dp), tint = tint)
        Spacer(Modifier.width(3.dp))
        Text(n, style = HopTheme.type.caption, color = HopTheme.colors.secondary)
    }
}

@Composable
private fun Bubble(text: String, fill: androidx.compose.ui.graphics.Color, ink: androidx.compose.ui.graphics.Color, mine: Boolean, modifier: Modifier = Modifier) {
    val tail = 4.dp
    val round = 14.dp
    Text(
        text,
        style = HopTheme.type.callout,
        color = ink,
        modifier = modifier
            .background(fill, if (mine) RoundedCornerShape(round, round, tail, round) else RoundedCornerShape(round, round, round, tail))
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

/** Made-up friends' avatars: the same faces in every theme. */
private fun seed(name: String): ByteArray = java.security.MessageDigest.getInstance("SHA-256").digest("hop-theme-tour-$name".toByteArray())
private val MAYA = seed("maya")
private val LEO = seed("leo")

/**
 * The choice: every theme as a live card (Settings → Appearance's grid), Surprise me, and
 * light, dark or system. Each tap is saved at once and the screen changes with it.
 */
@Composable
internal fun ThemePickStep(vm: OnboardingViewModel) {
    val saved by vm.savedTheme.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val wantDark = saved.themeMode.isDark(isSystemInDarkTheme())
    val pick: (HopPalette) -> Unit = { haptics.select(); vm.pickPalette(it) }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).testTag("theme-pick")) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(Space.s))
            StepTitle("Pick your theme", "Change it any time in Settings → Appearance.", Modifier.padding(horizontal = Space.page))
            Spacer(Modifier.height(Space.l))
            ThemeGrid(saved.palette, wantDark, pick)
            SurpriseMe(saved.palette, pick)
        }
        Column(Modifier.fillMaxWidth().padding(vertical = Space.l)) {
            ModeSwitch(saved.themeMode, enabled = saved.palette.fixedDark == null) { haptics.select(); vm.pickMode(it) }
            modeNote(saved.palette)?.let { note ->
                Text(
                    note,
                    style = HopTheme.type.caption,
                    color = HopTheme.colors.secondary,
                    modifier = Modifier.padding(horizontal = Space.page).padding(top = Space.s).testTag("theme-mode-note"),
                )
            }
            Spacer(Modifier.height(Space.m))
            PillButton("Continue", vm::advance, style = ButtonStyle.Accent, modifier = Modifier.padding(horizontal = Space.page).fillMaxWidth().testTag("theme-continue"))
        }
    }
}
