package social.hop.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import social.hop.ui.components.HopCursorArt
import social.hop.ui.theme.HopPalette
import androidx.compose.ui.graphics.toArgb
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Hop's pointers follow the theme: the arrow is the palette's accent, outlined in its ink. */
class CursorTest {
    @Test
    fun theArrowIsTheThemesAccentAndSharpAtTwoX() {
        for (p in HopPalette.entries) for (dark in listOf(false, true)) {
            val c = p.colors(dark)
            val one = HopCursorArt.draw(HopCursorArt.Kind.Arrow, c.accent, c.text, c.background, 1)
            val two = HopCursorArt.draw(HopCursorArt.Kind.Arrow, c.accent, c.text, c.background, 2)
            assertEquals(32, one.width)
            assertEquals(64, two.width)
            // Inside the arrow's body (unit 6, 12 → 1 px per unit at 1x): the accent.
            val inside = Color(two.getRGB(12, 24), true)
            val accent = Color(c.accent.toArgb(), true)
            assertEquals("$p dark=$dark", accent.rgb and 0xFFFFFF, inside.rgb and 0xFFFFFF)
            // Outside the arrow: transparent.
            assertEquals(0, Color(two.getRGB(60, 4), true).alpha)
        }
    }

    @Test
    fun aThemeChangeRecoloursThePointer() {
        val a = HopPalette.entries.first().colors(false)
        val b = HopPalette.entries.last().colors(true)
        val pa = HopCursorArt.draw(HopCursorArt.Kind.Arrow, a.accent, a.text, a.background, 2).getRGB(12, 24)
        val pb = HopCursorArt.draw(HopCursorArt.Kind.Arrow, b.accent, b.text, b.background, 2).getRGB(12, 24)
        assertNotEquals(pa, pb)
    }

    /** A contact sheet of every palette's pointers, light and dark (only with -Phop.shotsRun). */
    @Test
    fun sheet() {
        org.junit.Assume.assumeTrue(System.getProperty("hop.shots.run") == "true")
        val kinds = HopCursorArt.Kind.entries
        val cell = 96
        val rows = HopPalette.entries.size
        val img = BufferedImage(cell * kinds.size * 2, cell * rows, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        HopPalette.entries.forEachIndexed { r, p ->
            listOf(false, true).forEachIndexed { m, dark ->
                val c = p.colors(dark)
                kinds.forEachIndexed { k, kind ->
                    val x = (m * kinds.size + k) * cell
                    g.color = Color(c.background.toArgb(), true)
                    g.fillRect(x, r * cell, cell, cell)
                    g.drawImage(HopCursorArt.draw(kind, c.accent, c.text, c.background, 2), x + 16, r * cell + 16, null)
                }
            }
        }
        g.dispose()
        val out = File(System.getProperty("hop.shots"), "cursors.png")
        out.parentFile.mkdirs()
        ImageIO.write(img, "png", out)
    }
}
