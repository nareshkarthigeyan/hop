package social.hop.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** #98: a theme switch blends every colour from the old theme to the new one. */
class CrossfadeTest {
    private val from = HopPalette.Hop.light
    private val to = HopPalette.Terminal.dark

    @Test
    fun endsAreTheThemesThemselves() {
        assertSame(from, lerpColors(from, to, 0f))
        assertSame(to, lerpColors(from, to, 1f))
    }

    @Test
    fun halfwayIsBetweenAndTakesTheNewThemesFlags() {
        val mid = lerpColors(from, to, 0.5f)
        assertNotEquals(from.background, mid.background)
        assertNotEquals(to.background, mid.background)
        assertTrue(mid.isDark)
        assertTrue(mid.monoMeta)
        assertEquals(to.game, mid.game)
        assertEquals(to.karma, mid.karma)
    }

    @Test
    fun barsSeeTheBarAsTheirPage() {
        val d = HopPalette.Desktop.light
        val bar = d.onBarColors()
        assertEquals(d.bar, bar.background)
        assertEquals(d.onBar, bar.text)
        assertEquals(d.barAccent, bar.accent)
        // Themes whose bars are the page change nothing.
        assertSame(HopPalette.Hop.light, HopPalette.Hop.light.onBarColors())
    }
}
