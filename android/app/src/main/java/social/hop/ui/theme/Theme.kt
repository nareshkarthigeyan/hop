package social.hop.ui.theme

import androidx.compose.ui.graphics.toArgb
import android.provider.Settings
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.ui.unit.dp

/**
 * Dynamic, not static: a theme switch crossfades every colour over a few frames, and only
 * the composables that read a colour should recompose for each one.
 */
val LocalHopColors = compositionLocalOf { LightColors }
val LocalHopType = staticCompositionLocalOf { HopTypography }

/** True when the user turned animations off (Settings > Accessibility > Remove animations). */
val LocalReducedMotion = staticCompositionLocalOf { false }

object HopTheme {
    val colors: HopColors
        @Composable @ReadOnlyComposable get() = LocalHopColors.current
    val type: HopType
        @Composable @ReadOnlyComposable get() = LocalHopType.current
    val reducedMotion: Boolean
        @Composable @ReadOnlyComposable get() = LocalReducedMotion.current

    /**
     * [style] for handles and timestamps: monospace in themes that ask for it (Terminal),
     * otherwise unchanged. Nothing else in the app changes face.
     */
    @Composable @ReadOnlyComposable
    fun meta(style: TextStyle): TextStyle =
        if (LocalHopColors.current.monoMeta) style.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified) else style
}

/** The 8pt grid. */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp
    /** Horizontal page margin. */
    val page = 16.dp
    /** Width of the avatar gutter in post rows. */
    val gutter = 40.dp
}

object Motion {
    /** Small fades and state changes (ms). */
    const val FAST = 150
    /** Things appearing or leaving: sheets of content, banners, overlays (ms). */
    const val MEDIUM = 220
    /** Screen-sized movement: navigation slides (ms). */
    const val SLOW = 320

    /** Crisp, barely bouncy: most UI movement. */
    fun <T> crisp(): AnimationSpec<T> = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
    /** Playful: likes and small confirmations. */
    fun <T> pop(): AnimationSpec<T> = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)
    fun <T> none(): AnimationSpec<T> = snap()
}

/** Settings > Appearance: follow the system, or always light or dark. */
enum class ThemeMode(val title: String) {
    System("System"), Light("Light"), Dark("Dark");

    /** Whether this mode asks for dark when the phone is [systemDark]. A fixed-mode palette still wins. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }
}

/**
 * A theme shown for a moment without saving it: the onboarding theme tour sets one
 * ([social.hop.AppContainer.themePreview]) and the whole app wears it until it is cleared.
 */
data class ThemeLook(val palette: HopPalette, val mode: ThemeMode)

@Composable
fun HopTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    reducedMotion: Boolean? = null,
    palette: HopPalette = HopPalette.Hop,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val reduced = reducedMotion ?: remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    // Fixed-mode palettes (Blaze is dark only, Game Boy light only) win over the mode.
    val target = palette.colors(darkTheme)
    val colors = crossfaded(target, reduced)
    val dark = colors.isDark
    // The window's own background sits behind the app and is never seen fading: set it once per
    // theme, not on every frame of the crossfade (each set redraws the window and tells
    // accessibility services the screen changed, which the theme tour would do non-stop).
    SystemBarIcons(dark, target.background)
    val material = if (dark) {
        darkColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent,
            background = colors.background, onBackground = colors.text,
            surface = colors.background, onSurface = colors.text,
            surfaceVariant = colors.raised, onSurfaceVariant = colors.secondary,
            surfaceContainer = colors.surface, surfaceContainerHigh = colors.surface,
            surfaceContainerHighest = colors.raised, surfaceContainerLow = colors.background,
            outline = colors.hairline, outlineVariant = colors.hairline, error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent,
            background = colors.background, onBackground = colors.text,
            surface = colors.background, onSurface = colors.text,
            surfaceVariant = colors.raised, onSurfaceVariant = colors.secondary,
            surfaceContainer = colors.surface, surfaceContainerHigh = colors.surface,
            surfaceContainerHighest = colors.raised, surfaceContainerLow = colors.background,
            outline = colors.hairline, outlineVariant = colors.hairline, error = colors.danger,
        )
    }
    val selection = TextSelectionColors(handleColor = colors.accent, backgroundColor = colors.accent.copy(alpha = 0.25f))
    MaterialTheme(colorScheme = material) {
        CompositionLocalProvider(
            LocalHopColors provides colors,
            LocalHopType provides HopTypography,
            LocalReducedMotion provides reduced,
            LocalTextSelectionColors provides selection,
            LocalContentColor provides colors.text,
            content = content,
        )
    }
}

