package social.hop.feed

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.data.feed.FeedLocalCodec
import social.hop.data.feed.FeedLocalState
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.ThemeMode

/** #98: the theme choice is stored by name; existing users keep theirs. */
class ThemePrefsTest {

    @Test
    fun everyPaletteAndModeSurvivesARestart() {
        for (p in HopPalette.entries) for (m in ThemeMode.entries) {
            val prefs = mutablePreferencesOf()
            FeedLocalCodec.encode(prefs, FeedLocalState(themeMode = m, palette = p))
            val back = FeedLocalCodec.decode(prefs)
            assertEquals(p, back.palette)
            assertEquals(m, back.themeMode)
        }
    }

    @Test
    fun anOlderInstallKeepsItsPaletteAndANewInstallGetsHop() {
        assertEquals(HopPalette.Plum, FeedLocalCodec.decode(mutablePreferencesOf(stringPreferencesKey("palette") to "Plum")).palette)
        assertEquals(HopPalette.Hop, FeedLocalCodec.decode(mutablePreferencesOf()).palette)
        // A name from a newer version falls back to Hop rather than failing.
        assertEquals(HopPalette.Hop, FeedLocalCodec.decode(mutablePreferencesOf(stringPreferencesKey("palette") to "Sparkle")).palette)
    }

    @Test
    fun aFixedModeThemeKeepsTheStoredModeForLater() {
        // Picking Blaze (dark only) while Light is chosen keeps Light for when another theme comes back.
        val prefs = mutablePreferencesOf()
        FeedLocalCodec.encode(prefs, FeedLocalState(themeMode = ThemeMode.Light, palette = HopPalette.Blaze))
        val back = FeedLocalCodec.decode(prefs)
        assertEquals(ThemeMode.Light, back.themeMode)
        assertEquals(true, back.palette.colors(false).isDark)
        assertEquals(false, HopPalette.Hop.colors(false).isDark)
    }
}
