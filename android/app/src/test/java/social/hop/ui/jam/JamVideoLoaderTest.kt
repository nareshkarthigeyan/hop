package social.hop.ui.jam

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JamVideoLoaderTest {
    private fun state(videoId: String, framed: String = "") =
        JamPlayerState().apply {
            this.videoId = videoId
            this.framed = framed
        }

    @Test
    fun showsWhileThePlayerWaitsForTheFirstFrame() {
        assertTrue(JamVideoLoader.shows(playing = true, state = state("abc"), videoId = "abc"))
        // The player is still on the last song: the new one hasn't framed.
        assertTrue(JamVideoLoader.shows(playing = true, state = state("old", framed = "old"), videoId = "abc"))
    }

    @Test
    fun goesOnceThePictureIsUp() {
        assertFalse(JamVideoLoader.shows(playing = true, state = state("abc", framed = "abc"), videoId = "abc"))
    }

    @Test
    fun neverWhenPausedWithoutAPlayerOrWithoutAVideo() {
        assertFalse(JamVideoLoader.shows(playing = false, state = state("abc"), videoId = "abc"))
        assertFalse(JamVideoLoader.shows(playing = true, state = null, videoId = "abc"))
        assertFalse(JamVideoLoader.shows(playing = true, state = state(""), videoId = null))
    }
}
