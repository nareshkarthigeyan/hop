package social.hop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins docs/PLAY_STORE.md "Builds and editions": what each edition has. */
class EditionTest {
    @Test
    fun playIsTheReducedEdition() {
        val play = Edition.forStore("play")
        assertTrue(play.isPlay)
        assertFalse(play.updater)
        assertFalse(play.jamBackgroundPlay)
        assertEquals("Google Play", play.updatesFrom)
    }

    @Test
    fun githubHasEverything() {
        val github = Edition.forStore("github")
        assertFalse(github.isPlay)
        assertTrue(github.updater)
        assertTrue(github.jamBackgroundPlay)
        assertNull(github.updatesFrom)
    }

    @Test
    fun fdroidHasEverythingButTheUpdater() {
        val fdroid = Edition.forStore("fdroid")
        assertFalse(fdroid.isPlay)
        assertFalse(fdroid.updater)
        assertTrue(fdroid.jamBackgroundPlay)
        assertEquals("F-Droid", fdroid.updatesFrom)
    }

    @Test
    fun thisBuildMatchesItsStore() {
        val mine = Edition.forStore(BuildConfig.STORE)
        assertEquals(mine.isPlay, Edition.isPlay)
        assertEquals(mine.updater, Edition.updater)
        assertEquals(mine.jamBackgroundPlay, Edition.jamBackgroundPlay)
        assertEquals(mine.updatesFrom, Edition.updatesFrom)
    }
}
