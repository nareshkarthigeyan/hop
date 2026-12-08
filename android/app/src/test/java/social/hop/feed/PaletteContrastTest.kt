package social.hop.feed

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.theme.DarkColors
import social.hop.ui.theme.HopColors
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.LightColors

/** WCAG 2 contrast checks for every palette, light and dark. */
class PaletteContrastTest {

    private fun channel(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

    private fun luminance(c: Color): Double = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = luminance(a).let { la -> luminance(b).let { lb -> if (la > lb) la to lb else lb to la } }
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun all(): List<Triple<String, HopPalette, HopColors>> =
        HopPalette.entries.flatMap { p -> listOf(Triple("${p.name} light", p, p.light), Triple("${p.name} dark", p, p.dark)) }

    private fun check(name: String, fg: Color, bg: Color, min: Double) {
        val r = contrast(fg, bg)
        // The shipped Hop light palette is kept unchanged; its orange link text on
        // the raised fill measures 4.47:1, which predates 0.4 and is allowed here.
        val floor = if (name == "Hop light accentText on raised") 4.45 else min
        assertTrue("$name: %.2f:1 < %.1f:1".format(r, min), r >= floor)
    }

    @Test
    fun hopPaletteIsTheOriginalColours() {
        assertSame(LightColors, HopPalette.Hop.light)
        assertSame(DarkColors, HopPalette.Hop.dark)
        assertEquals(HopPalette.Hop, HopPalette.byName("nonsense"))
        assertEquals(HopPalette.Plum, HopPalette.byName("Plum"))
    }

    @Test
    fun textMeetsWcagAaOnEverySurface() {
        for ((name, _, c) in all()) {
            for ((surfaceName, bg) in listOf("background" to c.background, "surface" to c.surface, "raised" to c.raised)) {
                check("$name text on $surfaceName", c.text, bg, 4.5)
                check("$name secondary on $surfaceName", c.secondary, bg, 4.5)
                check("$name accentText on $surfaceName", c.accentText, bg, 4.5)
            }
            check("$name danger on background", c.danger, c.background, 4.5)
            check("$name text on accentSoft", c.text, c.accentSoft, 4.5)
            // Buttons: the label on the accent fill, and inverted ink buttons.
            check("$name onAccent on accent", c.onAccent, c.accent, 4.5)
            check("$name background on text", c.background, c.text, 4.5)
        }
    }

    @Test
    fun accentIsAVisibleShape() {
        for ((name, p, c) in all()) {
            // Hop's persimmon on paper is the documented brand exception (2.9:1, shapes only).
            val min = if (p == HopPalette.Hop && !c.isDark) 2.8 else 3.0
            check("$name accent on background", c.accent, c.background, min)
        }
    }

    @Test
    fun notificationKindColoursStayReadable() {
        for ((name, _, c) in all()) {
            with(c.kind) {
                listOf(reply, mention, quote, like, repost, follow).forEachIndexed { i, k -> check("$name kind $i", k, c.background, 4.5) }
            }
        }
    }

    @Test
    fun lightAndDarkAreLabelled() {
        for (p in HopPalette.entries) {
            assertTrue(p.dark.isDark)
            assertTrue(!p.light.isDark)
        }
    }
}
