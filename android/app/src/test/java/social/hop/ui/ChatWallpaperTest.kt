package social.hop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.MemoryChatPrefs
import social.hop.data.WallpaperCodec
import social.hop.ui.messages.ChatWallpaper
import social.hop.ui.messages.wallpaperGradient
import social.hop.ui.theme.HopPalette

class ChatWallpaperTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun unknownIdsReadAsPlain() {
        assertEquals(ChatWallpaper.Plain, ChatWallpaper.of(null))
        assertEquals(ChatWallpaper.Plain, ChatWallpaper.of(""))
        assertEquals(ChatWallpaper.Plain, ChatWallpaper.of("from-a-newer-version"))
        assertEquals(ChatWallpaper.Sea, ChatWallpaper.of("sea"))
        assertEquals(ChatWallpaper.entries.size, ChatWallpaper.entries.map { it.id }.toSet().size)
    }

    @Test
    fun gradientsKeepSecondaryTextReadableInEveryPaletteLightAndDark() {
        for (p in HopPalette.entries) for (dark in listOf(false, true)) {
            val c = p.colors(dark)
            for (w in ChatWallpaper.entries) {
                val ends = wallpaperGradient(w, c) ?: continue
                for (end in listOf(ends.first, ends.second)) {
                    // Time dividers and group lines are secondary text straight on the wallpaper.
                    assertTrue("$p dark=$dark $w", contrast(c.secondary, end) >= 3f)
                    // And the wallpaper stays a tint: close to the plain background.
                    assertTrue("$p dark=$dark $w too strong", contrast(c.background, end) < 1.5f)
                }
            }
            assertNull(wallpaperGradient(ChatWallpaper.Plain, c))
        }
    }

    @Test
    fun perChatChoicesFallBackToTheDefault() {
        val prefs = MemoryChatPrefs()
        assertEquals("", prefs.wallpaperOf("g1"))
        prefs.setDefaultWallpaper("dots")
        prefs.setWallpaper("g1", "dusk")
        assertEquals("dusk", prefs.wallpaperOf("g1"))
        assertEquals("dots", prefs.wallpaperOf("@other"))
        prefs.setWallpaper("g1", null)
        assertEquals("dots", prefs.wallpaperOf("g1"))
        assertTrue(prefs.typing.value)
    }

    @Test
    fun storedChoicesRoundTrip() {
        // Plain chosen for one chat is stored by name, so it still wins over a patterned default.
        val m = mapOf("@abc=def" to "sea", "0123abcd" to ChatWallpaper.Plain.id)
        assertEquals(m, WallpaperCodec.decode(WallpaperCodec.encode(m)))
        assertEquals(emptyMap<String, String>(), WallpaperCodec.decode(setOf("junk", "=x", "y=")))
    }
}
