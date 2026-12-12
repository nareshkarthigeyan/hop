package social.hop.ui.mascot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import social.hop.ui.theme.HopColors
import social.hop.ui.theme.HopTheme

/**
 * Every colour the mascot uses, derived from a theme's [HopColors] so it never clashes with
 * a palette or mode, including palettes added later (nothing here names a palette):
 *
 * - [headA] is the theme's text colour: ink on light themes, a light paper head on dark ones.
 * - [headB] is the lightest blend of background toward text that keeps faces readable on
 *   it (4.6:1), so it sits clearly between the page and [headA] in every mode.
 * - [face] is the background, so a face is "cut out" of its head.
 * - [dot] is the accent, nudged toward text or background only as far as needed to reach
 *   3:1 against both the page and the [band] it sits on.
 * - [gap] is the colour behind the heads (the cut between heads shows it).
 *
 * MascotColorsTest checks these rules for every [social.hop.ui.theme.HopPalette], light and dark.
 * Generated avatars keep their own colour pairs: they're identity, not theme.
 */
@Immutable
data class MascotColors(
    /** First head of a two-tone group (and every other one after it). */
    val headA: Long,
    /** Second head of a two-tone group. */
    val headB: Long,
    /** Face features on [headA] and [headB]. */
    val face: Long,
    /** The accent dot on the headband, the heart, accessories in scenes. */
    val dot: Long,
    /** The headband, hands' motion arcs, the 'z's. */
    val band: Long,
    /** The colour behind the mascot: the cut between heads. */
    val gap: Long,
    /** Faint lines: the empty place in [MascotPose.Lonely], the '+N' disc. */
    val faint: Long,
    /** Accessories drawn in scenes (hats, flowers): the [dot] colour. */
    val accessory: Long,
    /** The theme's blush, sweat drop and sunny yellow ([HopColors.mascot]). */
    val blush: Long = MascotHead.BLUSH,
    val sweat: Long = social.hop.ui.theme.DefaultMascotAccents.sweat.argbLong(),
    val sunny: Long = MascotHead.SUNNY,
) {
    companion object {
        /** Minimum contrast of face features on [headB] (and of [headB] on the page). */
        const val FACE_ON_HEAD = 4.6

        /** Minimum contrast of the dot on the page and on the band. */
        const val DOT = 3.0

        /** The colours for [colors]: pure, so tests can check every palette without Compose. */
        fun from(colors: HopColors): MascotColors {
            val bg = colors.background
            val text = colors.text
            val grey = (40..100).asSequence().map { lerp(bg, text, it / 100f) }
                .firstOrNull { contrast(it, bg) >= FACE_ON_HEAD } ?: text
            val dot = dotFor(colors.accent, bg, text)
            return MascotColors(
                headA = text.argb(),
                headB = grey.argb(),
                face = bg.argb(),
                dot = dot.argb(),
                band = text.argb(),
                gap = bg.argb(),
                faint = colors.hairline.argb(),
                accessory = dot.argb(),
                blush = colors.mascot.blush.argb(),
                sweat = colors.mascot.sweat.argb(),
                sunny = colors.mascot.sunny.argb(),
            )
        }

        /** The accent, moved toward text or background by the smallest step that reaches [DOT] on both. */
        private fun dotFor(accent: Color, bg: Color, band: Color): Color {
            for (step in 0..100) {
                for (toward in listOf(band, bg)) {
                    val c = lerp(accent, toward, step / 100f)
                    if (contrast(c, bg) >= DOT && contrast(c, band) >= DOT) return c
                }
            }
            return band
        }

        fun contrast(a: Color, b: Color): Double = social.hop.ui.mascot.contrast(a.argb(), b.argb())
    }
}

/** The mascot's colours in the current theme. */
@Composable
@ReadOnlyComposable
fun mascotColors(colors: HopColors = HopTheme.colors): MascotColors = MascotColors.from(colors)

private fun Color.argb(): Long = toArgb().toLong() and 0xFFFFFFFFL
