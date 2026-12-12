package social.hop.desktop

import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.data.GameContent
import social.hop.platform.DesktopContext
import social.hop.platform.readAsset

/**
 * The games' content reaches the desktop app too. It has no `assets/` folder of its own: the
 * shared module's `desktopAssets` task republishes `app/src/main/assets` onto the classpath under
 * `/assets/`, which is the same route `contributors.json` and the browser blocklist take. If that
 * task ever stopped copying the games folder, a desktop player would get the fallback text where
 * a phone plays the game, so the real packaging is what this reads.
 */
class GameContentDesktopTest {
    @Test
    fun theBundledListsArePackagedForTheDesktop() {
        val context = DesktopContext(createTempDir())
        GameContent.install { path -> context.readAsset(path) }
        assertEquals(4_494, GameContent.triviaBank()!!.questions.size)
        assertEquals(11_423, GameContent.validGuesses()!!.size)
        assertEquals(2_035, GameContent.answers()!!.size)
    }

    private fun createTempDir() = java.nio.file.Files.createTempDirectory("hop-gamecontent").toFile()
}
