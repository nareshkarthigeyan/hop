package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JamLinksTest {
    @Test
    fun youtubeVideosInEveryForm() {
        for (u in listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?t=42",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=PL6NdkXsPL07KN01gH2vucrHCEyyNmVEx4",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ&feature=share",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "look at this https://youtu.be/dQw4w9WgXcQ!",
        )) assertEquals(u, JamSource.YouTubeVideo("dQw4w9WgXcQ"), JamLinks.parse(u))
    }

    @Test
    fun youtubePlaylists() {
        val pl = JamSource.YouTubePlaylist("PL6NdkXsPL07KN01gH2vucrHCEyyNmVEx4")
        assertEquals(pl, JamLinks.parse("https://www.youtube.com/playlist?list=PL6NdkXsPL07KN01gH2vucrHCEyyNmVEx4"))
        assertEquals(pl, JamLinks.parse("https://music.youtube.com/playlist?list=PL6NdkXsPL07KN01gH2vucrHCEyyNmVEx4&si=x"))
        assertEquals("https://www.youtube.com/playlist?list=PLx1234567", JamLinks.playlistUrl("PLx1234567"))
    }

    @Test
    fun spotify() {
        assertEquals(JamSource.Spotify("playlist", "37i9dQZF1DXcBWIGoYBM5M"), JamLinks.parse("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc"))
        assertEquals(JamSource.Spotify("track", "3sK8wGT43QFpWrvNQsrQya"), JamLinks.parse("https://open.spotify.com/intl-de/track/3sK8wGT43QFpWrvNQsrQya"))
        assertEquals(JamSource.Spotify("album", "4m2880jivSbbyEGAKfITCa"), JamLinks.parse("spotify:album:4m2880jivSbbyEGAKfITCa"))
        assertEquals("https://open.spotify.com/embed/album/4m2880jivSbbyEGAKfITCa", JamSource.Spotify("album", "4m2880jivSbbyEGAKfITCa").embedUrl)
        assertNull(JamLinks.parse("https://open.spotify.com/artist/3sK8wGT43QFpWrvNQsrQya"))
        assertNull(JamLinks.parse("https://open.spotify.com/track/short"))
    }

    @Test
    fun appleMusic() {
        assertEquals(
            JamSource.AppleMusic("https://music.apple.com/us/album/some-album/1812345678?i=1812345679", "1812345679"),
            JamLinks.parse("https://music.apple.com/us/album/some-album/1812345678?i=1812345679&ls"),
        )
        assertEquals(
            JamSource.AppleMusic("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb", null),
            JamLinks.parse("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"),
        )
        assertNull(JamLinks.parse("https://music.apple.com/us/artist/x/123"))
    }

    @Test
    fun textIsASearchAndOtherLinksAreNot() {
        assertEquals(JamSource.Search("daft punk get lucky"), JamLinks.parse("  daft   punk get lucky "))
        assertNull(JamLinks.parse(""))
        assertNull(JamLinks.parse("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(JamLinks.parse("x".repeat(500)))
    }

    @Test
    fun searchUrlEncodesTheQuery() {
        assertEquals("https://www.youtube.com/results?search_query=a+%26+b&sp=EgIQAQ%253D%253D", JamLinks.searchUrl("a & b"))
    }

    @Test
    fun videoIds() {
        assert(JamLinks.isVideoId("dQw4w9WgXcQ"))
        assert(!JamLinks.isVideoId("dQw4w9WgXc"))
        assert(!JamLinks.isVideoId("dQw4w9WgXc'"))
    }
}
