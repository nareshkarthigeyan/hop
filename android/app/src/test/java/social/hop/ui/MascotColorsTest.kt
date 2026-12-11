package social.hop.ui

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.avatar.MascotAvatarSpec
import social.hop.ui.mascot.MascotColors
import social.hop.ui.mascot.contrast
import social.hop.ui.theme.HopPalette

/**
 * The mascot never clashes with a theme: for every palette (including any added later) in
 * light and dark, the heads stand off the page, faces read on their heads, and the dot
 * reads on the page and on the band.
 */
class MascotColorsTest {

    /** Every version of every palette (fixed-mode palettes have one). */
    private fun cases() = HopPalette.entries.flatMap { p -> p.versions.map { c -> "${p.name} ${if (c.isDark) "dark" else "light"}" to c } }

    @Test
    fun everyPaletteAndModeMeetsTheContrastRules() {
        val failures = buildList {
            for ((name, colors) in cases()) {
                val m = MascotColors.from(colors)
                val bg = m.gap
                fun check(what: String, a: Long, b: Long, min: Double) {
                    val c = contrast(a, b)
                    if (c < min) add("$name: $what ${"%.2f".format(c)} < $min")
                }
                check("head A on background", m.headA, bg, 3.0)
                check("head B on background", m.headB, bg, 3.0)
                check("face on head A", m.face, m.headA, 4.5)
                check("face on head B", m.face, m.headB, 4.5)
                check("head A against head B", m.headA, m.headB, 1.6)
                check("dot on background", m.dot, bg, 3.0)
                check("dot on band", m.dot, m.band, 3.0)
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun darkModeNeverUsesADarkHeadOnADarkPage() {
        for ((name, colors) in cases().filter { it.second.isDark }) {
            val m = MascotColors.from(colors)
            assertTrue("$name: the first head should be the light one", contrast(m.headA, m.gap) > contrast(m.headB, m.gap))
        }
    }

    /** Avatars keep their own colours; their tiles must still stand off every dark page (no border needed). */
    @Test
    fun avatarTilesStandOffEveryDarkPage() {
        val dark = HopPalette.entries.flatMap { it.versions }.filter { it.isDark }
        val darkPages = dark.map { it.background } + dark.map { it.surface }
        for (pair in MascotAvatarSpec.PAIRS) {
            for (page in darkPages) {
                val c = contrast(pair.background, page.toArgb().toLong() and 0xFFFFFFFFL)
                assertTrue("tile ${"%08X".format(pair.background)} on ${page}: ${"%.2f".format(c)}", c >= 3.0)
            }
        }
    }
}
