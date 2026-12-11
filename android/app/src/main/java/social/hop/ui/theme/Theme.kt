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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.ui.unit.dp

val LocalHopColors = staticCompositionLocalOf { LightColors }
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
enum class ThemeMode(val title: String) { System("System"), Light("Light"), Dark("Dark") }

@Composable
fun HopTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    reducedMotion: Boolean? = null,
    palette: HopPalette = HopPalette.Hop,
    content: @Composable () -> Unit,
) {
    val colors = palette.colors(darkTheme)
    SystemBarIcons(darkTheme, colors.background)
    val context = LocalContext.current
    val reduced = reducedMotion ?: remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    val material = if (darkTheme) {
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
