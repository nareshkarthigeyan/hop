package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.components.PlayfulSounds

/** chat lane: the made-up UI sounds are short and never clip. */
class PlayfulSoundsTest {
    @Test
    fun soundsAreShortAndQuiet() {
        for (s in PlayfulSounds.Sound.entries) {
            val pcm = PlayfulSounds.synth(s)
            val ms = PlayfulSounds.notes(s).sumOf { it.second }
            assertEquals(PlayfulSounds.notes(s).sumOf { 22_050 * it.second / 1000 }, pcm.size)
            assertTrue("$s is short", ms <= 500)
            assertTrue("$s is quiet", pcm.maxOf { kotlin.math.abs(it.toInt()) } < Short.MAX_VALUE * 0.3)
        }
    }
}