/**
 * [target], reached by a short crossfade of every colour when it changes (a theme or mode
 * switch); at once under reduced motion. The animation always ends, so nothing here runs
 * forever on a test clock.
 */
@Composable
private fun crossfaded(target: HopColors, reduced: Boolean): HopColors {
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target, reduced) {
        if (target == to) return@LaunchedEffect
        from = lerpColors(from, to, progress.value)
        to = target
        if (reduced) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(Motion.SLOW))
        }
    }
    // Before the effect runs (the first frame of a change) keep showing what was there.
    val t = progress.value
    return if (t >= 1f) to else lerpColors(from, to, t)
}

/**
 * Status and navigation bar icons follow the app's light or dark choice, not
 * the system's (the bars themselves are transparent, edge to edge). So does the
 * window background: the theme's comes from the system's night mode, so with
 * Light chosen on a dark phone (or another palette) anything Compose doesn't
 * paint for a frame, such as an overscroll edge or a screen transition, showed
 * as a black band.
 */
@Composable
private fun SystemBarIcons(dark: Boolean, background: androidx.compose.ui.graphics.Color) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        val argb = background.toArgb()
        if ((window.decorView.background as? android.graphics.drawable.ColorDrawable)?.color != argb) {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(argb))
        }
    }
}

/** Every colour of [a] blended toward [b] by [t]; flags (dark, monospace) and lists come from [b]. */
internal fun lerpColors(a: HopColors, b: HopColors, t: Float): HopColors {
    if (t >= 1f || a == b) return b
    if (t <= 0f) return a
    fun l(x: androidx.compose.ui.graphics.Color, y: androidx.compose.ui.graphics.Color) = androidx.compose.ui.graphics.lerp(x, y, t)
    return b.copy(
        background = l(a.background, b.background), surface = l(a.surface, b.surface), raised = l(a.raised, b.raised),
        text = l(a.text, b.text), secondary = l(a.secondary, b.secondary), tertiary = l(a.tertiary, b.tertiary),
        hairline = l(a.hairline, b.hairline), accent = l(a.accent, b.accent), onAccent = l(a.onAccent, b.onAccent),
        accentText = l(a.accentText, b.accentText), accentSoft = l(a.accentSoft, b.accentSoft), danger = l(a.danger, b.danger),
        avatarRim = l(a.avatarRim, b.avatarRim), scrim = l(a.scrim, b.scrim),
        kind = KindColors(
            reply = l(a.kind.reply, b.kind.reply), mention = l(a.kind.mention, b.kind.mention), quote = l(a.kind.quote, b.kind.quote),
            like = l(a.kind.like, b.kind.like), repost = l(a.kind.repost, b.kind.repost), follow = l(a.kind.follow, b.kind.follow),
        ),
        bar = l(a.bar, b.bar), onBar = l(a.onBar, b.onBar), barAccent = l(a.barAccent, b.barAccent),
        bubbleMine = l(a.bubbleMine, b.bubbleMine), onBubbleMine = l(a.onBubbleMine, b.onBubbleMine),
        bubbleTheirs = l(a.bubbleTheirs, b.bubbleTheirs), onBubbleTheirs = l(a.onBubbleTheirs, b.onBubbleTheirs),
        stage = l(a.stage, b.stage), onStage = l(a.onStage, b.onStage), mediaScrim = l(a.mediaScrim, b.mediaScrim),
    )
}
