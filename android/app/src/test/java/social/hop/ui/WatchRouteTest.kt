package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.links.LinkKind
import social.hop.links.YouTube

class WatchRouteTest {
    @Test
    fun onlyAWellFormedVideoIdOpensTheWatchScreen() {
        assertEquals("dQw4w9WgXcQ", YouTube.cleanId("dQw4w9WgXcQ"))
        assertEquals("a-b_c-d_e-f", YouTube.cleanId("  a-b_c-d_e-f  "))
        assertNull(YouTube.cleanId(null))
        assertNull(YouTube.cleanId(""))
        assertNull(YouTube.cleanId("short"))
        assertNull(YouTube.cleanId("dQw4w9WgXc/Q")) // nothing that could break a URL
        assertNull(YouTube.cleanId("dQw4w9WgXcQ?x=1"))
        assertNull(YouTube.cleanId("javascript:alert(1)"))
    }

    @Test
    fun aYouTubeLinkOpensTheWatchScreenAtItsStartTime() {
        val kind = LinkKind.of("https://youtu.be/dQw4w9WgXcQ?t=1m30s") as LinkKind.YouTubeVideo
        assertEquals("dQw4w9WgXcQ", YouTube.cleanId(kind.id))
        assertEquals(90, kind.startSeconds)
        assertTrue(kind.embed.endsWith("&start=90"))
    }

    @Test
    fun thePlayerShowsYouTubesControlsAndAllowsFullscreen() {
        val url = YouTube.embed("dQw4w9WgXcQ")
        assertTrue("controls=1" in url)
        assertTrue("fs=1" in url)
        assertTrue("playsinline=1" in url) // plays in the page, not forced into the system player
        assertTrue(url.startsWith("https://www.youtube-nocookie.com/embed/"))
    }
}
