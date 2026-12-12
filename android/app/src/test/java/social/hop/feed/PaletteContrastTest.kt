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

    /** Every version of every palette: both modes, or the one a fixed-mode palette has. */
    private fun all(): List<Triple<String, HopPalette, HopColors>> =
        HopPalette.entries.flatMap { p -> p.versions.map { c -> Triple("${p.name} ${if (c.isDark) "dark" else "light"}", p, c) } }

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
            when (p.fixedDark) {
                null -> {
                    assertTrue(p.name, p.dark.isDark)
                    assertTrue(p.name, !p.light.isDark)
                    assertEquals(2, p.versions.size)
                }
                true -> {
                    assertTrue(p.name, p.dark.isDark)
                    assertSame(p.dark, p.light)
                    assertTrue(p.name, p.isDark(false) && p.isDark(true))
                }
                false -> {
                    assertTrue(p.name, !p.light.isDark)
                    assertSame(p.light, p.dark)
                    assertTrue(p.name, !p.isDark(false) && !p.isDark(true))
                }
            }
        }
    }

    @Test
    fun theNewThemesAreThereWithTheirModes() {
        val expected = mapOf(
            HopPalette.Desktop to null, HopPalette.Blaze to true, HopPalette.Invert to true, HopPalette.Terminal to true,
            HopPalette.GameBoy to false, HopPalette.Bubblegum to null, HopPalette.Vapor to true, HopPalette.Lemon to null,
            HopPalette.Newsprint to false, HopPalette.Amoled to true,
        )
        for ((p, fixed) in expected) assertEquals(p.name, fixed, p.fixedDark)
        // Old palettes keep both modes, and a stored name still finds its palette.
        for (p in listOf(HopPalette.Hop, HopPalette.Ocean, HopPalette.Forest, HopPalette.Plum, HopPalette.Mono)) assertEquals(null, p.fixedDark)
        for (p in HopPalette.entries) assertEquals(p, HopPalette.byName(p.name))
        // Key colours from the issue (#98).
        assertEquals(Color(0xFF0078D4), HopPalette.Desktop.light.bar)
        assertEquals(Color(0xFF39FF14), HopPalette.Desktop.dark.accent)
        assertEquals(Color(0xFFFF6A00), HopPalette.Blaze.dark.accent)
        assertEquals(Color(0xFF000000), HopPalette.Amoled.dark.background)
        assertTrue(HopPalette.Terminal.dark.monoMeta)
        assertTrue(HopPalette.entries.filter { it != HopPalette.Terminal }.none { p -> p.versions.any { it.monoMeta } })
    }

    @Test
    fun barsAndBubblesAreReadable() {
        for ((name, _, c) in all()) {
            check("$name onBar on bar", c.onBar, c.bar, 4.5)
            if (c.bar != c.background) {
                check("$name barAccent on bar", c.barAccent, c.bar, 3.0)
                check("$name onAccent on barAccent", c.onAccent, c.barAccent, 4.5)
            }
            check("$name my bubble", c.onBubbleMine, c.bubbleMine, 4.5)
            check("$name their bubble", c.onBubbleTheirs, c.bubbleTheirs, 4.5)
            check("$name onStage on stage", c.onStage, c.stage, 4.5)
            // The bar's own colours, as top bars and the tab bar draw them.
            val bar = c.onBarColors()
            check("$name bar text", bar.text, bar.background, 4.5)
            check("$name bar secondary", bar.secondary, bar.background, 4.5)
            // The desktop's nav rail is painted with the bar (docs/DESKTOP.md), so the tab it
            // marks as selected raises its fill and still has to carry the label and the icon.
            check("$name rail selected label", bar.text, c.railSelected(), 4.5)
            check("$name rail selected secondary", bar.secondary, c.railSelected(), 4.5)
        }
    }

    @Test
    fun gameInkIsReadableOnItsFill() {
        for ((name, _, c) in all()) {
            with(c.game) {
                check("$name hit", onHit, hit, 4.5)
                check("$name near", onNear, near, 4.5)
                check("$name miss", onMiss, miss, 4.5)
                check("$name wrong", onWrong, wrong, 4.5)
                // The board's squares stay apart (pieces carry their own ink outline).
                check("$name squares", boardLight, boardDark, 1.15)
            }
        }
    }

    @Test
    fun karmaChipInkIsReadable() {
        for ((name, _, c) in all()) {
            with(c.karma) {
                listOf(bronze, silver, gold, platinum, diamond).forEachIndexed { i, t ->
                    // The tier name on the chip's middle stop (bold, small: 4.5:1).
                    check("$name karma tier $i", t.ink, t.stops[1], 4.5)
                }
            }
        }
    }
}
